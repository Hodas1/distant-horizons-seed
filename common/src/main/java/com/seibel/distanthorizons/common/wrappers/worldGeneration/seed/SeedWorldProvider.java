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

import com.seibel.distanthorizons.core.wrapperInterfaces.worldGeneration.ISeedWorldProvider;

#if MC_VER < MC_1_20_1

import com.seibel.distanthorizons.core.generation.seedterrain.ISeedTerrain;
import com.seibel.distanthorizons.core.wrapperInterfaces.world.IClientLevelWrapper;
import com.seibel.distanthorizons.core.wrapperInterfaces.world.IServerLevelWrapper;

/** only supported on MC 1.20.1 and newer */
public class SeedWorldProvider implements ISeedWorldProvider
{
	public static final SeedWorldProvider INSTANCE = new SeedWorldProvider();
	
	@Override
	public boolean hasSeedFor(IClientLevelWrapper clientLevelWrapper) { return false; }
	@Override
	public IServerLevelWrapper getOrCreateServerLevel(IClientLevelWrapper clientLevelWrapper) { throw new UnsupportedOperationException(); }
	@Override
	public ISeedTerrain createSeedTerrain(IClientLevelWrapper clientLevelWrapper, java.io.File saveFolder) { return null; }
	@Override
	public int getMaxConcurrentTasks() { return 1; }
	@Override
	public boolean isPausedByLowFps() { return false; }
	@Override
	public int getMinFps() { return 0; }
	@Override
	public int getMaxDetailedDistanceInBlocks() { return -1; }
	@Override
	public void closeAll() { }
}

#else

#if (MC_VER == MC_1_21_1 || MC_VER == MC_1_21_11 || MC_VER >= MC_26_2_0)
import com.seibel.distanthorizons.common.wrappers.world.ServerLevelWrapper;
import net.minecraft.server.level.ServerLevel;
#endif
import com.mojang.blaze3d.platform.Monitor;
import com.seibel.distanthorizons.core.api.internal.ClientApi;
import com.seibel.distanthorizons.core.config.Config;
import com.seibel.distanthorizons.core.enums.MinecraftTextFormat;
import com.seibel.distanthorizons.core.logging.DhLogger;
import com.seibel.distanthorizons.core.logging.DhLoggerBuilder;
import com.mojang.datafixers.util.Pair;
import com.seibel.distanthorizons.core.generation.seedterrain.ISeedStructureFinder;
import com.seibel.distanthorizons.core.generation.seedterrain.ISeedTerrain;
import com.seibel.distanthorizons.core.generation.seedterrain.SeedBiomeTable;
import com.seibel.distanthorizons.core.generation.seedterrain.SeedBuilding;
import com.seibel.distanthorizons.core.generation.seedterrain.SeedNether;
import com.seibel.distanthorizons.core.generation.seedterrain.SeedNetherSolver;
import com.seibel.distanthorizons.core.generation.seedterrain.SeedSurface;
import com.seibel.distanthorizons.core.generation.seedterrain.SeedTerrain;
import com.seibel.distanthorizons.core.generation.seedterrain.SeedTerrainSolver;
import com.seibel.distanthorizons.core.render.CameraZoom;
import com.seibel.distanthorizons.core.render.PlayerMotion;
import com.seibel.distanthorizons.core.util.WorldGenUtil;
import com.seibel.distanthorizons.core.wrapperInterfaces.world.IClientLevelWrapper;
import com.seibel.distanthorizons.core.wrapperInterfaces.world.IServerLevelWrapper;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.MultiNoiseBiomeSourceParameterList;
import net.minecraft.world.level.levelgen.WorldOptions;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalLong;
import java.util.WeakHashMap;

/**
 * Reads the seeds from a text file and creates a {@link SeedGhostServer} when one of them
 * matches the server the player is connected to. <br>
 * Servers send a hash of their seed to every client, so a wrong seed is never used. 
 * (MC 26.4 and newer: see {@link SeedMatcher})
 */
