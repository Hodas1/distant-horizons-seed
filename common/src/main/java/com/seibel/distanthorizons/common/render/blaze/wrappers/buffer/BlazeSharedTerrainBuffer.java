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

package com.seibel.distanthorizons.common.render.blaze.wrappers.buffer;

#if MC_VER <= MC_1_21_10
public class BlazeSharedTerrainBuffer {}

#else

#if MC_VER <= MC_26_2_0
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.systems.CommandEncoder;
import com.mojang.blaze3d.systems.GpuDevice;
import com.mojang.blaze3d.systems.RenderSystem;
#else
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.blaze3d.systems.RenderSystem;
#endif

import com.seibel.distanthorizons.api.enums.config.EDhApiRenderingApi;
import com.seibel.distanthorizons.core.dataObjects.render.bufferBuilding.SharedTerrainBuffer;
import com.seibel.distanthorizons.core.dataObjects.render.bufferBuilding.SharedTerrainBufferPool;
import com.seibel.distanthorizons.core.dependencyInjection.SingletonInjector;
import com.seibel.distanthorizons.core.wrapperInterfaces.minecraft.IMinecraftRenderWrapper;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL31;

import java.nio.ByteBuffer;

public class BlazeSharedTerrainBuffer extends SharedTerrainBuffer
{
	private static final IMinecraftRenderWrapper MC_RENDER = SingletonInjector.INSTANCE.get(IMinecraftRenderWrapper.class);
	
	private static final GpuDevice GPU_DEVICE = RenderSystem.getDevice();
	private static final CommandEncoder COMMAND_ENCODER = GPU_DEVICE.createCommandEncoder();
	
	public static final SharedTerrainBufferPool POOL = new SharedTerrainBufferPool(BlazeSharedTerrainBuffer::new);
	
	private static Boolean supported = null;
	
	
	public final GpuBuffer gpuBuffer;
	
	
	
	private BlazeSharedTerrainBuffer()
	{
		int usage = GpuBuffer.USAGE_COPY_DST
			| GpuBuffer.USAGE_UNIFORM_TEXEL_BUFFER;
		this.gpuBuffer = GPU_DEVICE.createBuffer(BlazeSharedTerrainBuffer::getName, usage, BYTE_SIZE);
	}
	private static String getName() { return "distantHorizons:SharedTerrain"; }
	
	/** Should only be called on the render thread */
	public static boolean isSupported()
	{
		if (supported == null)
		{
			supported = MC_RENDER.useSingleIbo() && hasLargeTexelBuffers();
		}
		return supported;
	}
	private static boolean hasLargeTexelBuffers()
	{
		if (MC_RENDER.getMcRenderingApi() != EDhApiRenderingApi.OPEN_GL)
		{
			// All desktop graphics cards that support Vulkan can use at least 128 million texels 
			return true;
		}
		
		#if MC_VER <= MC_26_1_2
		// 4 bytes per texel
		int texelCount = TEXEL_COUNT * 4;
		#else
		int texelCount = TEXEL_COUNT;
		#endif
		return GL11.glGetInteger(GL31.GL_MAX_TEXTURE_BUFFER_SIZE) >= texelCount;
	}
	
	
	
	@Override
	protected void upload(ByteBuffer records, int byteOffset)
	{
		GpuBufferSlice bufferSlice = new GpuBufferSlice(this.gpuBuffer, byteOffset, records.remaining());
		COMMAND_ENCODER.writeToBuffer(bufferSlice, records);
	}
	
	@Override
	protected void close() { this.gpuBuffer.close(); }
	
}
#endif
