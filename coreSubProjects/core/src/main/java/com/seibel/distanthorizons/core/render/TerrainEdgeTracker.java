package com.seibel.distanthorizons.core.render;

import com.seibel.distanthorizons.core.config.Config;
import com.seibel.distanthorizons.core.dependencyInjection.SingletonInjector;
import com.seibel.distanthorizons.core.pos.DhSectionPos;
import com.seibel.distanthorizons.core.render.QuadTree.LodRenderSection;
import com.seibel.distanthorizons.core.util.LodUtil;
import com.seibel.distanthorizons.core.wrapperInterfaces.minecraft.IMinecraftRenderWrapper;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;

/**
 * Finds how far the terrain goes in each direction around the camera,
 * so it can fade into the sky there instead of ending in a square edge. <br>
 * Not part of the official mod. <br><br>
 * 
 * Should only be used on the render thread.
 */
public class TerrainEdgeTracker
{
	private static final IMinecraftRenderWrapper MC_RENDER = SingletonInjector.INSTANCE.get(IMinecraftRenderWrapper.class);
	
	public static final TerrainEdgeTracker INSTANCE = new TerrainEdgeTracker();
	
	/** needs to match the shader */
	public static final int DIRECTION_COUNT = 64;
	/** the terrain is split into this many cells in each axis */
	private static final int GRID_WIDTH = 256;
	private static final int MIN_CELL_WIDTH_IN_BLOCKS = 16;
	
	private static final long UPDATE_INTERVAL_IN_NS = 250_000_000L;
	/** how many directions to each side are averaged, this rounds off the corners */
	private static final int SMOOTHING_DIRECTIONS = 7;
	
	/** 
	 * How much farther the edge can be in the next direction. 
	 * Without a limit the terrain on both sides of a narrow gap would end in sharp lines.
	 */
	private static final float MAX_DISTANCE_CHANGE = 1.3f;
	
	/** holes smaller than this aren't an edge, otherwise a single missing section would hide everything behind it */
	private static final double MIN_GAP_IN_BLOCKS = 96;
	private static final double MIN_GAP_DISTANCE_PERCENT = 0.1;
	
	private static final double SHRINK_TIME_IN_SEC = 0.5;
	private static final double GROW_TIME_IN_SEC = 1.0;
	
	
	private final BitSet grid = new BitSet(GRID_WIDTH * GRID_WIDTH);
	private final float[] rawDistances = new float[DIRECTION_COUNT];
	private final float[] minDistances = new float[DIRECTION_COUNT];
	private final float[] targetDistances = new float[DIRECTION_COUNT];
	private final float[] shownDistances = new float[DIRECTION_COUNT];
	
	/** used to find when the level changes, never dereferenced */
	private Object lastLevel = null;
	private long lastUpdateNs = 0L;
	private long lastFrameNs = 0L;
	
	
	
	private TerrainEdgeTracker() { Arrays.fill(this.shownDistances, Float.MAX_VALUE); }
	
	public static boolean isEnabled() { return Config.Client.SeedTerrain.fadeTerrainEdge.get(); }
	/** in blocks, index 0 is towards +X, going to +Z */
	public float getDistance(int direction) { return this.shownDistances[direction]; }
	
	
	
	/** should be called once per frame */
	public void update(Object level, ArrayList<LodRenderSection> shownSections, double cameraX, double cameraZ)
	{
		if (!isEnabled())
		{
			return;
		}
		
		long nowNs = System.nanoTime();
		boolean levelChanged = (level != this.lastLevel);
		if (levelChanged
			|| nowNs - this.lastUpdateNs > UPDATE_INTERVAL_IN_NS)
		{
			this.lastUpdateNs = nowNs;
			this.findEdges(shownSections, cameraX, cameraZ);
		}
		
		
		// move towards the new edge smoothly, new terrain comes out of the fog instead of popping in
		double secondsSinceFrame = Math.min((nowNs - this.lastFrameNs) / 1_000_000_000.0, 0.25);
		this.lastFrameNs = nowNs;
		for (int i = 0; i < DIRECTION_COUNT; i++)
		{
			float difference = this.targetDistances[i] - this.shownDistances[i];
			if (levelChanged)
			{
				this.shownDistances[i] = this.targetDistances[i];
			}
			else
			{
				double time = (difference < 0) ? SHRINK_TIME_IN_SEC : GROW_TIME_IN_SEC;
				this.shownDistances[i] += (float) (difference * (1.0 - Math.exp(-secondsSinceFrame / time)));
			}
		}
		this.lastLevel = level;
	}
	