public class SeedWorldProvider implements ISeedWorldProvider
{
	private static final DhLogger LOGGER = new DhLoggerBuilder().build();
	
	public static final SeedWorldProvider INSTANCE = new SeedWorldProvider();
	
	private static final String CONFIG_FILE_NAME = "DistantHorizons-seeds.txt";
	/** used by older versions of this file, these are in the settings menu now */
	private static final String[] OLD_KEYS = { "max_tasks", "detailed_radius_chunks" };
	
	/** don't use 100%, otherwise the smallest drop would stop generating */
	private static final double MAX_PERCENT_OF_FPS_LIMIT = 0.9;
	/** the FPS is only measured once per second */
	private static final long FPS_RECOVER_TIME_IN_MS = 1_500L;
	
	private volatile boolean pausedByLowFps = false;
	private volatile long lastLowFpsMs = 0L;
	private volatile double lastLowFpsLimit = 0.0;
	
	/** in blocks, small movements like being pushed don't count */
	private static final double STANDING_STILL_DISTANCE = 0.5;
	private static final long STANDING_STILL_TIME_IN_MS = 1_000L;
	private final Object standingStillLock = new Object();
	private double lastStillX = 0.0;
	private double lastStillY = 0.0;
	private double lastStillZ = 0.0;
	private long lastMoveMs = 0L;
	
	#if (MC_VER == MC_1_21_1 || MC_VER == MC_1_21_11 || MC_VER >= MC_26_2_0)
	/** null until terrain needs to be generated */
	@Nullable
	private SeedGhostServer ghostServer = null;
	#endif
	
	
	
	private SeedWorldProvider() { }
	
	
	
	//=======//
	// seeds //
	//=======//
	//region
	
	@Override
	public boolean hasSeedFor(@NotNull IClientLevelWrapper clientLevelWrapper)
	{
		try
		{
			return this.findSeed(clientLevelWrapper).isPresent();
		}
		catch (Exception e)
		{
			LOGGER.error("Unable to read the seeds from ["+CONFIG_FILE_NAME+"], error: ["+e.getMessage()+"].", e);
			return false;
		}
	}
	private OptionalLong findSeed(IClientLevelWrapper clientLevelWrapper) throws IOException
	{
		if (!isVanillaDimension(getDimension(clientLevelWrapper)))
		{
			return OptionalLong.empty();
		}
		
		ServerSeed serverSeed = this.getServerSeed();
		if (serverSeed.terrainSeed != null)
		{
			return serverSeed.terrainSeed;
		}
		if (serverSeed.foundSeed.isPresent())
		{
			// the Overworld wasn't visited yet
			return serverSeed.foundSeed;
		}
		
		#if MC_VER <= MC_26_3_0
		long levelHashedSeed = clientLevelWrapper.getHashedSeed();
		for (long seed : this.readConfig())
		{
			if (BiomeManager.obfuscateSeed(seed) == levelHashedSeed)
			{
				serverSeed.hashedSeed = OptionalLong.of(seed);
				return serverSeed.hashedSeed;
			}
		}
		#endif
		return OptionalLong.empty();
	}
	
	/** What is known about the server the player is connected to, all of its dimensions use the same seed. */
	private static class ServerSeed
	{
		/** 
		 * The seed with the same terrain as the Overworld, empty if there is none. <br> 
		 * null if the terrain wasn't compared, up to MC 26.3 that's only done for {@link ServerSeed#foundSeed}.
		 */
		@Nullable
		volatile OptionalLong terrainSeed = null;
		/** from {@link SeedFinder}, the terrain can still be different if the server has its own world generation */
		volatile OptionalLong foundSeed = OptionalLong.empty();
		/** only used up to MC 26.3, a seed with the same hash as the server's */
		volatile OptionalLong hashedSeed = OptionalLong.empty();
		
