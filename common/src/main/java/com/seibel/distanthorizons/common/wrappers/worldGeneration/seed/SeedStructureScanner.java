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
class SeedStructureScanner { }
#else

import com.seibel.distanthorizons.core.generation.seedterrain.SeedNbtReader;
import com.seibel.distanthorizons.core.generation.seedterrain.SeedStructureDetector;
import com.seibel.distanthorizons.core.generation.seedterrain.SeedStructureDetector.Detection;
import com.seibel.distanthorizons.core.generation.seedterrain.SeedStructureDetector.Status;
import com.seibel.distanthorizons.core.generation.seedterrain.SeedStructureSolver.Placement;
import com.seibel.distanthorizons.core.logging.DhLogger;
import com.seibel.distanthorizons.core.logging.DhLoggerBuilder;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.jetbrains.annotations.Nullable;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.Predicate;

/**
 * Looks for structures in the chunks the server sent, see {@link SeedStructureDetector}. <br>
 * Only reads what the game already has, nothing is sent to the server. <br><br>
 * 
 * Runs on the render thread, except reading the structure templates.
 */
class SeedStructureScanner
{
	private static final DhLogger LOGGER = new DhLoggerBuilder().build();
	
	/** reading a chunk without any of the rare blocks takes a few microseconds */
	private static final int MAX_CHUNKS_PER_UPDATE = 32;
	private static final int MAX_CHUNK_DISTANCE = 32;
	/** more of the same rare block in one chunk is a player's build, comparing all of them would take too long */
	private static final int MAX_MARKERS_PER_CHUNK = 64;
	private static final int MAX_WAITING_MARKER_COUNT = 256;
	/** each try happens after new chunks arrived */
	private static final int MAX_MARKER_TRIES = 30;
	
	private static final List<String> VILLAGE_MARKERS = Collections.singletonList("bell");
	private static final List<String> RUINED_PORTAL_MARKERS = Collections.singletonList("obsidian");
	private static final List<String> IGLOO_MARKERS = Arrays.asList("furnace", "crafting_table");
	/** the first piece of every village, the others are placed around it */
	private static final String[] VILLAGE_CENTERS = {
		"plains/town_centers/plains_fountain_01", "plains/town_centers/plains_meeting_point_1", 
		"plains/town_centers/plains_meeting_point_2", "plains/town_centers/plains_meeting_point_3",
		"desert/town_centers/desert_meeting_point_1", "desert/town_centers/desert_meeting_point_2", "desert/town_centers/desert_meeting_point_3",
		"savanna/town_centers/savanna_meeting_point_1", "savanna/town_centers/savanna_meeting_point_2", 
		"savanna/town_centers/savanna_meeting_point_3", "savanna/town_centers/savanna_meeting_point_4",
		"snowy/town_centers/snowy_meeting_point_1", "snowy/town_centers/snowy_meeting_point_2", "snowy/town_centers/snowy_meeting_point_3",
		"taiga/town_centers/taiga_meeting_point_1", "taiga/town_centers/taiga_meeting_point_2" };
	
	/** shared by all levels, read once */
	@Nullable
	private static CompletableFuture<SeedStructureDetector> detectorFuture = null;
	
	final ClientLevel level;
	private final LongOpenHashSet scannedChunks = new LongOpenHashSet();
	/** rare blocks of structures that go into chunks the server didn't send yet */
	private final ArrayList<WaitingMarker> waitingMarkers = new ArrayList<>();
	private final IdentityHashMap<Block, String> nameByBlock = new IdentityHashMap<>();
	@Nullable
	private IdentityHashMap<Block, String> markerByBlock = null;
	private final SeedStructureDetector.IBlockGetter blockGetter = this::getBlockName;
	
	private static final class WaitingMarker
	{
		final int[] position;
		final String marker;
		int tryCount = 0;
		
		WaitingMarker(int[] position, String marker)
		{
			this.position = position;
			this.marker = marker;
		}
	}
	
	
	
	SeedStructureScanner(ClientLevel level) { this.level = level; }
	
	
	
	//==========//
	// scanning //
	//==========//
	//region
	
