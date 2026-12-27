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

package com.seibel.distanthorizons.core.multiplayer.shared;

import com.seibel.distanthorizons.core.config.Config;
import com.seibel.distanthorizons.core.dataObjects.fullData.sources.FullDataSourceV2;
import com.seibel.distanthorizons.core.file.fullDatafile.IDataSourceUpdateListenerFunc;
import com.seibel.distanthorizons.core.file.fullDatafile.V2.FullDataSourceProviderV2;
import com.seibel.distanthorizons.core.logging.DhLogger;
import com.seibel.distanthorizons.core.logging.DhLoggerBuilder;
import com.seibel.distanthorizons.core.multiplayer.shared.SharedSectionCodec.DecodedSection;
import com.seibel.distanthorizons.core.multiplayer.shared.SharedSectionCodec.EncodedSection;
import com.seibel.distanthorizons.core.multiplayer.shared.SharedSectionCodec.Summary;
import com.seibel.distanthorizons.core.multiplayer.shared.SharedSectionStates.State;
import com.seibel.distanthorizons.core.multiplayer.shared.SharedTerrainClient.ServerInfo;
import com.seibel.distanthorizons.core.pos.DhChunkPos;
import com.seibel.distanthorizons.core.pos.DhSectionPos;
import com.seibel.distanthorizons.core.pos.blockPos.DhBlockPos2D;
import com.seibel.distanthorizons.core.util.WorldGenUtil;
import com.seibel.distanthorizons.core.wrapperInterfaces.world.ILevelWrapper;
import it.unimi.dsi.fastutil.bytes.ByteArrayList;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import org.jetbrains.annotations.Nullable;

import java.io.DataInputStream;
import java.io.File;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Keeps one level's terrain the same as the terrain stored on the server: <br>
 * - downloads what other players explored or generated, nearest first <br>
 * - uploads what this player explored or generated <br>
 * - makes sure two players don't generate the same section <br><br>
 * 
 * Two players can change the same section at the same time. An upload is only accepted if it's based on 
 * the newest revision, otherwise that one has to be downloaded and merged first. So nothing gets lost
 * and the server never has to know what's inside a section. <br><br>
 * 
 * Unless noted otherwise everything runs on {@link SharedTerrainClient}'s thread.
 */
public class SharedTerrainLevel
{
	private static final DhLogger LOGGER = new DhLoggerBuilder().build();
	
	private static final String FILE_NAME = "DistantHorizons-shared.bin";
	
	private static final int SECTION_WIDTH = 64;
	private static final int REGION_WIDTH = SharedTerrainProtocol.REGION_WIDTH;
	private static final int ALL_CHUNKS = 0xFFFF;
	
	private static final long UPDATE_INTERVAL_IN_MS = 500;
	private static final long ANSWER_TIMEOUT_IN_MS = 30_000;
	private static final long SAVE_INTERVAL_IN_MS = 60_000;
	
	private static final int MAX_DOWNLOADS = 48;
	private static final int MAX_DOWNLOAD_ATTEMPTS = 3;
	/** don't download faster than the terrain can be saved */
	private static final int MAX_WAITING_SAVES = 16;
	private static final long DOWNLOAD_LIST_INTERVAL_IN_MS = 3_000;
	
	/** chunks usually change more than once, for example while they're being loaded or when a player builds something */
	private static final int MIN_UPLOAD_DELAY_IN_MS = 15_000;
	/** players that are at the same place shouldn't all upload it at the same time */
	private static final int RANDOM_UPLOAD_DELAY_IN_MS = 10_000;
	private static final long MIN_TIME_BETWEEN_UPLOADS_IN_MS = 60_000;
	private static final long UPLOAD_PAUSE_IN_MS = TimeUnit.MINUTES.toMillis(10);
	private static final int MAX_UPLOAD_CHECKS_PER_UPDATE = 20;
	
	private static final int MAX_OPEN_CLAIMS = 24;
	private static final long CLAIM_TIME_IN_MS = 60_000;
	private static final long CLAIM_RETRY_TIME_IN_MS = 15_000;
	
	/** detailed terrain is needed slightly farther away than it's generated */
	private static final int EXTRA_GENERATED_DISTANCE_IN_BLOCKS = 128;
	
	
	private static class RemoteSection
	{
		final int revision;
		final byte flags;
		
		RemoteSection(int revision, byte flags)
		{
			this.revision = revision;
			this.flags = flags;
		}
	}
	
	private static class Download
	{
		long lastActivityMs = System.currentTimeMillis();
		int revision = 0;
		byte[][] parts = null;
		int receivedParts = 0;
		int receivedBytes = 0;
	}
	
	private static class Upload
	{
		final int id;
		final long pos;
		final byte flags;
		final Summary summary;
		final int changeCount;
		final long startMs = System.currentTimeMillis();
		
		Upload(int id, long pos, byte flags, Summary summary, int changeCount)
		{
			this.id = id;
			this.pos = pos;
			this.flags = flags;
			this.summary = summary;
			this.changeCount = changeCount;
		}
	}
	