		/** true if the player didn't have {@link ServerSeed#foundSeed} yet */
		boolean isNewSeed = false;
		
		/** weak since levels keep their connection, otherwise neither of them could be garbage collected */
		WeakReference<ClientLevel> searchLevelRef = new WeakReference<>(null);
		boolean isSearching = false;
		List<Long> knownSeeds = Collections.emptyList();
	}
	private final Map<ClientPacketListener, ServerSeed> serverSeedByConnection = Collections.synchronizedMap(new WeakHashMap<>());
	private ServerSeed getServerSeed()
	{
		ClientPacketListener connection = Minecraft.getInstance().getConnection();
		return (connection != null) 
			? this.serverSeedByConnection.computeIfAbsent(connection, (newConnection) -> new ServerSeed()) 
			: new ServerSeed();
	}
	
	@Override
	public OptionalLong getCurrentSeed()
	{
		IntegratedServer singleplayerServer = Minecraft.getInstance().getSingleplayerServer();
		if (singleplayerServer != null)
		{
			return (singleplayerServer.overworld() != null) 
				? OptionalLong.of(singleplayerServer.overworld().getSeed()) 
				: OptionalLong.empty();
		}
		
		ServerSeed serverSeed = this.getServerSeed();
		OptionalLong terrainSeed = serverSeed.terrainSeed;
		return serverSeed.foundSeed.isPresent() ? serverSeed.foundSeed
			: (terrainSeed != null && terrainSeed.isPresent()) ? terrainSeed
			: serverSeed.hashedSeed;
	}
	
	#if (MC_VER == MC_1_21_1 || MC_VER == MC_1_21_11 || MC_VER >= MC_26_2_0)
	private final SeedFinder seedFinder = new SeedFinder();
	@Nullable
	private SeedMatcher seedMatcher = null;
	
	@Override
	public boolean isSeedCheckDone(@NotNull IClientLevelWrapper clientLevelWrapper)
	{
		ServerSeed serverSeed = this.getServerSeed();
		if (serverSeed.terrainSeed != null
			#if MC_VER <= MC_26_3_0
			// for the others the hash is compared
			|| !serverSeed.foundSeed.isPresent()
			#endif
			// the terrain of the other dimensions isn't compared, but the seed is still known after changing the dimension
			|| getDimension(clientLevelWrapper) != Level.OVERWORLD)
		{
			return true;
		}
		
		try
		{
			ClientLevel level = (ClientLevel) clientLevelWrapper.getWrappedMcObject();
			if (this.seedMatcher == null || this.seedMatcher.getLevel() != level)
			{
				boolean isFoundSeed = serverSeed.foundSeed.isPresent();
				List<Long> seeds = isFoundSeed ? Collections.singletonList(serverSeed.foundSeed.getAsLong()) : this.readConfig();
				if (seeds.isEmpty())
				{
					serverSeed.terrainSeed = OptionalLong.empty();
					return true;
				}
				this.seedMatcher = new SeedMatcher(level, seeds, isFoundSeed, new SeedBiomeTable(createBiomeBoxes()), SeedWorldProvider::openGameFile);
			}
			
			if (!this.seedMatcher.update())
			{
				return false;
			}
			serverSeed.terrainSeed = this.seedMatcher.getSeed();
			
			if (serverSeed.isNewSeed && !serverSeed.terrainSeed.isPresent())
			{
				LOGGER.info("This server has its own world generation, its seed won't be used.");
				this.disableInConfig(serverSeed.foundSeed.getAsLong());
			}
		}
		catch (Exception e)
		{
			LOGGER.error("Unable to find out if one of the seeds from ["+CONFIG_FILE_NAME+"] matches, error: ["+e.getMessage()+"].", e);
			serverSeed.terrainSeed = OptionalLong.empty();
		}
		this.seedMatcher = null;
		return true;
	}
	
