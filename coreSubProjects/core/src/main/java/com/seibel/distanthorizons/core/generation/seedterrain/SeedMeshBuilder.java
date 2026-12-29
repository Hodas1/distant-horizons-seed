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

import com.seibel.distanthorizons.core.config.Config;
import com.seibel.distanthorizons.core.dataObjects.fullData.sources.FullDataSourceV2;
import com.seibel.distanthorizons.core.dataObjects.render.bufferBuilding.LodQuadBuilder;
import com.seibel.distanthorizons.core.enums.EDhDirection;
import com.seibel.distanthorizons.core.pos.DhSectionPos;
import com.seibel.distanthorizons.core.pos.blockPos.DhBlockPos;
import com.seibel.distanthorizons.core.wrapperInterfaces.block.IBlockStateWrapper;
import com.seibel.distanthorizons.coreapi.util.ColorUtil;

import java.util.Arrays;
import java.util.List;

/**
 * Turns {@link SeedTerrain} directly into the faces that are sent to the GPU. <br><br>
 *
 * Normal LODs are made of boxes, each one needs a face for the top and usually one or two for the sides.
 * This far away the steps between the boxes can't be seen, only the average color of their faces.
 * So here each column is a single sloped face and its color is what the box's faces would look like together,
 * which needs about half as many faces and makes mountains look smooth. <br><br>
 *
 * Forests are a raised, bumpy surface and all water with the same color is merged into large faces.
 */
public final class SeedMeshBuilder
{
	private static final int WIDTH = FullDataSourceV2.WIDTH;
	/** number of corners in one direction */
	private static final int CORNERS = WIDTH + 1;
	
	/** The faces of closer sections are too large, there normal LODs look better. */
	public static final byte MIN_DATA_DETAIL_LEVEL = 2;
	/** The position inside a section wouldn't fit into 16 bits if it was larger */
	public static final byte MAX_DATA_DETAIL_LEVEL = 8;
	
	private static final byte MAX_LIGHT = 15;
	private static final int UNITS_PER_BLOCK = LodQuadBuilder.SLOPE_UNITS_PER_BLOCK;
	/** each corner is stored as the distance to the highest one with this many steps */
	private static final int MAX_DROP = 255;
	
	/** columns at least this wide use the average color of all blocks instead of a single one */
	private static final int MIN_AVERAGE_COLOR_STEP = 16;
	/** single trees are too small to be seen in larger columns, so multiple of them are drawn as one */
	private static final int MAX_SINGLE_TREE_STEP = 8;
	/** farther away the trees only change the color of the ground */
	private static final int MAX_TREE_GROUP_STEP = 32;
	/** how much higher a group of trees is each time its width is doubled */
	private static final float TREE_GROUP_HEIGHT = 1.5f;
	/** how much ground is hidden by a distant tree, compared to the ground below it */
	private static final float HIDDEN_BY_TREE = 6.0f;
	/** the same if groups of trees are drawn as well */
	private static final float HIDDEN_BY_TREE_GROUP = 2.5f;
	/** farther away there's no transparent water next to it */
	private static final int MAX_WATER_BORDER_STEP = 16;
	/** farther away all buildings are simple boxes */
	private static final int MAX_DETAILED_BUILDING_STEP = 8;
	/** even villages would be smaller than a few pixels in larger columns */
	private static final int MAX_BUILDING_STEP = 32;
	/** smaller buildings (lamps, wells, etc.) aren't shown, compared to the width of a column */
	private static final int MIN_BUILDING_SHARE = 4;
	/** steepest slope that can have trees, in blocks per block */
	private static final float MAX_FOREST_SLOPE = 2.0f;
	/** the columns are larger than a single tree */
	private static final int MIN_ROUGH_FOREST_STEP = 8;
	/** how different the height of distant forests is, compared to their highest trees */
	private static final float MAX_FOREST_ROUGHNESS = 0.9f;
	private static final float FOREST_GAP_DARKNESS = 0.42f;
	/** trees shade each other */
	private static final float FOREST_BRIGHTNESS = 0.88f;
	/** the top of a grass block's sides is green */
	private static final float SIDE_DIRT_SHARE = 0.5f;
	private static final float BORDER_BRIGHTNESS = 0.9f;
	private static final int[] WATER_DEPTHS = { 1, 3, 6, 10, 16 };
	
	
	
	private final SeedTerrain terrain;
	private final long pos;
	private final LodQuadBuilder quadBuilder;
	private final FullDataSourceV2 emptyDataSource;
	private final int step;
	private final int minBlockX;
	private final int minBlockZ;
	private final int levelMinY;
	/** all heights are multiples of this, in {@link SeedMeshBuilder#UNITS_PER_BLOCK} */
	private final int heightUnit;
	private final boolean showTrees;
	private final DhBlockPos centerPos;
	
	/** [biome * block count + block], 0 if it hasn't been calculated yet */
	private final int[] colorByBiomeAndBlock;
	
