package tests;

import com.seibel.distanthorizons.core.generation.seedterrain.SeedNetherSolver;
import org.junit.Assert;
import org.junit.Test;

/** Compares the calculated Nether with what Minecraft itself generates (without caves and structures). */
public class SeedNetherTest
{
	private static final long SEED = 123456789L;
	
	private static class Column
	{
		final int x;
		final int z;
		final String biome;
		final int[] boundaries;
		
		Column(int x, int z, String biome, int[] boundaries)
		{
			this.x = x;
			this.z = z;
			this.biome = biome;
			this.boundaries = boundaries;
		}
	}
	
	/** calculated with the formula of Minecraft 26.3 */
	private static final Column[] COLUMNS = {
		new Column(0, 0, "minecraft:nether_wastes", new int[] { 108, 65 }),
		new Column(101, -203, "minecraft:soul_sand_valley", new int[] { 86, 61, 34, 24 }),
		new Column(-1000, 777, "minecraft:nether_wastes", new int[] { 114, 62, 50, 40 }),
		new Column(4096, 4096, "minecraft:soul_sand_valley", new int[] { 81, 72, 38, 24 }),
		new Column(-12345, -6789, "minecraft:crimson_forest", new int[] { 65, 64, 44, 34 }),
		new Column(30001, -29999, "minecraft:nether_wastes", new int[] { 110, 22 }),
		new Column(512, -2048, "minecraft:crimson_forest", new int[] { 102, 84 }),
		new Column(-777, 12, "minecraft:nether_wastes", new int[] { 113, 62, 52, 32 }),
		new Column(250000, -125000, "minecraft:nether_wastes", new int[] { 108, 92 }),
	};
	
	
	
	@Test
	public void testSameTerrainAsMinecraft()
	{
		SeedNetherSolver solver = new SeedNetherSolver(SEED);
		SeedNetherSolver.Grid grid = new SeedNetherSolver.Grid();
		for (Column column : COLUMNS)
		{
			String name = "column [" + column.x + "," + column.z + "]";
			solver.solve(grid, column.x, column.z, 1, 1, 1);
			Assert.assertEquals(name, column.biome, SeedNetherSolver.BIOME_NAMES[grid.biome[0]]);
			Assert.assertEquals(name, column.boundaries.length, grid.boundaryCount[0]);
			for (int i = 0; i < column.boundaries.length; i++)
			{
				// octaves that are too small to be seen are skipped
				Assert.assertEquals(name, column.boundaries[i], grid.boundaries[i], 1);
			}
		}
	}
	
	/** a column has to be the same no matter which grid it's part of */
	@Test
	public void testColumnsDontDependOnTheGrid()
	{
		SeedNetherSolver solver = new SeedNetherSolver(SEED);
		SeedNetherSolver.Grid grid = new SeedNetherSolver.Grid();
		SeedNetherSolver.Grid single = new SeedNetherSolver.Grid();
		int minX = -75;
		int minZ = 131;
		int size = 16;
		for (int step = 1; step <= 2; step++)
		{
			solver.solve(grid, minX, minZ, step, size, size);
			for (int i = 0; i < size * size; i += 7)
			{
				solver.solve(single, minX + (i / size) * step, minZ + (i % size) * step, step, 1, 1);
				Assert.assertEquals(single.biome[0], grid.biome[i]);
				Assert.assertEquals(single.boundaryCount[0], grid.boundaryCount[i]);
				for (int b = 0; b < single.boundaryCount[0]; b++)
				{
					Assert.assertEquals(single.boundaries[b], grid.boundaries[i * SeedNetherSolver.MAX_BOUNDARIES + b]);
				}
			}
		}
	}
	
	@Test
	public void testAlwaysClosed()
	{
		SeedNetherSolver solver = new SeedNetherSolver(SEED);
		SeedNetherSolver.Grid grid = new SeedNetherSolver.Grid();
		for (int step = 1; step <= 16; step *= 2)
		{
			solver.solve(grid, 5000 * step, -3000, step, 64, 64);
			for (int i = 0; i < 64 * 64; i++)
			{
				int count = grid.boundaryCount[i];
				// starts and ends with solid rock, so there's one ceiling for each floor
				Assert.assertEquals(0, count & 1);
				Assert.assertTrue(count <= SeedNetherSolver.MAX_BOUNDARIES);
				int lastY = SeedNetherSolver.TOP_Y;
				for (int b = 0; b < count; b++)
				{
					int y = grid.boundaries[i * SeedNetherSolver.MAX_BOUNDARIES + b];
					Assert.assertTrue(y > 0 && y < lastY);
					lastY = y;
				}
			}
		}
	}
	
}
