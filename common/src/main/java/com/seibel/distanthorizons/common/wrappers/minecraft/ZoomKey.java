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

package com.seibel.distanthorizons.common.wrappers.minecraft;

#if MC_VER < MC_1_20_1

/** only supported on MC 1.20.1 and newer */
public class ZoomKey { }

#else

import com.mojang.blaze3d.platform.InputConstants;
import com.seibel.distanthorizons.core.config.Config;
import net.minecraft.client.KeyMapping;
#if MC_VER >= MC_1_21_11
import net.minecraft.resources.Identifier;
#elif MC_VER >= MC_1_21_9
import net.minecraft.resources.ResourceLocation;
#endif

/**
 * Zooms in while a key is held. <br>
 * Distant terrain that's zoomed at is already loaded with a higher quality by
 * {@link com.seibel.distanthorizons.core.render.CameraZoom}.
 */
public class ZoomKey
{
	/** can be changed in MC's controls menu */
	public static final KeyMapping KEY = new KeyMapping(
		"key.distanthorizons.zoom", InputConstants.KEY_C,
		#if MC_VER >= MC_1_21_11
		KeyMapping.Category.register(Identifier.fromNamespaceAndPath("distanthorizons", "keys"))
		#elif MC_VER >= MC_1_21_9
		KeyMapping.Category.register(ResourceLocation.fromNamespaceAndPath("distanthorizons", "keys"))
		#else
		// same translation as in the newer versions
		"key.category.distanthorizons.keys"
		#endif
		);
	
	/** how long it takes to zoom in or out */
	private static final double ZOOM_TIME_IN_SEC = 0.06;
	
	private static double magnification = 1.0;
	private static long lastUpdateNs = 0L;
	
	
	
	/** 
	 * Only call this on the render thread. 
	 * @return 1 if the player isn't zoomed in 
	 */
	public static double getMagnification()
	{
		long nowNs = System.nanoTime();
		double seconds = Math.min((nowNs - lastUpdateNs) / 1_000_000_000.0, 0.1);
		lastUpdateNs = nowNs;
		
		double target = KEY.isDown() ? Config.Client.SeedTerrain.zoomMagnification.get() : 1.0;
		magnification += (target - magnification) * (1.0 - Math.exp(-seconds / ZOOM_TIME_IN_SEC));
		if (Math.abs(target - magnification) < 0.01)
		{
			magnification = target;
		}
		return magnification;
	}
	/** @param fov in degrees */
	public static float applyToFov(float fov)
	{
		double currentMagnification = getMagnification();
		return (currentMagnification == 1.0)
			? fov
			: (float) Math.toDegrees(2.0 * Math.atan(Math.tan(Math.toRadians(fov) / 2.0) / currentMagnification));
	}
	
}

#endif
