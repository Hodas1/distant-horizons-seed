package tests;

import com.seibel.distanthorizons.core.generation.seedterrain.SeedStructureSolver;
import com.seibel.distanthorizons.core.generation.seedterrain.SeedStructureSolver.Observation;
import com.seibel.distanthorizons.core.generation.seedterrain.SeedStructureSolver.Placement;
import org.junit.Assert;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/** Finds the lower 48 bits of made-up worlds from structures, and compares their positions with what Minecraft calculates. */
public class SeedStructureTest
{
	private static final long SEED = 20261228L;
	private static final long LOWER_48_BITS = (1L << 48) - 1;
	
	
	
	/** where Minecraft 26.4's RandomSpreadStructurePlacement puts them in the world with this seed */
	@Test
	public void testSamePositionsAsMinecraft()
	{
		assertStart(Placement.VILLAGE, 9487, 92, 9509, 85);
		assertStart(Placement.DESERT_PYRAMID, 4129, -7261, 4144, -7246);
		assertStart(Placement.SWAMP_HUT, 956, 2471, 929, 2486);
		assertStart(Placement.SHIPWRECK, 3916, -3498, 3921, -3489);
		assertStart(Placement.OCEAN_RUIN, -1759, -9454, -1757, -9456);
		assertStart(Placement.RUINED_PORTAL, -9369, 4381, -9384, 4360);
		assertStart(Placement.ANCIENT_CITY, 6447, -6084, 6434, -6088);
		assertStart(Placement.MONUMENT, 3907, 5456, 3914, 5448);
		assertStart(Placement.MANSION, -7093, 734, -7078, 749);
		assertStart(Placement.TRIAL_CHAMBERS, 2642, 7622, 2633, 7628);
	}
	private static void assertStart(Placement placement, int chunkX, int chunkZ, int startX, int startZ)
	{
		int[] start = placement.getStartChunk(SEED, chunkX, chunkZ);
		Assert.assertEquals(placement.name, startX, start[0]);
		Assert.assertEquals(placement.name, startZ, start[1]);
	}
	
	@Test
	public void testFindsSeed()
	{
		Random random = new Random(7);
		for (int run = 0; run < 4; run++)
		{
			long seed = random.nextLong();
			List<Observation> observations = createObservations(seed, random, 
				Placement.VILLAGE, Placement.VILLAGE, Placement.VILLAGE, Placement.VILLAGE, 
				Placement.RUINED_PORTAL, Placement.RUINED_PORTAL, Placement.DESERT_PYRAMID, Placement.SWAMP_HUT);
			Assert.assertTrue(SeedStructureSolver.isSolvable(observations));
			
			List<Long> seeds = SeedStructureSolver.findStructureSeeds(observations, 2, () -> false);
			Assert.assertEquals(1, seeds.size());
			Assert.assertEquals(seed & LOWER_48_BITS, (long) seeds.get(0));
		}
	}
	
	@Test
	public void testNotEnoughStructures()
	{
		Random random = new Random(8);
		long seed = random.nextLong();
		// these say a lot about the lowest bits, but too little about the others
		Assert.assertFalse(SeedStructureSolver.isSolvable(createObservations(seed, random, 
			Placement.DESERT_PYRAMID, Placement.DESERT_PYRAMID, Placement.SWAMP_HUT, Placement.JUNGLE_TEMPLE, Placement.IGLOO)));
		// nothing about the lowest bits
		Assert.assertFalse(SeedStructureSolver.isSolvable(createObservations(seed, random, 
			Placement.RUINED_PORTAL, Placement.RUINED_PORTAL, Placement.RUINED_PORTAL, Placement.RUINED_PORTAL, Placement.RUINED_PORTAL, Placement.RUINED_PORTAL)));
	}
	
	@Test
	public void testWrongStructureFindsNothing()
	{
		Random random = new Random(9);
		long seed = random.nextLong();
		List<Observation> observations = createObservations(seed, random, 
			Placement.VILLAGE, Placement.VILLAGE, Placement.VILLAGE, Placement.VILLAGE, 
			Placement.RUINED_PORTAL, Placement.RUINED_PORTAL, Placement.DESERT_PYRAMID, Placement.SWAMP_HUT);
		// a village one chunk next to where it really is, as if it was recognized wrong
		Observation village = observations.get(0);
		int[] start = Placement.VILLAGE.getStartChunk(seed, village.regionX * Placement.VILLAGE.spacing, village.regionZ * Placement.VILLAGE.spacing);
		int movedX = (village.offsetX == 0) ? start[0] + 1 : start[0] - 1;
		observations.set(0, new Observation(Placement.VILLAGE, movedX, start[1]));
		
		Assert.assertFalse(SeedStructureSolver.findStructureSeeds(observations, 2, () -> false).contains(seed & LOWER_48_BITS));
		// a structure that can't start there at all
		observations.add(new Observation(Placement.SHIPWRECK, 22, 0));
		Assert.assertTrue(SeedStructureSolver.findStructureSeeds(observations, 2, () -> false).isEmpty());
	}
	
	private static List<Observation> createObservations(long seed, Random random, Placement... placements)
	{
		ArrayList<Observation> observations = new ArrayList<>();
		for (Placement placement : placements)
		{
			Observation observation;
			do
			{
				int[] start = placement.getStartChunk(seed, random.nextInt(400) - 200, random.nextInt(400) - 200);
				observation = new Observation(placement, start[0], start[1]);
			}
			while (observations.contains(observation));
			observations.add(observation);
		}
		return observations;
	}
	
}
