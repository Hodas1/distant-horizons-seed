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
import java.util.List;
import java.util.TreeSet;

/**
 * Finds the biome for a climate. <br><br>
 *
 * Minecraft describes each biome with boxes in "climate space" and searches a tree for the box that's the closest to the current climate.
 * All boxes start and end at only a few different values.
 * If climate space is cut at all of those values, every point inside a piece has the same closest box,
 * so the search only has to happen once per piece and afterwards it's a simple array lookup.
 */
public final class SeedBiomeTable
{
	/** temperature, vegetation, continents, erosion and ridges; the depth is always 0 on the surface */
	public static final int AXIS_COUNT = 5;
	
	/** [box * AXIS_COUNT * 2 + axis * 2 + (0 = min, 1 = max)] */
	private final short[] boxes;
	private final short[] biomeByBox;
	private final String[] biomeNames;
	
	private final short[][] cuts = new short[AXIS_COUNT][];
	private final int[] strides = new int[AXIS_COUNT];
	/** biome index + 1, 0 if it hasn't been searched yet. Races are harmless since every thread finds the same value. */
	private final byte[] biomeByPiece;
	
	
	
	public static final class Box
	{
		public final String biomeName;
		/** quantized like in Minecraft: climate * 10,000 */
		public final long[] minMax;
		
		/** @param minMax min and max of temperature, vegetation, continents, erosion and ridges */
		public Box(String biomeName, long[] minMax)
		{
			this.biomeName = biomeName;
			this.minMax = minMax;
		}
	}
	
	/** @param boxList only the ones for the surface */
	public SeedBiomeTable(List<Box> boxList)
	{
		this.boxes = new short[boxList.size() * AXIS_COUNT * 2];
		this.biomeByBox = new short[boxList.size()];
		java.util.ArrayList<String> names = new java.util.ArrayList<>();
		for (int i = 0; i < boxList.size(); i++)
		{
			Box box = boxList.get(i);
			for (int j = 0; j < AXIS_COUNT * 2; j++)
			{
				this.boxes[i * AXIS_COUNT * 2 + j] = (short) box.minMax[j];
			}
			int nameIndex = names.indexOf(box.biomeName);
			if (nameIndex == -1)
			{
				nameIndex = names.size();
				names.add(box.biomeName);
			}
			this.biomeByBox[i] = (short) nameIndex;
		}
		this.biomeNames = names.toArray(new String[0]);
		if (this.biomeNames.length > 254)
		{
			throw new IllegalArgumentException("Too many biomes: [" + this.biomeNames.length + "]");
		}
		
		int pieceCount = 1;
		for (int axis = 0; axis < AXIS_COUNT; axis++)
		{
			TreeSet<Short> values = new TreeSet<>();
			for (int i = 0; i < boxList.size(); i++)
			{
				values.add(this.boxes[(i * AXIS_COUNT + axis) * 2]);
				values.add(this.boxes[(i * AXIS_COUNT + axis) * 2 + 1]);
			}
			this.cuts[axis] = new short[values.size()];
			int index = 0;
			for (short value : values)
			{
				this.cuts[axis][index++] = value;
			}
			this.strides[axis] = pieceCount;
			pieceCount *= values.size() + 1;
		}
		this.biomeByPiece = new byte[pieceCount];
	}
	
	public String[] getBiomeNames() { return this.biomeNames; }
	
	/** @return an index for {@link SeedBiomeTable#getBiomeNames()} */
	public int getBiome(float temperature, float vegetation, float continents, float erosion, float ridges)
	{
		int piece = this.getPiece(0, temperature) + this.getPiece(1, vegetation) + this.getPiece(2, continents) + this.getPiece(3, erosion) + this.getPiece(4, ridges);
		int biome = this.biomeByPiece[piece] & 255;
		if (biome == 0)
		{
			biome = this.search((int) (temperature * 10000.0f), (int) (vegetation * 10000.0f), (int) (continents * 10000.0f), (int) (erosion * 10000.0f), (int) (ridges * 10000.0f)) + 1;
			this.biomeByPiece[piece] = (byte) biome;
		}
		return biome - 1;
	}
	private int getPiece(int axis, float climate)
	{
		int value = (int) (climate * 10000.0f);
		short[] axisCuts = this.cuts[axis];
		int index = 0;
		while (index < axisCuts.length && axisCuts[index] <= value)
		{
			index++;
		}
		return index * this.strides[axis];
	}
	private int search(int... climate)
	{
		long closestDistance = Long.MAX_VALUE;
		int closestBox = 0;
		for (int box = 0; box < this.biomeByBox.length; box++)
		{
			long distance = 0;
			for (int axis = 0; axis < AXIS_COUNT && distance < closestDistance; axis++)
			{
				int index = (box * AXIS_COUNT + axis) * 2;
				long difference = Math.max(0, Math.max(climate[axis] - this.boxes[index + 1], this.boxes[index] - climate[axis]));
				distance += difference * difference;
			}
			if (distance < closestDistance)
			{
				closestDistance = distance;
				closestBox = box;
				if (distance == 0)
				{
					break;
				}
			}
		}
		return this.biomeByBox[closestBox];
	}
	
	@Override
	public String toString() { return "biomes: " + this.biomeNames.length + ", boxes: " + this.biomeByBox.length + ", pieces: " + this.biomeByPiece.length + " " + Arrays.toString(this.strides); }
	
}
