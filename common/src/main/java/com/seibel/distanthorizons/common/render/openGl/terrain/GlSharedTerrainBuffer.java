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

package com.seibel.distanthorizons.common.render.openGl.terrain;

import com.seibel.distanthorizons.api.enums.rendering.EDhApiTerrainVertexFormat;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.AbstractDhApiRenderDefinition;
import com.seibel.distanthorizons.common.wrappers.minecraft.MinecraftGLWrapper;
import com.seibel.distanthorizons.core.dataObjects.render.bufferBuilding.SharedTerrainBuffer;
import com.seibel.distanthorizons.core.dataObjects.render.bufferBuilding.SharedTerrainBufferPool;
import com.seibel.distanthorizons.core.dependencyInjection.SingletonInjector;
import com.seibel.distanthorizons.core.wrapperInterfaces.minecraft.IMinecraftRenderWrapper;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL31;

import java.nio.ByteBuffer;

import static com.seibel.distanthorizons.lwjgl.LWJGLServiceProvider.LWJGL;

public class GlSharedTerrainBuffer extends SharedTerrainBuffer
{
	private static final IMinecraftRenderWrapper MC_RENDER = SingletonInjector.INSTANCE.get(IMinecraftRenderWrapper.class);
	private static final MinecraftGLWrapper GLMC = MinecraftGLWrapper.INSTANCE;
	
	/** isn't used by Minecraft, so there's no need to restore what was bound before */
	private static final int BUFFER_TARGET = GL31.GL_COPY_WRITE_BUFFER;
	
	public static final SharedTerrainBufferPool POOL = new SharedTerrainBufferPool(GlSharedTerrainBuffer::new);
	
	private static Boolean supported = null;
	
	
	private final int id;
	public int getId() { return this.id; }
	
	
	
	private GlSharedTerrainBuffer()
	{
		this.id = GLMC.glGenBuffers();
		LWJGL.glBindBuffer(BUFFER_TARGET, this.id);
		LWJGL.glBufferData(BUFFER_TARGET, (long) BYTE_SIZE, GL15.GL_STATIC_DRAW);
		LWJGL.glBindBuffer(BUFFER_TARGET, 0);
	}
	
	/** Should only be called on the render thread */
	public static boolean isSupported(AbstractDhApiRenderDefinition renderDefinition)
	{
		// Iris reads the vertices directly
		if (renderDefinition.getTerrainVertexFormat() != EDhApiTerrainVertexFormat.POS_TEXTURE_SIZE_COLORS_OFFSET_BLOCK_MATERIAL_META)
		{
			return false;
		}
		
		if (supported == null)
		{
			supported = MC_RENDER.useSingleIbo() 
				&& LWJGL.glGetInteger(GL31.GL_MAX_TEXTURE_BUFFER_SIZE) >= TEXEL_COUNT;
		}
		return supported;
	}
	
	
	
	@Override
	protected void upload(ByteBuffer records, int byteOffset)
	{
		LWJGL.glBindBuffer(BUFFER_TARGET, this.id);
		LWJGL.glBufferSubData(BUFFER_TARGET, byteOffset, records);
		LWJGL.glBindBuffer(BUFFER_TARGET, 0);
	}
	
	@Override
	protected void close() { GLMC.glDeleteBuffers(this.id); }
	
}
