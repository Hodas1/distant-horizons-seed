package tests;

import com.seibel.distanthorizons.core.generation.seedterrain.SeedNbtReader;
import com.seibel.distanthorizons.core.generation.seedterrain.SeedStructureDetector;
import com.seibel.distanthorizons.core.generation.seedterrain.SeedStructureDetector.Detection;
import com.seibel.distanthorizons.core.generation.seedterrain.SeedStructureDetector.Status;
import com.seibel.distanthorizons.core.generation.seedterrain.SeedStructureSolver.Placement;
import org.junit.Assert;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPOutputStream;

/** Places structures in made-up worlds and checks that they're recognized where they start. */
public class SeedStructureDetectorTest
{
	private static final long SEED = 20261228L;
	
	
	
	@Test
	public void testRotatedTemplate()
	{
		for (int rotation = 0; rotation < 4; rotation++)
		{
			int[] start = Placement.VILLAGE.getStartChunk(SEED, 100 + rotation * 40, -60);
			World world = new World();
			int[] bell = world.placeTemplate(createTemplate(), rotation, start[0] * 16, 70, start[1] * 16);
			
			Detection detection = createDetector(12).detect(bell[0], bell[1], bell[2], "bell", world);
			Assert.assertEquals(Status.FOUND, detection.status);
			Assert.assertEquals(Placement.VILLAGE, detection.observation.placement);
			Assert.assertEquals(start[0], detection.observation.regionX * 34 + detection.observation.offsetX);
			Assert.assertEquals(start[1], detection.observation.regionZ * 34 + detection.observation.offsetZ);
		}
	}
	
	@Test
	public void testNotAtChunkCorner()
	{
		int[] start = Placement.VILLAGE.getStartChunk(SEED, 0, 0);
		World world = new World();
		int[] bell = world.placeTemplate(createTemplate(), 1, start[0] * 16 + 3, 70, start[1] * 16);
		Assert.assertEquals(Status.NOT_FOUND, createDetector(12).detect(bell[0], bell[1], bell[2], "bell", world).status);
	}
	
	@Test
	public void testChangedBlocks()
	{
		int[] start = Placement.VILLAGE.getStartChunk(SEED, 0, 0);
		World world = new World();
		int[] bell = world.placeTemplate(createTemplate(), 2, start[0] * 16, 70, start[1] * 16);
		
		// a few blocks taken by players or replaced by Minecraft
		world.replaceEvery("cobblestone", "dirt", 5);
		Assert.assertEquals(Status.FOUND, createDetector(12).detect(bell[0], bell[1], bell[2], "bell", world).status);
		// only the bell is left
		world.replaceEvery("cobblestone", "dirt", 1);
		Assert.assertEquals(Status.NOT_FOUND, createDetector(12).detect(bell[0], bell[1], bell[2], "bell", world).status);
	}
	
	@Test
	public void testMissingChunks()
	{
		int[] start = Placement.VILLAGE.getStartChunk(SEED, 0, 0);
		World world = new World();
		int[] bell = world.placeTemplate(createTemplate(), 0, start[0] * 16, 70, start[1] * 16);
		world.unknownFromX = bell[0] + 2;
		
		Assert.assertEquals(Status.NEEDS_MORE_CHUNKS, createDetector(60).detect(bell[0], bell[1], bell[2], "bell", world).status);
		world.unknownFromX = Integer.MAX_VALUE;
		Assert.assertEquals(Status.FOUND, createDetector(60).detect(bell[0], bell[1], bell[2], "bell", world).status);
	}
	
