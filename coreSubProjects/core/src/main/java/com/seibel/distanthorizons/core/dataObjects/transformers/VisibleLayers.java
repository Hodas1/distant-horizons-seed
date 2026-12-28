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

package com.seibel.distanthorizons.core.dataObjects.transformers;

import com.seibel.distanthorizons.core.util.RenderDataPointUtil;

import java.util.Arrays;

/**
 * Finds the layers of a section that can be seen from the outside
 * and joins the ones that can't. <br><br>
 *
 * A column used to be cut down to a fixed number of layers without knowing which of them are visible.
 * Hidden stone, ore and caves used up that number, so buildings with many floors
 * were merged into a single block, often with the color of the water inside them. <br><br>
 *
 * Usage: {@link #begin}, {@link #addColumn} for each column (Z changes first), {@link #joinHiddenLayers},
 * then the columns can be read. Not thread safe, use {@link #getForThread()}.
 */
public class VisibleLayers
{
	/** how many layers a column can keep at each detail level, less detailed ones use the vertical quality setting */
	private static final int[] MAX_LAYERS_BY_DETAIL_LEVEL = { 96, 64, 32 };
	
	/** how far you can look into an opening, in blocks */
	private static final int MAX_VISIBLE_DEPTH_IN_BLOCKS = 40;
	private static final int MIN_VISIBLE_DEPTH_IN_COLUMNS = 8;
	/** the neighbor section's ground is assumed to be this much lower */
	private static final int VISIBLE_BLOCKS_AT_BORDER = 16;
	/** columns with fewer open gaps are natural terrain */
	private static final int MIN_GAPS_OF_LAYERED_BUILDINGS = 4;
	/** 
	 * Dark farms are completely black from the outside, their floors wouldn't be visible without a bit of light. <br>
	 * This is sky light, so it's darker at night.
	 */
	private static final int MIN_SKY_LIGHT_OF_LAYERED_BUILDINGS = 8;
	/** openings of this height could be next to a building in the neighbor section */
	private static final int MIN_OPENING_HEIGHT_AT_EDGE = 8;
	private static final int SKY_Y = Short.MAX_VALUE;
	
	private static final ThreadLocal<VisibleLayers> INSTANCE_BY_THREAD = ThreadLocal.withInitial(VisibleLayers::new);
	
	
	private int sizeX;
	private int sizeZ;
	private int columnCount;
	private int pointCount;
	
	/** render data points, each column is sorted top down */
	private long[] points = new long[1 << 14];
	/** 1 for points you can look through or past, IE water and slabs */
	private byte[] seeThrough = new byte[1 << 14];
	/** 1 for points drawn as a model */
	private byte[] models = new byte[1 << 14];
	/** where each column starts in {@link #points}, has one more entry than there are columns */
	private int[] starts = new int[(64 * 64) + 1];
	/** how many points each column has after joining, they stay at the column's start */
	private int[] counts = new int[64 * 64];
	private long[] voidPoints = new long[64 * 64];
	/** columns that are part of a building with many floors */
	private boolean[] layered = new boolean[64 * 64];
	
	/**
	 * Each column's gaps and points are numbered from the top down, starting with the sky: <br>
	 * gap 0, point 0, gap 1, point 1, ... and the gap below the last point. <br>
	 * Holds how far each of them is from the outside, 0 if it can't be seen.
	 */
	private byte[] distances = new byte[1 << 15];
	private int[] queue = new int[1 << 15];
	private int[] queuedColumns = new int[1 << 15];
	private int queueEnd;
	
	
	
	public static VisibleLayers getForThread() { return INSTANCE_BY_THREAD.get(); }
	
	/** @param minLayers what the vertical quality setting allows */
	public static int getMaxLayerCount(byte dataDetailLevel, int minLayers)
	{ return (dataDetailLevel < MAX_LAYERS_BY_DETAIL_LEVEL.length) ? Math.max(MAX_LAYERS_BY_DETAIL_LEVEL[dataDetailLevel], minLayers) : minLayers; }
	
	
	
