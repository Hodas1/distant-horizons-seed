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

package com.seibel.distanthorizons.core.render.QuadTree;

import com.seibel.distanthorizons.api.enums.rendering.EDhApiTerrainVertexFormat;
import com.seibel.distanthorizons.api.enums.rendering.EDhApiTransparency;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.AbstractDhApiRenderDefinition;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.IDhApiDebugWireframeRenderer;
import com.seibel.distanthorizons.coreapi.DependencyInjection.OverrideInjector;
import com.seibel.distanthorizons.core.config.Config;
import com.seibel.distanthorizons.core.dataObjects.fullData.sources.FullDataSourceV2;
import com.seibel.distanthorizons.core.dataObjects.render.ColumnRenderSource;
import com.seibel.distanthorizons.core.dataObjects.render.columnViews.ColumnRenderView;
import com.seibel.distanthorizons.core.util.RenderDataPointUtil;
import com.seibel.distanthorizons.core.dataObjects.render.bufferBuilding.ColumnRenderBufferBuilder;
import com.seibel.distanthorizons.core.dataObjects.render.bufferBuilding.LodQuadBuilder;
import com.seibel.distanthorizons.core.dataObjects.transformers.FullDataToRenderDataTransformer;
import com.seibel.distanthorizons.core.dependencyInjection.SingletonInjector;
import com.seibel.distanthorizons.core.enums.EDhDirection;
import com.seibel.distanthorizons.core.file.fullDatafile.V2.FullDataSourceProviderV2;
import com.seibel.distanthorizons.core.generation.seedterrain.ISeedTerrain;
import com.seibel.distanthorizons.core.level.IDhClientLevel;
import com.seibel.distanthorizons.core.logging.DhLogger;
import com.seibel.distanthorizons.core.logging.DhLoggerBuilder;
import com.seibel.distanthorizons.core.pos.blockPos.DhBlockPos2D;
import com.seibel.distanthorizons.core.pos.DhSectionPos;
import com.seibel.distanthorizons.core.render.renderer.DebugWireframeHandler;
import com.seibel.distanthorizons.core.render.renderer.IDebugRenderable;
import com.seibel.distanthorizons.core.dataObjects.render.bufferBuilding.LodBufferContainer;
import com.seibel.distanthorizons.core.dataObjects.render.bufferBuilding.LodMeshBounds;
import com.seibel.distanthorizons.core.util.ExceptionUtil;
import com.seibel.distanthorizons.core.util.LodUtil;
import com.seibel.distanthorizons.core.util.objects.pooling.PhantomArrayList.PhantomArrayListCheckout;
import com.seibel.distanthorizons.core.util.threading.PriorityTaskPicker;
import com.seibel.distanthorizons.core.util.threading.ThreadPoolUtil;
import com.seibel.distanthorizons.core.wrapperInterfaces.minecraft.IMinecraftClientWrapper;
import com.seibel.distanthorizons.core.wrapperInterfaces.world.IClientLevelWrapper;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import org.jetbrains.annotations.Nullable;

import javax.annotation.WillNotClose;
import java.awt.*;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * A render section represents an area that could be rendered.
 * For more information see {@link LodQuadTree}.
 */
public class LodRenderSection implements IDebugRenderable, AutoCloseable
{
	private static final DhLogger LOGGER = new DhLoggerBuilder().build();
	private static final IMinecraftClientWrapper MC = SingletonInjector.INSTANCE.get(IMinecraftClientWrapper.class);
	private static final DebugWireframeHandler DEBUG_RENDERER = SingletonInjector.INSTANCE.get(DebugWireframeHandler.class);
	
	
	
	public final long pos;
	
	private final IDhClientLevel clientLevel;
	private final IClientLevelWrapper clientLevelWrapper;
	@WillNotClose
	private final FullDataSourceProviderV2 fullDataSourceProvider;
	private final LodQuadTree quadTree;
	
	
	private boolean renderingEnabled = false;
	/** 
	 * Used when a node goes out of render distance
	 * but isn't removed from the underlying quad tree structure. <br><br>
	 * 
	 * In those cases we should act as if the node was removed
	 * for cached render data caching purposes, but not
	 * for re-creating missing nodes.
	 */
	public volatile boolean renderDataDirty = false;
	public boolean queuedMissingSectionsForRetrieval = false;
	