	private enum EClaimState { NEW, REQUESTED, GRANTED, DENIED }
	private static class Claim
	{
		volatile EClaimState state = EClaimState.NEW;
		volatile long changeMs = System.currentTimeMillis();
		
		void set(EClaimState state)
		{
			this.state = state;
			this.changeMs = System.currentTimeMillis();
		}
	}
	
	
	
	private final SharedTerrainClient client;
	private final ILevelWrapper levelWrapper;
	private final FullDataSourceProviderV2 provider;
	private final String dimensionName;
	private final File file;
	private final long createdMs = System.currentTimeMillis();
	
	/** null until the server answered */
	@Nullable
	private volatile SharedSectionStates states = null;
	/** everything the server has */
	private final ConcurrentHashMap<Long, RemoteSection> remoteSectionByPos = new ConcurrentHashMap<>();
	/** when each region was requested, {@link SharedTerrainLevel#REGION_RECEIVED} if the server already answered */
	private final ConcurrentHashMap<Long, Long> requestTimeByRegion = new ConcurrentHashMap<>();
	private static final long REGION_RECEIVED = Long.MAX_VALUE;
	
	private final ArrayDeque<Long> downloadList = new ArrayDeque<>();
	private boolean downloadListOutdated = true;
	private long lastDownloadListMs = 0;
	private final Map<Long, Download> downloadByPos = new HashMap<>();
	private final Map<Long, Integer> failedDownloadsByPos = new ConcurrentHashMap<>();
	private final AtomicInteger waitingSaves = new AtomicInteger();
	/** changes to these come from the server, so they don't have to be uploaded */
	private final Set<Long> mergingPositions = Collections.newSetFromMap(new ConcurrentHashMap<>());
	
	@Nullable
	private Upload upload = null;
	private int nextUploadId = 1;
	private long uploadsPausedUntilMs = 0;
	
	private final ConcurrentHashMap<Long, Claim> claimByPos = new ConcurrentHashMap<>();
	
	private final IDataSourceUpdateListenerFunc<FullDataSourceV2> updateListener = this::onDataSourceUpdated;
	private final AtomicBoolean updateQueued = new AtomicBoolean();
	private volatile long lastUpdateMs = 0;
	private long lastSaveMs = System.currentTimeMillis();
	private volatile DhBlockPos2D playerPos = DhBlockPos2D.ZERO;
	private volatile boolean closed = false;
	
	// just for the F3 screen //
	private volatile int receivedCount = 0;
	private volatile int sentCount = 0;
	private volatile int generatedCount = 0;
	private volatile int remainingDownloads = 0;
	
	
	
	//=============//
	// constructor //
	//=============//
	
	public SharedTerrainLevel(SharedTerrainClient client, ILevelWrapper levelWrapper, FullDataSourceProviderV2 provider, File saveFolder)
	{
		this.client = client;
		this.levelWrapper = levelWrapper;
		this.provider = provider;
		this.dimensionName = levelWrapper.getDimensionName();
		this.file = new File(saveFolder, FILE_NAME);
		
		this.provider.addDataSourceUpdateListener(this.updateListener);
		this.client.addLevel(this.dimensionName, this);
	}
	
	
	
	//==============//
	// local events //
	//==============//
	//region
	
	/** Called for every chunk the game's server sent. Can be called from any thread. */
	public void onChunkUpdated(DhChunkPos chunkPos)
	{
		SharedSectionStates states = this.states;
		if (states == null)
		{
			return;
		}
		
		long pos = DhSectionPos.encodeContaining(DhSectionPos.SECTION_BLOCK_DETAIL_LEVEL, chunkPos);
		int chunkBit = SharedSectionCodec.getChunkBit(Math.floorMod(chunkPos.getX(), 4) * 16, Math.floorMod(chunkPos.getZ(), 4) * 16);
		State state = states.getOrCreate(pos);
		synchronized (state)
		{
			state.changedChunks |= chunkBit;
			onChanged(state);
		}
		states.markChanged();
	}
	
	/** called after anything was saved, also if it was generated or downloaded */
	private void onDataSourceUpdated(FullDataSourceV2 dataSource)
	{
		long pos = dataSource.getPos();
		SharedSectionStates states = this.states;
		if (states == null
			|| DhSectionPos.getDetailLevel(pos) != DhSectionPos.SECTION_BLOCK_DETAIL_LEVEL
			|| this.mergingPositions.contains(pos))
		{
			return;
		}
		
		int finishedChunks = SharedSectionCodec.getChunks(dataSource.columnGenerationSteps, false);
		if (finishedChunks == 0)
		{
			return;
		}
		int exploredChunks = SharedSectionCodec.getChunks(dataSource.columnGenerationSteps, true);
		
		State state = states.getOrCreate(pos);
		synchronized (state)
		{
			if (state.changedChunks != 0
				|| hasMoreChunks(state, finishedChunks, exploredChunks))
			{
				onChanged(state);
				if (finishedChunks == ALL_CHUNKS && state.changedChunks == 0)
				{
					// completely generated, this won't change again
					state.nextUploadMs = 0;
				}
				states.markChanged();
			}
		}
		
		if (finishedChunks == ALL_CHUNKS)
		{
			Claim claim = this.claimByPos.remove(pos);
			if (claim != null && claim.state == EClaimState.GRANTED)
			{
				this.generatedCount++;
			}
		}
	}
	
