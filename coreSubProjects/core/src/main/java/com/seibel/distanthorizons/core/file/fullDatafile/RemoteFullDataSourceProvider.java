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

package com.seibel.distanthorizons.core.file.fullDatafile;

import com.google.common.cache.CacheBuilder;
import com.seibel.distanthorizons.api.enums.worldGeneration.EDhApiGeneratorPlan;
import com.seibel.distanthorizons.core.config.Config;
import com.seibel.distanthorizons.core.dataObjects.fullData.sources.FullDataSourceV2;
import com.seibel.distanthorizons.core.file.structure.ISaveStructure;
import com.seibel.distanthorizons.core.generation.queues.RemoteWorldRetrievalQueue;
import com.seibel.distanthorizons.core.generation.queues.IFullDataSourceRetrievalQueue;
import com.seibel.distanthorizons.core.generation.tasks.DataSourceRetrievalResult;
import com.seibel.distanthorizons.core.level.IDhLevel;
import com.seibel.distanthorizons.core.generation.queues.LodRequestModule;
import com.seibel.distanthorizons.core.logging.DhLoggerBuilder;
import com.seibel.distanthorizons.core.generation.tasks.ERetrievalResultState;
import com.seibel.distanthorizons.core.multiplayer.client.SyncOnLoadRequestQueue;
import com.seibel.distanthorizons.core.multiplayer.client.ClientNetworkState;
import com.seibel.distanthorizons.core.logging.DhLogger;
import com.seibel.distanthorizons.api.enums.worldGeneration.EDhApiWorldGenerationStep;
import com.seibel.distanthorizons.core.dependencyInjection.SingletonInjector;
import com.seibel.distanthorizons.core.pos.blockPos.DhBlockPos2D;
import com.seibel.distanthorizons.core.util.LodUtil;
import com.seibel.distanthorizons.core.render.PlayerMotion;
import com.seibel.distanthorizons.core.util.WorldGenUtil;
import com.seibel.distanthorizons.core.enums.EDhDirection;
import com.seibel.distanthorizons.core.generation.seedterrain.ISeedTerrain;
import com.seibel.distanthorizons.core.generation.seedterrain.SeedTerrain;
import com.seibel.distanthorizons.core.multiplayer.shared.SharedTerrainLevel;
import com.seibel.distanthorizons.core.util.objects.pooling.PhantomArrayList.PhantomArrayListCheckout;
import com.seibel.distanthorizons.core.wrapperInterfaces.minecraft.IMinecraftClientWrapper;
import it.unimi.dsi.fastutil.bytes.ByteArrayList;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.io.IOException;
import java.sql.SQLException;
import java.util.Collections;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * Only handles {@link SyncOnLoadRequestQueue} requests (IE updating existing LODs based on a timestamp).
 * Missing data is handled by {@link LodRequestModule} and {@link RemoteWorldRetrievalQueue}.
 */
public class RemoteFullDataSourceProvider extends GeneratedFullDataSourceProvider
{
	private static final DhLogger LOGGER = new DhLoggerBuilder().build();
	@Nullable
	private static final IMinecraftClientWrapper MC_CLIENT = SingletonInjector.INSTANCE.get(IMinecraftClientWrapper.class);
	
	@Nullable
	private final ClientNetworkState networkState;
	@Nullable
	private final SyncOnLoadRequestQueue syncOnLoadRequestQueue;
	/** true when missing LODs are generated locally from the world's seed instead of being requested from the server */
	private volatile boolean usingSeedGeneration = false;
	public void setUsingSeedGeneration(boolean usingSeedGeneration) { this.usingSeedGeneration = usingSeedGeneration; }
	/** if present terrain that's farther away doesn't have to be generated or saved */
	@Nullable
	private volatile ISeedTerrain seedTerrain = null;
	public void setSeedTerrain(@Nullable ISeedTerrain seedTerrain) { this.seedTerrain = seedTerrain; }
	
