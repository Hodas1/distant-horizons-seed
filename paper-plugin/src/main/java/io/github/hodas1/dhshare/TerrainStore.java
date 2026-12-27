package io.github.hodas1.dhshare;

import java.io.File;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Stores every section exactly as it was received, the server never looks inside. <br>
 * Only used by the plugin's own thread.
 */
final class TerrainStore implements AutoCloseable
{
	record Section(int x, int z, int revision, byte flags) { }
	record SectionData(int revision, byte flags, long time, byte[] data) { }
	
	
	private final Connection connection;
	private final PreparedStatement selectIndex;
	private final PreparedStatement selectData;
	private final PreparedStatement selectRevision;
	private final PreparedStatement save;
	
	private final Map<String, Integer> worldIds = new HashMap<>();
	
	private UUID storeId;
	private int lastRevision;
	private long sectionCount;
	private long totalBytes;
	
	
	
	TerrainStore(File file) throws SQLException
	{
		try
		{
			// included in the server
			Class.forName("org.sqlite.JDBC");
		}
		catch (ClassNotFoundException e)
		{
			throw new SQLException("This server doesn't include SQLite.", e);
		}
		
		this.connection = DriverManager.getConnection("jdbc:sqlite:" + file.getPath());
		try (Statement statement = this.connection.createStatement())
		{
			statement.execute("PRAGMA journal_mode=WAL");
			statement.execute("PRAGMA synchronous=NORMAL");
			statement.execute("PRAGMA cache_size=-2048"); // 2 MB
			
			statement.execute("CREATE TABLE IF NOT EXISTS info (name TEXT PRIMARY KEY, value TEXT NOT NULL)");
			statement.execute("CREATE TABLE IF NOT EXISTS world (id INTEGER PRIMARY KEY, name TEXT UNIQUE NOT NULL, uid TEXT NOT NULL)");
			statement.execute("CREATE TABLE IF NOT EXISTS section ("
				+ "world INTEGER NOT NULL, x INTEGER NOT NULL, z INTEGER NOT NULL, "
				+ "revision INTEGER NOT NULL, flags INTEGER NOT NULL, time INTEGER NOT NULL, author TEXT NOT NULL, data BLOB NOT NULL)");
			statement.execute("CREATE UNIQUE INDEX IF NOT EXISTS section_position ON section (world, x, z)");
			// contains everything the clients ask for most, so the (much larger) data doesn't have to be read
			statement.execute("CREATE INDEX IF NOT EXISTS section_revision ON section (world, x, z, revision, flags)");
			
			this.storeId = this.readStoreId(statement);
			
			try (ResultSet result = statement.executeQuery("SELECT COALESCE(MAX(revision), 0), COUNT(*), COALESCE(SUM(LENGTH(data)), 0) FROM section"))
			{
				result.next();
				this.lastRevision = result.getInt(1);
				this.sectionCount = result.getLong(2);
				this.totalBytes = result.getLong(3);
			}
		}
		
		this.selectIndex = this.connection.prepareStatement("SELECT x, z, revision, flags FROM section INDEXED BY section_revision WHERE world = ? AND x BETWEEN ? AND ? AND z BETWEEN ? AND ?");
		this.selectData = this.connection.prepareStatement("SELECT revision, flags, time, data FROM section WHERE world = ? AND x = ? AND z = ?");
		this.selectRevision = this.connection.prepareStatement("SELECT revision, LENGTH(data) FROM section WHERE world = ? AND x = ? AND z = ?");
		this.save = this.connection.prepareStatement("INSERT INTO section (world, x, z, revision, flags, time, author, data) VALUES (?, ?, ?, ?, ?, ?, ?, ?) "
			+ "ON CONFLICT (world, x, z) DO UPDATE SET revision = excluded.revision, flags = excluded.flags, time = excluded.time, author = excluded.author, data = excluded.data");
	}
	/** lets the clients notice that the database was deleted */
	private UUID readStoreId(Statement statement) throws SQLException
	{
		try (ResultSet result = statement.executeQuery("SELECT value FROM info WHERE name = 'id'"))
		{
			if (result.next())
			{
				return UUID.fromString(result.getString(1));
			}
		}
		UUID id = UUID.randomUUID();
		statement.execute("INSERT INTO info (name, value) VALUES ('id', '" + id + "')");
		return id;
	}
	
	
	
	UUID getStoreId() { return this.storeId; }
	long getSectionCount() { return this.sectionCount; }
	long getTotalBytes() { return this.totalBytes; }
	
