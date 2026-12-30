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

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;

/**
 * Has to match <code>Protocol</code> in the server plugin. <br>
 * Every message starts with a byte for its type. Positions are in sections, one section is 64x64 blocks.
 */
public final class SharedTerrainProtocol
{
	public static final String CHANNEL_NAMESPACE = "dhseed";
	public static final String CHANNEL_PATH = "share";
	public static final short VERSION = 1;
	
	/** one region is 32x32 sections */
	static final int REGION_WIDTH = 32;
	/** clients can't send more than 32767 bytes at once */
	static final int MAX_PART_BYTES = 30_000;
	/** the server may use a lower limit */
	static final int MAX_SECTION_BYTES = 1_000_000;
	static final int MAX_POSITIONS = 64;
	static final int MAX_PLAYERS = 500;
	
	// from the client
	static final byte HELLO = 1;
	static final byte GET_INDEX = 2;
	static final byte GET_SECTIONS = 3;
	static final byte PUT_PART = 4;
	static final byte CLAIM = 5;
	
	/** sent after the version in {@link #HELLO}, older versions of the plugin ignore it */
	static final byte HELLO_WANTS_PLAYERS = 1;
	
	// from the server
	static final byte WELCOME = 1;
	static final byte INDEX = 2;
	static final byte SECTION_PART = 3;
	static final byte PUT_RESULT = 4;
	static final byte CHANGED = 5;
	static final byte CLAIM_RESULT = 6;
	/** where the other players in the same world are, see {@link FarPlayers} */
	static final byte PLAYERS = 7;
	
	static final byte STORED = 0;
	static final byte CONFLICT = 1;
	static final byte REFUSED = 2;
	
	static final byte FLAG_UPLOAD_ALLOWED = 1;
	static final byte FLAG_HAS_SEED = 2;
	static final byte FLAG_SHARES_PLAYERS = 4;
	
	/** the section contains at least one chunk that was sent by the server, not only generated ones */
	static final byte SECTION_FLAG_EXPLORED = 1;
	
	
	
	private SharedTerrainProtocol() { }
	
	
	
	static DataInputStream read(byte[] message) { return new DataInputStream(new ByteArrayInputStream(message)); }
	
	interface IWriter
	{
		void write(DataOutputStream out) throws IOException;
	}
	static byte[] write(byte type, IWriter writer)
	{
		ByteArrayOutputStream bytes = new ByteArrayOutputStream(256);
		try (DataOutputStream out = new DataOutputStream(bytes))
		{
			out.writeByte(type);
			writer.write(out);
		}
		catch (IOException e)
		{
			throw new IllegalStateException(e); // can't happen in memory
		}
		return bytes.toByteArray();
	}
	
}
