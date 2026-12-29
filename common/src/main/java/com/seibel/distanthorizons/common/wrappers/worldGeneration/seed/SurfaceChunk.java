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

/** only supported on MC 1.21.1, 1.21.11, 26.2, and newer */
public class SurfaceChunk { }

#else

import it.unimi.dsi.fastutil.objects.ObjectArraySet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
#if MC_VER > MC_1_21_1
import net.minecraft.world.level.chunk.PalettedContainerFactory;
import net.minecraft.world.level.chunk.Strategy;
#endif
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import org.jetbrains.annotations.Nullable;

/**
 * Only the terrain near the surface is calculated, everything below is filled with stone. <br><br>
 * 
 * Most of the time needed for a chunk is spent on caves and ores that can't be seen from outside. 
 * The visible part is the same as in a normal chunk.
 * 
 * @see SeedSurfaceRules
 */
public class SurfaceChunk extends ProtoChunk
{
	private static final int SEA_LEVEL = 63;
	/** how much is calculated below the ground (or the sea level), needed for the entrances of caves */
	private static final int DEPTH_IN_BLOCKS = 32;
	/** how much is calculated above the ground, structures can change the terrain a bit */
	private static final int AIR_IN_BLOCKS = 24;
	private static final int TALL_BIOME_AIR_IN_BLOCKS = 96;
	/** Minecraft calculates the terrain in steps of this size */
	private static final int CELL_HEIGHT = 8;
	
	private static final BlockState AIR = Blocks.AIR.defaultBlockState();
	/** never changed by caves or the surface, so it's used for everything that isn't calculated */
	private static final BlockState UNKNOWN = Blocks.BEDROCK.defaultBlockState();
	private static final BlockState STONE = Blocks.STONE.defaultBlockState();
	private static final BlockState DEEPSLATE = Blocks.DEEPSLATE.defaultBlockState();
	#if MC_VER > MC_1_21_1
	private static final Strategy<BlockState> BLOCK_STRATEGY = Strategy.createForBlockStates(Block.BLOCK_STATE_REGISTRY);
	#endif
	
	
	/** null if the whole chunk should be calculated */
	@Nullable
	private final SeedSurfaceRules rules;
	/** null if the whole chunk is calculated */
	@Nullable
	private VisibleHeight visibleHeight = null;
	private boolean generatingTerrain = false;
	private boolean generatingCaves = false;
	
	
	
	//=============//
	// constructor //
	//=============//
	//region
	
	/** @return null if the level isn't generated from a seed for a different server */
	@Nullable
	public static SurfaceChunk createOrNull(ServerLevel level, ChunkPos pos)
	{ return (level.getServer() instanceof SeedGhostServer) ? new SurfaceChunk(level, pos) : null; }
	
