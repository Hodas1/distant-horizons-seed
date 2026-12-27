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

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * Calculates the height and climate of overworld terrain directly from the seed. <br><br>
 *
 * Minecraft calculates the density of every point in a chunk and the surface is wherever the density changes its sign.
 * That's a lot of work if the only thing that's needed is the height:
 * <ul>
 * <li>Most of the density only depends on X and Z and is linear in Y,
 *     so the height without the 3D noise can be calculated directly. </li>
 * <li>The 3D noise only moves the surface up or down a few blocks,
 *     so it's only needed for two or three points next to that height instead of for the whole column. </li>
 * <li>Every noise is made of octaves, each one half as large as the previous one.
 *     Octaves that are smaller than a column of the LOD or move the surface by less than what's visible at that distance are skipped,
 *     so the farther away the terrain is, the less work each column needs. </li>
 * <li>Caves are ignored. </li>
 * </ul>
 */
public final class SeedTerrainSolver
{
	/** the size of the cells Minecraft interpolates the density in */
	private static final int CELL_HEIGHT = 8;
	
	public static final int MIN_Y = -64;
	public static final int MAX_Y = 320;
	private static final int MAX_CELL = MAX_Y / CELL_HEIGHT;
	private static final int MIN_CELL = MIN_Y / CELL_HEIGHT;
	public static final int SEA_LEVEL = 63;
	
	/** the 3D noise almost never gets stronger than this */
	private static final float STRONGEST_NOISE = 0.55f;
	
	/** Minecraft moves every climate noise by up to this many blocks */
	private static final int MAX_SHIFT = 16;
	/** the shift can't be seen if the columns are at least as wide as the shift itself */
	private static final int MAX_STEP_WITH_SHIFT = 8;
	
	private final SeedNoise.Normal continentsNoise;
	private final SeedNoise.Normal erosionNoise;
	private final SeedNoise.Normal ridgesNoise;
	private final SeedNoise.Normal temperatureNoise;
	private final SeedNoise.Normal vegetationNoise;
	private final SeedNoise.Normal shiftNoise;
	private final SeedNoise.Normal jaggedNoise;
	private final SeedNoise.Blended blendedNoise;
	
	private final SeedSpline offsetSpline;
	private final SeedSpline factorSpline;
	private final SeedSpline jaggednessSpline;
	private final float offsetConstant;
	
	private static final double JAGGED_SCALE = 1500.0;
	/** smaller octaves of the 3D noise move the surface by less than a tenth of a block */
	private static final int FIRST_VISIBLE_LIMIT_OCTAVE = 11;
	/** terrain with a higher factor is steep enough in Y that the noise can't create overhangs */
	private static final float MIN_FACTOR_FOR_SINGLE_SURFACE = 2.0f;
	
	
	
	//=============//
	// constructor //
	//=============//
	//region
	
	/**
	 * @param gameFiles returns a file from the game's "data/minecraft/worldgen" folder
	 * @throws RuntimeException if the files don't have the expected format
	 */
	public SeedTerrainSolver(long seed, Function<String, InputStream> gameFiles)
	{
		SeedNoise.RandomFactory random = SeedNoise.Random.fromSeed(seed).fork();
		this.continentsNoise = createNoise(random, gameFiles, "continentalness");
		this.erosionNoise = createNoise(random, gameFiles, "erosion");
		this.ridgesNoise = createNoise(random, gameFiles, "ridge");
		this.temperatureNoise = createNoise(random, gameFiles, "temperature");
		this.vegetationNoise = createNoise(random, gameFiles, "vegetation");
		this.shiftNoise = createNoise(random, gameFiles, "offset");
		this.jaggedNoise = createNoise(random, gameFiles, "jagged");
		this.blendedNoise = new SeedNoise.Blended(random);
		
		Object offsetJson = readJson(gameFiles, "density_function/overworld/offset.json");
		this.offsetSpline = SeedSpline.findOnly(offsetJson);
		this.offsetConstant = findSplineOffset(offsetJson);
		this.factorSpline = SeedSpline.findOnly(readJson(gameFiles, "density_function/overworld/factor.json"));
		this.jaggednessSpline = SeedSpline.findOnly(readJson(gameFiles, "density_function/overworld/jaggedness.json"));
	}
	
