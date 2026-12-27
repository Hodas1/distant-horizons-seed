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

package com.seibel.distanthorizons.core.generation.seedterrain;

import com.seibel.distanthorizons.core.logging.DhLogger;
import com.seibel.distanthorizons.core.logging.DhLoggerBuilder;
import com.seibel.distanthorizons.core.wrapperInterfaces.block.IBlockStateWrapper;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import org.jetbrains.annotations.Nullable;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.zip.CRC32;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.InflaterInputStream;

/**
 * Remembers calculated terrain and structures, so the horizon doesn't have to be calculated again after joining. <br><br>
 *
 * New entries are added to the end of a single file. Nothing in it is important:
 * if anything is wrong with the file it's replaced, and everything that's missing is calculated.
 */
public final class SeedTerrainCache implements AutoCloseable
{
	private static final DhLogger LOGGER = new DhLoggerBuilder().build();
	
	public static final String FILE_NAME = "SeedTerrain.cache";
	/** has to be increased if the solver, the structures or the format change, otherwise the old terrain would still be shown */
	private static final int VERSION = 1;
	private static final int MAGIC = 0x44485343;
	private static final int FILE_HEADER_BYTES = 2 * Integer.BYTES + Long.BYTES;
	/** type, position, length, checksum */
	private static final int ENTRY_HEADER_BYTES = Byte.BYTES + Long.BYTES + 2 * Integer.BYTES;
	private static final int MAX_ENTRY_BYTES = 1 << 20;
	/** enough for more than 10,000 sections, a horizon needs about a tenth of that */
	private static final long DEFAULT_MAX_FILE_BYTES = 64L << 20;
	
	private static final byte TERRAIN = 0;
	private static final byte BUILDINGS = 1;
	
	private final File file;
	private final long key;
	private final long maxFileBytes;
	
	/** where the entry's content starts */
	private final Long2LongOpenHashMap[] offsets = { new Long2LongOpenHashMap(), new Long2LongOpenHashMap() };
	/** null if it wasn't opened yet or if it can't be used */
	@Nullable
	private RandomAccessFile openFile = null;
	private long endOffset = 0;
	/** also true after closing */
	private boolean unusable = false;
	
	
	
	//=============//
	// constructor //
	//=============//
	//region
	
	/** @param key see {@link SeedTerrainCache#createKey} */
	public SeedTerrainCache(File folder, long key) { this(folder, key, DEFAULT_MAX_FILE_BYTES); }
	/** @param maxFileBytes the file isn't extended past this, and it's replaced the next time it's opened */
	public SeedTerrainCache(File folder, long key, long maxFileBytes)
	{
		this.file = new File(folder, FILE_NAME);
		this.key = key;
		this.maxFileBytes = maxFileBytes;
		for (Long2LongOpenHashMap map : this.offsets)
		{
			map.defaultReturnValue(-1);
		}
	}
	
	/**
	 * Files with a different key can't be used.
	 * The seed can't be found out from the result.
	 *
	 * @param description everything the result depends on besides the seed
	 */
	public static long createKey(long seed, String description)
	{
		try
		{
			byte[] hash = MessageDigest.getInstance("SHA-256").digest((seed + "|" + description).getBytes(StandardCharsets.UTF_8));
			long key = 0;
			for (int i = 0; i < Long.BYTES; i++)
			{
				key = (key << Byte.SIZE) | (hash[i] & 0xFF);
			}
			return key;
		}
		catch (NoSuchAlgorithmException e)
		{
			// every Java version has it
			throw new IllegalStateException(e);
		}
	}
	
	//endregion
	
	
	
	//=========//
	// terrain //
	//=========//
	//region
	
	/** Saved heights are rounded, new ones have to be rounded too or the terrain would look different after joining again */
	static void roundHeights(float[] height, int size, int step)
	{
		float unitsPerBlock = getUnitsPerBlock(step);
		for (int i = 0; i < size; i++)
		{
			height[i] = Math.round(height[i] * unitsPerBlock) / unitsPerBlock;
		}
	}
	/** more than what can be seen from the distance the terrain is shown at */
	private static float getUnitsPerBlock(int step) { return Math.max(2.0f, 32.0f / step); }
	
