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

#if MC_VER < MC_1_21_1
/** only on newer versions */
public class FarPlayerRenderer { }
#else

import com.seibel.distanthorizons.common.wrappers.minecraft.MinecraftRenderWrapper;
import com.seibel.distanthorizons.common.wrappers.world.ClientLevelWrapper;
import com.seibel.distanthorizons.core.api.internal.ClientApi;
import com.seibel.distanthorizons.core.api.internal.SharedApi;
import com.seibel.distanthorizons.core.config.Config;
import com.seibel.distanthorizons.core.multiplayer.shared.FarPlayers.FarPlayer;
import com.seibel.distanthorizons.core.util.math.DhVec3d;
import com.seibel.distanthorizons.core.world.DhClientWorld;
import com.seibel.distanthorizons.core.world.IDhClientWorld;
import com.seibel.distanthorizons.core.wrapperInterfaces.world.IClientLevelWrapper;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.resources.DefaultPlayerSkin;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector4f;

#if MC_VER <= MC_1_21_1
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.resources.PlayerSkin;
import net.minecraft.resources.ResourceLocation;
#elif MC_VER <= MC_1_21_11
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.player.PlayerModelType;
import net.minecraft.world.entity.player.PlayerSkin;
#elif MC_VER < MC_26_4_0
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.player.PlayerModelType;
import net.minecraft.world.entity.player.PlayerSkin;
#else
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.GuiPipeline;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.player.PlayerModelType;
import net.minecraft.world.entity.player.PlayerSkin;
#endif

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Draws the players the server doesn't send because they are too far away, 
 * as a small picture made from their skin with their name and distance above it. <br>
 * Their positions come from the "Distant Horizons Share" plugin, see {@link com.seibel.distanthorizons.core.multiplayer.shared.FarPlayers}. <br><br>
 * 
 * Drawn on the HUD, so they keep a size that can be seen from any distance.
 */
public class FarPlayerRenderer
{
	private static final float PLAYER_HEIGHT = 1.8f;
	/** in GUI pixels, the picture is half as wide */
	private static final float MIN_HEIGHT = 16;
	private static final float MAX_HEIGHT = 40;
	private static final int SKIN_SIZE = 64;
	private static final float DEGREES_TO_RADIANS = (float) (Math.PI / 180);
	
	private static final int LABEL_BACKGROUND_COLOR = 0x66000000;
	private static final int NAME_COLOR = 0xFFFFFFFF;
	private static final int DISTANCE_COLOR = 0xFFBBBBBB;
	
	private static final class Marker
	{
		final FarPlayer player;
		final double distance;
		final float centerX;
		final float top;
		final float height;
		
		Marker(FarPlayer player, double distance, float centerX, float top, float height)
		{
			this.player = player;
			this.distance = distance;
			this.centerX = centerX;
			this.top = top;
			this.height = height;
		}
	}
	
	
	
	private FarPlayerRenderer() { }
	
	
	
