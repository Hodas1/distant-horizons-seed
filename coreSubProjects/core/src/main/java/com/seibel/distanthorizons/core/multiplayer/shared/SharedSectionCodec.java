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

package com.seibel.distanthorizons.core.multiplayer.shared;

import com.seibel.distanthorizons.core.dataObjects.BlockBiomeWrapperPair;
import com.seibel.distanthorizons.core.dataObjects.fullData.FullDataPointIdMap;
import com.seibel.distanthorizons.core.dataObjects.fullData.sources.FullDataSourceV2;
import com.seibel.distanthorizons.core.dependencyInjection.SingletonInjector;
import com.seibel.distanthorizons.core.generation.seedterrain.SeedTerrain;
import com.seibel.distanthorizons.core.util.FullDataPointUtil;
import com.seibel.distanthorizons.core.wrapperInterfaces.IWrapperFactory;
import com.seibel.distanthorizons.core.wrapperInterfaces.block.IBlockStateWrapper;
import com.seibel.distanthorizons.core.wrapperInterfaces.world.IBiomeWrapper;
import com.seibel.distanthorizons.core.wrapperInterfaces.world.ILevelWrapper;
import com.seibel.distanthorizons.api.enums.worldGeneration.EDhApiWorldGenerationStep;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import org.tukaani.xz.LZMA2Options;
import org.tukaani.xz.XZInputStream;
import org.tukaani.xz.XZOutputStream;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;

/**
 * Converts terrain into the format that's shared with other players. <br><br>
 * 
 * The data comes from other players' computers, so nothing in it can be trusted: 
 * every number is validated and there is a limit for how much memory it can use. 
 * (That's also why the format used for the database isn't used here) <br><br>
 * 
 * Blocks and biomes are stored by name, so players with different versions of the game can share terrain. 
 * The same kind of value is grouped together, that makes it a lot easier to compress.
 */
public final class SharedSectionCodec
{
	private static final IWrapperFactory WRAPPER_FACTORY = SingletonInjector.INSTANCE.get(IWrapperFactory.class);
	
	private static final byte FORMAT_VERSION = 1;
	private static final int WIDTH = FullDataSourceV2.WIDTH;
	private static final int COLUMN_COUNT = WIDTH * WIDTH;
	private static final int CHUNK_WIDTH = 16;
	
	private static final int MAX_UNCOMPRESSED_BYTES = 8 * 1024 * 1024;
	private static final int MAX_DECODER_MEMORY_IN_KB = 16 * 1024;
	private static final int DICTIONARY_BYTES = 1024 * 1024;
	private static final int MAX_NAME_COUNT = 16_384;
	private static final int MAX_POINTS_PER_COLUMN = 4096;
	private static final int MAX_POINTS = 1_000_000;
	private static final int MAX_Y = 4095;
	
	
	
	private SharedSectionCodec() { }
	
	
	
	//=========//
	// classes //
	//=========//
	
	/** what's inside a section, can be compared without having the section itself */
	public static class Summary
	{
		/** see {@link SharedSectionCodec#getContentHash} */
		public final int contentHash;
		/** one bit per chunk, see {@link SharedSectionCodec#getChunkBit} */
		public final int finishedChunks;
		/** same as {@link Summary#finishedChunks} but only for the chunks that came from the server */
		public final int exploredChunks;
		
		Summary(int contentHash, int finishedChunks, int exploredChunks)
		{
			this.contentHash = contentHash;
			this.finishedChunks = finishedChunks;
			this.exploredChunks = exploredChunks;
		}
	}
	
	public static class EncodedSection
	{
		public final byte[] data;
		public final Summary summary;
		
		EncodedSection(byte[] data, Summary summary)
		{
			this.data = data;
			this.summary = summary;
		}
	}
	
	public static class DecodedSection
	{
		/** has to be closed by the caller */
		public final FullDataSourceV2 dataSource;
		public final Summary summary;
		
		DecodedSection(FullDataSourceV2 dataSource, Summary summary)
		{
			this.dataSource = dataSource;
			this.summary = summary;
		}
	}
	
	
	
	//========//
	// chunks //
	//========//
	