	@Test
	public void testDesertPyramid() 
	{
		// the parts that are checked are the same in every direction
		int[] start = Placement.DESERT_PYRAMID.getStartChunk(SEED, -500, 300);
		int centerX = start[0] * 16 + 10;
		int centerZ = start[1] * 16 + 10;
		World world = new World();
		world.set(centerX, 64, centerZ, "blue_terracotta");
		int[][] orangeTerracotta = { {-3, 0}, {-2, 0}, {2, 0}, {3, 0}, {0, -3}, {0, -2}, {0, 2}, {0, 3}, {-1, -1}, {1, -1}, {-1, 1}, {1, 1} };
		for (int[] offset : orangeTerracotta)
		{
			world.set(centerX + offset[0], 64, centerZ + offset[1], "orange_terracotta");
		}
		world.set(centerX, 53, centerZ, "stone_pressure_plate");
		for (int x = -1; x <= 1; x++)
		{
			for (int z = -1; z <= 1; z++)
			{
				world.set(centerX + x, 51, centerZ + z, "tnt");
			}
		}
		
		Detection detection = new SeedStructureDetector().detect(centerX + 1, 51, centerZ - 1, "tnt", world);
		Assert.assertEquals(Status.FOUND, detection.status);
		Assert.assertEquals(Placement.DESERT_PYRAMID, detection.observation.placement);
		Assert.assertEquals(start[0], detection.observation.regionX * 32 + detection.observation.offsetX);
		
		// moved by a chunk it can't be a pyramid, the solver would get a wrong position
		Assert.assertEquals(Status.NOT_FOUND, new SeedStructureDetector().detect(centerX + 17, 51, centerZ, "tnt", world).status);
	}
	
	@Test
	public void testReadingNbt() throws IOException
	{
		Map<String, Object> read = SeedNbtReader.readCompressed(new ByteArrayInputStream(writeNbt(createTemplate())));
		Assert.assertEquals(Arrays.asList(9, 4, 7), read.get("size"));
		Assert.assertEquals("minecraft:bell", ((Map<?, ?>) ((List<?>) read.get("palette")).get(1)).get("Name"));
		Assert.assertEquals(((List<?>) createTemplate().get("blocks")).size(), ((List<?>) read.get("blocks")).size());
		
		SeedStructureDetector detector = new SeedStructureDetector();
		Assert.assertTrue(detector.addTemplate("village", Placement.VILLAGE, read, Collections.singletonList("bell"), false, new int[]{ 0, 0 }, 12, 0.6f));
		Assert.assertTrue(detector.getMarkerNames().contains("bell"));
	}
	
	
	
	//=========//
	// helpers //
	//=========//
	
	private static SeedStructureDetector createDetector(int minKnownCount)
	{
		SeedStructureDetector detector = new SeedStructureDetector();
		Assert.assertTrue(detector.addTemplate("village", Placement.VILLAGE, createTemplate(), Collections.singletonList("bell"), false, new int[]{ 0, 0 }, minKnownCount, 0.6f));
		return detector;
	}
	
	/** a bell on a cobblestone floor, like Minecraft's templates */
	private static Map<String, Object> createTemplate()
	{
		HashMap<String, Object> template = new HashMap<>();
		template.put("size", Arrays.asList(9, 4, 7));
		template.put("palette", Arrays.asList(state("minecraft:cobblestone"), state("minecraft:bell"), state("minecraft:torch"), 
			state("minecraft:air"), state("minecraft:jigsaw")));
		ArrayList<Object> blocks = new ArrayList<>();
		for (int x = 0; x < 9; x++)
		{
			for (int z = 0; z < 7; z++)
			{
				blocks.add(block(x, 0, z, (x == 4 && z == 6) ? 4 : 0));
			}
		}
		blocks.add(block(3, 1, 2, 1));
		blocks.add(block(0, 1, 0, 2));
		blocks.add(block(8, 1, 6, 2));
		blocks.add(block(5, 2, 5, 3));
		template.put("blocks", blocks);
		return template;
	}
	private static Map<String, Object> state(String name)
	{
		HashMap<String, Object> state = new HashMap<>();
		state.put("Name", name);
		return state;
	}
	private static Map<String, Object> block(int x, int y, int z, int state)
	{
		HashMap<String, Object> block = new HashMap<>();
		block.put("pos", Arrays.asList(x, y, z));
		block.put("state", state);
		return block;
	}
	
