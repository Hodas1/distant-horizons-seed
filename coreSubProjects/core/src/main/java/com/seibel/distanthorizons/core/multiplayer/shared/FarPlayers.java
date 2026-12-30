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

import java.io.DataInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Where the other players on the server are, also far outside the distance the server sends players. <br>
 * Only servers with the "Distant Horizons Share" plugin send them, see {@link SharedTerrainProtocol#PLAYERS}. <br><br>
 * 
 * Written by the shared terrain thread, read by the render thread.
 */
public class FarPlayers
{
	/** the server sends the positions twice per second, the players are moved smoothly in between */
	private static final long MOVE_TIME_IN_MS = 500;
	/** anything further is a teleport */
	private static final double MAX_MOVE_DISTANCE = 96;
	/** the server stopped sending them, for example because the plugin was removed */
	private static final long MAX_AGE_IN_MS = 10_000;
	
	private volatile String dimensionName = "";
	/** replaced as a whole, never changed */
	private volatile Map<UUID, FarPlayer> playerById = Collections.emptyMap();
	private volatile long lastMessageMs = 0;
	
	
	
	/** Doesn't change, a new one is made for each position the server sends. */
	public static final class FarPlayer
	{
		public final UUID id;
		public final String name;
		
		private final double fromX;
		private final double fromY;
		private final double fromZ;
		private final double toX;
		private final double toY;
		private final double toZ;
		private final long moveStartMs;
		
		FarPlayer(UUID id, String name, double fromX, double fromY, double fromZ, double toX, double toY, double toZ, long moveStartMs)
		{
			this.id = id;
			this.name = name;
			this.fromX = fromX;
			this.fromY = fromY;
			this.fromZ = fromZ;
			this.toX = toX;
			this.toY = toY;
			this.toZ = toZ;
			this.moveStartMs = moveStartMs;
		}
		
		/** @return 0 at the last position, 1 at the newest one */
		private double getProgress(long nowMs) { return Math.max(0, Math.min(1, (nowMs - this.moveStartMs) / (double) MOVE_TIME_IN_MS)); }
		public double getX(long nowMs) { return this.fromX + (this.toX - this.fromX) * this.getProgress(nowMs); }
		public double getY(long nowMs) { return this.fromY + (this.toY - this.fromY) * this.getProgress(nowMs); }
		public double getZ(long nowMs) { return this.fromZ + (this.toZ - this.fromZ) * this.getProgress(nowMs); }
		
		FarPlayer moveTo(String name, double x, double y, double z, long nowMs)
		{
			double startX = this.getX(nowMs);
			double startY = this.getY(nowMs);
			double startZ = this.getZ(nowMs);
			double distanceSquared = (x - startX) * (x - startX) + (y - startY) * (y - startY) + (z - startZ) * (z - startZ);
			if (distanceSquared > MAX_MOVE_DISTANCE * MAX_MOVE_DISTANCE)
			{
				return new FarPlayer(this.id, name, x, y, z, x, y, z, nowMs);
			}
			return new FarPlayer(this.id, name, startX, startY, startZ, x, y, z, nowMs);
		}
	}
	
	
	
	/** The message starts after the dimension, see {@link SharedTerrainProtocol#PLAYERS}. */
	void onMessage(String dimensionName, DataInputStream in) throws IOException
	{
		long nowMs = System.currentTimeMillis();
		Map<UUID, FarPlayer> lastPlayers = dimensionName.equals(this.dimensionName) ? this.playerById : Collections.emptyMap();
		
		int count = Math.min(in.readUnsignedShort(), SharedTerrainProtocol.MAX_PLAYERS);
		HashMap<UUID, FarPlayer> players = new HashMap<>(count * 2);
		for (int i = 0; i < count; i++)
		{
			UUID id = new UUID(in.readLong(), in.readLong());
			String name = in.readUTF();
			double x = in.readDouble();
			double y = in.readDouble();
			double z = in.readDouble();
			if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z))
			{
				continue;
			}
			
			FarPlayer lastPlayer = lastPlayers.get(id);
			players.put(id, lastPlayer != null
				? lastPlayer.moveTo(name, x, y, z, nowMs)
				: new FarPlayer(id, name, x, y, z, x, y, z, nowMs));
		}
		
		this.playerById = players;
		this.dimensionName = dimensionName;
		this.lastMessageMs = nowMs;
	}
	
	/** @return the players in that dimension, empty if the server doesn't send them */
	public List<FarPlayer> getPlayers(String dimensionName)
	{
		Map<UUID, FarPlayer> players = this.playerById;
		if (players.isEmpty()
			|| !dimensionName.equals(this.dimensionName)
			|| System.currentTimeMillis() - this.lastMessageMs > MAX_AGE_IN_MS)
		{
			return Collections.emptyList();
		}
		return new ArrayList<>(players.values());
	}
	
	void clear() { this.playerById = Collections.emptyMap(); }
	
}
