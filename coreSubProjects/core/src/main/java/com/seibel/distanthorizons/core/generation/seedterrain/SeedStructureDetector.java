/*
 *    This file is part of a modified build of the Distant Horizons mod
 *    licensed under the GNU LGPL v3 License.
 *
 *    Distant Horizons: Copyright (C) 2020 James Seibel
 *    Seed generation for multiplayer: added 2026-12, not part of the official mod.
 *
 *    This program is free software: you can redistribute it and/or modify
 *    it under the terms of the GNU Lesser General Public License as published by
 *    the Free Software Foundation, version 3.
 *
 *    This program is distributed in the hope that it will be useful,
 *    but WITHOUT ANY WARRANTY; without even the implied warranty of
 *    MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *    GNU Lesser General Public License for more details.
 */

package com.seibel.distanthorizons.core.generation.seedterrain;

import com.seibel.distanthorizons.core.generation.seedterrain.SeedStructureSolver.Observation;
import com.seibel.distanthorizons.core.generation.seedterrain.SeedStructureSolver.Placement;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Recognizes structures in the blocks a server sent, 
 * {@link SeedStructureSolver} finds the seed from where they start. <br><br>
 * 
 * A structure is recognized from one of its rarer blocks, like the bell of a village or the obsidian of a ruined portal. 
 * For every way the structure could be rotated and mirrored around that block, 
 * it has to start at the corner of a chunk, that's where Minecraft puts them. 
 * Then the rest of its blocks are compared, Minecraft and players change some of them. <br><br>
 * 
 * Templates come from Minecraft's files ({@link #addTemplate}), 
 * the structures Minecraft builds in code are written down here. <br>
 * Block names are given like {@link #normalizeName} returns them.
 */
public class SeedStructureDetector
{
	/** more doesn't make it more certain, only slower */
	private static final int MAX_COMPARED_BLOCK_COUNT = 96;
	
	/** blocks that Minecraft or players often swap for similar ones */
	private static final Map<String, String> SIMILAR_BLOCKS = new HashMap<>();
	static
	{
		SIMILAR_BLOCKS.put("crying_obsidian", "obsidian");
		SIMILAR_BLOCKS.put("mossy_cobblestone", "cobblestone");
		SIMILAR_BLOCKS.put("mossy_cobblestone_stairs", "cobblestone_stairs");
		SIMILAR_BLOCKS.put("mossy_cobblestone_slab", "cobblestone_slab");
		SIMILAR_BLOCKS.put("mossy_cobblestone_wall", "cobblestone_wall");
		SIMILAR_BLOCKS.put("cracked_stone_bricks", "stone_bricks");
		SIMILAR_BLOCKS.put("mossy_stone_bricks", "stone_bricks");
		SIMILAR_BLOCKS.put("mossy_stone_brick_stairs", "stone_brick_stairs");
		SIMILAR_BLOCKS.put("mossy_stone_brick_slab", "stone_brick_slab");
		SIMILAR_BLOCKS.put("mossy_stone_brick_wall", "stone_brick_wall");
		SIMILAR_BLOCKS.put("magma_block", "netherrack");
		SIMILAR_BLOCKS.put("cave_air", "air");
		SIMILAR_BLOCKS.put("void_air", "air");
	}
	/** never compared, Minecraft replaces them when placing a template or they're part of the terrain */
	private static final Set<String> IGNORED_TEMPLATE_BLOCKS = new HashSet<>(Arrays.asList("air", "structure_void", "jigsaw", "structure_block"));
	
	
	public interface IBlockGetter
	{
		/** @return the name like {@link #normalizeName} returns it, null if the block isn't known (yet) */
		@Nullable
		String getBlockName(int blockX, int blockY, int blockZ);
	}
	
	public enum Status
	{
		NOT_FOUND,
		/** some of the blocks weren't known, it can be tried again once more chunks arrived */
		NEEDS_MORE_CHUNKS,
		FOUND,
	}
	
	public static final class Detection
	{
		private static final Detection NOT_FOUND = new Detection(Status.NOT_FOUND, null, null);
		private static final Detection NEEDS_MORE_CHUNKS = new Detection(Status.NEEDS_MORE_CHUNKS, null, null);
		
		public final Status status;
		/** null unless it was found */
		@Nullable
		public final Observation observation;
		@Nullable
		public final String structureName;
		
		private Detection(Status status, @Nullable Observation observation, @Nullable String structureName)
		{
			this.status = status;
			this.observation = observation;
			this.structureName = structureName;
		}
	}
	
	
	/** turns positions inside a structure into positions relative to the chunk corner it starts at */
	private interface ITransform
	{
		int getX(int x, int z);
		int getZ(int x, int z);
	}
	
	/** same as StructureTemplate.transform() */
	private static final class TemplateTransform implements ITransform
	{
		/** like Mirror.FRONT_BACK */
		private final boolean isMirrored;
		/** 0 none, 1 clockwise, 2 half, 3 counterclockwise */
		private final int rotation;
		private final int pivotX;
		private final int pivotZ;
		
		private TemplateTransform(boolean isMirrored, int rotation, int pivotX, int pivotZ)
		{
			this.isMirrored = isMirrored;
			this.rotation = rotation;
			this.pivotX = pivotX;
			this.pivotZ = pivotZ;
		}
		static ITransform[] createAll(boolean canBeMirrored, int pivotX, int pivotZ)
		{
			ITransform[] transforms = new ITransform[canBeMirrored ? 8 : 4];
			for (int i = 0; i < transforms.length; i++)
			{
				transforms[i] = new TemplateTransform(i >= 4, i & 3, pivotX, pivotZ);
			}
			return transforms;
		}
		
		@Override 
		public int getX(int x, int z)
		{
			x = this.isMirrored ? -x : x;
			switch (this.rotation)
			{
				case 1: return this.pivotX + this.pivotZ - z;
				case 2: return 2 * this.pivotX - x;
				case 3: return this.pivotX - this.pivotZ + z;
				default: return x;
			}
		}
		@Override 
		public int getZ(int x, int z)
		{
			x = this.isMirrored ? -x : x;
			switch (this.rotation)
			{
				case 1: return this.pivotZ - this.pivotX + x;
				case 2: return 2 * this.pivotZ - z;
				case 3: return this.pivotX + this.pivotZ - x;
				default: return z;
			}
		}
	}
	
	/** 
	 * Same as StructurePiece.getWorldX() and getWorldZ(), for pieces built in code 
	 * whose bounding box starts at the chunk corner (like ScatteredFeaturePiece).
	 */
	private static final class PieceTransform implements ITransform
	{
		/** 0 north, 1 south, 2 west, 3 east */
		private final int orientation;
		/** the size along the piece's facing */
		private final int depth;
		
		private PieceTransform(int orientation, int depth)
		{
			this.orientation = orientation;
			this.depth = depth;
		}
		static ITransform[] createAll(int depth)
		{
			ITransform[] transforms = new ITransform[4];
			for (int i = 0; i < transforms.length; i++)
			{
				transforms[i] = new PieceTransform(i, depth);
			}
			return transforms;
		}
		
		@Override 
		public int getX(int x, int z)
		{
			switch (this.orientation)
			{
				case 2: return this.depth - 1 - z;
				case 3: return z;
				default: return x;
			}
		}
		@Override 
		public int getZ(int x, int z)
		{
			switch (this.orientation)
			{
				case 0: return this.depth - 1 - z;
				case 1: return z;
				default: return x;
			}
		}
	}
	
	/** the blocks of one structure template or piece */
	private static final class Shape
	{
		final String name;
		final Placement placement;
		final int[] xs;
		final int[] ys;
		final int[] zs;
		final String[] blocks;
		final ITransform[] transforms;
		final int minKnownCount;
		final float minMatchRatio;
		
		Shape(String name, Placement placement, List<int[]> positions, List<String> blocks, 
				ITransform[] transforms, int minKnownCount, float minMatchRatio)
		{
			this.name = name;
			this.placement = placement;
			this.xs = new int[positions.size()];
			this.ys = new int[positions.size()];
			this.zs = new int[positions.size()];
			for (int i = 0; i < positions.size(); i++)
			{
				this.xs[i] = positions.get(i)[0];
				this.ys[i] = positions.get(i)[1];
				this.zs[i] = positions.get(i)[2];
			}
			this.blocks = blocks.toArray(new String[0]);
			this.transforms = transforms;
			this.minKnownCount = minKnownCount;
			this.minMatchRatio = minMatchRatio;
		}
	}
	
	/** for the shapes written down here */
	private static final class ShapeBuilder
	{
		final ArrayList<int[]> positions = new ArrayList<>();
		final ArrayList<String> blocks = new ArrayList<>();
		
		ShapeBuilder add(String block, int x, int y, int z)
		{
			this.positions.add(new int[]{ x, y, z });
			this.blocks.add(block);
			return this;
		}
		ShapeBuilder addBox(String block, int minX, int minY, int minZ, int maxX, int maxY, int maxZ)
		{
			for (int x = minX; x <= maxX; x++)
			{
				for (int y = minY; y <= maxY; y++)
				{
					for (int z = minZ; z <= maxZ; z++)
					{
						this.add(block, x, y, z);
					}
				}
			}
			return this;
		}
	}
	
	private final HashMap<String, ArrayList<Shape>> shapesByMarker = new HashMap<>();
	private int shapeCount = 0;
	
	
	
	//=============//
	// constructor //
	//=============//
	//region
	
	/** only knows the structures that Minecraft builds in code, the others have to be added with {@link #addTemplate} */
	public SeedStructureDetector()
	{
		// the positions are from Minecraft's DesertPyramidPiece, SwampHutPiece and JungleTemplePiece
		ShapeBuilder pyramid = new ShapeBuilder()
			.add("blue_terracotta", 10, 0, 10)
			.add("stone_pressure_plate", 10, -11, 10)
			.addBox("tnt", 9, -13, 9, 11, -13, 11);
		int[][] orangeTerracotta = { {7, 10}, {8, 10}, {12, 10}, {13, 10}, {10, 7}, {10, 8}, {10, 12}, {10, 13}, {9, 9}, {11, 9}, {9, 11}, {11, 11} };
		for (int[] position : orangeTerracotta)
		{
			pyramid.add("orange_terracotta", position[0], 0, position[1]);
		}
		this.addShape("desert pyramid", Placement.DESERT_PYRAMID, pyramid, PieceTransform.createAll(21), 
			4, 0.7f, Arrays.asList("blue_terracotta", "stone_pressure_plate", "tnt"));
		
		ShapeBuilder swampHut = new ShapeBuilder()
			.add("cauldron", 4, 2, 6)
			.add("crafting_table", 3, 2, 6)
			.add("potted_red_mushroom", 1, 3, 5)
			.add("oak_fence", 1, 2, 1)
			.add("oak_fence", 5, 2, 1)
			.add("oak_log", 1, 3, 2)
			.add("oak_log", 5, 3, 2)
			.add("oak_log", 1, 3, 7)
			.add("oak_log", 5, 3, 7)
			.add("spruce_planks", 2, 1, 1)
			.add("spruce_planks", 4, 1, 1)
			.add("spruce_planks", 4, 1, 3)
			.add("spruce_planks", 3, 1, 4)
			.add("spruce_planks", 2, 1, 5);
		this.addShape("swamp hut", Placement.SWAMP_HUT, swampHut, PieceTransform.createAll(9), 
			6, 0.7f, Arrays.asList("cauldron", "crafting_table"));
		
		ShapeBuilder jungleTemple = new ShapeBuilder()
			.add("sticky_piston", 9, -2, 8)
			.add("sticky_piston", 10, -2, 8)
			.add("sticky_piston", 10, -1, 8)
			.add("repeater", 10, -2, 10)
			.add("lever", 8, -2, 12)
			.addBox("chiseled_stone_bricks", 8, -2, 11, 10, -2, 11)
			.add("tripwire_hook", 1, -3, 8)
			.add("tripwire_hook", 4, -3, 8)
			.add("tripwire_hook", 7, -3, 1)
			.add("tripwire_hook", 7, -3, 5)
			.add("tripwire", 2, -3, 8)
			.add("tripwire", 3, -3, 8)
			.addBox("tripwire", 7, -3, 2, 7, -3, 4)
			.add("redstone_wire", 5, -3, 7)
			.add("redstone_wire", 5, -3, 1)
			.add("redstone_wire", 4, -3, 1)
			.add("redstone_wire", 8, -3, 6)
			.add("redstone_wire", 9, -3, 6)
			.add("redstone_wire", 9, -3, 5)
			.add("redstone_wire", 10, -1, 9)
			.add("cobblestone", 3, -3, 1)
			.add("cobblestone", 9, -3, 4)
			.add("cobblestone", 9, -3, 2)
			.add("cobblestone", 8, -3, 1)
			.add("cobblestone", 4, -3, 5)
			.add("cobblestone", 6, -3, 5)
			.add("cobblestone", 8, -3, 5)
			.add("cobblestone", 10, -2, 9);
		this.addShape("jungle temple", Placement.JUNGLE_TEMPLE, jungleTemple, PieceTransform.createAll(15), 
			6, 0.7f, Arrays.asList("sticky_piston", "tripwire_hook"));
	}
	
	/**
	 * @param template a structure template from Minecraft's files, read with {@link SeedNbtReader}
	 * @param markers blocks the structure is recognized from 
	 * @param pivot what the template is rotated around, null for its center (like ruined portals)
	 * @return false if the template couldn't be used
	 */
	public boolean addTemplate(String name, Placement placement, Map<String, Object> template, 
			Collection<String> markers, boolean canBeMirrored, @Nullable int[] pivot, int minKnownCount, float minMatchRatio)
	{
		Object size = template.get("size");
		Object palette = template.get("palette");
		Object palettes = template.get("palettes");
		if (palette == null && palettes instanceof List && !((List<?>) palettes).isEmpty())
		{
			palette = ((List<?>) palettes).get(0);
		}
		Object blocks = template.get("blocks");
		if (!(size instanceof List) || ((List<?>) size).size() != 3 
			|| !(palette instanceof List) 
			|| !(blocks instanceof List))
		{
			return false;
		}
		
		List<?> paletteList = (List<?>) palette;
		String[] paletteNames = new String[paletteList.size()];
		for (int i = 0; i < paletteNames.length; i++)
		{
			if (paletteList.get(i) instanceof Map)
			{
				Map<?, ?> state = (Map<?, ?>) paletteList.get(i);
				// newer versions write "id"
				Object blockName = state.containsKey("Name") ? state.get("Name") : state.get("id");
				if (blockName instanceof String)
				{
					paletteNames[i] = normalizeName((String) blockName);
				}
			}
		}
		
		ShapeBuilder builder = new ShapeBuilder();
		for (Object block : (List<?>) blocks)
		{
			if (!(block instanceof Map))
			{
				continue;
			}
			Object position = ((Map<?, ?>) block).get("pos");
			Object state = ((Map<?, ?>) block).get("state");
			if (!(position instanceof List) || ((List<?>) position).size() != 3 
				|| !(state instanceof Number))
			{
				continue;
			}
			
			int stateIndex = ((Number) state).intValue();
			if (stateIndex < 0 || stateIndex >= paletteNames.length
				|| paletteNames[stateIndex] == null 
				|| IGNORED_TEMPLATE_BLOCKS.contains(paletteNames[stateIndex]))
			{
				continue;
			}
			List<?> xyz = (List<?>) position;
			builder.add(paletteNames[stateIndex], toInt(xyz.get(0)), toInt(xyz.get(1)), toInt(xyz.get(2)));
		}
		
		List<?> sizeList = (List<?>) size;
		int pivotX = (pivot != null) ? pivot[0] : toInt(sizeList.get(0)) / 2;
		int pivotZ = (pivot != null) ? pivot[1] : toInt(sizeList.get(2)) / 2;
		return this.addShape(name, placement, builder, TemplateTransform.createAll(canBeMirrored, pivotX, pivotZ), 
			minKnownCount, minMatchRatio, markers);
	}
	private static int toInt(Object number) { return (number instanceof Number) ? ((Number) number).intValue() : 0; }
	
	private boolean addShape(String name, Placement placement, ShapeBuilder builder, ITransform[] transforms, 
			int minKnownCount, float minMatchRatio, Collection<String> markers)
	{
		Shape shape = new Shape(name, placement, builder.positions, builder.blocks, transforms, minKnownCount, minMatchRatio);
		boolean hasMarker = false;
		for (String marker : markers)
		{
			if (builder.blocks.contains(marker))
			{
				this.shapesByMarker.computeIfAbsent(marker, (key) -> new ArrayList<>()).add(shape);
				hasMarker = true;
			}
		}
		if (hasMarker)
		{
			this.shapeCount++;
		}
		return hasMarker;
	}
	
	//endregion
	
	
	
	//===========//
	// detection //
	//===========//
	//region
	
	/** removes "minecraft:" and merges blocks that are often swapped for each other */
	public static String normalizeName(String name)
	{
		if (name.startsWith("minecraft:"))
		{
			name = name.substring("minecraft:".length());
		}
		String similar = SIMILAR_BLOCKS.get(name);
		return (similar != null) ? similar : name;
	}
	
	/** the blocks structures are recognized from */
	public Set<String> getMarkerNames() { return Collections.unmodifiableSet(this.shapesByMarker.keySet()); }
	public int getShapeCount() { return this.shapeCount; }
	
	/** 
	 * @param markerName the block at that position, one of {@link #getMarkerNames()}
	 * @return the structure that block is part of, if there is one
	 */
	public Detection detect(int blockX, int blockY, int blockZ, String markerName, IBlockGetter blocks)
	{
		ArrayList<Shape> shapes = this.shapesByMarker.get(markerName);
		if (shapes == null)
		{
			return Detection.NOT_FOUND;
		}
		
		Shape foundShape = null;
		int foundStartX = 0;
		int foundStartZ = 0;
		boolean isAmbiguous = false;
		boolean needsMoreChunks = false;
		for (Shape shape : shapes)
		{
			int step = Math.max(1, shape.blocks.length / MAX_COMPARED_BLOCK_COUNT);
			for (ITransform transform : shape.transforms)
			{
				for (int i = 0; i < shape.blocks.length; i++)
				{
					if (!shape.blocks[i].equals(markerName))
					{
						continue;
					}
					
					// structures start at chunk corners
					int startX = blockX - transform.getX(shape.xs[i], shape.zs[i]);
					int startZ = blockZ - transform.getZ(shape.xs[i], shape.zs[i]);
					if ((startX & 15) != 0 || (startZ & 15) != 0)
					{
						continue;
					}
					int startY = blockY - shape.ys[i];
					
					int knownCount = 0;
					int unknownCount = 0;
					int matchCount = 0;
					for (int j = 0; j < shape.blocks.length; j += step)
					{
						String block = blocks.getBlockName(
							startX + transform.getX(shape.xs[j], shape.zs[j]), 
							startY + shape.ys[j], 
							startZ + transform.getZ(shape.xs[j], shape.zs[j]));
						if (block == null)
						{
							unknownCount++;
						}
						else
						{
							knownCount++;
							if (block.equals(shape.blocks[j]))
							{
								matchCount++;
							}
						}
					}
					
					boolean isMatching = (matchCount >= shape.minMatchRatio * knownCount);
					if (!isMatching)
					{
						continue;
					}
					if (knownCount < shape.minKnownCount)
					{
						needsMoreChunks |= (knownCount + unknownCount >= shape.minKnownCount);
						continue;
					}
					if (!new Observation(shape.placement, startX >> 4, startZ >> 4).isPossible())
					{
						continue;
					}
					
					if (foundShape == null)
					{
						foundShape = shape;
						foundStartX = startX;
						foundStartZ = startZ;
					}
					else if (foundShape.placement != shape.placement 
						|| foundStartX != startX 
						|| foundStartZ != startZ)
					{
						isAmbiguous = true;
					}
				}
			}
		}
		
		if (isAmbiguous)
		{
			return Detection.NOT_FOUND;
		}
		else if (foundShape != null)
		{
			return new Detection(Status.FOUND, new Observation(foundShape.placement, foundStartX >> 4, foundStartZ >> 4), foundShape.name);
		}
		return needsMoreChunks ? Detection.NEEDS_MORE_CHUNKS : Detection.NOT_FOUND;
	}
	
	//endregion
	
}