	private static void onChanged(State state)
	{
		state.changeCount++;
		state.uploadCheckNeeded = true;
		state.nextUploadMs = Math.max(state.nextUploadMs, 
			System.currentTimeMillis() + MIN_UPLOAD_DELAY_IN_MS + ThreadLocalRandom.current().nextInt(RANDOM_UPLOAD_DELAY_IN_MS));
	}
	/** @return true if something is finished here that the server doesn't have */
	private static boolean hasMoreChunks(State state, int finishedChunks, int exploredChunks)
	{
		return (finishedChunks & ~state.finishedChunks) != 0
			|| (exploredChunks & ~state.exploredChunks) != 0;
	}
	
	//endregion
	
	
	
	//============//
	// generation //
	//============//
	//region
	
	/** 
	 * Can be called from any thread.
	 * 
	 * @return false if the section will be downloaded, somebody else is already generating it, 
	 * 			or if the server has to be asked first. This should be called again later then.
	 */
	public boolean mayGenerate(long pos)
	{
		ServerInfo serverInfo = this.client.getServerInfo();
		if (serverInfo == null
			// large sections are only rough terrain
			|| DhSectionPos.getDetailLevel(pos) != DhSectionPos.SECTION_BLOCK_DETAIL_LEVEL)
		{
			return true;
		}
		
		SharedSectionStates states = this.states;
		if (states == null
			|| !this.isRegionKnown(pos))
		{
			return System.currentTimeMillis() - this.createdMs > ANSWER_TIMEOUT_IN_MS;
		}
		
		RemoteSection remoteSection = this.remoteSectionByPos.get(pos);
		State state = states.get(pos);
		if (remoteSection != null)
		{
			if (state == null || state.revision != remoteSection.revision)
			{
				return this.failedDownloadsByPos.getOrDefault(pos, 0) >= MAX_DOWNLOAD_ATTEMPTS;
			}
			if (state.finishedChunks == ALL_CHUNKS)
			{
				return false;
			}
		}
		if (!serverInfo.uploadAllowed)
		{
			// the others wouldn't get anything
			return true;
		}
		
		
		Claim claim = this.claimByPos.get(pos);
		if (claim != null)
		{
			long timeInMs = System.currentTimeMillis() - claim.changeMs;
			switch (claim.state)
			{
				case NEW:
					return false;
				case REQUESTED:
					return timeInMs > ANSWER_TIMEOUT_IN_MS;
				case GRANTED:
					if (timeInMs > CLAIM_TIME_IN_MS)
					{
						claim.set(EClaimState.NEW);
						return false;
					}
					return true;
				case DENIED:
					if (timeInMs > CLAIM_RETRY_TIME_IN_MS)
					{
						claim.set(EClaimState.NEW);
					}
					return false;
			}
		}
		
		int openClaims = 0;
		for (Claim otherClaim : this.claimByPos.values())
		{
			openClaims += (otherClaim.state != EClaimState.DENIED) ? 1 : 0;
		}
		if (openClaims < MAX_OPEN_CLAIMS)
		{
			this.claimByPos.putIfAbsent(pos, new Claim());
		}
		return false;
	}
	
	private void sendClaims()
	{
		ArrayList<Long> newClaims = new ArrayList<>();
		for (Map.Entry<Long, Claim> entry : this.claimByPos.entrySet())
		{
			if (entry.getValue().state == EClaimState.NEW
				&& newClaims.size() < SharedTerrainProtocol.MAX_POSITIONS)
			{
				entry.getValue().set(EClaimState.REQUESTED);
				newClaims.add(entry.getKey());
			}
		}
		if (!newClaims.isEmpty())
		{
			this.sendPositions(SharedTerrainProtocol.CLAIM, newClaims);
		}
	}
	
	//endregion
	
	
	
	//==========//
	// updating //
	//==========//
	//region
	
	/** called multiple times per second if the player is in this level */
	public void tick(DhBlockPos2D playerPos)
	{
		this.playerPos = playerPos;
		
		long now = System.currentTimeMillis();
		if (this.client.getServerInfo() == null
			|| this.closed
			|| now - this.lastUpdateMs < UPDATE_INTERVAL_IN_MS
			|| !this.updateQueued.compareAndSet(false, true))
		{
			return;
		}
		
		if (this.lastUpdateMs != 0 && now - this.lastUpdateMs > ANSWER_TIMEOUT_IN_MS)
		{
			// the server only sends changes for levels the player is in, something may have been missed
			this.requestTimeByRegion.clear();
		}
		this.lastUpdateMs = now;
		this.client.execute(() ->
		{
			this.updateQueued.set(false);
			this.update();
		});
	}
	
