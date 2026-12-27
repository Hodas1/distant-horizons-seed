package com.seibel.distanthorizons.core.render.renderer;

import com.seibel.distanthorizons.api.enums.rendering.EDhApiBlockMaterial;
import com.seibel.distanthorizons.api.interfaces.render.IDhApiCustomRenderObjectFactory;
import com.seibel.distanthorizons.api.interfaces.render.IDhApiCustomRenderRegister;
import com.seibel.distanthorizons.api.methods.events.sharedParameterObjects.DhApiRenderParam;
import com.seibel.distanthorizons.api.objects.math.DhApiVec3d;
import com.seibel.distanthorizons.api.objects.render.DhApiRenderableBox;
import com.seibel.distanthorizons.api.objects.render.DhApiRenderableBoxGroupShading;
import com.seibel.distanthorizons.core.config.Config;
import com.seibel.distanthorizons.core.dependencyInjection.ModAccessorInjector;
import com.seibel.distanthorizons.core.dependencyInjection.SingletonInjector;
import com.seibel.distanthorizons.core.render.RenderParam;
import com.seibel.distanthorizons.core.util.LodUtil;
import com.seibel.distanthorizons.core.util.math.DhVec3d;
import com.seibel.distanthorizons.core.wrapperInterfaces.minecraft.IMinecraftRenderWrapper;
import com.seibel.distanthorizons.core.wrapperInterfaces.modAccessor.IIrisAccessor;
import com.seibel.distanthorizons.coreapi.ModInfo;
import org.jetbrains.annotations.NotNull;

import java.awt.Color;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * LODs don't contain caves, so where a cave leaves the area Minecraft draws
 * the bottom of the distant surface would be visible from below. <br><br>
 *
 * While the camera is underground this puts black walls around the chunks Minecraft draws.
 * They end at the surface, so the landscape in front of a cave's entrance stays visible.
 */
public class CaveShadowRenderHandler
{
	private static final IMinecraftRenderWrapper MC_RENDER = SingletonInjector.INSTANCE.get(IMinecraftRenderWrapper.class);
	private static final IDhApiCustomRenderObjectFactory GENERIC_OBJECT_FACTORY = SingletonInjector.INSTANCE.get(IDhApiCustomRenderObjectFactory.class);
	private static final IIrisAccessor IRIS_ACCESSOR = ModAccessorInjector.INSTANCE.get(IIrisAccessor.class);
	
	private static final long NS_BETWEEN_CAMERA_CHECKS = 100_000_000L;
	private static final long NS_BETWEEN_CHUNK_CHECKS = 250_000_000L;
	/** the surface can change even if the chunks stay the same */
	private static final long NS_BETWEEN_REBUILDS = 5_000_000_000L;
	/** after this the empty walls have been uploaded and nothing has to be drawn anymore */
	private static final long NS_UNTIL_INACTIVE = 1_000_000_000L;
	
	/** different values so the walls don't flicker at a cave's entrance */
	private static final int MAX_SKY_LIGHT_TO_ENTER = 3;
	private static final int MAX_SKY_LIGHT_TO_STAY = 7;
	private static final int MIN_BLOCKS_BELOW_SURFACE = 3;
	
	private static final double ORIGIN_SNAP_GRID = 1024;
	private static final double ORIGIN_MAX_DRIFT = 4096;
	
	
	
	private final RenderableBoxGroup boxGroup;
	private final DhApiVec3d origin = new DhApiVec3d(0, 0, 0);
	
	private boolean isUnderground = false;
	private boolean hasWalls = false;
	private int lastChunkHash = 0;
	
	private long lastCameraCheckNs = 0L;
	private long lastChunkCheckNs = 0L;
	private long lastRebuildNs = 0L;
	private long lastUndergroundNs = 0L;
	
	
	
	//=============//
	// constructor //
	//=============//
	//region
	
	public CaveShadowRenderHandler(@NotNull IDhApiCustomRenderRegister renderer)
	{
		this.boxGroup = (RenderableBoxGroup) GENERIC_OBJECT_FACTORY.createRelativePositionedGroup(
			ModInfo.NAME+":CaveShadow", new DhApiVec3d(0, 0, 0), new ArrayList<>(0));
		this.boxGroup.setSsaoEnabled(false);
		this.boxGroup.setShading(DhApiRenderableBoxGroupShading.getUnshaded());
		// LODs closer than the walls are wrong as well
		this.boxGroup.alwaysInFront = true;
		this.boxGroup.setActive(false);
		this.boxGroup.setPreRenderFunc(this::beforeRender);
		
		renderer.add(this.boxGroup);
	}
	
	//endregion
	
	
	
	//===============//
	// before render //
	//===============//
	//region
	