	private static SeedNoise.Normal createNoise(SeedNoise.RandomFactory random, Function<String, InputStream> gameFiles, String name)
	{
		Map<?, ?> json = (Map<?, ?>) readJson(gameFiles, "noise/" + name + ".json");
		int firstOctave;
		double[] amplitudes;
		if (json.containsKey("firstOctave"))
		{
			firstOctave = ((Number) json.get("firstOctave")).intValue();
			amplitudes = toArray((List<?>) json.get("amplitudes"), -1);
		}
		else
		{
			// 26.3 and newer
			firstOctave = ((Number) json.get("base_octave")).intValue();
			amplitudes = toArray((List<?>) json.get("amplitude_modifiers"), ((Number) json.get("octave_count")).intValue());
		}
		return new SeedNoise.Normal(random, "minecraft:" + name, firstOctave, amplitudes);
	}
	private static double[] toArray(List<?> list, int size)
	{
		double[] array = new double[size == -1 ? list.size() : size];
		for (int i = 0; i < array.length; i++)
		{
			array[i] = (list == null || i >= list.size()) ? 1.0 : ((Number) list.get(i)).doubleValue();
		}
		return array;
	}
	
	/** The spline is added to a constant. */
	private static float findSplineOffset(Object json)
	{
		if (json instanceof Map)
		{
			Map<?, ?> map = (Map<?, ?>) json;
			if ("minecraft:add".equals(map.get("type")))
			{
				Object first = map.containsKey("left") ? map.get("left") : map.get("argument1");
				Object second = map.containsKey("right") ? map.get("right") : map.get("argument2");
				if (first instanceof Number && isSpline(second))
				{
					return ((Number) first).floatValue();
				}
				if (second instanceof Number && isSpline(first))
				{
					return ((Number) second).floatValue();
				}
			}
			for (Object child : map.values())
			{
				float result = findSplineOffset(child);
				if (!Float.isNaN(result))
				{
					return result;
				}
			}
		}
		return Float.NaN;
	}
	private static boolean isSpline(Object json) { return json instanceof Map && ((Map<?, ?>) json).containsKey("spline"); }
	
	private static Object readJson(Function<String, InputStream> gameFiles, String path)
	{
		try (InputStream stream = gameFiles.apply(path))
		{
			if (stream == null)
			{
				throw new IllegalArgumentException("Missing terrain file [" + path + "]");
			}
			ByteArrayOutputStream bytes = new ByteArrayOutputStream();
			byte[] buffer = new byte[8192];
			int count;
			while ((count = stream.read(buffer)) != -1)
			{
				bytes.write(buffer, 0, count);
			}
			return SimpleJson.parse(new String(bytes.toByteArray(), StandardCharsets.UTF_8));
		}
		catch (IOException e)
		{
			throw new IllegalArgumentException("Unable to read terrain file [" + path + "]", e);
		}
	}
	
	//endregion
	
	
	
	//=========//
	// solving //
	//=========//
	//region
	
	/** A grid of columns, indexed by [x * sizeZ + z]. Can be re-used. */
	public static final class Grid
	{
		/** the lowest Y above the ground, doesn't include water */
		public float[] height = new float[0];
		public float[] continents;
		public float[] erosion;
		public float[] ridges;
		public float[] temperature;
		public float[] vegetation;
		private float[] jagged;
		private float[] shift;
		/** the climate before it was shifted, larger than the grid */
		private float[] unshifted = new float[0];
		private RowState rowState;
		
		private RowState getRowState(int sizeZ)
		{
			if (this.rowState == null || this.rowState.cell.length < sizeZ)
			{
				this.rowState = new RowState(sizeZ);
			}
			return this.rowState;
		}
		
		private void ensureCapacity(int size)
		{
			if (this.height.length >= size)
			{
				return;
			}
			this.height = new float[size];
			this.continents = new float[size];
			this.erosion = new float[size];
			this.ridges = new float[size];
			this.temperature = new float[size];
			this.vegetation = new float[size];
			this.jagged = new float[size];
			this.shift = new float[size];
		}
	}
	
