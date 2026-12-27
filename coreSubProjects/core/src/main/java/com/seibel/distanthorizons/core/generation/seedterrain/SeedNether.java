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
import com.seibel.distanthorizons.core.config.Config;
import com.seibel.distanthorizons.core.dataObjects.fullData.sources.FullDataSourceV2;
import com.seibel.distanthorizons.core.dataObjects.render.bufferBuilding.LodQuadBuilder;
import com.seibel.distanthorizons.core.dependencyInjection.SingletonInjector;
import com.seibel.distanthorizons.core.enums.EDhDirection;
import com.seibel.distanthorizons.core.pos.DhSectionPos;
import com.seibel.distanthorizons.core.pos.blockPos.DhBlockPos;
import com.seibel.distanthorizons.coreapi.util.ColorUtil;
import com.seibel.distanthorizons.core.util.FullDataPointUtil;
import com.seibel.distanthorizons.core.util.WorldGenUtil;
import com.seibel.distanthorizons.core.util.objects.DataCorruptedException;
import com.seibel.distanthorizons.core.wrapperInterfaces.IWrapperFactory;
import com.seibel.distanthorizons.core.wrapperInterfaces.block.IBlockStateWrapper;
import com.seibel.distanthorizons.core.wrapperInterfaces.world.IBiomeWrapper;
import com.seibel.distanthorizons.core.wrapperInterfaces.world.IClientLevelWrapper;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import org.jetbrains.annotations.Nullable;

import java.util.Arrays;

/**
 * Nether terrain that is calculated from the seed whenever it's needed. <br><br>
 *
 * There are always walls in the way, so nobody can see as far as in the Overworld.
 * Past a certain detail level everything is solid rock, which needs almost no faces and nothing has to be calculated.
 */
public final class SeedNether implements ISeedTerrain
{
	private static final IWrapperFactory WRAPPER_FACTORY = SingletonInjector.INSTANCE.get(IWrapperFactory.class);
	
	private static final int WIDTH = FullDataSourceV2.WIDTH;
	/** sections with less detail are solid */
	public static final byte MIN_SOLID_DETAIL_LEVEL = 3;
	
	private static final int ROOF_BOTTOM_Y = 124;
	private static final byte LAVA_LIGHT = 14;
	private static final byte MAX_LIGHT = 15;
	
	private static final int BEDROCK = 0;
	private static final int NETHERRACK = 1;
	private static final int LAVA = 2;
	private static final int GLOWSTONE = 3;
	private static final int SOUL_SAND = 4;
	private static final int SOUL_SOIL = 5;
	private static final int CRIMSON_NYLIUM = 6;
	private static final int CRIMSON_CAP = 7;
	private static final int WARPED_NYLIUM = 8;
	private static final int WARPED_CAP = 9;
	private static final int BASALT = 10;
	private static final int BLACKSTONE = 11;
	private static final int MAGMA = 12;
	private static final int AIR = 13;
	/** in the same order as the indexes above */
	private static final String[] BLOCK_NAMES = {
		"bedrock", "netherrack", "lava", "glowstone", "soul_sand", "soul_soil", "crimson_nylium", "nether_wart_block",
		"warped_nylium", "warped_wart_block", "basalt", "blackstone", "magma_block"
	};
	
	/** how thick the ground in a soul sand valley is */
	private static final int SOUL_LAYER_HEIGHT = 4;
	
	/** each cell has up to one huge fungus */
	private static final int FUNGUS_CELL_WIDTH = 9;
	private static final int FUNGUS_CAP_WIDTH = 5;
	private static final int FUNGUS_CAP_HEIGHT = 5;
	
	/** each cell has a single glowstone blob, together they give the ground about the same light as the real ones */
	private static final int GLOWSTONE_CELL_WIDTH = 24;
	/** smaller than a column if those are larger */
	private static final int MAX_GLOWSTONE_STEP = 2;
	
	private final SeedNetherSolver solver;
	private final SeedNoise.Octave patchNoise;
	private final IClientLevelWrapper levelWrapper;
	private final int minY;
	private final int maxY;
	
