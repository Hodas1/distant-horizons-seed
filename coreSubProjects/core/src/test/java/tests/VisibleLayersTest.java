/*
 *    This file is part of the Distant Horizons mod
 *    licensed under the GNU LGPL v3 License.
 *
 *    Copyright (C) 2020 James Seibel
 *
 *    This program is free software: you can redistribute it and/or modify
 *    it under the terms of the GNU Lesser General Public License as published by
 *    the Free Software Foundation, version 3.
 *
 *    This program is distributed in the hope that it will be useful,
 *    but WITHOUT ANY WARRANTY; without even the implied warranty of
 *    MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *    GNU Lesser General Public License for more details.
 *
 *    You should have received a copy of the GNU Lesser General Public License
 *    along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package tests;

import com.seibel.distanthorizons.core.dataObjects.transformers.VisibleLayers;
import com.seibel.distanthorizons.core.util.RenderDataPointUtil;
import org.junit.Assert;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Makes sure buildings keep the layers that can be seen and hidden ones don't use up any space. */
public class VisibleLayersTest
{
	private static final int WIDTH = 64;
	private static final int GROUND_Y = 100;
	private static final int STONE = 0xFF7F7F7F;
	private static final int ROOF = 0xFFAA0000;
	private static final int WATER = 0xB0203060;
	
	/** creates a column from the top down */
	private interface ColumnCreator { List<Long> create(int x, int z); }
	
	
	
	@Test
	public void floorsOfABuildingAreKept()
	{
		// 30 floors, each one has water on a slab and air above it
		VisibleLayers layers = create(WIDTH, WIDTH, (x, z) -> isInTower(x, z) ? createTower(30) : createGround());
		List<Long> tower = createTower(30);
		layers.joinHiddenLayers((byte) 0, VisibleLayers.getMaxLayerCount((byte) 0, 6));
		
		for (int x = 0; x < WIDTH; x++)
		{
			for (int z = 0; z < WIDTH; z++)
			{
				if (isInTower(x, z))
				{
					// everything above the ground is unchanged
					List<Long> column = getColumn(layers, x, z);
					Assert.assertEquals(tower.subList(0, 61), column.subList(0, 61));
				}
			}
		}
	}
	
	@Test
	public void hiddenLayersAreJoined()
	{
		VisibleLayers layers = create(WIDTH, WIDTH, (x, z) -> createGround());
		layers.joinHiddenLayers((byte) 0, 96);
		
		List<Long> column = getColumn(layers, 30, 30);
		Assert.assertEquals(1, column.size());
		Assert.assertEquals(GROUND_Y, RenderDataPointUtil.getYMax(column.get(0)));
		Assert.assertEquals(0, RenderDataPointUtil.getYMin(column.get(0)));
	}
	
	@Test
	public void cliffsKeepTheirLayers()
	{
		// the right half is 40 blocks lower
		VisibleLayers layers = create(WIDTH, WIDTH, (x, z) -> (x < 32) ? createGround() : Collections.singletonList(point(GROUND_Y - 40, 0, STONE)));
		layers.joinHiddenLayers((byte) 0, 96);
		
		// 4 blocks per layer, the last visible one covers the hidden ones below it
		List<Long> cliff = getColumn(layers, 31, 30);
		Assert.assertEquals(10, cliff.size());
		Assert.assertEquals(createGround().subList(0, 9), cliff.subList(0, 9));
		Assert.assertEquals(RenderDataPointUtil.setYMin(createGround().get(9), 0), (long) cliff.get(9));
		Assert.assertEquals(1, getColumn(layers, 30, 30).size());
	}
	
	@Test
	public void onlyCavesWithAnEntranceAreKept()
	{
		// both caves are 10 blocks long, only the first one reaches the pit
		VisibleLayers layers = create(WIDTH, WIDTH, (x, z) ->
		{
			if (x == 20 && z == 20) 
			{ 
				return Collections.singletonList(point(60, 0, STONE)); 
			}
			boolean isOpenCave = z == 20 && x > 20 && x <= 30;
			boolean isClosedCave = z == 40 && x > 20 && x <= 30;
			if (isOpenCave || isClosedCave)
			{
				return list(point(GROUND_Y, 70, STONE), point(60, 0, STONE));
			}
			return Collections.singletonList(point(GROUND_Y, 0, STONE));
		});
		layers.joinHiddenLayers((byte) 0, 96);
		
		Assert.assertEquals(2, getColumn(layers, 30, 20).size());
		Assert.assertEquals(Collections.singletonList(point(GROUND_Y, 0, STONE)), getColumn(layers, 30, 40));
	}
	
	@Test
	public void theGroundOfALakeIsKept()
	{
		VisibleLayers layers = create(WIDTH, WIDTH, (x, z) -> list(point(GROUND_Y, 80, WATER), point(80, 70, ROOF), point(70, 0, STONE)));
		layers.joinHiddenLayers((byte) 0, 96);
		
		Assert.assertEquals(list(point(GROUND_Y, 80, WATER), point(80, 0, ROOF)), getColumn(layers, 30, 30));
	}
	
	@Test
	public void joinedFloorsLookLikeStone()
	{
		// far away there isn't enough space for all floors
		int maxLayers = VisibleLayers.getMaxLayerCount((byte) 4, 4);
		Assert.assertEquals(4, maxLayers);
		VisibleLayers layers = create(WIDTH, WIDTH, (x, z) -> isInTower(x, z) ? createTower(30) : createGround());
		layers.joinHiddenLayers((byte) 4, maxLayers);
		
		List<Long> column = getColumn(layers, 30, 30);
		Assert.assertTrue("layers: " + column.size(), column.size() <= maxLayers);
		for (long point : column)
		{
			Assert.assertEquals("water", 255, RenderDataPointUtil.getAlpha(point));
		}
		// the height doesn't change
		Assert.assertEquals(RenderDataPointUtil.getYMax(createTower(30).get(0)), RenderDataPointUtil.getYMax(column.get(0)));
	}
	