	@Override
	public boolean updateSeedSearch(@NotNull IClientLevelWrapper clientLevelWrapper)
	{
		Minecraft minecraft = Minecraft.getInstance();
		ClientLevel level = (ClientLevel) clientLevelWrapper.getWrappedMcObject();
		if (minecraft.level != level 
			|| minecraft.getConnection() == null 
			|| minecraft.getSingleplayerServer() != null)
		{
			return false;
		}
		
		ServerSeed serverSeed = this.getServerSeed();
		try
		{
			if (serverSeed.searchLevelRef.get() != level)
			{
				serverSeed.searchLevelRef = new WeakReference<>(level);
				serverSeed.knownSeeds = this.readConfig();
				serverSeed.isSearching = !serverSeed.foundSeed.isPresent() 
					&& isVanillaDimension(level.dimension()) 
					&& !this.findSeed(clientLevelWrapper).isPresent();
			}
			if (!serverSeed.isSearching || !Config.Client.SeedTerrain.findServerSeed.get())
			{
				this.seedFinder.stop();
				return false;
			}
			
			#if MC_VER <= MC_26_3_0
			long levelHashedSeed = clientLevelWrapper.getHashedSeed();
			OptionalLong seed = this.seedFinder.update(level, Collections.emptyList(), (possibleSeed) -> BiomeManager.obfuscateSeed(possibleSeed) == levelHashedSeed);
			#else
			OptionalLong seed = this.seedFinder.update(level, serverSeed.knownSeeds, /*isSeed*/ null);
			#endif
			if (!seed.isPresent())
			{
				return false;
			}
			
			
			serverSeed.isSearching = false;
			serverSeed.foundSeed = seed;
			// has to be compared (again)
			serverSeed.terrainSeed = null;
			serverSeed.isNewSeed = !serverSeed.knownSeeds.contains(seed.getAsLong());
			if (serverSeed.isNewSeed)
			{
				ClientApi.INSTANCE.queueFastChatMessage("Distant Horizons: Found the seed of this server, type "+MinecraftTextFormat.YELLOW+"/seed"+MinecraftTextFormat.CLEAR_FORMATTING+" to see it.");
				this.addToConfig(seed.getAsLong());
			}
			return true;
		}
		catch (Exception e)
		{
			LOGGER.error("Unable to look for the seed of this server, error: ["+e.getMessage()+"].", e);
			serverSeed.isSearching = false;
			return false;
		}
	}
	#endif
	
	private static ResourceKey<Level> getDimension(IClientLevelWrapper clientLevelWrapper)
	{ return ((ClientLevel) clientLevelWrapper.getWrappedMcObject()).dimension(); }
	private static boolean isVanillaDimension(ResourceKey<Level> dimension)
	{ 
		#if MC_VER >= MC_26_3_0
		return dimension == Level.OVERWORLD || dimension == Level.NETHER || dimension == Level.END;
		#else
		// the others need DhRoughSurfaceGenerator
		return dimension == Level.OVERWORLD || dimension == Level.NETHER;
		#endif
	}
	
	/** null if the server didn't provide its seed */
	@Nullable
	private volatile Long serverSeed = null;
	@Override
	public void setServerSeed(long seed) { this.serverSeed = seed; }
	
