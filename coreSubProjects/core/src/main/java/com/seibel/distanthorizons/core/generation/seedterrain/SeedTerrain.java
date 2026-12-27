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

package com.seibel.distanthorizons.core.generation.seedterrain;

import com.seibel.distanthorizons.api.enums.config.EDhApiWorldCompressionMode;
import com.seibel.distanthorizons.api.enums.worldGeneration.EDhApiWorldGenerationStep;
import com.seibel.distanthorizons.core.config.Config;
import com.seibel.distanthorizons.core.dataObjects.fullData.sources.FullDataSourceV2;
import com.seibel.distanthorizons.core.dataObjects.render.bufferBuilding.LodQuadBuilder;
import com.seibel.distanthorizons.core.dependencyInjection.SingletonInjector;
import com.seibel.distanthorizons.core.enums.EDhDirection;
import com.seibel.distanthorizons.core.logging.DhLogger;
import com.seibel.distanthorizons.core.logging.DhLoggerBuilder;
import com.seibel.distanthorizons.core.pos.DhSectionPos;
import com.seibel.distanthorizons.core.util.FullDataPointUtil;
import com.seibel.distanthorizons.core.util.LodUtil;
import com.seibel.distanthorizons.core.util.WorldGenUtil;
import com.seibel.distanthorizons.core.util.objects.DataCorruptedException;
import com.seibel.distanthorizons.core.wrapperInterfaces.IVersionConstants;
import com.seibel.distanthorizons.core.wrapperInterfaces.IWrapperFactory;
import com.seibel.distanthorizons.core.wrapperInterfaces.block.IBlockStateWrapper;
import com.seibel.distanthorizons.core.wrapperInterfaces.world.IBiomeWrapper;
import com.seibel.distanthorizons.core.wrapperInterfaces.world.IClientLevelWrapper;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.function.LongConsumer;

/**
 * Overworld terrain that is calculated from the seed whenever it's needed. <br><br>
 *
 * Calculating a section is faster than loading it from the disk,
 * so it's never saved and changing the detail level means calculating it again.
 */
public final class SeedTerrain implements ISeedTerrain
{
	private static final DhLogger LOGGER = new DhLoggerBuilder().build();
	private static final IWrapperFactory WRAPPER_FACTORY = SingletonInjector.INSTANCE.get(IWrapperFactory.class);
	
	private static final int WIDTH = FullDataSourceV2.WIDTH;
	/** the Y above the highest water block */
	static final int WATER_TOP_Y = SeedTerrainSolver.SEA_LEVEL;
	/** the range for the height where snow starts */
	private static final float SNOW_NOISE_STRENGTH = 8.0f;
	/** steeper ground is made of different blocks, in blocks per block */
	static final float STEEP_SLOPE = 1.2f;
	/** columns with less finished terrain than this are replaced */
	private static final byte MIN_STORED_STEP = EDhApiWorldGenerationStep.FEATURES.value;
	
	private final SeedBuildingCache buildingCache;
	/** null if nothing should be saved */
	@Nullable
	private final SeedTerrainCache savedTerrain;
	final SeedTerrainSolver solver;
	final SeedBiomeTable biomeTable;
	final SeedClayBands clayBands;
	private final SeedNoise.Octave patchNoise;
	
	final IClientLevelWrapper levelWrapper;
	private final int minY;
	private final int maxY;
	
	/** indexed by the biomes in {@link SeedTerrain#biomeTable} */
	final IBiomeWrapper[] biomes;
	final Look[] looks;
	final IBlockStateWrapper[] blocks;
	/** the first one of {@link SeedClayBands#BLOCK_NAMES} in {@link SeedTerrain#blocks} */
	final int firstBandBlock;
	/** index in {@link SeedTerrain#blocks} */
	final int dirtBlock;
	/** used in a mix instead of a normal block index */
	static final int BANDS = -1;
	
	
	
	/** The same as {@link SeedBiomeLook} but with the level's blocks */
	static final class Look
	{
		SeedBiomeLook look;
		Mix ground;
		Mix low;
		Mix steep;
		Mix floor;
		Mix water;
		@Nullable
		Mix leaves;
		/** the lower part of grass blocks is dirt */
		boolean hasDirtSides;
	}
	