	/** @param x relative to the section, in blocks */
	public static int getChunkBit(int x, int z) { return 1 << (((x / CHUNK_WIDTH) * FullDataSourceV2.NUMB_OF_CHUNKS_WIDE) + (z / CHUNK_WIDTH)); }
	
	private static boolean isExplored(byte generationStep) { return generationStep >= EDhApiWorldGenerationStep.LIGHT.value; }
	
	/** used if only the generation steps are available */
	public static int getChunks(it.unimi.dsi.fastutil.bytes.ByteList generationSteps, boolean onlyExplored)
	{
		int chunks = 0;
		if (generationSteps.size() == COLUMN_COUNT)
		{
			for (int x = 0; x < WIDTH; x++)
			{
				for (int z = 0; z < WIDTH; z++)
				{
					byte step = generationSteps.getByte(FullDataSourceV2.relativePosToIndex(x, z));
					if (onlyExplored ? isExplored(step) : SeedTerrain.isFinished(step))
					{
						chunks |= getChunkBit(x, z);
					}
				}
			}
		}
		return chunks;
	}
	
	/** the given chunks won't change anything when the data source is applied to another one */
	public static void removeChunks(FullDataSourceV2 dataSource, int chunks)
	{
		for (int x = 0; x < WIDTH && chunks != 0; x++)
		{
			for (int z = 0; z < WIDTH; z++)
			{
				if ((chunks & getChunkBit(x, z)) != 0)
				{
					dataSource.columnGenerationSteps.set(FullDataSourceV2.relativePosToIndex(x, z), EDhApiWorldGenerationStep.EMPTY.value);
				}
			}
		}
	}
	
	
	
	//============//
	// comparison //
	//============//
	
	/** 
	 * Only includes what's worth sending to other players: the blocks that can be seen from above. <br>
	 * Lighting and everything that changes on its own (grass spreading, crops growing, water freezing...) is ignored,
	 * otherwise every player would upload the same terrain again whenever they walk through it.
	 */
	private static int getContentHash(FullDataSourceV2 dataSource)
	{
		int[] nameHashById = new int[dataSource.mapping.size()];
		for (int id = 0; id < nameHashById.length; id++)
		{
			String name = BlockBiomeWrapperPair.get(dataSource.mapping.getBlockStateWrapper(id), dataSource.mapping.getBiomeWrapper(id)).serialize();
			int stateIndex = name.indexOf("_STATE_");
			name = (stateIndex != -1) ? name.substring(0, stateIndex) : name;
			nameHashById[id] = name
				.replace("minecraft:grass_block", "minecraft:dirt")
				.replace("minecraft:ice", "minecraft:water")
				.replace("minecraft:kelp_plant", "minecraft:water")
				.replace("minecraft:kelp", "minecraft:water")
				.hashCode();
		}
		
		int hash = 1;
		for (int i = 0; i < COLUMN_COUNT; i++)
		{
			byte step = dataSource.columnGenerationSteps.getByte(i);
			LongArrayList column = dataSource.dataPoints[i];
			if (!SeedTerrain.isFinished(step) || column == null)
			{
				hash = mixHash(hash, 0);
				continue;
			}
			hash = mixHash(hash, isExplored(step) ? 2 : 1);
			
			int previousNameHash = 0;
			int differentBlocks = 0;
			for (int pointIndex = 0; pointIndex < column.size() && differentBlocks < MAX_COMPARED_BLOCKS; pointIndex++)
			{
				long point = column.getLong(pointIndex);
				int nameHash = (point != FullDataPointUtil.EMPTY_DATA_POINT) ? nameHashById[FullDataPointUtil.getId(point)] : 0;
				if (nameHash != previousNameHash)
				{
					hash = mixHash(hash, nameHash);
					hash = mixHash(hash, FullDataPointUtil.getBottomY(point) + FullDataPointUtil.getHeight(point));
					previousNameHash = nameHash;
					differentBlocks++;
				}
			}
		}
		return hash;
	}
	/** including the air above */
	private static final int MAX_COMPARED_BLOCKS = 4;
	private static int mixHash(int hash, int value)
	{
		hash = (hash ^ value) * 0x5bd1e995;
		return hash ^ (hash >>> 15);
	}
	
	
	
	//==========//
	// encoding //
	//==========//
	