	private static Path getConfigPath() { return Minecraft.getInstance().gameDirectory.toPath().resolve("config").resolve(CONFIG_FILE_NAME); }
	private List<Long> readConfig() throws IOException
	{
		Path configPath = getConfigPath();
		if (!Files.exists(configPath))
		{
			Files.createDirectories(configPath.getParent());
			Files.write(configPath, DEFAULT_CONFIG.getBytes(StandardCharsets.UTF_8));
		}
		
		
		ArrayList<Long> seeds = new ArrayList<>();
		Long serverSeed = this.serverSeed;
		if (serverSeed != null)
		{
			seeds.add(serverSeed);
		}
		for (String line : Files.readAllLines(configPath, StandardCharsets.UTF_8))
		{
			line = line.trim();
			if (line.isEmpty() || line.startsWith("#"))
			{
				continue;
			}
			
			if (line.startsWith(OLD_KEYS[0]) || line.startsWith(OLD_KEYS[1]))
			{
				continue;
			}
			
			// same logic as the "create world" screen, so text seeds work as well
			WorldOptions.parseSeed(line).ifPresent(seeds::add);
		}
		return seeds;
	}
	#if (MC_VER == MC_1_21_1 || MC_VER == MC_1_21_11 || MC_VER >= MC_26_2_0)
	private void addToConfig(long seed)
	{
		try
		{
			// may not exist yet
			this.readConfig();
			
			Path configPath = getConfigPath();
			String oldText = new String(Files.readAllBytes(configPath), StandardCharsets.UTF_8);
			String serverName = SeedFinder.getServerName().replaceAll("\\s+", " ");
			String newText = (oldText.isEmpty() || oldText.endsWith("\n") ? "" : "\n")
				+ "# Found automatically on " + serverName + "\n"
				+ seed + "\n";
			Files.write(configPath, newText.getBytes(StandardCharsets.UTF_8), StandardOpenOption.APPEND);
		}
		catch (IOException e)
		{
			// can still be used until the player disconnects
			LOGGER.error("Unable to save the seed of this server to ["+CONFIG_FILE_NAME+"], error: ["+e.getMessage()+"].", e);
		}
	}
	/** Keeps the seed in the file, but as a comment. */
	private void disableInConfig(long seed) throws IOException
	{
		Path configPath = getConfigPath();
		List<String> lines = Files.readAllLines(configPath, StandardCharsets.UTF_8);
		lines.replaceAll((line) -> line.trim().equals(Long.toString(seed)) 
			? "# not used, this server has a different world generation: " + seed 
			: line);
		Files.write(configPath, lines, StandardCharsets.UTF_8);
	}
	#endif
	
	private static final String DEFAULT_CONFIG = ""
		+ "# Distant Horizons - seed generation for multiplayer\n"
		+ "#\n"
		+ "# Write one world seed per line (the number shown by /seed).\n"
		+ "# When you join a server that uses one of these seeds, the terrain you haven't\n"
		+ "# explored yet is generated on this computer and shown in the distance.\n"
		+ "# Other servers aren't affected.\n"
		+ "#\n"
		+ "# Everything else is in the game: Options -> Distant Horizons -> Seed Terrain & Zoom\n"
		+ "\n";
	
	//endregion
	
	
	
	//=============//
	// performance //
	//=============//
	//region
	
	@Override
	public int getMaxConcurrentTasks()
	{
		if (this.isPausedByLowFps())
		{
			return 0;
		}
		
		// a single task can't keep up with a flying player
		boolean movingFast = PlayerMotion.getCurrent().blocksPerSecond > FAST_BLOCKS_PER_SECOND;
		return Config.Client.SeedTerrain.maxTasks.get() + (movingFast ? 1 : 0);
	}
	/** faster than sprinting */
	private static final double FAST_BLOCKS_PER_SECOND = 12.0;
	
	@Override
	public boolean isPausedByLowFps()
	{
		int minFps = this.getMinFps();
		if (minFps <= 0)
		{
			this.pausedByLowFps = false;
			return false;
		}
		
		// The game lowers its own limit when the player is AFK, in a menu, or if VSync is on.
		// That doesn't mean the computer is struggling.
		Minecraft minecraft = Minecraft.getInstance();
		double fpsLimit = #if MC_VER < MC_1_21_3 minecraft.options.framerateLimit().get() #else minecraft.getFramerateLimitTracker().getFramerateLimit() #endif;
		if (minecraft.options.enableVsync().get())
		{
			fpsLimit = Math.min(fpsLimit, getRefreshRate(minecraft));
		}
		double lowFps = Math.min(minFps, fpsLimit * MAX_PERCENT_OF_FPS_LIMIT);
		
		// don't wait if the FPS is only good enough because the player just stopped or zoomed in
		if (lowFps < this.lastLowFpsLimit)
		{
			this.lastLowFpsMs = 0L;
		}
		this.lastLowFpsLimit = lowFps;
		
		long nowMs = System.currentTimeMillis();
		if (minecraft.getFps() < lowFps)
		{
			this.lastLowFpsMs = nowMs;
			this.pausedByLowFps = true;
		}
		else if (nowMs - this.lastLowFpsMs > FPS_RECOVER_TIME_IN_MS)
		{
			this.pausedByLowFps = false;
		}
		return this.pausedByLowFps;
	}
	