	private void update()
	{
		ServerInfo serverInfo = this.client.getServerInfo();
		if (serverInfo == null || this.closed)
		{
			return;
		}
		if (this.states == null)
		{
			this.loadStates(serverInfo);
		}
		
		this.requestRegions();
		this.sendClaims();
		this.requestSections();
		this.uploadNextSection();
		
		
		long now = System.currentTimeMillis();
		this.claimByPos.values().removeIf(claim -> now - claim.changeMs > CLAIM_TIME_IN_MS * 2);
		if (now - this.lastSaveMs > SAVE_INTERVAL_IN_MS)
		{
			this.lastSaveMs = now;
			this.states.saveIfChanged();
		}
	}
	
	private void loadStates(ServerInfo serverInfo)
	{
		SharedSectionStates newStates = new SharedSectionStates(this.file, serverInfo.storeId);
		if (serverInfo.uploadAllowed)
		{
			// terrain from before the server supported this may be useful as well
			LongArrayList positions = this.provider.repo.getAllPositions();
			for (int i = 0; i < positions.size(); i++)
			{
				long pos = positions.getLong(i);
				if (DhSectionPos.getDetailLevel(pos) == DhSectionPos.SECTION_BLOCK_DETAIL_LEVEL
					&& newStates.get(pos) == null)
				{
					newStates.getOrCreate(pos).uploadCheckNeeded = true;
				}
			}
		}
		this.states = newStates;
	}
	
	/** also called if there's nothing to do for a while */
	private int getMaxDistanceInBlocks() { return Config.Client.Advanced.Graphics.Quality.lodChunkRenderDistanceRadius.get() * 16; }
	
	private double getDistanceInBlocks(long pos)
	{
		double x = DhSectionPos.getX(pos) * (double) SECTION_WIDTH + SECTION_WIDTH / 2.0 - this.playerPos.x;
		double z = DhSectionPos.getZ(pos) * (double) SECTION_WIDTH + SECTION_WIDTH / 2.0 - this.playerPos.z;
		return Math.sqrt(x * x + z * z);
	}
	
	//endregion
	
	
	
	//=========//
	// regions //
	//=========//
	//region
	
	private static long getRegion(int x, int z) { return ((long) x << 32) | (z & 0xFFFFFFFFL); }
	private static long getRegion(long sectionPos) { return getRegion(Math.floorDiv(DhSectionPos.getX(sectionPos), REGION_WIDTH), Math.floorDiv(DhSectionPos.getZ(sectionPos), REGION_WIDTH)); }
	private boolean isRegionKnown(long sectionPos) { return this.requestTimeByRegion.getOrDefault(getRegion(sectionPos), 0L) == REGION_RECEIVED; }
	
	/** asks which sections the server has, nearest first */
	private void requestRegions()
	{
		int regionWidthInBlocks = REGION_WIDTH * SECTION_WIDTH;
		int maxDistance = this.getMaxDistanceInBlocks();
		DhBlockPos2D center = this.playerPos;
		int minX = Math.floorDiv(center.x - maxDistance, regionWidthInBlocks);
		int maxX = Math.floorDiv(center.x + maxDistance, regionWidthInBlocks);
		int minZ = Math.floorDiv(center.z - maxDistance, regionWidthInBlocks);
		int maxZ = Math.floorDiv(center.z + maxDistance, regionWidthInBlocks);
		
		long now = System.currentTimeMillis();
		ArrayList<Long> missingRegions = new ArrayList<>();
		HashMap<Long, Double> distanceByRegion = new HashMap<>();
		for (int x = minX; x <= maxX; x++)
		{
			for (int z = minZ; z <= maxZ; z++)
			{
				long region = getRegion(x, z);
				long requestTime = this.requestTimeByRegion.getOrDefault(region, 0L);
				if (requestTime != REGION_RECEIVED && now - requestTime > ANSWER_TIMEOUT_IN_MS)
				{
					double xDistance = (x + 0.5) * regionWidthInBlocks - center.x;
					double zDistance = (z + 0.5) * regionWidthInBlocks - center.z;
					missingRegions.add(region);
					distanceByRegion.put(region, xDistance * xDistance + zDistance * zDistance);
				}
			}
		}
		if (missingRegions.isEmpty())
		{
			return;
		}
		
		missingRegions.sort((a, b) -> Double.compare(distanceByRegion.get(a), distanceByRegion.get(b)));
		List<Long> requestedRegions = missingRegions.subList(0, Math.min(missingRegions.size(), SharedTerrainProtocol.MAX_POSITIONS));
		this.client.send(SharedTerrainProtocol.write(SharedTerrainProtocol.GET_INDEX, out ->
		{
			out.writeUTF(this.dimensionName);
			out.writeByte(requestedRegions.size());
			for (long region : requestedRegions)
			{
				out.writeInt((int) (region >> 32));
				out.writeInt((int) region);
				this.requestTimeByRegion.put(region, now);
			}
		}));
	}
	
