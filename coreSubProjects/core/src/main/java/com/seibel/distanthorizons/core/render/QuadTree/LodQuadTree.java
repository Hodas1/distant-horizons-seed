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

import com.seibel.distanthorizons.api.enums.config.EDhApiMaxHorizontalResolution;
import com.seibel.distanthorizons.api.interfaces.render.IDhApiCustomRenderRegister;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.AbstractDhApiRenderDefinition;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.IDhApiDebugWireframeRenderer;
import com.seibel.distanthorizons.core.util.math.DhVec3f;
import com.seibel.distanthorizons.core.config.Config;
import com.seibel.distanthorizons.core.config.listeners.IConfigListener;
import com.seibel.distanthorizons.core.dataObjects.fullData.sources.FullDataSourceV2;
import com.seibel.distanthorizons.core.dataObjects.render.bufferBuilding.LodBufferContainer;
import com.seibel.distanthorizons.core.dependencyInjection.SingletonInjector;
import com.seibel.distanthorizons.core.enums.EDhDirection;
import com.seibel.distanthorizons.core.file.fullDatafile.V2.FullDataSourceProviderV2;
import com.seibel.distanthorizons.core.file.fullDatafile.V2.FullDataUpdatePropagatorV2;
import com.seibel.distanthorizons.core.generation.seedterrain.SeedMeshBuilder;
import com.seibel.distanthorizons.core.generation.tasks.DataSourceRetrievalResult;
import com.seibel.distanthorizons.core.generation.tasks.ERetrievalResultState;
import com.seibel.distanthorizons.core.level.IDhClientLevel;
import com.seibel.distanthorizons.core.logging.DhLogger;
import com.seibel.distanthorizons.core.logging.DhLoggerBuilder;
import com.seibel.distanthorizons.core.pos.blockPos.DhBlockPos;
import com.seibel.distanthorizons.core.pos.blockPos.DhBlockPos2D;
import com.seibel.distanthorizons.core.pos.DhSectionPos;
import com.seibel.distanthorizons.core.render.CameraZoom;
import com.seibel.distanthorizons.core.render.PlayerMotion;
import com.seibel.distanthorizons.core.render.RenderBufferHandler;
import com.seibel.distanthorizons.core.render.ZoomDetail;
import com.seibel.distanthorizons.core.render.renderer.DebugWireframeHandler;
import com.seibel.distanthorizons.core.render.renderer.BeaconRenderHandler;
import com.seibel.distanthorizons.core.render.renderer.IDebugRenderable;
import com.seibel.distanthorizons.core.sql.dto.BeaconBeamDTO;
import com.seibel.distanthorizons.core.sql.repo.BeaconBeamRepo;
import com.seibel.distanthorizons.core.util.LodUtil;
import com.seibel.distanthorizons.core.util.ThreadUtil;
import com.seibel.distanthorizons.core.util.WorldGenUtil;
import com.seibel.distanthorizons.core.util.objects.quadTree.QuadNode;
import com.seibel.distanthorizons.core.util.objects.quadTree.QuadTree;
import com.seibel.distanthorizons.core.util.threading.PriorityTaskPicker;
import com.seibel.distanthorizons.core.util.threading.ThreadPoolUtil;
import com.seibel.distanthorizons.coreapi.DependencyInjection.OverrideInjector;
import com.seibel.distanthorizons.coreapi.util.MathUtil;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongIterator;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.annotation.WillNotClose;
import java.awt.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;

/**
 * This quadTree structure is our core data structure and holds
 * all rendering data.
 */
public class LodQuadTree extends QuadTree<LodRenderSection> implements IDebugRenderable, IConfigListener, AutoCloseable
{
	private static final DhLogger LOGGER = new DhLoggerBuilder().build();
	
	private static final DebugWireframeHandler DEBUG_RENDERER = SingletonInjector.INSTANCE.get(DebugWireframeHandler.class);
	
	
	
	public final int blockRenderDistanceDiameter;
	@WillNotClose
	private final FullDataSourceProviderV2 fullDataSourceProvider;
	
	/** there should only ever be one {@link LodQuadTree} so having the thread static should be fine */
	private final ThreadPoolExecutor fullDataRetrievalQueueThread;
	
	/**
	 * This holds every {@link DhSectionPos} that should be reloaded next tick. <br>
	 * This is a {@link ConcurrentLinkedQueue} because new sections can be added to this list via the world generator threads.
	 */
	private final ConcurrentLinkedQueue<Long> sectionsToReload = new ConcurrentLinkedQueue<>();
	
	private static final long ADJACENT_RELOAD_DELAY_IN_MS = 4_000L;
	/** 
	 * Sections that aren't close to the player consist of multiple smaller ones. 
	 * While chunks are generated they'd be created again for each of them, a bit later they are created once with all changes.
	 */
	private static final long DISTANT_RELOAD_DELAY_IN_MS = 2_500L;
	/** when sections next to a changed section should be added to {@link LodQuadTree#sectionsToReload} */
	private final ConcurrentHashMap<Long, Long> delayedReloadTimeByPos = new ConcurrentHashMap<>();
	private final IDhClientLevel level;
	/** 
	 * Note: this doesn't lock all operations as some other threads/operations
	 * that may traverse the tree while it's being modified.
	 * IE {@link RenderBufferHandler} will walk through the tree each frame.
	 */
	private final ReentrantLock treeTickLock = new ReentrantLock();
	
	private final AtomicBoolean requeueAllRetrievalTasksRef = new AtomicBoolean(false);
	private final AtomicBoolean queueThreadRunningRef = new AtomicBoolean(false);
	
	
	/**
	 * contains the list of beacons currently being rendered in this section 
	 * if this list is modified the {@link LodQuadTree#beaconRenderHandler} should be updated to match.
	 */
	private final ArrayList<BeaconRenderHandler.BeaconBeamWithWidth> beaconList = new ArrayList<>();
	@Nullable
	private final BeaconRenderHandler beaconRenderHandler;
	@Nullable
	private final BeaconBeamRepo beaconBeamRepo;
	/** used to prevent updating the beacons concurrently */
	@NotNull
	private CompletableFuture<Void> beaconUpdateFuture = CompletableFuture.completedFuture(null);
	
	
	/** 
	 * The smallest numerical detail level number that can be rendered. <Br>
	 * Stored as an absolute detail level (ie lowest numerical value is 0)
	 */
	private byte maxLeafRenderDetailLevel;
	/** 
	 * the largest numerical detail level number that can be rendered. <Br>
	 * Stored as an absolute detail level (ie lowest numerical value is 0)
	 */
	private byte minRootRenderDetailLevel;
	
	/** used to calculate when a detail drop will occur */
	private double detailDropOffDistanceUnit;
	/** used to calculate when a detail drop will occur */
	private double detailDropOffLogBase;
	
	/** the {@link DhSectionPos} that need to be retrieved/generated */
	private final Set<Long> missingGenerationPosSet = Collections.newSetFromMap(new ConcurrentHashMap<>()); // concurrency is annoying but required due to needing to add/remove items in the world gen future
	private final Set<Long> queuedGenerationPosSet = Collections.newSetFromMap(new ConcurrentHashMap<>());
	/** cached array to prevent having to re-allocate it each tick */
	private final LongArrayList sortedMissingPosList = new LongArrayList();
	
	private long lastRegenTaskCountQueryMs = 0L;
	private long cachedRegenTaskCount = 0L;
	private long lastOutdatedTaskCheckMs = 0L;
	/** has to stay the same during a tick, otherwise parents and children would expect different detail levels */
	private PlayerMotion tickMotion = PlayerMotion.getCurrent();
	/** has to stay the same during a tick as well */
	private volatile CameraZoom tickZoom = CameraZoom.INSTANCE.copy();
	
	/** sections that should be loaded, the most important ones are at the start */
	private final ArrayDeque<LodRenderSection> waitingLoadQueue = new ArrayDeque<>();
	/** how many loads can be ready to start, more would only delay important ones */
	private static final int MAX_QUEUED_LOAD_COUNT = 2;
	/** render loads that haven't been started yet, world gen waits on them */
	private volatile int waitingRenderLoadCount = 0;
	
	private static final long MAX_RECENT_BYTE_COUNT = 192L * 1024L * 1024L;
	private static final long MAX_RECENT_AGE_IN_MS = 120_000L;
	/** sections that were replaced by a less detailed one a short time ago */
	private final RecentSectionCache<LodBufferContainer> recentSections = new RecentSectionCache<>(MAX_RECENT_BYTE_COUNT, MAX_RECENT_AGE_IN_MS, LodBufferContainer::close);
	
	/** 
	 * Only changed by the render thread.
	 * @see LodBufferContainer#lastVisibleFrame 
	 */
	public volatile int renderedFrameCount = 0;
	/** the ticks are a bit behind the frames */
	private static final int VISIBLE_FRAME_COUNT = 10;
	
	private static final long MIN_NANOS_BETWEEN_TICKS = TimeUnit.MILLISECONDS.toNanos(25L);
	/** ticking the tree should never use more than a small part of a single thread */
	private static final int MIN_TICK_TIMES_BETWEEN_TICKS = 4;
	/** see {@link LodQuadTree#onFrameRendered} */
	private final ThreadPoolExecutor earlyTickThread;
	private final AtomicBoolean earlyTickQueuedRef = new AtomicBoolean(false);
	/** true if something could change before the next normal tick */
	private volatile boolean earlyTickWanted = false;
	private volatile long nextEarlyTickNano = System.nanoTime();
	private volatile DhBlockPos2D lastTickPlayerPos = null;
	private volatile boolean closed = false;
	