	/** null if the server doesn't share terrain between players */
	@Nullable
	private volatile SharedTerrainLevel sharedTerrain = null;
	public void setSharedTerrain(@Nullable SharedTerrainLevel sharedTerrain) { this.sharedTerrain = sharedTerrain; }
	
	private final Set<Long> visitedPositions = Collections.newSetFromMap(CacheBuilder.newBuilder()
			.expireAfterWrite(20, TimeUnit.MINUTES)
			.<Long, Boolean>build()
			.asMap());
	
	
	
	//=============//
	// constructor //
	//=============//
	
	public RemoteFullDataSourceProvider(
			IDhLevel level, ISaveStructure saveStructure, @Nullable File saveDirOverride,
			@Nullable SyncOnLoadRequestQueue syncOnLoadRequestQueue,
			@Nullable ClientNetworkState networkState
		) throws SQLException, IOException
	{
		super(level, saveStructure, saveDirOverride);
		this.syncOnLoadRequestQueue = syncOnLoadRequestQueue;
		this.networkState = networkState;
	}
	
	
	
	//==================//
	// override methods //
	//==================//
	
	@Override
	public EDhApiGeneratorPlan getGeneratorPlan()
	{
		return (this.networkState != null && !this.usingSeedGeneration)
			? this.networkState.sessionConfig.getGeneratorPlan()
			: Config.Common.WorldGenerator.generatorPlan.get();
	}

	@Override
	public boolean retrieveNearestFirst() { return this.usingSeedGeneration; }
	
	@Override
	protected EDhApiWorldGenerationStep getRequiredWorldGenStep(long pos)
	{
		if (this.getSeedTerrain() != null)
		{
			// rough terrain is always there, only the finished one is worth generating
			return EDhApiWorldGenerationStep.FEATURES;
		}
		
		EDhApiWorldGenerationStep step = super.getRequiredWorldGenStep(pos);
		return (this.usingSeedGeneration && step == EDhApiWorldGenerationStep.SURFACE)
			? WorldGenUtil.SEED_ROUGH_STEP
			: step;
	}

	@Override
	public boolean canQueueRetrievalNow() 
	{
		if (this.usingSeedGeneration)
		{
			// Only queue a few sections at a time while the horizon is being filled.
			// A long queue would first have to be emptied before
			// the generator could react to the player turning around.
			IFullDataSourceRetrievalQueue queue = this.worldGenQueueRef.get();
			if (queue != null
				&& !queue.getCanRegenerate()
				&& queue.getWaitingTaskCount() >= getMaxWaitingSeedTasks())
			{
				return false;
			}
		}
		
		return this.canQueueRetrievalNow(!this.usingSeedGeneration); 
	}
	private static final int MAX_WAITING_SEED_TASKS = 24;
	private static int getMaxWaitingSeedTasks() { return PlayerMotion.getCurrent().isMoving ? WorldGenUtil.MAX_WAITING_SEED_TASKS_WHILE_MOVING : MAX_WAITING_SEED_TASKS; }
	/** on top of the normal limit, otherwise filling the horizon would never leave a free slot */
	private static final int EXTRA_WAITING_SEED_REGEN_TASKS = 16;
	
	@Override
	public boolean canQueueRegenerationNow()
	{
		if (this.usingSeedGeneration)
		{
			IFullDataSourceRetrievalQueue queue = this.worldGenQueueRef.get();
			return queue != null
				&& queue.getWaitingTaskCount() < getMaxWaitingSeedTasks() + (PlayerMotion.getCurrent().isMoving ? 0 : EXTRA_WAITING_SEED_REGEN_TASKS)
				&& this.canQueueRetrievalNow(false);
		}
		return super.canQueueRegenerationNow();
	}