	@Override
	public int getMinFps()
	{
		Minecraft minecraft = Minecraft.getInstance();
		boolean standingStill = this.isStandingStill(minecraft);
		if (CameraZoom.INSTANCE.magnification > CameraZoom.NOT_ZOOMED_MAGNIFICATION)
		{
			return Config.Client.SeedTerrain.minFpsZoomed.get();
		}
		return standingStill
			? Config.Client.SeedTerrain.minFpsStandingStill.get()
			: Config.Client.SeedTerrain.minFps.get();
	}
	/** looking around doesn't count as moving */
	private boolean isStandingStill(Minecraft minecraft)
	{
		Entity camera = minecraft.getCameraEntity();
		if (camera == null)
		{
			return false;
		}
		
		// has its own lock since creating the hidden world takes seconds, and the game would freeze until that's done
		synchronized (this.standingStillLock)
		{
			long nowMs = System.currentTimeMillis();
			double x = camera.getX();
			double y = camera.getY();
			double z = camera.getZ();
			double xDiff = x - this.lastStillX;
			double yDiff = y - this.lastStillY;
			double zDiff = z - this.lastStillZ;
			if ((xDiff * xDiff) + (yDiff * yDiff) + (zDiff * zDiff) > STANDING_STILL_DISTANCE * STANDING_STILL_DISTANCE)
			{
				this.lastStillX = x;
				this.lastStillY = y;
				this.lastStillZ = z;
				this.lastMoveMs = nowMs;
			}
			return nowMs - this.lastMoveMs > STANDING_STILL_TIME_IN_MS;
		}
	}
	
	private static double getRefreshRate(Minecraft minecraft)
	{
		try
		{
			Monitor monitor = minecraft.getWindow().findBestMonitor();
			float refreshRate = (monitor != null) ? monitor.#if MC_VER <= MC_1_21_11 getCurrentMode() #else currentMode() #endif .getRefreshRate() : 0f;
			return (refreshRate > 0f) ? refreshRate : Double.MAX_VALUE;
		}
		catch (Exception e)
		{
			// the monitor may have been disconnected
			return Double.MAX_VALUE;
		}
	}
	
	@Override
	public int getMaxDetailedDistanceInBlocks() { return Config.Client.SeedTerrain.detailedDistanceInChunks.get() * 16; }
	
	//endregion
	
	
	
	//========//
	// levels //
	//========//
	//region
	