	private final ArrayList<LodRenderSection> debugNodeList = new ArrayList<>();
	/** cached to prevent re-allocating each tick */
	private final QuadTreeTickNodeHolder tickNodeHolder = new QuadTreeTickNodeHolder();
	
	/** list of sections that should be rendered */
	private ArrayList<LodRenderSection> enabledSections = new ArrayList<>();
	/** alternate list for thread safety  */
	private ArrayList<LodRenderSection> altEnabledSections = new ArrayList<>();
	/** This lock should be very quick since it will be used on the render thread */ 
	private final ReentrantLock enabledRenderSectionLock = new ReentrantLock();
	
	
	
	//=============//
	// constructor //
	//=============//
	//region constructor
	
	public LodQuadTree(
			IDhClientLevel level, int viewDiameterInBlocks,
			int initialPlayerBlockX, int initialPlayerBlockZ,
			FullDataSourceProviderV2 fullDataSourceProvider)
	{
		super(viewDiameterInBlocks, FullDataSourceV2.WIDTH, 
			new DhBlockPos2D(initialPlayerBlockX, initialPlayerBlockZ), DhSectionPos.SECTION_MINIMUM_DETAIL_LEVEL);
		
		DEBUG_RENDERER.register(this, Config.Client.Advanced.Debugging.DebugWireframe.showQuadTreeRenderStatus);
		
		this.level = level;
		this.fullDataSourceProvider = fullDataSourceProvider;
		this.blockRenderDistanceDiameter = viewDiameterInBlocks;
		
		this.fullDataRetrievalQueueThread = ThreadUtil.makeSingleDaemonThreadPool("["+this.level.getLevelWrapper().getDimensionName()+"] LodQuadTree Data Retrieval Queue");
		this.earlyTickThread = ThreadUtil.makeSingleDaemonThreadPool("["+this.level.getLevelWrapper().getDimensionName()+"] LodQuadTree Early Tick");
		
		IDhApiCustomRenderRegister genericObjectRenderer = this.level.getGenericRendererRegister();
		this.beaconRenderHandler = (genericObjectRenderer != null) ? new BeaconRenderHandler(genericObjectRenderer) : null;
		
		this.beaconBeamRepo = this.level.getBeaconBeamRepo();
		
		Config.Common.WorldGenerator.generatorPlan.addListener(this);
		
	}
	
	//endregion constructor
	
	
	
	//==================//
	// property getters //
	//==================//
	//region property getters
	
	public void populateListWithEnabledRenderSections(ArrayList<LodRenderSection> tempProcessNodeList)
	{
		try
		{
			// lock for thread safety
			this.enabledRenderSectionLock.lock();
			
			tempProcessNodeList.clear();
			
			// manual add and loop to reduce GC pressure due to addAll() doing unnecessary
			// array copies
			for (int i = 0; i < this.enabledSections.size(); i++)
			{
				tempProcessNodeList.add(this.enabledSections.get(i));
			}
		}
		finally
		{
			this.enabledRenderSectionLock.unlock();
		}
	}
	
	public int getWaitingRenderLoadCount() { return this.waitingRenderLoadCount; }

	//endregion property getters
	
	
	
	//=============//
	// tick update //
	//=============//
	//region tick update
	
	/** 
	 * update the quadTree using the playerPos 
	 * and queue any necessary work based on the tree's state.
	 */
	public void tryTick(DhBlockPos2D playerPos)
	{
		if (this.level == null
			|| this.closed)
		{
			// the quad tree was created before a level reference was created
			return;
		}
		
		
		
		// don't tick the tree if a modification is still going
		if (this.treeTickLock.tryLock())
		{
			long startNano = System.nanoTime();
			// what's finished during this tick may need another one
			this.earlyTickWanted = false;
			this.lastTickPlayerPos = playerPos;
			
			// this shouldn't be updated while the tree is being iterated through
			this.updateDetailLevelVariables();
			
			try
			{
				if (!this.closed)
				{
					this.updateAllRenderSections(playerPos);
				}
			}
			catch (Exception e)
			{
				LOGGER.error("Quad Tree tick exception for level: [" + this.level.getLevelWrapper().getDhIdentifier() + "], error: [" + e.getMessage() + "].", e);
			}
			finally
			{
				long endNano = System.nanoTime();
				this.nextEarlyTickNano = endNano + Math.max(MIN_NANOS_BETWEEN_TICKS, (endNano - startNano) * MIN_TICK_TIMES_BETWEEN_TICKS);
				this.treeTickLock.unlock();
			}
		}
	}
	
	/**
	 * Each detail level can only be loaded after the one before it is visible.
	 * With just the normal ticks most of the time would be spent waiting for the next one. <br><br>
	 * 
	 * Called by the render thread.
	 */
	public void onFrameRendered()
	{
		DhBlockPos2D playerPos = this.lastTickPlayerPos;
		if (playerPos == null
			|| (!this.earlyTickWanted && !CameraZoom.INSTANCE.hasMovedSince(this.tickZoom))
			|| System.nanoTime() - this.nextEarlyTickNano < 0
			|| !this.earlyTickQueuedRef.compareAndSet(false, true))
		{
			return;
		}
		
		try
		{
			this.earlyTickThread.execute(() ->
			{
				try
				{
					this.tryTick(playerPos);
				}
				finally
				{
					this.earlyTickQueuedRef.set(false);
				}
			});
		}
		catch (RejectedExecutionException ignore) { /* the tree was closed */ }
	}
	/** Called after a section can be rendered for the first time, can be called by any thread */
	void onSectionLoaded() { this.earlyTickWanted = true; }
	
