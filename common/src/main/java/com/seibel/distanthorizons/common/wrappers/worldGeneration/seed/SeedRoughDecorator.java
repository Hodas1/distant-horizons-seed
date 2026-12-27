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

#if MC_VER < MC_26_3_0

/** only supported on MC 26.3 and newer */
public class SeedRoughDecorator { }

#else

import com.seibel.distanthorizons.api.enums.worldGeneration.EDhApiDistantGeneratorMode;
import com.seibel.distanthorizons.api.enums.worldGeneration.EDhApiWorldGenerationStep;
import com.seibel.distanthorizons.common.wrappers.block.BlockStateWrapper;
import com.seibel.distanthorizons.common.wrappers.chunk.ChunkWrapper;
import com.seibel.distanthorizons.common.wrappers.worldGeneration.ChunkGenEvent;
import com.seibel.distanthorizons.common.wrappers.worldGeneration.DhChunkGenerator;
import com.seibel.distanthorizons.core.config.Config;
import com.seibel.distanthorizons.core.generation.seedterrain.SeedBuilding;
import com.seibel.distanthorizons.core.pos.DhChunkPos;
import com.seibel.distanthorizons.core.pos.blockPos.DhBlockPos2D;
import com.seibel.distanthorizons.core.util.LodUtil;
import com.seibel.distanthorizons.core.wrapperInterfaces.block.IBlockStateWrapper;
import com.seibel.distanthorizons.core.wrapperInterfaces.chunk.IChunkWrapper;
import com.seibel.distanthorizons.core.wrapperInterfaces.world.IBiomeWrapper;
import com.seibel.distanthorizons.core.wrapperInterfaces.world.IServerLevelWrapper;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Adds simplified trees and structures to rough terrain. <br><br>
 * 
 * How many trees a biome has, how tall they are, and what they're made of
 * is measured from a few chunks of that biome that are fully generated once.
 */
public class SeedRoughDecorator
{
	/** trees at least this wide are drawn, their exact position is random */
	private static final int TREE_WIDTH_IN_BLOCKS = 4;
	/** with wider columns a single tree would look huge, only use them if there's a forest */
	private static final int WIDE_COLUMN_IN_BLOCKS = 8;
	private static final float MIN_WIDE_TREE_SHARE = 0.12f;
	/** with wider columns a building would only be a single large cube */
	private static final int MAX_STRUCTURE_COLUMN_WIDTH_IN_BLOCKS = 4;
	
	/** biomes are measured again somewhere else until this many columns are known */
	private static final int WANTED_COLUMN_COUNT = 768;
	private static final int MAX_MEASURE_COUNT = 3;
	/** measuring next to the last position would only find the same trees again */
	private static final int MIN_MEASURE_DISTANCE_IN_BLOCKS = 128;
	
	
	private final IServerLevelWrapper serverLevelWrapper;
	private final DhChunkGenerator chunkGenerator;
	private final SeedStructures structures;
	private final IBlockStateWrapper snowBlock;
	
	/** a biome looks the same in every level, so this can be kept when reconnecting */
	private static final ConcurrentHashMap<String, BiomeTrees> TREES_BY_BIOME_NAME = new ConcurrentHashMap<>();
	/** faster than always looking up the name */
	private final ConcurrentHashMap<IBiomeWrapper, BiomeTrees> treesByBiome = new ConcurrentHashMap<>();
	private final ConcurrentHashMap<BlockState, IBlockStateWrapper> wrapperByBlock = new ConcurrentHashMap<>();
	
	
	
	public SeedRoughDecorator(IServerLevelWrapper serverLevelWrapper, DhChunkGenerator chunkGenerator, SeedStructures structures)
	{
		this.serverLevelWrapper = serverLevelWrapper;
		this.chunkGenerator = chunkGenerator;
		this.structures = structures;
		this.snowBlock = BlockStateWrapper.getSnowBlockStateWrapper(serverLevelWrapper);
	}
	
	
	
	//============//
	// decorating //
	//============//
	//region
	
	public List<SeedBuilding> getBuildings(int minBlockX, int minBlockZ, int columnWidth, int widthInColumns)
	{
		if (columnWidth > MAX_STRUCTURE_COLUMN_WIDTH_IN_BLOCKS
			|| !Config.Client.SeedTerrain.farStructures.get())
		{
			return Collections.emptyList();
		}
		return this.structures.getBuildings(minBlockX, minBlockZ, columnWidth * widthInColumns, null);
	}
	
