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

/**
 * Decides which sections need more detail while the camera is zoomed in. <br><br>
 *
 * Zooming in makes everything along the view look closer, up to the end of the render distance.
 * Most of that is hidden behind hills or seen from such a flat angle that many columns share a single pixel,
 * so instead of the distance alone the size of the columns on the screen is used.
 */
public final class ZoomDetail
{
	/** splitting columns that are smaller than this doesn't change the picture */
	public static final double MIN_COLUMN_AREA_IN_PIXELS = 2.0;
	/** everything larger looks equally coarse */
	private static final double MAX_COLUMN_AREA_IN_PIXELS = 64.0;
	/** a single tower or cliff in a flat section still has a visible outline */
	private static final double RELIEF_WEIGHT = 0.5;
	/** how important the center of the screen is, lower numbers are more important */
	private static final double CENTER_WEIGHT = 0.25;
	
	/** the terrain directly next to the screen is included as well */
	private static final double SCREEN_PADDING = 1.15;
	
	private ZoomDetail() { }
	
	
	
	/**
	 * @param columnWidth in blocks
	 * @param heightDifference between the camera and the column, in blocks
	 * @param slope how much the terrain goes up and down, in blocks per block
	 * @param pixelsPerTangent see {@link CameraZoom#pixelsPerTangent}
	 * @return how many pixels a single column covers
	 */
	public static double getColumnArea(double columnWidth, double distance, double heightDifference, double slope, double pixelsPerTangent)
	{
		double columnPixels = columnWidth / distance * pixelsPerTangent;
		// flat ground is only visible because it's above or below the camera
		double visibleHeight = Math.abs(heightDifference) / distance + slope;
		return columnPixels * columnPixels * visibleHeight;
	}
	/** @return how many pixels a column of this section covers on average */
	public static double getColumnArea(LodBufferContainer container, CameraZoom zoom)
	{
		LodMeshBounds bounds = container.bounds;
		if (bounds == null)
		{
			return MAX_COLUMN_AREA_IN_PIXELS;
		}
		
		double width = DhSectionPos.getBlockWidth(container.pos);
		double slope = bounds.averageSlope + RELIEF_WEIGHT * (bounds.maxY - bounds.minSurfaceY) / width;
		return getColumnArea(
			width / LodMeshBounds.COLUMNS, getDistance(container.pos, zoom), getCenterY(container, bounds) - zoom.cameraY, 
			slope, zoom.pixelsPerTangent);
	}
	
	/** @return true if smaller columns would change what's on the screen, doesn't check if something is in front of the section */
	public static boolean needsMoreDetail(LodBufferContainer container, CameraZoom zoom)
	{
		return getColumnArea(container, zoom) >= MIN_COLUMN_AREA_IN_PIXELS
			&& isBetweenTopAndBottom(container, zoom);
	}
	/** The normal frustum culling uses the full height of the level, which is a lot more than what can be seen while zoomed in. */
	private static boolean isBetweenTopAndBottom(LodBufferContainer container, CameraZoom zoom)
	{
		LodMeshBounds bounds = container.bounds;
		if (bounds == null)
		{
			return true;
		}
		
		double offsetX = DhSectionPos.getCenterBlockPosX(container.pos) - zoom.cameraX;
		double offsetZ = DhSectionPos.getCenterBlockPosZ(container.pos) - zoom.cameraZ;
		double along = (offsetX * zoom.lookDirectionX) + (offsetZ * zoom.lookDirectionZ);
		double radius = DhSectionPos.getBlockWidth(container.pos) * (Math.sqrt(2.0) / 2.0);
		double near = along - radius;
		double far = along + radius;
		if (near <= radius)
		{
			// too close for the following to be accurate
			return true;
		}
		
		double minY = container.minCornerBlockPos.y + bounds.minSurfaceY - zoom.cameraY;
		double maxY = container.minCornerBlockPos.y + bounds.maxY - zoom.cameraY;
		double minSlope = minY / ((minY > 0.0) ? far : near);
		double maxSlope = maxY / ((maxY > 0.0) ? near : far);
		return isBelowTop(minSlope, zoom) && isAboveBottom(maxSlope, zoom);
	}
	private static boolean isBelowTop(double slope, CameraZoom zoom)
	{ return slope - zoom.lookSlope <= zoom.tanHalfFovY * SCREEN_PADDING * (1.0 + slope * zoom.lookSlope); }
	private static boolean isAboveBottom(double slope, CameraZoom zoom)
	{ return slope - zoom.lookSlope >= -zoom.tanHalfFovY * SCREEN_PADDING * (1.0 + slope * zoom.lookSlope); }
	
	/** @return higher numbers should be loaded first: what looks the coarsest and is close to the center of the screen */
	public static double getPriority(LodBufferContainer container, CameraZoom zoom)
	{
		double area = Math.min(getColumnArea(container, zoom), MAX_COLUMN_AREA_IN_PIXELS);
		
		double offsetX = DhSectionPos.getCenterBlockPosX(container.pos) - zoom.cameraX;
		double offsetZ = DhSectionPos.getCenterBlockPosZ(container.pos) - zoom.cameraZ;
		double distance = getDistance(container.pos, zoom);
		double halfWidth = DhSectionPos.getBlockWidth(container.pos) / 2.0;
		
		// 0 = center of the screen, 1 = edge
		double along = Math.max(distance / 4.0, (offsetX * zoom.lookDirectionX) + (offsetZ * zoom.lookDirectionZ));
		double across = Math.max(0.0, Math.abs((offsetX * zoom.lookDirectionZ) - (offsetZ * zoom.lookDirectionX)) - halfWidth);
		double screenX = across / along / zoom.tanHalfFovX;
		double centerY = (container.bounds != null) ? getCenterY(container, container.bounds) : zoom.cameraY;
		double screenY = ((centerY - zoom.cameraY) / distance - zoom.lookSlope) / zoom.tanHalfFovY;
		return area / (CENTER_WEIGHT + screenX * screenX + screenY * screenY);
	}
	
	/** never closer than the section's edge */
	private static double getDistance(long pos, CameraZoom zoom)
	{
		double offsetX = DhSectionPos.getCenterBlockPosX(pos) - zoom.cameraX;
		double offsetZ = DhSectionPos.getCenterBlockPosZ(pos) - zoom.cameraZ;
		return Math.max(DhSectionPos.getBlockWidth(pos) / 2.0, Math.sqrt(offsetX * offsetX + offsetZ * offsetZ));
	}
	private static double getCenterY(LodBufferContainer container, LodMeshBounds bounds)
	{ return container.minCornerBlockPos.y + (bounds.minSurfaceY + bounds.maxY) / 2.0; }
	
}