	/**
	 * @param minBlockX the first column
	 * @param step blocks between two columns
	 */
	public void solve(Grid grid, int minBlockX, int minBlockZ, int step, int sizeX, int sizeZ)
	{
		int size = sizeX * sizeZ;
		grid.ensureCapacity(size);
		
		this.solveClimate(grid, minBlockX, minBlockZ, step, sizeX, sizeZ);
		
		boolean jaggedFilled = false;
		int detail = Math.max(0, 31 - Integer.numberOfLeadingZeros(Math.max(1, step / 4)));
		int firstLimitOctave = Math.min(FIRST_VISIBLE_LIMIT_OCTAVE + detail, 14);
		int firstMainOctave = Math.min(3 + detail / 2, 6);
		
		RowState state = grid.getRowState(sizeZ);
		for (int x = 0; x < sizeX; x++)
		{
			for (int z = 0; z < sizeZ; z++)
			{
				int index = x * sizeZ + z;
				float continents = grid.continents[index];
				float erosion = grid.erosion[index];
				float ridges = grid.ridges[index];
				float ridgesFolded = -3.0f * (Math.abs(Math.abs(ridges) - 0.6666667f) - 0.33333334f);
				
				float offset = this.offsetConstant + this.offsetSpline.get(continents, erosion, ridges, ridgesFolded);
				float jaggedness = this.jaggednessSpline.get(continents, erosion, ridges, ridgesFolded);
				if (jaggedness != 0.0f)
				{
					if (!jaggedFilled)
					{
						this.jaggedNoise.fillSlice(grid.jagged, sizeX, sizeZ, minBlockX, minBlockZ, step, JAGGED_SCALE, 0.01f * Math.max(1, step / 4), state.buffer.row);
						jaggedFilled = true;
					}
					float jagged = grid.jagged[index];
					offset += jaggedness * (jagged > 0.0f ? jagged : jagged * 0.5f);
				}
				state.offset[z] = offset;
				state.factor[z] = this.factorSpline.get(continents, erosion, ridges, ridgesFolded);
			}
			this.findHeights(state, grid.height, x * sizeZ, minBlockX + x * step, minBlockZ, step, sizeZ, firstLimitOctave, firstMainOctave);
		}
	}
	
	/** what's needed to calculate the heights of a single row */
	private static final class RowState
	{
		private final float[] offset;
		private final float[] factor;
		/** the cell whose density is calculated next, {@link Integer#MIN_VALUE} if the column is done */
		private final int[] cell;
		private final float[] density;
		/** -1 if there's air at the last cell, 1 for ground and 0 if nothing is known yet */
		private final byte[] side;
		private final int[] columns;
		private final float[] noise;
		private final SeedNoise.Blended.RowBuffer buffer;
		
		private RowState(int size)
		{
			this.offset = new float[size];
			this.factor = new float[size];
			this.cell = new int[size];
			this.density = new float[size];
			this.side = new byte[size];
			this.columns = new int[size];
			this.noise = new float[size];
			this.buffer = new SeedNoise.Blended.RowBuffer(size);
		}
	}
	
	/**
	 * Density = (1 - y / 128 + offset) * factor + 3D noise,
	 * and the surface is where it changes its sign. <br><br>
	 *
	 * Starting at the height without the 3D noise, each column goes up or down one cell at a time until it finds the surface,
	 * usually that's the case after two cells.
	 * Columns with the same Y are calculated together.
	 */
	private void findHeights(RowState state, float[] height, int heightStart, int blockX, int minBlockZ, int step, int sizeZ, int firstLimitOctave, int firstMainOctave)
	{
		int remaining = sizeZ;
		for (int z = 0; z < sizeZ; z++)
		{
			float smoothHeight = 128.0f * (1.0f + state.offset[z]);
			// Stretched out terrain can have more than one surface, so it needs to be searched from the top.
			if (state.factor[z] < MIN_FACTOR_FOR_SINGLE_SURFACE)
			{
				smoothHeight += 128.0f * STRONGEST_NOISE / state.factor[z];
			}
			state.cell[z] = Math.max(MIN_CELL + 1, Math.min(MAX_CELL, Math.round(smoothHeight / CELL_HEIGHT)));
			state.side[z] = 0;
		}
		
		while (remaining > 0)
		{
			// group the columns by height
			int cell = Integer.MIN_VALUE;
			int count = 0;
			for (int z = 0; z < sizeZ; z++)
			{
				if (state.cell[z] == Integer.MIN_VALUE)
				{
					continue;
				}
				if (cell == Integer.MIN_VALUE)
				{
					cell = state.cell[z];
				}
				if (state.cell[z] == cell)
				{
					state.columns[count++] = z;
				}
			}
			
			int y = cell * CELL_HEIGHT;
			this.blendedNoise.fillRow(state.noise, state.columns, count, blockX, y, minBlockZ, step, firstLimitOctave, firstMainOctave, state.buffer);
			for (int i = 0; i < count; i++)
			{
				int z = state.columns[i];
				float shape = (1.0f - y / 128.0f + state.offset[z]) * state.factor[z];
				float density = 4.0f * (shape > 0.0f ? shape : shape * 0.25f) + state.noise[i];
				if (y > 240)
				{
					// the top of the world is always empty
					float alpha = Math.max(0.0f, (256 - y) / 16.0f);
					density = -0.078125f + alpha * (density + 0.078125f);
				}
				
				byte side = (byte) (density > 0.0f ? 1 : -1);
				if (state.side[z] == -side)
				{
					// the surface is between the last two cells
					float upperDensity = (side == 1) ? state.density[z] : density;
					float lowerDensity = (side == 1) ? density : state.density[z];
					int lowerY = (side == 1) ? y : y - CELL_HEIGHT;
					height[heightStart + z] = lowerY + CELL_HEIGHT * lowerDensity / (lowerDensity - upperDensity);
					state.cell[z] = Integer.MIN_VALUE;
					remaining--;
				}
				else if (cell + side <= MIN_CELL || cell + side > MAX_CELL)
				{
					height[heightStart + z] = (side == 1) ? MAX_Y : MIN_Y;
					state.cell[z] = Integer.MIN_VALUE;
					remaining--;
				}
				else
				{
					state.side[z] = side;
					state.density[z] = density;
					state.cell[z] = cell + side;
				}
			}
		}
	}
	