	/** @return the structures that were found since the last call */
	List<Detection> update(int centerChunkX, int centerChunkZ, int chunkDistance)
	{
		SeedStructureDetector detector = getDetector();
		if (detector == null)
		{
			return Collections.emptyList();
		}
		if (this.markerByBlock == null)
		{
			this.markerByBlock = this.findMarkerBlocks(detector.getMarkerNames());
		}
		
		ArrayList<Detection> found = new ArrayList<>();
		int distance = Math.min(chunkDistance, MAX_CHUNK_DISTANCE);
		int scannedCount = 0;
		for (int chunkX = centerChunkX - distance; chunkX <= centerChunkX + distance && scannedCount < MAX_CHUNKS_PER_UPDATE; chunkX++)
		{
			for (int chunkZ = centerChunkZ - distance; chunkZ <= centerChunkZ + distance && scannedCount < MAX_CHUNKS_PER_UPDATE; chunkZ++)
			{
				long chunkPos = ((long) chunkX << 32) | (chunkZ & 0xFFFFFFFFL);
				if (this.scannedChunks.contains(chunkPos))
				{
					continue;
				}
				
				LevelChunk chunk = this.level.getChunkSource().getChunkNow(chunkX, chunkZ);
				if (chunk == null || chunk.isEmpty())
				{
					continue;
				}
				
				this.scannedChunks.add(chunkPos);
				this.scanChunk(detector, chunk, chunkX, chunkZ, found);
				scannedCount++;
			}
		}
		
		// the chunks they waited for could be there now
		if (scannedCount > 0)
		{
			this.retryWaitingMarkers(detector, found);
		}
		return found;
	}
	
	private void scanChunk(SeedStructureDetector detector, LevelChunk chunk, int chunkX, int chunkZ, List<Detection> found)
	{
		IdentityHashMap<Block, String> markers = this.markerByBlock;
		Predicate<BlockState> isMarker = (state) -> markers.containsKey(state.getBlock());
		
		HashMap<String, ArrayList<int[]>> positionsByMarker = null;
		for (int sectionIndex = 0; sectionIndex < chunk.getSectionsCount(); sectionIndex++)
		{
			LevelChunkSection section = chunk.getSection(sectionIndex);
			if (section.hasOnlyAir() || !section.maybeHas(isMarker))
			{
				continue;
			}
			
			int minY = chunk.getSectionYFromSectionIndex(sectionIndex) << 4;
			for (int y = 0; y < 16; y++)
			{
				for (int z = 0; z < 16; z++)
				{
					for (int x = 0; x < 16; x++)
					{
						String marker = markers.get(section.getBlockState(x, y, z).getBlock());
						if (marker == null)
						{
							continue;
						}
						
						if (positionsByMarker == null)
						{
							positionsByMarker = new HashMap<>();
						}
						ArrayList<int[]> positions = positionsByMarker.computeIfAbsent(marker, (key) -> new ArrayList<>());
						if (positions.size() <= MAX_MARKERS_PER_CHUNK)
						{
							positions.add(new int[]{ (chunkX << 4) + x, minY + y, (chunkZ << 4) + z });
						}
					}
				}
			}
		}
		if (positionsByMarker == null)
		{
			return;
		}
		
		for (Map.Entry<String, ArrayList<int[]>> entry : positionsByMarker.entrySet())
		{
			if (entry.getValue().size() > MAX_MARKERS_PER_CHUNK)
			{
				continue;
			}
			
			WaitingMarker waiting = null;
			for (int[] position : entry.getValue())
			{
				Detection detection = detector.detect(position[0], position[1], position[2], entry.getKey(), this.blockGetter);
				if (detection.status == Status.FOUND)
				{
					// only one structure of each kind can be in a chunk
					found.add(detection);
					waiting = null;
					break;
				}
				else if (detection.status == Status.NEEDS_MORE_CHUNKS && waiting == null)
				{
					waiting = new WaitingMarker(position, entry.getKey());
				}
			}
			if (waiting != null && this.waitingMarkers.size() < MAX_WAITING_MARKER_COUNT)
			{
				this.waitingMarkers.add(waiting);
			}
		}
	}
	
	private void retryWaitingMarkers(SeedStructureDetector detector, List<Detection> found)
	{
		for (int i = this.waitingMarkers.size() - 1; i >= 0; i--)
		{
			WaitingMarker waiting = this.waitingMarkers.get(i);
			Detection detection = detector.detect(waiting.position[0], waiting.position[1], waiting.position[2], waiting.marker, this.blockGetter);
			waiting.tryCount++;
			if (detection.status == Status.FOUND)
			{
				found.add(detection);
			}
			if (detection.status != Status.NEEDS_MORE_CHUNKS 
				|| waiting.tryCount >= MAX_MARKER_TRIES)
			{
				this.waitingMarkers.remove(i);
			}
		}
	}
	
	@Nullable
	private String getBlockName(int blockX, int blockY, int blockZ)
	{
		LevelChunk chunk = this.level.getChunkSource().getChunkNow(blockX >> 4, blockZ >> 4);
		if (chunk == null || chunk.isEmpty())
		{
			return null;
		}
		
		int sectionIndex = chunk.getSectionIndex(blockY);
		if (sectionIndex < 0 || sectionIndex >= chunk.getSectionsCount())
		{
			return null;
		}
		return this.getName(chunk.getSection(sectionIndex).getBlockState(blockX & 15, blockY & 15, blockZ & 15).getBlock());
	}
	