	/** indexed by the solver's biomes */
	private final IBiomeWrapper[] biomes = new IBiomeWrapper[SeedNetherSolver.BIOME_NAMES.length];
	private final IBlockStateWrapper[] blocks = new IBlockStateWrapper[BLOCK_NAMES.length + 1];
	
	private static final class Area
	{
		final SeedNetherSolver.Grid grid = new SeedNetherSolver.Grid();
		final SeedNoise.Row row = new SeedNoise.Row();
		float[] patch = new float[0];
	}
	private final ThreadLocal<Area> areaRef = ThreadLocal.withInitial(Area::new);
	
	
	
	//=============//
	// constructor //
	//=============//
	//region
	
	public SeedNether(IClientLevelWrapper levelWrapper, long seed, SeedNetherSolver solver)
	{
		this.levelWrapper = levelWrapper;
		this.solver = solver;
		this.patchNoise = new SeedNoise.Octave(new java.util.Random(seed ^ 0x5DEECE66DL));
		this.minY = levelWrapper.getMinHeight();
		this.maxY = levelWrapper.getMaxHeight();
		
		for (int i = 0; i < this.biomes.length; i++)
		{
			this.biomes[i] = WRAPPER_FACTORY.deserializeBiomeWrapperOrGetDefault(SeedNetherSolver.BIOME_NAMES[i], levelWrapper);
		}
		for (int i = 0; i < BLOCK_NAMES.length; i++)
		{
			this.blocks[i] = WRAPPER_FACTORY.deserializeBlockStateWrapperOrGetDefault("minecraft:" + BLOCK_NAMES[i], levelWrapper);
		}
		this.blocks[AIR] = WRAPPER_FACTORY.getAirBlockStateWrapper();
	}
	
	//endregion
	
	
	