	/** this reference is necessary so we can determine what VBO to render */
	public volatile LodBufferContainer renderBufferContainer;
	
	/**
	 * Which parts of this section have terrain in {@link LodRenderSection#renderBufferContainer}. <br>
	 * The section is split into 8x8 cells, each one is a single bit, see {@link LodRenderSection#getCoverageBit}. 
	 */
	public volatile long coverage = 0L;
	/** the coverage of the render data that's currently being built */
	private volatile long pendingCoverage = 0L;
	/** 
	 * What's covered by this section or whatever children are shown in its place. <br>
	 * Only used by the thread that ticks the tree. 
	 */
	long shownCoverage = 0L;
	/** 
	 * True if this section was replaced by its children just because the camera is zoomed in. <br>
	 * Only used by the thread that ticks the tree. 
	 */
	boolean splitForZoom = false;
	/** 
	 * Higher numbers are loaded first, 0 if this section is needed without zooming in as well. <br>
	 * Only used by the thread that ticks the tree. 
	 */
	double zoomPriority = 0.0;
	
	private volatile boolean closed = false;
	
	public static final int COVERAGE_WIDTH = 8;
	public static final long FULL_COVERAGE = -1L;
	
	
	/** 
	 * Encapsulates everything between pulling data from the database (including neighbors)
	 * up to the point when geometry data is uploaded to the GPU.
	 */
	private final AtomicReference<CompletableFuture<Void>> getAndBuildRenderDataFutureRef = new AtomicReference<>(null);
	
	/** 
	 * used alongside {@link LodRenderSection#getAndBuildRenderDataFutureRef} so we can remove
	 * unnecessary tasks from the executor.
	 */
	private Runnable getAndBuildRenderDataRunnable = null;
	
	/** 
	 * Each upload needs its own buffers until the render thread is done with them,
	 * without a limit thousands could be waiting at the same time.
	 */
	private static final int MAX_WAITING_UPLOAD_COUNT = 24;
	private static final AtomicInteger WAITING_UPLOAD_COUNT = new AtomicInteger(0);
	
	
	
	//=============//
	// constructor //
	//=============//
	//region constructor
	
	public LodRenderSection(
			long pos, 
			LodQuadTree quadTree, 
			IDhClientLevel clientLevel, FullDataSourceProviderV2 fullDataSourceProvider)
	{
		this.pos = pos;
		this.quadTree = quadTree;
		this.clientLevel = clientLevel;
		this.clientLevelWrapper = clientLevel.getClientLevelWrapper();
		this.fullDataSourceProvider = fullDataSourceProvider;
		
		DEBUG_RENDERER.register(this, Config.Client.Advanced.Debugging.DebugWireframe.showRenderSectionStatus);
	}
	
	//endregion constructor
	
	
	
	//======================================//
	// render data generation and uploading //
	//======================================//
	//region render data uploading
	
