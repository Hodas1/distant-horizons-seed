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

#if MC_VER < MC_26_3_0

/** only supported on MC 26.3 and newer */
public class SeedStructures { }

#else

import com.seibel.distanthorizons.common.wrappers.worldGeneration.chunkFileHandling.ChunkFileReader;
import com.seibel.distanthorizons.common.wrappers.worldGeneration.step.StepStructureStart;
import com.seibel.distanthorizons.core.logging.DhLogger;
import com.seibel.distanthorizons.core.logging.DhLoggerBuilder;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece;
import net.minecraft.world.level.levelgen.structure.ScatteredFeaturePiece;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureSet;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement;
import net.minecraft.world.level.levelgen.structure.placement.StructurePlacement;
import net.minecraft.world.level.levelgen.structure.pools.StructureTemplatePool;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Finds the structures that can be seen from above (villages, temples, outposts, etc.) 
 * without generating the terrain around them.
 */
public class SeedStructures
{
	private static final DhLogger LOGGER = new DhLoggerBuilder().build();
	
	/** Minecraft doesn't allow structures to reach farther than this from the chunk they start in */
	public static final int MAX_STRUCTURE_RADIUS_IN_CHUNKS = 8;
	
	private final ServerLevel level;
	/** the structures that can be seen from above */
	private final StructureGroup surfaceStructures;
	/** the structures that are also shown on rough terrain, skipping the others is a lot faster */
	private final StructureGroup farStructures;
	
	/** the chunks a structure could be in, but the biome didn't allow it */
	private final ConcurrentHashMap<Long, Boolean> emptyChunks = new ConcurrentHashMap<>();
	private final ConcurrentHashMap<Long, List<Building>> buildingsByChunk = new ConcurrentHashMap<>();
	private volatile boolean errorLogged = false;
	
	
	
	public SeedStructures(ServerLevel level)
	{
		this.level = level;
		
		ChunkGenerator generator = level.getChunkSource().getGenerator();
		ChunkGeneratorStructureState levelState = level.getChunkSource().getGeneratorState();
		ArrayList<Holder<StructureSet>> surfaceSets = new ArrayList<>();
		ArrayList<Holder<StructureSet>> farSets = new ArrayList<>();
		for (Holder<StructureSet> structureSet : levelState.possibleStructureSets())
		{
			if (!(structureSet.value().placement() instanceof RandomSpreadStructurePlacement))
			{
				// strongholds
				continue;
			}
			
			boolean onSurface = structureSet.value().structures().stream()
				.anyMatch((entry) -> entry.structure().value().step() == GenerationStep.Decoration.SURFACE_STRUCTURES);
			if (onSurface)
			{
				surfaceSets.add(structureSet);
			}
			
			boolean shownFarAway = structureSet.value().structures().stream()
				.anyMatch((entry) -> entry.structure().unwrapKey()
					.map((key) -> BuildingStyle.get(key.identifier().getPath()) != null).orElse(false));
			if (shownFarAway)
			{
				farSets.add(structureSet);
			}
		}
		this.surfaceStructures = new StructureGroup(levelState, generator, surfaceSets);
		this.farStructures = new StructureGroup(levelState, generator, farSets);
	}
	
	
	
	//==================//
	// structure starts //
	//==================//
	//region
	
	/** 
	 * Adds the structures that start in the given chunk. <br>
	 * Without this structures would be cut off at the edges of the area that's being generated,
	 * since structures starting outside that area would be unknown.
	 */
	public void addStructureStarts(ChunkAccess chunk)
	{
		int chunkX = chunk.getPos().x();
		int chunkZ = chunk.getPos().z();
		long key = toKey(chunkX, chunkZ);
		if (this.emptyChunks.containsKey(key)
			|| !this.surfaceStructures.canStartInChunk(chunkX, chunkZ))
		{
			return;
		}
		
		if (!this.createStructures(chunk, this.surfaceStructures))
		{
			this.emptyChunks.put(key, true);
		}
	}
	/** @return true if there's a structure */
	private boolean createStructures(ChunkAccess chunk, StructureGroup group)
	{
		// structure starts can't be created by multiple threads at once
		StepStructureStart.STRUCTURE_PLACEMENT_LOCK.lock();
		try
		{
			this.level.getChunkSource().getGenerator().createStructures(
				this.level.registryAccess(), group.state,
				this.level.structureManager(), chunk,
				this.level.getServer().getStructureTemplateManager(), this.level.dimension());
			return chunk.getAllStarts().values().stream().anyMatch(StructureStart::isValid);
		}
		catch (Exception e)
		{
			if (!this.errorLogged)
			{
				this.errorLogged = true;
				LOGGER.warn("Unable to find the structures in chunk ["+chunk.getPos()+"], they won't be shown. Error: ["+e.getMessage()+"].", e);
			}
			return false;
		}
		finally
		{
			StepStructureStart.STRUCTURE_PLACEMENT_LOCK.unlock();
		}
	}
	
	private static long toKey(int chunkX, int chunkZ) { return (((long) chunkX) << 32) | (chunkZ & 0xFFFFFFFFL); }
	
