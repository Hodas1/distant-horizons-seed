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

#if !(MC_VER == MC_1_21_1 || MC_VER == MC_1_21_11 || (MC_VER == MC_1_21_1 || MC_VER == MC_1_21_11 || MC_VER >= MC_26_2_0))

/** only supported on MC 1.21.1, 1.21.11, 26.2, and newer */
public class SeedStructures { }

#else

import com.seibel.distanthorizons.common.wrappers.worldGeneration.chunkFileHandling.ChunkFileReader;
import com.seibel.distanthorizons.common.wrappers.worldGeneration.step.StepStructureStart;
import com.seibel.distanthorizons.common.wrappers.block.BlockStateWrapper;
import com.seibel.distanthorizons.common.wrappers.world.ServerLevelWrapper;
import com.seibel.distanthorizons.core.generation.seedterrain.SeedBuilding;
import com.seibel.distanthorizons.core.generation.seedterrain.SeedSurface;
import com.seibel.distanthorizons.core.wrapperInterfaces.world.IServerLevelWrapper;
import com.seibel.distanthorizons.core.logging.DhLogger;
import com.seibel.distanthorizons.core.logging.DhLoggerBuilder;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
#if MC_VER <= MC_1_21_10
import net.minecraft.resources.ResourceLocation;
#else
import net.minecraft.resources.Identifier;
#endif
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece;
import net.minecraft.world.level.levelgen.structure.ScatteredFeaturePiece;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureSet;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement;
import net.minecraft.world.level.levelgen.structure.pools.StructureTemplatePool;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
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
	private final IServerLevelWrapper levelWrapper;
	/** the structures that can be seen from above */
	private final StructureGroup surfaceStructures;
	/** the structures that are also shown on rough terrain, skipping the others is a lot faster */
	private final StructureGroup farStructures;
	
	/** the chunks a structure could be in, but the biome didn't allow it */
	private final ConcurrentHashMap<Long, Boolean> emptyChunks = new ConcurrentHashMap<>();
	private final ConcurrentHashMap<Long, List<SeedBuilding>> buildingsByChunk = new ConcurrentHashMap<>();
	/** only used to find buildings, null until it's needed */
	@Nullable
	private volatile ChunkGenerator fastGenerator = null;
	private volatile boolean errorLogged = false;
	
	
	
	public SeedStructures(ServerLevel level)
	{
		this.level = level;
		this.levelWrapper = ServerLevelWrapper.getWrapper(level);
		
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
					.map((key) -> BuildingStyle.get(key #if MC_VER <= MC_1_21_10 .location() #else .identifier() #endif .getPath()) != null).orElse(false));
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
		int chunkX = chunk.getPos().#if MC_VER <= MC_1_21_11 x #else x() #endif;
		int chunkZ = chunk.getPos().#if MC_VER <= MC_1_21_11 z #else z() #endif;
		long key = toKey(chunkX, chunkZ);
		if (this.emptyChunks.containsKey(key)
			|| !this.surfaceStructures.canStartInChunk(chunkX, chunkZ))
		{
			return;
		}
		
		if (!this.createStructures(chunk, this.surfaceStructures, this.level.getChunkSource().getGenerator()))
		{
			this.emptyChunks.put(key, true);
		}
	}
	/** @return true if there's a structure */
	private boolean createStructures(ChunkAccess chunk, StructureGroup group, ChunkGenerator generator)
	{
		// structure starts can't be created by multiple threads at once
		StepStructureStart.STRUCTURE_PLACEMENT_LOCK.lock();
		try
		{
			#if MC_VER <= MC_26_2_0
			generator.createStructures(
				this.level.registryAccess(), group.state,
				this.level.structureManager(), chunk,
				this.level.getServer().getStructureManager() #if MC_VER > MC_1_21_1 , this.level.dimension() #endif);
			#elif MC_VER <= MC_26_3_0
			generator.createStructures(
				this.level.registryAccess(), group.state,
				this.level.structureManager(), chunk,
				this.level.getServer().getStructureTemplateManager(), this.level.dimension());
			#else
			generator.createStructures(
				this.level.registryAccess(), group.state,
				this.level.structureManager(), chunk,
				this.level.getServer().getStructureTemplateManager(), this.level.dimension()).join();
			#endif
			return chunk.getAllStarts().values().stream().anyMatch(SeedStructures::isValid);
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
	
	private static boolean isValid(StructureStart start)
	{
		#if MC_VER <= MC_26_3_0
		return start.isValid();
		#else
		// there are no invalid ones
		return start != null;
		#endif
	}
	
	private static long toKey(int chunkX, int chunkZ) { return (((long) chunkX) << 32) | (chunkZ & 0xFFFFFFFFL); }
	
	//endregion
	
	
	
	//===========//
	// buildings //
	//===========//
	//region
	
	/** 
	 * @param surface used to skip everything that can't exist, 
	 * 					and because looking up the height is the slowest part of creating a village.
	 * 					Null if the dimension's surface isn't known.
	 */
	public List<SeedBuilding> getBuildings(int minBlockX, int minBlockZ, int blockWidth, @Nullable SeedSurface surface)
	{
		ArrayList<SeedBuilding> buildings = new ArrayList<>();
		int minChunkX = (minBlockX >> 4) - MAX_STRUCTURE_RADIUS_IN_CHUNKS;
		int minChunkZ = (minBlockZ >> 4) - MAX_STRUCTURE_RADIUS_IN_CHUNKS;
		int maxChunkX = ((minBlockX + blockWidth - 1) >> 4) + MAX_STRUCTURE_RADIUS_IN_CHUNKS;
		int maxChunkZ = ((minBlockZ + blockWidth - 1) >> 4) + MAX_STRUCTURE_RADIUS_IN_CHUNKS;
		LongOpenHashSet chunks = this.farStructures.findPossibleChunks(minChunkX, minChunkZ, maxChunkX, maxChunkZ);
		for (LongIterator iterator = chunks.iterator(); iterator.hasNext(); )
		{
			long key = iterator.nextLong();
			for (SeedBuilding building : this.getBuildingsStartingInChunk((int) (key >> 32), (int) key, surface))
			{
				if (building.overlaps(minBlockX, minBlockZ, blockWidth))
				{
					buildings.add(building);
				}
			}
		}
		return buildings;
	}
	private List<SeedBuilding> getBuildingsStartingInChunk(int chunkX, int chunkZ, @Nullable SeedSurface surface)
	{
		long key = toKey(chunkX, chunkZ);
		List<SeedBuilding> cachedBuildings = this.buildingsByChunk.get(key);
		if (cachedBuildings != null)
		{
			return cachedBuildings;
		}
		
		if (surface != null && !this.farStructures.hasAllowedBiome(chunkX, chunkZ, surface))
		{
			this.buildingsByChunk.put(key, Collections.emptyList());
			return Collections.emptyList();
		}
		
		
		ChunkAccess chunk = ChunkFileReader.CreateProtoChunk(this.level, new ChunkPos(chunkX, chunkZ));
		this.createStructures(chunk, this.farStructures, this.getFastGenerator(surface));
		
		ArrayList<SeedBuilding> buildings = new ArrayList<>();
		for (StructureStart start : chunk.getAllStarts().values())
		{
			#if MC_VER <= MC_1_21_1
			ResourceLocation id = this.level.registryAccess().registryOrThrow(Registries.STRUCTURE).getKey(start.getStructure());
			#else
			Identifier id = this.level.registryAccess().lookupOrThrow(Registries.STRUCTURE).getKey(start.getStructure());
			#endif
			BuildingStyle style = (isValid(start) && id != null) ? BuildingStyle.get(id.getPath()) : null;
			if (style == null)
			{
				continue;
			}
			
			for (StructurePiece piece : start.getPieces())
			{
				SeedBuilding building = toBuilding(piece, style);
				if (building != null)
				{
					buildings.add(building);
				}
			}
		}
		
		List<SeedBuilding> result = buildings.isEmpty() ? Collections.emptyList() : buildings;
		this.buildingsByChunk.put(key, result);
		return result;
	}
	/** @return the normal generator if it isn't vanilla's */
	private ChunkGenerator getFastGenerator(@Nullable SeedSurface surface)
	{
		if (surface == null)
		{
			return this.level.getChunkSource().getGenerator();
		}
		if (this.fastGenerator == null)
		{
			ChunkGenerator generator = this.level.getChunkSource().getGenerator();
			this.fastGenerator = (generator instanceof NoiseBasedChunkGenerator)
				? new FastHeightGenerator((NoiseBasedChunkGenerator) generator, surface)
				: generator;
		}
		return this.fastGenerator;
	}
	@Nullable
	private SeedBuilding toBuilding(StructurePiece piece, BuildingStyle style)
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
		return new SeedBuilding(
			box.minX(), box.minY(), box.minZ(), box.maxX(), box.maxY(), box.maxZ(),
			BlockStateWrapper.fromBlockState(style.wallBlock, this.levelWrapper), BlockStateWrapper.fromBlockState(style.roofBlock, this.levelWrapper), 
			style.roof, onSurface);
	}
	
	//endregion
	
	
	
	//================//
	// helper classes //
	//================//
	//region
	
	/** 
	 * The game searches the ground from top to bottom, 
	 * using the exact height would only move a few buildings by a block. 
	 */
	public static class FastHeightGenerator extends NoiseBasedChunkGenerator
	{
		private final SeedSurface surface;
		
		private FastHeightGenerator(NoiseBasedChunkGenerator generator, SeedSurface surface)
		{
			super(generator.getBiomeSource(), generator.generatorSettings());
			this.surface = surface;
		}
		
		#if MC_VER <= MC_26_3_0
		@Override
		public int getBaseHeight(int blockX, int blockZ, Heightmap.Types type, LevelHeightAccessor heightAccessor, RandomState randomState)
		{ return this.getHeight(blockX, blockZ, type); }
		#else
		@Override
		public int getFirstFreeHeight(int blockX, int blockZ, Heightmap.Types type, LevelHeightAccessor heightAccessor, RandomState randomState)
		{ return this.getHeight(blockX, blockZ, type); }
		@Override
		public int getFirstOccupiedHeight(int blockX, int blockZ, Heightmap.Types type, LevelHeightAccessor heightAccessor, RandomState randomState)
		{ return this.getHeight(blockX, blockZ, type) - 1; }
		#endif
		
		private int getHeight(int blockX, int blockZ, Heightmap.Types type)
		{
			int groundTopY = this.surface.getGroundTopY(blockX, blockZ);
			boolean ignoreWater = (type == Heightmap.Types.OCEAN_FLOOR || type == Heightmap.Types.OCEAN_FLOOR_WG);
			return ignoreWater ? groundTopY : Math.max(groundTopY, this.getSeaLevel());
		}
	}
	
	private static class StructureGroup
	{
		public final ChunkGeneratorStructureState state;
		private final ArrayList<RandomSpreadStructurePlacement> placements = new ArrayList<>();
		private final ArrayList<StructureSet> structureSets = new ArrayList<>();
		/** in the same order as the placements, null until it's needed */
		private boolean[] @Nullable [] allowedBiomes = null;
		
		private StructureGroup(ChunkGeneratorStructureState levelState, ChunkGenerator generator, List<Holder<StructureSet>> structureSets)
		{
			this.state = ChunkGeneratorStructureState.createForFlat(
				levelState.randomState(), levelState.getLevelSeed(), #if MC_VER >= MC_26_3_0 levelState.getDimensionOrigin(), #endif
				generator.getBiomeSource(), structureSets.stream());
			for (Holder<StructureSet> structureSet : structureSets)
			{
				this.placements.add((RandomSpreadStructurePlacement) structureSet.value().placement());
				this.structureSets.add(structureSet.value());
			}
		}
		
		/** 
		 * The game would only notice an incorrect biome after it already created the first part of the structure. 
		 * @return false if none of the structures can exist in this chunk
		 */
		public boolean hasAllowedBiome(int chunkX, int chunkZ, SeedSurface surface)
		{
			if (this.allowedBiomes == null)
			{
				String[] biomeNames = surface.getBiomeNames();
				boolean[][] newAllowedBiomes = new boolean[this.placements.size()][biomeNames.length];
				for (int i = 0; i < newAllowedBiomes.length; i++)
				{
					HashSet<String> allowedNames = new HashSet<>();
					this.structureSets.get(i).structures().forEach((entry) -> 
						entry.structure().value().biomes().forEach((biome) -> 
							biome.unwrapKey().ifPresent((key) -> allowedNames.add(key #if MC_VER <= MC_1_21_10 .location() #else .identifier() #endif .toString()))));
					for (int biome = 0; biome < biomeNames.length; biome++)
					{
						newAllowedBiomes[i][biome] = allowedNames.contains(biomeNames[biome]);
					}
				}
				this.allowedBiomes = newAllowedBiomes;
			}
			
			for (int i = 0; i < this.placements.size(); i++)
			{
				if (this.placements.get(i).isStructureChunk(this.state, chunkX, chunkZ)
					&& surface.hasBiomeNear(chunkX * 16 + 8, chunkZ * 16 + 8, 16, this.allowedBiomes[i]))
				{
					return true;
				}
			}
			return false;
		}
		
		/** 
		 * The same as calling {@link StructureGroup#canStartInChunk} for the whole area. <br> 
		 * But there's at most one chunk in each of the large squares the structures are spread over, so only those are checked. 
		 */
		public LongOpenHashSet findPossibleChunks(int minChunkX, int minChunkZ, int maxChunkX, int maxChunkZ)
		{
			LongOpenHashSet chunks = new LongOpenHashSet();
			for (int i = 0; i < this.placements.size(); i++)
			{
				RandomSpreadStructurePlacement placement = this.placements.get(i);
				int spacing = placement.spacing();
				for (int squareX = Math.floorDiv(minChunkX, spacing); squareX <= Math.floorDiv(maxChunkX, spacing); squareX++)
				{
					for (int squareZ = Math.floorDiv(minChunkZ, spacing); squareZ <= Math.floorDiv(maxChunkZ, spacing); squareZ++)
					{
						ChunkPos chunkPos = placement.getPotentialStructureChunk(this.state.getLevelSeed(), squareX * spacing, squareZ * spacing);
						int chunkX = chunkPos.#if MC_VER <= MC_1_21_11 x #else x() #endif;
						int chunkZ = chunkPos.#if MC_VER <= MC_1_21_11 z #else z() #endif;
						if (chunkX >= minChunkX && chunkX <= maxChunkX
							&& chunkZ >= minChunkZ && chunkZ <= maxChunkZ
							&& placement.isStructureChunk(this.state, chunkX, chunkZ))
						{
							chunks.add(toKey(chunkX, chunkZ));
						}
					}
				}
			}
			return chunks;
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
	
	private static class BuildingStyle
	{
		public final BlockState wallBlock;
		public final BlockState roofBlock;
		public final SeedBuilding.ERoof roof;
		public final boolean alwaysOnSurface;
		
		private BuildingStyle(Block wallBlock, Block roofBlock, SeedBuilding.ERoof roof, boolean alwaysOnSurface)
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
				case "village_plains": return new BuildingStyle(Blocks.COBBLESTONE, Blocks.OAK_PLANKS, SeedBuilding.ERoof.GABLE, false);
				case "village_desert": return new BuildingStyle(Blocks.SMOOTH_SANDSTONE, Blocks.SMOOTH_SANDSTONE, SeedBuilding.ERoof.FLAT, false);
				case "village_savanna": return new BuildingStyle(Blocks.ACACIA_LOG, Blocks.ACACIA_PLANKS, SeedBuilding.ERoof.GABLE, false);
				case "village_snowy": return new BuildingStyle(Blocks.SPRUCE_PLANKS, Blocks.SNOW_BLOCK, SeedBuilding.ERoof.GABLE, false);
				case "village_taiga": return new BuildingStyle(Blocks.COBBLESTONE, Blocks.SPRUCE_PLANKS, SeedBuilding.ERoof.GABLE, false);
				case "pillager_outpost": return new BuildingStyle(Blocks.COBBLESTONE, Blocks.DARK_OAK_PLANKS, SeedBuilding.ERoof.FLAT, false);
				case "mansion": return new BuildingStyle(Blocks.DARK_OAK_PLANKS, Blocks.DARK_OAK_PLANKS, SeedBuilding.ERoof.GABLE, false);
				case "desert_pyramid": return new BuildingStyle(Blocks.SANDSTONE, Blocks.SANDSTONE, SeedBuilding.ERoof.PYRAMID, true);
				case "jungle_pyramid": return new BuildingStyle(Blocks.MOSSY_COBBLESTONE, Blocks.MOSSY_COBBLESTONE, SeedBuilding.ERoof.PYRAMID, true);
				case "swamp_hut": return new BuildingStyle(Blocks.SPRUCE_PLANKS, Blocks.SPRUCE_PLANKS, SeedBuilding.ERoof.FLAT, true);
				case "igloo": return new BuildingStyle(Blocks.SNOW_BLOCK, Blocks.SNOW_BLOCK, SeedBuilding.ERoof.FLAT, true);
				case "end_city": return new BuildingStyle(Blocks.PURPUR_BLOCK, Blocks.PURPUR_BLOCK, SeedBuilding.ERoof.FLAT, false);
				// underwater, underground, or tiny
				default: return null;
			}
		}
	}
	
	//endregion
	
	
	
}

#endif