	/** Blocks and how common they are */
	static final class Mix
	{
		/** indexes for {@link SeedTerrain#blocks} or {@link SeedTerrain#BANDS} */
		int[] blocks;
		float[] shares;
		
		/** @param random between 0 and 1 */
		int pick(float random)
		{
			for (int i = 0; i < this.blocks.length - 1; i++)
			{
				random -= this.shares[i];
				if (random < 0.0f)
				{
					return this.blocks[i];
				}
			}
			return this.blocks[this.blocks.length - 1];
		}
	}
	
	/** Everything that's calculated for an area, can be re-used. */
	static final class Area
	{
		final SeedTerrainSolver.Grid grid = new SeedTerrainSolver.Grid();
		final SeedNoise.Row row = new SeedNoise.Row();
		/** between 0 and 1, nearby columns have similar values */
		float[] patch = new float[0];
		int[] biome = new int[0];
	}
	private final ThreadLocal<Area> areaRef = ThreadLocal.withInitial(Area::new);
	
	
	
	//=============//
	// constructor //
	//=============//
	//region
	
	/** 
	 * @param structureFinder if null the terrain won't have any structures 
	 * @param saveFolder if null everything is calculated again after joining
	 */
	public SeedTerrain(
		IClientLevelWrapper levelWrapper, long seed, SeedTerrainSolver solver, SeedBiomeTable biomeTable, 
		@Nullable ISeedStructureFinder structureFinder, @Nullable File saveFolder)
	{
		if (saveFolder != null)
		{
			// biomes are saved as indexes, so the order is important
			String description = SingletonInjector.INSTANCE.get(IVersionConstants.class).getMinecraftVersion() + "|" + String.join(",", biomeTable.getBiomeNames());
			this.savedTerrain = new SeedTerrainCache(saveFolder, SeedTerrainCache.createKey(seed, description));
		}
		else
		{
			this.savedTerrain = null;
		}
		this.buildingCache = new SeedBuildingCache(structureFinder, this.savedTerrain,
			(name) -> WRAPPER_FACTORY.deserializeBlockStateWrapperOrGetDefault(name, levelWrapper));
		this.levelWrapper = levelWrapper;
		this.solver = solver;
		this.biomeTable = biomeTable;
		this.clayBands = new SeedClayBands(seed);
		this.patchNoise = new SeedNoise.Octave(SeedNoise.Random.fromSeed(seed).fork().fromName("distanthorizons:patch"));
		this.minY = levelWrapper.getMinHeight();
		this.maxY = levelWrapper.getMaxHeight();
		
		String[] biomeNames = biomeTable.getBiomeNames();
		SeedBiomeLook[] biomeLooks = SeedBiomeLook.load(biomeNames);
		
		HashMap<String, Integer> indexByName = new HashMap<>();
		ArrayList<IBlockStateWrapper> blockList = new ArrayList<>();
		this.firstBandBlock = 0;
		for (String name : SeedClayBands.BLOCK_NAMES)
		{
			this.addBlock(name, indexByName, blockList);
		}
		
		this.dirtBlock = this.addBlock("dirt", indexByName, blockList);
		
		this.biomes = new IBiomeWrapper[biomeNames.length];
		this.looks = new Look[biomeNames.length];
		for (int i = 0; i < biomeNames.length; i++)
		{
			this.biomes[i] = WRAPPER_FACTORY.deserializeBiomeWrapperOrGetDefault(biomeNames[i], levelWrapper);
			
			Look look = new Look();
			look.look = biomeLooks[i];
			look.ground = this.createMix(biomeLooks[i].ground, indexByName, blockList);
			look.low = this.createMix(biomeLooks[i].low, indexByName, blockList);
			look.steep = this.createMix(biomeLooks[i].steep, indexByName, blockList);
			look.floor = this.createMix(biomeLooks[i].floor, indexByName, blockList);
			look.water = this.createMix(biomeLooks[i].water, indexByName, blockList);
			look.leaves = (biomeLooks[i].leaves != null) ? this.createMix(biomeLooks[i].leaves, indexByName, blockList) : null;
			look.hasDirtSides = biomeLooks[i].ground.names[0].equals("grass_block");
			this.looks[i] = look;
		}
		this.blocks = blockList.toArray(new IBlockStateWrapper[0]);
	}
	private Mix createMix(SeedBiomeLook.BlockMix blockMix, HashMap<String, Integer> indexByName, ArrayList<IBlockStateWrapper> blockList)
	{
		Mix mix = new Mix();
		mix.shares = blockMix.shares;
		mix.blocks = new int[blockMix.names.length];
		for (int i = 0; i < mix.blocks.length; i++)
		{
			mix.blocks[i] = blockMix.names[i].equals(SeedBiomeLook.CLAY_BANDS) ? BANDS : this.addBlock(blockMix.names[i], indexByName, blockList);
		}
		return mix;
	}
	private int addBlock(String name, HashMap<String, Integer> indexByName, ArrayList<IBlockStateWrapper> blockList)
	{
		Integer index = indexByName.get(name);
		if (index != null)
		{
			return index;
		}
		
		IBlockStateWrapper block = name.equals("water") 
			? WRAPPER_FACTORY.getWaterBlockStateWrapper(this.levelWrapper)
			: WRAPPER_FACTORY.deserializeBlockStateWrapperOrGetDefault("minecraft:" + name, this.levelWrapper);
		if (block.isAir())
		{
			LOGGER.warn("Unknown block [" + name + "], using stone instead.");
			block = WRAPPER_FACTORY.deserializeBlockStateWrapperOrGetDefault("minecraft:stone", this.levelWrapper);
		}
		blockList.add(block);
		indexByName.put(name, blockList.size() - 1);
		return blockList.size() - 1;
	}
	
