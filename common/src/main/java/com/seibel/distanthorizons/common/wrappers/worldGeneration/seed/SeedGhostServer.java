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
public class SeedGhostServer { }

#else

import com.mojang.authlib.services.ServicesKeySet;
import com.mojang.serialization.Lifecycle;
import com.seibel.distanthorizons.core.logging.DhLogger;
import com.seibel.distanthorizons.core.logging.DhLoggerBuilder;
import net.minecraft.SystemReport;
import net.minecraft.commands.Commands;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.LayeredRegistryAccess;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.RegistryDataLoader;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.RegistryLayer;
import net.minecraft.server.ReloadableServerRegistries;
import net.minecraft.server.ReloadableServerResources;
import net.minecraft.server.Services;
import net.minecraft.server.WorldStem;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.progress.LoggingLevelLoadListener;
import net.minecraft.server.notifications.EmptyNotificationService;
import net.minecraft.server.notifications.NotificationManager;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.repository.PackRepository;
import net.minecraft.server.packs.repository.ServerPacksSource;
import net.minecraft.server.packs.resources.CloseableResourceManager;
import net.minecraft.server.packs.resources.MultiPackResourceManager;
import net.minecraft.server.permissions.LevelBasedPermissionSet;
import net.minecraft.server.permissions.PermissionSet;
import net.minecraft.server.players.NameAndId;
import net.minecraft.server.players.PlayerList;
import net.minecraft.util.Util;
import net.minecraft.util.datafix.DataFixers;
import net.minecraft.util.debugchart.LocalSampleLogger;
import net.minecraft.util.debugchart.SampleLogger;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.WorldDimensions;
import net.minecraft.world.level.levelgen.WorldGenSettings;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.level.storage.DerivedLevelData;
import net.minecraft.world.level.storage.LevelDataAndDimensions;
import net.minecraft.world.level.storage.LevelStorageSource;
import net.minecraft.world.level.storage.PrimaryLevelData;
import net.minecraft.world.level.storage.ServerLevelData;

import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.net.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * A server that is created but never started: it has no network, no players, no ticking and loads no chunks. <br>
 * It only exists since Minecraft's terrain generator needs a server and a server level to work. <br><br>
 *
 * The structure is the same as MC's own {@link net.minecraft.gametest.framework.GameTestServer}, except that: <br>
 * - only the world generation data is loaded (no recipes, loot tables, or advancements) to save memory <br>
 * - nothing is written to the static registries, since those are in use by the client that's connected to the real server <br>
 * - none of the server start/stop or level load methods are called, so other mods aren't told about it
 */
public class SeedGhostServer extends MinecraftServer
{
	private static final DhLogger LOGGER = new DhLoggerBuilder().build();
	
	private static final String TEMP_FOLDER_NAME = "DistantHorizonsSeedWorld";
	
	private final long seed;
	private final Path tempFolder;
	private final CloseableResourceManager resourceManager;
	private final LocalSampleLogger sampleLogger = new LocalSampleLogger(4);
	private final ConcurrentHashMap<ServerLevel, SeedStructures> structuresByLevel = new ConcurrentHashMap<>();
	
	
	
	//==============//
	// construction //
	//==============//
	//region
	