	private static class World implements SeedStructureDetector.IBlockGetter
	{
		final HashMap<List<Integer>, String> blocks = new HashMap<>();
		int unknownFromX = Integer.MAX_VALUE;
		
		void set(int x, int y, int z, String block) { this.blocks.put(Arrays.asList(x, y, z), block); }
		
		@Override
		public String getBlockName(int x, int y, int z)
		{
			if (x >= this.unknownFromX)
			{
				return null;
			}
			String block = this.blocks.get(Arrays.asList(x, y, z));
			return (block != null) ? block : "stone";
		}
		
		/** 
		 * written from Minecraft's StructureTemplate.transform(), rotated around the template's corner 
		 * @return where the bell is
		 */
		int[] placeTemplate(Map<String, Object> template, int rotation, int startX, int startY, int startZ)
		{
			int[] bell = null;
			List<?> palette = (List<?>) template.get("palette");
			for (Object blockObject : (List<?>) template.get("blocks"))
			{
				Map<?, ?> block = (Map<?, ?>) blockObject;
				List<?> position = (List<?>) block.get("pos");
				int x = (Integer) position.get(0);
				int z = (Integer) position.get(2);
				int rotatedX = (rotation == 0) ? x : (rotation == 1) ? -z : (rotation == 2) ? -x : z;
				int rotatedZ = (rotation == 0) ? z : (rotation == 1) ? x : (rotation == 2) ? -z : -x;
				String name = ((String) ((Map<?, ?>) palette.get((Integer) block.get("state"))).get("Name")).substring("minecraft:".length());
				
				int[] worldPosition = { startX + rotatedX, startY + (Integer) position.get(1), startZ + rotatedZ };
				this.set(worldPosition[0], worldPosition[1], worldPosition[2], name);
				if (name.equals("bell"))
				{
					bell = worldPosition;
				}
			}
			return bell;
		}
		
		/** @param step 1 to replace all of them */
		void replaceEvery(String block, String replacement, int step)
		{
			int i = 0;
			for (Map.Entry<List<Integer>, String> entry : this.blocks.entrySet())
			{
				if (entry.getValue().equals(block) && (i++ % step) == 0)
				{
					entry.setValue(replacement);
				}
			}
		}
	}
	
	/** the opposite of {@link SeedNbtReader}, only what the templates use */
	private static byte[] writeNbt(Map<String, Object> compound) throws IOException
	{
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		try (DataOutputStream output = new DataOutputStream(new GZIPOutputStream(bytes)))
		{
			output.writeByte(10);
			output.writeUTF("");
			writeCompound(output, compound);
		}
		return bytes.toByteArray();
	}
	private static void writeCompound(DataOutputStream output, Map<?, ?> compound) throws IOException
	{
		for (Map.Entry<?, ?> entry : compound.entrySet())
		{
			output.writeByte(getType(entry.getValue()));
			output.writeUTF((String) entry.getKey());
			writePayload(output, entry.getValue());
		}
		output.writeByte(0);
	}
	private static int getType(Object value) { return (value instanceof Integer) ? 3 : (value instanceof String) ? 8 : (value instanceof List) ? 9 : 10; }
	private static void writePayload(DataOutputStream output, Object value) throws IOException
	{
		if (value instanceof Integer)
		{
			output.writeInt((Integer) value);
		}
		else if (value instanceof String)
		{
			output.writeUTF((String) value);
		}
		else if (value instanceof List)
		{
			List<?> list = (List<?>) value;
			output.writeByte(list.isEmpty() ? 0 : getType(list.get(0)));
			output.writeInt(list.size());
			for (Object element : list)
			{
				writePayload(output, element);
			}
		}
		else
		{
			writeCompound(output, (Map<?, ?>) value);
		}
	}
	
}