	/** 
	 * @param surfaceHeight relative to the bottom of the level, the first position above the ground or water
	 * @param decoration will be filled with what should be put on top of the given column
	 */
	public void decorate(
		int blockX, int blockZ, int columnWidth,
		int surfaceHeight, boolean underwater, IBiomeWrapper biome,
		List<SeedBuilding> buildings, Decoration decoration)
	{
		decoration.clear();
		
		int levelMinY = this.serverLevelWrapper.getMinHeight();
		int centerX = blockX + (columnWidth / 2);
		int centerZ = blockZ + (columnWidth / 2);
		for (int i = 0; i < buildings.size(); i++)
		{
			SeedBuilding building = buildings.get(i);
			if (!building.containsColumn(centerX, centerZ))
			{
				continue;
			}
			
			int roofTop = building.getRoofTop(centerX, centerZ, surfaceHeight + levelMinY) - levelMinY;
			if (roofTop <= Math.max(surfaceHeight, decoration.top))
			{
				continue;
			}
			
			decoration.lowerBlock = building.wallBlock;
			decoration.upperBlock = building.roofBlock;
			decoration.lowerTop = Math.max(Math.min(building.getWallTop(surfaceHeight + levelMinY) - levelMinY, roofTop), surfaceHeight);
			decoration.top = roofTop;
		}
		if (decoration.top > 0)
		{
			return;
		}
		
		
		if (underwater
			|| surfaceHeight <= 0
			|| !Config.Client.SeedTerrain.distantTrees.get())
		{
			return;
		}
		
		BiomeTrees trees = this.getTrees(biome, blockX, blockZ);
		if (trees.leaves == null
			|| (columnWidth >= WIDE_COLUMN_IN_BLOCKS && trees.share < MIN_WIDE_TREE_SHARE))
		{
			return;
		}
		
		int treeWidth = Math.max(columnWidth, TREE_WIDTH_IN_BLOCKS);
		long random = hash(Math.floorDiv(blockX, treeWidth), Math.floorDiv(blockZ, treeWidth));
		if ((random & 0xFFFF) / 65536f >= trees.share)
		{
			return;
		}
		
		// between 75% and 125% of the average height
		float heightMultiplier = 0.75f + (((random >>> 16) & 0xFF) / 255f * 0.5f);
		int height = Math.max(2, Math.round(trees.height * heightMultiplier));
		decoration.lowerBlock = this.wrap(trees.leaves);
		decoration.lowerTop = surfaceHeight + height;
		decoration.top = decoration.lowerTop;
		if (biome.isColdBiome())
		{
			decoration.upperBlock = this.snowBlock;
			decoration.top += 1;
		}
	}
	
	private IBlockStateWrapper wrap(BlockState block)
	{ return this.wrapperByBlock.computeIfAbsent(block, (key) -> BlockStateWrapper.fromBlockState(key, this.serverLevelWrapper)); }
	
	/** the same position always has to give the same result, no matter which section it's in */
	private static long hash(int x, int z)
	{
		long value = (x * 0x9E3779B97F4A7C15L) ^ (z * 0xC2B2AE3D27D4EB4FL);
		value = (value ^ (value >>> 30)) * 0xBF58476D1CE4E5B9L;
		value = (value ^ (value >>> 27)) * 0x94D049BB133111EBL;
		return value ^ (value >>> 31);
	}
	
	//endregion
	
	
	
	//=================//
	// measuring trees //
	//=================//
	//region
	