	private void updateAllRenderSections(DhBlockPos2D playerPos)
	{
		// this data will be updated as we walk through the tree
		this.tickNodeHolder.clear();
		this.tickMotion = PlayerMotion.getCurrent();
		this.tickZoom = CameraZoom.INSTANCE.copy();
		this.recentSections.removeOld(System.currentTimeMillis());
		
		
		//===================//
		// recenter the tree //
		//===================//
		//region
		
		// remove out of bound sections
		this.setCenterBlockPos(playerPos, 
			// remove completely out of bound nodes
			// (the root node is no longer in bounds)
			(renderSection) ->
			{
				if (renderSection != null)
				{
					this.fullDataSourceProvider.removeRetrievalRequestIf((long genPos) -> DhSectionPos.contains(renderSection.pos, genPos));
					
					// unfortunately we have to fully go through each set
					// since a removed position may be larger than the multiple generated positions
					// it contains
					this.missingGenerationPosSet.removeIf((Long genPos) -> DhSectionPos.contains(renderSection.pos, genPos));
					this.queuedGenerationPosSet.removeIf((Long genPos) -> DhSectionPos.contains(renderSection.pos, genPos));
					
					renderSection.close();
				}
			},
			// mutate partially out of bound nodes
			// (the root node is still in bounds, but this individual child node isn't)
			(renderSection) ->
			{
				if (renderSection != null)
				{
					// when this node comes back into render distance
					// we'll need to re-load it since the full data
					// may have been modified while it was out of bounds
					renderSection.renderDataDirty = true;
				}
			}
		);
		
		//endregion
		
		
		
		//=======================//
		// walk through the tree //
		//=======================//
		//region
		
		// reloading is for sections that have been loaded once already
		this.reloadQueuedSections();
		
		// walk through each root node
		LongIterator rootPosIterator = this.rootNodePosIterator();
		while (rootPosIterator.hasNext())
		{
			// make sure all root nodes have been created
			long rootPos = rootPosIterator.nextLong();
			if (this.getNode(rootPos) == null)
			{
				this.setValue(rootPos, this.createRenderSection(rootPos));
			}
			
			QuadNode<LodRenderSection> rootNode = this.getNode(rootPos);
			LodUtil.assertTrue(rootNode != null, "All root nodes should have been created by this point.");
			this.recursivelyUpdateRenderSectionNode(
				playerPos, 
				rootNode, null, rootNode, rootNode.sectionPos);
		}
		
		//endregion
		
		
		
		//============//
		// queue work //
		//============//
		//region
		
		if (this.requeueAllRetrievalTasksRef.getAndSet(false))
		{
			Iterator<QuadNode<LodRenderSection>> nodeIterator = this.nodeIterator();
			while (nodeIterator.hasNext())
			{
				QuadNode<LodRenderSection> node = nodeIterator.next();
				if (node == null || node.value == null)
				{
					continue;
				}
				
				node.value.queuedMissingSectionsForRetrieval = false;
			}
		}
		
		// loading is for sections that haven't rendered yet
		this.loadQueuedSections(playerPos, this.tickNodeHolder.getLoadSections());
		
		//endregion
		
		
		
		//==================//
		// enable rendering //
		//==================//
		//region
		
		this.altEnabledSections.clear();
		
		for (QuadNode<LodRenderSection> node : this.tickNodeHolder.getEnabledNodes())
		{
			// shouldn't happen, but just in case
			if (node == null || node.value == null) { continue; }
			
			this.enableRenderSection(node.value);
		}
		for (QuadNode<LodRenderSection> node : this.tickNodeHolder.getEnableDeleteChildrenNodes())
		{
			if (node == null || node.value == null) { continue; }
			
			this.enableRenderSection(node.value);
		}
		
		//endregion
		
		
		
		//====================//
		// update render list //
		//====================//
		//region
		
		try
		{
			this.enabledRenderSectionLock.lock();
			
			ArrayList<LodRenderSection> temp = this.enabledSections;
			this.enabledSections = this.altEnabledSections;	
			this.altEnabledSections = temp;
		}
		finally
		{
			this.enabledRenderSectionLock.unlock();
		}
		
		//endregion
		
		
		
		//=========================//
		// node disabling/deletion //
		//=========================//
		//region
		
		for (QuadNode<LodRenderSection> node : this.tickNodeHolder.getDisableNodes())
		{
			if (node == null || node.value == null) { continue; }
			
			node.value.setRenderingEnabled(false);
		}
		
		for (QuadNode<LodRenderSection> node : this.tickNodeHolder.getEnableDeleteChildrenNodes())
		{
			if (node == null
				|| node.value == null
				// only clear the children if there are children to clear
				|| node.getDirectChildCount() == 0) 
			{
				continue; 
			}
			
			// we have conflicting desires for running this method.
			// 1. running on the render thread to prevent closing data sources that are actively being rendered.
			// 2. closing nodes that were queued due to zoom, but are no longer needed.
			// If we run this on the render thread we lag the render thread and end up queueing a lot
			// of unnecessary work.
			// However, running this on this thread prevents infinitely growing lod-loading tasks.
			// Due to the problems with infinitely growing tasks, we're going to run this method
			// here instead of the render thread.
			node.deleteAllChildren((childRenderSection) ->
			{
				if (childRenderSection != null)
				{
					this.removeRenderSection(childRenderSection);
				}
			});
		}
		
		//endregion
		
		
		
		//=================//
		// beacon enabling //
		//=================//
		//region
		
		this.tryRefreshRenderingBeaconsAsync(playerPos);
		
		//endregion
		
		
		
		//===================//
		// world gen queuing //
		//===================//
		//region
		
		this.removeOutdatedRetrievalTasks(playerPos);
		
		// queue full data retrieval (world gen) requests if needed
		if (this.threadPoolCanAcceptWorldGenTasks()
			&& this.fullDataSourceProvider.canQueueRetrievalNow()
			&& !this.queueThreadRunningRef.get())
		{
			this.queueThreadRunningRef.set(true); // don't run multiple threads at once
			
			// needs to be called outside the queue thread to prevent concurrency issues
			ArrayList<QuadNode<LodRenderSection>> worldGenNodes = this.tickNodeHolder.getWorldGenNodesNearToFar(playerPos);
			
			// running on a separate thread allows for faster loading
			// of finished LODs
			this.fullDataRetrievalQueueThread.execute(() ->
			{
				try
				{
					for (int i = 0; i < worldGenNodes.size(); i++)
					{
						QuadNode<LodRenderSection> node = worldGenNodes.get(i);
						if (node == null 
							|| node.value == null) 
						{
							continue; 
						}
						
						// since this section wants to render
						// check if it needs any generation to do so
						if (!node.value.queuedMissingSectionsForRetrieval)
						{
							node.value.queuedMissingSectionsForRetrieval = true;
							this.tryQueuePosForRetrieval(node.value.pos); // can be quite slow
						}
					}
					
					// Keep looping as long as there's something to queue.
					// This allows really fast generators to remain fed.
					while (!Thread.interrupted())
					{
						int missingPosCountBeforeQueuing = this.missingGenerationPosSet.size();
						
						this.startQueuedRetrievalTasks(playerPos);
						
						
						boolean workRemaining = !this.missingGenerationPosSet.isEmpty();
						if (!workRemaining)
						{
							// Nothing left to queue, the queuing thread can stop looking.
							// The next tree tick will restart it when new work shows up.
							break;
						}
						
						boolean somethingQueued = this.missingGenerationPosSet.size() != missingPosCountBeforeQueuing;
						if (!somethingQueued)
						{
							// there's work in the queue, but we weren't able to
							// queue any of it this loop (generator queue is probably full).
							// Stop here so the next tick restarts this thread with a new snapshot of the world gen nodes,
							// otherwise sections that become renderable while the queue stays busy
							// are never checked for missing generation and stay as holes.
							break;
						}
					}
				}
				catch (Exception e)
				{
					LOGGER.error("Unexpected error starting queued retrieval tasks, error: [" + e.getMessage() + "].", e);
				}
				finally
				{
					this.queueThreadRunningRef.set(false);
				}
			});
		}
		
		//endregion
		
	}
	
	private void enableRenderSection(LodRenderSection renderSection)
	{
		if (!renderSection.getRenderingEnabled()
			&& this.tickZoom.magnification > CameraZoom.NOT_ZOOMED_MAGNIFICATION)
		{
			// the next detail level is needed if this section turns out to be visible 
			this.earlyTickWanted = true;
		}
		
		renderSection.setRenderingEnabled(true);
		this.altEnabledSections.add(renderSection);
	}
	
	//=========================//
	// tick - recursive update //
	//=========================//
	//region
	
	/** @return true if the node at this position has uploaded its render data */
	private boolean recursivelyUpdateRenderSectionNode(
		@NotNull DhBlockPos2D playerPos, 
		@NotNull QuadNode<LodRenderSection> rootNode, 
		@Nullable QuadNode<LodRenderSection> parentNode, 
		@Nullable QuadNode<LodRenderSection> quadNode, 
		long sectionPos // section pos is needed here since the quad node may be null
		)
	{
		//=====================//
		// get/create the node //
		// and render section  //
		//=====================//
		//region
		
		quadNode = this.tryAddNodeToTree(rootNode, quadNode, sectionPos);
		
		
		// Skip sections that are out-of-bounds.
		// If not done some sections will appear and/or generate 
		// outside the desired render distance
		if (!this.isSectionPosInBounds(quadNode.sectionPos))
		{
			this.tickNodeHolder.addDisableNode(quadNode);
			this.recursivelyDisableChildNodes(quadNode);
			if (quadNode.value != null)
			{
				// nothing is needed here
				quadNode.value.shownCoverage = LodRenderSection.FULL_COVERAGE;
			}
			return true;
		}
		
		
		// make sure the render section is created (shouldn't be necessary, but just in case)
		LodRenderSection renderSection = quadNode.value;
		if (renderSection == null)
		{
			renderSection = this.createRenderSection(sectionPos);
			quadNode.setValue(sectionPos, renderSection);
		}
		
		//endregion
		
		
		
		//===============================//
		// handle enabling, loading,     //
		// and disabling render sections //
		//===============================//
		//region
		
		byte expectedDetailLevel = this.calcExpectedDetailLevel(playerPos, quadNode.sectionPos);
		expectedDetailLevel = (byte) Math.min(expectedDetailLevel, this.minRootRenderDetailLevel);
		expectedDetailLevel += DhSectionPos.SECTION_MINIMUM_DETAIL_LEVEL;
		
		boolean splitForZoom = false;
		if (quadNode != rootNode
			&& DhSectionPos.getDetailLevel(quadNode.sectionPos) > expectedDetailLevel
			&& this.tickZoom.magnification > CameraZoom.NOT_ZOOMED_MAGNIFICATION
			&& DhSectionPos.getDetailLevel(quadNode.sectionPos) <= this.calcUnzoomedSectionDetailLevel(playerPos, quadNode.sectionPos))
		{
			if (this.shouldSplitForZoom(renderSection))
			{
				splitForZoom = true;
			}
			else
			{
				// good enough
				expectedDetailLevel = DhSectionPos.getDetailLevel(quadNode.sectionPos);
			}
		}
		renderSection.splitForZoom = splitForZoom;
		
		// roots with too low detail are never drawn
		boolean rootDetailTooLow = (quadNode == rootNode)
			&& DhSectionPos.getDetailLevel(quadNode.sectionPos) > expectedDetailLevel;
		
		// parents load first, except skipped roots
		boolean waitingForParent = (parentNode != null)
			&& (parentNode != rootNode)
			&& !parentNode.value.canRender();
		
		if (!rootDetailTooLow
			&& !renderSection.gpuUploadInProgress()
			&& !renderSection.gpuUploadComplete())
		{
			if (waitingForParent)
			{
				this.tickNodeHolder.incrementWaitingForParentCount();
			}
			else
			{
				LodBufferContainer parentContainer = (parentNode != null && parentNode.value.splitForZoom) 
					? parentNode.value.renderBufferContainer 
					: null;
				renderSection.zoomPriority = (parentContainer != null) ? ZoomDetail.getPriority(parentContainer, this.tickZoom) : 0.0;
				this.tickNodeHolder.addLoadSection(renderSection);
			}
		}
		
		
		if (DhSectionPos.getDetailLevel(quadNode.sectionPos) > expectedDetailLevel)
		{
			return this.onDetailLevelTooLow(playerPos, rootNode, quadNode);
		}
		// the (expectedDetailLevel-1) fixes corners being cut out due to distance calculations using the LOD center 
		else if (DhSectionPos.getDetailLevel(quadNode.sectionPos) == expectedDetailLevel 
			|| DhSectionPos.getDetailLevel(quadNode.sectionPos) == expectedDetailLevel - 1)
		{
			return this.onDesiredDetailLevel(quadNode, parentNode);
		}
		else
		{
			// A zoomed in camera boosts detail directionally, 
			// so when a node intersects the zoom cone and we recurse down,
			// its out-of-cone children can end up several
			// detail levels finer than their own distance alone would request.
			// Rendering them at the finer level keeps the tree consistent and only
			// affects a thin shell of sections around the zoom cone.
			// The same goes for what's ahead of a moving player.
			if (this.tickZoom.magnification > CameraZoom.NOT_ZOOMED_MAGNIFICATION
				|| this.tickMotion.isMoving)
			{
				return this.onDesiredDetailLevel(quadNode, parentNode);
			}
			
			throw new IllegalStateException("LodQuadTree shouldn't be updating renderSections below the expected detail level: [" + expectedDetailLevel + "].");
		}
		
		//endregion
	}
	/** 
	 * Zooming in makes everything up to the end of the render distance look closer,
	 * but most of that is hidden behind hills or too small to notice a difference.
	 * @return true if the section should be replaced by smaller ones 
	 */
	private boolean shouldSplitForZoom(LodRenderSection renderSection)
	{
		if (renderSection.splitForZoom)
		{
			// The smaller sections can be hidden when the large one wasn't,
			// always switching between them would never end.
			return true;
		}
		
		LodBufferContainer container = renderSection.renderBufferContainer;
		if (container == null)
		{
			// it isn't known yet what this section looks like
			return false;
		}
		
		boolean childrenAlreadyLoaded = true;
		for (int i = 0; i < 4 && childrenAlreadyLoaded; i++)
		{
			childrenAlreadyLoaded = this.recentSections.contains(DhSectionPos.getChildByIndex(renderSection.pos, i));
		}
		if (childrenAlreadyLoaded)
		{
			return true;
		}
		
		// negative if it was never visible
		int framesSinceVisible = this.renderedFrameCount - container.lastVisibleFrame;
		return framesSinceVisible >= 0
			&& framesSinceVisible <= VISIBLE_FRAME_COUNT
			&& ZoomDetail.needsMoreDetail(container, this.tickZoom);
	}
	