	private void onIndex(DataInputStream in) throws IOException
	{
		int regionX = in.readInt();
		int regionZ = in.readInt();
		int count = in.readUnsignedShort();
		for (int i = 0; i < count; i++)
		{
			int index = in.readUnsignedShort() % (REGION_WIDTH * REGION_WIDTH);
			int revision = in.readInt();
			byte flags = in.readByte();
			this.setRemoteSection(regionX * REGION_WIDTH + index / REGION_WIDTH, regionZ * REGION_WIDTH + index % REGION_WIDTH, revision, flags);
		}
		this.requestTimeByRegion.put(getRegion(regionX, regionZ), REGION_RECEIVED);
	}
	
	private void setRemoteSection(int x, int z, int revision, byte flags)
	{
		long pos = DhSectionPos.encode(DhSectionPos.SECTION_BLOCK_DETAIL_LEVEL, x, z);
		this.remoteSectionByPos.compute(pos, (key, oldSection) -> 
			(oldSection != null && oldSection.revision > revision) ? oldSection : new RemoteSection(revision, flags));
		this.downloadListOutdated = true;
	}
	
	private void sendPositions(byte type, List<Long> positions)
	{
		this.client.send(SharedTerrainProtocol.write(type, out ->
		{
			out.writeUTF(this.dimensionName);
			out.writeByte(positions.size());
			for (long pos : positions)
			{
				out.writeInt(DhSectionPos.getX(pos));
				out.writeInt(DhSectionPos.getZ(pos));
			}
		}));
	}
	
	//endregion
	
	
	
	//==========//
	// messages //
	//==========//
	//region
	
	void onMessage(byte type, DataInputStream in) throws IOException
	{
		if (this.closed || this.states == null)
		{
			return;
		}
		
		switch (type)
		{
			case SharedTerrainProtocol.INDEX:
				this.onIndex(in);
				break;
			case SharedTerrainProtocol.CHANGED:
				this.setRemoteSection(in.readInt(), in.readInt(), in.readInt(), in.readByte());
				break;
			case SharedTerrainProtocol.SECTION_PART:
				this.onSectionPart(in);
				break;
			case SharedTerrainProtocol.PUT_RESULT:
				this.onPutResult(in);
				break;
			case SharedTerrainProtocol.CLAIM_RESULT:
				int count = in.readUnsignedByte();
				for (int i = 0; i < count; i++)
				{
					Claim claim = this.claimByPos.get(DhSectionPos.encode(DhSectionPos.SECTION_BLOCK_DETAIL_LEVEL, in.readInt(), in.readInt()));
					boolean granted = in.readBoolean();
					if (claim != null)
					{
						claim.set(granted ? EClaimState.GRANTED : EClaimState.DENIED);
					}
				}
				break;
			default:
				break;
		}
	}
	
	//endregion
	
	
	
	//===========//
	// downloads //
	//===========//
	//region
	
	private void requestSections()
	{
		long now = System.currentTimeMillis();
		
		// requests without an answer //
		
		for (Iterator<Map.Entry<Long, Download>> iterator = this.downloadByPos.entrySet().iterator(); iterator.hasNext(); )
		{
			Map.Entry<Long, Download> entry = iterator.next();
			if (now - entry.getValue().lastActivityMs > ANSWER_TIMEOUT_IN_MS)
			{
				iterator.remove();
				this.failedDownloadsByPos.merge(entry.getKey(), 1, Integer::sum);
				this.downloadListOutdated = true;
			}
		}
		
		
		// find what's missing //
		
		if (this.downloadListOutdated
			&& now - this.lastDownloadListMs > DOWNLOAD_LIST_INTERVAL_IN_MS)
		{
			this.downloadListOutdated = false;
			this.lastDownloadListMs = now;
			this.updateDownloadList();
		}
		else if (now - this.lastDownloadListMs > DOWNLOAD_LIST_INTERVAL_IN_MS * 5)
		{
			// the player may have moved
			this.downloadListOutdated = true;
		}
		
		
		// request it //
		
		if (this.downloadByPos.size() > MAX_DOWNLOADS / 2
			|| this.waitingSaves.get() > MAX_WAITING_SAVES)
		{
			return;
		}
		ArrayList<Long> positions = new ArrayList<>();
		while (this.downloadByPos.size() < MAX_DOWNLOADS && !this.downloadList.isEmpty())
		{
			long pos = this.downloadList.poll();
			if (this.isDownloadNeeded(pos))
			{
				this.downloadByPos.put(pos, new Download());
				positions.add(pos);
			}
		}
		this.remainingDownloads = this.downloadList.size() + this.downloadByPos.size();
		if (!positions.isEmpty())
		{
			this.sendPositions(SharedTerrainProtocol.GET_SECTIONS, positions);
		}
	}
	private void updateDownloadList()
	{
		int maxDistance = this.getMaxDistanceInBlocks();
		// Farther away it's impossible to see the difference between generated and calculated terrain.
		// Explored terrain is always worth it since players may have changed it.
		int maxGeneratedDistance = (this.provider.getSeedTerrain() != null)
			? Math.min(maxDistance, WorldGenUtil.getMaxRegenDistanceInBlocks() + EXTRA_GENERATED_DISTANCE_IN_BLOCKS)
			: maxDistance;
		
		ArrayList<Long> positions = new ArrayList<>();
		HashMap<Long, Double> distanceByPos = new HashMap<>();
		for (Map.Entry<Long, RemoteSection> entry : this.remoteSectionByPos.entrySet())
		{
			long pos = entry.getKey();
			boolean explored = (entry.getValue().flags & SharedTerrainProtocol.SECTION_FLAG_EXPLORED) != 0;
			double distance = this.getDistanceInBlocks(pos);
			if (distance <= (explored ? maxDistance : maxGeneratedDistance)
				&& this.isDownloadNeeded(pos))
			{
				positions.add(pos);
				distanceByPos.put(pos, distance);
			}
		}
		positions.sort((a, b) -> Double.compare(distanceByPos.get(a), distanceByPos.get(b)));
		this.downloadList.clear();
		this.downloadList.addAll(positions);
	}
	private boolean isDownloadNeeded(long pos)
	{
		RemoteSection remoteSection = this.remoteSectionByPos.get(pos);
		State state = this.states.get(pos);
		return remoteSection != null
			&& (state == null || state.revision != remoteSection.revision)
			&& !this.downloadByPos.containsKey(pos)
			&& !this.mergingPositions.contains(pos)
			&& this.failedDownloadsByPos.getOrDefault(pos, 0) < MAX_DOWNLOAD_ATTEMPTS;
	}
	