	/** in {@link SeedMeshBuilder#heightUnit}, relative to the bottom of the level */
	private final int[] cornerHeight = new int[CORNERS * CORNERS];
	/** how much of the ground is covered by a forest, 0-1 */
	private final float[] cornerForest = new float[CORNERS * CORNERS];
	private final boolean[] cornerUnderwater = new boolean[CORNERS * CORNERS];
	/** 0 if the ground isn't visible */
	private final int[] groundColor = new int[WIDTH * WIDTH];
	/** 0 if there's no water */
	private final int[] waterColor = new int[WIDTH * WIDTH];
	/** what the ground below the water looks like */
	private final int[] floorColor = new int[WIDTH * WIDTH];
	
	private SeedMeshBuilder(SeedTerrain terrain, long pos, LodQuadBuilder quadBuilder, FullDataSourceV2 emptyDataSource)
	{
		this.terrain = terrain;
		this.pos = pos;
		this.quadBuilder = quadBuilder;
		this.emptyDataSource = emptyDataSource;
		int detailLevel = DhSectionPos.getDetailLevel(pos) - DhSectionPos.SECTION_MINIMUM_DETAIL_LEVEL;
		this.step = 1 << detailLevel;
		this.minBlockX = DhSectionPos.getMinCornerBlockX(pos);
		this.minBlockZ = DhSectionPos.getMinCornerBlockZ(pos);
		this.centerPos = new DhBlockPos(DhSectionPos.getCenterBlockPosX(pos), SeedTerrainSolver.SEA_LEVEL, DhSectionPos.getCenterBlockPosZ(pos));
		this.levelMinY = terrain.levelWrapper.getMinHeight();
		this.heightUnit = quadBuilder.canUseSubBlockHeights() 
			? Math.min(UNITS_PER_BLOCK, (UNITS_PER_BLOCK / 16) * this.step) 
			: UNITS_PER_BLOCK;
		this.showTrees = SeedTerrain.showTrees();
		this.colorByBiomeAndBlock = new int[terrain.biomes.length * terrain.blocks.length];
	}
	
	/** Adds the whole section to the builder */
	public static void build(SeedTerrain terrain, long pos, LodQuadBuilder quadBuilder)
	{
		try (FullDataSourceV2 emptyDataSource = FullDataSourceV2.createEmpty(pos))
		{
			new SeedMeshBuilder(terrain, pos, quadBuilder, emptyDataSource).build();
		}
	}
	
	
	
	//==========//
	// building //
	//==========//
	//region
	
	private void build()
	{
		SeedTerrain.Area area = this.terrain.calculateSection(this.pos, this.minBlockX, this.minBlockZ, this.step, CORNERS);
		
		this.setCorners(area);
		this.addGround(area);
		this.addWater();
		this.addBorders();
		if (this.step <= MAX_BUILDING_STEP)
		{
			this.addBuildings(area);
		}
		if (this.showTrees && this.step <= MAX_TREE_GROUP_STEP)
		{
			this.addSingleTrees(area);
		}
	}
	
	private void setCorners(SeedTerrain.Area area)
	{
		float[] height = area.grid.height;
		float unitsPerBlock = UNITS_PER_BLOCK / (float) this.heightUnit;
		for (int x = 0; x < CORNERS; x++)
		{
			for (int z = 0; z < CORNERS; z++)
			{
				int index = x * CORNERS + z;
				// the average of the height rounded up, like it would be for blocks
				float topY = height[index] + 0.5f;
				boolean underwater = topY < SeedTerrain.WATER_TOP_Y;
				this.cornerUnderwater[index] = underwater;
				
				float forest = 0.0f;
				SeedBiomeLook look = this.terrain.looks[area.biome[index]].look;
				if (this.showTrees && !underwater && look.treeShare >= SeedTrees.DENSE_SHARE)
				{
					int blockX = this.minBlockX + x * this.step;
					int blockZ = this.minBlockZ + z * this.step;
					// Trees hide what's behind them, so it looks like there are more of them than there really are.
					// A single corner isn't larger than a tree if the columns are small, then there can be gaps.
					float visibleShare = (float) Math.sqrt(look.treeShare);
					forest = (this.step <= 4 && SeedTerrain.random(blockX, blockZ, 6) > visibleShare + 0.1f) ? 0.15f : visibleShare;
					
					// the average of multiple trees doesn't change as much as a single one
					float randomness = 1.0f / (1.0f + this.step / 16.0f);
					float cornerRandom = SeedTerrain.random(blockX, blockZ, 7) - 0.5f;
					float random = 0.5f + cornerRandom * randomness + (area.patch[index] - 0.5f) * 0.4f;
					float treeTop = look.treeMinTop + (look.treeMaxTop - look.treeMinTop) * random;
					if (this.step >= MIN_ROUGH_FOREST_STEP)
					{
						// that would look like a smooth green hill, higher groups of trees next to gaps still look like a forest
						treeTop += cornerRandom * Math.min(MAX_FOREST_ROUGHNESS * look.treeMaxTop, this.step * 0.75f);
					}
					topY += treeTop * Math.min(1.0f, forest + 0.15f);
				}
				this.cornerForest[index] = forest;
				this.cornerHeight[index] = Math.round((topY - this.levelMinY) * unitsPerBlock);
			}
		}
	}
	