	//endregion
	
	
	
	//===========//
	// buildings //
	//===========//
	//region
	
	/** @return simplified versions of every building that's (partially) in the given area */
	public List<Building> getBuildings(int minBlockX, int minBlockZ, int blockWidth)
	{
		ArrayList<Building> buildings = new ArrayList<>();
		int minChunkX = (minBlockX >> 4) - MAX_STRUCTURE_RADIUS_IN_CHUNKS;
		int minChunkZ = (minBlockZ >> 4) - MAX_STRUCTURE_RADIUS_IN_CHUNKS;
		int maxChunkX = ((minBlockX + blockWidth - 1) >> 4) + MAX_STRUCTURE_RADIUS_IN_CHUNKS;
		int maxChunkZ = ((minBlockZ + blockWidth - 1) >> 4) + MAX_STRUCTURE_RADIUS_IN_CHUNKS;
		for (int chunkX = minChunkX; chunkX <= maxChunkX; chunkX++)
		{
			for (int chunkZ = minChunkZ; chunkZ <= maxChunkZ; chunkZ++)
			{
				if (!this.farStructures.canStartInChunk(chunkX, chunkZ))
				{
					continue;
				}
				
				for (Building building : this.getBuildingsStartingInChunk(chunkX, chunkZ))
				{
					if (building.maxX >= minBlockX && building.minX < minBlockX + blockWidth
						&& building.maxZ >= minBlockZ && building.minZ < minBlockZ + blockWidth)
					{
						buildings.add(building);
					}
				}
			}
		}
		return buildings;
	}
	private List<Building> getBuildingsStartingInChunk(int chunkX, int chunkZ)
	{
		long key = toKey(chunkX, chunkZ);
		List<Building> cachedBuildings = this.buildingsByChunk.get(key);
		if (cachedBuildings != null)
		{
			return cachedBuildings;
		}
		
		
		ChunkAccess chunk = ChunkFileReader.CreateProtoChunk(this.level, new ChunkPos(chunkX, chunkZ));
		this.createStructures(chunk, this.farStructures);
		
		ArrayList<Building> buildings = new ArrayList<>();
		for (StructureStart start : chunk.getAllStarts().values())
		{
			Identifier id = this.level.registryAccess().lookupOrThrow(Registries.STRUCTURE).getKey(start.getStructure());
			BuildingStyle style = (start.isValid() && id != null) ? BuildingStyle.get(id.getPath()) : null;
			if (style == null)
			{
				continue;
			}
			
			for (StructurePiece piece : start.getPieces())
			{
				Building building = toBuilding(piece, style);
				if (building != null)
				{
					buildings.add(building);
				}
			}
		}
		
		List<Building> result = buildings.isEmpty() ? Collections.emptyList() : buildings;
		this.buildingsByChunk.put(key, result);
		return result;
	}
	@Nullable
	private static Building toBuilding(StructurePiece piece, BuildingStyle style)
	{
		// roads and gardens follow the terrain
		if (piece instanceof PoolElementStructurePiece
			&& ((PoolElementStructurePiece) piece).getElement().getProjection() == StructureTemplatePool.Projection.TERRAIN_MATCHING)
		{
			return null;
		}
		
		// lamps, hay bales, animals, etc. are too small to be seen
		BoundingBox box = piece.getBoundingBox();
		if (box.getXSpan() < 5 || box.getZSpan() < 5 || box.getYSpan() < 4)
		{
			return null;
		}
		
		// these are only moved to the surface once they're placed
		boolean onSurface = style.alwaysOnSurface || piece instanceof ScatteredFeaturePiece;
		return new Building(box, style, onSurface);
	}
	
	//endregion
	
	
	
	//================//
	// helper classes //
	//================//
	//region
	
	private static class StructureGroup
	{
		public final ChunkGeneratorStructureState state;
		private final ArrayList<StructurePlacement> placements = new ArrayList<>();
		
		private StructureGroup(ChunkGeneratorStructureState levelState, ChunkGenerator generator, List<Holder<StructureSet>> structureSets)
		{
			this.state = ChunkGeneratorStructureState.createForFlat(
				levelState.randomState(), levelState.getLevelSeed(), levelState.getDimensionOrigin(),
				generator.getBiomeSource(), structureSets.stream());
			for (Holder<StructureSet> structureSet : structureSets)
			{
				this.placements.add(structureSet.value().placement());
			}
		}
		
		/** Fast, but the structure may still not exist due to the biome. */
		public boolean canStartInChunk(int chunkX, int chunkZ)
		{
			for (int i = 0; i < this.placements.size(); i++)
			{
				if (this.placements.get(i).isStructureChunk(this.state, chunkX, chunkZ))
				{
					return true;
				}
			}
			return false;
		}
	}
	
	private enum ERoof { FLAT, GABLE, PYRAMID }
	
	private static class BuildingStyle
	{
		public final BlockState wallBlock;
		public final BlockState roofBlock;
		public final ERoof roof;
		public final boolean alwaysOnSurface;
		
