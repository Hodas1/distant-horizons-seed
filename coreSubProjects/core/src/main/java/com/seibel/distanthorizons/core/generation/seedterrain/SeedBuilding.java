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

import com.seibel.distanthorizons.core.wrapperInterfaces.block.IBlockStateWrapper;

/**
 * A simplified part of a structure (IE a single house in a village). <br>
 * All positions are absolute and inclusive.
 */
public final class SeedBuilding
{
	public enum ERoof { FLAT, GABLE, PYRAMID }
	
	/** height of the walls below a pyramid */
	private static final int PYRAMID_WALL_HEIGHT = 2;
	
	public final int minX, minY, minZ;
	public final int maxX, maxY, maxZ;
	public final IBlockStateWrapper wallBlock;
	public final IBlockStateWrapper roofBlock;
	public final ERoof roof;
	/** true if this stands on the terrain, no matter what the Y positions are */
	private final boolean onSurface;
	
	
	
	public SeedBuilding(
		int minX, int minY, int minZ, int maxX, int maxY, int maxZ,
		IBlockStateWrapper wallBlock, IBlockStateWrapper roofBlock, ERoof roof, boolean onSurface)
	{
		this.minX = minX;
		this.minY = minY;
		this.minZ = minZ;
		this.maxX = maxX;
		this.maxY = maxY;
		this.maxZ = maxZ;
		this.wallBlock = wallBlock;
		this.roofBlock = roofBlock;
		this.roof = roof;
		this.onSurface = onSurface;
	}
	
	
	
	public boolean containsColumn(int blockX, int blockZ)
	{ return blockX >= this.minX && blockX <= this.maxX && blockZ >= this.minZ && blockZ <= this.maxZ; }
	public boolean overlaps(int minBlockX, int minBlockZ, int blockWidth)
	{
		return this.maxX >= minBlockX && this.minX < minBlockX + blockWidth
			&& this.maxZ >= minBlockZ && this.minZ < minBlockZ + blockWidth;
	}
	
	/** true if the roof's ridge goes from west to east */
	public boolean isLongerInX() { return (this.maxX - this.minX) >= (this.maxZ - this.minZ); }
	
	public int getBottom(int surfaceY) { return this.onSurface ? surfaceY : this.minY; }
	/** @return the first Y position above the walls */
	public int getWallTop(int surfaceY)
	{
		int bottomY = this.getBottom(surfaceY);
		int height = (this.maxY - this.minY) + 1;
		switch (this.roof)
		{
			case GABLE: return bottomY + (int) Math.ceil(height * 0.5);
			case PYRAMID: return bottomY + PYRAMID_WALL_HEIGHT;
			default: return bottomY + height - 1;
		}
	}
	/** @return the first Y position above the highest part of the roof */
	public int getTop(int surfaceY)
	{
		int maxTop = this.getBottom(surfaceY) + (this.maxY - this.minY) + 1;
		int widthX = this.maxX - this.minX + 1;
		int widthZ = this.maxZ - this.minZ + 1;
		return (this.roof == ERoof.FLAT) 
			? maxTop 
			: Math.min(maxTop, this.getWallTop(surfaceY) + (Math.min(widthX, widthZ) + 1) / 2);
	}
	/** @return the first Y position above the roof at the given column */
	public int getRoofTop(int blockX, int blockZ, int surfaceY)
	{
		int top = this.getTop(surfaceY);
		if (this.roof == ERoof.FLAT)
		{
			return top;
		}
		
		int xEdgeDistance = Math.min(blockX - this.minX, this.maxX - blockX);
		int zEdgeDistance = Math.min(blockZ - this.minZ, this.maxZ - blockZ);
		int edgeDistance = (this.roof == ERoof.PYRAMID)
			? Math.min(xEdgeDistance, zEdgeDistance)
			// slopes down to the longer sides
			: (this.isLongerInX() ? zEdgeDistance : xEdgeDistance);
		return Math.min(this.getWallTop(surfaceY) + 1 + edgeDistance, top);
	}
	
}
