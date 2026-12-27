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

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The curves Minecraft uses to turn the climate of a position into the shape of its terrain. <br>
 * They are read from the game's own data files and stored as flat arrays.
 */
public final class SeedSpline
{
	public static final int CONTINENTS = 0;
	public static final int EROSION = 1;
	public static final int RIDGES = 2;
	public static final int RIDGES_FOLDED = 3;
	
	/** a constant if {@link SeedSpline#locations} is null */
	private final float constant;
	private final int coordinate;
	private final float[] locations;
	private final float[] derivatives;
	private final SeedSpline[] values;
	
	
	
	//=============//
	// constructor //
	//=============//
	//region
	
	private SeedSpline(float constant)
	{
		this.constant = constant;
		this.coordinate = -1;
		this.locations = null;
		this.derivatives = null;
		this.values = null;
	}
	
	private SeedSpline(int coordinate, float[] locations, float[] derivatives, SeedSpline[] values)
	{
		this.constant = 0;
		this.coordinate = coordinate;
		this.locations = locations;
		this.derivatives = derivatives;
		this.values = values;
	}
	
	/** @throws IllegalArgumentException if the game uses something this class doesn't know */
	public static SeedSpline parse(Object json)
	{
		if (json instanceof Number)
		{
			return new SeedSpline(((Number) json).floatValue());
		}
		
		Map<?, ?> map = (Map<?, ?>) json;
		List<?> points = (List<?>) map.get("points");
		int coordinate = parseCoordinate(map.get("coordinate"));
		float[] locations = new float[points.size()];
		float[] derivatives = new float[points.size()];
		SeedSpline[] values = new SeedSpline[points.size()];
		for (int i = 0; i < points.size(); i++)
		{
			Map<?, ?> point = (Map<?, ?>) points.get(i);
			locations[i] = ((Number) point.get("location")).floatValue();
			derivatives[i] = ((Number) point.get("derivative")).floatValue();
			values[i] = parse(point.get("value"));
		}
		return new SeedSpline(coordinate, locations, derivatives, values);
	}
	private static int parseCoordinate(Object coordinate)
	{
		String name = String.valueOf(coordinate);
		switch (name)
		{
			case "minecraft:overworld/continents":
				return CONTINENTS;
			case "minecraft:overworld/erosion":
				return EROSION;
			case "minecraft:overworld/ridges":
				return RIDGES;
			case "minecraft:overworld/ridges_folded":
				return RIDGES_FOLDED;
			default:
				throw new IllegalArgumentException("Unknown spline coordinate [" + name + "]");
		}
	}
	
	/** Finds every spline in a density function file, no matter how deep it is. */
	public static void findAll(Object json, List<SeedSpline> found)
	{
		if (json instanceof Map)
		{
			Object spline = ((Map<?, ?>) json).get("spline");
			if (spline != null)
			{
				found.add(parse(spline));
				return;
			}
			for (Object child : ((Map<?, ?>) json).values())
			{
				findAll(child, found);
			}
		}
		else if (json instanceof List)
		{
			for (Object child : (List<?>) json)
			{
				findAll(child, found);
			}
		}
	}
	
	public static SeedSpline findOnly(Object json)
	{
		ArrayList<SeedSpline> found = new ArrayList<>();
		findAll(json, found);
		if (found.size() != 1)
		{
			throw new IllegalArgumentException("Expected a single spline, found [" + found.size() + "]");
		}
		return found.get(0);
	}
	
	//endregion
	
	
	
	//============//
	// evaluation //
	//============//
	//region
	
	public float get(float continents, float erosion, float ridges, float ridgesFolded)
	{
		float[] locations = this.locations;
		if (locations == null)
		{
			return this.constant;
		}
		
		float position;
		switch (this.coordinate)
		{
			case CONTINENTS:
				position = continents;
				break;
			case EROSION:
				position = erosion;
				break;
			case RIDGES:
				position = ridges;
				break;
			default:
				position = ridgesFolded;
				break;
		}
		
		int last = locations.length - 1;
		int index = -1;
		while (index < last && locations[index + 1] <= position)
		{
			index++;
		}
		
		if (index < 0)
		{
			return this.extend(0, position, continents, erosion, ridges, ridgesFolded);
		}
		else if (index == last)
		{
			return this.extend(last, position, continents, erosion, ridges, ridgesFolded);
		}
		
		float start = locations[index];
		float width = locations[index + 1] - start;
		float delta = (position - start) / width;
		SeedSpline startSpline = this.values[index];
		SeedSpline endSpline = this.values[index + 1];
		float startValue = (startSpline.locations == null) ? startSpline.constant : startSpline.get(continents, erosion, ridges, ridgesFolded);
		float endValue = (endSpline.locations == null) ? endSpline.constant : endSpline.get(continents, erosion, ridges, ridgesFolded);
		float difference = endValue - startValue;
		float startCurve = this.derivatives[index] * width - difference;
		float endCurve = -this.derivatives[index + 1] * width + difference;
		return startValue + delta * difference + delta * (1.0f - delta) * (startCurve + delta * (endCurve - startCurve));
	}
	private float extend(int index, float position, float continents, float erosion, float ridges, float ridgesFolded)
	{
		float value = this.values[index].get(continents, erosion, ridges, ridgesFolded);
		float derivative = this.derivatives[index];
		return (derivative == 0.0f) ? value : value + derivative * (position - this.locations[index]);
	}
	
	//endregion
	
}
