/*
 *    This file is part of a modified build of the Distant Horizons mod
 *    licensed under the GNU LGPL v3 License.
 *
 *    Distant Horizons: Copyright (C) 2020 James Seibel
 *    Seed generation for multiplayer: added 2026-12, not part of the official mod.
 *
 *    This program is free software: you can redistribute it and/or modify
 *    it under the terms of the GNU Lesser General Public License as published by
 *    the Free Software Foundation, version 3.
 *
 *    This program is distributed in the hope that it will be useful,
 *    but WITHOUT ANY WARRANTY; without even the implied warranty of
 *    MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *    GNU Lesser General Public License for more details.
 */

package com.seibel.distanthorizons.common.wrappers.chunk;

#if MC_VER >= MC_1_20_1

import com.seibel.distanthorizons.common.wrappers.world.ClientLevelWrapper;
import com.seibel.distanthorizons.core.api.internal.SharedApi;
import com.seibel.distanthorizons.core.util.threading.ThreadPoolUtil;
import com.seibel.distanthorizons.core.wrapperInterfaces.world.IClientLevelWrapper;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.AbstractExecutorService;

/**
 * Notices when other players, explosions, commands, etc. change the terrain on a server. <br>
 * Without this only the blocks changed by this player are updated, everything else would
 * look outdated from far away until the chunk is loaded again. <br><br>
 * 
 * Must only be used on the render thread.
 */
public class ClientChunkChangeTracker
{
	public static final ClientChunkChangeTracker INSTANCE = new ClientChunkChangeTracker();
	
	/** usually more than one block is changed */
	private static final long QUIET_TIME_IN_MS = 3_000;
	/** some machines never stop changing blocks */
	private static final long MAX_WAIT_TIME_IN_MS = 20_000;
	
	private static class Change
	{
		final long firstMs;
		long lastMs;
		
		Change(long nowMs)
		{
			this.firstMs = nowMs;
			this.lastMs = nowMs;
		}
	}
	
	@Nullable
	private ClientLevel level = null;
	private final Map<Long, Change> changeByChunkPos = new HashMap<>();
	
	
	
	private ClientChunkChangeTracker() { }
	
	
	
	/** has to be called before the new state is set */
	public void onServerChangedBlock(ClientLevel level, BlockPos blockPos, BlockState newState)
	{
		// doors, redstone, growing crops, etc. can't be seen from far away
		if (level.getBlockState(blockPos).getBlock() != newState.getBlock())
		{
			this.onBlockChanged(level, blockPos);
		}
	}
	
	public void onBlockChanged(ClientLevel level, BlockPos blockPos)
	{
		if (this.level != level)
		{
			this.level = level;
			this.changeByChunkPos.clear();
		}
		
		long now = System.currentTimeMillis();
		this.changeByChunkPos.computeIfAbsent(getKey(blockPos.getX() >> 4, blockPos.getZ() >> 4), (key) -> new Change(now)).lastMs = now;
	}
	
	/** the chunk still has its data at this point */
	public void onChunkUnload(ClientLevel level, LevelChunk chunk)
	{
		if (this.level == level
			&& this.changeByChunkPos.remove(getKey(chunk.getPos().#if MC_VER <= MC_1_21_11 x #else x() #endif, chunk.getPos().#if MC_VER <= MC_1_21_11 z #else z() #endif)) != null)
		{
			updateChunk(level, chunk);
		}
	}
	
	public void tick(@Nullable ClientLevel level)
	{
		if (this.changeByChunkPos.isEmpty())
		{
			return;
		}
		if (this.level != level)
		{
			this.level = level;
			this.changeByChunkPos.clear();
			return;
		}
		
		long now = System.currentTimeMillis();
		for (Iterator<Map.Entry<Long, Change>> iterator = this.changeByChunkPos.entrySet().iterator(); iterator.hasNext(); )
		{
			Map.Entry<Long, Change> entry = iterator.next();
			Change change = entry.getValue();
			if (now - change.lastMs < QUIET_TIME_IN_MS
				&& now - change.firstMs < MAX_WAIT_TIME_IN_MS)
			{
				continue;
			}
			
			int chunkX = (int) (entry.getKey() >> 32);
			int chunkZ = (int) (long) entry.getKey();
			if (SharedApi.isChunkAtChunkPosAlreadyUpdating(ClientLevelWrapper.getWrapper(level), chunkX, chunkZ))
			{
				// the running update may have started before the last change
				continue;
			}
			
			iterator.remove();
			LevelChunk chunk = level.getChunkSource().getChunk(chunkX, chunkZ, false);
			if (chunk != null)
			{
				updateChunk(level, chunk);
			}
		}
	}
	
	private static void updateChunk(ClientLevel level, LevelChunk chunk)
	{
		// executor to prevent locking up the render thread
		AbstractExecutorService executor = ThreadPoolUtil.getFileHandlerExecutor();
		if (executor != null)
		{
			executor.execute(() ->
			{
				IClientLevelWrapper levelWrapper = ClientLevelWrapper.getWrapper(level);
				SharedApi.INSTANCE.applyChunkUpdate(new ChunkWrapper(chunk, levelWrapper), levelWrapper, true);
			});
		}
	}
	
	private static long getKey(int chunkX, int chunkZ) { return ((long) chunkX << 32) | (chunkZ & 0xFFFFFFFFL); }
	
}

#endif