	/** @return true if the upload started, false if it wasn't able to for any reason */
	public synchronized boolean uploadRenderDataToGpuAsync()
	{
		if (this.closed
			|| this.getAndBuildRenderDataFutureRef.get() != null)
		{
			// don't accidentally queue multiple uploads at the same time
			return false;
		}
		
		PriorityTaskPicker.Executor executor = ThreadPoolUtil.getRenderLoadingExecutor();
		if (executor == null || executor.isTerminated())
		{
			return false;
		}
		
		CompletableFuture<Void> future = new CompletableFuture<>();
		future.handle((voidObj, throwable) ->
		{
			// the task is done, we don't need to track these anymore
			this.getAndBuildRenderDataFutureRef.compareAndSet(future, null);
			this.getAndBuildRenderDataRunnable = null;
			
			return null;
		});
		
		try
		{
			// shouldn't happen since this method is synchronized, but just in case
			// make sure we only ever start one upload task
			if (!this.getAndBuildRenderDataFutureRef.compareAndSet(null, future))
			{
				CompletableFuture<Void> oldFuture = this.getAndBuildRenderDataFutureRef.get();
				LodUtil.assertTrue(oldFuture != null, "Concurrency error");
				return true;
			}
			
			
			this.getAndBuildRenderDataRunnable = () ->
			{
				try
				{
					// build LOD data on a DH thread
					try (LodQuadBuilder lodQuadBuilder = this.getAndBuildRenderData())
					{
						if (lodQuadBuilder == null)
						{
							future.complete(null);
							return;
						}
						
						// 3 because that's generally the max needed
						PhantomArrayListCheckout opaqueCheckout = LodQuadBuilder.ARRAY_LIST_POOL.checkoutByteBuffers(3);
						PhantomArrayListCheckout transparentCheckout = LodQuadBuilder.ARRAY_LIST_POOL.checkoutByteBuffers(3);
						PhantomArrayListCheckout withoutSsaoCheckout = LodQuadBuilder.ARRAY_LIST_POOL.checkoutByteBuffers(3);
						
						// create CPU vertex buffers
						ArrayList<ByteBuffer> opaqueBuffers = lodQuadBuilder.makeOpaqueVertexBuffers(opaqueCheckout);
						ArrayList<ByteBuffer> transparentBuffers = lodQuadBuilder.makeTransparentVertexBuffers(transparentCheckout);
						ArrayList<ByteBuffer> withoutSsaoBuffers = lodQuadBuilder.makeWithoutSsaoVertexBuffers(withoutSsaoCheckout);
						LodMeshBounds bounds = lodQuadBuilder.makeBounds(1 << (DhSectionPos.getDetailLevel(this.pos) - DhSectionPos.SECTION_MINIMUM_DETAIL_LEVEL));
						
						// uploading will primarily happen on the render thread
						int waitingUploadCount = WAITING_UPLOAD_COUNT.incrementAndGet();
						CompletableFuture<?> uploadFuture = this.uploadToGpuAsync(future, opaqueBuffers, transparentBuffers, withoutSsaoBuffers, bounds, lodQuadBuilder.getVertexFormat())
							.handle((bufferContainer, e) ->
							{
								WAITING_UPLOAD_COUNT.decrementAndGet();
								
								opaqueCheckout.close();
								transparentCheckout.close();
								withoutSsaoCheckout.close();
								
								// the future is passed in separately (IE not using the local var) 
								// to prevent any possible race condition null pointers
								if (e != null)
								{
									future.completeExceptionally(e);
								}
								else
								{
									future.complete(null);
								}
								return null;
							});
						
						// The next section can be built while this one is waiting for the next frame,
						// unless the render thread can't keep up.
						if (waitingUploadCount > MAX_WAITING_UPLOAD_COUNT)
						{
							uploadFuture.join();
						}
					}
				}
				catch (Exception e)
				{
					LOGGER.error("Unexpected issue creating render data for pos: ["+DhSectionPos.toString(this.pos)+"], error: ["+e.getMessage()+"].", e);
					future.completeExceptionally(e);
				}
				finally
				{
					// waiting for the next tick would leave this thread idle 
					this.quadTree.startWaitingLoads();
				}
			};
			executor.execute(this.getAndBuildRenderDataRunnable);
			
			return true;
		}
		catch (RejectedExecutionException ignore)
		{
			future.complete(null);
			
			/* the thread pool was probably shut down because it's size is being changed, just wait a sec and it should be back */
			return false;
		}
	}
	
	
	//=======================//
	// Get LOD ID data       //
	// and build render data //
	//=======================//
	//region
	
