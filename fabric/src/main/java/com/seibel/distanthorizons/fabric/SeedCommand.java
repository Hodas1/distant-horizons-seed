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

package com.seibel.distanthorizons.fabric;

#if (MC_VER == MC_1_21_1 || MC_VER == MC_1_21_11 || MC_VER >= MC_26_2_0)

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.seibel.distanthorizons.core.dependencyInjection.SingletonInjector;
import com.seibel.distanthorizons.core.wrapperInterfaces.worldGeneration.ISeedWorldProvider;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
#if MC_VER <= MC_1_21_11
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
#else
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
#endif
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentUtils;

import java.util.OptionalLong;

/**
 * Makes <code>/seed</code> work on servers where only operators can use it, if the mod knows the seed. <br>
 * Shows the same text as Minecraft's own command, the seed can be copied by clicking on it.
 */
@Environment(EnvType.CLIENT)
class SeedCommand
{
	static void register()
	{
		ClientCommandRegistrationCallback.EVENT.register((dispatcher, buildContext) ->
			dispatcher.register(#if MC_VER <= MC_1_21_11 ClientCommandManager #else ClientCommands #endif.literal("seed").executes((context) ->
			{
				ISeedWorldProvider seedWorldProvider = SingletonInjector.INSTANCE.get(ISeedWorldProvider.class);
				OptionalLong seed = (seedWorldProvider != null && Minecraft.getInstance().getSingleplayerServer() == null) 
					? seedWorldProvider.getCurrentSeed() 
					: OptionalLong.empty();
				if (!seed.isPresent())
				{
					// Fabric sends the command to the server when it gets this exception
					throw CommandSyntaxException.BUILT_IN_EXCEPTIONS.dispatcherUnknownCommand().create();
				}
				
				context.getSource().sendFeedback(Component.translatable("commands.seed.success", ComponentUtils.copyOnClickText(Long.toString(seed.getAsLong()))));
				return 1;
			})));
	}
	
}

#endif