	private void onSectionPart(DataInputStream in) throws IOException
	{
		int x = in.readInt();
		int z = in.readInt();
		int revision = in.readInt();
		byte flags = in.readByte();
		long time = in.readLong();
		int partIndex = in.readUnsignedShort();
		int partCount = in.readUnsignedShort();
		
		long pos = DhSectionPos.encode(DhSectionPos.SECTION_BLOCK_DETAIL_LEVEL, x, z);
		Download download = this.downloadByPos.get(pos);
		if (download == null)
		{
			// took too long
			return;
		}
		
		if (download.parts == null || download.revision != revision)
		{
			if (partCount == 0 || partCount > SharedTerrainProtocol.MAX_SECTION_BYTES / 1000)
			{
				throw new IOException("Invalid part count ["+partCount+"].");
			}
			download.revision = revision;
			download.parts = new byte[partCount][];
			download.receivedParts = 0;
			download.receivedBytes = 0;
		}
		if (partIndex >= download.parts.length || download.parts[partIndex] != null)
		{
			throw new IOException("Unexpected part ["+partIndex+"].");
		}
		
		byte[] part = new byte[in.available()];
		in.readFully(part);
		download.lastActivityMs = System.currentTimeMillis();
		download.parts[partIndex] = part;
		download.receivedParts++;
		download.receivedBytes += part.length;
		if (download.receivedBytes > SharedTerrainProtocol.MAX_SECTION_BYTES)
		{
			throw new IOException("A section is too large.");
		}
		if (download.receivedParts < download.parts.length)
		{
			return;
		}
		
		
		this.downloadByPos.remove(pos);
		byte[] data = new byte[download.receivedBytes];
		int length = 0;
		for (byte[] receivedPart : download.parts)
		{
			System.arraycopy(receivedPart, 0, data, length, receivedPart.length);
			length += receivedPart.length;
		}
		this.setRemoteSection(x, z, revision, flags);
		this.saveSection(pos, revision, time, data);
		this.requestSections();
	}
	