	//=======//
	// input //
	//=======//
	//region
	
	public void begin(int sizeX, int sizeZ)
	{
		this.sizeX = sizeX;
		this.sizeZ = sizeZ;
		this.columnCount = 0;
		this.pointCount = 0;
		this.starts[0] = 0;
	}
	
	/** Must be called before {@link #addPoint} */
	public void addColumn(long voidPoint)
	{
		if (this.columnCount == this.counts.length)
		{
			this.counts = Arrays.copyOf(this.counts, this.columnCount * 2);
			this.voidPoints = Arrays.copyOf(this.voidPoints, this.columnCount * 2);
			this.layered = new boolean[this.columnCount * 2];
			this.starts = Arrays.copyOf(this.starts, (this.columnCount * 2) + 1);
		}
		
		this.voidPoints[this.columnCount] = voidPoint;
		this.counts[this.columnCount] = 0;
		this.columnCount++;
		this.starts[this.columnCount] = this.pointCount;
	}
	
	/** Adds a point below the current column's other points */
	public void addPoint(long point, boolean isModel)
	{
		if (this.pointCount == this.points.length)
		{
			this.points = Arrays.copyOf(this.points, this.pointCount * 2);
			this.seeThrough = Arrays.copyOf(this.seeThrough, this.pointCount * 2);
			this.models = Arrays.copyOf(this.models, this.pointCount * 2);
		}
		
		this.points[this.pointCount] = point;
		this.models[this.pointCount] = (byte) (isModel ? 1 : 0);
		this.seeThrough[this.pointCount] = (byte) ((isModel || RenderDataPointUtil.getAlpha(point) < 255) ? 1 : 0);
		this.pointCount++;
		this.counts[this.columnCount - 1]++;
		this.starts[this.columnCount] = this.pointCount;
	}
	
	//endregion
	
	
	
	//========//
	// output //
	//========//
	//region
	
	/** columns are numbered by X first, then Z */
	public int getSizeZ() { return this.sizeZ; }
	public int getLayerCount(int column) { return this.counts[column]; }
	public long getPoint(int column, int index) { return this.points[this.starts[column] + index]; }
	public boolean isModel(int column, int index) { return this.models[this.starts[column] + index] != 0; }
	public long getVoidPoint(int column) { return this.voidPoints[column]; }
	
	public int getMaxLayerCount()
	{
		int max = 0;
		for (int column = 0; column < this.columnCount; column++)
		{
			max = Math.max(max, this.counts[column]);
		}
		return max;
	}
	
	//endregion
	
	
	
	//=========//
	// joining //
	//=========//
	//region
	
	/** Layers that can't be seen are joined with the one above them */
	public void joinHiddenLayers(byte dataDetailLevel, int maxLayerCount)
	{
		this.findVisibleLayers(Math.max(MIN_VISIBLE_DEPTH_IN_COLUMNS, MAX_VISIBLE_DEPTH_IN_BLOCKS >> dataDetailLevel));
		this.lightLayeredBuildings();
		
		for (int column = 0; column < this.columnCount; column++)
		{
			this.joinHiddenLayersInColumn(column);
			if (this.counts[column] > maxLayerCount)
			{
				this.joinThinLayersInColumn(column, maxLayerCount);
			}
		}
	}
	
	/** Includes the columns next to a building since they light its sides */
	private void lightLayeredBuildings()
	{
		// only one row of the neighbor section is loaded, the building next to it isn't known
		boolean isEdge = this.sizeX == 1 || this.sizeZ == 1;
		boolean anyLayered = false;
		for (int column = 0; column < this.columnCount; column++)
		{
			this.layered[column] = this.isLayered(column, isEdge);
			anyLayered |= this.layered[column];
		}
		if (!anyLayered)
		{
			return;
		}
		
		for (int column = 0; column < this.columnCount; column++)
		{
			int x = column / this.sizeZ;
			int z = column % this.sizeZ;
			if (this.layered[column]
				|| (x > 0 && this.layered[column - this.sizeZ])
				|| (x < this.sizeX - 1 && this.layered[column + this.sizeZ])
				|| (z > 0 && this.layered[column - 1])
				|| (z < this.sizeZ - 1 && this.layered[column + 1]))
			{
				this.lightVisibleLayers(column);
			}
		}
	}
	