	/** @return true if the node at this position has uploaded its render data */
	private boolean onDetailLevelTooLow(
		@NotNull DhBlockPos2D playerPos, 
		@NotNull QuadNode<LodRenderSection> rootNode, 
		@NotNull QuadNode<LodRenderSection> quadNode)
	{
		// recursively update each child node
		int childNodeRenderCount = 0;
		for (int i = 0; i < 4; i++)
		{
			long childPos = DhSectionPos.getChildByIndex(quadNode.sectionPos, i);
			QuadNode<LodRenderSection> childNode = quadNode.getChildByIndex(i);
			
			boolean childCanRender = this.recursivelyUpdateRenderSectionNode(
				playerPos,
				rootNode, quadNode, childNode, childPos);
			if (childCanRender)
			{
				// node can be rendered
				childNodeRenderCount++;
			}
		}
		
		boolean isRootNode = (quadNode == rootNode);
		if (isRootNode)
		{
			// Never render the root node.
			// This is done to prevent flashing when moving across root node
			// boundaries.
			// Otherwise, when moving, new empty nodes will be added at the edge of the tree
			// which will require the root node to render to cover the "empty" area.
			this.tickNodeHolder.addDisableNode(quadNode);
			return false;
		}
		else if (childNodeRenderCount >= 4)
		{
			// The children can finish loading before their terrain exists 
			// (it's either being generated, or generation is paused).
			// Keep showing this section until they can replace all of it, otherwise there would be holes.
			long childCoverage = getChildCoverage(quadNode);
			LodRenderSection renderSection = quadNode.value;
			if (renderSection != null
				&& renderSection.canRender()
				&& (renderSection.coverage & ~childCoverage) != 0L)
			{
				this.tickNodeHolder.addEnableNode(quadNode);
				this.recursivelyDisableChildNodes(quadNode);
				renderSection.shownCoverage = renderSection.coverage;
				return true;
			}
			
			this.tickNodeHolder.addDisableNode(quadNode);
			if (renderSection != null)
			{
				renderSection.shownCoverage = childCoverage;
			}
			
			// all children can render,
			// the area will be filled when rendering
			return true;
		}
		else
		{
			boolean nodeCanRender = quadNode.value != null
									&& quadNode.value.canRender();
			if (nodeCanRender)
			{
				// not all child positions are loaded yet, this one should be rendered instead
				this.tickNodeHolder.addEnableNode(quadNode);
				this.recursivelyDisableChildNodes(quadNode);
				quadNode.value.shownCoverage = quadNode.value.coverage;
			}
			else
			{
				this.tickNodeHolder.addDisableNode(quadNode);
			}
			
			return nodeCanRender;
		}
	}
	/** @return which parts of the given node are covered by its children */
	private static long getChildCoverage(QuadNode<LodRenderSection> quadNode)
	{
		final int halfWidth = LodRenderSection.COVERAGE_WIDTH / 2;
		
		long coverage = 0L;
		for (int i = 0; i < 4; i++)
		{
			QuadNode<LodRenderSection> childNode = quadNode.getChildByIndex(i);
			if (childNode == null || childNode.value == null)
			{
				continue;
			}
			
			long childCoverage = childNode.value.shownCoverage;
			long childPos = childNode.sectionPos;
			int cellOffsetX = Math.floorMod(DhSectionPos.getX(childPos), 2) * halfWidth;
			int cellOffsetZ = Math.floorMod(DhSectionPos.getZ(childPos), 2) * halfWidth;
			for (int x = 0; x < halfWidth; x++)
			{
				for (int z = 0; z < halfWidth; z++)
				{
					// each cell is as large as 2x2 of the child's cells
					long childBits = LodRenderSection.getCoverageBit(x * 2, z * 2)
						| LodRenderSection.getCoverageBit(x * 2 + 1, z * 2)
						| LodRenderSection.getCoverageBit(x * 2, z * 2 + 1)
						| LodRenderSection.getCoverageBit(x * 2 + 1, z * 2 + 1);
					if ((childCoverage & childBits) == childBits)
					{
						coverage |= LodRenderSection.getCoverageBit(cellOffsetX + x, cellOffsetZ + z);
					}
				}
			}
		}
		return coverage;
	}
	
	/** @return true if the node at this position has uploaded its render data */
	private boolean onDesiredDetailLevel(
		@NotNull QuadNode<LodRenderSection> quadNode,
		@Nullable QuadNode<LodRenderSection> parentNode)
	{
		// Skip sections that are out-of-bounds.
		// If not done some sections will appear and/or generate 
		// outside the desired render distance
		if (!this.isSectionPosInBounds(quadNode.sectionPos))
		{
			return true;
		}
		
		if (quadNode.value != null 
			&& quadNode.value.canRender())
		{
			quadNode.value.shownCoverage = quadNode.value.coverage;
			if (!this.tickNodeHolder.getEnabledNodes().contains(parentNode))
			{
				this.tickNodeHolder.addEnableDeleteChildrenNode(quadNode);
				return true;
			}
			else
			{
				this.tickNodeHolder.addDisableNode(quadNode);
				return false;
			}
		}
		else
		{
			this.tickNodeHolder.addDisableNode(quadNode);
			return false;
		}
	}
	
	
	@NotNull
	private QuadNode<LodRenderSection> tryAddNodeToTree(
		@NotNull QuadNode<LodRenderSection> rootNode,
		@Nullable QuadNode<LodRenderSection> quadNode,
		long sectionPos // section pos is needed here since the quad node may be null
		)
	{
		// create the node
		if (quadNode == null)
		{
			rootNode.setValue(sectionPos, this.createRenderSection(sectionPos));
			quadNode = rootNode.getNode(sectionPos);
		}
		if (quadNode == null)
		{
			LodUtil.assertNotReach("Unable to add node with pos ["+DhSectionPos.toString(sectionPos)+"] to tree root ["+rootNode+"].");
		}
		
		return quadNode;
	}
	
	/** uses the old terrain if the section was removed a short time ago */
	private LodRenderSection createRenderSection(long pos)
	{
		LodRenderSection renderSection = new LodRenderSection(pos, this, this.level, this.fullDataSourceProvider);
		RecentSectionCache.Entry<LodBufferContainer> recentEntry = this.recentSections.take(pos);
		if (recentEntry != null)
		{
			if (recentEntry.value.isIncompatibleWith(OverrideInjector.INSTANCE.get(AbstractDhApiRenderDefinition.class)))
			{
				recentEntry.value.close();
			}
			else
			{
				renderSection.setBufferContainer(recentEntry.value, recentEntry.coverage);
			}
		}
		return renderSection;
	}
	/** the terrain is kept for a while, the player will often need it again */
	private void removeRenderSection(LodRenderSection renderSection)
	{
		renderSection.setRenderingEnabled(false);
		
		long coverage = renderSection.coverage;
		LodBufferContainer container = renderSection.takeBufferContainer();
		if (container != null)
		{
			this.recentSections.add(renderSection.pos, container, coverage, container.getByteCount(), System.currentTimeMillis());
		}
		renderSection.close();
	}
	
	private void recursivelyDisableChildNodes(@NotNull QuadNode<LodRenderSection> quadNode)
	{
		for (int i = 0; i < 4; i++)
		{
			QuadNode<LodRenderSection> childNode = quadNode.getChildByIndex(i);
			this.tickNodeHolder.removeEnableAndDisableNode(childNode);
			
			if (childNode != null)
			{
				this.recursivelyDisableChildNodes(childNode);
			}
		}
	}
	
	//endregion
	
	//=====================//
	// tick - work queuing //
	//=====================//
	//region
	