	/** @return how many sections were deleted because the world was replaced by a new one */
	int addWorld(String name, UUID uid) throws SQLException
	{
		int deleted = 0;
		try (PreparedStatement select = this.connection.prepareStatement("SELECT id, uid FROM world WHERE name = ?"))
		{
			select.setString(1, name);
			try (ResultSet result = select.executeQuery())
			{
				if (result.next())
				{
					int id = result.getInt(1);
					if (!uid.toString().equals(result.getString(2)))
					{
						try (PreparedStatement delete = this.connection.prepareStatement("DELETE FROM section WHERE world = ?"))
						{
							delete.setInt(1, id);
							deleted = delete.executeUpdate();
						}
						try (PreparedStatement update = this.connection.prepareStatement("UPDATE world SET uid = ? WHERE id = ?"))
						{
							update.setString(1, uid.toString());
							update.setInt(2, id);
							update.executeUpdate();
						}
						this.updateTotals();
						
						// the clients would otherwise think they already know some of the new sections
						this.storeId = UUID.randomUUID();
						try (PreparedStatement update = this.connection.prepareStatement("UPDATE info SET value = ? WHERE name = 'id'"))
						{
							update.setString(1, this.storeId.toString());
							update.executeUpdate();
						}
					}
					this.worldIds.put(name, id);
					return deleted;
				}
			}
		}
		
		try (PreparedStatement insert = this.connection.prepareStatement("INSERT INTO world (name, uid) VALUES (?, ?)", Statement.RETURN_GENERATED_KEYS))
		{
			insert.setString(1, name);
			insert.setString(2, uid.toString());
			insert.executeUpdate();
			try (ResultSet keys = insert.getGeneratedKeys())
			{
				keys.next();
				this.worldIds.put(name, keys.getInt(1));
			}
		}
		return deleted;
	}
	private void updateTotals() throws SQLException
	{
		try (Statement statement = this.connection.createStatement();
			ResultSet result = statement.executeQuery("SELECT COUNT(*), COALESCE(SUM(LENGTH(data)), 0) FROM section"))
		{
			result.next();
			this.sectionCount = result.getLong(1);
			this.totalBytes = result.getLong(2);
		}
	}
	
	boolean hasWorld(String name) { return this.worldIds.containsKey(name); }
	
	
	
	List<Section> getRegion(String world, int regionX, int regionZ) throws SQLException
	{
		this.selectIndex.setInt(1, this.worldIds.get(world));
		this.selectIndex.setInt(2, regionX * Protocol.REGION_WIDTH);
		this.selectIndex.setInt(3, regionX * Protocol.REGION_WIDTH + Protocol.REGION_WIDTH - 1);
		this.selectIndex.setInt(4, regionZ * Protocol.REGION_WIDTH);
		this.selectIndex.setInt(5, regionZ * Protocol.REGION_WIDTH + Protocol.REGION_WIDTH - 1);
		
		ArrayList<Section> sections = new ArrayList<>();
		try (ResultSet result = this.selectIndex.executeQuery())
		{
			while (result.next())
			{
				sections.add(new Section(result.getInt(1), result.getInt(2), result.getInt(3), result.getByte(4)));
			}
		}
		return sections;
	}
	
	/** @return null if nobody shared this section yet */
	SectionData get(String world, int x, int z) throws SQLException
	{
		this.selectData.setInt(1, this.worldIds.get(world));
		this.selectData.setInt(2, x);
		this.selectData.setInt(3, z);
		try (ResultSet result = this.selectData.executeQuery())
		{
			return result.next()
				? new SectionData(result.getInt(1), result.getByte(2), result.getLong(3), result.getBytes(4))
				: null;
		}
	}
	
	/** result of {@link TerrainStore#put}, the revision is the one that is stored now */
	record PutResult(byte result, int revision) { }
	
	/**
	 * @param baseRevision the revision the new data is based on, 0 if there was none.
	 * 			Nothing is saved if somebody else saved a newer one in the meantime.
	 */
	PutResult put(String world, int x, int z, int baseRevision, byte flags, byte[] data, UUID author, long maxTotalBytes) throws SQLException
	{
		int worldId = this.worldIds.get(world);
		this.selectRevision.setInt(1, worldId);
		this.selectRevision.setInt(2, x);
		this.selectRevision.setInt(3, z);
		int currentRevision = 0;
		int currentBytes = 0;
		try (ResultSet result = this.selectRevision.executeQuery())
		{
			if (result.next())
			{
				currentRevision = result.getInt(1);
				currentBytes = result.getInt(2);
			}
		}
		
		if (currentRevision != baseRevision)
		{
			return new PutResult(Protocol.CONFLICT, currentRevision);
		}
		// known areas can still change if the limit is reached, but not without any limit
		long newTotalBytes = this.totalBytes - currentBytes + data.length;
		if (data.length > currentBytes && newTotalBytes > (currentRevision == 0 ? maxTotalBytes : maxTotalBytes + maxTotalBytes / 4))
		{
			return new PutResult(Protocol.REFUSED, 0);
		}
		
		int revision = this.lastRevision + 1;
		this.save.setInt(1, worldId);
		this.save.setInt(2, x);
		this.save.setInt(3, z);
		this.save.setInt(4, revision);
		this.save.setInt(5, flags);
		this.save.setLong(6, System.currentTimeMillis());
		this.save.setString(7, author.toString());
		this.save.setBytes(8, data);
		this.save.executeUpdate();
		
		this.lastRevision = revision;
		this.totalBytes = newTotalBytes;
		if (currentRevision == 0)
		{
			this.sectionCount++;
		}
		return new PutResult(Protocol.STORED, revision);
	}
	
	@Override
	public void close() throws SQLException { this.connection.close(); }
	
}