	private boolean isLayered(int column, boolean isEdge)
	{
		int firstNode = getFirstNode(column, this.starts[column]);
		int openGapCount = 0;
		// the sky and the void aren't gaps
		for (int nodeInColumn = 2; nodeInColumn < this.counts[column] * 2; nodeInColumn += 2)
		{
			if (this.distances[firstNode + nodeInColumn] == 0)
			{
				continue;
			}
			
			openGapCount++;
			if (openGapCount >= MIN_GAPS_OF_LAYERED_BUILDINGS
				|| (isEdge && this.getNodeMaxY(column, nodeInColumn) - this.getNodeMinY(column, nodeInColumn) >= MIN_OPENING_HEIGHT_AT_EDGE))
			{
				return true;
			}
		}
		return false;
	}
	
	private void lightVisibleLayers(int column)
	{
		int start = this.starts[column];
		int firstNode = getFirstNode(column, start);
		for (int index = 0; index < this.counts[column]; index++)
		{
			long point = this.points[start + index];
			if (this.distances[firstNode + (index * 2) + 1] != 0
				&& RenderDataPointUtil.getLightSky(point) < MIN_SKY_LIGHT_OF_LAYERED_BUILDINGS)
			{
				this.points[start + index] = RenderDataPointUtil.setLightSky(point, MIN_SKY_LIGHT_OF_LAYERED_BUILDINGS);
			}
		}
	}
	
	private void joinHiddenLayersInColumn(int column)
	{
		int start = this.starts[column];
		int end = start + this.counts[column];
		int firstNode = getFirstNode(column, start);
		
		int write = start;
		for (int read = start; read < end; read++)
		{
			long point = this.points[read];
			if (write > start 
				&& this.seeThrough[write - 1] == 0)
			{
				long above = this.points[write - 1];
				int gapNode = firstNode + ((read - start) * 2);
				boolean touches = RenderDataPointUtil.getYMin(above) <= RenderDataPointUtil.getYMax(point);
				boolean isGapHidden = !touches && this.distances[gapNode] == 0;
				if (touches || isGapHidden)
				{
					boolean isHidden = this.distances[gapNode + 1] == 0;
					if (isHidden)
					{
						this.points[write - 1] = RenderDataPointUtil.setYMin(above, RenderDataPointUtil.getYMin(point));
						continue;
					}
					else if (isGapHidden)
					{
						// closes the cave
						this.points[write - 1] = RenderDataPointUtil.setYMin(above, RenderDataPointUtil.getYMax(point));
					}
				}
			}
			
			this.movePoint(read, write);
			write++;
		}
		this.counts[column] = write - start;
	}
	
	/**
	 * Joins floors that are close to each other, starting with the smallest gaps. <br>
	 * The solid blocks give the joined layer its look, otherwise
	 * a building with water inside would turn into a block of water.
	 */
	private void joinThinLayersInColumn(int column, int maxLayerCount)
	{
		int start = this.starts[column];
		if (this.countGaps(column) < MIN_GAPS_OF_LAYERED_BUILDINGS)
		{
			return;
		}
		
		for (int maxGap = 2; maxGap <= 32 && this.counts[column] > maxLayerCount; maxGap *= 2)
		{
			int end = start + this.counts[column];
			int write = start;
			for (int read = start; read < end; read++)
			{
				long point = this.points[read];
				int height = RenderDataPointUtil.getYMax(point) - RenderDataPointUtil.getYMin(point);
				// the last two points are the ground or the water on it
				if (this.seeThrough[read] != 0
					&& height <= maxGap
					&& read < end - 2)
				{
					continue;
				}
				
				if (write > start
					&& this.seeThrough[write - 1] == 0
					&& this.seeThrough[read] == 0)
				{
					long above = this.points[write - 1];
					int gap = RenderDataPointUtil.getYMin(above) - RenderDataPointUtil.getYMax(point);
					if (gap > 0 && gap <= maxGap)
					{
						this.points[write - 1] = RenderDataPointUtil.setYMin(above, RenderDataPointUtil.getYMin(point));
						continue;
					}
				}
				
				this.movePoint(read, write);
				write++;
			}
			this.counts[column] = write - start;
		}
	}
	