	public static void render(
		#if MC_VER <= MC_1_21_11 GuiGraphics #else GuiGraphicsExtractor #endif graphics)
	{
		Minecraft minecraft = Minecraft.getInstance();
		Entity cameraEntity = minecraft.getCameraEntity();
		if (minecraft.level == null 
			|| cameraEntity == null
			|| !Config.Client.SeedTerrain.showFarPlayers.get())
		{
			return;
		}
		
		IDhClientWorld world = SharedApi.tryGetDhClientWorld();
		IClientLevelWrapper levelWrapper = ClientLevelWrapper.getWrapper(minecraft.level);
		if (!(world instanceof DhClientWorld) || levelWrapper == null)
		{
			return;
		}
		List<FarPlayer> players = ((DhClientWorld) world).sharedTerrain.farPlayers.getPlayers(levelWrapper.getDimensionName());
		if (players.isEmpty())
		{
			return;
		}
		
		
		// the HUD can be prepared before the world is drawn, 
		// in first person the camera is calculated here so it isn't a frame behind
		double cameraX;
		double cameraY;
		double cameraZ;
		Matrix4f view;
		if (minecraft.options.getCameraType().isFirstPerson())
		{
			float partialTick = minecraft.#if MC_VER <= MC_1_21_1 getTimer() #else getDeltaTracker() #endif .getGameTimeDeltaPartialTick(true);
			Vec3 eye = cameraEntity.getEyePosition(partialTick);
			cameraX = eye.x;
			cameraY = eye.y;
			cameraZ = eye.z;
			// the same as Minecraft's camera
			Quaternionf rotation = new Quaternionf().rotationYXZ(
				(float) Math.PI - cameraEntity.getViewYRot(partialTick) * DEGREES_TO_RADIANS, 
				-cameraEntity.getViewXRot(partialTick) * DEGREES_TO_RADIANS, 
				0);
			view = new Matrix4f().rotation(rotation.conjugate());
		}
		else
		{
			DhVec3d cameraPos = MinecraftRenderWrapper.INSTANCE.getCameraExactPosition();
			cameraX = cameraPos.x;
			cameraY = cameraPos.y;
			cameraZ = cameraPos.z;
			view = ClientApi.RENDER_STATE.mcModelViewMatrix.createJomlMatrix();
		}
		Matrix4f viewProjection = ClientApi.RENDER_STATE.mcProjectionMatrix.createJomlMatrix().mul(view);
		
		
		int screenWidth = graphics.guiWidth();
		int screenHeight = graphics.guiHeight();
		long nowMs = System.currentTimeMillis();
		ArrayList<Marker> markers = new ArrayList<>(players.size());
		for (FarPlayer player : players)
		{
			// close enough that Minecraft draws them
			if (minecraft.level.getPlayerByUUID(player.id) != null)
			{
				continue;
			}
			
			float x = (float) (player.getX(nowMs) - cameraX);
			float y = (float) (player.getY(nowMs) - cameraY);
			float z = (float) (player.getZ(nowMs) - cameraZ);
			Vector4f feet = viewProjection.transform(new Vector4f(x, y, z, 1));
			Vector4f head = viewProjection.transform(new Vector4f(x, y + PLAYER_HEIGHT, z, 1));
			// behind the camera
			if (feet.w < 0.1f || head.w < 0.1f)
			{
				continue;
			}
			
			float feetX = (feet.x / feet.w + 1) / 2 * screenWidth;
			float feetY = (1 - feet.y / feet.w) / 2 * screenHeight;
			float headY = (1 - head.y / head.w) / 2 * screenHeight;
			float realHeight = feetY - headY;
			float height = Math.max(MIN_HEIGHT, Math.min(MAX_HEIGHT, realHeight));
			// stays where the player is, even if it's drawn larger
			float top = (realHeight >= height) ? feetY - height : (feetY + headY - height) / 2;
			if (feetX + height < 0 || feetX - height > screenWidth
				|| top + height < 0 || top - height > screenHeight)
			{
				continue;
			}
			markers.add(new Marker(player, Math.sqrt(x * x + y * y + z * z), feetX, top, height));
		}
		
		// the closest ones on top
		markers.sort((a, b) -> Double.compare(b.distance, a.distance));
		ClientPacketListener connection = minecraft.getConnection();
		for (Marker marker : markers)
		{
			PlayerInfo info = (connection != null) ? connection.getPlayerInfo(marker.player.id) : null;
			PlayerSkin skin = (info != null) ? info.getSkin() : DefaultPlayerSkin.get(marker.player.id);
			drawFigure(graphics, skin, marker.centerX - marker.height / 4, marker.top, marker.height / 32);
			drawLabel(graphics, minecraft.font, marker);
		}
	}
	
	/** the front of the skin, 16x32 skin pixels */
	private static void drawFigure(
		#if MC_VER <= MC_1_21_11 GuiGraphics #else GuiGraphicsExtractor #endif graphics, 
		PlayerSkin skin, float left, float top, float scale)
	{
		#if MC_VER <= MC_1_21_1
		ResourceLocation texture = skin.texture();
		int armWidth = (skin.model() == PlayerSkin.Model.SLIM) ? 3 : 4;
		graphics.pose().pushPose();
		graphics.pose().translate(left, top, 0);
		graphics.pose().scale(scale, scale, 1);
		#else
		Identifier texture = skin.body().texturePath();
		int armWidth = (skin.model() == PlayerModelType.SLIM) ? 3 : 4;
		graphics.pose().pushMatrix();
		graphics.pose().translate(left, top);
		graphics.pose().scale(scale, scale);
		#endif
		
		// the player's right side is on the left
		drawPart(graphics, texture, 4, 0, 8, 8, 8, 8); // head
		drawPart(graphics, texture, 4, 8, 20, 20, 8, 12); // body
		drawPart(graphics, texture, 4 - armWidth, 8, 44, 20, armWidth, 12); // right arm
		drawPart(graphics, texture, 12, 8, 36, 52, armWidth, 12); // left arm
		drawPart(graphics, texture, 4, 20, 4, 20, 4, 12); // right leg
		drawPart(graphics, texture, 8, 20, 20, 52, 4, 12); // left leg
		
		drawPart(graphics, texture, 4, 0, 40, 8, 8, 8); // hat
		drawPart(graphics, texture, 4, 8, 20, 36, 8, 12); // jacket
		drawPart(graphics, texture, 4 - armWidth, 8, 44, 36, armWidth, 12); // right sleeve
		drawPart(graphics, texture, 12, 8, 52, 52, armWidth, 12); // left sleeve
		drawPart(graphics, texture, 4, 20, 4, 36, 4, 12); // right pants
		drawPart(graphics, texture, 8, 20, 4, 52, 4, 12); // left pants
		
		#if MC_VER <= MC_1_21_1
		graphics.pose().popPose();
		#else
		graphics.pose().popMatrix();
		#endif
	}
	private static void drawPart(
		#if MC_VER <= MC_1_21_11 GuiGraphics #else GuiGraphicsExtractor #endif graphics,
		#if MC_VER <= MC_1_21_1 ResourceLocation #else Identifier #endif texture, 
		int x, int y, int u, int v, int width, int height)
	{
		#if MC_VER <= MC_1_21_1
		graphics.blit(texture, x, y, (float) u, (float) v, width, height, SKIN_SIZE, SKIN_SIZE);
		#elif MC_VER < MC_26_4_0
		graphics.blit(RenderPipelines.GUI_TEXTURED, texture, x, y, (float) u, (float) v, width, height, SKIN_SIZE, SKIN_SIZE);
		#else
		graphics.blit(GuiPipeline.TEXTURED, texture, x, y, (float) u, (float) v, width, height, SKIN_SIZE, SKIN_SIZE);
		#endif
	}
	
	private static void drawLabel(
		#if MC_VER <= MC_1_21_11 GuiGraphics #else GuiGraphicsExtractor #endif graphics, 
		Font font, Marker marker)
	{
		String name = marker.player.name;
		String distance = formatDistance(marker.distance);
		int nameWidth = font.width(name);
		int width = nameWidth + 4 + font.width(distance);
		int left = Math.round(marker.centerX - width / 2.0f);
		int top = Math.round(marker.top) - font.lineHeight - 2;
		
		graphics.fill(left - 2, top - 1, left + width + 2, top + font.lineHeight, LABEL_BACKGROUND_COLOR);
		#if MC_VER <= MC_1_21_11
		graphics.drawString(font, name, left, top, NAME_COLOR, false);
		graphics.drawString(font, distance, left + nameWidth + 4, top, DISTANCE_COLOR, false);
		#else
		graphics.text(font, name, left, top, NAME_COLOR, false);
		graphics.text(font, distance, left + nameWidth + 4, top, DISTANCE_COLOR, false);
		#endif
	}
	
	private static String formatDistance(double distance)
	{
		if (distance < 1000)
		{
			return Math.round(distance) + " m";
		}
		return String.format(Locale.ROOT, distance < 10_000 ? "%.1f km" : "%.0f km", distance / 1000);
	}
	
}

#endif