	private void saveSection(long pos, int revision, long time, byte[] data)
	{
		State state = this.states.getOrCreate(pos);
		DecodedSection section;
		try
		{
			section = SharedSectionCodec.decode(data, pos, this.levelWrapper);
		}
		catch (IOException e)
		{
			// if there's something better here it'll replace the broken one
			LOGGER.warn("Received an invalid section ["+DhSectionPos.toString(pos)+"], error: ["+e.getMessage()+"].");
			synchronized (state)
			{
				state.revision = revision;
				state.contentHash = 0;
				state.finishedChunks = 0;
				state.exploredChunks = 0;
				onChanged(state);
			}
			this.states.markChanged();
			return;
		}
		
		
		// newer changes from this player always win //
		
		int newerChunks;
		int localExploredChunks = this.getLocalChunks(pos, true);
		Long localTime = this.provider.getTimestampForPos(pos);
		synchronized (state)
		{
			if (state.revision == 0
				&& localTime != null 
				&& localTime > time)
			{
				// this was explored before it was shared for the first time, but after the other player did
				state.changedChunks |= localExploredChunks;
			}
			newerChunks = state.changedChunks & localExploredChunks;
		}
		SharedSectionCodec.removeChunks(section.dataSource, newerChunks);
		
		
		// save //
		
		this.waitingSaves.incrementAndGet();
		this.mergingPositions.add(pos);
		this.provider.updateDataSourceAsync(section.dataSource)
			.whenComplete((voidObj, throwable) ->
			{
				section.dataSource.close();
				this.client.execute(() -> this.onSectionSaved(pos, revision, section.summary));
			});
	}
	private void onSectionSaved(long pos, int revision, Summary summary)
	{
		this.waitingSaves.decrementAndGet();
		this.mergingPositions.remove(pos);
		if (this.closed)
		{
			return;
		}
		
		int finishedChunks = this.getLocalChunks(pos, false);
		int exploredChunks = this.getLocalChunks(pos, true);
		State state = this.states.getOrCreate(pos);
		synchronized (state)
		{
			state.revision = revision;
			state.contentHash = summary.contentHash;
			state.finishedChunks = summary.finishedChunks;
			state.exploredChunks = summary.exploredChunks;
			state.uploadCheckNeeded = state.changedChunks != 0 || hasMoreChunks(state, finishedChunks, exploredChunks);
		}
		this.states.markChanged();
		this.failedDownloadsByPos.remove(pos);
		this.claimByPos.remove(pos);
		this.receivedCount++;
		this.requestSections();
	}
	
	private int getLocalChunks(long pos, boolean onlyExplored)
	{
		if (!this.provider.repo.existsWithKey(pos))
		{
			return 0;
		}
		ByteArrayList generationSteps = new ByteArrayList(new byte[FullDataSourceV2.WIDTH * FullDataSourceV2.WIDTH]);
		this.provider.repo.getColumnGenerationStepForPos(pos, generationSteps);
		return SharedSectionCodec.getChunks(generationSteps, onlyExplored);
	}
	
	//endregion
	
	
	
	//=========//
	// uploads //
	//=========//
	//region
	
	private void uploadNextSection()
	{
		long now = System.currentTimeMillis();
		if (this.upload != null)
		{
			if (now - this.upload.startMs < ANSWER_TIMEOUT_IN_MS * 2)
			{
				return;
			}
			
			// try again later
			State state = this.states.getOrCreate(this.upload.pos);
			synchronized (state)
			{
				state.nextUploadMs = now + MIN_TIME_BETWEEN_UPLOADS_IN_MS;
			}
			this.upload = null;
		}
		
		ServerInfo serverInfo = this.client.getServerInfo();
		if (serverInfo == null
			|| !serverInfo.uploadAllowed
			|| now < this.uploadsPausedUntilMs)
		{
			return;
		}
		
		for (int i = 0; i < MAX_UPLOAD_CHECKS_PER_UPDATE; i++)
		{
			long bestPos = 0;
			State bestState = null;
			double bestDistance = Double.MAX_VALUE;
			for (Map.Entry<Long, State> entry : this.states.getAll().entrySet())
			{
				State state = entry.getValue();
				// may be outdated since there isn't a lock, that doesn't matter here
				if (state.uploadCheckNeeded && now >= state.nextUploadMs)
				{
					long pos = entry.getKey();
					double distance = this.getDistanceInBlocks(pos);
					if (distance < bestDistance && this.canBeUploaded(pos, state))
					{
						bestPos = pos;
						bestState = state;
						bestDistance = distance;
					}
				}
			}
			if (bestState == null
				|| this.tryUpload(bestPos, bestState, serverInfo))
			{
				return;
			}
		}
	}
	/** @return false if the server's version has to be downloaded first */
	private boolean canBeUploaded(long pos, State state)
	{
		if (!this.isRegionKnown(pos) || this.mergingPositions.contains(pos))
		{
			return false;
		}
		RemoteSection remoteSection = this.remoteSectionByPos.get(pos);
		return remoteSection == null || remoteSection.revision == state.revision;
	}
	