	private int countGaps(int column)
	{
		int start = this.starts[column];
		int gapCount = 0;
		for (int index = start + 1; index < start + this.counts[column]; index++)
		{
			if (RenderDataPointUtil.getYMin(this.points[index - 1]) > RenderDataPointUtil.getYMax(this.points[index]))
			{
				gapCount++;
			}
		}
		return gapCount;
	}
	
	private void movePoint(int from, int to)
	{
		this.points[to] = this.points[from];
		this.seeThrough[to] = this.seeThrough[from];
		this.models[to] = this.models[from];
	}
	
	//endregion
	
	
	
	//============//
	// visibility //
	//============//
	//region
	
	/** Follows the open air from the sky into every opening */
	private void findVisibleLayers(int maxDistance)
	{
		int nodeCount = (this.pointCount * 2) + this.columnCount;
		if (this.distances.length < nodeCount)
		{
			this.distances = new byte[nodeCount + (nodeCount >> 1)];
			this.queue = new int[this.distances.length];
			this.queuedColumns = new int[this.distances.length];
		}
		Arrays.fill(this.distances, 0, nodeCount, (byte) 0);
		this.queueEnd = 0;
		
		// everything starts from the sky
		for (int column = 0; column < this.columnCount; column++)
		{
			this.reach(column, getFirstNode(column, this.starts[column]), 1);
		}
		// the neighbor section isn't known
		for (int x = 0; x < this.sizeX; x++)
		{
			boolean isEdgeRow = (x == 0 || x == this.sizeX - 1);
			for (int z = 0; z < this.sizeZ; z += (isEdgeRow || this.sizeZ == 1) ? 1 : (this.sizeZ - 1))
			{
				this.reachOpeningsAtBorder((x * this.sizeZ) + z);
			}
		}
		
		for (int queueIndex = 0; queueIndex < this.queueEnd; queueIndex++)
		{
			int node = this.queue[queueIndex];
			int column = this.queuedColumns[queueIndex];
			int start = this.starts[column];
			int firstNode = getFirstNode(column, start);
			int nodeInColumn = node - firstNode;
			int nextDistance = this.distances[node] + 1;
			boolean isPassable = nextDistance <= maxDistance;
			
			int maxY = this.getNodeMaxY(column, nodeInColumn);
			int minY = this.getNodeMinY(column, nodeInColumn);
			
			// above and below
			if (nodeInColumn > 0)
			{
				this.lookVertically(column, nodeInColumn - 1, -1, nextDistance, isPassable);
			}
			if (nodeInColumn < this.counts[column] * 2)
			{
				this.lookVertically(column, nodeInColumn + 1, 1, nextDistance, isPassable);
			}
			
			// beside
			int x = column / this.sizeZ;
			int z = column % this.sizeZ;
			if (x > 0) { this.lookBeside(column - this.sizeZ, minY, maxY, nextDistance, isPassable); }
			if (x < this.sizeX - 1) { this.lookBeside(column + this.sizeZ, minY, maxY, nextDistance, isPassable); }
			if (z > 0) { this.lookBeside(column - 1, minY, maxY, nextDistance, isPassable); }
			if (z < this.sizeZ - 1) { this.lookBeside(column + 1, minY, maxY, nextDistance, isPassable); }
		}
	}
	
