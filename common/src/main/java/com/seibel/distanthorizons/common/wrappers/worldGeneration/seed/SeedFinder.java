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

package com.seibel.distanthorizons.common.wrappers.worldGeneration.seed;

#if (MC_VER == MC_1_21_1 || MC_VER == MC_1_21_11 || MC_VER >= MC_26_2_0)

import com.seibel.distanthorizons.core.api.internal.ClientApi;
import com.seibel.distanthorizons.core.generation.seedterrain.SeedBedrockSolver;
import com.seibel.distanthorizons.core.logging.DhLogger;
import com.seibel.distanthorizons.core.logging.DhLoggerBuilder;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.concurrent.CompletableFuture;
import java.util.function.LongPredicate;
import java.util.function.Supplier;

/**
 * Finds the seed of a multiplayer server by looking at the bedrock of the chunks it sent. <br><br>
 *
 * The Overworld's bedrock is remembered while the player is there, that alone isn't enough. 
 * Once the player goes to the Nether its bedrock is added, and the seed can be calculated. 
 * (up to MC 26.3 the Nether is enough, servers also send a hash of their seed there)
 * See {@link SeedBedrockSolver}. <br>
 * Only reads what the game already has, nothing is sent to the server. <br><br>
 *
 * Everything except the calculation runs on the render thread.
 */
class SeedFinder
{
	private static final DhLogger LOGGER = new DhLoggerBuilder().build();
	
	private static final long UPDATE_INTERVAL_IN_MS = 250L;
	/** each one takes a few microseconds */
	private static final int MAX_CHUNKS_PER_UPDATE = 48;
	private static final int MAX_CHUNK_DISTANCE = 16;
	
	/** the calculation is a lot faster with more bedrock, so it's worth waiting for the rest of the chunks */
	private static final int GOOD_NETHER_CHUNK_COUNT = 150;
	private static final int MIN_NETHER_CHUNK_COUNT = 25;
	private static final long WAIT_FOR_CHUNKS_TIME_IN_MS = 4_000L;
	/** more doesn't make it faster anymore */
	private static final int MAX_BEDROCK_COUNT = 20_000;
	/** servers with a different world generation never succeed */
	private static final int MAX_FAILED_TRIES = 3;
	/** servers can have multiple worlds, and the client can't tell if it's in the same one as before */
	private static final int MAX_OVERWORLD_COUNT = 8;
	
	
	/** what is known about a server, also used after reconnecting */
	private static class ServerInfo
	{
		/** newest first */
		final ArrayList<long[]> overworldBedrock = new ArrayList<>();
		/** the lower 48 bits, there can be multiple possibilities */
		List<Long> structureSeeds = Collections.emptyList();
	}
	private final Map<String, ServerInfo> infoByServer = new HashMap<>();
	
	/** the bedrock of the level the player is in */
	private static class LevelBedrock
	{
		final ClientLevel level;
		final LongOpenHashSet chunkPositions = new LongOpenHashSet();
		/** floor of the Overworld or the Nether */
		final LongArrayList floor = new LongArrayList();
		final LongArrayList netherRoof = new LongArrayList();
		
		long lastNewChunkMs = System.currentTimeMillis();
		/** how much there was the last time the seed was calculated, 0 if it wasn't yet */
		int triedCount = 0;
		int failedTries = 0;
		
		LevelBedrock(ClientLevel level) { this.level = level; }
	}
	@Nullable
	private LevelBedrock bedrock = null;
	
	private static class Result
	{
		static final Result NOTHING = new Result(OptionalLong.empty(), Collections.emptyList());
		
		final OptionalLong seed;
		/** only if the seed is still missing */
		final List<Long> structureSeeds;
		
		Result(OptionalLong seed, List<Long> structureSeeds)
		{
			this.seed = seed;
			this.structureSeeds = structureSeeds;
		}
	}
	
	private long lastUpdateMs = 0L;
	@Nullable
	private CompletableFuture<Result> future = null;
	/** changes when a running calculation isn't needed anymore */
	private volatile int runId = 0;
	
	
	
	//========//
	// update //
	//========//
	//region
	
