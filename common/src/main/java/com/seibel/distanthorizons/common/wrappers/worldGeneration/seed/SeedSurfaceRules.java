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

#if !(MC_VER == MC_1_21_1 || MC_VER == MC_1_21_11 || MC_VER >= MC_26_2_0)

/** only supported on MC 1.21.1, 1.21.11, 26.2, and newer */
public class SeedSurfaceRules { }

#else

import com.seibel.distanthorizons.core.generation.seedterrain.SeedTerrainSolver;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;

/** 
 * Decides which part of the Overworld can be seen from outside.
 * 
 * @see SurfaceChunk
 */
public class SeedSurfaceRules
{
	/** 
	 * Can only be found in caves or inside of the ground. <br>
	 * Ores that are also common on the side of mountains aren't included. 
	 */
	private static final Set<String> HIDDEN_FEATURES = new HashSet<>(Arrays.asList(
		"amethyst_geode", "large_dripstone", "dripstone_cluster", "pointed_dripstone",
		"fossil_lower", "fossil_upper", "monster_room", "monster_room_deep", "lake_lava_underground", "underwater_magma",
		"ore_diamond", "ore_diamond_buried", "ore_diamond_large", "ore_diamond_medium",
		"ore_gold", "ore_gold_lower", "ore_iron_middle", "ore_iron_small", "ore_lapis", "ore_lapis_buried", 
		"ore_redstone", "ore_redstone_lower", "ore_tuff", "ore_clay", "ore_infested",
		"ore_andesite_lower", "ore_diorite_lower", "ore_granite_lower",
		"glow_lichen", "sculk_patch_deep_dark", "sculk_vein", "cave_vines", "classic_vines_cave_feature", "spore_blossom",
		"lush_caves_ceiling_vegetation", "lush_caves_clay", "lush_caves_vegetation",
		"sulfur_spike", "sulfur_spike_cluster",
		"large_icicle", "icicle_cluster", "ice_crevasse", "ice_crystals", "snow_layers"));
	private static final String HIDDEN_ORE_PREFIX = "ice_cave_ore_";
	
	/** the azalea trees and springs above these caves only exist if the cave does */
	private static final Set<String> VISIBLE_CAVE_BIOMES = new HashSet<>(Arrays.asList("lush_caves", "sulfur_caves"));
	/** icebergs and stone pillars aren't part of the calculated height */
	private static final Set<String> TALL_BIOMES = new HashSet<>(Arrays.asList("eroded_badlands", "frozen_ocean", "deep_frozen_ocean"));
	
	private static final int GRID_STEP = 4;
	/** includes both edges of the chunk */
	private static final int GRID_WIDTH = 5;
	
	
	private final SeedTerrainSolver solver;
	private final ThreadLocal<SeedTerrainSolver.Grid> gridRef = ThreadLocal.withInitial(SeedTerrainSolver.Grid::new);
	/** compared by identity, calculating a feature's hash is slow */
	private final Set<PlacedFeature> hiddenFeatures = Collections.newSetFromMap(new IdentityHashMap<>());
	
	
	
	public SeedSurfaceRules(ServerLevel level, SeedTerrainSolver solver)
	{
		this.solver = solver;
		
		Registry<PlacedFeature> features = level.registryAccess().#if MC_VER <= MC_1_21_1 registryOrThrow #else lookupOrThrow #endif(Registries.PLACED_FEATURE);
		for (Map.Entry<ResourceKey<PlacedFeature>, PlacedFeature> entry : features.entrySet())
		{
			String name = getName(entry.getKey());
			if (HIDDEN_FEATURES.contains(name) || name.startsWith(HIDDEN_ORE_PREFIX))
			{
				this.hiddenFeatures.add(entry.getValue());
			}
		}
	}
	
	
	
	public boolean isHidden(PlacedFeature feature) { return this.hiddenFeatures.contains(feature); }
	
	public static boolean hasVisibleCaves(Holder<Biome> biome) { return biome.unwrapKey().map((key) -> VISIBLE_CAVE_BIOMES.contains(getName(key))).orElse(true); }
	public static boolean isTall(Holder<Biome> biome) { return biome.unwrapKey().map((key) -> TALL_BIOMES.contains(getName(key))).orElse(true); }
	
	private static String getName(ResourceKey<?> key) { return key #if MC_VER <= MC_1_21_10 .location() #else .identifier() #endif .getPath(); }
	
	/** @return the lowest and highest ground in the chunk, water is ignored */
	public float[] getGroundRange(int minBlockX, int minBlockZ)
	{
		SeedTerrainSolver.Grid grid = this.gridRef.get();
		this.solver.solve(grid, minBlockX, minBlockZ, GRID_STEP, GRID_WIDTH, GRID_WIDTH);
		
		float min = Float.MAX_VALUE;
		float max = -Float.MAX_VALUE;
		for (int i = 0; i < GRID_WIDTH * GRID_WIDTH; i++)
		{
			min = Math.min(min, grid.height[i]);
			max = Math.max(max, grid.height[i]);
		}
		return new float[] { min, max };
	}
	
}
#endif
