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

package com.seibel.distanthorizons.core.file.fullDatafile.V2;

import com.seibel.distanthorizons.core.logging.DhLogger;
import com.seibel.distanthorizons.core.logging.DhLoggerBuilder;
import com.seibel.distanthorizons.core.pos.DhSectionPos;
import com.seibel.distanthorizons.core.sql.repo.FullDataSourceV2Repo;
import com.seibel.distanthorizons.core.util.ThreadUtil;
import com.seibel.distanthorizons.core.util.threading.PositionalLockProvider;
import it.unimi.dsi.fastutil.longs.LongArrayList;

import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Earlier versions of this mod generated the pillars in eroded badlands out of stone 
 * instead of terracotta on Minecraft 26.3 and newer. <br><br>
 * 
 * This looks for saved terrain with that biome once per save file and lets it be generated again. 
 * Nothing is deleted and terrain that came from real chunks isn't changed.
 */
public class StonePillarUpdate
{
	private static final DhLogger LOGGER = new DhLoggerBuilder().build();
	
	private static final String UPDATE_NAME = "code/regenerateErodedBadlands";
	private static final String BIOME_NAME = "minecraft:eroded_badlands";
	
	
	
	/** Runs in the background, does nothing if the save file was already updated. */
	public static void startIfNeeded(FullDataSourceV2Repo repo, FullDataUpdaterV2 dataUpdater)
	{
		ThreadPoolExecutor executor = ThreadUtil.makeSingleDaemonThreadPool("Stone pillar update");
		executor.execute(() ->
		{
			try
			{
				run(repo, dataUpdater.updateLockProvider);
			}
			catch (Exception e)
			{
				// will be tried again the next time this save file is opened
				LOGGER.warn("Unable to look for eroded badlands with stone pillars in ["+repo.databaseFile+"], error: ["+e.getMessage()+"].", e);
			}
		});
		// the running task still finishes
		executor.shutdown();
	}
	
	/** @return how many sections will be generated again */
	public static int run(FullDataSourceV2Repo repo, PositionalLockProvider lockProvider)
	{
		if (repo.codeUpdateWasApplied(UPDATE_NAME))
		{
			return 0;
		}
		
		// lower detail levels are updated once the full detail has been generated
		LongArrayList posList = repo.getPositionsAtDetailLevel(DhSectionPos.SECTION_BLOCK_DETAIL_LEVEL);
		int changedCount = 0;
		for (int i = 0; i < posList.size(); i++)
		{
			long pos = posList.getLong(i);
			
			// otherwise a chunk update that's running right now could undo the change
			ReentrantLock lock = lockProvider.getLock(pos);
			lock.lock();
			try
			{
				if (repo.regenerateColumnsIfBiomePresent(pos, BIOME_NAME))
				{
					changedCount++;
				}
			}
			finally
			{
				lock.unlock();
			}
		}
		
		// does nothing if the save file was closed in the meantime
		repo.setCodeUpdateApplied(UPDATE_NAME);
		if (changedCount != 0)
		{
			LOGGER.info("["+changedCount+"] sections with eroded badlands will be generated again, their pillars may be made of stone.");
		}
		return changedCount;
	}
	
}
