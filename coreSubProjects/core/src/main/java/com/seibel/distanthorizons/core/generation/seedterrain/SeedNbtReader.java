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

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.zip.GZIPInputStream;

/**
 * Reads gzip compressed NBT files, like Minecraft's structure templates, 
 * without Minecraft's own classes (these change a lot between versions). <br>
 * Compounds become {@link Map}s, lists {@link java.util.List}s and numbers their boxed types.
 */
public final class SeedNbtReader
{
	private static final int MAX_DEPTH = 64;
	private static final int MAX_LENGTH = 1 << 24;
	
	
	
	private SeedNbtReader() { }
	
	public static Map<String, Object> readCompressed(InputStream input) throws IOException
	{
		DataInputStream data = new DataInputStream(new BufferedInputStream(new GZIPInputStream(input)));
		byte type = data.readByte();
		if (type != 10)
		{
			throw new IOException("The file doesn't start with a compound, but with ["+type+"].");
		}
		data.readUTF();
		return readCompound(data, 0);
	}
	
	private static Map<String, Object> readCompound(DataInputStream data, int depth) throws IOException
	{
		if (depth > MAX_DEPTH)
		{
			throw new IOException("Too deep.");
		}
		
		HashMap<String, Object> compound = new HashMap<>();
		while (true)
		{
			byte type = data.readByte();
			if (type == 0)
			{
				return compound;
			}
			String name = data.readUTF();
			compound.put(name, readPayload(data, type, depth + 1));
		}
	}
	
	private static Object readPayload(DataInputStream data, byte type, int depth) throws IOException
	{
		switch (type)
		{
			case 1: return data.readByte();
			case 2: return data.readShort();
			case 3: return data.readInt();
			case 4: return data.readLong();
			case 5: return data.readFloat();
			case 6: return data.readDouble();
			case 7:
			{
				byte[] array = new byte[readLength(data)];
				data.readFully(array);
				return array;
			}
			case 8: return data.readUTF();
			case 9:
			{
				byte elementType = data.readByte();
				int length = readLength(data);
				ArrayList<Object> list = new ArrayList<>(Math.min(length, 4096));
				for (int i = 0; i < length; i++)
				{
					list.add(readPayload(data, elementType, depth + 1));
				}
				return list;
			}
			case 10: return readCompound(data, depth);
			case 11:
			{
				int[] array = new int[readLength(data)];
				for (int i = 0; i < array.length; i++)
				{
					array[i] = data.readInt();
				}
				return array;
			}
			case 12:
			{
				long[] array = new long[readLength(data)];
				for (int i = 0; i < array.length; i++)
				{
					array[i] = data.readLong();
				}
				return array;
			}
			default: throw new IOException("Unknown NBT type ["+type+"].");
		}
	}
	private static int readLength(DataInputStream data) throws IOException
	{
		int length = data.readInt();
		if (length < 0 || length > MAX_LENGTH)
		{
			throw new IOException("Invalid length ["+length+"].");
		}
		return length;
	}
	
}