	private void addGround(SeedTerrain.Area area)
	{
		float[] height = area.grid.height;
		for (int x = 0; x < WIDTH; x++)
		{
			for (int z = 0; z < WIDTH; z++)
			{
				int index = x * CORNERS + z;
				int underwaterCount = (this.cornerUnderwater[index] ? 1 : 0)
					+ (this.cornerUnderwater[index + 1] ? 1 : 0)
					+ (this.cornerUnderwater[index + CORNERS] ? 1 : 0)
					+ (this.cornerUnderwater[index + CORNERS + 1] ? 1 : 0);
				
				float averageHeight = 0.25f * (height[index] + height[index + 1] + height[index + CORNERS] + height[index + CORNERS + 1]);
				SeedTerrain.Look look = this.terrain.looks[area.biome[index]];
				float patch = area.patch[index];
				
				if (underwaterCount > 0)
				{
					this.setWaterColor(x * WIDTH + z, area.biome[index], look, averageHeight, patch);
				}
				if (underwaterCount == 4)
				{
					// it's too far away to see the ground through the water
					continue;
				}
				
				
				
				// height without trees
				float slopeX = Math.abs(height[index + CORNERS] + height[index + CORNERS + 1] - height[index] - height[index + 1]) / (2.0f * this.step);
				float slopeZ = Math.abs(height[index + 1] + height[index + CORNERS + 1] - height[index] - height[index + CORNERS]) / (2.0f * this.step);
				float slope = Math.max(slopeX, slopeZ);
				int topY = (int) Math.ceil(averageHeight);
				
				int color;
				if (!SeedTerrain.isSnowy(look.look, topY, patch))
				{
					color = this.getGroundColor(area.biome[index], look, topY, slope > SeedTerrain.STEEP_SLOPE, patch);
					if (look.hasDirtSides)
					{
						float sideShare = (slopeX + slopeZ) / (1.0f + slopeX + slopeZ);
						color = mix(color, this.getColor(area.biome[index], this.terrain.dirtBlock, this.terrain.blocks.length), sideShare * SIDE_DIRT_SHARE);
					}
				}
				else
				{
					color = this.getSnowColor(area.biome[index], look, topY, slope, patch);
				}
				
				float forest = 0.25f * (this.cornerForest[index] + this.cornerForest[index + 1] + this.cornerForest[index + CORNERS] + this.cornerForest[index + CORNERS + 1]);
				float brightness = this.getSlopeBrightness(slopeX, slopeZ);
				if (look.leaves != null && this.showTrees && slope < MAX_FOREST_SLOPE)
				{
					if (look.look.treeShare < SeedTrees.DENSE_SHARE)
					{
						// Too small to be seen on their own but they still change the color.
						// Seen from the side each tree also hides the ground behind it, not only the ground below it. 
						float hiddenByTree = (this.step > MAX_TREE_GROUP_STEP) ? HIDDEN_BY_TREE : HIDDEN_BY_TREE_GROUP;
						forest = (this.step > MAX_SINGLE_TREE_STEP) ? 1.0f - (float) Math.pow(1.0f - look.look.treeShare, hiddenByTree) : 0.0f;
					}
					if (forest > 0.0f)
					{
						int leavesColor = this.getLeavesColor(area.biome[index], look, topY, x, z, patch);
						color = mix(color, leavesColor, forest);
						brightness *= 1.0f - (1.0f - FOREST_BRIGHTNESS) * forest;
						brightness *= 1.0f + (SeedTerrain.random(this.minBlockX + x * this.step, this.minBlockZ + z * this.step, 8) - 0.5f) * 0.14f * forest;
						if (this.step >= MIN_ROUGH_FOREST_STEP && look.look.treeShare >= SeedTrees.DENSE_SHARE)
						{
							// there's less light between the trees
							float cornerRandom = SeedTerrain.random(this.minBlockX + x * this.step, this.minBlockZ + z * this.step, 7) - 0.5f;
							brightness *= 1.0f + cornerRandom * FOREST_GAP_DARKNESS * forest;
						}
					}
				}
				color = multiply(color, brightness);
				
				this.groundColor[x * WIDTH + z] = color;
				this.addTopFace(x, z, color);
			}
		}
	}
	