	private void reachOpeningsAtBorder(int column)
	{
		int start = this.starts[column];
		int firstNode = getFirstNode(column, start);
		int count = this.counts[column];
		if (count == 0)
		{
			return;
		}
		
		int lowestVisibleY = RenderDataPointUtil.getYMax(this.points[start]) - VISIBLE_BLOCKS_AT_BORDER;
		for (int index = 0; index < count; index++)
		{
			if (this.seeThrough[start + index] != 0)
			{
				this.reach(column, firstNode + (index * 2) + 1, 1);
			}
			else if (RenderDataPointUtil.getYMax(this.points[start + index]) > lowestVisibleY)
			{
				this.markVisible(firstNode + (index * 2) + 1);
			}
			
			// the gap below this point, the void isn't an opening
			if (index < count - 1
				&& this.getNodeMaxY(column, (index * 2) + 2) > this.getNodeMinY(column, (index * 2) + 2))
			{
				this.reach(column, firstNode + (index * 2) + 2, 1);
			}
		}
	}
	
	private void lookVertically(int column, int nodeInColumn, int step, int distance, boolean isPassable)
	{
		boolean isGap = (nodeInColumn & 1) == 0;
		if (isGap && this.getNodeMaxY(column, nodeInColumn) <= this.getNodeMinY(column, nodeInColumn))
		{
			// the points touch each other
			nodeInColumn += step;
			if (nodeInColumn < 0 || nodeInColumn > this.counts[column] * 2)
			{
				return;
			}
		}
		this.look(column, nodeInColumn, distance, isPassable);
	}
	
	private void lookBeside(int column, int minY, int maxY, int distance, boolean isPassable)
	{
		int nodeCount = (this.counts[column] * 2) + 1;
		// the nodes are sorted top down
		for (int nodeInColumn = 0; nodeInColumn < nodeCount; nodeInColumn++)
		{
			int nodeMaxY = this.getNodeMaxY(column, nodeInColumn);
			if (nodeMaxY <= minY)
			{
				return;
			}
			
			if (this.getNodeMinY(column, nodeInColumn) < Math.min(maxY, nodeMaxY))
			{
				this.look(column, nodeInColumn, distance, isPassable);
			}
		}
	}
	
	private void look(int column, int nodeInColumn, int distance, boolean isPassable)
	{
		int start = this.starts[column];
		int node = getFirstNode(column, start) + nodeInColumn;
		if (this.distances[node] != 0)
		{
			return;
		}
		
		boolean isPoint = (nodeInColumn & 1) == 1;
		if (isPoint && this.seeThrough[start + (nodeInColumn >> 1)] == 0)
		{
			this.markVisible(node);
		}
		else if (isPassable
			&& this.getNodeMaxY(column, nodeInColumn) > this.getNodeMinY(column, nodeInColumn))
		{
			this.reach(column, node, distance);
		}
	}
	
	private void markVisible(int node) { this.distances[node] = 1; }
	
	private void reach(int column, int node, int distance)
	{
		if (this.distances[node] == 0)
		{
			this.distances[node] = (byte) distance;
			this.queue[this.queueEnd] = node;
			this.queuedColumns[this.queueEnd] = column;
			this.queueEnd++;
		}
	}
	
	private static int getFirstNode(int column, int start) { return (start * 2) + column; }
	
	/** exclusive */
	private int getNodeMaxY(int column, int nodeInColumn)
	{
		if (nodeInColumn == 0)
		{
			return SKY_Y;
		}
		
		int index = this.starts[column] + (nodeInColumn >> 1);
		return ((nodeInColumn & 1) == 1)
			? RenderDataPointUtil.getYMax(this.points[index])
			// the gap starts below the point above it
			: RenderDataPointUtil.getYMin(this.points[index - 1]);
	}
	
	private int getNodeMinY(int column, int nodeInColumn)
	{
		int index = nodeInColumn >> 1;
		if (index >= this.counts[column])
		{
			// the gap below the last point
			return 0;
		}
		
		long point = this.points[this.starts[column] + index];
		return ((nodeInColumn & 1) == 1)
			? RenderDataPointUtil.getYMin(point)
			: RenderDataPointUtil.getYMax(point);
	}
	
	//endregion
	
}
