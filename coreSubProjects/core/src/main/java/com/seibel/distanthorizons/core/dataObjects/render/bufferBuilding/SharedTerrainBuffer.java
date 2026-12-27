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

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.util.BitSet;

/**
 * One large graphics card buffer that holds the faces of many sections. <br><br>
 *
 * If each section has its own buffer the CPU has to tell the graphics driver to switch to it before it can be drawn,
 * for a few hundred sections that takes longer than drawing them.
 * With this all sections can be drawn with a single command. <br><br>
 *
 * The buffer is split into pages with a fixed size. The first record of each page is an empty face
 * that contains the position of the section it belongs to, that's how the vertex shader knows where a face is.
 * See dh_readSectionPosition in "terrain_decode.glsl". <br><br>
 *
 * Only used for {@link com.seibel.distanthorizons.api.enums.rendering.EDhApiTerrainVertexFormat#POS_TEXTURE_SIZE_COLORS_OFFSET_BLOCK_MATERIAL_META},
 * should only be used on the render thread.
 */
public abstract class SharedTerrainBuffer
{
	public static final int BYTES_PER_RECORD = 32;
	/** Has to be the same as in the shader and a power of 2. */
	public static final int RECORDS_PER_PAGE = 256;
	/** without the section's position */
	public static final int QUADS_PER_PAGE = RECORDS_PER_PAGE - 1;
	private static final int PAGE_COUNT = 4096;
	/** 32 MB */
	public static final int BYTE_SIZE = PAGE_COUNT * RECORDS_PER_PAGE * BYTES_PER_RECORD;
	/** a texel is 16 bytes */
	public static final int TEXEL_COUNT = BYTE_SIZE / 16;
	
	
	private final BitSet usedPages = new BitSet(PAGE_COUNT);
	
	// what should be drawn by the next command
	private IntBuffer indexCounts = createIntBuffer(512);
	private IntBuffer vertexOffsets = createIntBuffer(512);
	
	
	
	//========//
	// memory //
	//========//
	//region
	
	/** @return the first page or -1 if there isn't enough space */
	int allocate(int pageCount)
	{
		int start = this.usedPages.nextClearBit(0);
		while (start + pageCount <= PAGE_COUNT)
		{
			int end = this.usedPages.nextSetBit(start);
			if (end == -1 || end - start >= pageCount)
			{
				this.usedPages.set(start, start + pageCount);
				return start;
			}
			start = this.usedPages.nextClearBit(end);
		}
		return -1;
	}
	void free(int firstPage, int pageCount) { this.usedPages.clear(firstPage, firstPage + pageCount); }
	boolean isEmpty() { return this.usedPages.isEmpty(); }
	
	protected abstract void upload(ByteBuffer records, int byteOffset);
	protected abstract void close();
	
	//endregion
	
	
	
	//=========//
	// drawing //
	//=========//
	//region
	
	void addDraw(int firstRecord, int recordCount)
	{
		if (!this.indexCounts.hasRemaining())
		{
			this.indexCounts = enlarge(this.indexCounts);
			this.vertexOffsets = enlarge(this.vertexOffsets);
		}
		this.indexCounts.put(recordCount * IndexBufferBuilder.INDICES_PER_QUAD);
		this.vertexOffsets.put(firstRecord * 4);
	}
	
	/** How many entries of the buffers below should be drawn */
	public int getDrawCount() { return this.indexCounts.position(); }
	/** The first index is always 0. This is a direct buffer, the position isn't set to the first entry. */
	public IntBuffer getIndexCounts() { return this.indexCounts; }
	public IntBuffer getVertexOffsets() { return this.vertexOffsets; }
	public void clearDraws()
	{
		this.indexCounts.clear();
		this.vertexOffsets.clear();
	}
	
	private static IntBuffer createIntBuffer(int size) { return ByteBuffer.allocateDirect(size * Integer.BYTES).order(ByteOrder.nativeOrder()).asIntBuffer(); }
	private static IntBuffer enlarge(IntBuffer oldBuffer)
	{
		IntBuffer newBuffer = createIntBuffer(oldBuffer.capacity() * 2);
		oldBuffer.flip();
		newBuffer.put(oldBuffer);
		return newBuffer;
	}
	
	//endregion
	
	
	
}