	@Nullable
	private synchronized LodQuadBuilder getAndBuildRenderData()
	{
		// one definition for the whole build
		AbstractDhApiRenderDefinition renderDefinition = OverrideInjector.INSTANCE.get(AbstractDhApiRenderDefinition.class);
		
		// unexplored terrain can be created without any LOD data
		int dataDetailLevel = DhSectionPos.getDetailLevel(this.pos) - DhSectionPos.SECTION_MINIMUM_DETAIL_LEVEL;
		ISeedTerrain seedTerrain = this.fullDataSourceProvider.getSeedTerrain();
		if (seedTerrain != null
			&& seedTerrain.canBuildMesh(dataDetailLevel)
			&& this.fullDataSourceProvider.onlyHasSeedTerrain(this.pos))
		{
			boolean enableTransparency = Config.Client.Advanced.Graphics.Quality.transparency.get() == EDhApiTransparency.COMPLETE;
			LodQuadBuilder lodQuadBuilder = LodQuadBuilder.getBuilder(enableTransparency, this.clientLevelWrapper, renderDefinition);
			try
			{
				seedTerrain.buildMesh(this.pos, lodQuadBuilder);
				this.pendingCoverage = FULL_COVERAGE;
				return lodQuadBuilder;
			}
			catch (Exception e)
			{
				lodQuadBuilder.close();
				LOGGER.error("Unexpected error while calculating terrain for LodRenderSection ["+DhSectionPos.toString(this.pos)+"], Error: [" + e.getMessage() + "].", e);
				return null;
			}
		}
		
		try (ColumnRenderSource thisRenderSource = this.getRenderSourceForPos(this.pos, null, renderDefinition))
		{
			if (thisRenderSource == null)
			{
				// nothing needs to be rendered
				return null;
			}
			
			
			boolean enableTransparency = Config.Client.Advanced.Graphics.Quality.transparency.get() == EDhApiTransparency.COMPLETE;
			LodQuadBuilder lodQuadBuilder = LodQuadBuilder.getBuilder(enableTransparency, this.clientLevelWrapper, renderDefinition);
			
			
			// get the adjacent positions
			try (ColumnRenderSource northRenderSource = this.getRenderSourceForPos(this.pos, EDhDirection.NORTH, renderDefinition);
				ColumnRenderSource southRenderSource = this.getRenderSourceForPos(this.pos, EDhDirection.SOUTH, renderDefinition);
				ColumnRenderSource eastRenderSource = this.getRenderSourceForPos(this.pos, EDhDirection.EAST, renderDefinition);
				ColumnRenderSource westRenderSource = this.getRenderSourceForPos(this.pos, EDhDirection.WEST, renderDefinition);
				ColumnRenderSource northWestRenderSource = this.getDiagonalRenderSource(thisRenderSource, EDhDirection.NORTH, EDhDirection.WEST, renderDefinition);
				ColumnRenderSource northEastRenderSource = this.getDiagonalRenderSource(thisRenderSource, EDhDirection.NORTH, EDhDirection.EAST, renderDefinition);
				ColumnRenderSource southWestRenderSource = this.getDiagonalRenderSource(thisRenderSource, EDhDirection.SOUTH, EDhDirection.WEST, renderDefinition);
				ColumnRenderSource southEastRenderSource = this.getDiagonalRenderSource(thisRenderSource, EDhDirection.SOUTH, EDhDirection.EAST, renderDefinition))
			{
				ColumnRenderSource[] adjacentRenderSections = new ColumnRenderSource[EDhDirection.CARDINAL_COMPASS.length];
				adjacentRenderSections[EDhDirection.NORTH.compassIndex] = northRenderSource;
				adjacentRenderSections[EDhDirection.SOUTH.compassIndex] = southRenderSource;
				adjacentRenderSections[EDhDirection.EAST.compassIndex] = eastRenderSource;
				adjacentRenderSections[EDhDirection.WEST.compassIndex] = westRenderSource;

				boolean[] adjIsSameDetailLevel = new boolean[EDhDirection.CARDINAL_COMPASS.length];
				adjIsSameDetailLevel[EDhDirection.NORTH.compassIndex] = this.isAdjacentPosSameDetailLevel(EDhDirection.NORTH);
				adjIsSameDetailLevel[EDhDirection.SOUTH.compassIndex] = this.isAdjacentPosSameDetailLevel(EDhDirection.SOUTH);
				adjIsSameDetailLevel[EDhDirection.EAST.compassIndex] = this.isAdjacentPosSameDetailLevel(EDhDirection.EAST);
				adjIsSameDetailLevel[EDhDirection.WEST.compassIndex] = this.isAdjacentPosSameDetailLevel(EDhDirection.WEST);

				// [west, east][north, south]
				ColumnRenderSource[][] diagonalRenderSections = new ColumnRenderSource[][]
				{
					{ northWestRenderSource, southWestRenderSource },
					{ northEastRenderSource, southEastRenderSource } 
				};
				
				// the render sources are only needed by this synchronous method,
				// then they can be closed
				ColumnRenderBufferBuilder.makeLodRenderData(lodQuadBuilder, thisRenderSource, this.clientLevelWrapper, renderDefinition, adjacentRenderSections, diagonalRenderSections, adjIsSameDetailLevel);
				return lodQuadBuilder;
			}
			catch (Exception e)
			{
				LOGGER.error("Unexpected error while loading LodRenderSection [" + DhSectionPos.toString(this.pos) + "] adjacent data, Error: [" + e.getMessage() + "].", e);
			}
		}
		catch (Exception e)
		{
			LOGGER.error("Unexpected error while loading LodRenderSection ["+DhSectionPos.toString(this.pos)+"], Error: [" + e.getMessage() + "].", e);
		}
		
		return null;
	}
	/** 
	 * async is done so each thread can run without waiting on others 
	 * @param direction the direction to load relative to the given position, null will return the given position
	 */
	private ColumnRenderSource getRenderSourceForPos(long pos, @Nullable EDhDirection direction, AbstractDhApiRenderDefinition renderDefinition) 
	{
		if (direction != null)
		{
			pos = DhSectionPos.getAdjacentPos(pos, direction);
		}
		final long finalPos = pos;
		// neighbors only need their edge facing this section
		EDhDirection adjDirection = (direction == null) ? null : direction.opposite();
		
		
		try (FullDataSourceV2 fullDataSource =
			// no direction means get the center LOD		
			(direction == null)
				? this.fullDataSourceProvider.getForRendering(finalPos)
				: this.fullDataSourceProvider.getAdjForRendering(finalPos, adjDirection))
		{
			if (direction == null)
			{
				this.pendingCoverage = calcCoverage(fullDataSource);
			}
			
			ColumnRenderSource columnRenderSource = FullDataToRenderDataTransformer.transformFullDataToRenderSource(fullDataSource, this.clientLevelWrapper, renderDefinition, adjDirection);
			return columnRenderSource;
		}
		catch (Exception e)
		{
			LOGGER.error("Unexpected issue creating render data for pos: ["+DhSectionPos.toString(finalPos)+"], error: ["+e.getMessage()+"].", e);
			return null;
		}
	}
	/** a cell is only covered if all of its columns have data, air counts as well */
	private static long calcCoverage(@Nullable FullDataSourceV2 fullDataSource)
	{
		if (fullDataSource == null || fullDataSource.isEmpty)
		{
			return 0L;
		}
		
		long coverage = FULL_COVERAGE;
		int cellWidth = FullDataSourceV2.WIDTH / COVERAGE_WIDTH;
		for (int x = 0; x < FullDataSourceV2.WIDTH; x++)
		{
			for (int z = 0; z < FullDataSourceV2.WIDTH; z++)
			{
				LongArrayList column = fullDataSource.getColumnAtRelPos(x, z);
				if (column == null || column.isEmpty())
				{
					coverage &= ~getCoverageBit(x / cellWidth, z / cellWidth);
				}
			}
		}
		return coverage;
	}
	/** @param cellX between 0 and {@link LodRenderSection#COVERAGE_WIDTH} */
	public static long getCoverageBit(int cellX, int cellZ) { return 1L << (cellX * COVERAGE_WIDTH + cellZ); }
	
