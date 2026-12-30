package io.github.hodas1.dhshare;

import io.github.hodas1.dhshare.PlayerSession.Request;
import io.github.hodas1.dhshare.PlayerSession.Upload;
import io.github.hodas1.dhshare.TerrainStore.PutResult;
import io.github.hodas1.dhshare.TerrainStore.Section;
import io.github.hodas1.dhshare.TerrainStore.SectionData;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.world.WorldLoadEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.messaging.PluginMessageListener;
import org.bukkit.potion.PotionEffectType;
import org.jetbrains.annotations.NotNull;

import java.io.DataInputStream;
import java.io.File;
import java.io.IOException;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;

/**
 * Collects the distant terrain from the players' computers and sends it to everyone else. <br>
 * Nothing is generated here. All files are accessed on a single thread, 
 * the server's own thread only passes the messages on.
 */
public final class SharePlugin extends JavaPlugin implements Listener, PluginMessageListener
{
	/** read ahead at most this much per player */
	private static final int REFILL_BELOW_BYTES = 128 * 1024;
	/** the mod never gets close to this, further answers are dropped */
	private static final int MAX_OUTGOING_BYTES = 8 * 1024 * 1024;
	/** small messages also need some work, for example searching the database */
	private static final int REQUEST_COST_BYTES = 2 * 1024;
	private static final long CLAIM_TIME_IN_MS = TimeUnit.SECONDS.toMillis(90);
	private static final int MAX_CLAIMS_PER_PLAYER = 64;
	/** twice per second, the mod moves them smoothly in between */
	private static final int PLAYER_UPDATE_TICKS = 10;
	
	private record Position(String world, int x, int z) { }
	private record Claim(UUID player, long expirationTime) { }
	
	
	private final Map<UUID, PlayerSession> sessions = new ConcurrentHashMap<>();
	/** which player's computer generates which section, only used by the plugin's thread */
	private final Map<Position, Claim> claims = new HashMap<>();
	
	private ExecutorService executor;
	private volatile TerrainStore store;
	
	// config //
	private double downloadBytesPerTick;
	private double totalDownloadBytesPerTick;
	private int uploadBytesPerSecond;
	private long maxStorageBytes;
	private boolean shareSeed;
	private boolean sharePlayers;
	private Set<String> excludedWorlds = Set.of();
	
	private double totalDownloadBudget = 0;
	private boolean storageFullLogged = false;
	private final AtomicLong sentBytes = new AtomicLong();
	private final AtomicLong receivedBytes = new AtomicLong();
	
	
	
	//=========//
	// startup //
	//=========//
	
	@Override
	public void onEnable()
	{
		this.saveDefaultConfig();
		this.downloadBytesPerTick = Math.max(1, this.getConfig().getInt("max-download-per-player", 512)) * 1024.0 / 20;
		this.totalDownloadBytesPerTick = Math.max(1, this.getConfig().getInt("max-download-total", 4096)) * 1024.0 / 20;
		this.uploadBytesPerSecond = Math.max(1, this.getConfig().getInt("max-upload-per-player", 256)) * 1024;
		this.maxStorageBytes = Math.max(1L, this.getConfig().getLong("max-storage-megabytes", 2048)) * 1024 * 1024;
		this.shareSeed = this.getConfig().getBoolean("share-seed", false);
		this.sharePlayers = this.getConfig().getBoolean("share-player-positions", true);
		this.excludedWorlds = Set.copyOf(this.getConfig().getStringList("excluded-worlds"));
		
		try
		{
			this.store = new TerrainStore(new File(this.getDataFolder(), "terrain.db"));
		}
		catch (SQLException e)
		{
			this.getLogger().log(Level.SEVERE, "Unable to open the terrain database, nothing will be shared.", e);
			this.getServer().getPluginManager().disablePlugin(this);
			return;
		}
		
		this.executor = Executors.newSingleThreadExecutor(runnable ->
		{
			Thread thread = new Thread(runnable, "Distant Horizons Share");
			thread.setDaemon(true);
			thread.setPriority(Thread.MIN_PRIORITY);
			return thread;
		});
		for (World world : this.getServer().getWorlds())
		{
			this.addWorld(world);
		}
		
		this.getServer().getPluginManager().registerEvents(this, this);
		this.getServer().getMessenger().registerOutgoingPluginChannel(this, Protocol.CHANNEL);
		this.getServer().getMessenger().registerIncomingPluginChannel(this, Protocol.CHANNEL, this);
		this.getServer().getScheduler().runTaskTimer(this, this::sendQueuedMessages, 1, 1);
		if (this.sharePlayers)
		{
			this.getServer().getScheduler().runTaskTimer(this, this::sendPlayerPositions, PLAYER_UPDATE_TICKS, PLAYER_UPDATE_TICKS);
		}
		
		this.getLogger().info("Sharing " + this.store.getSectionCount() + " sections (" + toMegabytes(this.store.getTotalBytes()) + " MB)."
			+ (this.shareSeed ? " The seed is sent to every player who has the mod." : "")
			+ (this.sharePlayers ? " Players with the mod see where the others are." : ""));
	}
	