	@Override
	public boolean isRetrievalAllowed(long pos)
	{
		IFullDataSourceRetrievalQueue queue = this.worldGenQueueRef.get();
		if (queue == null)
		{
			return false;
		}
		
		if (!(queue instanceof RemoteWorldRetrievalQueue))
		{
			// generated locally, only the user's own limits apply
			if (this.usingSeedGeneration
				&& MC_CLIENT != null)
			{
				int maxBlockDistance = Config.Client.SeedTerrain.maxDistanceInChunks.get() * LodUtil.CHUNK_WIDTH;
				if (this.getSeedTerrain() != null)
				{
					maxBlockDistance = Math.min(maxBlockDistance, WorldGenUtil.getMaxRegenDistanceInBlocks());
				}
				if (WorldGenUtil.getNearestFirstPriority(pos, new DhBlockPos2D(MC_CLIENT.getPlayerBlockPos()), null) > maxBlockDistance)
				{
					return false;
				}
			}
			if (!super.isRetrievalAllowed(pos))
			{
				return false;
			}
			
			// another player may already have it
			SharedTerrainLevel sharedTerrain = this.sharedTerrain;
			return sharedTerrain == null || sharedTerrain.mayGenerate(pos);
		}
		
		return ((RemoteWorldRetrievalQueue) queue).isRetrievalAllowed(pos);
	}
	
	@Override
	@Nullable
	public FullDataSourceV2 get(long pos)
	{
		if (this.syncOnLoadRequestQueue == null)
		{
			// we have local data, but networking is unavailable.
			return super.get(pos);
		}
		
		if (!this.visitedPositions.add(pos))
		{
			// This position has already been accessed before
			return super.get(pos);
		}
		
		
		
		//===========================//
		// request timestamp updates //
		// from server               //
		//===========================//
		
		Long timestamp = this.getTimestampForPos(pos);
		if (timestamp != null)
		{
			this.syncOnLoadRequestQueue.submitRequest(pos, timestamp)
				.thenAccept((DataSourceRetrievalResult result) ->
				{
					if (result.state == ERetrievalResultState.SUCCESS
						&& result.dataSource != null)
					{
						this.updateDataSourceAsync(result.dataSource)
							.handle((voidObj, throwable) ->
							{
								result.dataSource.close();
								return null;
							});
					}
				});
		}
		
		return super.get(pos);
	}
	
	
	
	//==============//
	// seed terrain //
	//==============//
	
	@Override
	@Nullable
	public ISeedTerrain getSeedTerrain() { return this.usingSeedGeneration ? this.seedTerrain : null; }
	
	@Override
	@Nullable
	public FullDataSourceV2 getForRendering(long pos)
	{
		FullDataSourceV2 dataSource = this.get(pos);
		ISeedTerrain terrain = this.getSeedTerrain();
		if (dataSource != null && terrain != null)
		{
			terrain.fillMissingColumns(dataSource, null);
		}
		return dataSource;
	}
	@Override
	@Nullable
	public FullDataSourceV2 getAdjForRendering(long pos, EDhDirection direction)
	{
		FullDataSourceV2 dataSource = this.getAdjForDirection(pos, direction);
		ISeedTerrain terrain = this.getSeedTerrain();
		if (dataSource != null && terrain != null)
		{
			terrain.fillMissingColumns(dataSource, direction);
		}
		return dataSource;
	}
	
	@Override
	public boolean onlyHasSeedTerrain(long pos)
	{
		if (this.getSeedTerrain() == null)
		{
			return false;
		}
		if (!this.repo.existsWithKey(pos))
		{
			return true;
		}
		
		try (PhantomArrayListCheckout checkout = ARRAY_LIST_POOL.checkoutByteArrays(1))
		{
			ByteArrayList generationSteps = checkout.getByteArray(0, FullDataSourceV2.WIDTH * FullDataSourceV2.WIDTH);
			this.repo.getColumnGenerationStepForPos(pos, generationSteps);
			for (int i = 0; i < generationSteps.size(); i++)
			{
				if (SeedTerrain.isFinished(generationSteps.getByte(i)))
				{
					return false;
				}
			}
			return true;
		}
	}
	
	
	
	//==========//
	// shutdown //
	//==========//
	
	@Override
	public void close()
	{
		if (this.syncOnLoadRequestQueue != null)
		{
			this.syncOnLoadRequestQueue.close();
		}
		super.close();
	}
	
}