	private void addTopFace(int x, int z, int color)
	{
		int index = x * CORNERS + z;
		int minMin = this.cornerHeight[index];
		int minMax = this.cornerHeight[index + 1];
		int maxMin = this.cornerHeight[index + CORNERS];
		int maxMax = this.cornerHeight[index + CORNERS + 1];
		
		// the face itself is at a whole block
		int unitsPerBlock = UNITS_PER_BLOCK / this.heightUnit;
		int highest = Math.max(Math.max(minMin, minMax), Math.max(maxMin, maxMax));
		int y = (highest + unitsPerBlock - 1) / unitsPerBlock;
		int top = y * unitsPerBlock;
		this.quadBuilder.addSlopedQuad(
			EDhDirection.UP,
			x * this.step, y, z * this.step,
			this.step, this.step,
			packDrop(top - minMin, 0) | packDrop(top - minMax, 1) | packDrop(top - maxMax, 2) | packDrop(top - maxMin, 3), this.heightUnit,
			color, MAX_LIGHT);
	}
	private static int packDrop(int drop, int corner) { return Math.max(0, Math.min(MAX_DROP, drop)) << (corner * Byte.SIZE); }
	
	/** All water is at the same height, so it can be merged into large faces. */
	private void addWater()
	{
		int y = SeedTerrain.WATER_TOP_Y - this.levelMinY;
		// large faces can't be curved
		int maxSize = (Config.Client.Advanced.Graphics.Experimental.earthCurveRatio.get() == 0) ? WIDTH : 1;
		for (int x = 0; x < WIDTH; x++)
		{
			for (int z = 0; z < WIDTH; z++)
			{
				int color = this.waterColor[x * WIDTH + z];
				if (color == 0)
				{
					continue;
				}
				
				int sizeZ = 1;
				while (z + sizeZ < WIDTH && sizeZ < maxSize && this.waterColor[x * WIDTH + z + sizeZ] == color)
				{
					sizeZ++;
				}
				int sizeX = 1;
				while (x + sizeX < WIDTH && sizeX < maxSize && this.isSameWater(x + sizeX, z, sizeZ, color))
				{
					Arrays.fill(this.waterColor, (x + sizeX) * WIDTH + z, (x + sizeX) * WIDTH + z + sizeZ, 0);
					sizeX++;
				}
				
				this.quadBuilder.addSlopedQuad(
					EDhDirection.UP,
					x * this.step, y, z * this.step,
					sizeX * this.step, sizeZ * this.step,
					0, this.heightUnit,
					color, MAX_LIGHT);
				z += sizeZ - 1;
			}
		}
	}
	private boolean isSameWater(int x, int minZ, int sizeZ, int color)
	{
		for (int z = minZ; z < minZ + sizeZ; z++)
		{
			if (this.waterColor[x * WIDTH + z] != color)
			{
				return false;
			}
		}
		return true;
	}
	
	/** Sections with a different detail level don't have exactly the same height, vertical faces hide the gaps. */
	private void addBorders()
	{
		int last = WIDTH - 1;
		for (int i = 0; i < WIDTH; i++)
		{
			this.addBorder(EDhDirection.WEST, 0, i, i, i + 1, this.groundColor[i]);
			this.addBorder(EDhDirection.EAST, WIDTH, i, WIDTH * CORNERS + i, WIDTH * CORNERS + i + 1, this.groundColor[last * WIDTH + i]);
			this.addBorder(EDhDirection.NORTH, i, 0, i * CORNERS, (i + 1) * CORNERS, this.groundColor[i * WIDTH]);
			this.addBorder(EDhDirection.SOUTH, i, WIDTH, i * CORNERS + WIDTH, (i + 1) * CORNERS + WIDTH, this.groundColor[i * WIDTH + last]);
		}
		
		if (this.step <= MAX_WATER_BORDER_STEP)
		{
			this.addWaterBorder(EDhDirection.WEST, 0, 0, 1);
			this.addWaterBorder(EDhDirection.EAST, last * WIDTH, WIDTH * CORNERS, 1);
			this.addWaterBorder(EDhDirection.NORTH, 0, 0, WIDTH);
			this.addWaterBorder(EDhDirection.SOUTH, last, WIDTH, WIDTH);
		}
	}
	/** Closer water is transparent, without this the sky would be visible below the surface where it ends. */
	private void addWaterBorder(EDhDirection direction, int firstColumn, int firstCorner, int columnStep)
	{
		int cornerStep = (columnStep == 1) ? 1 : CORNERS;
		int unitsPerBlock = UNITS_PER_BLOCK / this.heightUnit;
		int topY = SeedTerrain.WATER_TOP_Y - this.levelMinY;
		int position = (direction == EDhDirection.EAST || direction == EDhDirection.SOUTH) ? WIDTH * this.step : 0;
		for (int start = 0; start < WIDTH; )
		{
			int color = this.floorColor[firstColumn + start * columnStep];
			int height = this.cornerHeight[firstCorner + start * cornerStep];
			int end = start;
			while (end < WIDTH && this.floorColor[firstColumn + end * columnStep] == color)
			{
				end++;
				height = Math.min(height, this.cornerHeight[firstCorner + end * cornerStep]);
			}
			
			if (color != 0)
			{
				int bottomY = Math.max(0, height / unitsPerBlock - Math.max(6, this.step));
				boolean alongX = (columnStep != 1);
				this.quadBuilder.addSlopedQuad(
					direction,
					alongX ? start * this.step : position, bottomY, alongX ? position : start * this.step,
					(end - start) * this.step, Math.max(1, topY - bottomY),
					0, this.heightUnit,
					color, MAX_LIGHT);
			}
			start = end;
		}
	}
	private void addBorder(EDhDirection direction, int x, int z, int firstCorner, int lastCorner, int color)
	{
		if (color == 0)
		{
			return;
		}
		
		int unitsPerBlock = UNITS_PER_BLOCK / this.heightUnit;
		int first = this.cornerHeight[firstCorner];
		int last = this.cornerHeight[lastCorner];
		int y = (Math.max(first, last) + unitsPerBlock - 1) / unitsPerBlock;
		int bottomY = Math.max(0, Math.min(first, last) / unitsPerBlock - Math.max(6, this.step));
		int top = y * unitsPerBlock;
		int firstDrop = top - first;
		int lastDrop = top - last;
		
		// see LodQuadBuilder.DIRECTION_VERTEX_IBO_QUAD for the order
		int drops;
		switch (direction)
		{
			case NORTH:
				drops = packDrop(firstDrop, 1) | packDrop(lastDrop, 2);
				break;
			case SOUTH:
				drops = packDrop(lastDrop, 1) | packDrop(firstDrop, 2);
				break;
			case WEST:
				drops = packDrop(lastDrop, 2) | packDrop(firstDrop, 3);
				break;
			default:
				drops = packDrop(firstDrop, 0) | packDrop(lastDrop, 1);
				break;
		}
		this.quadBuilder.addSlopedQuad(
			direction,
			x * this.step, bottomY, z * this.step,
			this.step, y - bottomY,
			drops, this.heightUnit,
			multiply(color, BORDER_BRIGHTNESS), MAX_LIGHT);
	}
	