	private String getName(Block block)
	{
		String name = this.nameByBlock.get(block);
		if (name == null)
		{
			name = SeedStructureDetector.normalizeName(String.valueOf(BuiltInRegistries.BLOCK.getKey(block)));
			this.nameByBlock.put(block, name);
		}
		return name;
	}
	
	private IdentityHashMap<Block, String> findMarkerBlocks(Set<String> markerNames)
	{
		IdentityHashMap<Block, String> markers = new IdentityHashMap<>();
		for (Block block : BuiltInRegistries.BLOCK)
		{
			String name = this.getName(block);
			if (markerNames.contains(name))
			{
				markers.put(block, name);
			}
		}
		return markers;
	}
	
	//endregion
	
	
	
	//===========//
	// templates //
	//===========//
	//region
	
	/** @return null until the templates were read */
	@Nullable
	private static synchronized SeedStructureDetector getDetector()
	{
		if (detectorFuture == null)
		{
			detectorFuture = CompletableFuture.supplyAsync(SeedStructureScanner::createDetector, (runnable) ->
			{
				Thread thread = new Thread(runnable, "DH-Seed Structure Templates");
				thread.setDaemon(true);
				thread.setPriority(Thread.MIN_PRIORITY);
				thread.start();
			});
		}
		return detectorFuture.isDone() ? detectorFuture.join() : null;
	}
	
	private static SeedStructureDetector createDetector()
	{
		SeedStructureDetector detector = new SeedStructureDetector();
		try
		{
			int count = 0;
			for (String center : VILLAGE_CENTERS)
			{
				// jigsaw pieces are rotated around their corner and never mirrored
				count += addTemplate(detector, "village", Placement.VILLAGE, "village/" + center, 
					VILLAGE_MARKERS, false, new int[]{ 0, 0 }, 12, 0.6f);
				count += addTemplate(detector, "village", Placement.VILLAGE, "village/" + center.replace("/town_centers/", "/zombie/town_centers/"), 
					VILLAGE_MARKERS, false, new int[]{ 0, 0 }, 12, 0.6f);
			}
			for (int i = 1; i <= 10; i++)
			{
				count += addTemplate(detector, "ruined portal", Placement.RUINED_PORTAL, "ruined_portal/portal_" + i, 
					RUINED_PORTAL_MARKERS, true, null, 10, 0.6f);
			}
			for (int i = 1; i <= 3; i++)
			{
				count += addTemplate(detector, "ruined portal", Placement.RUINED_PORTAL, "ruined_portal/giant_portal_" + i, 
					RUINED_PORTAL_MARKERS, true, null, 10, 0.6f);
			}
			// rotated around the same point as in IglooPieces
			count += addTemplate(detector, "igloo", Placement.IGLOO, "igloo/top", 
				IGLOO_MARKERS, false, new int[]{ 3, 5 }, 12, 0.7f);
			
			LOGGER.info("Read ["+count+"] structure templates, villages, ruined portals, igloos, desert pyramids, jungle temples and swamp huts can be used to find the seed of a server.");
		}
		catch (Throwable e)
		{
			LOGGER.warn("Unable to read the structure templates, error: ["+e.getMessage()+"].", e);
		}
		return detector;
	}
	
	/** @return 1 if it was added */
	private static int addTemplate(SeedStructureDetector detector, String name, Placement placement, String path, 
			List<String> markers, boolean canBeMirrored, @Nullable int[] pivot, int minKnownCount, float minMatchRatio)
	{
		String file = "data/minecraft/structure/" + path + ".nbt";
		try (InputStream input = openResource(file))
		{
			if (input == null)
			{
				LOGGER.debug("The structure template ["+file+"] doesn't exist in this version.");
				return 0;
			}
			return detector.addTemplate(name, placement, SeedNbtReader.readCompressed(input), markers, canBeMirrored, pivot, minKnownCount, minMatchRatio) ? 1 : 0;
		}
		catch (Exception e)
		{
			LOGGER.warn("Unable to read the structure template ["+file+"], error: ["+e.getMessage()+"].");
			return 0;
		}
	}
	@Nullable
	private static InputStream openResource(String file)
	{
		InputStream input = Minecraft.class.getClassLoader().getResourceAsStream(file);
		if (input == null && Thread.currentThread().getContextClassLoader() != null)
		{
			input = Thread.currentThread().getContextClassLoader().getResourceAsStream(file);
		}
		return input;
	}
	
	//endregion
	
}

#endif
