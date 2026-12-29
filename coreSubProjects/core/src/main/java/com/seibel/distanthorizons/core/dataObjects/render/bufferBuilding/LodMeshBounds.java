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

package com.seibel.distanthorizons.core.dataObjects.render.bufferBuilding;

import com.seibel.distanthorizons.core.dataObjects.render.ColumnRenderSource;
import com.seibel.distanthorizons.core.enums.EDhDirection;

import java.util.ArrayList;
import java.util.Arrays;

/**
 * What has to be known about a finished mesh to skip the parts of it that can't be seen: <br>
 * - faces that point away from the camera, all faces with the same direction are next to each other in the buffers <br>
 * - whole sections behind a mountain, see {@link com.seibel.distanthorizons.core.render.HorizonCuller} <br><br>
 *
 * All positions are relative to the section's minimum corner.
 */
public final class LodMeshBounds
{
	static final int DIRECTION_COUNT = 6;
	/** the last group are block models, their faces can point anywhere */
	public static final int GROUP_COUNT = DIRECTION_COUNT + 1;
	public static final int ALL_GROUPS = (1 << GROUP_COUNT) - 1;
	
	/** number of columns per section in one direction */
	public static final int COLUMNS = ColumnRenderSource.WIDTH;
	/** number of parts per section in one direction */
	public static final int OCCLUDER_CELLS = 4;
	public static final int NO_OCCLUDER = Integer.MIN_VALUE;
	
	/** faces are slightly larger than their blocks */
	private static final int TOLERANCE = 1;
	
	
	/** Nothing in this mesh is higher */
	public int maxY = 0;
	/** the surface is never below this, caves aren't included */
	public int minSurfaceY = 0;
	/** how much the surface goes up or down between two columns, in blocks per block */
	public float averageSlope = 0.0f;
	/** 
	 * Each part of the section is solid up to this height. <br> 
	 * {@link LodMeshBounds#NO_OCCLUDER} if there may be a way through. 
	 */
	public final int[] occluderY = new int[OCCLUDER_CELLS * OCCLUDER_CELLS];
	/** for each buffer the index of each group's first face, followed by the total number of faces */
	private final ArrayList<int[]> groupStartsByBuffer = new ArrayList<>(3);
	/** the position on the direction's axis from where the first face becomes visible */
	private final int[] firstVisiblePosition = new int[DIRECTION_COUNT];
	
	
	
	LodMeshBounds()
	{
		Arrays.fill(this.occluderY, NO_OCCLUDER);
		for (EDhDirection direction : EDhDirection.ALL)
		{
			// nothing is visible as long as there are no faces
			this.firstVisiblePosition[direction.faceIndex] = isPositive(direction) ? Integer.MAX_VALUE : Integer.MIN_VALUE;
		}
	}
	private static boolean isPositive(EDhDirection direction) { return direction.axisDirection == EDhDirection.AxisDirection.POSITIVE; }
	
	
	
	//==========//
	// building //
	//==========//
	//region
	
	void addGroupStarts(int[] starts) { this.groupStartsByBuffer.add(starts); }
	