	/** 
	 * @param knownSeeds seeds from the player, these are compared first
	 * @param isSeed null if the server didn't send a hash of its seed
	 * @return the seed once it was found 
	 */
	synchronized OptionalLong update(ClientLevel level, List<Long> knownSeeds, @Nullable LongPredicate isSeed)
	{
		long nowMs = System.currentTimeMillis();
		if (nowMs - this.lastUpdateMs < UPDATE_INTERVAL_IN_MS)
		{
			return OptionalLong.empty();
		}
		this.lastUpdateMs = nowMs;
		
		ResourceKey<Level> dimension = level.dimension();
		if (dimension != Level.NETHER
			// the hash can be used instead of the Overworld 
			&& !(dimension == Level.OVERWORLD && isSeed == null))
		{
			return OptionalLong.empty();
		}
		
		if (this.bedrock == null || this.bedrock.level != level)
		{
			this.stop();
			this.bedrock = new LevelBedrock(level);
		}
		
		if (this.future != null)
		{
			if (!this.future.isDone())
			{
				return OptionalLong.empty();
			}
			
			Result result = this.future.join();
			this.future = null;
			if (result.seed.isPresent())
			{
				this.stop();
				return result.seed;
			}
			
			if (dimension == Level.NETHER)
			{
				if (!result.structureSeeds.isEmpty())
				{
					// nothing more to find here
					this.bedrock.failedTries = MAX_FAILED_TRIES;
					this.getServerInfo().structureSeeds = result.structureSeeds;
					ClientApi.INSTANCE.queueFastChatMessage("Distant Horizons: Go to the Overworld once to finish finding the seed of this server.");
				}
				else
				{
					this.bedrock.failedTries++;
				}
			}
		}
		
		if (this.bedrock.failedTries < MAX_FAILED_TRIES)
		{
			this.readChunks(this.bedrock, nowMs);
			if (dimension == Level.NETHER)
			{
				this.tryNether(this.bedrock, nowMs, knownSeeds, isSeed);
			}
			else
			{
				this.tryOverworld(this.bedrock, knownSeeds);
			}
		}
		return OptionalLong.empty();
	}
	
	/** has to be called if the seed was found or isn't needed anymore */
	synchronized void stop()
	{
		this.runId++;
		this.future = null;
		this.bedrock = null;
	}
	
	//endregion
	
	
	
	//========//
	// chunks //
	//========//
	//region
	
	private void readChunks(LevelBedrock bedrock, long nowMs)
	{
		Minecraft minecraft = Minecraft.getInstance();
		Entity camera = minecraft.getCameraEntity();
		if (camera == null
			|| bedrock.floor.size() >= MAX_BEDROCK_COUNT)
		{
			return;
		}
		
		boolean isNether = bedrock.level.dimension() == Level.NETHER;
		int centerX = camera.getBlockX() >> 4;
		int centerZ = camera.getBlockZ() >> 4;
		int distance = Math.min(minecraft.options.getEffectiveRenderDistance(), MAX_CHUNK_DISTANCE);
		int readCount = 0;
		for (int chunkX = centerX - distance; chunkX <= centerX + distance; chunkX++)
		{
			for (int chunkZ = centerZ - distance; chunkZ <= centerZ + distance; chunkZ++)
			{
				long chunkPos = ((long) chunkX << 32) | (chunkZ & 0xFFFFFFFFL);
				if (bedrock.chunkPositions.contains(chunkPos))
				{
					continue;
				}
				
				LevelChunk chunk = bedrock.level.getChunkSource().getChunkNow(chunkX, chunkZ);
				if (chunk == null || chunk.isEmpty())
				{
					continue;
				}
				
				bedrock.chunkPositions.add(chunkPos);
				bedrock.lastNewChunkMs = nowMs;
				if (isNether)
				{
					readLayer(chunk, chunkX, SeedBedrockSolver.NETHER_FLOOR_Y, chunkZ, bedrock.floor);
					readLayer(chunk, chunkX, SeedBedrockSolver.NETHER_ROOF_Y, chunkZ, bedrock.netherRoof);
				}
				else
				{
					readLayer(chunk, chunkX, SeedBedrockSolver.OVERWORLD_Y, chunkZ, bedrock.floor);
				}
				
				readCount++;
				if (readCount >= MAX_CHUNKS_PER_UPDATE)
				{
					return;
				}
			}
		}
	}
	private static void readLayer(LevelChunk chunk, int chunkX, int y, int chunkZ, LongArrayList positionHashes)
	{
		int sectionIndex = chunk.getSectionIndex(y);
		if (sectionIndex < 0 || sectionIndex >= chunk.getSectionsCount())
		{
			return;
		}
		
		LevelChunkSection section = chunk.getSection(sectionIndex);
		for (int x = 0; x < 16; x++)
		{
			for (int z = 0; z < 16; z++)
			{
				if (section.getBlockState(x, y & 15, z).is(Blocks.BEDROCK))
				{
					positionHashes.add(SeedBedrockSolver.getPositionHash((chunkX << 4) + x, y, (chunkZ << 4) + z));
				}
			}
		}
	}
	
	//endregion
	
	
	
	//=============//
	// calculation //
	//=============//
	//region
	