	/** Terrain that was only calculated isn't included, everybody can do that on their own. */
	public static EncodedSection encode(FullDataSourceV2 dataSource) throws IOException
	{
		ByteArrayOutputStream uncompressed = new ByteArrayOutputStream(128 * 1024);
		DataOutputStream out = new DataOutputStream(uncompressed);
		out.writeByte(FORMAT_VERSION);
		
		
		// generation steps //
		
		int finishedChunks = 0;
		int exploredChunks = 0;
		boolean[] included = new boolean[COLUMN_COUNT];
		for (int x = 0; x < WIDTH; x++)
		{
			for (int z = 0; z < WIDTH; z++)
			{
				int index = FullDataSourceV2.relativePosToIndex(x, z);
				byte step = dataSource.columnGenerationSteps.getByte(index);
				LongArrayList column = dataSource.dataPoints[index];
				if (SeedTerrain.isFinished(step) && column != null)
				{
					included[index] = true;
					finishedChunks |= getChunkBit(x, z);
					if (isExplored(step))
					{
						exploredChunks |= getChunkBit(x, z);
					}
				}
				out.writeByte(included[index] ? step : EDhApiWorldGenerationStep.EMPTY.value);
			}
		}
		for (int i = 0; i < COLUMN_COUNT; i++)
		{
			out.writeByte(included[i] ? dataSource.columnWorldCompressionMode.getByte(i) : 0);
		}
		
		
		// names //
		
		Int2IntOpenHashMap nameIndexById = new Int2IntOpenHashMap();
		nameIndexById.defaultReturnValue(-1);
		ArrayList<String> names = new ArrayList<>();
		for (int i = 0; i < COLUMN_COUNT; i++)
		{
			for (int pointIndex = 0; included[i] && pointIndex < dataSource.dataPoints[i].size(); pointIndex++)
			{
				long point = dataSource.dataPoints[i].getLong(pointIndex);
				if (point == FullDataPointUtil.EMPTY_DATA_POINT)
				{
					continue;
				}
				int id = FullDataPointUtil.getId(point);
				if (nameIndexById.get(id) == -1)
				{
					nameIndexById.put(id, names.size());
					names.add(BlockBiomeWrapperPair.get(dataSource.mapping.getBlockStateWrapper(id), dataSource.mapping.getBiomeWrapper(id)).serialize());
				}
			}
		}
		writeVarint(out, names.size());
		for (String name : names)
		{
			out.writeUTF(name);
		}
		
		
		// data points //
		
		for (int i = 0; i < COLUMN_COUNT; i++)
		{
			int count = 0;
			for (int pointIndex = 0; included[i] && pointIndex < dataSource.dataPoints[i].size(); pointIndex++)
			{
				if (dataSource.dataPoints[i].getLong(pointIndex) != FullDataPointUtil.EMPTY_DATA_POINT)
				{
					count++;
				}
			}
			writeVarint(out, count);
		}
		for (EPointPart part : EPointPart.values())
		{
			writePoints(out, dataSource, included, nameIndexById, part);
		}
		out.flush();
		
		
		// compression //
		
		LZMA2Options options = new LZMA2Options();
		options.setDictSize(DICTIONARY_BYTES);
		ByteArrayOutputStream compressed = new ByteArrayOutputStream(uncompressed.size() / 8 + 64);
		try (XZOutputStream compressor = new XZOutputStream(compressed, options))
		{
			uncompressed.writeTo(compressor);
		}
		return new EncodedSection(compressed.toByteArray(), new Summary(getContentHash(dataSource), finishedChunks, exploredChunks));
	}
	
	private enum EPointPart { NAME, HEIGHT, GAP, LIGHT }
	
