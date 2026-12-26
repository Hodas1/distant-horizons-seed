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

package com.seibel.distanthorizons.core.generation;

import com.seibel.distanthorizons.api.enums.worldGeneration.EDhApiDistantGeneratorMode;
import com.seibel.distanthorizons.api.enums.worldGeneration.EDhApiWorldGenerationStep;
import com.seibel.distanthorizons.api.objects.data.IDhApiFullDataSource;
import com.seibel.distanthorizons.core.dataObjects.fullData.sources.FullDataSourceV2;
import com.seibel.distanthorizons.core.level.IDhServerLevel;
import it.unimi.dsi.fastutil.bytes.ByteArrayList;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.function.Consumer;

/** Generates terrain from a seed for a multiplayer server the player is connected to. */
public class SeedWorldGenerator extends DhWorldGenerator
{
	public SeedWorldGenerator(IDhServerLevel serverLevel) { super(serverLevel); }
	
	@Override
	public CompletableFuture<Void> generateLod(
		int chunkPosMinX, int chunkPosMinZ,
		int posX, int posZ, byte detailLevel,
		IDhApiFullDataSource pooledFullDataSource,
		EDhApiDistantGeneratorMode generatorMode, ExecutorService worldGeneratorThreadPool,
		Consumer<IDhApiFullDataSource> resultConsumer)
	{
		// the hidden server never ticks and has no saved chunks,
		// so the modes that depend on those can't be used
		EDhApiDistantGeneratorMode seedGeneratorMode = (generatorMode == EDhApiDistantGeneratorMode.SURFACE)
			? EDhApiDistantGeneratorMode.SURFACE
			: EDhApiDistantGeneratorMode.FEATURES;
		
		return super.generateLod(
				chunkPosMinX, chunkPosMinZ,
				posX, posZ, detailLevel,
				pooledFullDataSource,
				seedGeneratorMode, worldGeneratorThreadPool,
				(IDhApiFullDataSource dataSource) -> { })
			.thenRun(() ->
			{
				limitGenerationSteps(((FullDataSourceV2) pooledFullDataSource).columnGenerationSteps);
				resultConsumer.accept(pooledFullDataSource);
			});
	}
	
	/**
	 * Chunks received from the server are stored as {@link EDhApiWorldGenerationStep#LIGHT}
	 * and a column can only be replaced by an equal or higher step.
	 * Keeping generated columns below that means they can never replace something players built,
	 * while the real chunk always replaces the generated one.
	 */
	public static void limitGenerationSteps(ByteArrayList columnGenerationSteps)
	{
		byte maxStep = EDhApiWorldGenerationStep.FEATURES.value;
		for (int i = 0; i < columnGenerationSteps.size(); i++)
		{
			if (columnGenerationSteps.getByte(i) > maxStep)
			{
				columnGenerationSteps.set(i, maxStep);
			}
		}
	}
	
}