	/** In biomes with only a few trees each one is a box. */
	private void addSingleTrees(SeedTerrain.Area area)
	{
		// each biome has a different distance between its trees
		boolean[] biomeDone = new boolean[this.terrain.biomes.length];
		for (int i = 0; i < WIDTH * CORNERS; i++)
		{
			int biome = area.biome[i];
			if (!biomeDone[biome])
			{
				biomeDone[biome] = true;
				SeedTerrain.Look look = this.terrain.looks[biome];
				if (look.leaves != null && look.look.treeShare < SeedTrees.DENSE_SHARE)
				{
					this.addSingleTrees(area, biome, look);
				}
			}
		}
	}
	private void addSingleTrees(SeedTerrain.Area area, int biome, SeedTerrain.Look look)
	{
		int cellWidth = SeedTrees.getCellWidth(look.look);
		int sectionWidth = WIDTH * this.step;
		int maxCellX = Math.floorDiv(this.minBlockX + sectionWidth - 1, cellWidth);
		int maxCellZ = Math.floorDiv(this.minBlockZ + sectionWidth - 1, cellWidth);
		// fewer but wider trees if they are farther away
		int groupWidth = Math.max(1, this.step / MAX_SINGLE_TREE_STEP);
		boolean onlyHalf = this.step > 4 && look.look.treeShare > 0.06f;
		int treeWidth = (SeedTrees.TREE_WIDTH + (onlyHalf ? 2 : 0)) * groupWidth;
		float treeHeight = (float) Math.pow(TREE_GROUP_HEIGHT, Integer.numberOfTrailingZeros(groupWidth));
		float[] height = area.grid.height;
		
		for (int cellX = Math.floorDiv(this.minBlockX, cellWidth); cellX <= maxCellX; cellX++)
		{
			for (int cellZ = Math.floorDiv(this.minBlockZ, cellWidth); cellZ <= maxCellZ; cellZ++)
			{
				if (groupWidth > 1 
					&& (Math.floorMod(cellX, groupWidth) != 0 || Math.floorMod(cellZ, groupWidth) != 0))
				{
					continue;
				}
				if (onlyHalf && ((cellX / groupWidth + cellZ / groupWidth) & 1) != 0)
				{
					continue;
				}
				
				int treeX = SeedTrees.getTreeX(cellX, cellZ, cellWidth) - this.minBlockX;
				int treeZ = SeedTrees.getTreeZ(cellX, cellZ, cellWidth) - this.minBlockZ;
				if (treeX < 0 || treeZ < 0 || treeX >= sectionWidth || treeZ >= sectionWidth)
				{
					continue;
				}
				int centerX = Math.min(sectionWidth - 1, treeX + treeWidth / 2);
				int centerZ = Math.min(sectionWidth - 1, treeZ + treeWidth / 2);
				int x = centerX / this.step;
				int z = centerZ / this.step;
				int index = x * CORNERS + z;
				if (area.biome[index] != biome || this.waterColor[x * WIDTH + z] != 0 || this.cornerUnderwater[index])
				{
					continue;
				}
				
				float shareX = (centerX - x * this.step) / (float) this.step;
				float shareZ = (centerZ - z * this.step) / (float) this.step;
				float near = height[index] + (height[index + 1] - height[index]) * shareZ;
				float far = height[index + CORNERS] + (height[index + CORNERS + 1] - height[index + CORNERS]) * shareZ;
				float ground = near + (far - near) * shareX;
				if (ground < SeedTerrain.WATER_TOP_Y || Math.abs(far - near) > MAX_FOREST_SLOPE * this.step)
				{
					continue;
				}
				
				float treeTop = SeedTrees.getTreeTop(look.look, cellX, cellZ) * treeHeight;
				int bottomY = (int) (ground + treeTop * 0.25f) - this.levelMinY;
				int topY = Math.round(ground + treeTop) - this.levelMinY;
				int blockCount = this.terrain.blocks.length;
				int leaves = look.leaves.pick(SeedTerrain.random(cellX, cellZ, 3));
				int color = this.getColor(biome, leaves, blockCount);
				int topColor = color;
				if (SeedTerrain.isSnowy(look.look, (int) ground, 0.5f))
				{
					// there's only snow on top of the leaves
					topColor = mix(color, SNOW_COLOR, 0.85f);
					color = mix(color, SNOW_COLOR, 0.15f);
				}
				this.addBox(treeX, bottomY, treeZ, treeWidth, Math.max(1, topY - bottomY), color, topColor);
			}
		}
	}
	