	private void beforeRender(DhApiRenderParam apiRenderParam)
	{
		RenderParam renderParam = (RenderParam) apiRenderParam;
		DhVec3d cameraPos = renderParam.exactCameraPosition;
		long nowNs = System.nanoTime();
		
		if (nowNs - this.lastCameraCheckNs >= NS_BETWEEN_CAMERA_CHECKS)
		{
			this.lastCameraCheckNs = nowNs;
			this.isUnderground = canBeUsed(renderParam) && this.isUnderground(cameraPos);
		}
		
		if (!this.isUnderground)
		{
			// upload empty walls before disabling the group,
			// otherwise the old ones would be visible for a moment in the next cave
			if (this.hasWalls)
			{
				this.boxGroup.clear();
				this.boxGroup.triggerBoxChange();
				this.hasWalls = false;
				this.lastChunkHash = 0;
			}
			else if (nowNs - this.lastUndergroundNs > NS_UNTIL_INACTIVE)
			{
				this.boxGroup.setActive(false);
			}
			return;
		}
		
		this.lastUndergroundNs = nowNs;
		this.boxGroup.setActive(true);
		if (nowNs - this.lastChunkCheckNs >= NS_BETWEEN_CHUNK_CHECKS)
		{
			this.lastChunkCheckNs = nowNs;
			this.updateWalls(cameraPos, renderParam.clientLevelWrapper.getMinHeight(), nowNs);
		}
	}
	
	private static boolean canBeUsed(RenderParam renderParam)
	{
		return Config.Client.SeedTerrain.hideTerrainInCaves.get()
			&& renderParam.clientLevelWrapper.hasSkyLight()
			&& !renderParam.clientLevelWrapper.hasCeiling()
			// under water, blindness, etc.: the LODs are hidden by fog already
			&& !renderParam.vanillaFogEnabled
			&& (IRIS_ACCESSOR == null || !IRIS_ACCESSOR.isShaderPackInUse());
	}
	
	private boolean isUnderground(DhVec3d cameraPos)
	{
		int x = (int) Math.floor(cameraPos.x);
		int y = (int) Math.floor(cameraPos.y);
		int z = (int) Math.floor(cameraPos.z);
		
		int skyLight = MC_RENDER.getSkyLight(x, y, z);
		return skyLight != IMinecraftRenderWrapper.UNKNOWN_SKY_LIGHT
			&& skyLight <= (this.isUnderground ? MAX_SKY_LIGHT_TO_STAY : MAX_SKY_LIGHT_TO_ENTER)
			&& MC_RENDER.getSunlitHeight(x, z) >= y + MIN_BLOCKS_BELOW_SURFACE;
	}
	
	//endregion
	
	
	
	//=======//
	// walls //
	//=======//
	//region
	
	private void updateWalls(DhVec3d cameraPos, int minY, long nowNs)
	{
		int centerChunkX = LodUtil.getChunkPosFromDouble(cameraPos.x);
		int centerChunkZ = LodUtil.getChunkPosFromDouble(cameraPos.z);
		int renderDistance = MC_RENDER.getRenderDistance();
		boolean[][] drawnChunks = getDrawnChunks(centerChunkX, centerChunkZ, renderDistance, MC_RENDER::isChunkLoaded);
		
		int chunkHash = (((Arrays.deepHashCode(drawnChunks) * 31) + centerChunkX) * 31) + centerChunkZ;
		if (this.hasWalls 
			&& chunkHash == this.lastChunkHash
			&& nowNs - this.lastRebuildNs < NS_BETWEEN_REBUILDS)
		{
			return;
		}
		
		
		// the origin is changed as rarely as possible since the old walls will be visible until the new ones are uploaded
		if (!this.hasWalls
			|| Math.abs(cameraPos.x - this.origin.x) > ORIGIN_MAX_DRIFT
			|| Math.abs(cameraPos.z - this.origin.z) > ORIGIN_MAX_DRIFT)
		{
			this.origin.x = Math.floor(cameraPos.x / ORIGIN_SNAP_GRID) * ORIGIN_SNAP_GRID;
			this.origin.z = Math.floor(cameraPos.z / ORIGIN_SNAP_GRID) * ORIGIN_SNAP_GRID;
			this.boxGroup.setOriginBlockPos(this.origin);
		}
		
		this.boxGroup.clear();
		for (Wall wall : createWalls(drawnChunks, centerChunkX - renderDistance, centerChunkZ - renderDistance, minY, MC_RENDER::getSunlitHeight))
		{
			this.boxGroup.add(new DhApiRenderableBox(
				new DhApiVec3d(wall.minX - this.origin.x, minY, wall.minZ - this.origin.z),
				new DhApiVec3d(wall.maxX - this.origin.x, wall.maxY, wall.maxZ - this.origin.z),
				Color.BLACK, EDhApiBlockMaterial.UNKNOWN));
		}
		this.boxGroup.triggerBoxChange();
		
		this.hasWalls = true;
		this.lastChunkHash = chunkHash;
		this.lastRebuildNs = nowNs;
	}
	
