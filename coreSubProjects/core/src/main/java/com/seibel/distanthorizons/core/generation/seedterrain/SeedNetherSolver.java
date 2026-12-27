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

import java.io.InputStream;
import java.util.Arrays;
import java.util.Map;
import java.util.function.Function;

/**
 * Calculates where the Nether is solid, without needing any Minecraft code. <br><br>
 *
 * The Overworld has a single surface, so {@link SeedTerrainSolver} only has to look for that.
 * The Nether is a block of netherrack where a 3D noise decides what's hollow, so each column can have multiple floors and ceilings.
 * Minecraft only calculates the noise every 4x8x4 blocks and interpolates everything in between, 
 * here the same is done, but only for the columns that are needed and only between the solid floor and roof. <br><br>
 *
 * Caves carved afterwards, fortresses and bastions are ignored.
 */
public final class SeedNetherSolver
{
	/** the terrain is between 0 and this, there's only air above */
	public static final int TOP_Y = 128;
	/** the Y above the highest lava block */
	public static final int LAVA_TOP_Y = 32;
	
	/** the size of the cells Minecraft interpolates the density in */
	private static final int CELL_WIDTH = 4;
	private static final int CELL_HEIGHT = 8;
	private static final int LEVELS = TOP_Y / CELL_HEIGHT + 1;
	/** everything outside of these is always solid */
	private static final int FIRST_NOISE_LEVEL = 2;
	private static final int LAST_NOISE_LEVEL = 14;
	
	/** the density changes at most once in each cell */
	public static final int MAX_BOUNDARIES = LAST_NOISE_LEVEL - FIRST_NOISE_LEVEL + 3;
	
	public static final int WASTES = 0;
	public static final int SOUL_SAND_VALLEY = 1;
	public static final int CRIMSON_FOREST = 2;
	public static final int WARPED_FOREST = 3;
	public static final int BASALT_DELTAS = 4;
	public static final String[] BIOME_NAMES = { "minecraft:nether_wastes", "minecraft:soul_sand_valley", "minecraft:crimson_forest", "minecraft:warped_forest", "minecraft:basalt_deltas" };
	/** indexed by the biome */
	private static final float[] BIOME_TEMPERATURE = { 0.0f, 0.0f, 0.4f, 0.0f, -0.5f };
	private static final float[] BIOME_VEGETATION = { 0.0f, -0.5f, 0.0f, 0.5f, 0.0f };
	private static final float[] BIOME_OFFSET = { 0.0f, 0.0f, 0.0f, 0.375f, 0.175f };
	
	private final SeedNoise.Blended noise;
	private final SeedNoise.NetherBiome temperatureNoise;
	private final SeedNoise.NetherBiome vegetationNoise;
	
	
	
	/**
	 * @param gameFiles returns a file from the game's "data/minecraft/worldgen" folder
	 * @throws RuntimeException if this version of the game uses a different formula
	 */
	public static SeedNetherSolver create(long seed, Function<String, InputStream> gameFiles)
	{
		Map<?, ?> noise = (Map<?, ?>) SeedTerrainSolver.readJson(gameFiles, "density_function/nether/base_3d_noise.json");
		Map<?, ?> settings = (Map<?, ?>) SeedTerrainSolver.readJson(gameFiles, "noise_settings/nether.json");
		Map<?, ?> size = (Map<?, ?>) settings.get("noise");
		if (!hasNumber(noise, "xz_scale", 0.25) || !hasNumber(noise, "y_scale", 0.375)
			|| !hasNumber(noise, "xz_factor", 80.0) || !hasNumber(noise, "y_factor", 60.0)
			|| !hasNumber(noise, "smear_scale_multiplier", 8.0)
			|| !hasNumber(settings, "sea_level", LAVA_TOP_Y) || !Boolean.TRUE.equals(settings.get("legacy_random_source"))
			|| !hasNumber(size, "min_y", 0) || !hasNumber(size, "height", TOP_Y))
		{
			throw new IllegalArgumentException("Unknown formula for the Nether.");
		}
		return new SeedNetherSolver(seed);
	}
	private static boolean hasNumber(Map<?, ?> map, String key, double expected)
	{
		Object value = map.get(key);
		return value instanceof Number && ((Number) value).doubleValue() == expected;
	}
	
	public SeedNetherSolver(long seed)
	{
		this.noise = SeedNoise.Blended.createForNether(seed);
		this.temperatureNoise = new SeedNoise.NetherBiome(seed, 0);
		this.vegetationNoise = new SeedNoise.NetherBiome(seed, 1);
	}
	
	
	