	private void reloadQueuedSections()
	{
		if (!this.delayedReloadTimeByPos.isEmpty())
		{
			long nowMs = System.currentTimeMillis();
			this.delayedReloadTimeByPos.forEach((delayedPos, reloadTimeMs) ->
			{
				if (reloadTimeMs <= nowMs && this.delayedReloadTimeByPos.remove(delayedPos, reloadTimeMs))
				{
					this.sectionsToReload.add(delayedPos);
				}
			});
		}
		
		Long pos;
		HashSet<Long> positionsToRequeue = new HashSet<>();
		while ((pos = this.sectionsToReload.poll()) != null)
		{
			if (positionsToRequeue.contains(pos))
			{
				// don't attempt to re-load positions that are already in the process of reloading
				continue;
			}
			
			LodRenderSection renderSection = this.tryGetValue(pos);
			if (renderSection != null)
			{
				if (renderSection.gpuUploadInProgress())
				{
					// if a section is already loading
					// we need to wait to trigger it again
					// if we don't trigger it again the LOD will be out of date
					// and may be invisible/missing
					positionsToRequeue.add(pos);
				}
				else if (renderSection.canRender())
				{
					// the walk loads it again after first time loads
					renderSection.renderDataDirty = true;
				}
			}
			else
			{
				this.recentSections.remove(pos);
			}
		}
		this.sectionsToReload.addAll(positionsToRequeue);
	}
	private void loadQueuedSections(DhBlockPos2D playerPos, HashSet<LodRenderSection> nodesNeedingLoading)
	{
		PriorityTaskPicker.Executor executor = ThreadPoolUtil.getRenderLoadingExecutor();
		if (executor == null)
		{
			return;
		}
		
		PlayerMotion motion = this.tickMotion;
		CameraZoom zoom = this.tickZoom;
		boolean zoomedIn = (zoom.magnification > CameraZoom.NOT_ZOOMED_MAGNIFICATION);
		
		ArrayList<LodRenderSection> loadSectionList = new ArrayList<>(nodesNeedingLoading);
		// a section can finish loading during the sort
		HashSet<LodRenderSection> reloadSections = new HashSet<>();
		for (LodRenderSection renderSection : loadSectionList)
		{
			if (renderSection.canRender())
			{
				reloadSections.add(renderSection);
			}
		}
		loadSectionList.sort((LodRenderSection a, LodRenderSection b) ->
		{
			// first time loads before reloads
			boolean aIsReload = reloadSections.contains(a);
			boolean bIsReload = reloadSections.contains(b);
			if (aIsReload != bIsReload)
			{
				return aIsReload ? 1 : -1;
			}
			
			// fill the world with the lowest detail LODs first
			boolean aFillsWorld = (DhSectionPos.getDetailLevel(a.pos) >= this.treeRootDetailLevel - 1);
			boolean bFillsWorld = (DhSectionPos.getDetailLevel(b.pos) >= this.treeRootDetailLevel - 1);
			if (aFillsWorld != bFillsWorld)
			{
				return aFillsWorld ? -1 : 1;
			}
			
			int aCenterBlockPosX = DhSectionPos.getCenterBlockPosX(a.pos);
			int aCenterBlockPosZ = DhSectionPos.getCenterBlockPosZ(a.pos);
			int bCenterBlockPosX = DhSectionPos.getCenterBlockPosX(b.pos);
			int bCenterBlockPosZ = DhSectionPos.getCenterBlockPosZ(b.pos);
			long aParentSectionPos = DhSectionPos.getParentPos(a.pos);
			long bParentSectionPos = DhSectionPos.getParentPos(b.pos);
			
			if (zoomedIn)
			{
				// what looks the coarsest first
				if (a.zoomPriority != b.zoomPriority)
				{
					return Double.compare(b.zoomPriority, a.zoomPriority);
				}
				
				// zoom cone LODs first
				double aBlockRadius = DhSectionPos.getBlockWidth(a.pos) * (Math.sqrt(2.0) / 2.0);
				double bBlockRadius = DhSectionPos.getBlockWidth(b.pos) * (Math.sqrt(2.0) / 2.0);
				boolean aInZoom = zoom.coneIntersectsCircle(playerPos.x, playerPos.z, aCenterBlockPosX, aCenterBlockPosZ, aBlockRadius);
				boolean bInZoom = zoom.coneIntersectsCircle(playerPos.x, playerPos.z, bCenterBlockPosX, bCenterBlockPosZ, bBlockRadius);
				if (aInZoom != bInZoom)
				{
					return aInZoom ? -1 : 1;
				}
			}
			
			if (motion.isMoving && !zoomedIn)
			{
				// ring by ring, starting with what the player is moving towards
				int aPriority = motion.getRingPriority(aParentSectionPos, playerPos, 1.0);
				int bPriority = motion.getRingPriority(bParentSectionPos, playerPos, 1.0);
				if (aPriority != bPriority)
				{
					return Integer.compare(aPriority, bPriority);
				}
			}
			
			// closer parents first so siblings load together
			int aParentBlockDistance = DhSectionPos.getChebyshevSignedBlockDistance(aParentSectionPos, playerPos);
			int bParentBlockDistance = DhSectionPos.getChebyshevSignedBlockDistance(bParentSectionPos, playerPos);
			if (aParentBlockDistance != bParentBlockDistance)
			{
				return Integer.compare(aParentBlockDistance, bParentBlockDistance);
			}
			
			double aBlockDistance = playerPos.dist(aCenterBlockPosX, aCenterBlockPosZ);
			double bBlockDistance = playerPos.dist(bCenterBlockPosX, bCenterBlockPosZ);
			return Double.compare(aBlockDistance, bBlockDistance); // smaller numbers first
		});
		
		synchronized (this.waitingLoadQueue)
		{
			this.waitingLoadQueue.clear();
			this.waitingLoadQueue.addAll(loadSectionList);
		}
		this.startWaitingLoads();
	}
	/** 
	 * Only hands out what the threads can start right away, that way the order can still be changed by the next tick. <br>
	 * Can be called by any thread.
	 */
	void startWaitingLoads()
	{
		PriorityTaskPicker.Executor executor = ThreadPoolUtil.getRenderLoadingExecutor();
		if (executor == null)
		{
			return;
		}
		
		int maxLoadingCount = executor.getPoolSize() + MAX_QUEUED_LOAD_COUNT;
		synchronized (this.waitingLoadQueue)
		{
			while (!this.waitingLoadQueue.isEmpty()
				&& executor.getQueueSize() + executor.getRunningTaskCount() < maxLoadingCount)
			{
				LodRenderSection renderSection = this.waitingLoadQueue.poll();
				if (!renderSection.gpuUploadInProgress() 
					&& !renderSection.gpuUploadComplete())
				{
					renderSection.uploadRenderDataToGpuAsync();
				}
			}
			this.waitingRenderLoadCount = this.waitingLoadQueue.size() + this.tickNodeHolder.getWaitingForParentCount();
		}
	}
	
	//endregion
	//endregion tick update
	
	
	
	//=================================//
	// full data retrieval (world gen) //
	//=================================//
	//region world gen
	
	/**
	 * Tasks that were queued before the player moved on would otherwise
	 * have to be finished before anything ahead of them could be queued. <br>
	 * Removed tasks are queued again once they are important enough.
	 */
	private void removeOutdatedRetrievalTasks(DhBlockPos2D playerPos)
	{
		PlayerMotion motion = this.tickMotion;
		long nowMs = System.currentTimeMillis();
		if (!motion.isMoving
			|| nowMs - this.lastOutdatedTaskCheckMs < MS_BETWEEN_OUTDATED_TASK_CHECKS
			|| !this.fullDataSourceProvider.retrieveNearestFirst())
		{
			return;
		}
		this.lastOutdatedTaskCheckMs = nowMs;
		
		HashSet<Long> waitingPosSet = new HashSet<>();
		this.fullDataSourceProvider.removeRetrievalRequestIf((long pos) ->
		{
			synchronized (waitingPosSet)
			{
				waitingPosSet.add(pos);
			}
			return false;
		});
		if (waitingPosSet.isEmpty())
		{
			return;
		}
		
		// everything that could be generated next
		int maxDistance = WorldGenUtil.getMaxRegenDistanceInBlocks();
		ArrayList<Integer> priorityList = new ArrayList<>();
		HashMap<Long, Integer> waitingPriorityByPos = new HashMap<>();
		for (long pos : waitingPosSet)
		{
			int priority = WorldGenUtil.getGenerationPriority(pos, playerPos, null, motion);
			waitingPriorityByPos.put(pos, priority);
			priorityList.add(priority);
		}
		for (long pos : this.missingGenerationPosSet)
		{
			if (!waitingPosSet.contains(pos)
				&& (maxDistance < 0 || WorldGenUtil.getNearestFirstPriority(pos, playerPos, null) <= maxDistance))
			{
				priorityList.add(WorldGenUtil.getGenerationPriority(pos, playerPos, null, motion));
			}
		}
		if (priorityList.size() <= WorldGenUtil.MAX_WAITING_SEED_TASKS_WHILE_MOVING)
		{
			return;
		}
		
		Collections.sort(priorityList);
		int maxPriority = priorityList.get(WorldGenUtil.MAX_WAITING_SEED_TASKS_WHILE_MOVING - 1);
		this.fullDataSourceProvider.removeRetrievalRequestIf((long pos) ->
		{
			Integer priority = waitingPriorityByPos.get(pos);
			return priority != null && priority > maxPriority;
		});
	}
	private static final long MS_BETWEEN_OUTDATED_TASK_CHECKS = 500L;
	
	private static final long MS_BETWEEN_MISSING_POS_COUNTS = 200L;
	/** only used by the queue thread */
	private long lastMissingPosCountMs = 0;
	