	//=========//
	// columns //
	//=========//
	//region
	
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
				anyMissing = SeedTerrain.isMissing(dataSource, FullDataSourceV2.relativePosToIndex(x, z));
			}
		}
		if (!anyMissing)
		{
			return;
		}
		
		
		
		byte detailLevel = dataSource.getDataDetailLevel();
		boolean solid = (detailLevel >= MIN_SOLID_DETAIL_LEVEL);
		int step = 1 << detailLevel;
		int minBlockX = DhSectionPos.getMinCornerBlockX(dataSource.getPos()) + minX * step + step / 2;
		int minBlockZ = DhSectionPos.getMinCornerBlockZ(dataSource.getPos()) + minZ * step + step / 2;
		Area area = this.areaRef.get();
		if (!solid)
		{
			this.solver.solve(area.grid, minBlockX, minBlockZ, step, sizeX, sizeZ);
			this.calculatePatches(area, minBlockX, minBlockZ, step, sizeX, sizeZ);
		}
		
		// looking up IDs is slow
		ColumnWriter writer = new ColumnWriter(dataSource);
		for (int x = minX; x <= maxX; x++)
		{
			for (int z = minZ; z <= maxZ; z++)
			{
				int columnIndex = FullDataSourceV2.relativePosToIndex(x, z);
				if (!SeedTerrain.isMissing(dataSource, columnIndex))
				{
					continue;
				}
				
				writer.column = dataSource.dataPoints[columnIndex];
				writer.column.clear();
				writer.biome = SeedNetherSolver.WASTES;
				if (solid)
				{
					writer.add(AIR, SeedNetherSolver.TOP_Y, this.maxY, 0);
					writer.add(BEDROCK, ROOF_BOTTOM_Y, SeedNetherSolver.TOP_Y, 0);
					writer.add(NETHERRACK, 0, ROOF_BOTTOM_Y, 0);
				}
				else
				{
					int index = (x - minX) * sizeZ + (z - minZ);
					this.addColumn(writer, area, index, minBlockX + (x - minX) * step, minBlockZ + (z - minZ) * step, step);
				}
				
				dataSource.columnGenerationSteps.set(columnIndex, WorldGenUtil.SEED_ROUGH_STEP.value);
				dataSource.columnWorldCompressionMode.set(columnIndex, EDhApiWorldCompressionMode.MERGE_SAME_BLOCKS.value);
			}
		}
		dataSource.isEmpty = false;
	}
	
	/** nearby columns have similar values between 0 and 1 */
	private void calculatePatches(Area area, int minBlockX, int minBlockZ, int step, int sizeX, int sizeZ)
	{
		int size = sizeX * sizeZ;
		if (area.patch.length < size)
		{
			area.patch = new float[size];
		}
		Arrays.fill(area.patch, 0, size, 0.0f);
		double frequency = 1.0 / Math.max(12, step * 2);
		this.patchNoise.addSlice(area.patch, sizeX, sizeZ, minBlockX * frequency, minBlockZ * frequency, step * frequency, 1.0f, area.row);
		for (int i = 0; i < size; i++)
		{
			area.patch[i] = 1.0f / (1.0f + (float) Math.exp(area.patch[i] * -6.0f));
		}
	}
	
	/** goes from the top to the bottom */
	private void addColumn(ColumnWriter writer, Area area, int index, int blockX, int blockZ, int step)
	{
		SeedNetherSolver.Grid grid = area.grid;
		int biome = grid.biome[index];
		float patch = area.patch[index];
		writer.biome = biome;
		
		int glowstoneCellX = Math.floorDiv(blockX, GLOWSTONE_CELL_WIDTH);
		int glowstoneCellZ = Math.floorDiv(blockZ, GLOWSTONE_CELL_WIDTH);
		int glowstoneX = glowstoneCellX * GLOWSTONE_CELL_WIDTH + 2 + (int) (SeedTerrain.random(glowstoneCellX, glowstoneCellZ, 11) * (GLOWSTONE_CELL_WIDTH - 4));
		int glowstoneZ = glowstoneCellZ * GLOWSTONE_CELL_WIDTH + 2 + (int) (SeedTerrain.random(glowstoneCellX, glowstoneCellZ, 12) * (GLOWSTONE_CELL_WIDTH - 4));
		int glowstoneDistanceX = Math.abs(blockX - glowstoneX);
		int glowstoneDistanceZ = Math.abs(blockZ - glowstoneZ);
		int glowstoneLight = Math.max(0, MAX_LIGHT - 1 - glowstoneDistanceX - glowstoneDistanceZ);
		boolean hasGlowstone = step <= MAX_GLOWSTONE_STEP && glowstoneDistanceX <= 1 && glowstoneDistanceZ <= 1;
		
		writer.add(AIR, SeedNetherSolver.TOP_Y, this.maxY, 0);
		writer.add(BEDROCK, ROOF_BOTTOM_Y, SeedNetherSolver.TOP_Y, 0);
		
		int solidTopY = ROOF_BOTTOM_Y;
		int solidLight = 0;
		boolean isFloor = false;
		int start = index * SeedNetherSolver.MAX_BOUNDARIES;
		int count = grid.boundaryCount[index];
		for (int i = 0; i + 1 < count; i += 2)
		{
			int ceilingY = grid.boundaries[start + i];
			int floorY = grid.boundaries[start + i + 1];
			this.addSolid(writer, biome, patch, solidTopY, ceilingY, isFloor, true, solidLight);
			
			// hollow part
			if (floorY < SeedNetherSolver.LAVA_TOP_Y)
			{
				int lavaTopY = Math.min(SeedNetherSolver.LAVA_TOP_Y, ceilingY);
				writer.add(AIR, lavaTopY, ceilingY, 0);
				writer.add(LAVA, floorY, lavaTopY, LAVA_LIGHT);
				solidLight = MAX_LIGHT;
				isFloor = false;
			}
			else
			{
				int airTopY = ceilingY;
				if (hasGlowstone && ceilingY - floorY > 8)
				{
					writer.add(GLOWSTONE, ceilingY - 3, ceilingY, MAX_LIGHT);
					airTopY = ceilingY - 3;
				}
				airTopY = this.addFungus(writer, biome, blockX, blockZ, floorY, airTopY);
				writer.add(AIR, floorY, airTopY, 0);
				
				// next to the lava lakes it's a lot brighter
				int lavaLight = 13 - (floorY - SeedNetherSolver.LAVA_TOP_Y) * 2;
				solidLight = Math.max(glowstoneLight, lavaLight);
				isFloor = true;
			}
			solidTopY = floorY;
		}
		this.addSolid(writer, biome, patch, solidTopY, 0, isFloor, false, solidLight);
	}
	
	/** @param isCeiling true if there's a hollow part below */
	private void addSolid(ColumnWriter writer, int biome, float patch, int topY, int bottomY, boolean isFloor, boolean isCeiling, int light)
	{
		switch (biome)
		{
			case SeedNetherSolver.SOUL_SAND_VALLEY:
			{
				int block = (patch < 0.5f) ? SOUL_SAND : SOUL_SOIL;
				int layers = (isFloor ? SOUL_LAYER_HEIGHT : 0) + (isCeiling ? SOUL_LAYER_HEIGHT : 0);
				if (topY - bottomY <= layers)
				{
					writer.add(block, bottomY, topY, light);
					return;
				}
				int rockTopY = topY - (isFloor ? SOUL_LAYER_HEIGHT : 0);
				int rockBottomY = bottomY + (isCeiling ? SOUL_LAYER_HEIGHT : 0);
				writer.add(block, rockTopY, topY, light);
				writer.add(NETHERRACK, rockBottomY, rockTopY, light);
				writer.add(block, bottomY, rockBottomY, light);
				return;
			}
			case SeedNetherSolver.CRIMSON_FOREST:
			case SeedNetherSolver.WARPED_FOREST:
			{
				int rockTopY = topY;
				if (isFloor)
				{
					rockTopY = topY - 1;
					// some of the ground is covered by the same blocks as the fungi
					boolean isCrimson = (biome == SeedNetherSolver.CRIMSON_FOREST);
					int block = (patch > 0.88f) ? (isCrimson ? CRIMSON_CAP : WARPED_CAP) : (isCrimson ? CRIMSON_NYLIUM : WARPED_NYLIUM);
					writer.add(block, rockTopY, topY, light);
				}
				writer.add(NETHERRACK, bottomY, rockTopY, light);
				return;
			}
			case SeedNetherSolver.BASALT_DELTAS:
			{
				int block = !isFloor ? BASALT : (patch < 0.09f) ? MAGMA : (patch > 0.85f) ? BLACKSTONE : BASALT;
				if (block == BASALT || topY - bottomY <= 2)
				{
					writer.add(block, bottomY, topY, light);
					return;
				}
				writer.add(block, topY - 2, topY, light);
				writer.add(BASALT, bottomY, topY - 2, light);
				return;
			}
			default:
				writer.add(NETHERRACK, bottomY, topY, light);
		}
	}
	
	/** @return the top of the air below the fungus */
	private int addFungus(ColumnWriter writer, int biome, int blockX, int blockZ, int floorY, int airTopY)
	{
		if ((biome != SeedNetherSolver.CRIMSON_FOREST && biome != SeedNetherSolver.WARPED_FOREST)
			|| !SeedTerrain.showTrees())
		{
			return airTopY;
		}
		
		int cellX = Math.floorDiv(blockX, FUNGUS_CELL_WIDTH);
		int cellZ = Math.floorDiv(blockZ, FUNGUS_CELL_WIDTH);
		int maxOffset = FUNGUS_CELL_WIDTH - FUNGUS_CAP_WIDTH + 1;
		int capX = blockX - cellX * FUNGUS_CELL_WIDTH - (int) (SeedTerrain.random(cellX, cellZ, 13) * maxOffset);
		int capZ = blockZ - cellZ * FUNGUS_CELL_WIDTH - (int) (SeedTerrain.random(cellX, cellZ, 14) * maxOffset);
		if (capX < 0 || capZ < 0 || capX >= FUNGUS_CAP_WIDTH || capZ >= FUNGUS_CAP_WIDTH)
		{
			return airTopY;
		}
		
		int topY = floorY + 7 + (int) (SeedTerrain.random(cellX, cellZ, 15) * 8.0f);
		if (topY + 1 >= airTopY)
		{
			// doesn't fit
			return airTopY;
		}
		writer.add(AIR, topY, airTopY, 0);
		writer.add((biome == SeedNetherSolver.CRIMSON_FOREST) ? CRIMSON_CAP : WARPED_CAP, topY - FUNGUS_CAP_HEIGHT, topY, 4);
		return topY - FUNGUS_CAP_HEIGHT;
	}
	
	private final class ColumnWriter
	{
		private final FullDataSourceV2 dataSource;
		/** [biome * block count + block], 0 if it isn't known yet, otherwise the ID + 1 */
		private final int[] ids = new int[SeedNether.this.biomes.length * SeedNether.this.blocks.length];
		LongArrayList column;
		int biome;
		
		ColumnWriter(FullDataSourceV2 dataSource) { this.dataSource = dataSource; }
		
		void add(int block, int bottomY, int topY, int blockLight)
		{
			if (topY <= bottomY)
			{
				return;
			}
			
			int index = this.biome * SeedNether.this.blocks.length + block;
			if (this.ids[index] == 0)
			{
				this.ids[index] = this.dataSource.mapping.addIfNotPresentAndGetId(SeedNether.this.biomes[this.biome], SeedNether.this.blocks[block]) + 1;
			}
			try
			{
				this.column.add(FullDataPointUtil.encode(this.ids[index] - 1, topY - bottomY, bottomY - SeedNether.this.minY, (byte) blockLight, (byte) 0));
			}
			catch (DataCorruptedException e)
			{
				throw new IllegalStateException(e);
			}
		}
	}
	
	//endregion
	
	
	
	//======//
	// mesh //
	//======//
	//region
	
	@Override
	public boolean canBuildMesh(int dataDetailLevel) { return dataDetailLevel >= MIN_SOLID_DETAIL_LEVEL; }
	
	/** a solid block with a bedrock roof */
	@Override
	public void buildMesh(long pos, LodQuadBuilder quadBuilder)
	{
		int width = DhSectionPos.getBlockWidth(pos);
		int topY = SeedNetherSolver.TOP_Y - this.minY;
		int roofColor;
		int wallColor;
		try (FullDataSourceV2 emptyDataSource = FullDataSourceV2.createEmpty(pos))
		{
			DhBlockPos centerPos = new DhBlockPos(DhSectionPos.getCenterBlockPosX(pos), SeedNetherSolver.TOP_Y, DhSectionPos.getCenterBlockPosZ(pos));
			roofColor = ColorUtil.setAlpha(this.levelWrapper.getBlockColor(centerPos, this.biomes[SeedNetherSolver.WASTES], emptyDataSource, this.blocks[BEDROCK]), 255);
			wallColor = ColorUtil.setAlpha(this.levelWrapper.getBlockColor(centerPos, this.biomes[SeedNetherSolver.WASTES], emptyDataSource, this.blocks[NETHERRACK]), 255);
		}
		
		// large faces can't be curved
		int partCount = (Config.Client.Advanced.Graphics.Experimental.earthCurveRatio.get() == 0) ? 1 : 16;
		int partWidth = width / partCount;
		for (int x = 0; x < partCount; x++)
		{
			for (int z = 0; z < partCount; z++)
			{
				quadBuilder.addSlopedQuad(EDhDirection.UP, x * partWidth, topY, z * partWidth, partWidth, partWidth, 0, 1, roofColor, (byte) 0);
			}
			
			int start = x * partWidth;
			addWall(quadBuilder, EDhDirection.WEST, 0, start, partWidth, topY, wallColor);
			addWall(quadBuilder, EDhDirection.EAST, width, start, partWidth, topY, wallColor);
			addWall(quadBuilder, EDhDirection.NORTH, start, 0, partWidth, topY, wallColor);
			addWall(quadBuilder, EDhDirection.SOUTH, start, width, partWidth, topY, wallColor);
		}
	}
	private static void addWall(LodQuadBuilder quadBuilder, EDhDirection direction, int x, int z, int width, int height, int color)
	{ quadBuilder.addSlopedQuad(direction, x, 0, z, width, height, 0, 1, SeedMeshBuilder.multiply(color, quadBuilder.getShade(direction)), (byte) 0); }
	
	//endregion
	
}