	/** @return false if this section isn't known, the arrays may have been changed anyway */
	public boolean loadTerrain(long pos, int step, float[] height, int[] biome, int size)
	{
		byte[] content = this.read(TERRAIN, pos);
		if (content == null)
		{
			return false;
		}
		
		float unitsPerBlock = getUnitsPerBlock(step);
		try (DataInputStream in = new DataInputStream(new InflaterInputStream(new ByteArrayInputStream(content))))
		{
			byte[] bytes = new byte[size * 3];
			in.readFully(bytes);
			int value = 0;
			for (int i = 0; i < size; i++)
			{
				value += (short) (((bytes[i] & 0xFF) << Byte.SIZE) | (bytes[size + i] & 0xFF));
				height[i] = value / unitsPerBlock;
				biome[i] = bytes[size * 2 + i] & 0xFF;
			}
			return true;
		}
		catch (IOException e)
		{
			LOGGER.warn("Unable to read saved seed terrain, it will be calculated again. Error: ["+e.getMessage()+"].");
			return false;
		}
	}
	/** @param height should already be rounded, see {@link SeedTerrainCache#roundHeights} */
	public void saveTerrain(long pos, int step, float[] height, int[] biome, int size)
	{
		float unitsPerBlock = getUnitsPerBlock(step);
		// similar bytes next to each other need less space
		byte[] bytes = new byte[size * 3];
		int previousValue = 0;
		for (int i = 0; i < size; i++)
		{
			int value = Math.round(height[i] * unitsPerBlock);
			int difference = value - previousValue;
			if (difference != (short) difference
				|| biome[i] != (biome[i] & 0xFF))
			{
				// doesn't happen with vanilla's terrain
				return;
			}
			previousValue = value;
			bytes[i] = (byte) (difference >> Byte.SIZE);
			bytes[size + i] = (byte) difference;
			bytes[size * 2 + i] = (byte) biome[i];
		}
		
		ByteArrayOutputStream content = new ByteArrayOutputStream(8 * 1024);
		Deflater deflater = new Deflater(Deflater.BEST_SPEED);
		try (DeflaterOutputStream out = new DeflaterOutputStream(content, deflater))
		{
			out.write(bytes);
		}
		catch (IOException e)
		{
			throw new IllegalStateException(e);
		}
		finally
		{
			deflater.end();
		}
		this.write(TERRAIN, pos, content.toByteArray());
	}
	
	//endregion
	
	
	
	//===========//
	// buildings //
	//===========//
	//region
	
