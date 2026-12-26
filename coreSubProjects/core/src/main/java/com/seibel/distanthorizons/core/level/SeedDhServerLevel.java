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

package com.seibel.distanthorizons.core.level;

import com.seibel.distanthorizons.core.dataObjects.fullData.sources.FullDataSourceV2;
import com.seibel.distanthorizons.core.file.fullDatafile.V2.FullDataSourceProviderV2;
import com.seibel.distanthorizons.core.file.structure.ISaveStructure;
import com.seibel.distanthorizons.core.pos.DhChunkPos;
import com.seibel.distanthorizons.core.pos.blockPos.DhBlockPos2D;
import com.seibel.distanthorizons.core.render.RenderBufferHandler;
import com.seibel.distanthorizons.core.render.renderer.GenericRenderHandler;
import com.seibel.distanthorizons.core.sql.dto.BeaconBeamDTO;
import com.seibel.distanthorizons.core.sql.repo.BeaconBeamRepo;
import com.seibel.distanthorizons.core.wrapperInterfaces.chunk.IChunkWrapper;
import com.seibel.distanthorizons.core.wrapperInterfaces.world.ILevelWrapper;
import com.seibel.distanthorizons.core.wrapperInterfaces.world.IServerLevelWrapper;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * Lets the normal world generator work for a {@link DhClientLevel}. <br>
 * Everything that would record generated terrain as if it came from the real server is ignored,
 * otherwise real chunks could be skipped as "unchanged" when they arrive.
 */
public class SeedDhServerLevel implements IDhServerLevel
{
	private final DhClientLevel clientLevel;
	private final IServerLevelWrapper serverLevelWrapper;
	
	
	
	public SeedDhServerLevel(DhClientLevel clientLevel, IServerLevelWrapper serverLevelWrapper)
	{
		this.clientLevel = clientLevel;
		this.serverLevelWrapper = serverLevelWrapper;
	}
	
	
	
	//===================//
	// ignored on purpose //
	//===================//
	//region
	
	@Override
	public void saveChunkHashes(Map<DhChunkPos, Integer> chunkHashByPos) { }
	@Override
	public int getChunkHash(DhChunkPos pos) { return 0; }
	@Override
	public void updateChunkAsync(IChunkWrapper chunk, int newChunkHash) { }
	@Override
	public void updateBeaconBeamsForChunkPos(DhChunkPos chunkPos, List<BeaconBeamDTO> activeBeamList) { }
	@Override
	public void updateBeaconBeamsForSectionPos(long sectionPos, List<BeaconBeamDTO> activeBeamList) { }
	
	/** the parent {@link DhClientLevel} owns everything */
	@Override
	public void close() { }
	
	//endregion
	
	
	
	//===========//
	// delegated //
	//===========//
	//region
	
	@Override
	public IServerLevelWrapper getServerLevelWrapper() { return this.serverLevelWrapper; }
	@Override
	@NotNull
	public ILevelWrapper getLevelWrapper() { return this.serverLevelWrapper; }
	
	@Override
	public BeaconBeamRepo getBeaconBeamRepo() { return this.clientLevel.getBeaconBeamRepo(); }
	@Override
	public FullDataSourceProviderV2 getFullDataProvider() { return this.clientLevel.getFullDataProvider(); }
	@Override
	public ISaveStructure getSaveStructure() { return this.clientLevel.getSaveStructure(); }
	@Override
	public CompletableFuture<Void> updateDataSourcesAsync(FullDataSourceV2 data) { return this.clientLevel.updateDataSourcesAsync(data); }
	@Override
	public void addDebugMenuStringsToList(List<String> messageList) { this.clientLevel.addDebugMenuStringsToList(messageList); }
	@Override
	public GenericRenderHandler getGenericRendererRegister() { return this.clientLevel.getGenericRendererRegister(); }
	@Override
	public RenderBufferHandler getRenderBufferHandler() { return this.clientLevel.getRenderBufferHandler(); }
	
	@Override
	public boolean shouldDoWorldGen() { return this.clientLevel.shouldDoWorldGen(); }
	@Override
	public DhBlockPos2D getTargetPosForGeneration() { return this.clientLevel.getTargetPosForGeneration(); }
	@Override
	public void onWorldGenTaskComplete(long pos) { this.clientLevel.onWorldGenTaskComplete(pos); }
	
	//endregion
	
}
