package tests;

import com.seibel.distanthorizons.core.render.renderer.CaveShadowRenderHandler;
import com.seibel.distanthorizons.core.render.renderer.CaveShadowRenderHandler.Wall;
import org.junit.Assert;
import org.junit.Test;

import java.util.List;

/** Tests the walls that hide distant terrain while the player is in a cave. */
public class CaveShadowTest
{
	private static final int MIN_Y = -64;
	
	
	
	@Test
	public void drawnChunksNeedTheirNeighbors()
	{
		// chunks up to 5 away are loaded, the last ones can't be drawn
		boolean[][] drawn = CaveShadowRenderHandler.getDrawnChunks(100, -200, 10, 
			(x, z) -> Math.abs(x - 100) <= 5 && Math.abs(z + 200) <= 5);
		
		Assert.assertEquals(21, drawn.length);
		for (int x = 0; x < 21; x++)
		{
			for (int z = 0; z < 21; z++)
			{
				boolean expected = Math.abs(x - 10) <= 4 && Math.abs(z - 10) <= 4;
				Assert.assertEquals("chunk " + (x - 10) + ", " + (z - 10), expected, drawn[x][z]);
			}
		}
	}
	
	@Test
	public void drawnChunksAreRound()
	{
		boolean[][] drawn = CaveShadowRenderHandler.getDrawnChunks(0, 0, 10, (x, z) -> true);
		Assert.assertTrue(drawn[10][10]);
		Assert.assertTrue("straight ahead", drawn[20][10]);
		Assert.assertFalse("corner", drawn[20][20]);
	}
	
	@Test
	public void wallsSurroundTheDrawnChunks()
	{
		boolean[][] drawn = new boolean[5][5];
		for (int x = 1; x <= 3; x++) { for (int z = 1; z <= 3; z++) { drawn[x][z] = true; } }
		
		// chunks -1 to 1, so blocks -16 to 31
		List<Wall> walls = CaveShadowRenderHandler.createWalls(drawn, -2, -2, MIN_Y, (x, z) -> 70);
		Assert.assertEquals("one wall for each outer chunk side", 12, walls.size());
		for (Wall wall : walls)
		{
			Assert.assertEquals(70, wall.maxY);
			Assert.assertTrue("outside of the drawn blocks", 
				wall.maxX == -16 || wall.minX == 32 || wall.maxZ == -16 || wall.minZ == 32);
			Assert.assertEquals("covers a chunk side", 16, (wall.maxX - wall.minX) * (wall.maxZ - wall.minZ));
		}
	}
	
	@Test
	public void wallsFollowTheSurface()
	{
		boolean[][] drawn = new boolean[][] { { true } };
		// the height is only read where Minecraft draws blocks
		List<Wall> walls = CaveShadowRenderHandler.createWalls(drawn, 0, 0, MIN_Y, (x, z) ->
		{
			Assert.assertTrue(x >= 0 && x < 16 && z >= 0 && z < 16);
			return x < 4 ? 60 : 80;
		});
		
		// sides along x are split in two
		Assert.assertEquals(6, walls.size());
		int low = 0;
		for (Wall wall : walls)
		{
			if (wall.maxY == 60)
			{
				low += (wall.maxX - wall.minX) * (wall.maxZ - wall.minZ);
			}
		}
		Assert.assertEquals("one full side and 4 blocks of two others", 16 + 4 + 4, low);
	}
	
	@Test
	public void noWallsWithoutChunksOrGround()
	{
		Assert.assertTrue(CaveShadowRenderHandler.createWalls(new boolean[3][3], 0, 0, MIN_Y, (x, z) -> 70).isEmpty());
		Assert.assertTrue(CaveShadowRenderHandler.createWalls(new boolean[][] { { true } }, 0, 0, MIN_Y, (x, z) -> MIN_Y).isEmpty());
	}
	
}