	private void startQueuedRetrievalTasks(DhBlockPos2D playerPos)
	{
		// sort the nodes from nearest to farthest
		this.sortedMissingPosList.clear();
		this.sortedMissingPosList.addAll(this.missingGenerationPosSet);
		boolean nearestFirst = this.fullDataSourceProvider.retrieveNearestFirst();
		DhVec3f lookVector = nearestFirst ? WorldGenUtil.getLookVectorOrNull() : null;
		PlayerMotion motion = PlayerMotion.getCurrent();
		// This happens many times per second with thousands of positions. 
		// The priority can also change during the sort, so it's only calculated once:
		// it's in the upper half of each number, the index is in the lower half.
		long[] sortedIndexes = new long[this.sortedMissingPosList.size()];
		for (int i = 0; i < sortedIndexes.length; i++)
		{
			long pos = this.sortedMissingPosList.getLong(i);
			int priority = nearestFirst
				? WorldGenUtil.getGenerationPriority(pos, playerPos, lookVector, motion)
				: DhSectionPos.getManhattanBlockDistance(pos, playerPos);
			sortedIndexes[i] = ((long) priority << Integer.SIZE) | i;
		}
		Arrays.sort(sortedIndexes);
		for (int i = 0; i < sortedIndexes.length; i++)
		{
			sortedIndexes[i] = this.sortedMissingPosList.getLong((int) sortedIndexes[i]);
		}
		this.sortedMissingPosList.clear();
		this.sortedMissingPosList.addElements(0, sortedIndexes);
		
		
		
		//==================================//
		// add retrieval tasks to the queue //
		//==================================//
		
		for (int i = 0; i < this.sortedMissingPosList.size(); i++)
		{
			if (!this.fullDataSourceProvider.canQueueRetrievalNow())
			{
				break;
			}
			
			long missingPos = this.sortedMissingPosList.getLong(i);
			
			// is this position within acceptable generator range?
			if (!this.fullDataSourceProvider.isRetrievalAllowed(missingPos))
			{
				continue;
			}
			
			CompletableFuture<DataSourceRetrievalResult> genFuture = this.fullDataSourceProvider.queuePositionForRetrieval(missingPos);
			boolean positionQueued = (genFuture != null && !genFuture.isCompletedExceptionally());
			if (positionQueued)
			{
				this.queuedGenerationPosSet.add(missingPos);
				this.missingGenerationPosSet.remove(missingPos);
				
				genFuture.exceptionally((Throwable throwable) ->
				{
					// gen task failed,
					// requeue so we can try again in the future
					
					this.queuedGenerationPosSet.remove(missingPos);
					this.missingGenerationPosSet.add(missingPos);
					return null;
				});
				genFuture.thenAccept((DataSourceRetrievalResult result) ->
				{
					// task finished
					this.queuedGenerationPosSet.remove(missingPos);
					
					if (result.state == ERetrievalResultState.REQUIRES_SPLITTING)
					{
						DhSectionPos.forEachChild(missingPos, (long childPos) ->
						{
							this.tryQueuePosForRetrieval(childPos);
						});
					}
				});
			}
		}
		
		
		
		//==========================//
		// calc task count estimate //
		//==========================//
		
		// going through all positions is slow and nothing here has to be exact
		long nowMs = System.currentTimeMillis();
		if (nearestFirst && !this.sortedMissingPosList.isEmpty())
		{
			if (nowMs - this.lastMissingPosCountMs < MS_BETWEEN_MISSING_POS_COUNTS)
			{
				return;
			}
			this.lastMissingPosCountMs = nowMs;
		}
		
		// calculate an estimate for the max number of chunks for the queue
		long totalWorldGenChunkCount = 0;
		
		if (!this.sortedMissingPosList.isEmpty())
		{
			// count the missing LODs
			boolean highDetailRequestPresent = true;
			boolean lowDetailRequestPresent = false;
			int closestLowDetailDistance = Integer.MAX_VALUE;
			for (int i = 0; i < this.sortedMissingPosList.size(); i++)
			{
				long missingPos = this.sortedMissingPosList.getLong(i);
				
				// positions the user doesn't want will never be generated, don't wait for them
				if (nearestFirst
					&& !this.fullDataSourceProvider.isRetrievalAllowed(missingPos))
				{
					continue;
				}
				
				// chunk count
				long sectionWidthInChunks = DhSectionPos.getChunkWidth(missingPos);
				totalWorldGenChunkCount += (sectionWidthInChunks * sectionWidthInChunks);
				
				// don't let any regeneration happen until
				// all low-detail LODs have finished generating
				if (DhSectionPos.getDetailLevel(missingPos) == DhSectionPos.SECTION_BLOCK_DETAIL_LEVEL)
				{
					highDetailRequestPresent = false;
				}
				else
				{
					lowDetailRequestPresent = true;
					closestLowDetailDistance = Math.min(closestLowDetailDistance, WorldGenUtil.getNearestFirstPriority(missingPos, playerPos, null));
				}
			}
			
			// also check what's currently being generated
			for (long queuedPos : this.queuedGenerationPosSet)
			{
				if (DhSectionPos.getDetailLevel(queuedPos) != DhSectionPos.SECTION_BLOCK_DETAIL_LEVEL)
				{
					closestLowDetailDistance = Math.min(closestLowDetailDistance, WorldGenUtil.getNearestFirstPriority(queuedPos, playerPos, null));
				}
			}
			
			// once the area around the player is filled, its detail is as important as the rest of the horizon
			WorldGenUtil.seedNearbyFilled = closestLowDetailDistance > WorldGenUtil.SEED_NEARBY_FILLED_BLOCK_DISTANCE;
			
			this.fullDataSourceProvider.setCanRegenerate(nearestFirst
				? !lowDetailRequestPresent
				: !highDetailRequestPresent);
		}
		else
		{
			// count the LODs that need re-generating
			
			if (WorldGenUtil.regenAllowed(this.fullDataSourceProvider))
			{
				// only query the DB every few seconds
				// to prevent constant DB reads (we only need this as an estimate
				// and it isn't likely to change very often/quickly)
				long timeSinceLastQuery = System.currentTimeMillis() - this.lastRegenTaskCountQueryMs;
				if (timeSinceLastQuery > 10_000L)
				{
					int maxRegenDistanceInBlocks = WorldGenUtil.getMaxRegenDistanceInBlocks();
					totalWorldGenChunkCount = this.fullDataSourceProvider.repo.getRegenChunkCount(playerPos.x, playerPos.z, maxRegenDistanceInBlocks);
					this.cachedRegenTaskCount = totalWorldGenChunkCount;
					
					this.lastRegenTaskCountQueryMs = System.currentTimeMillis();
				}
				else
				{
					totalWorldGenChunkCount = this.cachedRegenTaskCount;
				}
			}
			
			this.fullDataSourceProvider.setCanRegenerate(true);
		}
		
		this.fullDataSourceProvider.setEstimatedRemainingRetrievalChunkCount(totalWorldGenChunkCount);
	}
	
	@Override
	public void onConfigValueSet()
	{
		// the generator plan was changed,
		// clear the queues to make sure we get the
		// correct sized generator tasks
		this.missingGenerationPosSet.clear();
		this.queuedGenerationPosSet.clear();
		
		// don't allow regeneration until the next world gen tick
		// this is done to prevent queuing chunks if there are still
		// lower-detail LODs that need generating
		this.fullDataSourceProvider.setCanRegenerate(false);
		
		
		boolean generatorEnabled = this.fullDataSourceProvider.getGeneratorPlan().generationEnabled;
		if (generatorEnabled)
		{
			// world gen tasks will need to be re-queued
			// since all the render sections will already have been loaded
			this.requeueAllRetrievalTasksRef.set(true);
		}
		else
		{
			this.requeueAllRetrievalTasksRef.set(false);
		}
	}
	
	/** at half the distance sections are always replaced by ones with a higher detail level */
	private static final int SEED_QUEUE_DISTANCE_MULTIPLIER = 3;
	
	/** Does nothing if the missing positions are already queued. */
	private void tryQueuePosForRetrieval(long pos)
	{
		byte worldGenDetail = DhSectionPos.getDetailLevel(pos);
		
		if (this.fullDataSourceProvider.getSeedTerrain() != null)
		{
			// Everything farther away is calculated when it's needed.
			// If the player gets closer the section will be replaced by smaller ones before they are needed.
			long maxDistance = (long) WorldGenUtil.getMaxRegenDistanceInBlocks() * SEED_QUEUE_DISTANCE_MULTIPLIER;
			if (WorldGenUtil.getNearestFirstPriority(pos, this.getCenterBlockPos(), null) > maxDistance)
			{
				return;
			}
			worldGenDetail = DhSectionPos.SECTION_BLOCK_DETAIL_LEVEL;
		}
		// Full detail takes a lot longer to generate, start with rough terrain so there's something to see.
		// It's also applied to the smaller sections, which are then replaced starting next to the player.
		else if (worldGenDetail < WorldGenUtil.SEED_FIRST_SECTION_DETAIL_LEVEL
			&& this.fullDataSourceProvider.retrieveNearestFirst())
		{
			worldGenDetail = WorldGenUtil.SEED_FIRST_SECTION_DETAIL_LEVEL;
			pos = DhSectionPos.convertToDetailLevel(pos, worldGenDetail);
		}
		
		LongArrayList missingPosList = this.fullDataSourceProvider.getPositionsToRetrieve(pos, worldGenDetail);
		if (missingPosList == null)
		{
			return;
		}
		
		for (int i = 0; i < missingPosList.size(); i++)
		{
			long missingPos = missingPosList.getLong(i);
			if (!this.queuedGenerationPosSet.contains(missingPos))
			{
				this.missingGenerationPosSet.add(missingPos);
			}
		}
	}
	