	@Override
	public void onDisable()
	{
		if (this.executor != null)
		{
			this.executor.shutdown();
			try
			{
				if (!this.executor.awaitTermination(20, TimeUnit.SECONDS))
				{
					this.getLogger().warning("The database is still busy, the last changes may be lost.");
				}
			}
			catch (InterruptedException e)
			{
				Thread.currentThread().interrupt();
			}
		}
		if (this.store != null)
		{
			try
			{
				this.store.close();
			}
			catch (SQLException e)
			{
				this.getLogger().log(Level.WARNING, "Unable to close the terrain database.", e);
			}
		}
		this.sessions.clear();
	}
	
	@EventHandler
	public void onWorldLoad(WorldLoadEvent event) { this.addWorld(event.getWorld()); }
	private void addWorld(World world)
	{
		String name = world.getKey().toString();
		UUID uid = world.getUID();
		if (this.excludedWorlds.contains(name))
		{
			return;
		}
		this.run(() ->
		{
			int deleted = this.store.addWorld(name, uid);
			if (deleted > 0)
			{
				this.getLogger().info("The world " + name + " was replaced, " + deleted + " old sections were deleted.");
			}
		});
	}
	
	private interface Task
	{
		void run() throws SQLException, IOException;
	}
	private void run(Task task)
	{
		try
		{
			this.executor.execute(() ->
			{
				try
				{
					task.run();
				}
				catch (Exception e)
				{
					this.getLogger().log(Level.WARNING, "Unexpected problem while sharing terrain.", e);
				}
			});
		}
		catch (RejectedExecutionException ignored) { /* the server is stopping */ }
	}
	
	
	
	//==========//
	// messages //
	//==========//
	
	@Override
	public void onPluginMessageReceived(@NotNull String channel, @NotNull Player player, byte @NotNull [] message)
	{
		if (!channel.equals(Protocol.CHANNEL) || message.length == 0)
		{
			return;
		}
		
		UUID playerId = player.getUniqueId();
		PlayerSession session = this.sessions.get(playerId);
		if (message[0] == Protocol.HELLO)
		{
			boolean terrainAllowed = player.hasPermission("distanthorizonsshare.download");
			// the byte after the version
			boolean wantsPlayers = message.length >= 4 && (message[3] & Protocol.HELLO_WANTS_PLAYERS) != 0;
			boolean playersAllowed = this.sharePlayers && wantsPlayers && player.hasPermission("distanthorizonsshare.players");
			if (!terrainAllowed && !playersAllowed)
			{
				return;
			}
			// saying hello again doesn't reset the limit
			double uploadBudget = (session != null ? session.uploadBudget : this.getMaxUploadBudget()) - REQUEST_COST_BYTES;
			if (uploadBudget < 0)
			{
				return;
			}
			session = new PlayerSession(playerId, uploadBudget, terrainAllowed, playersAllowed);
			this.sessions.put(playerId, session);
			
			boolean uploadAllowed = terrainAllowed && player.hasPermission("distanthorizonsshare.upload");
			long seed = this.shareSeed ? player.getWorld().getSeed() : 0;
			PlayerSession newSession = session;
			this.run(() -> this.onHello(newSession, message, uploadAllowed, seed));
			return;
		}
		if (session == null || !session.terrainAllowed)
		{
			return;
		}
		
		// the mod respects the limit, so this only happens if somebody tries to flood the server
		int cost = message.length + (message[0] == Protocol.PUT_PART ? 0 : REQUEST_COST_BYTES);
		if (session.uploadBudget < cost)
		{
			return;
		}
		session.uploadBudget -= cost;
		if (message[0] == Protocol.PUT_PART && !player.hasPermission("distanthorizonsshare.upload"))
		{
			return;
		}
		this.receivedBytes.addAndGet(message.length);
		
		PlayerSession finalSession = session;
		this.run(() ->
		{
			try (DataInputStream in = Protocol.read(message))
			{
				switch (in.readByte())
				{
					case Protocol.GET_INDEX -> this.onGetIndex(finalSession, in);
					case Protocol.GET_SECTIONS -> this.onGetSections(finalSession, in);
					case Protocol.PUT_PART -> this.onPutPart(finalSession, in);
					case Protocol.CLAIM -> this.onClaim(finalSession, in);
					default -> { }
				}
			}
			catch (IOException e)
			{
				// an incomplete message, there's nothing useful to do with it
				this.getLogger().fine("Ignored a broken message from " + finalSession.playerId + ".");
			}
		});
	}
	
