package tests;

import com.seibel.distanthorizons.core.generation.seedterrain.SeedBuilding;
import com.seibel.distanthorizons.core.generation.seedterrain.SeedTerrainCache;
import com.seibel.distanthorizons.core.wrapperInterfaces.block.IBlockStateWrapper;
import org.junit.Assert;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Random;

public class SeedTerrainCacheTest
{
	private static final int SIZE = 65 * 65;
	private static final long KEY = SeedTerrainCache.createKey(123L, "test");
	
	@Rule
	public TemporaryFolder folder = new TemporaryFolder();
	
	private static class Terrain
	{
		final float[] height = new float[SIZE];
		final int[] biome = new int[SIZE];
	}
	
	/** already rounded */
	private static Terrain createTerrain(int seed, int step)
	{
		Terrain terrain = new Terrain();
		Random random = new Random(seed);
		float unitsPerBlock = Math.max(2.0f, 32.0f / step);
		float height = -20.0f;
		for (int i = 0; i < SIZE; i++)
		{
			height = Math.max(-64.0f, Math.min(320.0f, height + (random.nextFloat() - 0.5f) * 20.0f));
			terrain.height[i] = Math.round(height * unitsPerBlock) / unitsPerBlock;
			terrain.biome[i] = (i / 500 + seed) % 256;
		}
		return terrain;
	}
	private static void assertSaved(SeedTerrainCache cache, long pos, int step, Terrain expected)
	{
		Terrain loaded = new Terrain();
		Assert.assertTrue("position " + pos, cache.loadTerrain(pos, step, loaded.height, loaded.biome, SIZE));
		Assert.assertArrayEquals(expected.height, loaded.height, 0.0f);
		Assert.assertArrayEquals(expected.biome, loaded.biome);
	}
	private static boolean isSaved(SeedTerrainCache cache, long pos)
	{
		Terrain loaded = new Terrain();
		return cache.loadTerrain(pos, 4, loaded.height, loaded.biome, SIZE);
	}
	private File getFile() { return new File(this.folder.getRoot(), SeedTerrainCache.FILE_NAME); }
	
	
	
	@Test
	public void testTerrainIsStillThereAfterReopening()
	{
		int[] steps = { 1, 4, 16, 256 };
		try (SeedTerrainCache cache = new SeedTerrainCache(this.folder.getRoot(), KEY))
		{
			for (int i = 0; i < steps.length; i++)
			{
				Terrain terrain = createTerrain(i, steps[i]);
				Assert.assertFalse(isSaved(cache, i));
				cache.saveTerrain(i, steps[i], terrain.height, terrain.biome, SIZE);
				assertSaved(cache, i, steps[i], terrain);
			}
		}
		try (SeedTerrainCache cache = new SeedTerrainCache(this.folder.getRoot(), KEY))
		{
			for (int i = 0; i < steps.length; i++)
			{
				assertSaved(cache, i, steps[i], createTerrain(i, steps[i]));
			}
			Assert.assertFalse(isSaved(cache, steps.length));
		}
	}
	
	@Test
	public void testBuildings()
	{
		SeedBuilding house = new SeedBuilding(-100, 60, 7, -90, 70, 20, createBlock("minecraft:oak_planks"), createBlock("minecraft:oak_stairs"), SeedBuilding.ERoof.GABLE, true);
		SeedBuilding temple = new SeedBuilding(30_000_000, -5, 1, 30_000_020, 9, 21, createBlock("minecraft:sandstone"), createBlock("minecraft:sandstone"), SeedBuilding.ERoof.PYRAMID, false);
		try (SeedTerrainCache cache = new SeedTerrainCache(this.folder.getRoot(), KEY))
		{
			Assert.assertNull(cache.loadBuildings(5L, SeedTerrainCacheTest::createBlock));
			cache.saveBuildings(5L, Arrays.asList(house, temple));
			cache.saveBuildings(6L, Collections.emptyList());
		}
		try (SeedTerrainCache cache = new SeedTerrainCache(this.folder.getRoot(), KEY))
		{
			List<SeedBuilding> buildings = cache.loadBuildings(5L, SeedTerrainCacheTest::createBlock);
			Assert.assertNotNull(buildings);
			Assert.assertEquals(2, buildings.size());
			assertSame(house, buildings.get(0));
			assertSame(temple, buildings.get(1));
			// it's known that there aren't any
			Assert.assertEquals(Collections.emptyList(), cache.loadBuildings(6L, SeedTerrainCacheTest::createBlock));
			Assert.assertFalse("terrain and buildings are separate", isSaved(cache, 5L));
		}
	}
	private static void assertSame(SeedBuilding expected, SeedBuilding actual)
	{
		Assert.assertArrayEquals(
			new int[] { expected.minX, expected.minY, expected.minZ, expected.maxX, expected.maxY, expected.maxZ },
			new int[] { actual.minX, actual.minY, actual.minZ, actual.maxX, actual.maxY, actual.maxZ });
		Assert.assertEquals(expected.wallBlock.getSerialString(), actual.wallBlock.getSerialString());
		Assert.assertEquals(expected.roofBlock.getSerialString(), actual.roofBlock.getSerialString());
		Assert.assertEquals(expected.roof, actual.roof);
		// depends on whether it stands on the ground
		Assert.assertEquals(expected.getBottom(1000), actual.getBottom(1000));
	}
	private static IBlockStateWrapper createBlock(String name)
	{
		return (IBlockStateWrapper) Proxy.newProxyInstance(SeedTerrainCacheTest.class.getClassLoader(), new Class<?>[] { IBlockStateWrapper.class },
			(proxy, method, args) ->
			{
				if (method.getName().equals("getSerialString"))
				{
					return name;
				}
				throw new UnsupportedOperationException(method.getName());
			});
	}
	
