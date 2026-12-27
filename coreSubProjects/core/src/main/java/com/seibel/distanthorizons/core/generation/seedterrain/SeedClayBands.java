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

/** The colored layers of badlands, the same ones Minecraft (1.18+) creates for a seed. */
public final class SeedClayBands
{
	private static final int BAND_COUNT = 192;
	
	private static final byte ORANGE = 1;
	private static final byte YELLOW = 2;
	private static final byte BROWN = 3;
	private static final byte RED = 4;
	private static final byte WHITE = 5;
	private static final byte LIGHT_GRAY = 6;
	/** indexed by the values returned from {@link SeedClayBands#get} */
	public static final String[] BLOCK_NAMES = {
		"terracotta", "orange_terracotta", "yellow_terracotta", "brown_terracotta", "red_terracotta", "white_terracotta", "light_gray_terracotta"
	};
	
	private final byte[] bands = new byte[BAND_COUNT];
	
	
	
	public SeedClayBands(long seed)
	{
		SeedNoise.Random random = SeedNoise.Random.fromSeed(seed).fork().fromName("minecraft:clay_bands");
		for (int i = 0; i < BAND_COUNT; i++)
		{
			i += random.nextInt(5) + 1;
			if (i < BAND_COUNT)
			{
				this.bands[i] = ORANGE;
			}
		}
		this.addBands(random, 1, YELLOW);
		this.addBands(random, 2, BROWN);
		this.addBands(random, 1, RED);
		
		int whiteBandCount = random.nextInt(15 - 9 + 1) + 9;
		int count = 0;
		for (int i = 0; count < whiteBandCount && i < BAND_COUNT; i += random.nextInt(16) + 4)
		{
			this.bands[i] = WHITE;
			if (i - 1 > 0 && random.nextBoolean())
			{
				this.bands[i - 1] = LIGHT_GRAY;
			}
			if (i + 1 < BAND_COUNT && random.nextBoolean())
			{
				this.bands[i + 1] = LIGHT_GRAY;
			}
			count++;
		}
	}
	private void addBands(SeedNoise.Random random, int minHeight, byte color)
	{
		int count = random.nextInt(15 - 6 + 1) + 6;
		for (int i = 0; i < count; i++)
		{
			int height = minHeight + random.nextInt(3);
			int start = random.nextInt(BAND_COUNT);
			Arrays.fill(this.bands, start, Math.min(start + height, BAND_COUNT), color);
		}
	}
	
	/** @return an index for {@link SeedClayBands#BLOCK_NAMES} */
	public int get(int y) { return this.bands[Math.floorMod(y, BAND_COUNT)]; }
	
}
