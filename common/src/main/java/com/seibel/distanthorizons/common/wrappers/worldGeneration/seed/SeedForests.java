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
public class SeedForests { }

#else

import com.seibel.distanthorizons.core.pos.DhSectionPos;
import net.minecraft.core.QuartPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.biome.Climate;
#if MC_VER <= MC_26_3_0
import net.minecraft.world.level.biome.BiomeResolver;
#else
import net.minecraft.world.level.biome.NoiseBiomeResolver;
#endif

import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongPredicate;
import java.util.regex.Pattern;

/** Finds which sections have a lot of trees, without generating them. */
public class SeedForests implements LongPredicate
{
	private static final Pattern FOREST_BIOME_NAME = Pattern.compile("forest|taiga|jungle|grove|swamp|garden|wooded");
	
	/** above the surface, otherwise this could find a cave biome */
	private static final int SAMPLE_BLOCK_Y = 200;
	/** in each axis */
	private static final int SAMPLE_COUNT = 2;
	
	#if MC_VER <= MC_26_2_0
	private final Climate.Sampler climateSampler;
	#endif
	private final #if MC_VER <= MC_26_3_0 BiomeResolver #else NoiseBiomeResolver #endif biomeResolver;
	private final ConcurrentHashMap<Long, Boolean> resultByPos = new ConcurrentHashMap<>();
	
	
	
	public SeedForests(ServerLevel level)
	{
		#if MC_VER <= MC_26_2_0
		this.climateSampler = level.getChunkSource().randomState().sampler();
		this.biomeResolver = level.getChunkSource().getGenerator().getBiomeSource();
		#else
		this.biomeResolver = level.getChunkSource().getGenerator().getBiomeSource()
			.createUncachedResolver(level.getChunkSource().randomState());
		#endif
	}
	
	
	
	@Override
	public boolean test(long pos) { return this.resultByPos.computeIfAbsent(pos, this::hasForest); }
	
	/** the resolver isn't thread safe */
	private synchronized boolean hasForest(long pos)
	{
		int minX = DhSectionPos.getMinCornerBlockX(pos);
		int minZ = DhSectionPos.getMinCornerBlockZ(pos);
		int sampleWidth = DhSectionPos.getBlockWidth(pos) / SAMPLE_COUNT;
		
		int forestCount = 0;
		for (int x = 0; x < SAMPLE_COUNT; x++)
		{
			for (int z = 0; z < SAMPLE_COUNT; z++)
			{
				boolean isForest = this.biomeResolver.getNoiseBiome(
						QuartPos.fromBlock(minX + (x * sampleWidth) + (sampleWidth / 2)),
						QuartPos.fromBlock(SAMPLE_BLOCK_Y),
						QuartPos.fromBlock(minZ + (z * sampleWidth) + (sampleWidth / 2))
						#if MC_VER <= MC_26_2_0 , this.climateSampler #endif)
					.unwrapKey()
					.map((key) -> FOREST_BIOME_NAME.matcher(key #if MC_VER <= MC_1_21_10 .location() #else .identifier() #endif.getPath()).find())
					.orElse(false);
				if (isForest)
				{
					forestCount++;
				}
			}
		}
		return forestCount * 2 >= SAMPLE_COUNT * SAMPLE_COUNT;
	}
	
}

#endif
