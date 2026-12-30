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

import com.seibel.distanthorizons.core.config.Config;
import com.seibel.distanthorizons.core.dependencyInjection.SingletonInjector;
import com.seibel.distanthorizons.core.logging.DhLogger;
import com.seibel.distanthorizons.core.logging.DhLoggerBuilder;
import com.seibel.distanthorizons.core.util.ThreadUtil;
import com.seibel.distanthorizons.core.wrapperInterfaces.misc.ISharedTerrainPacketSender;
import com.seibel.distanthorizons.core.wrapperInterfaces.worldGeneration.ISeedWorldProvider;
import org.jetbrains.annotations.Nullable;

import java.io.DataInputStream;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;

/**
 * Talks to servers that have the "Distant Horizons Share" plugin, 
 * which passes the terrain every player explored or generated on to the others. <br>
 * The server itself never generates anything.
 * 
 * @see SharedTerrainLevel
 */
public class SharedTerrainClient
{
	private static final DhLogger LOGGER = new DhLoggerBuilder().build();
	
	/** the first level isn't loaded before the server answered, since the answer can contain the seed */
	private static final long MAX_ANSWER_TIME_IN_MS = 4_000;
	private static final long HELLO_RETRY_TIME_IN_MS = 20_000;
	
	@Nullable
	private final ISharedTerrainPacketSender packetSender = SingletonInjector.INSTANCE.get(ISharedTerrainPacketSender.class);
	
	/** everything that isn't trivial runs here, low priority so it never affects the FPS */
	private final ThreadPoolExecutor executor = ThreadUtil.makeThreadPool(1, "Shared Terrain", Thread.MIN_PRIORITY, true);
	
	private final ConcurrentHashMap<String, SharedTerrainLevel> levelByDimension = new ConcurrentHashMap<>();
	/** where the other players are, if the server sends it */
	public final FarPlayers farPlayers = new FarPlayers();
	
	private long firstHelloMs = 0;
	private long lastHelloMs = 0;
	private int helloCount = 0;
	
	/** null until the server answered */
	@Nullable
	private volatile ServerInfo serverInfo = null;
	private volatile boolean incompatible = false;
	private volatile boolean closed = false;
	
	/** waiting until sending them doesn't exceed the server's limit */
	private final ArrayDeque<byte[]> uploadQueue = new ArrayDeque<>();
	private double uploadBudget = 0;
	private long lastTickMs = 0;
	
	static class ServerInfo
	{
		final UUID storeId;
		final int maxSectionBytes;
		final int uploadBytesPerSecond;
		final boolean uploadAllowed;
		
		ServerInfo(UUID storeId, int maxSectionBytes, int uploadBytesPerSecond, boolean uploadAllowed)
		{
			this.storeId = storeId;
			this.maxSectionBytes = maxSectionBytes;
			this.uploadBytesPerSecond = uploadBytesPerSecond;
			this.uploadAllowed = uploadAllowed;
		}
	}
	
	
	
	//============//
	// connection //
	//============//
	//region
	
	/** the connection is also used to get the other players' positions */
	private boolean canConnect()
	{
		return !this.closed
			&& this.packetSender != null
			&& !this.incompatible
			&& (Config.Client.SeedTerrain.shareTerrain.get() || Config.Client.SeedTerrain.showFarPlayers.get())
			&& this.packetSender.canSendToServer();
	}
	/** for sharing terrain */
	private boolean canBeUsed() { return this.canConnect() && Config.Client.SeedTerrain.shareTerrain.get(); }
	
	/** @return null if the server doesn't share terrain (yet) */
	@Nullable
	ServerInfo getServerInfo() { return this.canBeUsed() ? this.serverInfo : null; }
	
	/** @return false if the server's answer could still change how levels are loaded */
	public synchronized boolean isReadyForLevels()
	{
		this.sayHello();
		return this.serverInfo != null
			|| !this.canBeUsed()
			|| System.currentTimeMillis() - this.firstHelloMs > MAX_ANSWER_TIME_IN_MS;
	}
	
	private synchronized void sayHello()
	{
		long now = System.currentTimeMillis();
		if (this.serverInfo != null
			|| !this.canConnect()
			|| now - this.lastHelloMs < HELLO_RETRY_TIME_IN_MS
			|| this.helloCount >= 3)
		{
			return;
		}
		
		if (this.firstHelloMs == 0)
		{
			this.firstHelloMs = now;
		}
		this.lastHelloMs = now;
		this.helloCount++;
		byte flags = Config.Client.SeedTerrain.showFarPlayers.get() ? SharedTerrainProtocol.HELLO_WANTS_PLAYERS : 0;
		this.send(SharedTerrainProtocol.write(SharedTerrainProtocol.HELLO, out ->
		{
			out.writeShort(SharedTerrainProtocol.VERSION);
			out.writeByte(flags);
		}));
	}
	