	private void findEdges(ArrayList<LodRenderSection> shownSections, double cameraX, double cameraZ)
	{
		double maxDistance = Config.Client.Advanced.Graphics.Quality.lodChunkRenderDistanceRadius.get() * LodUtil.CHUNK_WIDTH;
		double cellWidth = Math.max((maxDistance * 2) / GRID_WIDTH, MIN_CELL_WIDTH_IN_BLOCKS);
		double gridMinX = cameraX - (cellWidth * GRID_WIDTH / 2);
		double gridMinZ = cameraZ - (cellWidth * GRID_WIDTH / 2);
		
		
		// mark where there is terrain
		this.grid.clear();
		for (int i = 0; i < shownSections.size(); i++)
		{
			LodRenderSection section = shownSections.get(i);
			long coverage = (section != null) ? section.coverage : 0L;
			if (coverage == 0L)
			{
				continue;
			}
			
			int sectionMinX = DhSectionPos.getMinCornerBlockX(section.pos);
			int sectionMinZ = DhSectionPos.getMinCornerBlockZ(section.pos);
			double sectionCellWidth = DhSectionPos.getBlockWidth(section.pos) / (double) LodRenderSection.COVERAGE_WIDTH;
			double sectionWidth = DhSectionPos.getBlockWidth(section.pos);
			
			// every grid cell with its center in this section
			int minCellX = Math.max((int) Math.ceil(((sectionMinX - gridMinX) / cellWidth) - 0.5), 0);
			int minCellZ = Math.max((int) Math.ceil(((sectionMinZ - gridMinZ) / cellWidth) - 0.5), 0);
			int maxCellX = Math.min((int) Math.ceil(((sectionMinX + sectionWidth - gridMinX) / cellWidth) - 0.5), GRID_WIDTH);
			int maxCellZ = Math.min((int) Math.ceil(((sectionMinZ + sectionWidth - gridMinZ) / cellWidth) - 0.5), GRID_WIDTH);
			for (int x = minCellX; x < maxCellX; x++)
			{
				if (coverage == LodRenderSection.FULL_COVERAGE)
				{
					if (minCellZ < maxCellZ)
					{
						this.grid.set((x * GRID_WIDTH) + minCellZ, (x * GRID_WIDTH) + maxCellZ);
					}
					continue;
				}
				
				int coverageX = toCoverageCell((gridMinX + ((x + 0.5) * cellWidth) - sectionMinX) / sectionCellWidth);
				for (int z = minCellZ; z < maxCellZ; z++)
				{
					int coverageZ = toCoverageCell((gridMinZ + ((z + 0.5) * cellWidth) - sectionMinZ) / sectionCellWidth);
					if ((coverage & LodRenderSection.getCoverageBit(coverageX, coverageZ)) != 0L)
					{
						this.grid.set((x * GRID_WIDTH) + z);
					}
				}
			}
		}
		
		
		// walk away from the camera until the terrain ends
		double startDistance = Math.min(MC_RENDER.getRenderDistance() * LodUtil.CHUNK_WIDTH, maxDistance);
		for (int i = 0; i < DIRECTION_COUNT; i++)
		{
			double angle = (Math.PI * 2.0 * i) / DIRECTION_COUNT;
			double xStep = Math.cos(angle) / cellWidth;
			double zStep = Math.sin(angle) / cellWidth;
			
			double edgeDistance = maxDistance;
			double gapStart = -1;
			for (double distance = startDistance; distance < maxDistance; distance += cellWidth * 0.7)
			{
				int cellX = (int) ((GRID_WIDTH / 2.0) + (xStep * distance));
				int cellZ = (int) ((GRID_WIDTH / 2.0) + (zStep * distance));
				boolean covered = cellX >= 0 && cellX < GRID_WIDTH
					&& cellZ >= 0 && cellZ < GRID_WIDTH
					&& this.grid.get((cellX * GRID_WIDTH) + cellZ);
				if (covered)
				{
					gapStart = -1;
					continue;
				}
				
				if (gapStart < 0)
				{
					gapStart = distance;
				}
				if (distance - gapStart >= Math.max(MIN_GAP_IN_BLOCKS, gapStart * MIN_GAP_DISTANCE_PERCENT))
				{
					break;
				}
			}
			if (gapStart >= 0)
			{
				edgeDistance = gapStart;
			}
			this.rawDistances[i] = (float) edgeDistance;
		}
		
		
		// a square's corners are farther away than its sides, 
		// averaging the directions next to each other makes it look round
		for (int i = 0; i < DIRECTION_COUNT; i++)
		{
			this.minDistances[i] = Math.min(this.rawDistances[i], Math.min(
				this.rawDistances[Math.floorMod(i - 1, DIRECTION_COUNT)],
				this.rawDistances[Math.floorMod(i + 1, DIRECTION_COUNT)]));
		}
		// twice in both directions so it also works across the first/last direction
		for (int i = 0; i < DIRECTION_COUNT * 2; i++)
		{
			int direction = i % DIRECTION_COUNT;
			this.limitDistance(direction, Math.floorMod(direction - 1, DIRECTION_COUNT));
		}
		for (int i = (DIRECTION_COUNT * 2) - 1; i >= 0; i--)
		{
			int direction = i % DIRECTION_COUNT;
			this.limitDistance(direction, (direction + 1) % DIRECTION_COUNT);
		}
		for (int i = 0; i < DIRECTION_COUNT; i++)
		{
			float sum = 0;
			for (int offset = -SMOOTHING_DIRECTIONS; offset <= SMOOTHING_DIRECTIONS; offset++)
			{
				sum += this.minDistances[Math.floorMod(i + offset, DIRECTION_COUNT)];
			}
			float average = sum / ((SMOOTHING_DIRECTIONS * 2) + 1);
			// never past the actual edge
			this.targetDistances[i] = Math.min(this.minDistances[i], average);
		}
	}
	private void limitDistance(int direction, int neighborDirection)
	{ this.minDistances[direction] = Math.min(this.minDistances[direction], this.minDistances[neighborDirection] * MAX_DISTANCE_CHANGE); }
	private static int toCoverageCell(double value) { return Math.max(0, Math.min((int) value, LodRenderSection.COVERAGE_WIDTH - 1)); }
	
}
