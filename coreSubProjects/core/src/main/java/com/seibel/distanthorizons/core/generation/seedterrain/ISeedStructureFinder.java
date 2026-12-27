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

import java.util.List;

/** Knows where the game would put structures. */
public interface ISeedStructureFinder
{
	/** 
	 * Can take a while if the structures in this area aren't known yet. 
	 * 
	 * @return every building that's (partially) in the given area
	 */
	List<SeedBuilding> getBuildings(int minBlockX, int minBlockZ, int blockWidth) throws Exception;
}