	/** called multiple times per second */
	public void tick()
	{
		this.sayHello();
		
		ServerInfo serverInfo = this.getServerInfo();
		if (serverInfo == null)
		{
			return;
		}
		
		synchronized (this.uploadQueue)
		{
			long now = System.currentTimeMillis();
			double seconds = Math.min((now - this.lastTickMs) / 1000.0, 0.5);
			this.lastTickMs = now;
			this.uploadBudget = Math.min(this.uploadBudget + seconds * serverInfo.uploadBytesPerSecond, Math.max(serverInfo.uploadBytesPerSecond, SharedTerrainProtocol.MAX_PART_BYTES));
			while (this.uploadBudget > 0 && !this.uploadQueue.isEmpty())
			{
				byte[] message = this.uploadQueue.poll();
				this.uploadBudget -= message.length;
				this.send(message);
			}
		}
	}
	
	void send(byte[] message)
	{
		if (this.packetSender == null || this.closed)
		{
			return;
		}
		
		try
		{
			this.packetSender.sendToServer(message);
		}
		catch (Exception e)
		{
			// the connection was closed
			LOGGER.debug("Unable to send a message for shared terrain, error: ["+e.getMessage()+"].");
		}
	}
	/** for large messages, sent as soon as the server's limit allows it */
	void queueUpload(byte[] message)
	{
		synchronized (this.uploadQueue)
		{
			this.uploadQueue.add(message);
		}
	}
	
	//endregion
	
	
	
	//==========//
	// messages //
	//==========//
	//region
	
	/** can be called from any thread */
	public void onMessage(byte[] message)
	{
		if (message.length == 0)
		{
			return;
		}
		
		// the level may already wait for this one
		if (message[0] == SharedTerrainProtocol.WELCOME)
		{
			this.handleMessage(message);
		}
		else
		{
			this.execute(() -> this.handleMessage(message));
		}
	}
	private void handleMessage(byte[] message)
	{
		try (DataInputStream in = SharedTerrainProtocol.read(message))
		{
			byte type = in.readByte();
			if (type == SharedTerrainProtocol.WELCOME)
			{
				this.onWelcome(in);
				return;
			}
			
			String dimensionName = in.readUTF();
			if (type == SharedTerrainProtocol.PLAYERS)
			{
				this.farPlayers.onMessage(dimensionName, in);
				return;
			}
			
			SharedTerrainLevel level = this.levelByDimension.get(dimensionName);
			if (level != null)
			{
				level.onMessage(type, in);
			}
		}
		catch (IOException e)
		{
			LOGGER.warn("Unable to read a message about shared terrain, error: ["+e.getMessage()+"].");
		}
	}
	private void onWelcome(DataInputStream in) throws IOException
	{
		short version = in.readShort();
		if (version != SharedTerrainProtocol.VERSION)
		{
			this.incompatible = true;
			LOGGER.warn("This server shares terrain between players, but it uses "+(version > SharedTerrainProtocol.VERSION ? "a newer" : "an older")+" version ["+version+"] than this mod ["+SharedTerrainProtocol.VERSION+"].");
			return;
		}
		
		UUID storeId = new UUID(in.readLong(), in.readLong());
		int maxSectionBytes = in.readInt();
		int uploadBytesPerSecond = in.readInt();
		byte flags = in.readByte();
		long seed = in.readLong();
		if (maxSectionBytes <= 0 || uploadBytesPerSecond <= 0)
		{
			throw new IOException("Invalid limits.");
		}
		
		boolean hasSeed = (flags & SharedTerrainProtocol.FLAG_HAS_SEED) != 0;
		ISeedWorldProvider seedWorldProvider = SingletonInjector.INSTANCE.get(ISeedWorldProvider.class);
		if (hasSeed && seedWorldProvider != null)
		{
			seedWorldProvider.setServerSeed(seed);
		}
		
		boolean uploadAllowed = (flags & SharedTerrainProtocol.FLAG_UPLOAD_ALLOWED) != 0;
		this.serverInfo = new ServerInfo(storeId, Math.min(maxSectionBytes, SharedTerrainProtocol.MAX_SECTION_BYTES), uploadBytesPerSecond, uploadAllowed);
		boolean sharesPlayers = (flags & SharedTerrainProtocol.FLAG_SHARES_PLAYERS) != 0;
		LOGGER.info("This server shares terrain between players, uploads allowed: ["+uploadAllowed+"], provides its seed: ["+hasSeed+"], shows far away players: ["+sharesPlayers+"].");
	}
	
	void execute(Runnable runnable)
	{
		try
		{
			this.executor.execute(() ->
			{
				try
				{
					runnable.run();
				}
				catch (Exception e)
				{
					if (!this.closed)
					{
						LOGGER.error("Unexpected problem with shared terrain, error: ["+e.getMessage()+"].", e);
					}
				}
			});
		}
		catch (RejectedExecutionException ignored) { /* already closed */ }
	}
	
	//endregion
	
	
	
	//========//
	// levels //
	//========//
	//region
	
	void addLevel(String dimensionName, SharedTerrainLevel level) { this.levelByDimension.put(dimensionName, level); }
	void removeLevel(String dimensionName, SharedTerrainLevel level) { this.levelByDimension.remove(dimensionName, level); }
	
	/** the levels have to be closed first */
	public void close()
	{
		this.closed = true;
		this.executor.shutdown();
		this.farPlayers.clear();
		synchronized (this.uploadQueue)
		{
			this.uploadQueue.clear();
		}
	}
	
	//endregion
	
}
