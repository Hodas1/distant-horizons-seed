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

#if !(MC_VER == MC_1_21_1 || MC_VER == MC_1_21_11 || MC_VER >= MC_26_2_0)

/** only needed where {@link SeedFinder} is supported, or where servers don't send a hash of their seed */
public class SeedMatcher { }

#else

import com.seibel.distanthorizons.core.generation.seedterrain.SeedBiomeTable;
import com.seibel.distanthorizons.core.generation.seedterrain.SeedSurface;
import com.seibel.distanthorizons.core.generation.seedterrain.SeedTerrainSolver;
import com.seibel.distanthorizons.core.logging.DhLogger;
import com.seibel.distanthorizons.core.logging.DhLoggerBuilder;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.Heightmap;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalLong;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;

/**
 * As of MC 26.4 servers don't send a hash of their seed anymore. <br>
 * Instead the first chunks the server sent are compared with
 * what each of the player's configured seeds would look like there. <br><br>
 *
 * Also used for the seeds from {@link SeedFinder}, those are right
 * but the server could still have a different world generation.
 */
public class SeedMatcher
{
	private static final DhLogger LOGGER = new DhLoggerBuilder().build();
	
	private static final int MAX_CHUNK_DISTANCE = 8;
	private static final int MIN_CHUNK_COUNT = 24;
	/** in blocks */
	private static final int SAMPLE_STEP = 8;
	
	private static final int MAX_HEIGHT_DIFFERENCE = 2;
	/** Minecraft moves the edge of each biome by a few blocks */
	private static final double MIN_BIOME_SHARE = 0.85;
	/** lower since players can build and trees or caves may hide the ground */
	private static final double MIN_HEIGHT_SHARE = 0.6;
	/** enough to notice a different world generation, even if there are a lot of buildings */
	private static final double MIN_HEIGHT_SHARE_OF_FOUND_SEEDS = 0.4;
	/** more chunks won't help if it's worse than this */
	private static final double HOPELESS_BIOME_SHARE = 0.5;
	
	private static final long RETRY_TIME_IN_MS = 1_000L;
	private static final long MAX_WAIT_TIME_IN_MS = 15_000L;
	
	private final ClientLevel level;
	private final List<Long> seeds;
	private final SeedBiomeTable biomeTable;
	private final Function<String, InputStream> gameFiles;
	private final double minHeightShare;
	private final long startMs = System.currentTimeMillis();
	
	private final ArrayList<Candidate> candidates = new ArrayList<>();
	private CompletableFuture<Result> future = null;
	private long lastTryMs = 0L;
	private Result result = null;
	
	
	
	/** @param isFoundSeed true if the seed is from {@link SeedFinder} */
	public SeedMatcher(ClientLevel level, List<Long> seeds, boolean isFoundSeed, SeedBiomeTable biomeTable, Function<String, InputStream> gameFiles)
	{
		this.level = level;
		this.seeds = seeds;
		this.biomeTable = biomeTable;
		this.gameFiles = gameFiles;
		this.minHeightShare = isFoundSeed ? MIN_HEIGHT_SHARE_OF_FOUND_SEEDS : MIN_HEIGHT_SHARE;
	}
	
	
	
	public ClientLevel getLevel() { return this.level; }
	
	/** Empty if none of the seeds match or if {@link SeedMatcher#update()} hasn't returned true yet. */
	public OptionalLong getSeed() { return (this.result != null) ? this.result.seed : OptionalLong.empty(); }
	
	/** 
	 * Should be called regularly on the render thread, the slow part is done on a different thread. 
	 * @return true when finished
	 */
	public boolean update()
	{
		if (this.result != null)
		{
			return true;
		}
		
		long nowMs = System.currentTimeMillis();
		if (this.future != null)
		{
			if (!this.future.isDone())
			{
				return false;
			}
			
			Result newResult = this.future.join();
			this.future = null;
			if (newResult.isFinal)
			{
				this.result = newResult;
				return true;
			}
		}
		
		if (nowMs - this.startMs > MAX_WAIT_TIME_IN_MS)
		{
			LOGGER.info("None of the configured seeds match this world.");
			this.result = new Result(OptionalLong.empty(), true);
			return true;
		}
		
		if (nowMs - this.lastTryMs >= RETRY_TIME_IN_MS)
		{
			this.lastTryMs = nowMs;
			ArrayList<Sample> samples = this.createSamples();
			if (!samples.isEmpty())
			{
				this.future = CompletableFuture.supplyAsync(() -> this.compare(samples));
			}
		}
		return false;
	}
	
