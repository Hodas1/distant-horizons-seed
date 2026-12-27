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

package com.seibel.distanthorizons.core.render;

import com.seibel.distanthorizons.core.dataObjects.render.bufferBuilding.LodBufferContainer;
import com.seibel.distanthorizons.core.dataObjects.render.bufferBuilding.LodMeshBounds;
import com.seibel.distanthorizons.core.pos.DhSectionPos;

import java.util.ArrayList;
import java.util.Arrays;

/**
 * Finds sections that are completely hidden behind closer terrain. <br><br>
 *
 * For a fixed number of directions around the camera it remembers how steep one has to look up
 * to see past all terrain that was added so far. Terrain that stays below that in all directions can't be visible.
 * It never hides too much since only ground that's solid all the way down is used,
 * and it doesn't have to be exact since a section is only skipped as a whole. <br><br>
 *
 * This needs no graphics card, so there's no delay when the camera moves
 * (idea: Lloyd and Egbert, "Horizon Occlusion Culling for Real-time Rendering of Hierarchical Terrains", 2002).
 */
public final class HorizonCuller
{
	private static final int CELLS = LodMeshBounds.OCCLUDER_CELLS;
	private static final int CORNERS = CELLS + 1;
	/** Number of directions, about 1/3 of a degree each */
	private static final int RAY_COUNT = 1024;
	private static final float RAYS_PER_ANGLE = RAY_COUNT / 4.0f;
	private static final float NOTHING_HIDDEN = Float.NEGATIVE_INFINITY;
	/** in blocks, for faces that are slightly larger than their block */
	private static final float HEIGHT_TOLERANCE = 1.0f;
	
	
	/** the steepest slope (height / distance) that's hidden for each direction */
	private final float[] hiddenSlope = new float[RAY_COUNT];
	/** distance in the upper, index in the lower half */
	private long[] nearestDistances = new long[0];
	private long[] farthestDistances = new long[0];
	private final float[] cornerRay = new float[CORNERS * CORNERS];
	
	private double cameraX;
	private double cameraY;
	private double cameraZ;
	/** closer terrain isn't used to hide something */
	private float minOccluderDistance;
	
	
	
	/**
	 * Removes all sections that can't be visible from the list. 
	 *
	 * @param minOccluderDistance should include all real chunks,
	 * 					those can have caves and other openings the player can look through
	 * @return the number of removed sections
	 */
	public int removeHidden(ArrayList<LodBufferContainer> containers, double cameraX, double cameraY, double cameraZ, float minOccluderDistance)
	{
		this.cameraX = cameraX;
		this.cameraY = cameraY;
		this.cameraZ = cameraZ;
		this.minOccluderDistance = minOccluderDistance;
		Arrays.fill(this.hiddenSlope, NOTHING_HIDDEN);
		
		int count = containers.size();
		if (this.nearestDistances.length < count)
		{
			this.nearestDistances = new long[count * 2];
			this.farthestDistances = new long[count * 2];
		}
		for (int i = 0; i < count; i++)
		{
			long pos = containers.get(i).pos;
			float minX = this.getMinX(pos);
			float minZ = this.getMinZ(pos);
			int width = DhSectionPos.getBlockWidth(pos);
			this.nearestDistances[i] = toSortKey(getNearestDistance(minX, minZ, width), i);
			this.farthestDistances[i] = toSortKey(getFarthestDistance(minX, minZ, width), i);
		}
		Arrays.sort(this.nearestDistances, 0, count);
		Arrays.sort(this.farthestDistances, 0, count);
		
		
		int removedCount = 0;
		int nextOccluder = 0;
		for (int i = 0; i < count; i++)
		{
			float nearestDistance = getDistance(this.nearestDistances[i]);
			// only what's completely in front of this section can hide it
			while (nextOccluder < count && getDistance(this.farthestDistances[nextOccluder]) <= nearestDistance)
			{
				LodBufferContainer occluder = containers.get((int) this.farthestDistances[nextOccluder]);
				// hidden terrain can't hide anything that isn't already hidden
				if (occluder != null)
				{
					this.addOccluder(occluder);
				}
				nextOccluder++;
			}
			
			int index = (int) this.nearestDistances[i];
			LodBufferContainer container = containers.get(index);
			if (container.bounds != null && this.isHidden(container, nearestDistance))
			{
				containers.set(index, null);
				removedCount++;
			}
		}
		
		if (removedCount != 0)
		{
			containers.removeIf((container) -> container == null);
		}
		return removedCount;
	}
	
