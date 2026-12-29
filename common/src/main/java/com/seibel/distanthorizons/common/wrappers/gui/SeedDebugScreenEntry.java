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

package com.seibel.distanthorizons.common.wrappers.gui;

#if MC_VER < MC_1_21_11

/** older versions always show it, see MixinDebugScreenOverlay */
public class SeedDebugScreenEntry
{
	static void register() { }
}

#else

import com.seibel.distanthorizons.core.logging.f3.F3Screen;
import net.minecraft.client.gui.components.debug.DebugScreenDisplayer;
import net.minecraft.client.gui.components.debug.DebugScreenEntries;
import net.minecraft.client.gui.components.debug.DebugScreenEntry;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.LevelChunk;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

#if MC_VER > MC_26_3_0
import com.seibel.distanthorizons.coreapi.ModInfo;
import net.minecraft.client.core.registries.BuiltInClientRegistries;
import net.minecraft.core.Registry;
import net.minecraft.resources.ResourceKey;
import java.util.Collections;
#endif

/** 
 * Shows the world's seed on the F3 screen if it's known. <br>
 * Visible by default (see MixinDebugScreenEntryList), players can hide it by pressing F3 + F6. 
 */
public class SeedDebugScreenEntry implements DebugScreenEntry
{
	/** null until it was registered */
	@Nullable
	public static #if MC_VER > MC_26_3_0 ResourceKey<DebugScreenEntry> #else Identifier #endif key = null;
	
	
	
	static void register()
	{
		#if MC_VER > MC_26_3_0
		ResourceKey<DebugScreenEntry> newKey = ResourceKey.create(BuiltInClientRegistries.DEBUG_SCREEN_ENTRY.key(), Identifier.fromNamespaceAndPath(ModInfo.RESOURCE_NAMESPACE, "seed"));
		Registry.register(BuiltInClientRegistries.DEBUG_SCREEN_ENTRY, newKey, new SeedDebugScreenEntry());
		key = newKey;
		#else
		key = DebugScreenEntries.register("distant_horizons_seed", new SeedDebugScreenEntry());
		#endif
	}
	
	
	
	@Override
	public void display(@NotNull DebugScreenDisplayer displayer, @Nullable Level level, @Nullable LevelChunk clientChunk, @Nullable LevelChunk serverChunk)
	{
		String line = F3Screen.getSeedLine();
		if (line != null)
		{
			#if MC_VER > MC_26_3_0
			displayer.addToGroup(DhDebugScreenEntry.DH_DEBUG_GROUP, Collections.singletonList(line));
			#else
			displayer.addLine(line);
			#endif
		}
	}
	
}

#endif
