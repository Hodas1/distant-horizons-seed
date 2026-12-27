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

package com.seibel.distanthorizons.core.dataObjects.render.bufferBuilding;

import java.util.ArrayList;
import java.util.function.Supplier;

/** 
 * All {@link SharedTerrainBuffer}'s of one renderer. <br>
 * Should only be used on the render thread. 
 */
public final class SharedTerrainBufferPool
{
	private final Supplier<SharedTerrainBuffer> createFunc;
	private final ArrayList<SharedTerrainBuffer> opaqueBuffers = new ArrayList<>();
	/** Separate since these have to be drawn in a specific order, that's faster if they're all in the same buffer. */
	private final ArrayList<SharedTerrainBuffer> transparentBuffers = new ArrayList<>();
	
	
	
	public SharedTerrainBufferPool(Supplier<SharedTerrainBuffer> createFunc) { this.createFunc = createFunc; }
	
	
	
	public ArrayList<SharedTerrainBuffer> getBuffers(boolean transparent) { return transparent ? this.transparentBuffers : this.opaqueBuffers; }
	
	void allocate(SharedVertexBuffer vertexBuffer, int pageCount, boolean transparent)
	{
		ArrayList<SharedTerrainBuffer> buffers = this.getBuffers(transparent);
		for (int i = 0; i < buffers.size(); i++)
		{
			SharedTerrainBuffer buffer = buffers.get(i);
			int firstPage = buffer.allocate(pageCount);
			if (firstPage != -1)
			{
				vertexBuffer.setPages(buffer, firstPage, pageCount);
				return;
			}
		}
		
		SharedTerrainBuffer buffer = this.createFunc.get();
		buffers.add(buffer);
		vertexBuffer.setPages(buffer, buffer.allocate(pageCount), pageCount);
	}
	
	void free(SharedTerrainBuffer buffer, int firstPage, int pageCount)
	{
		buffer.free(firstPage, pageCount);
		
		// keep the first ones, otherwise they'd be created again and again
		if (buffer.isEmpty()
			&& this.opaqueBuffers.indexOf(buffer) != 0
			&& this.transparentBuffers.indexOf(buffer) != 0)
		{
			this.opaqueBuffers.remove(buffer);
			this.transparentBuffers.remove(buffer);
			buffer.close();
		}
	}
	
}