	/**
	 * Prevents DH from
	 * accidentally starting to queue chunks out of order
	 * if the thread pool suddenly become (un)available while we're walking
	 * through the missing positions.
	 */
	private boolean threadPoolCanAcceptWorldGenTasks()
	{
		// don't queue additional world gen requests if the render loader is busy
		PriorityTaskPicker.Executor renderLoadExecutor = ThreadPoolUtil.getRenderLoadingExecutor();
		if (renderLoadExecutor == null
			|| renderLoadExecutor.getQueueSize() + this.waitingRenderLoadCount >= FullDataUpdatePropagatorV2.getMaxPropagateTaskCount() / 2)
		{
			return false;
		}
		
		// don't queue additional world gen requests if the file handler is busy
		PriorityTaskPicker.Executor fileHandlerExecutor = ThreadPoolUtil.getFileHandlerExecutor();
		if (fileHandlerExecutor == null
			|| fileHandlerExecutor.getQueueSize() >= FullDataUpdatePropagatorV2.getMaxPropagateTaskCount() / 2)
		{
			return false;
		}
		
		return true;
	}
	
	//endregion world gen
	
	
	
	//=================//
	// beacon handling //
	//=================//
	//region beacon handling
	
	/** gets the active beacon list and stops/starts beacon rendering as necessary */
	private void tryRefreshRenderingBeaconsAsync(DhBlockPos2D playerPos)
	{
		// do nothing if beacon rendering or repos are unavailable
		if (this.beaconBeamRepo == null
			|| this.beaconRenderHandler == null)
		{
			return;
		}
		
		AbstractExecutorService executor = ThreadPoolUtil.getFileHandlerExecutor();
		if (executor == null)
		{
			// shouldn't normally happen, but just in case
			return;
		}
		
		if (!this.beaconUpdateFuture.isDone())
		{
			return;
		}
		CompletableFuture<Void> future = new CompletableFuture<>();
		this.beaconUpdateFuture = future;
		
		try
		{
			executor.execute(() ->
			{
				this.refreshRenderingBeacons(playerPos);
				
				try { Thread.sleep(2_000); } catch (InterruptedException ignore) { }
				future.complete(null);
			});
		}
		catch (RejectedExecutionException e)
		{
			// the thread pool was probably shut down because it's size is being changed, just wait a sec and it should be back
			future.completeExceptionally(e);
		}
	}
	private void refreshRenderingBeacons(DhBlockPos2D playerPos)
	{
		if (this.beaconBeamRepo == null
			|| this.beaconRenderHandler == null)
		{
			return;
		}
		
		try
		{
			// Synchronized to prevent two threads for accessing the array at once
			synchronized (this.beaconList)
			{
				// get beacons //
				
				int blockDistanceRadius = (this.blockRenderDistanceDiameter / 2);
				int minBlockPosX = playerPos.x - blockDistanceRadius;
				int minBlockPosZ = playerPos.z - blockDistanceRadius;
				int maxBlockPosX = playerPos.x + blockDistanceRadius;
				int maxBlockPosZ = playerPos.z + blockDistanceRadius;
				
				ArrayList<BeaconBeamDTO> dbBeacons = this.beaconBeamRepo.getAllBeamsInBlockPosRange(
					minBlockPosX, maxBlockPosX,
					minBlockPosZ, maxBlockPosZ
				);
				
				
				// convert DB beacons //
				
				ArrayList<BeaconRenderHandler.BeaconBeamWithWidth> newBeaconList = new ArrayList<>(this.beaconList.size());
				for (BeaconBeamDTO beaconBeam : dbBeacons)
				{
					byte beaconDetailLevel = this.calcExpectedDetailLevel(playerPos, beaconBeam.blockPos.getX(), beaconBeam.blockPos.getZ());
					newBeaconList.add(new BeaconRenderHandler.BeaconBeamWithWidth(beaconBeam, beaconDetailLevel));
				}
				
				
				boolean replaceBeacons = false;
				if (this.beaconList.size() != newBeaconList.size())
				{
					// lists are different sizes
					replaceBeacons = true;
				}
				else
				{
					// sort the beacons so they can be compared
					this.beaconList.sort(BeaconRenderHandler.NegativeInfiniteBlockPosComparator.INSTANCE);
					newBeaconList.sort(BeaconRenderHandler.NegativeInfiniteBlockPosComparator.INSTANCE);
					
					for (int i = 0; i < this.beaconList.size(); i++)
					{
						BeaconRenderHandler.BeaconBeamWithWidth oldBeam = this.beaconList.get(i);
						BeaconRenderHandler.BeaconBeamWithWidth newBeam = newBeaconList.get(i);
						if (!oldBeam.equals(newBeam))
						{
							replaceBeacons = true;
							break;
						}
					}
				}
				
				
				// only replace the beacons if something changed
				// this is done to prevent constantly re-uploading the render data
				if (replaceBeacons)
				{
					this.beaconList.clear();
					this.beaconList.addAll(newBeaconList);
					this.beaconRenderHandler.replaceRenderingBeacons(this.beaconList);
				}
			}
		}
		catch (Exception e)
		{
			LOGGER.error("Unexpected issue updating beacons, error: ["+e.getMessage()+"].", e);
		}
	}
	
	//endregion beacon handling
	
	
	
	//====================//
	// detail level logic //
	//====================//
	//region detail level logic
	
	/**
	 * Determines the detail level expected for the given position based on player position.
	 *
	 * @param playerPos player position as a reference for calculating the detail level
	 * @param sectionPos section position
	 * @return detail level of this section pos
	 */
	public byte calcExpectedDetailLevel(DhBlockPos2D playerPos, long sectionPos)
	{
		// the radius (half diagonal) is needed so the zoom cone check doesn't
		// miss sections that only partially overlap the camera's view
		double sectionBlockRadius = DhSectionPos.getBlockWidth(sectionPos) * (Math.sqrt(2.0) / 2.0);
		return this.calcExpectedDetailLevel(playerPos, sectionPos, DhSectionPos.getCenterBlockPosX(sectionPos), DhSectionPos.getCenterBlockPosZ(sectionPos), sectionBlockRadius);
	}
	
	public byte calcExpectedDetailLevel(DhBlockPos2D playerPos, int targetBlockPosX, int targetBlockPosZ)
	{ return this.calcExpectedDetailLevel(playerPos, DhSectionPos.encodeContaining(DhSectionPos.SECTION_BLOCK_DETAIL_LEVEL, new DhBlockPos(targetBlockPosX, 0, targetBlockPosZ)), targetBlockPosX, targetBlockPosZ, 0.0); }
	
	/** @return the section detail level that's needed if the camera isn't zoomed in */
	private byte calcUnzoomedSectionDetailLevel(DhBlockPos2D playerPos, long sectionPos)
	{
		int blockPosX = DhSectionPos.getCenterBlockPosX(sectionPos);
		int blockPosZ = DhSectionPos.getCenterBlockPosZ(sectionPos);
		double blockDistance = this.tickMotion.isMoving
			? this.tickMotion.getUpcomingDistance(playerPos, blockPosX, blockPosZ)
			: playerPos.dist(blockPosX, blockPosZ);
		int detailLevel = Math.min(this.calcDetailLevelFromDistance(blockDistance), this.minRootRenderDetailLevel);
		return (byte) (detailLevel + DhSectionPos.SECTION_MINIMUM_DETAIL_LEVEL);
	}
	
	private byte calcExpectedDetailLevel(DhBlockPos2D playerPos, long targetSectionPos, int targetBlockPosX, int targetBlockPosZ, double targetBlockRadius)
	{
		double blockDistance = playerPos.dist(targetBlockPosX, targetBlockPosZ);
		
		// Don't allow zooming for LODs that will be missing child nodes.
		// Doing so will cause holes/missing LODs.
		boolean allowZooming = DhSectionPos.getDetailLevel(targetSectionPos) < FullDataUpdatePropagatorV2.HIGHEST_DOWNSAMPLE_DETAIL_LEVEL
			|| this.fullDataSourceProvider.getSeedTerrain() != null;
		if (allowZooming)
		{
			// LODs visible through a zoomed in camera appear closer than they actually are,
			// using the magnified distance gives them the detail they'd have if the player walked up to them
			CameraZoom zoom = this.tickZoom;
			if (zoom.magnification > CameraZoom.NOT_ZOOMED_MAGNIFICATION
				&& zoom.coneIntersectsCircle(playerPos.x, playerPos.z, targetBlockPosX, targetBlockPosZ, targetBlockRadius))
			{
				blockDistance /= zoom.magnification;
				
				EDhApiMaxHorizontalResolution maxHorizontalResolution = Config.Client.Advanced.Graphics.Quality.maxHorizontalResolution.get();
				return this.calcDetailLevelFromDistance(blockDistance, maxHorizontalResolution.detailLevel);
			}
			
			// have the detail ready before the player gets there
			PlayerMotion motion = this.tickMotion;
			if (motion.isMoving)
			{
				blockDistance = motion.getUpcomingDistance(playerPos, targetBlockPosX, targetBlockPosZ);
			}
		}
		
		return this.calcDetailLevelFromDistance(blockDistance);
	}
	
