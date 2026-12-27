package tests;

import com.seibel.distanthorizons.core.file.structure.ISaveStructure;
import com.seibel.distanthorizons.core.file.structure.ServerFolderFinder;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;

public class ServerFolderFinderTest
{
	private static final String LEVEL = "abc@minecraft@@overworld";
	private static final String ADDRESS = "play.example.com";
	
	@Rule
	public TemporaryFolder folder = new TemporaryFolder();
	private File root;
	
	@Before
	public void setUp() { this.root = this.folder.getRoot(); }
	
	private File getFolder(String serverName) { return new File(new File(this.root, serverName), LEVEL); }
	private File createFolder(String serverName, String address, long time) throws IOException
	{
		File levelFolder = this.getFolder(serverName);
		Assert.assertTrue(levelFolder.mkdirs());
		File database = new File(levelFolder, ISaveStructure.DATABASE_NAME);
		Assert.assertTrue(database.createNewFile());
		Assert.assertTrue(database.setLastModified(time));
		if (address != null)
		{
			ServerFolderFinder.saveAddress(levelFolder, address);
		}
		return levelFolder;
	}
	
	
	
	@Test
	public void testRenamedServer() throws IOException
	{
		this.createFolder("older", ADDRESS, 1_000_000L);
		File newest = this.createFolder("newer", " Play.Example.com:25565 ", 2_000_000L);
		Assert.assertEquals(newest, ServerFolderFinder.find(this.root, this.getFolder("new name"), ADDRESS));
	}
	
	@Test
	public void testFolderWithTheCurrentNameIsPreferred() throws IOException
	{
		this.createFolder("other", ADDRESS, 2_000_000L);
		File current = this.createFolder("current", null, 1_000_000L);
		Assert.assertEquals(current, ServerFolderFinder.find(this.root, current, ADDRESS));
	}
	
	/** other servers can have the same seed, but what was built there is different */
	@Test
	public void testOtherServersArentUsed() throws IOException
	{
		this.createFolder("other address", "other.example.com", 1_000_000L);
		this.createFolder("other port", ADDRESS + ":25566", 1_000_000L);
		this.createFolder("unknown address", null, 1_000_000L);
		File expected = this.getFolder("new name");
		Assert.assertEquals(expected, ServerFolderFinder.find(this.root, expected, ADDRESS));
		Assert.assertEquals(expected, ServerFolderFinder.find(this.root, expected, ""));
	}
	
	@Test
	public void testNoFolders()
	{
		File expected = this.getFolder("new name");
		Assert.assertEquals(expected, ServerFolderFinder.find(new File(this.root, "missing"), expected, ADDRESS));
	}
	
}