	void include(BufferQuad quad, boolean isSloped)
	{
		this.includeHeight(quad);
		
		EDhDirection direction = quad.direction;
		int position;
		switch (direction.axis)
		{
			case X:
				position = quad.x;
				break;
			case Y:
				position = quad.y;
				break;
			default:
				position = quad.z;
				break;
		}
		
		int index = direction.faceIndex;
		if (isSloped && direction.axis == EDhDirection.Axis.Y)
		{
			// can also be visible from below
			this.firstVisiblePosition[index] = isPositive(direction) ? Integer.MIN_VALUE : Integer.MAX_VALUE;
		}
		else if (isPositive(direction))
		{
			// fluids are a bit lower
			this.firstVisiblePosition[index] = Math.min(this.firstVisiblePosition[index], position - TOLERANCE);
		}
		else
		{
			this.firstVisiblePosition[index] = Math.max(this.firstVisiblePosition[index], position + TOLERANCE);
		}
	}
	void includeHeight(BufferQuad quad)
	{
		int height = (quad.direction.axis == EDhDirection.Axis.Y) ? 0 : quad.widthNorthSouthOrHeight;
		this.maxY = Math.max(this.maxY, quad.y + height);
	}
	/**
	 * @param topY the highest face of each column, {@link LodMeshBounds#NO_OCCLUDER} if there isn't one
	 * @param columnWidth in blocks
	 */
	void setSurface(int[] topY, int columnWidth)
	{
		int minSurfaceY = Integer.MAX_VALUE;
		long totalDifference = 0L;
		int count = 0;
		for (int x = 0; x < COLUMNS; x++)
		{
			for (int z = 0; z < COLUMNS; z++)
			{
				int y = topY[x * COLUMNS + z];
				if (y == NO_OCCLUDER)
				{
					continue;
				}
				minSurfaceY = Math.min(minSurfaceY, y);
				
				int previousX = (x > 0) ? topY[(x - 1) * COLUMNS + z] : NO_OCCLUDER;
				int previousZ = (z > 0) ? topY[x * COLUMNS + z - 1] : NO_OCCLUDER;
				if (previousX != NO_OCCLUDER)
				{
					totalDifference += Math.abs(y - previousX);
					count++;
				}
				if (previousZ != NO_OCCLUDER)
				{
					totalDifference += Math.abs(y - previousZ);
					count++;
				}
			}
		}
		this.minSurfaceY = (minSurfaceY == Integer.MAX_VALUE) ? this.maxY : Math.min(minSurfaceY, this.maxY);
		this.averageSlope = (count == 0) ? 0.0f : (float) totalDifference / count / columnWidth;
	}
	/** block models can be larger than their block */
	void includeModel(BufferQuad quad) { this.maxY = Math.max(this.maxY, quad.y + 2); }
	
	//endregion
	
	
	
	//============//
	// visibility //
	//============//
	//region
	
	/** @return one bit for each group that has faces which can be seen from this position */
	public int getVisibleGroups(double cameraX, double cameraY, double cameraZ)
	{
		int visibleGroups = 1 << DIRECTION_COUNT;
		for (EDhDirection direction : EDhDirection.ALL)
		{
			double camera;
			switch (direction.axis)
			{
				case X:
					camera = cameraX;
					break;
				case Y:
					camera = cameraY;
					break;
				default:
					camera = cameraZ;
					break;
			}
			
			int position = this.firstVisiblePosition[direction.faceIndex];
			if (isPositive(direction) ? camera > position : camera < position)
			{
				visibleGroups |= 1 << direction.faceIndex;
			}
		}
		return visibleGroups;
	}
	
	/**
	 * @param ranges will be filled with pairs of: first face, number of faces.
	 * 					Needs at least a length of {@link LodMeshBounds#GROUP_COUNT} + 1.
	 * @return the number of ranges
	 */
	public int getVisibleFaceRanges(int bufferIndex, int visibleGroups, int[] ranges)
	{
		int[] starts = this.groupStartsByBuffer.get(bufferIndex);
		int rangeCount = 0;
		for (int group = 0; group < GROUP_COUNT; group++)
		{
			int start = starts[group];
			int faceCount = starts[group + 1] - start;
			if (faceCount == 0 
				|| (visibleGroups & (1 << group)) == 0)
			{
				continue;
			}
			
			int previous = (rangeCount - 1) * 2;
			if (rangeCount != 0 && ranges[previous] + ranges[previous + 1] == start)
			{
				// directly behind the last range
				ranges[previous + 1] += faceCount;
			}
			else
			{
				ranges[rangeCount * 2] = start;
				ranges[rangeCount * 2 + 1] = faceCount;
				rangeCount++;
			}
		}
		return rangeCount;
	}
	
	//endregion
	
	
	
}