	/** @return the chunks Minecraft draws, [x][z] starting at the center minus the render distance */
	public static boolean[][] getDrawnChunks(int centerChunkX, int centerChunkZ, int renderDistance, IChunkLoadedFunc isLoadedFunc)
	{
		int width = (renderDistance * 2) + 1;
		
		// Minecraft needs a chunk's neighbors to draw it, so one more chunk has to be checked on each side
		boolean[][] loaded = new boolean[width + 2][width + 2];
		for (int x = 0; x < width + 2; x++)
		{
			for (int z = 0; z < width + 2; z++)
			{
				loaded[x][z] = isLoadedFunc.isLoaded(centerChunkX - renderDistance - 1 + x, centerChunkZ - renderDistance - 1 + z);
			}
		}
		
		boolean[][] drawn = new boolean[width][width];
		for (int x = 0; x < width; x++)
		{
			for (int z = 0; z < width; z++)
			{
				boolean canBeDrawn = isInRenderDistance(x - renderDistance, z - renderDistance, renderDistance);
				for (int neighborX = x; neighborX <= x + 2 && canBeDrawn; neighborX++)
				{
					for (int neighborZ = z; neighborZ <= z + 2 && canBeDrawn; neighborZ++)
					{
						canBeDrawn = loaded[neighborX][neighborZ];
					}
				}
				drawn[x][z] = canBeDrawn;
			}
		}
		return drawn;
	}
	/** the same rounded shape Minecraft uses */
	private static boolean isInRenderDistance(int chunkOffsetX, int chunkOffsetZ, int renderDistance)
	{
		long x = Math.max(Math.abs(chunkOffsetX) - 1, 0);
		long z = Math.max(Math.abs(chunkOffsetZ) - 1, 0);
		long longer = Math.max(Math.max(x, z) - 1, 0);
		long shorter = Math.min(x, z);
		return (longer * longer) + (shorter * shorter) < (long) renderDistance * renderDistance;
	}
	
	/** Creates walls right behind the last blocks Minecraft draws, neighboring columns with the same height share a wall. */
	public static List<Wall> createWalls(boolean[][] drawnChunks, int minChunkX, int minChunkZ, int minY, ISurfaceHeightFunc heightFunc)
	{
		ArrayList<Wall> walls = new ArrayList<>();
		for (int x = 0; x < drawnChunks.length; x++)
		{
			for (int z = 0; z < drawnChunks[x].length; z++)
			{
				if (!drawnChunks[x][z])
				{
					continue;
				}
				
				int blockX = (minChunkX + x) * LodUtil.CHUNK_WIDTH;
				int blockZ = (minChunkZ + z) * LodUtil.CHUNK_WIDTH;
				int last = LodUtil.CHUNK_WIDTH - 1;
				if (!isDrawn(drawnChunks, x - 1, z)) { addWalls(walls, blockX, blockZ, false, -1, minY, heightFunc); }
				if (!isDrawn(drawnChunks, x + 1, z)) { addWalls(walls, blockX + last, blockZ, false, 1, minY, heightFunc); }
				if (!isDrawn(drawnChunks, x, z - 1)) { addWalls(walls, blockX, blockZ, true, -1, minY, heightFunc); }
				if (!isDrawn(drawnChunks, x, z + 1)) { addWalls(walls, blockX, blockZ + last, true, 1, minY, heightFunc); }
			}
		}
		return walls;
	}
	private static boolean isDrawn(boolean[][] drawnChunks, int x, int z)
	{
		return x >= 0 && x < drawnChunks.length
			&& z >= 0 && z < drawnChunks[x].length
			&& drawnChunks[x][z];
	}
	/** @param offset where the wall is relative to the given blocks, 1 or -1 */
	private static void addWalls(ArrayList<Wall> walls, int blockX, int blockZ, boolean alongX, int offset, int minY, ISurfaceHeightFunc heightFunc)
	{
		int start = 0;
		int startHeight = heightFunc.getHeight(blockX, blockZ);
		for (int i = 1; i <= LodUtil.CHUNK_WIDTH; i++)
		{
			int height = (i == LodUtil.CHUNK_WIDTH) 
				? Integer.MIN_VALUE
				: heightFunc.getHeight(blockX + (alongX ? i : 0), blockZ + (alongX ? 0 : i));
			if (height == startHeight && i != LodUtil.CHUNK_WIDTH)
			{
				continue;
			}
			
			if (startHeight > minY)
			{
				walls.add(alongX
					? new Wall(blockX + start, blockZ + offset, blockX + i, blockZ + offset + 1, startHeight)
					: new Wall(blockX + offset, blockZ + start, blockX + offset + 1, blockZ + i, startHeight));
			}
			start = i;
			startHeight = height;
		}
	}
	
	//endregion
	
	
	
	//================//
	// helper classes //
	//================//
	//region
	
	@FunctionalInterface
	public interface IChunkLoadedFunc { boolean isLoaded(int chunkX, int chunkZ); }
	
	@FunctionalInterface
	public interface ISurfaceHeightFunc { int getHeight(int blockX, int blockZ); }
	
	/** max values are exclusive */
	public static class Wall
	{
		public final int minX;
		public final int minZ;
		public final int maxX;
		public final int maxZ;
		public final int maxY;
		
		public Wall(int minX, int minZ, int maxX, int maxZ, int maxY)
		{
			this.minX = minX;
			this.minZ = minZ;
			this.maxX = maxX;
			this.maxZ = maxZ;
			this.maxY = maxY;
		}
	}
	
	//endregion
	
	
	
}