	private static void writePoints(DataOutputStream out, FullDataSourceV2 dataSource, boolean[] included, Int2IntOpenHashMap nameIndexById, EPointPart part) throws IOException
	{
		int previousTop = 0;
		for (int i = 0; i < COLUMN_COUNT; i++)
		{
			if (!included[i])
			{
				continue;
			}
			
			int expectedTop = previousTop;
			boolean firstPoint = true;
			LongArrayList column = dataSource.dataPoints[i];
			for (int pointIndex = 0; pointIndex < column.size(); pointIndex++)
			{
				long point = column.getLong(pointIndex);
				if (point == FullDataPointUtil.EMPTY_DATA_POINT)
				{
					continue;
				}
				
				switch (part)
				{
					case NAME:
						writeVarint(out, nameIndexById.get(FullDataPointUtil.getId(point)));
						break;
					case HEIGHT:
						writeVarint(out, FullDataPointUtil.getHeight(point));
						break;
					case GAP:
						// points are usually right below each other, and the top is similar to the previous column
						int bottom = FullDataPointUtil.getBottomY(point);
						int top = bottom + FullDataPointUtil.getHeight(point);
						writeSignedVarint(out, expectedTop - top);
						if (firstPoint)
						{
							previousTop = top;
							firstPoint = false;
						}
						expectedTop = bottom;
						break;
					case LIGHT:
						out.writeByte((FullDataPointUtil.getBlockLight(point) << 4) | FullDataPointUtil.getSkyLight(point));
						break;
				}
			}
		}
	}
	
	
	
	//==========//
	// decoding //
	//==========//
	
	/** @throws IOException if the data isn't valid */
	public static DecodedSection decode(byte[] data, long pos, ILevelWrapper levelWrapper) throws IOException
	{
		byte[] uncompressed = decompress(data);
		ByteArrayInputStream bytes = new ByteArrayInputStream(uncompressed);
		DataInputStream in = new DataInputStream(bytes);
		check(in.readByte() == FORMAT_VERSION, "format version");
		
		
		// generation steps //
		
		int finishedChunks = 0;
		int exploredChunks = 0;
		byte[] steps = new byte[COLUMN_COUNT];
		in.readFully(steps);
		for (int x = 0; x < WIDTH; x++)
		{
			for (int z = 0; z < WIDTH; z++)
			{
				byte step = steps[FullDataSourceV2.relativePosToIndex(x, z)];
				check(step == EDhApiWorldGenerationStep.EMPTY.value || (SeedTerrain.isFinished(step) && step <= EDhApiWorldGenerationStep.LIGHT.value), "generation step");
				if (step != EDhApiWorldGenerationStep.EMPTY.value)
				{
					finishedChunks |= getChunkBit(x, z);
					if (isExplored(step))
					{
						exploredChunks |= getChunkBit(x, z);
					}
				}
			}
		}
		byte[] compressionModes = new byte[COLUMN_COUNT];
		in.readFully(compressionModes);
		
		
		// names //
		
		int nameCount = readVarint(in);
		check(nameCount <= MAX_NAME_COUNT, "name count");
		String[] names = new String[nameCount];
		for (int i = 0; i < nameCount; i++)
		{
			names[i] = in.readUTF();
		}
		
		
		// data points //
		
		int[] counts = new int[COLUMN_COUNT];
		int pointCount = 0;
		for (int i = 0; i < COLUMN_COUNT; i++)
		{
			counts[i] = readVarint(in);
			check(counts[i] <= MAX_POINTS_PER_COLUMN, "point count");
			check(counts[i] == 0 || steps[i] != EDhApiWorldGenerationStep.EMPTY.value, "empty column");
			pointCount += counts[i];
		}
		check(pointCount <= MAX_POINTS, "point count");
		
		int[] nameIndexes = new int[pointCount];
		int[] heights = new int[pointCount];
		int[] bottoms = new int[pointCount];
		for (int i = 0; i < pointCount; i++)
		{
			nameIndexes[i] = readVarint(in);
			check(nameIndexes[i] < nameCount, "name");
		}
		for (int i = 0; i < pointCount; i++)
		{
			heights[i] = readVarint(in);
			check(heights[i] > 0 && heights[i] <= MAX_Y, "height");
		}
		int previousTop = 0;
		int nextPoint = 0;
		for (int i = 0; i < COLUMN_COUNT; i++)
		{
			int expectedTop = previousTop;
			for (int pointIndex = 0; pointIndex < counts[i]; pointIndex++)
			{
				long top = (long) expectedTop - readSignedVarint(in);
				long bottom = top - heights[nextPoint];
				check(bottom >= 0 && top <= MAX_Y, "position");
				bottoms[nextPoint] = (int) bottom;
				if (pointIndex == 0)
				{
					previousTop = (int) top;
				}
				expectedTop = (int) bottom;
				nextPoint++;
			}
		}
		
		byte[] lights = new byte[pointCount];
		in.readFully(lights);
		check(bytes.available() == 0, "length");
		
		
		// data source //
		
		// everything was valid, so this can't fail because of the other player anymore
		FullDataSourceV2 dataSource = FullDataSourceV2.createEmpty(pos);
		try
		{
			int[] ids = new int[nameCount];
			for (int i = 0; i < nameCount; i++)
			{
				int separatorIndex = names[i].indexOf(FullDataPointIdMap.BLOCK_STATE_SEPARATOR_STRING);
				check(separatorIndex != -1, "name");
				IBiomeWrapper biome = WRAPPER_FACTORY.deserializeBiomeWrapperOrGetDefault(names[i].substring(0, separatorIndex), levelWrapper);
				IBlockStateWrapper blockState = WRAPPER_FACTORY.deserializeBlockStateWrapperOrGetDefault(names[i].substring(separatorIndex + FullDataPointIdMap.BLOCK_STATE_SEPARATOR_STRING.length()), levelWrapper);
				ids[i] = dataSource.mapping.addIfNotPresentAndGetId(biome, blockState);
			}
			
			nextPoint = 0;
			for (int i = 0; i < COLUMN_COUNT; i++)
			{
				dataSource.columnGenerationSteps.set(i, steps[i]);
				dataSource.columnWorldCompressionMode.set(i, compressionModes[i]);
				
				LongArrayList column = dataSource.dataPoints[i];
				column.clear();
				for (int pointIndex = 0; pointIndex < counts[i]; pointIndex++)
				{
					byte light = lights[nextPoint];
					column.add(FullDataPointUtil.encode(ids[nameIndexes[nextPoint]], heights[nextPoint], bottoms[nextPoint], (byte) ((light >> 4) & 0xF), (byte) (light & 0xF)));
					nextPoint++;
				}
				if (column.isEmpty())
				{
					column.add(FullDataPointUtil.EMPTY_DATA_POINT);
				}
			}
			dataSource.isEmpty = false;
			dataSource.applyToParent = true;
			return new DecodedSection(dataSource, new Summary(getContentHash(dataSource), finishedChunks, exploredChunks));
		}
		catch (Exception e)
		{
			dataSource.close();
			throw new IOException("Unable to convert the section, error: ["+e.getMessage()+"].", e);
		}
	}
	