	private void onHello(PlayerSession session, byte[] message, boolean uploadAllowed, long seed) throws IOException
	{
		short clientVersion;
		try (DataInputStream in = Protocol.read(message))
		{
			in.readByte();
			clientVersion = in.readShort();
		}
		if (clientVersion != Protocol.VERSION)
		{
			this.sessions.remove(session.playerId, session);
		}
		
		// also sent if the version doesn't match, so the mod can tell the player
		UUID storeId = this.store.getStoreId();
		session.send(Protocol.write(Protocol.WELCOME, out ->
		{
			out.writeShort(Protocol.VERSION);
			out.writeLong(storeId.getMostSignificantBits());
			out.writeLong(storeId.getLeastSignificantBits());
			out.writeInt(Protocol.MAX_SECTION_BYTES);
			out.writeInt(this.uploadBytesPerSecond);
			out.writeByte((uploadAllowed ? Protocol.FLAG_UPLOAD_ALLOWED : 0) 
				| (this.shareSeed ? Protocol.FLAG_HAS_SEED : 0) 
				| (session.playersAllowed ? Protocol.FLAG_SHARES_PLAYERS : 0));
			out.writeLong(seed);
		}));
	}
	
	private void onGetIndex(PlayerSession session, DataInputStream in) throws IOException, SQLException
	{
		String world = in.readUTF();
		int count = readCount(in);
		for (int i = 0; i < count && session.outgoingBytes.get() < MAX_OUTGOING_BYTES; i++)
		{
			int regionX = in.readInt();
			int regionZ = in.readInt();
			List<Section> sections = this.store.hasWorld(world) && isInWorld(regionX * (long) Protocol.REGION_WIDTH) && isInWorld(regionZ * (long) Protocol.REGION_WIDTH)
				? this.store.getRegion(world, regionX, regionZ)
				: List.of();
			session.send(Protocol.write(Protocol.INDEX, out ->
			{
				out.writeUTF(world);
				out.writeInt(regionX);
				out.writeInt(regionZ);
				out.writeShort(sections.size());
				for (Section section : sections)
				{
					out.writeShort((section.x() - regionX * Protocol.REGION_WIDTH) * Protocol.REGION_WIDTH + (section.z() - regionZ * Protocol.REGION_WIDTH));
					out.writeInt(section.revision());
					out.writeByte(section.flags());
				}
			}));
		}
	}
	