	private SurfaceChunk(ServerLevel level, ChunkPos pos)
	{
		super(
			pos, UpgradeData.EMPTY, 
			// asking the level for its height is a lot slower, and that's done for every block 
			LevelHeightAccessor.create(#if MC_VER <= MC_1_21_1 level.getMinBuildHeight() #else level.getMinY() #endif, level.getHeight()), 
			#if MC_VER <= MC_1_21_1 
			level.registryAccess().registryOrThrow(Registries.BIOME),
			#else 
			PalettedContainerFactory.create(level.registryAccess()),
			#endif
			null);
		
		this.rules = SeedGhostServer.getSurfaceRulesOrNull(level);
	}
	
	//endregion
	
	
	
	//============//
	// generation //
	//============//
	//region
	
	/** Must be called before the terrain is calculated, but after the biomes. */
	public static void onTerrainStart(ChunkAccess chunk)
	{
		if (chunk instanceof SurfaceChunk)
		{
			((SurfaceChunk) chunk).chooseVisibleHeight();
		}
	}
	private void chooseVisibleHeight()
	{
		if (this.rules == null)
		{
			return;
		}
		
		
		ObjectArraySet<Holder<Biome>> biomes = new ObjectArraySet<>();
		for (LevelChunkSection section : this.sections)
		{
			section.getBiomes().getAll(biomes::add);
		}
		
		int airInBlocks = AIR_IN_BLOCKS;
		for (Holder<Biome> biome : biomes)
		{
			if (SeedSurfaceRules.hasVisibleCaves(biome))
			{
				return;
			}
			if (SeedSurfaceRules.isTall(biome))
			{
				airInBlocks = TALL_BIOME_AIR_IN_BLOCKS;
			}
		}
		
		
		int worldMinY = #if MC_VER <= MC_1_21_1 this.getMinBuildHeight() #else this.getMinY() #endif;
		int worldTopY = worldMinY + this.getHeight();
		float[] ground = this.rules.getGroundRange(this.chunkPos.getMinBlockX(), this.chunkPos.getMinBlockZ());
		
		int minY = (int) Math.min(ground[0], SEA_LEVEL) - DEPTH_IN_BLOCKS;
		minY = Math.max(Math.floorDiv(minY, SectionPos.SECTION_SIZE) * SectionPos.SECTION_SIZE, worldMinY);
		int topY = (int) Math.max(ground[1], SEA_LEVEL) + airInBlocks;
		topY = Math.min((Math.floorDiv(topY, CELL_HEIGHT) + 1) * CELL_HEIGHT, worldTopY);
		
		this.visibleHeight = new VisibleHeight(minY, topY, this.levelHeightAccessor);
		this.generatingTerrain = true;
		#if MC_VER <= MC_26_2_0
		// already created for the biomes, but for the full height
		this.noiseChunk = null;
		#endif
	}
	
	/** 
	 * The terrain has to be calculated again if this returns true. <br>
	 * Rare, happens if a cave goes straight down from the surface or if something is taller than expected.
	 */
	public static boolean needsFullHeight(ChunkAccess chunk)
	{ return chunk instanceof SurfaceChunk && ((SurfaceChunk) chunk).switchToFullHeightIfNeeded(); }
	private boolean switchToFullHeightIfNeeded()
	{
		if (this.visibleHeight == null || !this.isTerrainCut(this.visibleHeight))
		{
			return false;
		}
		
		this.visibleHeight = null;
		this.generatingTerrain = false;
		this.generatingCaves = false;
		#if MC_VER <= MC_26_2_0
		this.noiseChunk = null;
		#endif
		this.heightmaps.clear();
		for (int i = 0; i < this.sections.length; i++)
		{
			this.sections[i] = new LevelChunkSection(createBlocks(AIR), this.sections[i].getBiomes());
		}
		return true;
	}
	private boolean isTerrainCut(VisibleHeight visibleHeight)
	{
		for (int x = 0; x < SectionPos.SECTION_SIZE; x++)
		{
			for (int z = 0; z < SectionPos.SECTION_SIZE; z++)
			{
				int y = this.getHeight(Heightmap.Types.WORLD_SURFACE_WG, x, z);
				if (y < visibleHeight.minY || y >= visibleHeight.topY - 1)
				{
					return true;
				}
			}
		}
		return false;
	}
	
	/** Minecraft would also try to remove blocks that weren't calculated */
	public static void onCavesStart(ChunkAccess chunk)
	{
		if (chunk instanceof SurfaceChunk)
		{
			((SurfaceChunk) chunk).generatingCaves = true;
		}
	}
	
	/** Must be called after the terrain's surface is done. */
	public static void onTerrainEnd(ChunkAccess chunk)
	{
		if (chunk instanceof SurfaceChunk)
		{
			((SurfaceChunk) chunk).fillGround();
		}
	}
	private void fillGround()
	{
		this.generatingTerrain = false;
		this.generatingCaves = false;
		#if MC_VER <= MC_26_2_0
		// only needed for the terrain and uses a lot of memory
		this.noiseChunk = null;
		#endif
		
		if (this.visibleHeight == null)
		{
			return;
		}
		for (int i = 0; i < this.sections.length; i++)
		{
			int sectionMinY = this.getSectionYFromSectionIndex(i) * SectionPos.SECTION_SIZE;
			if (sectionMinY >= this.visibleHeight.minY)
			{
				break;
			}
			
			// PalettedContainer.copy() can't be used here, in some versions changing the copy would also change the original
			this.sections[i] = new LevelChunkSection(createBlocks((sectionMinY >= 0) ? STONE : DEEPSLATE), this.sections[i].getBiomes());
		}
	}
	
	/** @return true if the feature is only found below the calculated terrain, so it can be skipped */
	public static boolean isHidden(ChunkAccess chunk, PlacedFeature feature)
	{
		if (!(chunk instanceof SurfaceChunk))
		{
			return false;
		}
		SurfaceChunk surfaceChunk = (SurfaceChunk) chunk;
		return surfaceChunk.visibleHeight != null && surfaceChunk.rules != null && surfaceChunk.rules.isHidden(feature);
	}
	
	//endregion
	
	
	
	//===========//
	// overrides //
	//===========//
	//region
	
	@Override
	public BlockState getBlockState(BlockPos pos)
	{
		if (this.generatingTerrain && this.visibleHeight != null)
		{
			int y = pos.getY();
			if (y < this.visibleHeight.minY 
				|| (this.generatingCaves && y >= this.visibleHeight.topY))
			{
				return UNKNOWN;
			}
		}
		return super.getBlockState(pos);
	}
	
	/** used by Minecraft to decide which part of the terrain should be calculated */
	@Override
	public LevelHeightAccessor getHeightAccessorForGeneration()
	{ return (this.visibleHeight != null) ? this.visibleHeight : super.getHeightAccessorForGeneration(); }
	
	//endregion
	
	
	
	//================//
	// helper methods //
	//================//
	//region
	
	private static PalettedContainer<BlockState> createBlocks(BlockState block)
	{
		#if MC_VER <= MC_1_21_1
		return new PalettedContainer<>(Block.BLOCK_STATE_REGISTRY, block, PalettedContainer.Strategy.SECTION_STATES);
		#else
		return new PalettedContainer<>(block, BLOCK_STRATEGY);
		#endif
	}
	
	/** the part of the world that's calculated */
	public static class VisibleHeight implements LevelHeightAccessor
	{
		private final int minY;
		/** exclusive */
		private final int topY;
		/** the position of caves depends on the real height of the world */
		public final LevelHeightAccessor fullHeight;
		
		private VisibleHeight(int minY, int topY, LevelHeightAccessor fullHeight)
		{
			this.minY = minY;
			this.topY = topY;
			this.fullHeight = fullHeight;
		}
		
		@Override
		public int getHeight() { return this.topY - this.minY; }
		@Override
		public int #if MC_VER <= MC_1_21_1 getMinBuildHeight() #else getMinY() #endif { return this.minY; }
		
	}
	
	//endregion
	
}
#endif