	//endregion
	
	
	
	//=============//
	// calculating //
	//=============//
	//region
	
	Area calculate(int minBlockX, int minBlockZ, int step, int sizeX, int sizeZ)
	{
		Area area = this.getArea(sizeX * sizeZ);
		this.solve(area, minBlockX, minBlockZ, step, sizeX, sizeZ);
		this.calculatePatches(area, minBlockX, minBlockZ, step, sizeX, sizeZ);
		return area;
	}
	/** 
	 * The same for a whole section, which is only calculated if it wasn't saved yet. 
	 * @param width in columns, only one width can be used
	 */
	Area calculateSection(long pos, int minBlockX, int minBlockZ, int step, int width)
	{
		int size = width * width;
		Area area = this.getArea(size);
		if (this.savedTerrain == null)
		{
			this.solve(area, minBlockX, minBlockZ, step, width, width);
		}
		else if (!this.savedTerrain.loadTerrain(pos, step, area.grid.height, area.biome, size))
		{
			this.solve(area, minBlockX, minBlockZ, step, width, width);
			SeedTerrainCache.roundHeights(area.grid.height, size, step);
			this.savedTerrain.saveTerrain(pos, step, area.grid.height, area.biome, size);
		}
		this.calculatePatches(area, minBlockX, minBlockZ, step, width, width);
		return area;
	}
	
	private Area getArea(int size)
	{
		Area area = this.areaRef.get();
		area.grid.ensureCapacity(size);
		if (area.patch.length < size)
		{
			area.patch = new float[size];
			area.biome = new int[size];
		}
		return area;
	}
	/** calculates the height and the biome of each column */
	private void solve(Area area, int minBlockX, int minBlockZ, int step, int sizeX, int sizeZ)
	{
		SeedTerrainSolver.Grid grid = area.grid;
		this.solver.solve(grid, minBlockX, minBlockZ, step, sizeX, sizeZ);
		for (int i = 0; i < sizeX * sizeZ; i++)
		{
			area.biome[i] = this.biomeTable.getBiome(grid.temperature[i], grid.vegetation[i], grid.continents[i], grid.erosion[i], grid.ridges[i]);
		}
	}
	private void calculatePatches(Area area, int minBlockX, int minBlockZ, int step, int sizeX, int sizeZ)
	{
		int size = sizeX * sizeZ;
		Arrays.fill(area.patch, 0, size, 0.0f);
		double frequency = 1.0 / Math.max(24, step * 2);
		this.patchNoise.addSlice(area.patch, sizeX, sizeZ, minBlockX * frequency, minBlockZ * frequency, step * frequency, 1.0f, area.row);
		
		for (int i = 0; i < size; i++)
		{
			// the values of the noise are somewhat normally distributed, but all the blocks should be as common as intended
			area.patch[i] = 1.0f / (1.0f + (float) Math.exp(area.patch[i] * -6.0f));
		}
	}
	