	private void onGetSections(PlayerSession session, DataInputStream in) throws IOException, SQLException
	{
		String world = in.readUTF();
		int count = readCount(in);
		if (!this.store.hasWorld(world))
		{
			return;
		}
		for (int i = 0; i < count && session.requests.size() < Protocol.MAX_POSITIONS; i++)
		{
			session.requests.add(new Request(world, in.readInt(), in.readInt()));
		}
		this.readRequestedSections(session);
	}
	/** only a few sections are kept in memory, the next ones are read once these were sent */
	private void readRequestedSections(PlayerSession session) throws SQLException
	{
		while (!session.requests.isEmpty() && session.outgoingBytes.get() < REFILL_BELOW_BYTES)
		{
			Request request = session.requests.poll();
			SectionData section = this.store.get(request.world(), request.x(), request.z());
			if (section == null)
			{
				continue;
			}
			
			byte[] data = section.data();
			int partCount = Math.max(1, (data.length + Protocol.MAX_PART_BYTES - 1) / Protocol.MAX_PART_BYTES);
			for (int part = 0; part < partCount; part++)
			{
				int start = part * Protocol.MAX_PART_BYTES;
				int length = Math.min(Protocol.MAX_PART_BYTES, data.length - start);
				int partIndex = part;
				session.send(Protocol.write(Protocol.SECTION_PART, out ->
				{
					out.writeUTF(request.world());
					out.writeInt(request.x());
					out.writeInt(request.z());
					out.writeInt(section.revision());
					out.writeByte(section.flags());
					out.writeLong(section.time());
					out.writeShort(partIndex);
					out.writeShort(partCount);
					out.write(data, start, length);
				}));
			}
		}
		session.hasRequests = !session.requests.isEmpty();
	}
	
	private void onPutPart(PlayerSession session, DataInputStream in) throws IOException, SQLException
	{
		String world = in.readUTF();
		int x = in.readInt();
		int z = in.readInt();
		int baseRevision = in.readInt();
		byte flags = in.readByte();
		int uploadId = in.readInt();
		int partIndex = in.readUnsignedShort();
		int partCount = in.readUnsignedShort();
		if (!this.store.hasWorld(world)
			|| !isInWorld(x) || !isInWorld(z)
			|| partCount == 0 || partCount > Protocol.MAX_PARTS || partIndex >= partCount)
		{
			session.send(putResult(world, x, z, Protocol.REFUSED, 0));
			return;
		}
		
		
		// only one section is uploaded at a time
		Upload upload = session.upload;
		if (upload == null || upload.id != uploadId)
		{
			upload = new Upload(uploadId, world, x, z, baseRevision, flags, partCount);
			session.upload = upload;
		}
		if (partIndex >= upload.parts.length || upload.parts[partIndex] != null)
		{
			return;
		}
		byte[] part = in.readAllBytes();
		upload.receivedBytes += part.length;
		if (upload.receivedBytes > Protocol.MAX_SECTION_BYTES)
		{
			session.upload = null;
			session.send(putResult(world, x, z, Protocol.REFUSED, 0));
			return;
		}
		upload.parts[partIndex] = part;
		upload.receivedParts++;
		if (upload.receivedParts < upload.parts.length)
		{
			return;
		}
		session.upload = null;
		
		
		byte[] data = new byte[upload.receivedBytes];
		int length = 0;
		for (byte[] uploadPart : upload.parts)
		{
			System.arraycopy(uploadPart, 0, data, length, uploadPart.length);
			length += uploadPart.length;
		}
		PutResult result = this.store.put(upload.world, upload.x, upload.z, upload.baseRevision, upload.flags, data, session.playerId, this.maxStorageBytes);
		session.send(putResult(upload.world, upload.x, upload.z, result.result(), result.revision()));
		
		if (result.result() == Protocol.STORED)
		{
			this.claims.remove(new Position(upload.world, upload.x, upload.z));
			
			// everybody decides on their own if they need it
			Upload stored = upload;
			byte[] changed = Protocol.write(Protocol.CHANGED, out ->
			{
				out.writeUTF(stored.world);
				out.writeInt(stored.x);
				out.writeInt(stored.z);
				out.writeInt(result.revision());
				out.writeByte(stored.flags);
			});
			for (PlayerSession other : this.sessions.values())
			{
				if (other != session && other.outgoingBytes.get() < MAX_OUTGOING_BYTES)
				{
					other.send(changed);
				}
			}
		}
		else if (result.result() == Protocol.REFUSED && !this.storageFullLogged)
		{
			this.storageFullLogged = true;
			this.getLogger().warning("The shared terrain reached the limit set by max-storage-megabytes, new areas aren't stored anymore.");
		}
	}
	private static byte[] putResult(String world, int x, int z, byte result, int revision)
	{
		return Protocol.write(Protocol.PUT_RESULT, out ->
		{
			out.writeUTF(world);
			out.writeInt(x);
			out.writeInt(z);
			out.writeByte(result);
			out.writeInt(revision);
		});
	}
	