	private static byte[] decompress(byte[] data) throws IOException
	{
		ByteArrayOutputStream uncompressed = new ByteArrayOutputStream(128 * 1024);
		try (XZInputStream decompressor = new XZInputStream(new ByteArrayInputStream(data), MAX_DECODER_MEMORY_IN_KB))
		{
			byte[] buffer = new byte[16 * 1024];
			int length;
			while ((length = decompressor.read(buffer)) != -1)
			{
				uncompressed.write(buffer, 0, length);
				check(uncompressed.size() <= MAX_UNCOMPRESSED_BYTES, "uncompressed size");
			}
		}
		return uncompressed.toByteArray();
	}
	
	private static void check(boolean valid, String name) throws IOException
	{
		if (!valid)
		{
			throw new IOException("Invalid "+name+".");
		}
	}
	
	
	
	//=========//
	// numbers //
	//=========//
	
	private static void writeVarint(DataOutputStream out, int value) throws IOException
	{
		while ((value & ~0x7F) != 0)
		{
			out.writeByte((value & 0x7F) | 0x80);
			value >>>= 7;
		}
		out.writeByte(value);
	}
	/** @return never negative */
	private static int readVarint(DataInputStream in) throws IOException
	{
		int value = 0;
		for (int shift = 0; shift < 32; shift += 7)
		{
			int b = in.readUnsignedByte();
			value |= (b & 0x7F) << shift;
			if ((b & 0x80) == 0)
			{
				check(value >= 0, "number");
				return value;
			}
		}
		throw new IOException("Invalid number.");
	}
	
	/** small negative numbers are short as well */
	private static void writeSignedVarint(DataOutputStream out, int value) throws IOException { writeVarint(out, (value << 1) ^ (value >> 31)); }
	private static int readSignedVarint(DataInputStream in) throws IOException
	{
		int value = readVarint(in);
		return (value >>> 1) ^ -(value & 1);
	}
	
}