	/** Gets the render source diagonal from a sections position */
	private ColumnRenderSource getDiagonalRenderSource(ColumnRenderSource thisRenderSource, EDhDirection northOrSouth, EDhDirection eastOrWest, AbstractDhApiRenderDefinition renderDefinition)
	{
		// fluid diagonals are only used at the block detail level
		if (DhSectionPos.getDetailLevel(this.pos) != DhSectionPos.SECTION_BLOCK_DETAIL_LEVEL)
		{
			return null;
		}
		
		int cornerX = (eastOrWest == EDhDirection.WEST) ? 0 : ColumnRenderSource.WIDTH - 1;
		int cornerZ = (northOrSouth == EDhDirection.NORTH) ? 0 : ColumnRenderSource.WIDTH - 1;
		if (!hasFluid(thisRenderSource, cornerX, cornerZ))
		{
			return null;
		}
		
		long northOrSouthPos = DhSectionPos.getAdjacentPos(this.pos, northOrSouth);
		return this.getRenderSourceForPos(northOrSouthPos, eastOrWest, renderDefinition);
	}
	private static boolean hasFluid(ColumnRenderSource renderSource, int relX, int relZ)
	{
		try (ColumnRenderView columnView = ColumnRenderView.getPooled())
		{
			renderSource.populateColumnView(columnView, relX, relZ);
			for (int i = 0; i < columnView.size; i++)
			{
				long dataPoint = columnView.get(i);
				if (!RenderDataPointUtil.doesDataPointExist(dataPoint)
					|| RenderDataPointUtil.hasZeroHeight(dataPoint))
				{
					break;
				}
				
				if (RenderDataPointUtil.isFluid(dataPoint))
				{
					return true;
				}
			}
		}
		return false;
	}
	private boolean isAdjacentPosSameDetailLevel(EDhDirection direction)
	{
		long adjPos = DhSectionPos.getAdjacentPos(this.pos, direction);
		byte detailLevel = this.quadTree.calcExpectedDetailLevel(new DhBlockPos2D(MC.getPlayerBlockPos()), adjPos);
		detailLevel += DhSectionPos.SECTION_MINIMUM_DETAIL_LEVEL;
		return detailLevel == DhSectionPos.getDetailLevel(this.pos);
	}
	