	/** makes sure that two computers don't generate the same section */
	private void onClaim(PlayerSession session, DataInputStream in) throws IOException
	{
		String world = in.readUTF();
		int count = readCount(in);
		
		long now = System.currentTimeMillis();
		int ownClaims = 0;
		for (Iterator<Claim> iterator = this.claims.values().iterator(); iterator.hasNext(); )
		{
			Claim claim = iterator.next();
			if (claim.expirationTime() < now)
			{
				iterator.remove();
			}
			else if (claim.player().equals(session.playerId))
			{
				ownClaims++;
			}
		}
		
		record Answer(int x, int z, boolean granted) { }
		ArrayList<Answer> answers = new ArrayList<>(count);
		for (int i = 0; i < count; i++)
		{
			int x = in.readInt();
			int z = in.readInt();
			Position position = new Position(world, x, z);
			Claim existingClaim = this.claims.get(position);
			boolean own = existingClaim != null && existingClaim.player().equals(session.playerId);
			boolean granted = own || (existingClaim == null && ownClaims < MAX_CLAIMS_PER_PLAYER && this.store.hasWorld(world));
			if (granted)
			{
				this.claims.put(position, new Claim(session.playerId, now + CLAIM_TIME_IN_MS));
				ownClaims += own ? 0 : 1;
			}
			answers.add(new Answer(x, z, granted));
		}
		session.send(Protocol.write(Protocol.CLAIM_RESULT, out ->
		{
			out.writeUTF(world);
			out.writeByte(answers.size());
			for (Answer answer : answers)
			{
				out.writeInt(answer.x());
				out.writeInt(answer.z());
				out.writeBoolean(answer.granted());
			}
		}));
	}
	
	/** always enough for a whole message, no matter how low the limit is */
	private double getMaxUploadBudget() { return Math.max(this.uploadBytesPerSecond * 4.0, Protocol.MAX_PART_BYTES * 2); }
	private static int readCount(DataInputStream in) throws IOException { return Math.min(in.readUnsignedByte(), Protocol.MAX_POSITIONS); }
	/** the world border is at 30 million blocks */
	private static boolean isInWorld(long sectionPos) { return Math.abs(sectionPos) <= 30_000_000 / 64 + Protocol.REGION_WIDTH; }
	
	
	
	//=========//
	// sending //
	//=========//
	
	/** called every tick, spreads the data out so it never slows down the game's own messages */
	private void sendQueuedMessages()
	{
		this.totalDownloadBudget = Math.min(this.totalDownloadBudget + this.totalDownloadBytesPerTick, Math.max(this.totalDownloadBytesPerTick * 4, Protocol.MAX_PART_BYTES * 2));
		for (PlayerSession session : this.sessions.values())
		{
			session.uploadBudget = Math.min(session.uploadBudget + this.uploadBytesPerSecond * 1.5 / 20, this.getMaxUploadBudget());
			session.downloadBudget = Math.min(session.downloadBudget + this.downloadBytesPerTick, Math.max(this.downloadBytesPerTick * 4, Protocol.MAX_PART_BYTES * 2));
			if (session.outgoing.isEmpty() && !session.hasRequests)
			{
				continue;
			}
			
			Player player = this.getServer().getPlayer(session.playerId);
			if (player == null)
			{
				continue;
			}
			
			// going slightly below zero is fine, it's subtracted from the next ticks
			while (session.downloadBudget > 0 && this.totalDownloadBudget > 0)
			{
				byte[] message = session.outgoing.poll();
				if (message == null)
				{
					break;
				}
				session.outgoingBytes.addAndGet(-message.length);
				session.downloadBudget -= message.length;
				this.totalDownloadBudget -= message.length;
				this.sentBytes.addAndGet(message.length);
				player.sendPluginMessage(this, Protocol.CHANNEL, message);
			}
			
			if (session.hasRequests
				&& session.outgoingBytes.get() < REFILL_BELOW_BYTES / 2
				&& session.refilling.compareAndSet(false, true))
			{
				this.run(() ->
				{
					try
					{
						this.readRequestedSections(session);
					}
					finally
					{
						session.refilling.set(false);
					}
				});
			}
		}
	}
	
