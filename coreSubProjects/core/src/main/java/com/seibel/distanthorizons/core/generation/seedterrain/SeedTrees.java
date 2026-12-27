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

/**
 * Decides where simplified trees are. <br><br>
 *
 * The world is split into squares with one tree each.
 * This only depends on the biome and the position, so a tree stays in the same place at every detail level.
 */
public final class SeedTrees
{
	/** forests with more trees are drawn as a raised surface instead of single trees */
	static final float DENSE_SHARE = 0.28f;
	
	/** width of a normal tree in blocks */
	static final int TREE_WIDTH = 5;
	/** ground covered by a single tree, crowns don't have corners */
	private static final float TREE_AREA = TREE_WIDTH * TREE_WIDTH - 4;
	/** the part of a tree below its leaves */
	static final float TRUNK_SHARE = 0.4f;
	private static final int MIN_CELL_WIDTH = 3;
	private static final int MAX_CELL_WIDTH = 128;
	/** how much lower the outer leaves are */
	private static final float CROWN_EDGE_DROP = 2.0f;
	
	private SeedTrees() { }
	
	
	
	/**
	 * There's one tree in each square with this width.
	 * It can be anywhere in its square, so trees often overlap if there are a lot of them.
	 */
	static int getCellWidth(SeedBiomeLook look)
	{
		double treesPerBlock = -Math.log(1.0 - Math.min(0.95, look.treeShare)) / TREE_AREA;
		return Math.max(MIN_CELL_WIDTH, Math.min(MAX_CELL_WIDTH, (int) Math.round(Math.sqrt(1.0 / treesPerBlock))));
	}
	
	/** @return X of the tree's first block */
	static int getTreeX(int cellX, int cellZ, int cellWidth)
	{ return cellX * cellWidth + (int) (SeedTerrain.random(cellX, cellZ, 1) * cellWidth); }
	static int getTreeZ(int cellX, int cellZ, int cellWidth)
	{ return cellZ * cellWidth + (int) (SeedTerrain.random(cellX, cellZ, 2) * cellWidth); }
	
	/** @return how far above the ground the top of this tree is */
	static float getTreeTop(SeedBiomeLook look, int cellX, int cellZ)
	{ return look.treeMinTop + (look.treeMaxTop - look.treeMinTop) * SeedTerrain.random(cellX, cellZ, 4); }
	
	/**
	 * @param columnWidth in blocks
	 * @return how far above the ground the top of the highest tree in this column is, 0 if there isn't one
	 */
	static float getTreeTopAt(SeedBiomeLook look, int blockX, int blockZ, int columnWidth)
	{
		int cellWidth = getCellWidth(look);
		if (columnWidth > cellWidth * 2 || columnWidth > TREE_WIDTH)
		{
			// the column is larger than a tree and everything around it
			return (look.treeShare >= DENSE_SHARE && SeedTerrain.random(blockX, blockZ, 5) < Math.sqrt(look.treeShare))
				? getTreeTop(look, blockX, blockZ)
				: 0.0f;
		}
		
		float highestTop = 0.0f;
		int maxCellX = Math.floorDiv(blockX, cellWidth);
		int maxCellZ = Math.floorDiv(blockZ, cellWidth);
		// trees that start in one square can end in another
		for (int cellX = Math.floorDiv(blockX - TREE_WIDTH + 1, cellWidth); cellX <= maxCellX; cellX++)
		{
			int distanceToCellX = blockX - cellX * cellWidth;
			for (int cellZ = Math.floorDiv(blockZ - TREE_WIDTH + 1, cellWidth); cellZ <= maxCellZ; cellZ++)
			{
				int x = distanceToCellX - (int) (SeedTerrain.random(cellX, cellZ, 1) * cellWidth);
				if (x < 0 || x >= TREE_WIDTH)
				{
					continue;
				}
				int z = blockZ - getTreeZ(cellX, cellZ, cellWidth);
				if (z < 0 || z >= TREE_WIDTH)
				{
					continue;
				}
				
				boolean atEdgeX = (x == 0 || x == TREE_WIDTH - 1);
				boolean atEdgeZ = (z == 0 || z == TREE_WIDTH - 1);
				if (columnWidth <= 2 && atEdgeX && atEdgeZ)
				{
					continue;
				}
				float top = getTreeTop(look, cellX, cellZ);
				if (columnWidth <= 2 && (atEdgeX || atEdgeZ))
				{
					top = Math.max(1.0f, top - CROWN_EDGE_DROP);
				}
				highestTop = Math.max(highestTop, top);
			}
		}
		return highestTop;
	}
	
}