	private void addOccluder(LodBufferContainer container)
	{
		LodMeshBounds bounds = container.bounds;
		int width = DhSectionPos.getBlockWidth(container.pos);
		float minX = this.getMinX(container.pos);
		float minZ = this.getMinZ(container.pos);
		if (bounds == null
			|| getNearestDistance(minX, minZ, width) <= 0
			|| getFarthestDistance(minX, minZ, width) <= this.minOccluderDistance)
		{
			return;
		}
		
		float cellWidth = width / (float) CELLS;
		float centerAngle = getAngle(minX + width * 0.5f, minZ + width * 0.5f);
		for (int x = 0; x < CORNERS; x++)
		{
			for (int z = 0; z < CORNERS; z++)
			{
				this.cornerRay[x * CORNERS + z] = getAngleDifference(getAngle(minX + x * cellWidth, minZ + z * cellWidth), centerAngle) * RAYS_PER_ANGLE;
			}
		}
		
		float centerRay = centerAngle * RAYS_PER_ANGLE;
		float heightOffset = (float) (container.minCornerBlockPos.y - this.cameraY);
		for (int x = 0; x < CELLS; x++)
		{
			for (int z = 0; z < CELLS; z++)
			{
				int occluderY = bounds.occluderY[x * CELLS + z];
				if (occluderY == LodMeshBounds.NO_OCCLUDER)
				{
					continue;
				}
				
				float nearestDistance = getNearestDistance(minX + x * cellWidth, minZ + z * cellWidth, cellWidth);
				if (nearestDistance <= this.minOccluderDistance)
				{
					continue;
				}
				
				float height = occluderY + heightOffset;
				float slope = (height > 0.0f) 
					? height / getFarthestDistance(minX + x * cellWidth, minZ + z * cellWidth, cellWidth) 
					: height / nearestDistance;
				
				int corner = x * CORNERS + z;
				float a = this.cornerRay[corner];
				float b = this.cornerRay[corner + 1];
				float c = this.cornerRay[corner + CORNERS];
				float d = this.cornerRay[corner + CORNERS + 1];
				int firstRay = (int) Math.ceil(centerRay + Math.min(Math.min(a, b), Math.min(c, d)));
				int lastRay = (int) Math.floor(centerRay + Math.max(Math.max(a, b), Math.max(c, d)));
				for (int ray = firstRay; ray <= lastRay; ray++)
				{
					int index = ray & (RAY_COUNT - 1);
					if (this.hiddenSlope[index] < slope)
					{
						this.hiddenSlope[index] = slope;
					}
				}
			}
		}
	}
	
	private boolean isHidden(LodBufferContainer container, float nearestDistance)
	{
		if (nearestDistance <= this.minOccluderDistance)
		{
			return false;
		}
		
		int width = DhSectionPos.getBlockWidth(container.pos);
		float minX = this.getMinX(container.pos);
		float minZ = this.getMinZ(container.pos);
		float height = (float) (container.minCornerBlockPos.y + container.bounds.maxY - this.cameraY) + HEIGHT_TOLERANCE;
		float highestSlope = (height > 0.0f)
			? height / nearestDistance
			: height / getFarthestDistance(minX, minZ, width);
		
		float centerAngle = getAngle(minX + width * 0.5f, minZ + width * 0.5f);
		float a = getAngleDifference(getAngle(minX, minZ), centerAngle);
		float b = getAngleDifference(getAngle(minX + width, minZ), centerAngle);
		float c = getAngleDifference(getAngle(minX, minZ + width), centerAngle);
		float d = getAngleDifference(getAngle(minX + width, minZ + width), centerAngle);
		int firstRay = (int) Math.floor((centerAngle + Math.min(Math.min(a, b), Math.min(c, d))) * RAYS_PER_ANGLE);
		int lastRay = (int) Math.ceil((centerAngle + Math.max(Math.max(a, b), Math.max(c, d))) * RAYS_PER_ANGLE);
		for (int ray = firstRay; ray <= lastRay; ray++)
		{
			if (this.hiddenSlope[ray & (RAY_COUNT - 1)] <= highestSlope)
			{
				return false;
			}
		}
		return true;
	}
	
	
	
	//================//
	// helper methods //
	//================//
	//region
	
	private float getMinX(long pos) { return (float) (DhSectionPos.getMinCornerBlockX(pos) - this.cameraX); }
	private float getMinZ(long pos) { return (float) (DhSectionPos.getMinCornerBlockZ(pos) - this.cameraZ); }
	
	/** 0 if the camera is inside the square */
	private static float getNearestDistance(float minX, float minZ, float width)
	{
		float x = Math.max(0.0f, Math.max(minX, -(minX + width)));
		float z = Math.max(0.0f, Math.max(minZ, -(minZ + width)));
		return (float) Math.sqrt(x * x + z * z);
	}
	private static float getFarthestDistance(float minX, float minZ, float width)
	{
		float x = Math.max(-minX, minX + width);
		float z = Math.max(-minZ, minZ + width);
		return (float) Math.sqrt(x * x + z * z);
	}
	
	/** positive floats have the same order as their bits */
	private static long toSortKey(float distance, int index) { return ((long) Float.floatToRawIntBits(distance) << 32) | index; }
	private static float getDistance(long sortKey) { return Float.intBitsToFloat((int) (sortKey >>> 32)); }
	
	/** 
	 * Increases from 0 to 4 for one turn. <br>
	 * Not linear like a real angle but in the same order, and a lot faster than atan2. 
	 */
	private static float getAngle(float x, float z)
	{
		float sum = Math.abs(x) + Math.abs(z);
		if (sum == 0.0f)
		{
			return 0.0f;
		}
		float ratio = x / sum;
		return (z >= 0.0f) ? 1.0f - ratio : 3.0f + ratio;
	}
	/** @return between -2 and 2 */
	private static float getAngleDifference(float angle, float centerAngle)
	{
		float difference = angle - centerAngle;
		if (difference > 2.0f)
		{
			return difference - 4.0f;
		}
		return (difference < -2.0f) ? difference + 4.0f : difference;
	}
	
	//endregion
	
	
	
}