	//endregion
	
	
	private synchronized CompletableFuture<LodBufferContainer> uploadToGpuAsync(
		CompletableFuture<Void> parentFuture,
		ArrayList<ByteBuffer> opaqueBuffers,
		ArrayList<ByteBuffer> transparentBuffers,
		ArrayList<ByteBuffer> withoutSsaoBuffers,
		LodMeshBounds bounds,
		EDhApiTerrainVertexFormat vertexFormat)
	{
		CompletableFuture<LodBufferContainer> uploadFuture = LodBufferContainer.tryMakeAndUploadBuffersAsync(
			this.pos, this.clientLevelWrapper, 
			opaqueBuffers, 
			transparentBuffers,
			withoutSsaoBuffers,
			vertexFormat);
		// the returned future has to finish after the new container is in use
		return uploadFuture.whenComplete((bufferContainer, e) ->
		{
			try
			{
				// handle errors and early shutdown
				if (e != null)
				{
					if (!ExceptionUtil.isShutdownException(e))
					{
						LOGGER.error("Unexpected issue uploading buffers for pos: [" + DhSectionPos.toString(this.pos) + "], error: [" + e.getMessage() + "].", e);
					}
					
					if (bufferContainer != null)
					{
						// shouldn't happen, but just in case
						bufferContainer.close();
					}
					return;
				}
				
				if (parentFuture.isCancelled()
					|| this.closed
					// Should fix a bug where a renderer switch happens at just the wrong time.
					|| bufferContainer.isIncompatibleWith(OverrideInjector.INSTANCE.get(AbstractDhApiRenderDefinition.class)))
				{
					// if the parent future was canceled that likely means
					// this LodRenderSection was closed before this point,
					// meaning this buffer will become homeless, 
					// so we need to clean it up here
					bufferContainer.close();
					
					this.renderDataDirty = true;
					return;
				}
				
				bufferContainer.bounds = bounds;
				
				// close the old container
				LodBufferContainer oldContainer = this.renderBufferContainer;
				if (oldContainer != null)
				{
					// it covers the same area
					bufferContainer.lastVisibleFrame = oldContainer.lastVisibleFrame;
				}
				this.coverage = bufferContainer.buffersUploaded ? this.pendingCoverage : 0L;
				this.renderBufferContainer = bufferContainer.buffersUploaded ? bufferContainer : null;
				if (oldContainer != null)
				{
					oldContainer.close();
				}
				
				// upload complete
				this.renderDataDirty = false;
				
				if (this.closed)
				{
					// closed while the container was replaced
					this.closeBufferContainer();
				}
				else if (oldContainer == null)
				{
					this.quadTree.onSectionLoaded();
				}
			}
			catch (Exception finishEx)
			{
				LOGGER.error("Unexpected buffer finish exception: ["+finishEx.getMessage()+"]", finishEx);
			}
		});
	}
	
	//endregion render data uploading
	
	
	
	//=================//
	// rendering state //
	//=================//
	//region
	
	public boolean canRender() { return this.renderBufferContainer != null; }
	public boolean gpuUploadComplete() 
	{ 
		return this.renderBufferContainer != null
			// render dirty is here so we can trigger new GPU uploads
			// even if the render data is present
			&& !this.renderDataDirty; 
	}
	
