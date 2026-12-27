package com.seibel.distanthorizons.core.util;

import com.seibel.distanthorizons.api.enums.worldGeneration.EDhApiDistantGeneratorMode;
import com.seibel.distanthorizons.api.enums.worldGeneration.EDhApiWorldGenerationStep;
import com.seibel.distanthorizons.core.config.Config;
import com.seibel.distanthorizons.core.file.fullDatafile.GeneratedFullDataSourceProvider;
import com.seibel.distanthorizons.core.file.fullDatafile.V2.FullDataSourceProviderV2;
import com.seibel.distanthorizons.core.file.fullDatafile.V2.FullDataUpdatePropagatorV2;
import com.seibel.distanthorizons.core.pos.DhChunkPos;
import com.seibel.distanthorizons.core.dependencyInjection.SingletonInjector;
import com.seibel.distanthorizons.core.pos.DhSectionPos;
import com.seibel.distanthorizons.core.util.math.DhVec3f;
import com.seibel.distanthorizons.core.wrapperInterfaces.minecraft.IMinecraftRenderWrapper;
import com.seibel.distanthorizons.core.render.CameraZoom;
import com.seibel.distanthorizons.core.render.PlayerMotion;
import org.jetbrains.annotations.Nullable;
import com.seibel.distanthorizons.core.pos.blockPos.DhBlockPos2D;
import com.seibel.distanthorizons.core.pos.blockPos.DhBlockPos;

import java.util.function.LongPredicate;

public class WorldGenUtil
{
	
	/** will always return true if a generation max radius isn't set */
	public static boolean isPosInWorldGenRange(
		long requestedPos,
		int centerChunkX, int centerChunkZ,
		int maxChunkRadius)
	{
		if (maxChunkRadius <= 0)
		{
			return true;
		}
		
		
		DhBlockPos centerBlockPos = new DhChunkPos(centerChunkX, centerChunkZ).centerBlockPos();
		int blockDistanceFromCenter = DhSectionPos.getChebyshevSignedBlockDistance(requestedPos, centerBlockPos);
		
		int maxBlockRadius = maxChunkRadius * LodUtil.CHUNK_WIDTH;
		
		return blockDistanceFromCenter <= maxBlockRadius;
	}
	
	/** 
	 * Limits how far away rough terrain is replaced with fully generated chunks, -1 for no limit. <br>
	 * Only set when terrain is generated from a seed while connected to a server.
	 */
	public static volatile int seedMaxRegenDistanceInBlocks = -1;
	
	/**
	 * Rough terrain generated from a seed also has simplified trees and structures. <br>
	 * It's saved as a later step than normal rough terrain so older LODs without them are generated again.
	 */
	public static final EDhApiWorldGenerationStep SEED_ROUGH_STEP = EDhApiWorldGenerationStep.CARVERS;
	
	/** missing terrain is never generated with more detail than this at first */
	public static final byte SEED_FIRST_SECTION_DETAIL_LEVEL = DhSectionPos.SECTION_BLOCK_DETAIL_LEVEL + 1;
	
	/** true if there's rough terrain everywhere around the player, even if the horizon isn't done */
	public static volatile boolean seedNearbyFilled = false;
	public static final int SEED_NEARBY_FILLED_BLOCK_DISTANCE = 1_024;
	/** how far rough terrain is replaced by detailed terrain while the horizon isn't done */
	public static final int SEED_NEARBY_REGEN_BLOCK_DISTANCE = 512;
	/** how far around the crosshair rough terrain is replaced by detailed terrain while zoomed in */
	public static final int SEED_ZOOM_REGEN_BLOCK_DISTANCE = 384;
	
	/** 
	 * Returns true if there's a forest at the given position, null if that's unknown. <br>
	 * Rough terrain doesn't have trees, so forests change the most when they're fully generated.
	 */
	@Nullable
	public static volatile LongPredicate seedForestChecker = null;
	private static final double FOREST_DISTANCE_MULTIPLIER = 0.6;
	
