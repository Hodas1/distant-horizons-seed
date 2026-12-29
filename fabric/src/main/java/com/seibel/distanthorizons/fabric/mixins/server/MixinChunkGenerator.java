/*
 *    This file is part of the Distant Horizons mod
 *    licensed under the GNU LGPL v3 License.
 *
 *    Copyright (C) 2020 James Seibel
 *
 *    This program is free software: you can redistribute it and/or modify
 *    it under the terms of the GNU Lesser General Public License as published by
 *    the Free Software Foundation, version 3.
 *
 *    This program is distributed in the hope that it will be useful,
 *    but WITHOUT ANY WARRANTY; without even the implied warranty of
 *    MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *    GNU Lesser General Public License for more details.
 *
 *    You should have received a copy of the GNU Lesser General Public License
 *    along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.seibel.distanthorizons.fabric.mixins.server;

import org.spongepowered.asm.mixin.Mixin;
import net.minecraft.world.level.chunk.ChunkGenerator;

#if MC_VER < MC_1_18_2
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.StructureFeatureManager;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.levelgen.WorldgenRandom;

@Mixin(ChunkGenerator.class)
public class MixinChunkGenerator
{
	@Redirect(method = "applyBiomeDecoration", at = @At(
			value = "INVOKE",
			target = "Lnet/minecraft/world/level/biome/Biome;generate(Lnet/minecraft/world/level/StructureFeatureManager;"
					+ "Lnet/minecraft/world/level/chunk/ChunkGenerator;Lnet/minecraft/server/level/WorldGenRegion;J"
					+ "Lnet/minecraft/world/level/levelgen/WorldgenRandom;Lnet/minecraft/core/BlockPos;)V"
	
	))
	private void wrapBiomeGenerateCall(
			Biome biome, StructureFeatureManager structFeatManager, ChunkGenerator generator,
			WorldGenRegion genRegion, long l, WorldgenRandom random, BlockPos pos)
	{
		synchronized (ChunkGenerator.class)
		{
			biome.generate(structFeatManager, (ChunkGenerator) (Object) this, genRegion, l, random, pos);
		}
	}
	
}

#elif (MC_VER == MC_1_21_1 || MC_VER == MC_1_21_11 || MC_VER >= MC_26_2_0)
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.seibel.distanthorizons.common.wrappers.worldGeneration.seed.SurfaceChunk;
import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.chunk.ChunkAccess;
#if MC_VER >= MC_26_3_0
import net.minecraft.world.level.levelgen.placement.FeaturePlacer;
#endif
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import org.spongepowered.asm.mixin.injection.At;

/** @see SurfaceChunk */
@Mixin(ChunkGenerator.class)
public class MixinChunkGenerator
{
	// Each feature has its own random seed, so skipping one doesn't change the others.
	// not required, other mods may replace the same code
	
	#if MC_VER >= MC_26_3_0
	@WrapOperation(method = "applyBiomeDecoration", require = 0,
		at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/levelgen/placement/FeaturePlacer;placeWithBiomeCheck(Lnet/minecraft/world/level/levelgen/placement/PlacedFeature;Lnet/minecraft/util/RandomSource;Lnet/minecraft/core/BlockPos;)Z"))
	private boolean skipHiddenFeatures(FeaturePlacer placer, PlacedFeature feature, RandomSource random, BlockPos pos, Operation<Boolean> original, @Local(argsOnly = true) ChunkAccess chunk)
	{ return !SurfaceChunk.isHidden(chunk, feature) && original.call(placer, feature, random, pos); }
	#else
	@WrapOperation(method = "applyBiomeDecoration", require = 0,
		at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/levelgen/placement/PlacedFeature;placeWithBiomeCheck(Lnet/minecraft/world/level/WorldGenLevel;Lnet/minecraft/world/level/chunk/ChunkGenerator;Lnet/minecraft/util/RandomSource;Lnet/minecraft/core/BlockPos;)Z"))
	private boolean skipHiddenFeatures(PlacedFeature feature, WorldGenLevel level, ChunkGenerator generator, RandomSource random, BlockPos pos, Operation<Boolean> original, @Local(argsOnly = true) ChunkAccess chunk)
	{ return !SurfaceChunk.isHidden(chunk, feature) && original.call(feature, level, generator, random, pos); }
	#endif
	
}

#else
@Mixin(ChunkGenerator.class)
public class MixinChunkGenerator { }
#endif