		private BuildingStyle(Block wallBlock, Block roofBlock, ERoof roof, boolean alwaysOnSurface)
		{
			this.wallBlock = wallBlock.defaultBlockState();
			this.roofBlock = roofBlock.defaultBlockState();
			this.roof = roof;
			this.alwaysOnSurface = alwaysOnSurface;
		}
		
		/** @return null if the structure can't be seen from far away */
		@Nullable
		public static BuildingStyle get(String structureName)
		{
			switch (structureName)
			{
				case "village_plains": return new BuildingStyle(Blocks.COBBLESTONE, Blocks.OAK_PLANKS, ERoof.GABLE, false);
				case "village_desert": return new BuildingStyle(Blocks.SMOOTH_SANDSTONE, Blocks.SMOOTH_SANDSTONE, ERoof.FLAT, false);
				case "village_savanna": return new BuildingStyle(Blocks.ACACIA_LOG, Blocks.ACACIA_PLANKS, ERoof.GABLE, false);
				case "village_snowy": return new BuildingStyle(Blocks.SPRUCE_PLANKS, Blocks.SNOW_BLOCK, ERoof.GABLE, false);
				case "village_taiga": return new BuildingStyle(Blocks.COBBLESTONE, Blocks.SPRUCE_PLANKS, ERoof.GABLE, false);
				case "pillager_outpost": return new BuildingStyle(Blocks.COBBLESTONE, Blocks.DARK_OAK_PLANKS, ERoof.FLAT, false);
				case "mansion": return new BuildingStyle(Blocks.DARK_OAK_PLANKS, Blocks.DARK_OAK_PLANKS, ERoof.GABLE, false);
				case "desert_pyramid": return new BuildingStyle(Blocks.SANDSTONE, Blocks.SANDSTONE, ERoof.PYRAMID, true);
				case "jungle_pyramid": return new BuildingStyle(Blocks.MOSSY_COBBLESTONE, Blocks.MOSSY_COBBLESTONE, ERoof.PYRAMID, true);
				case "swamp_hut": return new BuildingStyle(Blocks.SPRUCE_PLANKS, Blocks.SPRUCE_PLANKS, ERoof.FLAT, true);
				case "igloo": return new BuildingStyle(Blocks.SNOW_BLOCK, Blocks.SNOW_BLOCK, ERoof.FLAT, true);
				case "end_city": return new BuildingStyle(Blocks.PURPUR_BLOCK, Blocks.PURPUR_BLOCK, ERoof.FLAT, false);
				// underwater, underground, or tiny
				default: return null;
			}
		}
	}
	
	/** All positions are absolute and inclusive */
	public static class Building
	{
		public final int minX, minY, minZ;
		public final int maxX, maxY, maxZ;
		public final BlockState wallBlock;
		public final BlockState roofBlock;
		private final ERoof roof;
		/** true if this stands on the terrain, no matter what the Y positions are */
		private final boolean onSurface;
		
		
		private Building(BoundingBox box, BuildingStyle style, boolean onSurface)
		{
			this.minX = box.minX();
			this.minY = box.minY();
			this.minZ = box.minZ();
			this.maxX = box.maxX();
			this.maxY = box.maxY();
			this.maxZ = box.maxZ();
			this.wallBlock = style.wallBlock;
			this.roofBlock = style.roofBlock;
			this.roof = style.roof;
			this.onSurface = onSurface;
		}
		
		public boolean containsColumn(int blockX, int blockZ)
		{ return blockX >= this.minX && blockX <= this.maxX && blockZ >= this.minZ && blockZ <= this.maxZ; }
		
		/** @return the first Y position above the walls */
		public int getWallTop(int surfaceY)
		{
			int bottomY = this.onSurface ? surfaceY : this.minY;
			int height = (this.maxY - this.minY) + 1;
			switch (this.roof)
			{
				case GABLE: return bottomY + (int) Math.ceil(height * 0.5);
				case PYRAMID: return bottomY + 2;
				default: return bottomY + height - 1;
			}
		}
		/** @return the first Y position above the roof at the given column */
		public int getRoofTop(int blockX, int blockZ, int surfaceY)
		{
			int bottomY = this.onSurface ? surfaceY : this.minY;
			int top = bottomY + (this.maxY - this.minY) + 1;
			int wallTop = this.getWallTop(surfaceY);
			
			int xEdgeDistance = Math.min(blockX - this.minX, this.maxX - blockX);
			int zEdgeDistance = Math.min(blockZ - this.minZ, this.maxZ - blockZ);
			switch (this.roof)
			{
				case GABLE:
				{
					// slopes down to the longer sides
					boolean longerInX = (this.maxX - this.minX) >= (this.maxZ - this.minZ);
					return Math.min(wallTop + 1 + (longerInX ? zEdgeDistance : xEdgeDistance), top);
				}
				case PYRAMID:
					return Math.min(wallTop + 1 + Math.min(xEdgeDistance, zEdgeDistance), top);
				default:
					return top;
			}
		}
	}
	
	//endregion
	
	
	
}

#endif