	private static double getForestDistanceMultiplier(long pos)
	{
		LongPredicate forestChecker = seedForestChecker;
		return (forestChecker != null
				&& DhSectionPos.getDetailLevel(pos) == DhSectionPos.SECTION_BLOCK_DETAIL_LEVEL
				&& forestChecker.test(pos))
			? FOREST_DISTANCE_MULTIPLIER
			: 1.0;
	}
	
	/** a longer queue would have to be emptied before terrain ahead of the player could be generated */
	public static final int MAX_WAITING_SEED_TASKS_WHILE_MOVING = 8;
	
	/**
	 * The same as {@link WorldGenUtil#getNearestFirstPriority} while the player is standing still or zoomed in,
	 * otherwise what they're moving towards goes first.
	 *
	 * @param motion get this once per sort via {@link PlayerMotion#getCurrent()} since it can change while sorting
	 * @return lower numbers should be generated first
	 */
	public static int getGenerationPriority(long pos, DhBlockPos2D playerPos, @Nullable DhVec3f lookVector, PlayerMotion motion)
	{
		boolean zoomedIn = CameraZoom.INSTANCE.magnification > CameraZoom.NOT_ZOOMED_MAGNIFICATION;
		return (motion.isMoving && !zoomedIn)
			? motion.getRingPriority(pos, playerPos, getForestDistanceMultiplier(pos))
			: getNearestFirstPriority(pos, playerPos, lookVector);
	}
	
	/** @return true if the position can be seen while the player is zoomed in */
	public static boolean isPosZoomedAt(long pos, double playerBlockX, double playerBlockZ)
	{
		CameraZoom zoom = CameraZoom.INSTANCE;
		return zoom.magnification > CameraZoom.NOT_ZOOMED_MAGNIFICATION
			&& zoom.coneIntersectsCircle(
				playerBlockX, playerBlockZ,
				DhSectionPos.getCenterBlockPosX(pos), DhSectionPos.getCenterBlockPosZ(pos),
				DhSectionPos.getBlockWidth(pos) * (Math.sqrt(2.0) / 2.0));
	}
	
	/** @return -1 if there's no limit */
	public static int getMaxRegenDistanceInBlocks()
	{
		int configDistance = getConfigMaxRegenDistanceInBlocks();
		int seedDistance = seedMaxRegenDistanceInBlocks;
		if (seedDistance < 0)
		{
			return configDistance;
		}
		return (configDistance < 0) ? seedDistance : Math.min(configDistance, seedDistance);
	}
	/** @return -1 for infinity */
	private static int getConfigMaxRegenDistanceInBlocks()
	{
		int lodChunkDist = Config.Client.Advanced.Graphics.Quality.lodChunkRenderDistanceRadius.get();
		int lodBlockDist = lodChunkDist * LodUtil.CHUNK_WIDTH;
		
		double percent = Config.Common.WorldGenerator.surfaceRegenMaxDistancePercent.get();
		if (percent < 0.0f)
		{
			return -1;
		}
		
		return (int)(lodBlockDist * percent);
	}
	