	@Test
	public void neighborEdgesMatchTheSection()
	{
		// neighbors only load the row next to the section, both have to agree about what is solid
		ColumnCreator creator = (x, z) -> isInTower(z, z) ? createTower(30) : createGround();
		VisibleLayers section = create(WIDTH, WIDTH, creator);
		section.joinHiddenLayers((byte) 0, 96);
		List<List<Long>> expected = new ArrayList<>();
		for (int z = 0; z < WIDTH; z++)
		{
			expected.add(getColumn(section, 0, z));
		}
		
		VisibleLayers edge = create(1, WIDTH, creator);
		edge.joinHiddenLayers((byte) 0, 96);
		for (int z = 0; z < WIDTH; z++)
		{
			Assert.assertEquals(getSolidBlocks(expected.get(z)), getSolidBlocks(getColumn(edge, 0, z)));
		}
		
		// the other direction
		VisibleLayers sideEdge = create(WIDTH, 1, (x, z) -> creator.create(z, x));
		sideEdge.joinHiddenLayers((byte) 0, 96);
		for (int x = 0; x < WIDTH; x++)
		{
			Assert.assertEquals(getSolidBlocks(expected.get(x)), getSolidBlocks(getColumn(sideEdge, x, 0)));
		}
	}
	
	@Test
	public void onlyBuildingsGetLight()
	{
		VisibleLayers layers = create(WIDTH, WIDTH, (x, z) -> makeDark(isInTower(x, z) ? createTower(30) : list(point(300, 299, ROOF), point(GROUND_Y, 0, STONE))));
		layers.joinHiddenLayers((byte) 0, 96);
		
		int towerLight = RenderDataPointUtil.getLightSky(getColumn(layers, 30, 30).get(5));
		Assert.assertTrue(towerLight > 0 && towerLight < 10);
		// the sides of the building use the light of the column next to it
		Assert.assertEquals(towerLight, RenderDataPointUtil.getLightSky(getColumn(layers, 25, 30).get(1)));
		Assert.assertEquals(0, RenderDataPointUtil.getLightSky(getColumn(layers, 20, 30).get(1)));
	}
	
	@Test
	public void emptyColumnsStayEmpty()
	{
		VisibleLayers layers = create(WIDTH, WIDTH, (x, z) -> (x == 5) ? createTower(5) : Collections.emptyList());
		layers.joinHiddenLayers((byte) 0, 96);
		Assert.assertEquals(0, layers.getLayerCount(0));
		// islands are visible from every side
		Assert.assertEquals(createTower(5), getColumn(layers, 5, 30));
	}
	
	
	
	private static boolean isInTower(int x, int z) { return x >= 26 && x < 36 && z >= 26 && z < 36; }
	
	private static List<Long> createTower(int floorCount)
	{
		List<Long> column = new ArrayList<>();
		int y = GROUND_Y + 5 + (floorCount * 3);
		column.add(point(y + 1, y, ROOF));
		for (int i = 0; i < floorCount; i++)
		{
			column.add(point(y - 1, y - 2, WATER));
			column.add(point(y - 2, y - 3, STONE));
			y -= 3;
		}
		column.addAll(createGround());
		return column;
	}
	
	/** 25 different layers */
	private static List<Long> createGround()
	{
		List<Long> column = new ArrayList<>();
		for (int y = GROUND_Y; y > 0; y -= 4)
		{
			column.add(point(y, y - 4, 0xFF000000 | (y * 1000)));
		}
		return column;
	}
	
	private static List<Long> makeDark(List<Long> column)
	{
		List<Long> darkColumn = new ArrayList<>();
		for (long point : column)
		{
			darkColumn.add(RenderDataPointUtil.setLightSky(point, 0));
		}
		return darkColumn;
	}
	
	private static long point(int maxY, int minY, int color) { return RenderDataPointUtil.createDataPoint(maxY, minY, color, 15, 0, 1); }
	
	private static List<Long> list(long... points)
	{
		List<Long> list = new ArrayList<>();
		for (long point : points)
		{
			list.add(point);
		}
		return list;
	}
	
	private static VisibleLayers create(int sizeX, int sizeZ, ColumnCreator creator)
	{
		VisibleLayers layers = new VisibleLayers();
		layers.begin(sizeX, sizeZ);
		for (int x = 0; x < sizeX; x++)
		{
			for (int z = 0; z < sizeZ; z++)
			{
				layers.addColumn(0);
				for (long point : creator.create(x, z))
				{
					layers.addPoint(point, false);
				}
			}
		}
		return layers;
	}
	
	private static List<Long> getColumn(VisibleLayers layers, int x, int z)
	{
		int column = (layers.getSizeZ() * x) + z;
		List<Long> points = new ArrayList<>();
		for (int i = 0; i < layers.getLayerCount(column); i++)
		{
			points.add(layers.getPoint(column, i));
		}
		return points;
	}
	
	private static List<Integer> getSolidBlocks(List<Long> column)
	{
		List<Integer> blocks = new ArrayList<>();
		for (long point : column)
		{
			for (int y = RenderDataPointUtil.getYMax(point) - 1; y >= RenderDataPointUtil.getYMin(point); y--)
			{
				if (RenderDataPointUtil.getAlpha(point) == 255)
				{
					blocks.add(y);
				}
			}
		}
		return blocks;
	}
	
}