	/** @param patch see {@link Area#patch} */
	static boolean isSnowy(SeedBiomeLook look, int topY, float patch)
	{
		return look.snowMinY != SeedBiomeLook.NO_SNOW
			&& topY >= look.snowMinY + (patch - 0.5f) * 2.0f * SNOW_NOISE_STRENGTH;
	}
	
	/** @param topY the Y above the block */
	int pickGroundBlock(Look look, int topY, boolean steep, float patch)
	{
		Mix mix;
		if (topY <= WATER_TOP_Y - 1)
		{
			mix = look.floor;
		}
		else if (steep)
		{
			mix = look.steep;
		}
		else
		{
			mix = (topY < SeedBiomeLook.LOW_MAX_Y) ? look.low : look.ground;
		}
		int block = mix.pick(patch);
		return (block == BANDS) ? this.firstBandBlock + this.clayBands.get(topY - 1) : block;
	}
	
	/** @return the buildings at this position, an empty list if they aren't known yet */
	List<SeedBuilding> getBuildings(long pos)
	{
		return Config.Client.SeedTerrain.farStructures.get()
			? this.buildingCache.get(pos)
			: Collections.emptyList();
	}
	@Override
	public void setBuildingListener(LongConsumer listener) { this.buildingCache.onBuildingsFound = listener; }
	
	@Override
	public void close()
	{
		this.buildingCache.close();
		if (this.savedTerrain != null)
		{
			this.savedTerrain.close();
		}
	}
	
	public static boolean showTrees() { return Config.Client.SeedTerrain.distantTrees.get(); }
	
	/** @return between 0 and 1, only depends on the position */
	static float random(int x, int z, int salt)
	{
		long value = (x * 0x9E3779B97F4A7C15L) ^ (z * 0xC2B2AE3D27D4EB4FL) ^ (salt * 0x165667B19E3779F9L);
		value = (value ^ (value >>> 30)) * 0xBF58476D1CE4E5B9L;
		value = (value ^ (value >>> 27)) * 0x94D049BB133111EBL;
		return ((value ^ (value >>> 31)) & 0xFFFFFF) / (float) 0x1000000;
	}
	
	//endregion
	
	
	
	//=========//
	// columns //
	//=========//
	//region
	
	public static boolean isMissing(FullDataSourceV2 dataSource, int index)
	{
		return dataSource.dataPoints[index].isEmpty()
			|| !isFinished(dataSource.columnGenerationSteps.getByte(index));
	}
	/** @return true if this terrain is better than what can be calculated from the seed */
	public static boolean isFinished(byte generationStep) { return generationStep >= MIN_STORED_STEP; }
	