	/** 
	 * Called every {@link #PLAYER_UPDATE_TICKS} on the server's thread. 
	 * The mod only draws the players it doesn't already see, so everyone in the same world is sent. 
	 */
	private void sendPlayerPositions()
	{
		HashMap<World, List<Player>> shownPlayersByWorld = new HashMap<>();
		for (Player player : this.getServer().getOnlinePlayers())
		{
			if (player.getGameMode() == GameMode.SPECTATOR
				|| player.isDead()
				|| player.hasPotionEffect(PotionEffectType.INVISIBILITY)
				|| player.hasPermission("distanthorizonsshare.players.hidden"))
			{
				continue;
			}
			shownPlayersByWorld.computeIfAbsent(player.getWorld(), (world) -> new ArrayList<>()).add(player);
		}
		
		for (PlayerSession session : this.sessions.values())
		{
			if (!session.playersAllowed)
			{
				continue;
			}
			Player viewer = this.getServer().getPlayer(session.playerId);
			if (viewer == null)
			{
				continue;
			}
			
			ArrayList<Player> shownPlayers = new ArrayList<>();
			for (Player player : shownPlayersByWorld.getOrDefault(viewer.getWorld(), List.of()))
			{
				// for example hidden by a vanish plugin
				if (player != viewer 
					&& viewer.canSee(player)
					&& shownPlayers.size() < Protocol.MAX_PLAYERS)
				{
					shownPlayers.add(player);
				}
			}
			if (shownPlayers.isEmpty() && session.sentPlayerCount == 0)
			{
				continue;
			}
			session.sentPlayerCount = shownPlayers.size();
			
			String worldName = viewer.getWorld().getKey().toString();
			byte[] message = Protocol.write(Protocol.PLAYERS, out ->
			{
				out.writeUTF(worldName);
				out.writeShort(shownPlayers.size());
				for (Player player : shownPlayers)
				{
					Location location = player.getLocation();
					out.writeLong(player.getUniqueId().getMostSignificantBits());
					out.writeLong(player.getUniqueId().getLeastSignificantBits());
					out.writeUTF(player.getName());
					out.writeDouble(location.getX());
					out.writeDouble(location.getY());
					out.writeDouble(location.getZ());
				}
			});
			this.sentBytes.addAndGet(message.length);
			viewer.sendPluginMessage(this, Protocol.CHANNEL, message);
		}
	}
	
	@EventHandler
	public void onQuit(PlayerQuitEvent event)
	{
		UUID playerId = event.getPlayer().getUniqueId();
		if (this.sessions.remove(playerId) != null)
		{
			// somebody else can generate these now
			this.run(() -> this.claims.values().removeIf(claim -> claim.player().equals(playerId)));
		}
	}
	
	
	
	//=========//
	// command //
	//=========//
	
	@Override
	public boolean onCommand(@NotNull CommandSender sender, @NotNull Command command, @NotNull String label, @NotNull String @NotNull [] args)
	{
		this.run(() ->
		{
			long now = System.currentTimeMillis();
			long activeClaims = this.claims.values().stream().filter(claim -> claim.expirationTime() >= now).count();
			String text = "Shared terrain: " + this.store.getSectionCount() + " sections (" + toMegabytes(this.store.getTotalBytes()) + " MB), "
				+ "players with the mod: " + this.sessions.size() + ", "
				+ "being generated by players: " + activeClaims + ", "
				+ "since the start " + toMegabytes(this.receivedBytes.get()) + " MB received and " + toMegabytes(this.sentBytes.get()) + " MB sent.";
			this.getServer().getScheduler().runTask(this, () -> sender.sendMessage(text));
		});
		return true;
	}
	
	private static String toMegabytes(long bytes) { return String.format(java.util.Locale.ROOT, "%.1f", bytes / 1024.0 / 1024.0); }
	
}