	private void addBuildings(SeedTerrain.Area area)
	{
		List<SeedBuilding> buildings = this.terrain.getBuildings(this.pos);
		int sectionWidth = WIDTH * this.step;
		for (int i = 0; i < buildings.size(); i++)
		{
			SeedBuilding building = buildings.get(i);
			int x = building.minX - this.minBlockX;
			int z = building.minZ - this.minBlockZ;
			if (x < 0 || z < 0 || x >= sectionWidth || z >= sectionWidth)
			{
				// part of another section
				continue;
			}
			
			int widthX = building.maxX - building.minX + 1;
			int widthZ = building.maxZ - building.minZ + 1;
			int column = Math.min(WIDTH - 1, (x + widthX / 2) / this.step) * CORNERS + Math.min(WIDTH - 1, (z + widthZ / 2) / this.step);
			int surfaceY = Math.max(SeedTerrain.WATER_TOP_Y, (int) Math.ceil(area.grid.height[column]));
			// the terrain below the building isn't completely flat
			int bottomY = Math.max(0, Math.min(surfaceY, building.getBottom(surfaceY)) - this.step - this.levelMinY);
			int wallTopY = building.getWallTop(surfaceY) - this.levelMinY;
			int topY = building.getTop(surfaceY) - this.levelMinY;
			if (wallTopY <= bottomY)
			{
				continue;
			}
			
			int biome = area.biome[column];
			int wallColor = ColorUtil.setAlpha(this.terrain.levelWrapper.getBlockColor(this.centerPos, this.terrain.biomes[biome], this.emptyDataSource, building.wallBlock), 255);
			int roofColor = ColorUtil.setAlpha(this.terrain.levelWrapper.getBlockColor(this.centerPos, this.terrain.biomes[biome], this.emptyDataSource, building.roofBlock), 255);
			if (this.step > MAX_DETAILED_BUILDING_STEP)
			{
				if (Math.min(widthX, widthZ) * MIN_BUILDING_SHARE >= this.step)
				{
					this.quadBuilder.addSlopedQuad(EDhDirection.UP, x, topY, z, widthX, widthZ, 0, this.heightUnit, roofColor, MAX_LIGHT);
					this.addWalls(x, bottomY, z, widthX, widthZ, Math.max(1, topY - bottomY), mix(wallColor, roofColor, 0.4f));
				}
				continue;
			}
			this.addWalls(x, bottomY, z, widthX, widthZ, wallTopY - bottomY, wallColor);
			this.addRoof(building, x, z, widthX, widthZ, wallTopY, topY, wallColor, roofColor);
		}
	}
	private void addRoof(SeedBuilding building, int x, int z, int widthX, int widthZ, int wallTopY, int topY, int wallColor, int roofColor)
	{
		int unitsPerBlock = UNITS_PER_BLOCK / this.heightUnit;
		int height = Math.min(topY - wallTopY, MAX_DROP / unitsPerBlock);
		if (building.roof == SeedBuilding.ERoof.FLAT || height <= 0)
		{
			this.quadBuilder.addSlopedQuad(EDhDirection.UP, x, topY, z, widthX, widthZ, 0, this.heightUnit, roofColor, MAX_LIGHT);
			this.addWalls(x, wallTopY, z, widthX, widthZ, topY - wallTopY, roofColor);
			return;
		}
		
		// split into 4 parts, one for each corner
		boolean gable = (building.roof == SeedBuilding.ERoof.GABLE);
		boolean ridgeAlongX = building.isLongerInX();
		int drop = height * unitsPerBlock;
		int halfX = widthX / 2;
		int halfZ = widthZ / 2;
		for (int partX = 0; partX <= 1; partX++)
		{
			for (int partZ = 0; partZ <= 1; partZ++)
			{
				int drops = 0;
				for (int corner = 0; corner < 4; corner++)
				{
					// same order as in addTopFace
					boolean atEdgeX = ((corner >= 2 ? 1 : 0) == partX);
					boolean atEdgeZ = ((corner == 1 || corner == 2 ? 1 : 0) == partZ);
					boolean isLow = gable ? (ridgeAlongX ? atEdgeZ : atEdgeX) : (atEdgeX || atEdgeZ);
					drops |= packDrop(isLow ? drop : 0, corner);
				}
				
				float slopeX = (gable && ridgeAlongX) ? 0.0f : height / (float) halfX;
				float slopeZ = (gable && !ridgeAlongX) ? 0.0f : height / (float) halfZ;
				this.quadBuilder.addSlopedQuad(
					EDhDirection.UP,
					x + partX * halfX, wallTopY + height, z + partZ * halfZ,
					(partX == 0) ? halfX : widthX - halfX, (partZ == 0) ? halfZ : widthZ - halfZ,
					drops, this.heightUnit,
					multiply(roofColor, this.getSlopeBrightness(slopeX, slopeZ)), MAX_LIGHT);
			}
		}
		
		if (gable)
		{
			// the triangles below the ridge
			for (int part = 0; part <= 1; part++)
			{
				boolean firstIsLow = (part == 0);
				if (ridgeAlongX)
				{
					int partWidth = firstIsLow ? halfZ : widthZ - halfZ;
					int partZ = z + part * halfZ;
					this.addSide(EDhDirection.WEST, x, wallTopY, partZ, partWidth, height, packDrop(drop, firstIsLow ? 3 : 2), wallColor);
					this.addSide(EDhDirection.EAST, x + widthX, wallTopY, partZ, partWidth, height, packDrop(drop, firstIsLow ? 0 : 1), wallColor);
				}
				else
				{
					int partWidth = firstIsLow ? halfX : widthX - halfX;
					int partX = x + part * halfX;
					this.addSide(EDhDirection.NORTH, partX, wallTopY, z, partWidth, height, packDrop(drop, firstIsLow ? 1 : 2), wallColor);
					this.addSide(EDhDirection.SOUTH, partX, wallTopY, z + widthZ, partWidth, height, packDrop(drop, firstIsLow ? 2 : 1), wallColor);
				}
			}
		}
	}
	