	/** @return empty if there aren't enough chunks */
	private ArrayList<Sample> createSamples()
	{
		ArrayList<Sample> samples = new ArrayList<>();
		Entity camera = Minecraft.getInstance().getCameraEntity();
		if (camera == null)
		{
			return samples;
		}
		
		int chunkCount = 0;
		int centerX = camera.getBlockX() >> 4;
		int centerZ = camera.getBlockZ() >> 4;
		BlockPos.MutableBlockPos blockPos = new BlockPos.MutableBlockPos();
		for (int chunkX = centerX - MAX_CHUNK_DISTANCE; chunkX <= centerX + MAX_CHUNK_DISTANCE; chunkX++)
		{
			for (int chunkZ = centerZ - MAX_CHUNK_DISTANCE; chunkZ <= centerZ + MAX_CHUNK_DISTANCE; chunkZ++)
			{
				LevelChunk chunk = this.level.getChunkSource().getChunk(chunkX, chunkZ, ChunkStatus.FULL, false);
				if (chunk == null || chunk.isEmpty())
				{
					continue;
				}
				
				chunkCount++;
				for (int x = 0; x < 16; x += SAMPLE_STEP)
				{
					for (int z = 0; z < 16; z += SAMPLE_STEP)
					{
						int blockX = (chunkX << 4) + x;
						int blockZ = (chunkZ << 4) + z;
						int groundTopY = this.findGroundTopY(chunk, blockPos, blockX, blockZ);
						String biomeName = chunk
							#if MC_VER <= MC_26_3_0
							.getNoiseBiome(blockX >> 2, groundTopY >> 2, blockZ >> 2)
							#else
							.getBiome(blockX, groundTopY, blockZ)
							#endif
							.unwrapKey().map((key) -> key#if MC_VER <= MC_1_21_10 .location() #else .identifier() #endif.toString()).orElse("");
						samples.add(new Sample(blockX, blockZ, groundTopY, biomeName));
					}
				}
			}
		}
		
		if (chunkCount < MIN_CHUNK_COUNT)
		{
			samples.clear();
		}
		return samples;
	}
	/** ignores plants, trees, and water */
	private int findGroundTopY(LevelChunk chunk, BlockPos.MutableBlockPos blockPos, int blockX, int blockZ)
	{
		int y = chunk.getHeight(Heightmap.Types.WORLD_SURFACE, blockX & 15, blockZ & 15);
		for (; y > this.level.#if MC_VER < MC_1_21_3 getMinBuildHeight() #else getMinY() #endif; y--)
		{
			BlockState blockState = chunk.getBlockState(blockPos.set(blockX, y, blockZ));
			if (blockState.isSolidRender(#if MC_VER < MC_1_21_3 this.level, blockPos #endif) && !blockState.is(BlockTags.LEAVES) && !blockState.is(BlockTags.LOGS))
			{
				break;
			}
		}
		return y + 1;
	}
	
	/** @return the seed with the most similar terrain */
	private synchronized Result compare(List<Sample> samples)
	{
		try
		{
			if (this.candidates.isEmpty())
			{
				for (long seed : this.seeds)
				{
					this.candidates.add(new Candidate(seed, new SeedTerrainSolver(seed, this.gameFiles), this.biomeTable));
				}
			}
			
			Candidate bestCandidate = null;
			double bestBiomeShare = 0.0;
			double bestHeightShare = 0.0;
			for (Candidate candidate : this.candidates)
			{
				int sameBiomeCount = 0;
				int sameHeightCount = 0;
				for (Sample sample : samples)
				{
					if (sample.biomeName.equals(candidate.surface.getBiomeName(sample.blockX, sample.blockZ)))
					{
						sameBiomeCount++;
					}
					if (Math.abs(sample.groundTopY - candidate.surface.getGroundTopY(sample.blockX, sample.blockZ)) <= MAX_HEIGHT_DIFFERENCE)
					{
						sameHeightCount++;
					}
				}
				
				double biomeShare = sameBiomeCount / (double) samples.size();
				double heightShare = sameHeightCount / (double) samples.size();
				if (bestCandidate == null || biomeShare + heightShare > bestBiomeShare + bestHeightShare)
				{
					bestCandidate = candidate;
					bestBiomeShare = biomeShare;
					bestHeightShare = heightShare;
				}
			}
			
			boolean matches = bestCandidate != null && bestBiomeShare >= MIN_BIOME_SHARE && bestHeightShare >= this.minHeightShare;
			LOGGER.info("Compared ["+samples.size()+"] positions with ["+this.candidates.size()+"] configured seeds, "
				+ "best result: ["+Math.round(bestBiomeShare * 100)+"%] same biomes, ["+Math.round(bestHeightShare * 100)+"%] same heights, "
				+ (matches ? "the seed matches." : "not enough."));
			return new Result(matches ? OptionalLong.of(bestCandidate.seed) : OptionalLong.empty(), matches || bestBiomeShare < HOPELESS_BIOME_SHARE);
		}
		catch (Exception e)
		{
			LOGGER.error("Unable to compare the configured seeds with this world, error: ["+e.getMessage()+"].", e);
			return new Result(OptionalLong.empty(), true);
		}
	}
	
	
	
	//================//
	// helper classes //
	//================//
	
	private static class Candidate
	{
		final long seed;
		final SeedSurface surface;
		
		Candidate(long seed, SeedTerrainSolver solver, SeedBiomeTable biomeTable)
		{
			this.seed = seed;
			this.surface = new SeedSurface(solver, biomeTable);
		}
	}
	
	private static class Sample
	{
		final int blockX;
		final int blockZ;
		final int groundTopY;
		final String biomeName;
		
		Sample(int blockX, int blockZ, int groundTopY, String biomeName)
		{
			this.blockX = blockX;
			this.blockZ = blockZ;
			this.groundTopY = groundTopY;
			this.biomeName = biomeName;
		}
	}
	
	private static class Result
	{
		final OptionalLong seed;
		/** false if it should be tried again with more chunks */
		final boolean isFinal;
		
		Result(OptionalLong seed, boolean isFinal)
		{
			this.seed = seed;
			this.isFinal = isFinal;
		}
	}
	
}

#endif
