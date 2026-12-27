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

package com.seibel.distanthorizons.common.wrappers.worldGeneration.seed;

#if !(MC_VER == MC_1_21_1 || MC_VER == MC_1_21_11 || (MC_VER == MC_1_21_1 || MC_VER == MC_1_21_11 || MC_VER >= MC_26_2_0))

/** only supported on MC 1.21.1, 1.21.11, 26.2, and newer */
public class FastJigsawSpace { }

#else

import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.BooleanOp;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.IdentityHashMap;

/**
 * When Minecraft creates a village it keeps track of the free space with a single {@link VoxelShape},
 * which becomes slower with each building that's cut out of it. <br>
 * This just remembers a list of boxes, the result is the same.
 */
public class FastJigsawSpace
{
	private final IdentityHashMap<VoxelShape, ArrayList<AABB>> usedBoxesByShape = new IdentityHashMap<>();
	
	
	
	/** Normal world generation isn't changed. */
	@Nullable
	public static FastJigsawSpace createFor(ChunkGenerator generator)
	{ return (generator instanceof SeedStructures.FastHeightGenerator) ? new FastJigsawSpace() : null; }
	
	
	
	/** 
	 * Replaces cutting the box out of the free space. 
	 * @return false if Minecraft's method should be used
	 */
	public boolean tryUseSpace(VoxelShape freeSpace, VoxelShape box, BooleanOp operator)
	{
		if (operator != BooleanOp.ONLY_FIRST || box.isEmpty())
		{
			return false;
		}
		
		this.usedBoxesByShape.computeIfAbsent(freeSpace, (shape) -> new ArrayList<>()).add(box.bounds());
		return true;
	}
	
	/** @return true if something that was added by {@link #tryUseSpace} is in the way */
	public boolean isUsed(VoxelShape freeSpace, VoxelShape box, BooleanOp operator)
	{
		ArrayList<AABB> usedBoxes = (operator == BooleanOp.ONLY_SECOND) ? this.usedBoxesByShape.get(freeSpace) : null;
		if (usedBoxes == null)
		{
			return false;
		}
		
		AABB bounds = box.bounds();
		for (int i = 0; i < usedBoxes.size(); i++)
		{
			if (usedBoxes.get(i).intersects(bounds))
			{
				return true;
			}
		}
		return false;
	}
	
}

#endif
