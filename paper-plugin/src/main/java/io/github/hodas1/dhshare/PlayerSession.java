package io.github.hodas1.dhshare;

import java.util.ArrayDeque;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/** Everything that's known about a connected player who has the mod. */
final class PlayerSession
{
	record Request(String world, int x, int z) { }
	
	/** a section that's being received */
	static final class Upload
	{
		final int id;
		final String world;
		final int x;
		final int z;
		final int baseRevision;
		final byte flags;
		final byte[][] parts;
		int receivedParts = 0;
		int receivedBytes = 0;
		
		Upload(int id, String world, int x, int z, int baseRevision, byte flags, int partCount)
		{
			this.id = id;
			this.world = world;
			this.x = x;
			this.z = z;
			this.baseRevision = baseRevision;
			this.flags = flags;
			this.parts = new byte[partCount][];
		}
	}
	
	
	
	final UUID playerId;
	
	/** written by the plugin's thread, sent by the server's thread */
	final ConcurrentLinkedQueue<byte[]> outgoing = new ConcurrentLinkedQueue<>();
	final AtomicInteger outgoingBytes = new AtomicInteger();
	/** true while more sections are being read from the database */
	final AtomicBoolean refilling = new AtomicBoolean();
	
	// only used by the plugin's thread //
	
	final ArrayDeque<Request> requests = new ArrayDeque<>();
	volatile boolean hasRequests = false;
	Upload upload = null;
	
	// only used by the server's thread //
	
	double downloadBudget = 0;
	double uploadBudget;
	
	
	
	PlayerSession(UUID playerId, double uploadBudget)
	{
		this.playerId = playerId;
		this.uploadBudget = uploadBudget;
	}
	
	void send(byte[] message)
	{
		this.outgoingBytes.addAndGet(message.length);
		this.outgoing.add(message);
	}
	
}