	@Test
	public void testOtherSeedOrVersionIsntUsed()
	{
		Terrain terrain = createTerrain(1, 4);
		try (SeedTerrainCache cache = new SeedTerrainCache(this.folder.getRoot(), KEY))
		{
			cache.saveTerrain(1L, 4, terrain.height, terrain.biome, SIZE);
		}
		Assert.assertNotEquals(KEY, SeedTerrainCache.createKey(124L, "test"));
		Assert.assertNotEquals(KEY, SeedTerrainCache.createKey(123L, "test2"));
		try (SeedTerrainCache cache = new SeedTerrainCache(this.folder.getRoot(), SeedTerrainCache.createKey(124L, "test")))
		{
			Assert.assertFalse(isSaved(cache, 1L));
		}
	}
	
	/** IE after a crash */
	@Test
	public void testIncompleteEntryIsReplaced() throws IOException
	{
		Terrain first = createTerrain(1, 4);
		Terrain second = createTerrain(2, 4);
		try (SeedTerrainCache cache = new SeedTerrainCache(this.folder.getRoot(), KEY))
		{
			cache.saveTerrain(1L, 4, first.height, first.biome, SIZE);
			cache.saveTerrain(2L, 4, second.height, second.biome, SIZE);
		}
		try (RandomAccessFile file = new RandomAccessFile(this.getFile(), "rw"))
		{
			file.setLength(file.length() - 100);
		}
		for (int i = 0; i < 2; i++)
		{
			try (SeedTerrainCache cache = new SeedTerrainCache(this.folder.getRoot(), KEY))
			{
				assertSaved(cache, 1L, 4, first);
				Assert.assertEquals(i == 1, isSaved(cache, 2L));
				cache.saveTerrain(2L, 4, second.height, second.biome, SIZE);
				assertSaved(cache, 2L, 4, second);
			}
		}
	}
	
	@Test
	public void testDamagedEntryIsCalculatedAgain() throws IOException
	{
		Terrain terrain = createTerrain(1, 4);
		try (SeedTerrainCache cache = new SeedTerrainCache(this.folder.getRoot(), KEY))
		{
			cache.saveTerrain(1L, 4, terrain.height, terrain.biome, SIZE);
		}
		try (RandomAccessFile file = new RandomAccessFile(this.getFile(), "rw"))
		{
			file.seek(file.length() / 2);
			int value = file.read();
			file.seek(file.length() / 2);
			file.write(value ^ 0x55);
		}
		try (SeedTerrainCache cache = new SeedTerrainCache(this.folder.getRoot(), KEY))
		{
			Assert.assertFalse(isSaved(cache, 1L));
			cache.saveTerrain(1L, 4, terrain.height, terrain.biome, SIZE);
			assertSaved(cache, 1L, 4, terrain);
		}
	}
	
	@Test
	public void testFileSizeIsLimited()
	{
		long maxBytes = 50_000;
		Terrain terrain = createTerrain(1, 4);
		try (SeedTerrainCache cache = new SeedTerrainCache(this.folder.getRoot(), KEY, maxBytes))
		{
			for (int i = 0; i < 50; i++)
			{
				cache.saveTerrain(i, 4, terrain.height, terrain.biome, SIZE);
			}
			Assert.assertTrue(isSaved(cache, 0));
			Assert.assertFalse(isSaved(cache, 49));
		}
		Assert.assertTrue(this.getFile().length() <= maxBytes);
		try (SeedTerrainCache cache = new SeedTerrainCache(this.folder.getRoot(), KEY, maxBytes))
		{
			// has space for the terrain that's needed now
			cache.saveTerrain(49, 4, terrain.height, terrain.biome, SIZE);
			assertSaved(cache, 49, 4, terrain);
		}
	}
	
	/** nothing should fail if the file can't be used */
	@Test
	public void testUsedTwice()
	{
		Terrain terrain = createTerrain(1, 4);
		try (SeedTerrainCache cache = new SeedTerrainCache(this.folder.getRoot(), KEY);
			SeedTerrainCache second = new SeedTerrainCache(this.folder.getRoot(), KEY))
		{
			cache.saveTerrain(1L, 4, terrain.height, terrain.biome, SIZE);
			Assert.assertFalse(isSaved(second, 1L));
			second.saveTerrain(2L, 4, terrain.height, terrain.biome, SIZE);
			assertSaved(cache, 1L, 4, terrain);
			
			cache.close();
			Assert.assertFalse(isSaved(cache, 1L));
			cache.saveTerrain(3L, 4, terrain.height, terrain.biome, SIZE);
		}
	}
	
}