	/** @return null if it isn't known whether there are any */
	@Nullable
	public List<SeedBuilding> loadBuildings(long pos, Function<String, IBlockStateWrapper> blockGetter)
	{
		byte[] content = this.read(BUILDINGS, pos);
		if (content == null)
		{
			return null;
		}
		
		try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(content)))
		{
			SeedBuilding.ERoof[] roofs = SeedBuilding.ERoof.values();
			int count = in.readInt();
			ArrayList<SeedBuilding> buildings = new ArrayList<>();
			for (int i = 0; i < count; i++)
			{
				buildings.add(new SeedBuilding(
					in.readInt(), in.readInt(), in.readInt(), in.readInt(), in.readInt(), in.readInt(),
					blockGetter.apply(in.readUTF()), blockGetter.apply(in.readUTF()),
					roofs[in.readByte()], in.readBoolean()));
			}
			return buildings;
		}
		catch (IOException | RuntimeException e)
		{
			LOGGER.warn("Unable to read saved structures, they will be searched again. Error: ["+e.getMessage()+"].");
			return null;
		}
	}
	/** @param buildings if empty the section doesn't have to be searched again either */
	public void saveBuildings(long pos, List<SeedBuilding> buildings)
	{
		ByteArrayOutputStream content = new ByteArrayOutputStream();
		try (DataOutputStream out = new DataOutputStream(content))
		{
			out.writeInt(buildings.size());
			for (SeedBuilding building : buildings)
			{
				out.writeInt(building.minX);
				out.writeInt(building.minY);
				out.writeInt(building.minZ);
				out.writeInt(building.maxX);
				out.writeInt(building.maxY);
				out.writeInt(building.maxZ);
				out.writeUTF(building.wallBlock.getSerialString());
				out.writeUTF(building.roofBlock.getSerialString());
				out.writeByte(building.roof.ordinal());
				out.writeBoolean(building.onSurface);
			}
		}
		catch (IOException e)
		{
			throw new IllegalStateException(e);
		}
		this.write(BUILDINGS, pos, content.toByteArray());
	}
	
	//endregion
	
	
	
	//======//
	// file //
	//======//
	//region
	
	@Nullable
	private synchronized byte[] read(byte type, long pos)
	{
		if (!this.open())
		{
			return null;
		}
		long offset = this.offsets[type].get(pos);
		if (offset == -1)
		{
			return null;
		}
		
		try
		{
			this.openFile.seek(offset - 2 * Integer.BYTES);
			byte[] header = new byte[2 * Integer.BYTES];
			this.openFile.readFully(header);
			DataInputStream headerIn = new DataInputStream(new ByteArrayInputStream(header));
			byte[] content = new byte[headerIn.readInt()];
			int checksum = headerIn.readInt();
			this.openFile.readFully(content);
			if (getChecksum(content) == checksum)
			{
				return content;
			}
			// will be added again
			this.offsets[type].remove(pos);
			return null;
		}
		catch (IOException e)
		{
			this.stopUsing(e);
			return null;
		}
	}
	private synchronized void write(byte type, long pos, byte[] content)
	{
		if (content.length > MAX_ENTRY_BYTES
			|| !this.open()
			|| this.endOffset + ENTRY_HEADER_BYTES + content.length > this.maxFileBytes
			|| this.offsets[type].containsKey(pos))
		{
			return;
		}
		
		try
		{
			ByteArrayOutputStream entry = new ByteArrayOutputStream(ENTRY_HEADER_BYTES + content.length);
			DataOutputStream out = new DataOutputStream(entry);
			out.writeByte(type);
			out.writeLong(pos);
			out.writeInt(content.length);
			out.writeInt(getChecksum(content));
			out.write(content);
			
			this.openFile.seek(this.endOffset);
			this.openFile.write(entry.toByteArray());
			this.offsets[type].put(pos, this.endOffset + ENTRY_HEADER_BYTES);
			this.endOffset += entry.size();
		}
		catch (IOException e)
		{
			this.stopUsing(e);
		}
	}
	private static int getChecksum(byte[] content)
	{
		CRC32 checksum = new CRC32();
		checksum.update(content, 0, content.length);
		return (int) checksum.getValue();
	}
	
	/** @return false if the file can't be used */
	private boolean open()
	{
		if (this.openFile != null)
		{
			return true;
		}
		if (this.unusable)
		{
			return false;
		}
		
		try
		{
			this.openFile = new RandomAccessFile(this.file, "rw");
			// released when closing the file
			FileLock lock = this.openFile.getChannel().tryLock(Long.MAX_VALUE - 1, 1, false);
			if (lock == null)
			{
				throw new IOException("It's already used by another game.");
			}
			
			if (!this.readIndex())
			{
				this.offsets[TERRAIN].clear();
				this.offsets[BUILDINGS].clear();
				this.openFile.setLength(0);
				this.openFile.writeInt(MAGIC);
				this.openFile.writeInt(VERSION);
				this.openFile.writeLong(this.key);
				this.endOffset = FILE_HEADER_BYTES;
			}
			LOGGER.info("Found ["+this.offsets[TERRAIN].size()+"] saved sections of seed terrain, ["+(this.endOffset >> 10)+"] KB.");
			return true;
		}
		catch (IOException | OverlappingFileLockException e)
		{
			this.stopUsing(e);
			return false;
		}
	}
	/** @return false if a new file has to be started */
	private boolean readIndex() throws IOException
	{
		long length = this.openFile.length();
		if (length < FILE_HEADER_BYTES
			// almost full
			|| length > this.maxFileBytes - this.maxFileBytes / 8)
		{
			return false;
		}
		if (this.openFile.readInt() != MAGIC
			|| this.openFile.readInt() != VERSION
			|| this.openFile.readLong() != this.key)
		{
			return false;
		}
		
		byte[] header = new byte[ENTRY_HEADER_BYTES];
		long offset = FILE_HEADER_BYTES;
		while (offset + ENTRY_HEADER_BYTES <= length)
		{
			this.openFile.seek(offset);
			this.openFile.readFully(header);
			DataInputStream in = new DataInputStream(new ByteArrayInputStream(header));
			int type = in.readByte();
			long pos = in.readLong();
			int contentLength = in.readInt();
			if (type < 0 || type >= this.offsets.length
				|| contentLength < 0 || contentLength > MAX_ENTRY_BYTES
				|| offset + ENTRY_HEADER_BYTES + contentLength > length)
			{
				// the game was closed while this was written
				break;
			}
			
			this.offsets[type].put(pos, offset + ENTRY_HEADER_BYTES);
			offset += ENTRY_HEADER_BYTES + contentLength;
		}
		// the next entry replaces everything that couldn't be read
		this.openFile.setLength(offset);
		this.endOffset = offset;
		return true;
	}
	
	private void stopUsing(Exception e)
	{
		LOGGER.warn("Calculated seed terrain can't be saved in ["+this.file+"]. Error: ["+e.getMessage()+"].");
		this.close();
	}
	
	@Override
	public synchronized void close()
	{
		this.unusable = true;
		RandomAccessFile oldFile = this.openFile;
		this.openFile = null;
		if (oldFile != null)
		{
			try
			{
				oldFile.close();
			}
			catch (IOException e)
			{
				LOGGER.warn("Unable to close ["+this.file+"]. Error: ["+e.getMessage()+"].");
			}
		}
	}
	
	//endregion
	
}