	public static SeedGhostServer create(long seed) throws IOException
	{
		long startMs = System.currentTimeMillis();
		
		Path tempFolder = createTempFolder();
		LevelStorageSource.LevelStorageAccess storageAccess = null;
		CloseableResourceManager resourceManager = null;
		try
		{
			storageAccess = LevelStorageSource.createDefault(tempFolder).createAccess("world");
			
			// Only vanilla's data is used, a normal server doesn't have the client's mods or data packs.
			PackRepository packRepository = ServerPacksSource.createVanillaTrustedRepository();
			packRepository.reload();
			packRepository.setSelected(Collections.singletonList("vanilla"));
			resourceManager = new MultiPackResourceManager(PackType.SERVER_DATA, packRepository.openAllSelected());
			
			
			// world generation registries (biomes, noise, features, structures, etc.)
			// the static registries (blocks, items, etc.) already have the tags sent by the real server
			LayeredRegistryAccess<RegistryLayer> registries = RegistryLayer.createRegistryAccess();
			List<HolderLookup.RegistryLookup<?>> staticLookups = lookups(registries.getAccessForLoading(RegistryLayer.WORLD));
			RegistryAccess.Frozen worldRegistries = RegistryDataLoader.load(
				resourceManager, staticLookups, getWorldRegistries(),
				// run on this thread so the game isn't slowed down
				Runnable::run).join();
			
			ArrayList<HolderLookup.RegistryLookup<?>> allLookups = new ArrayList<>(staticLookups);
			allLookups.addAll(lookups(worldRegistries));
			HolderLookup.Provider lookupProvider = HolderLookup.Provider.create(allLookups.stream());
			
			
			// default overworld, nether, and end
			WorldDimensions dimensions = WorldPresets.createNormalWorldDimensions(lookupProvider);
			WorldDimensions.Complete completeDimensions = dimensions.bake(new MappedRegistry<LevelStem>(Registries.LEVEL_STEM, Lifecycle.stable()).freeze());
			registries = registries.replaceFrom(RegistryLayer.WORLD, worldRegistries, completeDimensions.dimensionsRegistryAccess(), createEmptyReloadableRegistries());
			
			LevelSettings levelSettings = new LevelSettings(
				"DH seed world", GameType.SPECTATOR, LevelSettings.DifficultySettings.DEFAULT,
				/*allowCommands*/ false, WorldDataConfiguration.DEFAULT);
			PrimaryLevelData levelData = new PrimaryLevelData(levelSettings, completeDimensions.specialWorldProperty(), completeDimensions.lifecycle());
			WorldGenSettings worldGenSettings = new WorldGenSettings(new WorldOptions(seed, /*structures*/ true, /*bonus chest*/ false), dimensions);
			
			
			ReloadableServerResources emptyResources = new ReloadableServerResources(
				new ReloadableServerRegistries.LoadResult(registries, registries.compositeAccess()),
				WorldDataConfiguration.DEFAULT.enabledFeatures(), Commands.CommandSelection.DEDICATED,
				Collections.emptyList(), LevelBasedPermissionSet.ALL, Collections.emptyList());
			
			WorldStem worldStem = new WorldStem(resourceManager, emptyResources, registries,
				new LevelDataAndDimensions.WorldDataAndGenSettings(levelData, worldGenSettings));
			
			SeedGhostServer server = new SeedGhostServer(storageAccess, packRepository, worldStem, seed, tempFolder);
			LOGGER.info("Created the hidden seed world in ["+(System.currentTimeMillis() - startMs)+"] ms.");
			return server;
		}
		catch (Throwable e)
		{
			closeQuietly(resourceManager);
			closeQuietly(storageAccess);
			deleteFolder(tempFolder);
			throw e;
		}
	}
	/** Fabric API expects its own (empty) registries to exist on every server */
	@SuppressWarnings("unchecked")
	private static List<RegistryDataLoader.RegistryData<?>> getWorldRegistries()
	{
		try
		{
			return (List<RegistryDataLoader.RegistryData<?>>) Class.forName("net.fabricmc.fabric.api.event.registry.DynamicRegistries")
				.getMethod("getWorldRegistries")
				.invoke(null);
		}
		catch (ReflectiveOperationException | LinkageError e)
		{
			// Fabric API's registry module isn't installed
			return RegistryDataLoader.WORLD_REGISTRIES;
		}
	}
	/** recipes, loot tables, etc. have to exist but aren't needed to generate terrain */
	private static RegistryAccess.Frozen createEmptyReloadableRegistries()
	{
		ArrayList<Registry<?>> emptyRegistries = new ArrayList<>();
		for (RegistryDataLoader.RegistryData<?> registryData : RegistryDataLoader.RELOADABLE_REGISTRIES)
		{
			emptyRegistries.add(new MappedRegistry<>(registryData.key(), Lifecycle.stable()).freeze());
		}
		return new RegistryAccess.ImmutableRegistryAccess(emptyRegistries).freeze();
	}
	private static List<HolderLookup.RegistryLookup<?>> lookups(RegistryAccess.Frozen registryAccess)
	{ return registryAccess.listRegistries().collect(Collectors.toList()); }
	