	private void addBox(int x, int y, int z, int width, int height, int color, int topColor)
	{
		this.quadBuilder.addSlopedQuad(EDhDirection.UP, x, y + height, z, width, width, 0, this.heightUnit, topColor, MAX_LIGHT);
		this.addWalls(x, y, z, width, width, height, color);
	}
	private void addWalls(int x, int y, int z, int widthX, int widthZ, int height, int color)
	{
		this.addSide(EDhDirection.WEST, x, y, z, widthZ, height, 0, color);
		this.addSide(EDhDirection.EAST, x + widthX, y, z, widthZ, height, 0, color);
		this.addSide(EDhDirection.NORTH, x, y, z, widthX, height, 0, color);
		this.addSide(EDhDirection.SOUTH, x, y, z + widthZ, widthX, height, 0, color);
	}
	private void addSide(EDhDirection direction, int x, int y, int z, int width, int height, int drops, int color)
	{
		this.quadBuilder.addSlopedQuad(
			direction, x, y, z, width, height, 
			drops, this.heightUnit, 
			multiply(color, this.quadBuilder.getShade(direction)), MAX_LIGHT);
	}
	
	//endregion
	
	
	
	//=======//
	// color //
	//=======//
	//region
	
	private static final int SNOW_COLOR = ColorUtil.argbToInt(255, 249, 254, 254);
	
	private int getColor(int biome, int block, int blockCount)
	{
		int index = biome * blockCount + block;
		int color = this.colorByBiomeAndBlock[index];
		if (color == 0)
		{
			IBlockStateWrapper blockState = this.terrain.blocks[block];
			color = this.terrain.levelWrapper.getBlockColor(this.centerPos, this.terrain.biomes[biome], this.emptyDataSource, blockState);
			if (color == 0)
			{
				color = 1;
			}
			this.colorByBiomeAndBlock[index] = color;
		}
		return color;
	}
	