	@Override
	public void fillMissingColumns(FullDataSourceV2 dataSource, @Nullable EDhDirection side)
	{
		int minX = (side == EDhDirection.EAST) ? WIDTH - 1 : 0;
		int maxX = (side == EDhDirection.WEST) ? 0 : WIDTH - 1;
		int minZ = (side == EDhDirection.SOUTH) ? WIDTH - 1 : 0;
		int maxZ = (side == EDhDirection.NORTH) ? 0 : WIDTH - 1;
		int sizeX = maxX - minX + 1;
		int sizeZ = maxZ - minZ + 1;
		
		boolean anyMissing = false;
		for (int x = minX; x <= maxX && !anyMissing; x++)
		{
			for (int z = minZ; z <= maxZ && !anyMissing; z++)
			{
				anyMissing = isMissing(dataSource, FullDataSourceV2.relativePosToIndex(x, z));
			}
		}
		if (!anyMissing)
		{
			return;
		}
		
		
		
		byte detailLevel = dataSource.getDataDetailLevel();
		int step = 1 << detailLevel;
		int minBlockX = DhSectionPos.getMinCornerBlockX(dataSource.getPos()) + minX * step + step / 2;
		int minBlockZ = DhSectionPos.getMinCornerBlockZ(dataSource.getPos()) + minZ * step + step / 2;
		Area area = this.calculate(minBlockX, minBlockZ, step, sizeX, sizeZ);
		float[] height = area.grid.height;
		boolean showTrees = showTrees();
		
		List<SeedBuilding> buildings = (side == null) ? this.getBuildings(dataSource.getPos()) : Collections.emptyList();
		
		// looking up IDs is slow
		HashMap<Long, Integer> idByBlockAndBiome = new HashMap<>();
		IBlockStateWrapper air = WRAPPER_FACTORY.getAirBlockStateWrapper();
		IBlockStateWrapper snow = WRAPPER_FACTORY.deserializeBlockStateWrapperOrGetDefault("minecraft:snow_block", this.levelWrapper);
		
		for (int x = minX; x <= maxX; x++)
		{
			for (int z = minZ; z <= maxZ; z++)
			{
				int columnIndex = FullDataSourceV2.relativePosToIndex(x, z);
				if (!isMissing(dataSource, columnIndex))
				{
					continue;
				}
				
				int index = (x - minX) * sizeZ + (z - minZ);
				int biome = area.biome[index];
				Look look = this.looks[biome];
				float patch = area.patch[index];
				int blockX = minBlockX + (x - minX) * step;
				int blockZ = minBlockZ + (z - minZ) * step;
				int topY = Math.max(this.minY + 1, Math.min(this.maxY - 1, (int) Math.ceil(height[index])));
				
				float slope = 0.0f;
				if (x > minX)
				{
					slope = Math.abs(height[index] - height[index - sizeZ]) / step;
				}
				if (z > minZ)
				{
					slope = Math.max(slope, Math.abs(height[index] - height[index - 1]) / step);
				}
				
				
				
				LongArrayList column = dataSource.dataPoints[columnIndex];
				column.clear();
				
				boolean underwater = topY < WATER_TOP_Y;
				int surfaceY = underwater ? WATER_TOP_Y : topY;
				int treeTopY = surfaceY;
				int treeBottomY = surfaceY;
				SeedBuilding building = getHighestBuilding(buildings, blockX, blockZ, surfaceY);
				if (building != null)
				{
					// goes down to the ground, so there's no gap if the terrain isn't exactly the same
					int roofTopY = building.getRoofTop(blockX, blockZ, surfaceY);
					int wallTopY = Math.max(surfaceY, Math.min(building.getWallTop(surfaceY), roofTopY));
					this.addDataPoint(dataSource, column, idByBlockAndBiome, biome, air, -1, roofTopY, this.maxY, LodUtil.MAX_MC_LIGHT);
					this.addDataPoint(dataSource, column, idByBlockAndBiome, biome, building.roofBlock, getBlockKey(building.roofBlock), wallTopY, roofTopY, LodUtil.MAX_MC_LIGHT);
					this.addDataPoint(dataSource, column, idByBlockAndBiome, biome, building.wallBlock, getBlockKey(building.wallBlock), surfaceY, wallTopY, LodUtil.MAX_MC_LIGHT);
				}
				else if (showTrees && !underwater && look.leaves != null)
				{
					float treeTop = SeedTrees.getTreeTopAt(look.look, blockX, blockZ, step);
					if (treeTop > 0.0f)
					{
						treeTopY = Math.min(this.maxY - 1, surfaceY + Math.round(treeTop));
						treeBottomY = surfaceY + Math.round(treeTop * SeedTrees.TRUNK_SHARE);
					}
				}
				
				// from top to bottom
				if (building == null)
				{
					this.addDataPoint(dataSource, column, idByBlockAndBiome, biome, air, -1, treeTopY, this.maxY, LodUtil.MAX_MC_LIGHT);
				}
				if (treeTopY > treeBottomY)
				{
					if (isSnowy(look.look, treeTopY, patch) && treeTopY - treeBottomY > 1)
					{
						this.addDataPoint(dataSource, column, idByBlockAndBiome, biome, snow, -2, treeTopY - 1, treeTopY, LodUtil.MAX_MC_LIGHT);
						treeTopY--;
					}
					int leaves = look.leaves.pick(random(blockX, blockZ, 3));
					this.addDataPoint(dataSource, column, idByBlockAndBiome, biome, null, leaves, treeBottomY, treeTopY, LodUtil.MAX_MC_LIGHT);
					this.addDataPoint(dataSource, column, idByBlockAndBiome, biome, air, -1, surfaceY, treeBottomY, LodUtil.MAX_MC_LIGHT - 2);
				}
				if (underwater)
				{
					this.addDataPoint(dataSource, column, idByBlockAndBiome, biome, null, look.water.pick(patch), topY, WATER_TOP_Y, LodUtil.MAX_MC_LIGHT);
				}
				
				int groundLight = underwater ? Math.max(LodUtil.MIN_MC_LIGHT, LodUtil.MAX_MC_LIGHT - (WATER_TOP_Y - topY)) : LodUtil.MAX_MC_LIGHT;
				boolean snowy = !underwater && isSnowy(look.look, topY, patch);
				int ground = this.pickGroundBlock(look, topY, slope > STEEP_SLOPE, patch);
				if (snowy)
				{
					this.addDataPoint(dataSource, column, idByBlockAndBiome, biome, snow, -2, topY - 1, topY, groundLight);
					topY--;
				}
				this.addDataPoint(dataSource, column, idByBlockAndBiome, biome, null, ground, this.minY, topY, groundLight);
				
				dataSource.columnGenerationSteps.set(columnIndex, WorldGenUtil.SEED_ROUGH_STEP.value);
				dataSource.columnWorldCompressionMode.set(columnIndex, EDhApiWorldCompressionMode.MERGE_SAME_BLOCKS.value);
			}
		}
		dataSource.isEmpty = false;
	}
	/** @return null if there's no building above the surface */
	@Nullable
	private static SeedBuilding getHighestBuilding(List<SeedBuilding> buildings, int blockX, int blockZ, int surfaceY)
	{
		SeedBuilding highestBuilding = null;
		int highestTop = surfaceY;
		for (int i = 0; i < buildings.size(); i++)
		{
			SeedBuilding building = buildings.get(i);
			if (building.containsColumn(blockX, blockZ))
			{
				int top = building.getRoofTop(blockX, blockZ, surfaceY);
				if (top > highestTop)
				{
					highestTop = top;
					highestBuilding = building;
				}
			}
		}
		return highestBuilding;
	}
	/** doesn't overlap with the indexes in {@link SeedTerrain#blocks} */
	private static int getBlockKey(IBlockStateWrapper block) { return block.hashCode() | Integer.MIN_VALUE; }
	