	private SeedGhostServer(
		LevelStorageSource.LevelStorageAccess storageAccess, PackRepository packRepository,
		WorldStem worldStem, long seed, Path tempFolder)
	{
		super(
			Thread.currentThread(), storageAccess, packRepository, worldStem,
			Optional.empty(), Proxy.NO_PROXY, DataFixers.getDataFixer(),
			// never used, nobody can join
			new Services(null, ServicesKeySet.EMPTY, null, null, null),
			LoggingLevelLoadListener.forDedicatedServer(), /*propagatesCrashes*/ false, new NotificationManager()
			#if MC_VER > MC_26_3_0 , /*keyRotationPeriodInMs*/ 0L #endif);
		
		this.seed = seed;
		this.tempFolder = tempFolder;
		this.resourceManager = worldStem.resourceManager();
		
		// needed by the server level's constructor to get the view distance
		this.setPlayerList(new PlayerList(this, this.registries(), this.playerDataStorage, new EmptyNotificationService()) { });
	}
	
	//endregion
	
	
	
	//========//
	// levels //
	//========//
	//region
	
	public long getSeed() { return this.seed; }
	
	/** @return null if the level isn't generated from a seed for a different server */
	@Nullable
	public static SeedStructures getStructuresOrNull(ServerLevel level)
	{
		return (level.getServer() instanceof SeedGhostServer)
			? ((SeedGhostServer) level.getServer()).structuresByLevel.computeIfAbsent(level, SeedStructures::new)
			: null;
	}
	
	/** @throws IllegalArgumentException if the dimension isn't one of vanilla's */
	public synchronized ServerLevel getOrCreateLevel(ResourceKey<Level> dimension)
	{
		ServerLevel existingLevel = this.getLevel(dimension);
		if (existingLevel != null)
		{
			return existingLevel;
		}
		
		LevelStem levelStem = this.registryAccess().lookupOrThrow(Registries.LEVEL_STEM).getValue(Registries.levelToLevelStem(dimension));
		if (levelStem == null)
		{
			throw new IllegalArgumentException("Only vanilla dimensions can be generated from a seed, received: ["+dimension.identifier()+"].");
		}
		
		ServerLevelData overworldData = this.getWorldData().overworldData();
		ServerLevelData levelData = dimension == Level.OVERWORLD ? overworldData : new DerivedLevelData(this.getWorldData(), overworldData);
		
		ServerLevel level = new ServerLevel(
			this, Util.backgroundExecutor(), this.storageSource, levelData,
			dimension, levelStem,
			#if MC_VER <= MC_26_3_0 /*debug world*/ false, BiomeManager.obfuscateSeed(this.seed), #endif
			Collections.emptyList(), /*tick time*/ false);
		level.noSave = true;
		this.levels.put(dimension, level);
		return level;
	}
	
	/** 
	 * {@link MinecraftServer#close()} can't be used, 
	 * it would tell other mods that the player's own server is stopping. 
	 */
	public synchronized void closeGhost()
	{
		for (ServerLevel level : new ArrayList<>(this.levels.values()))
		{
			closeQuietly(level);
		}
		this.levels.clear();
		this.structuresByLevel.clear();
		
		closeQuietly(this.resourceManager);
		closeQuietly(this.storageSource);
		deleteFolder(this.tempFolder);
		LOGGER.info("Closed the hidden seed world.");
	}
	
	//endregion
	
	
	
	//=============//
	// temp folder //
	//=============//
	//region
	
	/** Minecraft always needs a folder for a world, nothing important is ever put in it */
	private static Path createTempFolder() throws IOException
	{
		Path parentFolder = Path.of(System.getProperty("java.io.tmpdir"), TEMP_FOLDER_NAME);
		Files.createDirectories(parentFolder);
		
		// remove what's left from games that crashed
		try (Stream<Path> folderStream = Files.list(parentFolder))
		{
			for (Path oldFolder : folderStream.collect(Collectors.toList()))
			{
				if (!isOwnedByRunningProcess(oldFolder))
				{
					deleteFolder(oldFolder);
				}
			}
		}
		
		return Files.createTempDirectory(parentFolder, ProcessHandle.current().pid() + "-");
	}
	private static boolean isOwnedByRunningProcess(Path folder)
	{
		try
		{
			String folderName = folder.getFileName().toString();
			long pid = Long.parseLong(folderName.substring(0, Math.max(folderName.indexOf('-'), 0)));
			return ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false);
		}
		catch (NumberFormatException e)
		{
			// not created by this class, leave it alone
			return true;
		}
	}
	
	private static void deleteFolder(Path folder)
	{
		try (Stream<Path> pathStream = Files.walk(folder))
		{
			// files before the folders that contain them
			for (Path path : pathStream.sorted(Comparator.reverseOrder()).collect(Collectors.toList()))
			{
				Files.deleteIfExists(path);
			}
		}
		catch (Exception e)
		{
			LOGGER.warn("Unable to delete the temporary folder ["+folder+"], error: ["+e.getMessage()+"].");
		}
	}
	
	private static void closeQuietly(AutoCloseable closeable)
	{
		if (closeable == null)
		{
			return;
		}
		
		try
		{
			closeable.close();
		}
		catch (Exception e)
		{
			LOGGER.warn("Unable to close ["+closeable.getClass().getSimpleName()+"], error: ["+e.getMessage()+"].", e);
		}
	}
	
	//endregion
	
	
	
	//==========================//
	// required but unused info //
	//==========================//
	//region
	
	@Override
	protected boolean initServer() { throw new UnsupportedOperationException("The hidden seed world can't be started."); }
	
	@Override
	public LevelBasedPermissionSet operatorUserPermissions() { return LevelBasedPermissionSet.ALL; }
	@Override
	public PermissionSet getFunctionCompilationPermissions() { return LevelBasedPermissionSet.ALL; }
	@Override
	public int getMaxPlayers() { return 0; }
	@Override
	public boolean shouldRconBroadcast() { return false; }
	@Override
	protected SampleLogger getTickTimeLogger() { return this.sampleLogger; }
	@Override
	public boolean isTickTimeLoggingEnabled() { return false; }
	@Override
	public SystemReport fillServerSystemReport(SystemReport report) { return report; }
	@Override
	public boolean isDedicatedServer() { return false; }
	@Override
	public int getRateLimitPacketsPerSecond() { return 0; }
	@Override
	public int getCommandSpamThresholdSeconds() { return 0; }
	@Override
	public int getChatSpamThresholdSeconds() { return 0; }
	@Override
	public boolean useNativeTransport() { return false; }
	@Override
	public boolean isPublished() { return false; }
	@Override
	public boolean shouldInformAdmins() { return false; }
	@Override
	public boolean isSingleplayerOwner(NameAndId nameAndId) { return false; }
	
	//endregion
	
}

#endif
