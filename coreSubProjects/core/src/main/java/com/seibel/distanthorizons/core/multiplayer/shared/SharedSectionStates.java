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

import com.seibel.distanthorizons.core.logging.DhLogger;
import com.seibel.distanthorizons.core.logging.DhLoggerBuilder;
import com.seibel.distanthorizons.core.pos.DhSectionPos;
import org.jetbrains.annotations.Nullable;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Remembers which sections are the same as the ones on the server, so nothing has to be transferred twice. */
class SharedSectionStates
{
	private static final DhLogger LOGGER = new DhLoggerBuilder().build();
	
	private static final int FILE_VERSION = 1;
	
	static class State
	{
		/** the server's revision this section was last synchronized with, 0 if that never happened */
		int revision = 0;
		/** what the server had at that revision */
		int contentHash = 0;
		int finishedChunks = 0;
		int exploredChunks = 0;
		
		/** chunks that were received from the game's server but not uploaded yet, they are newer than everything else */
		int changedChunks = 0;
		/** something changed that may be useful for other players */
		boolean uploadCheckNeeded = false;
		
		// not saved //
		
		/** goes up with every change, used to notice changes that happen during an upload */
		int changeCount = 0;
		long lastChangeMs = 0;
		long nextUploadMs = 0;
	}
	
	
	
	private final File file;
	/** the server's database this file belongs to */
	private UUID storeId;
	private volatile boolean changed = false;
	
	/** accessing a state's values needs its lock */
	private final ConcurrentHashMap<Long, State> stateByPos = new ConcurrentHashMap<>();
	
	
	
	SharedSectionStates(File file, UUID storeId)
	{
		this.file = file;
		this.storeId = storeId;
		if (!file.exists())
		{
			return;
		}
		
		try (DataInputStream in = new DataInputStream(new BufferedInputStream(Files.newInputStream(file.toPath()))))
		{
			if (in.readInt() != FILE_VERSION
				|| !new UUID(in.readLong(), in.readLong()).equals(storeId))
			{
				LOGGER.info("The server's shared terrain was reset, comparing everything again.");
				return;
			}
			
			int count = in.readInt();
			for (int i = 0; i < count; i++)
			{
				long pos = DhSectionPos.encode(DhSectionPos.SECTION_BLOCK_DETAIL_LEVEL, in.readInt(), in.readInt());
				State state = new State();
				state.revision = in.readInt();
				state.contentHash = in.readInt();
				state.finishedChunks = in.readUnsignedShort();
				state.exploredChunks = in.readUnsignedShort();
				state.changedChunks = in.readUnsignedShort();
				state.uploadCheckNeeded = in.readBoolean();
				this.stateByPos.put(pos, state);
			}
		}
		catch (IOException e)
		{
			// not important enough to stop, sections are just compared again
			LOGGER.warn("Unable to read ["+file+"], error: ["+e.getMessage()+"].");
			this.stateByPos.clear();
		}
	}
	
	
	
	@Nullable
	State get(long pos) { return this.stateByPos.get(pos); }
	State getOrCreate(long pos) { return this.stateByPos.computeIfAbsent(pos, (newPos) -> new State()); }
	ConcurrentHashMap<Long, State> getAll() { return this.stateByPos; }
	
	void markChanged() { this.changed = true; }
	
	synchronized void saveIfChanged()
	{
		if (!this.changed)
		{
			return;
		}
		this.changed = false;
		
		File tempFile = new File(this.file.getPath() + ".tmp");
		try
		{
			try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(tempFile.toPath()))))
			{
				Object[] positions = this.stateByPos.keySet().toArray();
				out.writeInt(FILE_VERSION);
				out.writeLong(this.storeId.getMostSignificantBits());
				out.writeLong(this.storeId.getLeastSignificantBits());
				out.writeInt(positions.length);
				for (Object posObject : positions)
				{
					long pos = (Long) posObject;
					State state = this.getOrCreate(pos);
					synchronized (state)
					{
						out.writeInt(DhSectionPos.getX(pos));
						out.writeInt(DhSectionPos.getZ(pos));
						out.writeInt(state.revision);
						out.writeInt(state.contentHash);
						out.writeShort(state.finishedChunks);
						out.writeShort(state.exploredChunks);
						out.writeShort(state.changedChunks);
						out.writeBoolean(state.uploadCheckNeeded);
					}
				}
			}
			Files.move(tempFile.toPath(), this.file.toPath(), StandardCopyOption.REPLACE_EXISTING);
		}
		catch (IOException e)
		{
			LOGGER.warn("Unable to save ["+this.file+"], error: ["+e.getMessage()+"].");
		}
	}
	
}
