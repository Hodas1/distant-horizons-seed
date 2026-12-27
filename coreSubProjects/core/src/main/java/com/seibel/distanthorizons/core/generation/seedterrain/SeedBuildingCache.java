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

import com.seibel.distanthorizons.core.logging.DhLogger;
import com.seibel.distanthorizons.core.logging.DhLoggerBuilder;
import com.seibel.distanthorizons.core.pos.DhSectionPos;
import com.seibel.distanthorizons.core.wrapperInterfaces.block.IBlockStateWrapper;
import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingDeque;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.LongConsumer;

/**
 * Structures are a lot slower to find than terrain, 
 * so the terrain is shown first and updated if there are any.
 */
final class SeedBuildingCache
{
	private static final DhLogger LOGGER = new DhLoggerBuilder().build();
	
	/** the positions are small and most don't have any buildings, so this only prevents endless growth */
	private static final int MAX_POSITION_COUNT = 50_000;
	
	/** null if structures aren't supported */
	@Nullable
	private final ISeedStructureFinder finder;
	/** null if nothing should be saved */
	@Nullable
	private final SeedTerrainCache savedTerrain;
	private final Function<String, IBlockStateWrapper> blockGetter;
	private final ConcurrentHashMap<Long, List<SeedBuilding>> buildingsByPos = new ConcurrentHashMap<>();
	private final ThreadPoolExecutor executor;
	private volatile boolean failed = false;
	
	/** called if the terrain at a position has to be created again */
	@Nullable
	volatile LongConsumer onBuildingsFound = null;
	
	
	
	SeedBuildingCache(@Nullable ISeedStructureFinder finder, @Nullable SeedTerrainCache savedTerrain, Function<String, IBlockStateWrapper> blockGetter)
	{
		this.finder = finder;
		this.savedTerrain = savedTerrain;
		this.blockGetter = blockGetter;
		this.executor = new ThreadPoolExecutor(1, 1, 5L, TimeUnit.SECONDS, new NewestFirstQueue(), (runnable) ->
		{
			Thread thread = new Thread(runnable, "DH-Seed Structure Finder");
			thread.setDaemon(true);
			thread.setPriority(Thread.MIN_PRIORITY);
			return thread;
		});
		this.executor.allowCoreThreadTimeOut(true);
	}
	
	
	
	/** @return an empty list if there aren't any or if they aren't known yet */
	List<SeedBuilding> get(long pos)
	{
		List<SeedBuilding> buildings = this.buildingsByPos.get(pos);
		if (buildings != null)
		{
			return buildings;
		}
		if (this.finder == null || this.failed || this.executor.isShutdown())
		{
			return Collections.emptyList();
		}
		
		if (this.buildingsByPos.size() > MAX_POSITION_COUNT)
		{
			this.buildingsByPos.clear();
		}
		if (this.savedTerrain != null)
		{
			buildings = this.savedTerrain.loadBuildings(pos, this.blockGetter);
			if (buildings != null)
			{
				this.buildingsByPos.put(pos, buildings);
				return buildings;
			}
		}
		if (this.buildingsByPos.putIfAbsent(pos, Collections.emptyList()) == null)
		{
			this.executor.execute(() -> this.find(pos));
		}
		return Collections.emptyList();
	}
	private void find(long pos)
	{
		if (this.failed)
		{
			return;
		}
		
		try
		{
			List<SeedBuilding> buildings = this.finder.getBuildings(
				DhSectionPos.getMinCornerBlockX(pos), DhSectionPos.getMinCornerBlockZ(pos), DhSectionPos.getBlockWidth(pos));
			// the search may be incomplete if it was stopped
			if (this.savedTerrain != null && !this.executor.isShutdown())
			{
				this.savedTerrain.saveBuildings(pos, buildings);
			}
			if (buildings.isEmpty())
			{
				return;
			}
			
			this.buildingsByPos.put(pos, buildings);
			LongConsumer listener = this.onBuildingsFound;
			if (listener != null)
			{
				listener.accept(pos);
			}
		}
		catch (Exception e)
		{
			this.failed = true;
			LOGGER.warn("Unable to find structures, distant terrain won't have any. Error: ["+e.getMessage()+"].", e);
		}
	}
	
	void close() { this.executor.shutdownNow(); }
	
	
	
	/** The positions that were requested last are the ones that are needed right now. */
	private static final class NewestFirstQueue extends LinkedBlockingDeque<Runnable>
	{
		@Override
		public boolean offer(Runnable runnable) { return this.offerFirst(runnable); }
	}
	
}
