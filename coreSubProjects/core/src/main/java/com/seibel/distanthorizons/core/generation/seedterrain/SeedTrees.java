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
	/** ground covered by a single tree, crowns aren't square */
	private static final float TREE_AREA = 19.0f;
	/** the part of a tree below its leaves */
	static final float TRUNK_SHARE = 0.4f;
	/** squares can't get smaller than a tree */
	private static final int MIN_CELL_WIDTH = 5;
	private static final int MAX_CELL_WIDTH = 128;
	
	private SeedTrees() { }
	
	
	
	/** how many blocks wide the square around each tree is */
	static int getCellWidth(SeedBiomeLook look)
	{ return Math.max(MIN_CELL_WIDTH, Math.min(MAX_CELL_WIDTH, Math.round((float) Math.sqrt(TREE_AREA / look.treeShare)))); }
	
	/** @return X of the tree's first block */
	static int getTreeX(int cellX, int cellZ, int cellWidth)
	{ return cellX * cellWidth + (int) (SeedTerrain.random(cellX, cellZ, 1) * (cellWidth - TREE_WIDTH + 1)); }
	static int getTreeZ(int cellX, int cellZ, int cellWidth)
	{ return cellZ * cellWidth + (int) (SeedTerrain.random(cellX, cellZ, 2) * (cellWidth - TREE_WIDTH + 1)); }
	
	/** @return how far above the ground the top of this tree is */
	static float getTreeTop(SeedBiomeLook look, int cellX, int cellZ)
	{ return look.treeMinTop + (look.treeMaxTop - look.treeMinTop) * SeedTerrain.random(cellX, cellZ, 4); }
	
	/**
	 * @param columnWidth in blocks
	 * @return how far above the ground the top of the tree in this column is, 0 if there isn't one
	 */
	static float getTreeTopAt(SeedBiomeLook look, int blockX, int blockZ, int columnWidth)
	{
		int cellWidth = getCellWidth(look);
		if (columnWidth > cellWidth)
		{
			// the column is larger than a tree and everything around it
			return (SeedTerrain.random(blockX, blockZ, 5) < Math.sqrt(look.treeShare) && look.treeShare >= DENSE_SHARE)
				? getTreeTop(look, blockX, blockZ)
				: 0.0f;
		}
		
		int cellX = Math.floorDiv(blockX, cellWidth);
		int cellZ = Math.floorDiv(blockZ, cellWidth);
		int distanceX = blockX - getTreeX(cellX, cellZ, cellWidth);
		int distanceZ = blockZ - getTreeZ(cellX, cellZ, cellWidth);
		return (distanceX >= 0 && distanceX < TREE_WIDTH && distanceZ >= 0 && distanceZ < TREE_WIDTH)
			? getTreeTop(look, cellX, cellZ)
			: 0.0f;
	}
	
}
