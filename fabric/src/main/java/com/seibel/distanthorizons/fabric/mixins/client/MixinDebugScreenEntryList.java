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

package com.seibel.distanthorizons.fabric.mixins.client;

import org.spongepowered.asm.mixin.Mixin;

#if MC_VER < MC_1_21_11
import net.minecraft.client.gui.components.DebugScreenOverlay;

/** older versions don't have a list */
@Mixin(DebugScreenOverlay.class)
public class MixinDebugScreenEntryList { }

#else

import com.seibel.distanthorizons.common.wrappers.gui.SeedDebugScreenEntry;
import net.minecraft.client.gui.components.debug.DebugScreenEntryList;
import net.minecraft.client.gui.components.debug.DebugScreenEntryStatus;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Map;

/** Minecraft hides everything it doesn't know yet, this shows the seed until the player hides it. */
@Mixin(DebugScreenEntryList.class)
public class MixinDebugScreenEntryList
{
	@Shadow
	private Map<#if MC_VER > MC_26_3_0 net.minecraft.resources.ResourceKey<net.minecraft.client.gui.components.debug.DebugScreenEntry> #else net.minecraft.resources.Identifier #endif, DebugScreenEntryStatus> allStatuses;
	
	@Inject(method = "rebuildCurrentList", at = @At("HEAD"))
	private void showSeedByDefault(CallbackInfo ci)
	{
		if (SeedDebugScreenEntry.key != null)
		{
			this.allStatuses.putIfAbsent(SeedDebugScreenEntry.key, DebugScreenEntryStatus.IN_OVERLAY);
		}
	}
	
}

#endif