	/** @return false if there was nothing to upload */
	private boolean tryUpload(long pos, State state, ServerInfo serverInfo)
	{
		int changeCount;
		synchronized (state)
		{
			changeCount = state.changeCount;
			if (!this.remoteSectionByPos.containsKey(pos))
			{
				state.revision = 0;
				state.contentHash = 0;
				state.finishedChunks = 0;
				state.exploredChunks = 0;
			}
		}
		
		EncodedSection section = null;
		try (FullDataSourceV2 dataSource = this.provider.get(pos))
		{
			if (dataSource != null)
			{
				section = SharedSectionCodec.encode(dataSource);
			}
		}
		catch (IOException e)
		{
			LOGGER.warn("Unable to share the section ["+DhSectionPos.toString(pos)+"], error: ["+e.getMessage()+"].");
		}
		
		
		int revision;
		synchronized (state)
		{
			boolean useful = section != null
				&& section.data.length <= serverInfo.maxSectionBytes
				&& section.summary.finishedChunks != 0
				&& (state.revision == 0 || section.summary.contentHash != state.contentHash)
				&& ((state.changedChunks & section.summary.exploredChunks) != 0
					|| hasMoreChunks(state, section.summary.finishedChunks, section.summary.exploredChunks));
			if (!useful)
			{
				if (state.changeCount == changeCount)
				{
					state.uploadCheckNeeded = false;
					state.changedChunks = 0;
					this.states.markChanged();
				}
				return false;
			}
			revision = state.revision;
		}
		
		
		byte flags = (section.summary.exploredChunks != 0) ? SharedTerrainProtocol.SECTION_FLAG_EXPLORED : 0;
		int uploadId = this.nextUploadId++;
		this.upload = new Upload(uploadId, pos, flags, section.summary, changeCount);
		
		byte[] data = section.data;
		int partCount = Math.max(1, (data.length + SharedTerrainProtocol.MAX_PART_BYTES - 1) / SharedTerrainProtocol.MAX_PART_BYTES);
		for (int part = 0; part < partCount; part++)
		{
			int partIndex = part;
			int start = part * SharedTerrainProtocol.MAX_PART_BYTES;
			int length = Math.min(SharedTerrainProtocol.MAX_PART_BYTES, data.length - start);
			this.client.queueUpload(SharedTerrainProtocol.write(SharedTerrainProtocol.PUT_PART, out ->
			{
				out.writeUTF(this.dimensionName);
				out.writeInt(DhSectionPos.getX(pos));
				out.writeInt(DhSectionPos.getZ(pos));
				out.writeInt(revision);
				out.writeByte(flags);
				out.writeInt(uploadId);
				out.writeShort(partIndex);
				out.writeShort(partCount);
				out.write(data, start, length);
			}));
		}
		return true;
	}
	
	private void onPutResult(DataInputStream in) throws IOException
	{
		int x = in.readInt();
		int z = in.readInt();
		byte result = in.readByte();
		int revision = in.readInt();
		
		long pos = DhSectionPos.encode(DhSectionPos.SECTION_BLOCK_DETAIL_LEVEL, x, z);
		Upload upload = this.upload;
		if (upload == null || upload.pos != pos)
		{
			return;
		}
		this.upload = null;
		
		long now = System.currentTimeMillis();
		State state = this.states.getOrCreate(pos);
		if (result == SharedTerrainProtocol.STORED)
		{
			synchronized (state)
			{
				state.revision = revision;
				state.contentHash = upload.summary.contentHash;
				state.finishedChunks = upload.summary.finishedChunks;
				state.exploredChunks = upload.summary.exploredChunks;
				state.nextUploadMs = now + MIN_TIME_BETWEEN_UPLOADS_IN_MS;
				if (state.changeCount == upload.changeCount)
				{
					state.uploadCheckNeeded = false;
					state.changedChunks = 0;
				}
			}
			this.setRemoteSection(x, z, revision, upload.flags);
			this.claimByPos.remove(pos);
			this.sentCount++;
		}
		else if (result == SharedTerrainProtocol.CONFLICT)
		{
			if (revision == 0)
			{
				// the server doesn't have it anymore
				this.remoteSectionByPos.remove(pos);
			}
			else
			{
				this.setRemoteSection(x, z, revision, upload.flags);
			}
		}
		else
		{
			LOGGER.info("The server doesn't accept more shared terrain right now.");
			this.uploadsPausedUntilMs = now + UPLOAD_PAUSE_IN_MS;
		}
		this.states.markChanged();
		this.uploadNextSection();
	}
	
	//endregion
	
	
	
	//=======//
	// debug //
	//=======//
	
	/** @return null if this server doesn't share terrain */
	@Nullable
	public String getDebugString()
	{
		SharedSectionStates states = this.states;
		if (states == null || this.client.getServerInfo() == null)
		{
			return null;
		}
		
		int waitingUploads = 0;
		for (State state : states.getAll().values())
		{
			waitingUploads += state.uploadCheckNeeded ? 1 : 0;
		}
		return "Shared terrain: "+this.remoteSectionByPos.size()+" on the server, "
			+ "received "+this.receivedCount+" ("+this.remainingDownloads+" left), "
			+ "generated "+this.generatedCount+", "
			+ "sent "+this.sentCount+" ("+waitingUploads+" to check)";
	}
	
	
	
	//==========//
	// shutdown //
	//==========//
	
	/** has to be called before the terrain's database is closed */
	public void close()
	{
		String debugString = this.getDebugString();
		if (debugString != null)
		{
			LOGGER.info(debugString);
		}
		
		this.closed = true;
		this.provider.removeDataSourceUpdateListener(this.updateListener);
		this.client.removeLevel(this.dimensionName, this);
		
		// wait for whatever is currently running
		CountDownLatch finished = new CountDownLatch(1);
		this.client.execute(finished::countDown);
		try
		{
			finished.await(3, TimeUnit.SECONDS);
		}
		catch (InterruptedException e)
		{
			Thread.currentThread().interrupt();
		}
		
		SharedSectionStates states = this.states;
		if (states != null)
		{
			states.saveIfChanged();
		}
	}
	
}