	/** @param topY the Y above the block */
	private int getGroundColor(int biome, SeedTerrain.Look look, int topY, boolean steep, float patch)
	{
		int blockCount = this.terrain.blocks.length;
		int color;
		if (this.step < MIN_AVERAGE_COLOR_STEP)
		{
			color = this.getColor(biome, this.terrain.pickGroundBlock(look, topY, steep, patch), blockCount);
		}
		else
		{
			SeedTerrain.Mix mix = (topY < SeedTerrain.WATER_TOP_Y) ? look.floor : (steep ? look.steep : (topY < SeedBiomeLook.LOW_MAX_Y ? look.low : look.ground));
			color = this.getAverageColor(biome, mix, topY, patch);
		}
		return ColorUtil.setAlpha(color, 255);
	}
	private int getAverageColor(int biome, SeedTerrain.Mix mix, int topY, float patch)
	{
		int blockCount = this.terrain.blocks.length;
		if (mix.blocks.length == 1 && mix.blocks[0] != SeedTerrain.BANDS)
		{
			return this.getColor(biome, mix.blocks[0], blockCount);
		}
		
		// some of the difference between the blocks is still visible
		int picked = mix.pick(patch);
		float red = 0.0f;
		float green = 0.0f;
		float blue = 0.0f;
		for (int i = 0; i < mix.blocks.length; i++)
		{
			int block = (mix.blocks[i] == SeedTerrain.BANDS) ? this.terrain.firstBandBlock + this.terrain.clayBands.get(topY - 1) : mix.blocks[i];
			int color = this.getColor(biome, block, blockCount);
			float share = mix.shares[i] * 0.6f + (mix.blocks[i] == picked ? 0.4f : 0.0f);
			red += ColorUtil.getRed(color) * share;
			green += ColorUtil.getGreen(color) * share;
			blue += ColorUtil.getBlue(color) * share;
		}
		return ColorUtil.argbToInt(255, (int) red, (int) green, (int) blue);
	}
	
	/** Snow doesn't stay on the sides of blocks. */
	private int getSnowColor(int biome, SeedTerrain.Look look, int topY, float slope, float patch)
	{
		int ground = this.getGroundColor(biome, look, topY, slope > SeedTerrain.STEEP_SLOPE, patch);
		float sideShare = slope / (1.0f + slope);
		return mix(SNOW_COLOR, ground, sideShare);
	}
	
	private int getLeavesColor(int biome, SeedTerrain.Look look, int topY, int x, int z, float patch)
	{
		int color;
		if (this.step < MIN_AVERAGE_COLOR_STEP)
		{
			float random = SeedTerrain.random(this.minBlockX + x * this.step, this.minBlockZ + z * this.step, 3);
			color = this.getColor(biome, look.leaves.pick(random), this.terrain.blocks.length);
		}
		else
		{
			color = this.getAverageColor(biome, look.leaves, topY, patch);
		}
		return SeedTerrain.isSnowy(look.look, topY, patch) ? mix(color, SNOW_COLOR, 0.55f) : ColorUtil.setAlpha(color, 255);
	}
	
	/** Includes the ground below it, so the water doesn't have to be transparent. */
	private void setWaterColor(int index, int biome, SeedTerrain.Look look, float groundHeight, float patch)
	{
		int block = look.water.pick(patch);
		int color = this.getColor(biome, block, this.terrain.blocks.length);
		if (!this.terrain.blocks[block].isLiquid())
		{
			this.waterColor[index] = ColorUtil.setAlpha(color, 255);
			this.floorColor[index] = this.waterColor[index];
			return;
		}
		
		// only a few different colors, otherwise the faces couldn't be merged
		float exactDepth = SeedTerrain.WATER_TOP_Y - groundHeight;
		int depth = WATER_DEPTHS[WATER_DEPTHS.length - 1];
		for (int waterDepth : WATER_DEPTHS)
		{
			if (exactDepth <= waterDepth)
			{
				depth = waterDepth;
				break;
			}
		}
		int floorColor = this.getAverageColor(biome, look.floor, (int) groundHeight, 0.0f);
		float light = Math.max(0.0f, 1.0f - depth / 16.0f);
		floorColor = multiply(floorColor, 0.05f + 0.95f * light * light);
		this.floorColor[index] = ColorUtil.setAlpha(floorColor, 255);
		this.waterColor[index] = mix(floorColor, color, ColorUtil.getAlpha(color) / 255.0f);
	}
	
	/** What the top and the sides of blocks look like together. */
	private float getSlopeBrightness(float slopeX, float slopeZ)
	{
		return (1.0f + slopeX * this.quadBuilder.getShade(EDhDirection.EAST) + slopeZ * this.quadBuilder.getShade(EDhDirection.NORTH))
			/ (1.0f + slopeX + slopeZ);
	}
	
	static int multiply(int color, float brightness)
	{
		return ColorUtil.argbToInt(ColorUtil.getAlpha(color),
			Math.min(255, (int) (ColorUtil.getRed(color) * brightness)),
			Math.min(255, (int) (ColorUtil.getGreen(color) * brightness)),
			Math.min(255, (int) (ColorUtil.getBlue(color) * brightness)));
	}
	/** @return opaque */
	private static int mix(int first, int second, float secondShare)
	{
		float firstShare = 1.0f - secondShare;
		return ColorUtil.argbToInt(255,
			(int) (ColorUtil.getRed(first) * firstShare + ColorUtil.getRed(second) * secondShare),
			(int) (ColorUtil.getGreen(first) * firstShare + ColorUtil.getGreen(second) * secondShare),
			(int) (ColorUtil.getBlue(first) * firstShare + ColorUtil.getBlue(second) * secondShare));
	}
	
	//endregion
	
}