	void solveClimate(Grid grid, int minBlockX, int minBlockZ, int step, int sizeX, int sizeZ)
	{
		grid.ensureCapacity(sizeX * sizeZ);
		
		// what's still visible doubles with the size of the columns
		float tolerance = Math.min(0.0006f * Math.max(1, step / 4), 0.012f);
		SeedNoise.Normal[] noises = { this.continentsNoise, this.erosionNoise, this.ridgesNoise, this.temperatureNoise, this.vegetationNoise };
		SeedNoise.Row row = grid.getRowState(sizeZ).buffer.row;
		float[][] outputs = { grid.continents, grid.erosion, grid.ridges, grid.temperature, grid.vegetation };
		if (step > MAX_STEP_WITH_SHIFT)
		{
			for (int i = 0; i < noises.length; i++)
			{
				noises[i].fillSlice(outputs[i], sizeX, sizeZ, minBlockX, minBlockZ, step, CLIMATE_SCALE, tolerance, row);
			}
			return;
		}
		
		// Calculating the shifted noises directly would be slow since every column would be somewhere else.
		// They are smooth though, so they can be calculated for a normal grid that's then distorted.
		int border = MAX_SHIFT / step + 1;
		int borderSizeX = sizeX + border * 2 + 1;
		int borderSizeZ = sizeZ + border * 2 + 1;
		if (grid.unshifted.length < borderSizeX * borderSizeZ)
		{
			grid.unshifted = new float[borderSizeX * borderSizeZ];
		}
		
		int size = sizeX * sizeZ;
		float[] shiftX = grid.shift;
		// re-used until the heights are calculated
		float[] shiftZ = grid.height;
		// shift in blocks / step
		float shiftScale = 4.0f / (float) CLIMATE_SCALE / step;
		this.shiftNoise.fillSlice(shiftX, sizeX, sizeZ, minBlockX, minBlockZ, step, 0.25, 0.0f, row);
		for (int i = 0; i < size; i++)
		{
			int blockX = minBlockX + (i / sizeZ) * step;
			int blockZ = minBlockZ + (i % sizeZ) * step;
			shiftX[i] = Math.max(-border, Math.min(border, shiftX[i] * shiftScale)) + border;
			shiftZ[i] = Math.max(-border, Math.min(border, this.shiftNoise.get(blockZ * 0.25, blockX * 0.25, 0.0) * shiftScale)) + border;
		}
		
		float[] unshifted = grid.unshifted;
		for (int i = 0; i < noises.length; i++)
		{
			noises[i].fillSlice(unshifted, borderSizeX, borderSizeZ, minBlockX - border * step, minBlockZ - border * step, step, CLIMATE_SCALE, tolerance, row);
			float[] output = outputs[i];
			for (int x = 0; x < sizeX; x++)
			{
				for (int z = 0; z < sizeZ; z++)
				{
					int index = x * sizeZ + z;
					float unshiftedX = x + shiftX[index];
					float unshiftedZ = z + shiftZ[index];
					int cellX = (int) unshiftedX;
					int cellZ = (int) unshiftedZ;
					float deltaX = unshiftedX - cellX;
					float deltaZ = unshiftedZ - cellZ;
					int corner = cellX * borderSizeZ + cellZ;
					float value0 = unshifted[corner] + deltaZ * (unshifted[corner + 1] - unshifted[corner]);
					float value1 = unshifted[corner + borderSizeZ] + deltaZ * (unshifted[corner + borderSizeZ + 1] - unshifted[corner + borderSizeZ]);
					output[index] = value0 + deltaX * (value1 - value0);
				}
			}
		}
	}
	private static final double CLIMATE_SCALE = 0.25;
	
	//endregion
	
}