	@Override
	public boolean canGenerateFully() { return #if (MC_VER == MC_1_21_1 || MC_VER == MC_1_21_11 || MC_VER >= MC_26_2_0) true #else false #endif; }
	
	#if !(MC_VER == MC_1_21_1 || MC_VER == MC_1_21_11 || MC_VER >= MC_26_2_0)
	@Override
	@NotNull
	public IServerLevelWrapper getOrCreateServerLevel(@NotNull IClientLevelWrapper clientLevelWrapper)
	{ throw new UnsupportedOperationException("The hidden seed world isn't supported on this version."); }
	#else
	@Override
	@NotNull
	public synchronized IServerLevelWrapper getOrCreateServerLevel(@NotNull IClientLevelWrapper clientLevelWrapper) throws Exception
	{
		long seed = this.findSeed(clientLevelWrapper)
			.orElseThrow(() -> new IllegalStateException("No matching seed configured."));
		
		if (this.ghostServer != null
			&& this.ghostServer.getSeed() != seed)
		{
			this.closeGhostServer();
		}
		if (this.ghostServer == null)
		{
			this.ghostServer = SeedGhostServer.create(seed);
		}
		
		
		ServerLevel ghostLevel = this.ghostServer.getOrCreateLevel(getDimension(clientLevelWrapper));
		
		// a server with custom world generation could use the same seed with a different height
		ClientLevel clientLevel = (ClientLevel) clientLevelWrapper.getWrappedMcObject();
		if (#if MC_VER < MC_1_21_3 ghostLevel.getMinBuildHeight() != clientLevel.getMinBuildHeight() #else ghostLevel.getMinY() != clientLevel.getMinY() #endif
			|| ghostLevel.getHeight() != clientLevel.getHeight())
		{
			throw new IllegalStateException("The server's world height doesn't match vanilla's, it probably uses custom world generation.");
		}
		
		WorldGenUtil.seedForestChecker = new SeedForests(ghostLevel);
		return ServerLevelWrapper.getWrapper(ghostLevel);
	}
	#endif
	
	@Override
	@Nullable
	public ISeedTerrain createSeedTerrain(@NotNull IClientLevelWrapper clientLevelWrapper, @NotNull File saveFolder)
	{
		// the End uses a different formula
		ResourceKey<Level> dimension = getDimension(clientLevelWrapper);
		if (dimension != Level.OVERWORLD && dimension != Level.NETHER)
		{
			return null;
		}
		ClientLevel clientLevel = (ClientLevel) clientLevelWrapper.getWrappedMcObject();
		int minY = #if MC_VER < MC_1_21_3 clientLevel.getMinBuildHeight() #else clientLevel.getMinY() #endif;
		if (dimension == Level.NETHER)
		{
			return this.createSeedNether(clientLevelWrapper, minY, clientLevel.getHeight());
		}
		if (minY != SeedTerrainSolver.MIN_Y
			|| minY + clientLevel.getHeight() != SeedTerrainSolver.MAX_Y)
		{
			LOGGER.info("Distant terrain can't be calculated from the seed because the world has a different height than vanilla's.");
			return null;
		}
		
		try
		{
			long seed = this.findSeed(clientLevelWrapper)
				.orElseThrow(() -> new IllegalStateException("No matching seed configured."));
			long startMs = System.currentTimeMillis();
			SeedTerrainSolver solver = new SeedTerrainSolver(seed, SeedWorldProvider::openGameFile);
			SeedBiomeTable biomeTable = new SeedBiomeTable(createBiomeBoxes());
			SeedTerrain terrain = new SeedTerrain(clientLevelWrapper, seed, solver, biomeTable, 
				#if (MC_VER == MC_1_21_1 || MC_VER == MC_1_21_11 || MC_VER >= MC_26_2_0) new GhostStructureFinder(clientLevelWrapper, new SeedSurface(solver, biomeTable)) #else /*structures*/ null #endif,
				saveFolder);
			LOGGER.info("Distant terrain will be calculated directly from the seed, prepared in ["+(System.currentTimeMillis() - startMs)+"] ms.");
			return terrain;
		}
		catch (Exception e)
		{
			LOGGER.error("Unable to calculate terrain directly from the seed, the slower generator will be used instead. Error: ["+e.getMessage()+"].", e);
			return null;
		}
	}
	@Nullable
	private ISeedTerrain createSeedNether(IClientLevelWrapper clientLevelWrapper, int minY, int height)
	{
		if (minY != 0 || height < SeedNetherSolver.TOP_Y)
		{
			LOGGER.info("The Nether can't be calculated from the seed because it has a different height than vanilla's.");
			return null;
		}
		
		try
		{
			long seed = this.findSeed(clientLevelWrapper)
				.orElseThrow(() -> new IllegalStateException("No matching seed configured."));
			ISeedTerrain terrain = new SeedNether(clientLevelWrapper, seed, SeedNetherSolver.create(seed, SeedWorldProvider::openGameFile));
			LOGGER.info("The Nether will be calculated directly from the seed.");
			return terrain;
		}
		catch (Exception e)
		{
			LOGGER.error("Unable to calculate the Nether directly from the seed, the slower generator will be used instead. Error: ["+e.getMessage()+"].", e);
			return null;
		}
	}
	#if (MC_VER == MC_1_21_1 || MC_VER == MC_1_21_11 || MC_VER >= MC_26_2_0)
	/** Starting the ghost server takes a while, so it's only done once the first structure is needed. */
	private static class GhostStructureFinder implements ISeedStructureFinder
	{
		private final IClientLevelWrapper clientLevelWrapper;
		private final SeedSurface surface;
		@Nullable
		private SeedStructures structures = null;
		
		private GhostStructureFinder(IClientLevelWrapper clientLevelWrapper, SeedSurface surface) 
		{ 
			this.clientLevelWrapper = clientLevelWrapper; 
			this.surface = surface;
		}
		
		@Override
		public List<SeedBuilding> getBuildings(int minBlockX, int minBlockZ, int blockWidth) throws Exception
		{
			if (this.structures == null)
			{
				IServerLevelWrapper ghostLevel = INSTANCE.getOrCreateServerLevel(this.clientLevelWrapper);
				this.structures = Objects.requireNonNull(SeedGhostServer.getStructuresOrNull((ServerLevel) ghostLevel.getWrappedMcObject()));
			}
			return this.structures.getBuildings(minBlockX, minBlockZ, blockWidth, this.surface);
		}
	}
	#endif
	/** @param path inside of vanilla's world generation data */
	@Nullable
	static InputStream openGameFile(String path) { return Minecraft.class.getResourceAsStream("/data/minecraft/worldgen/" + path); }
	
	/** Where Minecraft places each surface biome. */
	private static List<SeedBiomeTable.Box> createBiomeBoxes()
	{
		ArrayList<SeedBiomeTable.Box> boxes = new ArrayList<>();
		Climate.ParameterList<ResourceKey<Biome>> parameters = MultiNoiseBiomeSourceParameterList.knownPresets().get(MultiNoiseBiomeSourceParameterList.Preset.OVERWORLD);
		for (Pair<Climate.ParameterPoint, ResourceKey<Biome>> pair : parameters.values())
		{
			Climate.ParameterPoint point = pair.getFirst();
			if (point.depth().min() > 0 || point.depth().max() < 0)
			{
				// underground
				continue;
			}
			boxes.add(new SeedBiomeTable.Box(
				pair.getSecond()#if MC_VER <= MC_1_21_10 .location() #else .identifier() #endif .toString(),
				new long[] {
					point.temperature().min(), point.temperature().max(),
					point.humidity().min(), point.humidity().max(),
					point.continentalness().min(), point.continentalness().max(),
					point.erosion().min(), point.erosion().max(),
					point.weirdness().min(), point.weirdness().max()
				}));
		}
		return boxes;
	}
	
	@Override
	public synchronized void closeAll()
	{
		#if (MC_VER == MC_1_21_1 || MC_VER == MC_1_21_11 || MC_VER >= MC_26_2_0)
		this.seedFinder.stop();
		#endif
		// the next server may use another seed
		this.serverSeed = null;
		this.closeGhostServer();
	}
	
	private synchronized void closeGhostServer()
	{
		#if (MC_VER == MC_1_21_1 || MC_VER == MC_1_21_11 || MC_VER >= MC_26_2_0)
		if (this.ghostServer != null)
		{
			WorldGenUtil.seedForestChecker = null;
			this.ghostServer.closeGhost();
			this.ghostServer = null;
		}
		#endif
	}
	
	//endregion
	
}

#endif
