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

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * What the surface of a biome is made of. <br>
 * The format is described in the resource file.
 */
public final class SeedBiomeLook
{
	private static final String FILE_PATH = "/assets/distanthorizons/seed_terrain_biomes.txt";
	private static final String DEFAULT_NAME = "default";
	
	/** a block whose type depends on its Y position */
	public static final String CLAY_BANDS = "#bands";
	public static final int NO_SNOW = Integer.MAX_VALUE;
	
	public BlockMix ground;
	/** used instead of {@link SeedBiomeLook#ground} below {@link SeedBiomeLook#LOW_MAX_Y} */
	public BlockMix low;
	public static final int LOW_MAX_Y = 74;
	public BlockMix steep;
	public BlockMix floor;
	public BlockMix water = new BlockMix("water");
	/** there's snow at and above this Y */
	public int snowMinY = NO_SNOW;
	
	/** how much of the ground is below trees, 0 if there aren't any */
	public float treeShare = 0.0f;
	/** how far above the ground the top of a tree is */
	public float treeMinTop = 0.0f;
	public float treeMaxTop = 0.0f;
	public BlockMix leaves = null;
	
	
	
	/** Blocks and how common they are. */
	public static final class BlockMix
	{
		public final String[] names;
		/** adds up to 1 */
		public final float[] shares;
		
		public BlockMix(String text)
		{
			String[] parts = text.split(",");
			this.names = new String[parts.length];
			this.shares = new float[parts.length];
			float sum = 0.0f;
			for (int i = 0; i < parts.length; i++)
			{
				int separatorIndex = parts[i].indexOf(':');
				this.names[i] = (separatorIndex == -1) ? parts[i] : parts[i].substring(0, separatorIndex);
				this.shares[i] = (separatorIndex == -1) ? 1.0f : Float.parseFloat(parts[i].substring(separatorIndex + 1));
				sum += this.shares[i];
			}
			for (int i = 0; i < parts.length; i++)
			{
				this.shares[i] /= sum;
			}
		}
	}
	
	
	
	private SeedBiomeLook(String[] values)
	{
		for (int i = 1; i < values.length; i++)
		{
			int separatorIndex = values[i].indexOf('=');
			String key = values[i].substring(0, separatorIndex);
			String value = values[i].substring(separatorIndex + 1);
			switch (key)
			{
				case "ground":
					this.ground = new BlockMix(value);
					break;
				case "low":
					this.low = new BlockMix(value);
					break;
				case "steep":
					this.steep = new BlockMix(value);
					break;
				case "floor":
					this.floor = new BlockMix(value);
					break;
				case "water":
					this.water = new BlockMix(value);
					break;
				case "snow":
					this.snowMinY = Integer.parseInt(value);
					break;
				case "trees":
					String[] parts = value.split("/");
					this.treeShare = Float.parseFloat(parts[0]);
					this.treeMinTop = Float.parseFloat(parts[1]);
					this.treeMaxTop = Float.parseFloat(parts[2]);
					this.leaves = new BlockMix(parts[3]);
					break;
				default:
					throw new IllegalArgumentException("Unknown key [" + key + "]");
			}
		}
		
		if (this.low == null)
		{
			this.low = this.ground;
		}
		if (this.steep == null)
		{
			this.steep = this.ground;
		}
	}
	
	/** Biomes that aren't in the file (added by a mod or a newer Minecraft version) look like grass. */
	public static SeedBiomeLook[] load(String[] biomeNames)
	{
		Map<String, SeedBiomeLook> lookByName = new HashMap<>();
		try (InputStream stream = SeedBiomeLook.class.getResourceAsStream(FILE_PATH);
			BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8)))
		{
			String line;
			while ((line = reader.readLine()) != null)
			{
				line = line.trim();
				if (!line.isEmpty() && !line.startsWith("#"))
				{
					String[] values = line.split("\\s+");
					lookByName.put(values[0], new SeedBiomeLook(values));
				}
			}
		}
		catch (IOException e)
		{
			throw new IllegalStateException("Unable to read [" + FILE_PATH + "]", e);
		}
		
		SeedBiomeLook[] looks = new SeedBiomeLook[biomeNames.length];
		for (int i = 0; i < biomeNames.length; i++)
		{
			String name = biomeNames[i].substring(biomeNames[i].indexOf(':') + 1);
			SeedBiomeLook look = lookByName.get(name);
			looks[i] = (look != null) ? look : lookByName.get(DEFAULT_NAME);
		}
		return looks;
	}
	
}