	public boolean getRenderingEnabled() { return this.renderingEnabled; }
	public void setRenderingEnabled(boolean enabled) { this.renderingEnabled = enabled;}
	
	public boolean gpuUploadInProgress() { return this.getAndBuildRenderDataFutureRef.get() != null; }
	
	//endregion
	
	
	
	//==============//
	// base methods //
	//==============//
	//region base methods
	
	@Override
	public void debugRender(IDhApiDebugWireframeRenderer renderer)
	{
		Color color = Color.red;
		if (this.renderingEnabled)
		{
			//color = Color.green;
			return;
		}
		else if (this.getAndBuildRenderDataFutureRef.get() != null)
		{
			color = Color.yellow;
		}
		else if (this.canRender())
		{
			//color = Color.cyan;
			return;
		}
		
		int levelMinY = this.clientLevelWrapper.getMinHeight();
		int levelMaxY = this.clientLevelWrapper.getMaxHeight();
		
		// show the wireframe a bit lower than world max height,
		// since most worlds don't render all the way up to the max height
		int levelHeightRange = (levelMaxY - levelMinY);
		int maxY = levelMaxY - (levelHeightRange / 2);
		
		renderer.renderBox(new DebugWireframeHandler.Box(this.pos, levelMinY, maxY, 0.01f, color));
	}
	
	@Override
	public String toString()
	{
		return  "pos=[" + DhSectionPos.toString(this.pos) + "] " +
				"enabled=[" + this.getRenderingEnabled() + "] " +
				"canRender=[" + this.canRender() + "] " +	
				"uploading=[" + this.gpuUploadInProgress() + "] "
				;
	}
	
	/** 
	 * Should be called directly before this section is closed.
	 * @return null if there's nothing that can be used again 
	 */
	@Nullable
	LodBufferContainer takeBufferContainer()
	{
		LodBufferContainer container = this.renderBufferContainer;
		if (container == null
			|| !container.buffersUploaded
			|| this.renderDataDirty
			|| this.gpuUploadInProgress())
		{
			return null;
		}
		this.renderBufferContainer = null;
		return container;
	}
	/** The opposite of {@link LodRenderSection#takeBufferContainer} */
	void setBufferContainer(LodBufferContainer container, long coverage)
	{
		this.coverage = coverage;
		this.renderBufferContainer = container;
	}
	private void closeBufferContainer()
	{
		LodBufferContainer oldContainer = this.renderBufferContainer;
		this.renderBufferContainer = null;
		if (oldContainer != null)
		{
			oldContainer.close();
		}
	}
	
	@Override
	public void close()
	{
		this.closed = true;
		DEBUG_RENDERER.unregister(this, Config.Client.Advanced.Debugging.DebugWireframe.showRenderSectionStatus);
		
		if (Config.Client.Advanced.Debugging.DebugWireframe.showRenderSectionStatus.get())
		{
			// show a particle for the closed section
			DEBUG_RENDERER.makeParticle(
				new DebugWireframeHandler.BoxParticle(
					new DebugWireframeHandler.Box(this.pos, 128f, 156f, 0.09f, Color.RED.darker()),
					0.5, 32f
				)
			);
		}
		
		
		// render loading is no longer needed
		CompletableFuture<Void> buildFuture = this.getAndBuildRenderDataFutureRef.get();
		if (buildFuture != null)
		{
			// remove the task from our executor if present
			// note: don't cancel the task since that prevents cleanup, we just don't want it to run
			PriorityTaskPicker.Executor renderLoaderExecutor = ThreadPoolUtil.getRenderLoadingExecutor();
			if (renderLoaderExecutor != null 
				&& !renderLoaderExecutor.isTerminated())
			{
				Runnable runnable = this.getAndBuildRenderDataRunnable;
				if (runnable != null)
				{
					renderLoaderExecutor.remove(runnable);
				}
			}
			
			// cancel the future after removing the runnable
			// to make sure the runnable is properly removed
			buildFuture.cancel(true);
		}
		
		
		this.setRenderingEnabled(false);
		this.closeBufferContainer();
	}
	
	//endregion base methods
	
	
	
}