	/** @param block if null the one at the given index is used */
	private void addDataPoint(
		FullDataSourceV2 dataSource, LongArrayList column, HashMap<Long, Integer> idByBlockAndBiome,
		int biome, @Nullable IBlockStateWrapper block, int blockIndex, int bottomY, int topY, int skyLight)
	{
		if (topY <= bottomY)
		{
			return;
		}
		
		long key = ((long) biome << 32) | (blockIndex & 0xFFFFFFFFL);
		Integer id = idByBlockAndBiome.get(key);
		if (id == null)
		{
			id = dataSource.mapping.addIfNotPresentAndGetId(this.biomes[biome], (block != null) ? block : this.blocks[blockIndex]);
			idByBlockAndBiome.put(key, id);
		}
		try
		{
			column.add(FullDataPointUtil.encode(id, topY - bottomY, bottomY - this.minY, (byte) 0, (byte) skyLight));
		}
		catch (DataCorruptedException e)
		{
			throw new IllegalStateException(e);
		}
	}
	
	//endregion
	
	
	
	@Override
	public boolean canBuildMesh(int dataDetailLevel) { return dataDetailLevel >= SeedMeshBuilder.MIN_DATA_DETAIL_LEVEL; }
	@Override
	public void buildMesh(long pos, LodQuadBuilder quadBuilder) { SeedMeshBuilder.build(this, pos, quadBuilder); }
	
	
	
	/** used for debugging */
	public List<IBlockStateWrapper> getBlocks() { return Arrays.asList(this.blocks); }
	
}