	/**
	 * Used when terrain is generated from a seed while connected to a server. <br>
	 * The sections closest to the player go first, no matter their detail level.
	 * At similar distances what the player is looking at goes before what's outside the screen.
	 *
	 * @param lookVector null if unknown, get this once per sort via {@link WorldGenUtil#getLookVectorOrNull()}
	 *                   since the player can turn while sorting
	 * @return lower numbers should be generated first
	 */
	public static int getNearestFirstPriority(long pos, DhBlockPos2D targetPos, @Nullable DhVec3f lookVector)
	{
		double xDiff = DhSectionPos.getCenterBlockPosX(pos) - targetPos.x;
		double zDiff = DhSectionPos.getCenterBlockPosZ(pos) - targetPos.z;
		double halfWidth = DhSectionPos.getBlockWidth(pos) / 2.0;
		
		// distance to the closest edge, the center would put large sections too far back
		double xEdgeDist = Math.max(Math.abs(xDiff) - halfWidth, 0);
		double zEdgeDist = Math.max(Math.abs(zDiff) - halfWidth, 0);
		double forestMultiplier = getForestDistanceMultiplier(pos);
		double distance = Math.sqrt(xEdgeDist * xEdgeDist + zEdgeDist * zEdgeDist) * forestMultiplier;
		
		// what the player is zoomed at goes first, starting with what's at the crosshair
		if (lookVector != null
			&& isPosZoomedAt(pos, targetPos.x, targetPos.z))
		{
			CameraZoom zoom = CameraZoom.INSTANCE;
			double zoomDistance = distance;
			if (zoom.hasCrosshairTarget)
			{
				zoomDistance = Math.sqrt(
					Math.pow(DhSectionPos.getCenterBlockPosX(pos) - zoom.crosshairTargetBlockPosX, 2)
					+ Math.pow(DhSectionPos.getCenterBlockPosZ(pos) - zoom.crosshairTargetBlockPosZ, 2)) * forestMultiplier;
			}
			// negative so it's always before everything else
			return (int) Math.max(zoomDistance, 0) - ZOOMED_PRIORITY_OFFSET;
		}
		
		// the section the player is in, and the ones around it, are always needed
		if (lookVector == null
			|| distance <= ALWAYS_NEEDED_BLOCK_DISTANCE)
		{
			return (int) distance;
		}
		
		double lookLength = Math.sqrt(lookVector.x * lookVector.x + lookVector.z * lookVector.z);
		if (lookLength < 0.1)
		{
			// looking straight up or down
			return (int) distance;
		}
		
		double cosAngle = (xDiff * lookVector.x + zDiff * lookVector.z)
			/ (Math.sqrt(xDiff * xDiff + zDiff * zDiff) * lookLength);
		
		// Slightly wider than the screen so small head movements don't change the order.
		// Sections outside aren't skipped, otherwise turning around would always show holes.
		return (cosAngle >= MIN_COS_ANGLE_IN_VIEW)
			? (int) distance
			: (int) (distance * OUT_OF_VIEW_DISTANCE_MULTIPLIER);
	}
	private static final int ALWAYS_NEEDED_BLOCK_DISTANCE = 160;
	private static final int ZOOMED_PRIORITY_OFFSET = 1_000_000;
	private static final double OUT_OF_VIEW_DISTANCE_MULTIPLIER = 1.5;
	/** ~65 degrees to each side */
	private static final double MIN_COS_ANGLE_IN_VIEW = 0.42;
	
	/** @return null on a dedicated server or if the camera isn't available */
	@Nullable
	public static DhVec3f getLookVectorOrNull()
	{
		try
		{
			IMinecraftRenderWrapper mcRender = SingletonInjector.INSTANCE.get(IMinecraftRenderWrapper.class);
			return (mcRender != null) ? mcRender.getLookAtVector() : null;
		}
		catch (Exception e)
		{
			// the camera is unavailable while (un)loading a world
			return null;
		}
	}
	
	/** @see FullDataUpdatePropagatorV2 */
	public static boolean regenAllowed(FullDataSourceProviderV2 provider)
	{
		if (!(provider instanceof GeneratedFullDataSourceProvider))
		{
			// this provider doesn't allow generation
			return false;
		}
		
		if (!provider.getGeneratorPlan().chunkGenEnabled)
		{
			// chunk gen isn't allowed right now
			return false;
		}
		
		if (Config.Common.WorldGenerator.generatorPlan.get().surfaceGenEnabled
			&& Config.Common.WorldGenerator.chunkGeneratorMode.get() == EDhApiDistantGeneratorMode.PRE_EXISTING_ONLY)
		{
			// Don't try re-generating pre-existing chunks
			// since this will cause holes for missing/empty chunks.
			
			// In the future we may want to change this so it ignores empty chunks instead,
			// but that may cause weird/un-intended behavior for worlds that have intentionally
			// empty chunks.
			return false;
		}
		
		return true;
	}
	
	
	
}
