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

package com.seibel.distanthorizons.core.wrapperInterfaces.worldGeneration;

import com.seibel.distanthorizons.core.generation.seedterrain.ISeedTerrain;
import com.seibel.distanthorizons.core.wrapperInterfaces.world.IClientLevelWrapper;
import com.seibel.distanthorizons.core.wrapperInterfaces.world.IServerLevelWrapper;
import com.seibel.distanthorizons.coreapi.interfaces.dependencyInjection.IBindable;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.util.OptionalLong;

/**
 * Provides hidden server levels that use the same seed as the multiplayer
 * server the player is connected to, so terrain the server hasn't
 * sent yet can be generated locally.
 */
public interface ISeedWorldProvider extends IBindable
{
	/** 
	 * Finding out which seed the server uses may need a few chunks. <br>
	 * Must be called on the render thread.
	 * 
	 * @return true if {@link ISeedWorldProvider#hasSeedFor} can be used, otherwise this should be called again later
	 */
	default boolean isSeedCheckDone(@NotNull IClientLevelWrapper clientLevelWrapper) { return true; }
	
	/** 
	 * Servers can provide their own seed, it's used until {@link ISeedWorldProvider#closeAll()} is called. <br>
	 * Has to be called before the levels are loaded.
	 */
	default void setServerSeed(long seed) { }
	
	/** 
	 * Tries to find the seed if it isn't known yet. <br>
	 * Should be called regularly on the client thread once the level was loaded.
	 * 
	 * @return true if the seed was found just now, the level has to be loaded again to use it
	 */
	default boolean updateSeedSearch(@NotNull IClientLevelWrapper clientLevelWrapper) { return false; }
	
	/** @return the seed of the world the player is in, empty if it isn't known */
	default OptionalLong getCurrentSeed() { return OptionalLong.empty(); }
	
	/** @return true if the user configured a seed (or the server provided it) and that seed matches the one used by the given level */
	boolean hasSeedFor(@NotNull IClientLevelWrapper clientLevelWrapper);
	
	/** @return false if the distant terrain can only be calculated, {@link ISeedWorldProvider#getOrCreateServerLevel} isn't supported then */
	default boolean canGenerateFully() { return true; }
	
	/**
	 * Creating the first level is slow, never call this on the render thread.
	 *
	 * @throws Exception if the level couldn't be created or doesn't match the client's level
	 */
	@NotNull
	IServerLevelWrapper getOrCreateServerLevel(@NotNull IClientLevelWrapper clientLevelWrapper) throws Exception;
	
	/** 
	 * @param saveFolder calculated terrain can be saved here
	 * @return null if this level's terrain can't be calculated directly from the seed 
	 */
	@Nullable
	ISeedTerrain createSeedTerrain(@NotNull IClientLevelWrapper clientLevelWrapper, @NotNull File saveFolder);
	
	/** @return how many generation tasks may run at once right now, 0 if nothing should be generated */
	int getMaxConcurrentTasks();
	/** @return true if the FPS is too low to generate anything */
	boolean isPausedByLowFps();
	/** @return the FPS needed to generate terrain, depends on what the player is doing, 0 if any FPS is enough */
	int getMinFps();
	/** farther away only rough terrain is generated, -1 for no limit */
	int getMaxDetailedDistanceInBlocks();
	
	/** Frees everything, does nothing if no level was created. */
	void closeAll();
	
}