	private void tryOverworld(LevelBedrock bedrock, List<Long> knownSeeds)
	{
		// more is better if the seed is still missing, but each try only makes sense with a lot of new bedrock 
		int count = bedrock.floor.size();
		if (count < SeedBedrockSolver.MIN_OVERWORLD_COUNT
			|| count < bedrock.triedCount * 4)
		{
			return;
		}
		boolean isFirstTry = (bedrock.triedCount == 0);
		bedrock.triedCount = count;
		
		long[] overworld = bedrock.floor.toLongArray();
		ServerInfo info = this.getServerInfo();
		if (!isFirstTry)
		{
			// from the same level, but with fewer chunks
			info.overworldBedrock.remove(0);
		}
		info.overworldBedrock.add(0, overworld);
		while (info.overworldBedrock.size() > MAX_OVERWORLD_COUNT)
		{
			info.overworldBedrock.remove(info.overworldBedrock.size() - 1);
		}
		
		List<Long> structureSeeds = info.structureSeeds;
		this.start(() ->
		{
			for (long seed : knownSeeds)
			{
				if (SeedBedrockSolver.matchesOverworld(seed, overworld))
				{
					return new Result(OptionalLong.of(seed), Collections.emptyList());
				}
			}
			return new Result(SeedBedrockSolver.findSeed(structureSeeds, overworld), Collections.emptyList());
		});
	}
	
	private void tryNether(LevelBedrock bedrock, long nowMs, List<Long> knownSeeds, @Nullable LongPredicate isSeed)
	{
		int chunkCount = bedrock.chunkPositions.size();
		boolean hasEnoughChunks = chunkCount >= GOOD_NETHER_CHUNK_COUNT
			|| (chunkCount >= MIN_NETHER_CHUNK_COUNT && nowMs - bedrock.lastNewChunkMs > WAIT_FOR_CHUNKS_TIME_IN_MS);
		if (!hasEnoughChunks
			|| chunkCount < bedrock.triedCount * 2)
		{
			return;
		}
		bedrock.triedCount = chunkCount;
		
		long[] floor = bedrock.floor.toLongArray();
		long[] roof = bedrock.netherRoof.toLongArray();
		ServerInfo info = this.getServerInfo();
		ArrayList<long[]> overworlds = new ArrayList<>(info.overworldBedrock);
		int currentRunId = this.runId + 1;
		this.start(() ->
		{
			for (long seed : knownSeeds)
			{
				if (SeedBedrockSolver.matchesNether(seed, floor, roof))
				{
					return new Result(OptionalLong.of(seed), Collections.emptyList());
				}
			}
			if (!SeedBedrockSolver.hasEnoughNetherBedrock(floor, roof))
			{
				return Result.NOTHING;
			}
			
			long startMs = System.currentTimeMillis();
			List<Long> structureSeeds = SeedBedrockSolver.findStructureSeeds(floor, roof, () -> this.runId != currentRunId);
			OptionalLong seed = OptionalLong.empty();
			if (isSeed != null)
			{
				seed = SeedBedrockSolver.findSeed(structureSeeds, isSeed);
			}
			for (int i = 0; i < overworlds.size() && !seed.isPresent(); i++)
			{
				seed = SeedBedrockSolver.findSeed(structureSeeds, overworlds.get(i));
			}
			
			// the seed itself is never logged, people share their logs
			LOGGER.info("Compared the bedrock of ["+chunkCount+"] Nether chunks in ["+(System.currentTimeMillis() - startMs)+"] ms, "
				+ (seed.isPresent() ? "found the seed of this server."
					: structureSeeds.isEmpty() ? "it isn't from a normal Minecraft world."
					: isSeed != null ? "the seed doesn't match what the server sent."
					: "the Overworld is needed to find the seed of this server."));
			return new Result(seed, (seed.isPresent() || isSeed != null) ? Collections.emptyList() : structureSeeds);
		});
	}
	
	private void start(Supplier<Result> calculation)
	{
		this.runId++;
		CompletableFuture<Result> newFuture = new CompletableFuture<>();
		this.future = newFuture;
		Thread thread = new Thread(() ->
		{
			Result result = Result.NOTHING;
			try
			{
				result = calculation.get();
			}
			catch (Throwable e)
			{
				LOGGER.error("Unable to find the seed of this server, error: ["+e.getMessage()+"].", e);
			}
			newFuture.complete(result);
		}, "DH-Seed Finder");
		thread.setDaemon(true);
		thread.setPriority(Thread.MIN_PRIORITY);
		thread.start();
	}
	
	private ServerInfo getServerInfo() { return this.infoByServer.computeIfAbsent(getServerName(), (name) -> new ServerInfo()); }
	static String getServerName()
	{
		ServerData server = Minecraft.getInstance().getCurrentServer();
		return (server != null) ? server.ip : "unknown server";
	}
	
	//endregion
	
}

#endif