	/** A grid of columns, indexed by [x * sizeZ + z]. Can be re-used. */
	public static final class Grid
	{
		/** 
		 * [column * {@link SeedNetherSolver#MAX_BOUNDARIES} + i], the Y where solid and hollow parts meet, starting at the top. <br>
		 * The column is solid above the first one, hollow below it, then solid again, and so on. It's always solid at the bottom.
		 */
		public int[] boundaries = new int[0];
		public int[] boundaryCount = new int[0];
		/** index in {@link SeedNetherSolver#BIOME_NAMES} */
		public int[] biome = new int[0];
		
		private float[] temperature = new float[0];
		private float[] vegetation = new float[0];
		/** [level * points + point] */
		private float[] density = new float[0];
		private float[] row = new float[0];
		private int[] columns = new int[0];
		private SeedNoise.Blended.RowBuffer rowBuffer;
		private final SeedNoise.Row noiseRow = new SeedNoise.Row();
		private final float[] columnDensity = new float[LEVELS];
		
		private void ensureCapacity(int size, int pointsX, int pointsZ)
		{
			if (this.biome.length < size)
			{
				this.boundaries = new int[size * MAX_BOUNDARIES];
				this.boundaryCount = new int[size];
				this.biome = new int[size];
				this.temperature = new float[size];
				this.vegetation = new float[size];
			}
			if (this.density.length < pointsX * pointsZ * LEVELS)
			{
				this.density = new float[pointsX * pointsZ * LEVELS];
			}
			if (this.row.length < pointsZ)
			{
				this.row = new float[pointsZ];
				this.columns = new int[pointsZ];
				for (int i = 0; i < pointsZ; i++)
				{
					this.columns[i] = i;
				}
				this.rowBuffer = new SeedNoise.Blended.RowBuffer(pointsZ);
			}
		}
	}
	
	/**
	 * @param minBlockX the first column
	 * @param step blocks between two columns, a power of two
	 */
	public void solve(Grid grid, int minBlockX, int minBlockZ, int step, int sizeX, int sizeZ)
	{
		// Smaller columns are interpolated between the corners of Minecraft's cells.
		// Larger ones only use the corner that's closest, the difference is smaller than the column itself.
		boolean interpolate = (step < CELL_WIDTH);
		int minCellX = Math.floorDiv(minBlockX, CELL_WIDTH);
		int minCellZ = Math.floorDiv(minBlockZ, CELL_WIDTH);
		int pointsX = interpolate ? Math.floorDiv(minBlockX + (sizeX - 1) * step, CELL_WIDTH) - minCellX + 2 : sizeX;
		int pointsZ = interpolate ? Math.floorDiv(minBlockZ + (sizeZ - 1) * step, CELL_WIDTH) - minCellZ + 2 : sizeZ;
		int pointStep = interpolate ? CELL_WIDTH : step;
		int pointCount = pointsX * pointsZ;
		grid.ensureCapacity(sizeX * sizeZ, pointsX, pointsZ);
		
		this.solveBiomes(grid, minBlockX, minBlockZ, step, sizeX, sizeZ);
		this.solveDensity(grid, minCellX * CELL_WIDTH, minCellZ * CELL_WIDTH, pointStep, pointsX, pointsZ);
		
		float[] density = grid.density;
		float[] columnDensity = grid.columnDensity;
		for (int x = 0; x < sizeX; x++)
		{
			for (int z = 0; z < sizeZ; z++)
			{
				int column = x * sizeZ + z;
				if (interpolate)
				{
					int blockX = minBlockX + x * step - minCellX * CELL_WIDTH;
					int blockZ = minBlockZ + z * step - minCellZ * CELL_WIDTH;
					float shareX = (blockX % CELL_WIDTH) / (float) CELL_WIDTH;
					float shareZ = (blockZ % CELL_WIDTH) / (float) CELL_WIDTH;
					int point = (blockX / CELL_WIDTH) * pointsZ + blockZ / CELL_WIDTH;
					for (int level = 0; level < LEVELS; level++)
					{
						int index = level * pointCount + point;
						float near = density[index] + (density[index + 1] - density[index]) * shareZ;
						float far = density[index + pointsZ] + (density[index + pointsZ + 1] - density[index + pointsZ]) * shareZ;
						columnDensity[level] = near + (far - near) * shareX;
					}
				}
				else
				{
					for (int level = 0; level < LEVELS; level++)
					{
						columnDensity[level] = density[level * pointCount + column];
					}
				}
				grid.boundaryCount[column] = findBoundaries(columnDensity, grid.boundaries, column * MAX_BOUNDARIES);
			}
		}
	}
	
