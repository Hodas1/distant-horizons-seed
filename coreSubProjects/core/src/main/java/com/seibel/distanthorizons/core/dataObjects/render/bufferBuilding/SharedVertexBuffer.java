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

import com.seibel.distanthorizons.api.interfaces.render.renderDef.objects.IDhApiVertexBufferWrapper;
import com.seibel.distanthorizons.api.objects.math.DhApiVec3i;
import org.jetbrains.annotations.Nullable;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** 
 * The part of a {@link SharedTerrainBuffer} that belongs to one section. <br>
 * Should only be used on the render thread.
 */
public final class SharedVertexBuffer implements IDhApiVertexBufferWrapper
{
	private static final int BYTES_PER_RECORD = SharedTerrainBuffer.BYTES_PER_RECORD;
	private static final int RECORDS_PER_PAGE = SharedTerrainBuffer.RECORDS_PER_PAGE;
	private static final int QUADS_PER_PAGE = SharedTerrainBuffer.QUADS_PER_PAGE;
	/** An upwards facing, sloped face without a size or slope. That way it's always invisible. */
	private static final int SECTION_POSITION_FLAGS = (1 | LodQuadBuilder.RECORD_SLOPED_FLAG) << 8;
	
	/** reused for all uploads */
	private static ByteBuffer uploadBuffer = null;
	
	
	private final SharedTerrainBufferPool pool;
	private DhApiVec3i sectionBlockPos = null;
	private boolean transparent = false;
	
	@Nullable
	private SharedTerrainBuffer buffer = null;
	private int firstPage = 0;
	private int pageCount = 0;
	private int vertexCount = 0;
	
	
	
	public SharedVertexBuffer(SharedTerrainBufferPool pool) { this.pool = pool; }
	
	/** Has to be called before anything is uploaded */
	void setSection(DhApiVec3i minCornerBlockPos, boolean transparent)
	{
		this.sectionBlockPos = minCornerBlockPos;
		this.transparent = transparent;
	}
	void setPages(SharedTerrainBuffer buffer, int firstPage, int pageCount)
	{
		this.buffer = buffer;
		this.firstPage = firstPage;
		this.pageCount = pageCount;
	}
	
	
	
	//===========//
	// uploading //
	//===========//
	//region
	
	@Override
	public void uploadVertexBuffer(ByteBuffer vertexBuffer, int vertexCount)
	{
		this.close();
		if (vertexCount == 0)
		{
			return;
		}
		
		int quadCount = vertexCount / 4;
		int newPageCount = (quadCount + QUADS_PER_PAGE - 1) / QUADS_PER_PAGE;
		int recordCount = quadCount + newPageCount;
		if (uploadBuffer == null || uploadBuffer.capacity() < recordCount * BYTES_PER_RECORD)
		{
			uploadBuffer = ByteBuffer.allocateDirect(Math.max(recordCount * BYTES_PER_RECORD, LodQuadBuilder.getMaxBufferByteSize())).order(ByteOrder.nativeOrder());
		}
		
		// add the section's position to the start of each page
		ByteBuffer records = vertexBuffer.duplicate();
		int firstByte = records.position();
		uploadBuffer.clear();
		for (int page = 0; page < newPageCount; page++)
		{
			uploadBuffer.putInt(0);
			uploadBuffer.putInt(0);
			uploadBuffer.putInt(0);
			uploadBuffer.putInt(this.sectionBlockPos.x);
			uploadBuffer.putInt(this.sectionBlockPos.y);
			uploadBuffer.putInt(this.sectionBlockPos.z);
			uploadBuffer.putInt(0);
			uploadBuffer.putInt(SECTION_POSITION_FLAGS);
			
			int firstQuad = page * QUADS_PER_PAGE;
			int lastQuad = Math.min(quadCount, firstQuad + QUADS_PER_PAGE);
			records.limit(firstByte + lastQuad * BYTES_PER_RECORD);
			records.position(firstByte + firstQuad * BYTES_PER_RECORD);
			uploadBuffer.put(records);
		}
		uploadBuffer.flip();
		
		this.pool.allocate(this, newPageCount, this.transparent);
		this.buffer.upload(uploadBuffer, this.firstPage * RECORDS_PER_PAGE * BYTES_PER_RECORD);
		this.vertexCount = vertexCount;
	}
	
	/** All sections use the same index buffer */
	@Override
	public void uploadIndexBuffer(ByteBuffer indexBuffer, int vertexCount) { }
	
	@Override
	public int getVertexCount() { return this.vertexCount; }
	
	@Override
	public void close()
	{
		this.vertexCount = 0;
		if (this.buffer != null)
		{
			this.pool.free(this.buffer, this.firstPage, this.pageCount);
			this.buffer = null;
		}
	}
	
	//endregion
	
	
	
	//=========//
	// drawing //
	//=========//
	//region
	
	/** null if nothing was uploaded */
	@Nullable
	public SharedTerrainBuffer getSharedBuffer() { return this.buffer; }
	
	/** 
	 * Adds this section's faces to the shared buffer's next draw command. 
	 * @param faceRanges see {@link LodMeshBounds#getVisibleFaceRanges}
	 */
	public void addDraws(int[] faceRanges, int rangeCount)
	{
		for (int i = 0; i < rangeCount; i++)
		{
			this.addDraw(faceRanges[i * 2], faceRanges[i * 2 + 1]);
		}
	}
	public void addDraw(int firstQuad, int quadCount)
	{
		int firstRecord = getRecordIndex(firstQuad);
		int lastRecord = getRecordIndex(firstQuad + quadCount - 1);
		// can include the invisible faces at the start of the next pages
		this.buffer.addDraw(this.firstPage * RECORDS_PER_PAGE + firstRecord, lastRecord - firstRecord + 1);
	}
	private static int getRecordIndex(int quadIndex) { return quadIndex + (quadIndex / QUADS_PER_PAGE) + 1; }
	
	//endregion
	
	
	
}