	private void updateDetailLevelVariables()
	{
		// Note: these detail levels are all absolute, not section.
		// Section detail levels should be subtracted by "DhSectionPos.SECTION_BLOCK_DETAIL_LEVEL".
		
		this.detailDropOffDistanceUnit = Config.Client.Advanced.Graphics.Quality.horizontalQuality.get().distanceUnitInBlocks * LodUtil.CHUNK_WIDTH;
		this.detailDropOffLogBase = Math.log(Config.Client.Advanced.Graphics.Quality.horizontalQuality.get().quadraticBase);
		
		this.maxLeafRenderDetailLevel = Config.Client.Advanced.Graphics.Quality.maxHorizontalResolution.get().detailLevel;
		
		// The minimum detail level is done to prevent single corner sections rendering 1 detail level lower than the others.
		// If not done corners may not be flush with the other LODs, which looks bad.
		byte minSectionDetailLevel = this.calcDetailLevelFromDistance(this.blockRenderDistanceDiameter); // get the minimum allowed detail level
		minSectionDetailLevel -= 1; // -1 so corners can't render lower than their adjacent neighbors. space
		minSectionDetailLevel = (byte) Math.min(minSectionDetailLevel, this.treeRootDetailLevel); // don't allow rendering lower detail sections than what the tree contains
		int maxProvidedDetailLevel = (this.fullDataSourceProvider.getSeedTerrain() != null)
			? SeedMeshBuilder.MAX_DATA_DETAIL_LEVEL
			: FullDataSourceProviderV2.ROOT_SECTION_DETAIL_LEVEL - DhSectionPos.SECTION_BLOCK_DETAIL_LEVEL;
		minSectionDetailLevel = (byte) Math.min(
			minSectionDetailLevel, 
			maxProvidedDetailLevel); // the tree can only provide LODs as low as the provider has
		this.minRootRenderDetailLevel = (byte) Math.max(minSectionDetailLevel, this.maxLeafRenderDetailLevel); // respect the user's selected max resolution if it is lower detail (IE they want 2x2 block, but minSectionDetailLevel is specifically for 1x1 block render resolution)
	}
	
	private byte calcDetailLevelFromDistance(double blockDistance)
	{ return this.calcDetailLevelFromDistance(blockDistance, this.maxLeafRenderDetailLevel); }
	private byte calcDetailLevelFromDistance(double blockDistance, byte maxDetailLevel)
	{
		int detailLevel = (int) (Math.log(blockDistance / this.detailDropOffDistanceUnit) / this.detailDropOffLogBase);
		return (byte) MathUtil.clamp(maxDetailLevel, detailLevel, FullDataSourceProviderV2.ROOT_SECTION_DETAIL_LEVEL);
	}
	
	//endregion detail level logic
	
	
	
	//==========================//
	// external render requests //
	//==========================//
	//region external render requests
	
	/**
	 * Re-creates the color, render data.
	 * This method should be called after resource packs are changed or LOD settings are modified.
	 */
	public void clearRenderDataCache(boolean clearExistingData)
	{
		try
		{
			this.treeTickLock.lock();
			
			// update each node in the tree
			Iterator<QuadNode<LodRenderSection>> nodeIterator = this.nodeIterator();
			while (nodeIterator.hasNext())
			{
				QuadNode<LodRenderSection> quadNode = nodeIterator.next();
				if (quadNode.value != null)
				{
					if (clearExistingData)
					{
						// delete the old node so it's hard reloaded
						quadNode.value.close();
						quadNode.value = null;
					}
					else
					{
						// mark the node for re-loading
						quadNode.value.renderDataDirty = true;
					}
				}
			}
			
			this.recentSections.clear();
			
			LOGGER.info("Render data cleared, please wait a moment for everything to reload...");
		}
		catch (Exception e)
		{
			LOGGER.error("Unexpected error when clearing LodQuadTree render cache: " + e.getMessage(), e);
		}
		finally
		{
			this.treeTickLock.unlock();
		}
	}
	
	/**
	 * Can be called whenever a render section's data needs to be refreshed. <br>
	 * This should be called whenever a world generation task is completed or if the connected server has new data to show.
	 */
	public void queuePosToReload(long pos)
	{		
		// queue reloads //
		
		// only queue each section for reloading
		// after the cache has been cleared,
		// this is done to prevent accidentally using old cached data
		
		if (DhSectionPos.getDetailLevel(pos) == DhSectionPos.SECTION_BLOCK_DETAIL_LEVEL)
		{
			this.sectionsToReload.add(pos);
			// also uses the newest version of the adjacent sections
			this.delayedReloadTimeByPos.remove(pos);
		}
		else
		{
			this.delayedReloadTimeByPos.merge(pos, System.currentTimeMillis() + DISTANT_RELOAD_DELAY_IN_MS, Math::min);
		}
		
		// the adjacent locations also need to be updated to make sure lighting
		// and water updates correctly, otherwise oceans may have walls
		// and lights may not show up over LOD borders
		for (EDhDirection direction : EDhDirection.CARDINAL_COMPASS)
		{
			this.queueAdjacentPosToReload(DhSectionPos.getAdjacentPos(pos, direction));
		}
		
		// fluid diagonals are only used at the block detail level
		if (DhSectionPos.getDetailLevel(pos) == DhSectionPos.SECTION_BLOCK_DETAIL_LEVEL)
		{
			// diagonal sections use this section's corner for their fluid surfaces
			long northPos = DhSectionPos.getAdjacentPos(pos, EDhDirection.NORTH);
			long southPos = DhSectionPos.getAdjacentPos(pos, EDhDirection.SOUTH);
			this.queueAdjacentPosToReload(DhSectionPos.getAdjacentPos(northPos, EDhDirection.WEST));
			this.queueAdjacentPosToReload(DhSectionPos.getAdjacentPos(northPos, EDhDirection.EAST));
			this.queueAdjacentPosToReload(DhSectionPos.getAdjacentPos(southPos, EDhDirection.WEST));
			this.queueAdjacentPosToReload(DhSectionPos.getAdjacentPos(southPos, EDhDirection.EAST));
		}
	}
	/** Buildings that were calculated from the seed don't change the sections next to them. */
	public void queueBuildingsToReload(long pos) { this.sectionsToReload.add(pos); }
	/** 
	 * Only the edge of an adjacent section changes, so that isn't urgent. <br>
	 * When a large area is generated all sections would be created again up to 8 times without waiting.
	 */
	private void queueAdjacentPosToReload(long pos)
	{ this.delayedReloadTimeByPos.putIfAbsent(pos, System.currentTimeMillis() + ADJACENT_RELOAD_DELAY_IN_MS); }
	
	//endregion external render requests
	
	
	
	//===========//
	// debugging //
	//===========//
	//region debugging
	
	@Override
	public void debugRender(IDhApiDebugWireframeRenderer renderer)
	{
		this.populateListWithEnabledRenderSections(this.debugNodeList);
		
		for (int i = 0; i < this.debugNodeList.size(); i++)
		{
			LodRenderSection renderSection = this.debugNodeList.get(i);
			
			Color color = Color.BLACK;
			if (renderSection.gpuUploadInProgress())
			{
				color = Color.ORANGE;
			}
			else if (!renderSection.canRender())
			{
				// uploaded but the buffer is missing
				color = Color.PINK;
			}
			else if (renderSection.renderBufferContainer.hasNonNullVbos())
			{
				if (renderSection.renderBufferContainer.vboBufferCount() != 0)
				{
					color = Color.GREEN;
				}
				else
				{
					// This section is probably rendering an empty chunk
					color = Color.RED;
				}
			}
			
			
			int levelMinY = this.level.getLevelWrapper().getMinHeight();
			int levelMaxY = this.level.getLevelWrapper().getMaxHeight();
			// show the wireframe a bit lower than world max height,
			// since most worlds don't render all the way up to the max height
			int levelHeightRange = (levelMaxY - levelMinY);
			int maxY = levelMaxY - (levelHeightRange / 2);
			
			renderer.renderBox(new DebugWireframeHandler.Box(renderSection.pos, levelMinY, maxY, 0.05f, color));
		}
	}
	
	//endregion debugging
	
	
	
	//==============//
	// base methods //
	//==============//
	//region base methods
	
	@Override
	public void close()
	{
		//LOGGER.info("Shutting down LodQuadTree...");
		this.closed = true;
		
		DEBUG_RENDERER.unregister(this, Config.Client.Advanced.Debugging.DebugWireframe.showQuadTreeRenderStatus);
		Config.Common.WorldGenerator.generatorPlan.removeListener(this);
		
		this.fullDataRetrievalQueueThread.shutdownNow();
		this.earlyTickThread.shutdown();
		
		
		ThreadPoolExecutor mainCleanupExecutor = ThreadPoolUtil.getCleanupExecutor();
		// closing every node may take a few moments
		// so this is run on a separate thread to prevent lagging the render thread
		mainCleanupExecutor.execute(() -> 
		{
			this.treeTickLock.lock();
			try
			{
				// walk through each node
				Iterator<QuadNode<LodRenderSection>> nodeIterator = this.nodeIterator();
				while (nodeIterator.hasNext())
				{
					QuadNode<LodRenderSection> quadNode = nodeIterator.next();
					LodRenderSection renderSection = quadNode.value;
					if (renderSection != null)
					{
						renderSection.close();
						quadNode.value = null;
					}
				}
				this.recentSections.clear();
			}
			finally
			{
				this.treeTickLock.unlock();
			}
		});
		
		
		//LOGGER.info("Finished shutting down LodQuadTree");
	}
	
	//endregion base methods
	
	
	
}