	private void solveBiomes(Grid grid, int minBlockX, int minBlockZ, int step, int sizeX, int sizeZ)
	{
		double scale = 0.25;
		this.temperatureNoise.fillSlice(grid.temperature, sizeX, sizeZ, minBlockX * scale, minBlockZ * scale, step * scale, grid.noiseRow);
		this.vegetationNoise.fillSlice(grid.vegetation, sizeX, sizeZ, minBlockX * scale, minBlockZ * scale, step * scale, grid.noiseRow);
		for (int i = 0; i < sizeX * sizeZ; i++)
		{
			int nearestBiome = 0;
			float nearestDistance = Float.MAX_VALUE;
			for (int biome = 0; biome < BIOME_NAMES.length; biome++)
			{
				float temperature = grid.temperature[i] - BIOME_TEMPERATURE[biome];
				float vegetation = grid.vegetation[i] - BIOME_VEGETATION[biome];
				float distance = temperature * temperature + vegetation * vegetation + BIOME_OFFSET[biome] * BIOME_OFFSET[biome];
				if (distance < nearestDistance)
				{
					nearestDistance = distance;
					nearestBiome = biome;
				}
			}
			grid.biome[i] = nearestBiome;
		}
	}
	
	private void solveDensity(Grid grid, int minBlockX, int minBlockZ, int step, int pointsX, int pointsZ)
	{
		// octaves that move the surface by less than what can be seen
		int detail = Math.max(0, 31 - Integer.numberOfLeadingZeros(Math.max(1, step / CELL_WIDTH)));
		int firstLimitOctave = FIRST_VISIBLE_LIMIT_OCTAVE + detail;
		int firstMainOctave = FIRST_VISIBLE_MAIN_OCTAVE + detail;
		
		int pointCount = pointsX * pointsZ;
		float[] density = grid.density;
		for (int level = 0; level < LEVELS; level++)
		{
			int y = level * CELL_HEIGHT;
			float roofShare = Math.min(1.0f, (TOP_Y - y) / 24.0f);
			float floorShare = Math.min(1.0f, (y + 8) / 32.0f);
			float base = FLOOR_DENSITY + (ROOF_DENSITY * (1.0f - roofShare) - FLOOR_DENSITY) * floorShare;
			float noiseShare = roofShare * floorShare;
			
			int start = level * pointCount;
			if (level < FIRST_NOISE_LEVEL || level > LAST_NOISE_LEVEL)
			{
				Arrays.fill(density, start, start + pointCount, 1.0f);
				continue;
			}
			for (int x = 0; x < pointsX; x++)
			{
				this.noise.fillRow(grid.row, grid.columns, pointsZ, minBlockX + x * step, y, minBlockZ, step, firstLimitOctave, firstMainOctave, grid.rowBuffer);
				int rowStart = start + x * pointsZ;
				for (int z = 0; z < pointsZ; z++)
				{
					density[rowStart + z] = base + noiseShare * grid.row[z];
				}
			}
		}
	}
	private static final float FLOOR_DENSITY = 2.5f;
	private static final float ROOF_DENSITY = 0.9375f;
	private static final int FIRST_VISIBLE_LIMIT_OCTAVE = 7;
	private static final int FIRST_VISIBLE_MAIN_OCTAVE = 1;
	
	/** @return the number of boundaries */
	private static int findBoundaries(float[] density, int[] boundaries, int start)
	{
		int count = 0;
		for (int level = LEVELS - 2; level >= 0; level--)
		{
			float low = density[level];
			float high = density[level + 1];
			if ((low > 0.0f) != (high > 0.0f))
			{
				float position = CELL_HEIGHT * low / (low - high);
				// blocks are solid if the density at their lower side is positive
				int y = level * CELL_HEIGHT + ((low > 0.0f) ? (int) Math.ceil(position) : (int) position + 1);
				boundaries[start + count] = Math.min(y, (level + 1) * CELL_HEIGHT);
				count++;
			}
		}
		return count;
	}
	
	/** @return true if the block is solid, only used for tests */
	public static boolean isSolid(Grid grid, int column, int y)
	{
		int below = 0;
		for (int i = 0; i < grid.boundaryCount[column]; i++)
		{
			if (y < grid.boundaries[column * MAX_BOUNDARIES + i])
			{
				below++;
			}
		}
		return (below & 1) == 0;
	}
	
}