	private BiomeTrees getTrees(IBiomeWrapper biome, int blockX, int blockZ)
	{
		BiomeTrees trees = this.treesByBiome.computeIfAbsent(biome, (key) -> TREES_BY_BIOME_NAME.computeIfAbsent(key.getSerialString(), (name) -> new BiomeTrees()));
		if (trees.done || !trees.canMeasureAt(blockX, blockZ))
		{
			return trees;
		}
		
		// only one thread should measure each biome
		synchronized (trees)
		{
			if (!trees.done && trees.canMeasureAt(blockX, blockZ))
			{
				trees.measureCount++;
				trees.lastMeasureX = blockX;
				trees.lastMeasureZ = blockZ;
				this.measureChunks(biome, trees, blockX, blockZ);
				trees.update();
				trees.done = trees.columnCount >= WANTED_COLUMN_COUNT 
					|| trees.measureCount >= MAX_MEASURE_COUNT;
			}
		}
		return trees;
	}
	private void measureChunks(IBiomeWrapper biome, BiomeTrees trees, int blockX, int blockZ)
	{
		DhChunkPos centerChunkPos = new DhChunkPos(new DhBlockPos2D(blockX, blockZ));
		ChunkGenEvent genEvent = new ChunkGenEvent(
			new DhChunkPos(centerChunkPos.getX() - 1, centerChunkPos.getZ() - 1), 4,
			this.chunkGenerator,
			EDhApiDistantGeneratorMode.FEATURES, EDhApiWorldGenerationStep.FEATURES,
			/*loadChunksFromDisk*/ false,
			(IChunkWrapper chunkWrapper) -> measureChunk((ChunkWrapper) chunkWrapper, biome, trees));
		this.chunkGenerator.generateChunks(genEvent);
	}
	private static void measureChunk(ChunkWrapper chunkWrapper, IBiomeWrapper biome, BiomeTrees trees)
	{
		ChunkAccess chunk = chunkWrapper.getChunk();
		int minY = chunkWrapper.getInclusiveMinBuildHeight();
		int maxY = chunkWrapper.getMaxNonEmptyHeight();
		
		BlockPos.MutableBlockPos blockPos = new BlockPos.MutableBlockPos();
		for (int x = 0; x < LodUtil.CHUNK_WIDTH; x++)
		{
			for (int z = 0; z < LodUtil.CHUNK_WIDTH; z++)
			{
				// from the top down until there's something that isn't part of a tree
				int treeTopY = Integer.MIN_VALUE;
				BlockState leaves = null;
				BlockState ground = null;
				int y = maxY;
				for (; y >= minY; y--)
				{
					BlockState block = chunk.getBlockState(blockPos.set(chunkWrapper.getMinBlockX() + x, y, chunkWrapper.getMinBlockZ() + z));
					boolean isLeaves = isLeaves(block);
					if (isLeaves || block.is(BlockTags.LOGS))
					{
						treeTopY = Math.max(treeTopY, y);
						if (isLeaves && leaves == null)
						{
							leaves = block;
						}
						continue;
					}
					
					// ignore grass, flowers, snow layers, etc.
					if (!block.isAir()
						&& (block.isSolidRender() || !block.getFluidState().isEmpty()))
					{
						ground = block;
						break;
					}
				}
				
				if (ground == null
					|| !ground.getFluidState().isEmpty()
					|| !biome.equals(chunkWrapper.getBiome(x, y, z)))
				{
					continue;
				}
				
				trees.columnCount++;
				// bushes aren't trees
				if (leaves != null
					&& treeTopY - y >= 3)
				{
					trees.treeColumnCount++;
					trees.heightSum += treeTopY - y;
					trees.countByLeaves.merge(leaves.getBlock().defaultBlockState(), 1, Integer::sum);
				}
			}
		}
	}
	private static boolean isLeaves(BlockState block)
	{
		return block.is(BlockTags.LEAVES)
			|| block.is(Blocks.RED_MUSHROOM_BLOCK)
			|| block.is(Blocks.BROWN_MUSHROOM_BLOCK);
	}
	
	//endregion
	
	
	
	//================//
	// helper classes //
	//================//
	//region
	
	private static class BiomeTrees
	{
		public volatile int measureCount = 0;
		public int columnCount = 0;
		public int treeColumnCount = 0;
		public long heightSum = 0;
		public final HashMap<BlockState, Integer> countByLeaves = new HashMap<>();
		
		public volatile int lastMeasureX = 0;
		public volatile int lastMeasureZ = 0;
		
		public volatile boolean done = false;
		
		/** 0 - 1, how much of the biome is covered by trees */
		public volatile float share = 0;
		/** average, in blocks */
		public volatile float height = 0;
		/** null if there are no trees */
		@Nullable
		public volatile BlockState leaves = null;
		
		public boolean canMeasureAt(int blockX, int blockZ)
		{
			return this.measureCount == 0
				|| Math.abs(blockX - this.lastMeasureX) >= MIN_MEASURE_DISTANCE_IN_BLOCKS
				|| Math.abs(blockZ - this.lastMeasureZ) >= MIN_MEASURE_DISTANCE_IN_BLOCKS;
		}
		
		public void update()
		{
			if (this.treeColumnCount == 0)
			{
				return;
			}
			
			BlockState mostCommonLeaves = Collections.max(this.countByLeaves.entrySet(), Map.Entry.comparingByValue()).getKey();
			this.share = (float) this.treeColumnCount / this.columnCount;
			this.height = (float) this.heightSum / this.treeColumnCount;
			this.leaves = mostCommonLeaves;
		}
	}
	
	/** All positions are relative to the bottom of the level */
	public static class Decoration
	{
		/** from the surface to {@link Decoration#lowerTop} */
		public IBlockStateWrapper lowerBlock;
		public int lowerTop;
		/** from {@link Decoration#lowerTop} to {@link Decoration#top}, null if there's only one block */
		public IBlockStateWrapper upperBlock;
		/** 0 if there's nothing here */
		public int top;
		
		public void clear()
		{
			this.lowerBlock = null;
			this.upperBlock = null;
			this.lowerTop = 0;
			this.top = 0;
		}
	}
	
	//endregion
	
	
	
}

#endif
