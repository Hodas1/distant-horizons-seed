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

import java.util.Arrays;
import java.util.concurrent.ConcurrentHashMap;

/** Quickly answers questions about single positions, can be used by multiple threads. */
public final class SeedSurface
{
	private final SeedTerrainSolver solver;
	private final SeedBiomeTable biomeTable;
	/** calculating many positions at once is a lot faster */
	private static final int TILE_WIDTH = 32;
	private static final int TILE_STEP = 4;
	private static final int TILE_CORNERS = TILE_WIDTH / TILE_STEP + 1;
	private static final int MAX_TILE_COUNT = 1024;
	
	private final ConcurrentHashMap<Long, float[]> heightByTile = new ConcurrentHashMap<>();
	private final ThreadLocal<SeedTerrainSolver.Grid> gridRef = ThreadLocal.withInitial(SeedTerrainSolver.Grid::new);
	
	
	
	public SeedSurface(SeedTerrainSolver solver, SeedBiomeTable biomeTable)
	{
		this.solver = solver;
		this.biomeTable = biomeTable;
	}
	
	
	
	/** @return the lowest Y above the ground, water is ignored */
	public int getGroundTopY(int blockX, int blockZ)
	{
		int tileX = Math.floorDiv(blockX, TILE_WIDTH);
		int tileZ = Math.floorDiv(blockZ, TILE_WIDTH);
		long key = ((long) tileX << 32) | (tileZ & 0xFFFFFFFFL);
		float[] height = this.heightByTile.get(key);
		if (height == null)
		{
			SeedTerrainSolver.Grid grid = this.gridRef.get();
			this.solver.solve(grid, tileX * TILE_WIDTH, tileZ * TILE_WIDTH, TILE_STEP, TILE_CORNERS, TILE_CORNERS);
			height = Arrays.copyOf(grid.height, TILE_CORNERS * TILE_CORNERS);
			if (this.heightByTile.size() >= MAX_TILE_COUNT)
			{
				this.heightByTile.clear();
			}
			this.heightByTile.put(key, height);
		}
		
		// Minecraft also only calculates every 4th block
		int x = blockX - tileX * TILE_WIDTH;
		int z = blockZ - tileZ * TILE_WIDTH;
		int index = (x / TILE_STEP) * TILE_CORNERS + z / TILE_STEP;
		float shareX = (x % TILE_STEP) / (float) TILE_STEP;
		float shareZ = (z % TILE_STEP) / (float) TILE_STEP;
		float near = height[index] + (height[index + 1] - height[index]) * shareZ;
		float far = height[index + TILE_CORNERS] + (height[index + TILE_CORNERS + 1] - height[index + TILE_CORNERS]) * shareZ;
		return (int) Math.ceil(near + (far - near) * shareX);
	}
	
	/** @return the biome at the surface */
	public String getBiomeName(int blockX, int blockZ)
	{
		SeedTerrainSolver.Grid grid = this.gridRef.get();
		this.solver.solveClimate(grid, blockX, blockZ, TILE_STEP, 1, 1);
		return this.biomeTable.getBiomeNames()[this.biomeTable.getBiome(grid.temperature[0], grid.vegetation[0], grid.continents[0], grid.erosion[0], grid.ridges[0])];
	}
	
	public String[] getBiomeNames() { return this.biomeTable.getBiomeNames(); }
	
	/**
	 * @param allowedBiomes in the same order as {@link SeedSurface#getBiomeNames}
	 * @return true if one of the biomes is within the given distance, only checks a few positions 
	 */
	public boolean hasBiomeNear(int blockX, int blockZ, int distance, boolean[] allowedBiomes)
	{
		SeedTerrainSolver.Grid grid = this.gridRef.get();
		this.solver.solveClimate(grid, blockX - distance, blockZ - distance, distance, 3, 3);
		for (int i = 0; i < 9; i++)
		{
			if (allowedBiomes[this.biomeTable.getBiome(grid.temperature[i], grid.vegetation[i], grid.continents[i], grid.erosion[i], grid.ridges[i])])
			{
				return true;
			}
		}
		return false;
	}
	
}
