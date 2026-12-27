package com.seibel.distanthorizons.core.render;

import com.seibel.distanthorizons.core.config.Config;
import com.seibel.distanthorizons.core.pos.DhSectionPos;
import com.seibel.distanthorizons.core.pos.blockPos.DhBlockPos2D;

/**
 * Describes which way and how fast the player is moving. <br>
 * Terrain is improved in rings around the player, in each ring what they're moving towards goes first.
 * The faster the player is the farther the rings reach ahead of them.
 */
public class PlayerMotion
{
	private static final PlayerMotion STANDING_STILL = new PlayerMotion(0.0, 0.0, 0.0);
	
	/** slower than walking */
	private static final double MIN_BLOCKS_PER_SECOND = 3.0;
	/** at this speed what's behind the player is pushed back the most */
	private static final double FULL_EFFECT_BLOCKS_PER_SECOND = 20.0;
	
	/** terrain that's reached sooner than this can't be finished in time */
	private static final double PATH_START_IN_SECONDS = 1.0;
	private static final double PATH_END_IN_SECONDS = 6.0;
	private static final double MAX_PATH_END_IN_BLOCKS = 640.0;
	/** close parts of the path go first */
	private static final double PATH_DISTANCE_MULTIPLIER = 0.2;
	
	/** LODs are loaded with the detail they'll need after this time */
	private static final double DETAIL_LEAD_IN_SECONDS = 2.0;
	private static final double MAX_DETAIL_LEAD_IN_BLOCKS = 192.0;
	
	/** each ring is twice as large as the one before it */
	private static final double FIRST_RING_IN_BLOCKS = 128.0;
	/** how important the direction is inside a ring, compared to the distance */
	private static final double DIRECTION_WEIGHT = 0.6;
	/** how much farther away terrain directly behind the player counts at full speed */
	private static final double BEHIND_DISTANCE_MULTIPLIER = 1.5;
	
	
	
	public final double blocksPerSecond;
	public final boolean isMoving;
	/** normalized */
	private final double directionX;
	/** normalized */
	private final double directionZ;
	
	private final double pathStartInBlocks;
	private final double pathEndInBlocks;
	private final double detailLeadInBlocks;
	private final double behindMultiplier;
	
	
	
	//=============//
	// constructor //
	//=============//
	//region
	
	/** @param directionX the direction has to be normalized */
	public PlayerMotion(double directionX, double directionZ, double blocksPerSecond)
	{
		this.directionX = directionX;
		this.directionZ = directionZ;
		this.blocksPerSecond = blocksPerSecond;
		this.isMoving = (blocksPerSecond >= MIN_BLOCKS_PER_SECOND);
		
		this.pathEndInBlocks = Math.min(blocksPerSecond * PATH_END_IN_SECONDS, MAX_PATH_END_IN_BLOCKS);
		this.pathStartInBlocks = Math.min(blocksPerSecond * PATH_START_IN_SECONDS, this.pathEndInBlocks / 2.0);
		this.detailLeadInBlocks = this.isMoving ? Math.min(blocksPerSecond * DETAIL_LEAD_IN_SECONDS, MAX_DETAIL_LEAD_IN_BLOCKS) : 0.0;
		this.behindMultiplier = BEHIND_DISTANCE_MULTIPLIER * Math.min(blocksPerSecond / FULL_EFFECT_BLOCKS_PER_SECOND, 1.0);
	}
	
	/** The result never changes, get it once if several positions are compared with each other. */
	public static PlayerMotion getCurrent()
	{
		return Config.Client.SeedTerrain.prioritizeMovement.get()
			? Tracker.INSTANCE.motion
			: STANDING_STILL;
	}
	
	//endregion
	
	
	
	//==========//
	// priority //
	//==========//
	//region
	
	/**
	 * @param distanceMultiplier less than 1 if the position is more important than others
	 * @return lower numbers should be loaded or generated first
	 */
	public int getRingPriority(long pos, DhBlockPos2D playerPos, double distanceMultiplier)
	{
		double offsetX = DhSectionPos.getCenterBlockPosX(pos) - playerPos.x;
		double offsetZ = DhSectionPos.getCenterBlockPosZ(pos) - playerPos.z;
		double halfWidth = DhSectionPos.getBlockWidth(pos) / 2.0;
		
		// distance between the section's edge and where the player is about to be
		double distanceAlongPath = (offsetX * this.directionX) + (offsetZ * this.directionZ);
		double closestPathPoint = Math.max(this.pathStartInBlocks, Math.min(distanceAlongPath, this.pathEndInBlocks));
		double edgeOffsetX = Math.max(Math.abs(offsetX - (this.directionX * closestPathPoint)) - halfWidth, 0.0);
		double edgeOffsetZ = Math.max(Math.abs(offsetZ - (this.directionZ * closestPathPoint)) - halfWidth, 0.0);
		double distance = Math.sqrt((edgeOffsetX * edgeOffsetX) + (edgeOffsetZ * edgeOffsetZ));
		distance += (closestPathPoint - this.pathStartInBlocks) * PATH_DISTANCE_MULTIPLIER;
		
		// 1 = directly ahead, -1 = directly behind
		double centerDistance = Math.sqrt((offsetX * offsetX) + (offsetZ * offsetZ));
		double cosAngle = (centerDistance <= halfWidth) ? 1.0 : (distanceAlongPath / centerDistance);
		if (cosAngle < 0.0)
		{
			distance *= 1.0 + (-cosAngle * this.behindMultiplier);
		}
		distance *= distanceMultiplier;
		
		double ringStart = 0.0;
		double ringEnd = FIRST_RING_IN_BLOCKS;
		while (distance >= ringEnd)
		{
			ringStart = ringEnd;
			ringEnd *= 2.0;
		}
		
		double percentThroughRing = (distance - ringStart) / (ringEnd - ringStart);
		double percentTurnedAway = (1.0 - cosAngle) / 2.0;
		return (int) (ringStart + ((ringEnd - ringStart)
			* ((percentTurnedAway * DIRECTION_WEIGHT) + (percentThroughRing * (1.0 - DIRECTION_WEIGHT)))));
	}
	
	/** @return the smallest distance the player will have to the given position in the next moments, if they keep moving */
	public double getUpcomingDistance(DhBlockPos2D playerPos, double blockPosX, double blockPosZ)
	{
		double offsetX = blockPosX - playerPos.x;
		double offsetZ = blockPosZ - playerPos.z;
		double distanceAlongPath = (offsetX * this.directionX) + (offsetZ * this.directionZ);
		double closestPathPoint = Math.max(0.0, Math.min(distanceAlongPath, this.detailLeadInBlocks));
		offsetX -= this.directionX * closestPathPoint;
		offsetZ -= this.directionZ * closestPathPoint;
		return Math.sqrt((offsetX * offsetX) + (offsetZ * offsetZ));
	}
	
	/** @return the middle of where the player will be in the next moments */
	public DhBlockPos2D getUpcomingPos(DhBlockPos2D playerPos)
	{
		double pathMiddle = this.isMoving ? (this.pathStartInBlocks + this.pathEndInBlocks) / 2.0 : 0.0;
		return new DhBlockPos2D(
			playerPos.x + (int) (this.directionX * pathMiddle),
			playerPos.z + (int) (this.directionZ * pathMiddle));
	}
	
	//endregion
	
	
	
	//==========//
	// tracking //
	//==========//
	//region
	
	/** Calculates the motion from where the player was during the last second. */
	public static class Tracker
	{
		public static final Tracker INSTANCE = new Tracker();
		
		private static final int SAMPLE_COUNT = 11;
		private static final long MS_BETWEEN_SAMPLES = 100L;
		private static final long MIN_MEASURED_MS = 300L;
		/** the game was paused or the level wasn't loaded */
		private static final long MAX_MS_BETWEEN_SAMPLES = 2_000L;
		/** faster is a teleport */
		private static final double MAX_BLOCKS_PER_SECOND = 400.0;
		
		private final double[] sampleX = new double[SAMPLE_COUNT];
		private final double[] sampleZ = new double[SAMPLE_COUNT];
		private final long[] sampleMs = new long[SAMPLE_COUNT];
		private int count = 0;
		private int nextIndex = 0;
		
		private volatile PlayerMotion motion = STANDING_STILL;
		public PlayerMotion getMotion() { return this.motion; }
		
		
		public synchronized void update(double x, double z, long nowMs)
		{
			if (this.count > 0)
			{
				int lastIndex = (this.nextIndex + SAMPLE_COUNT - 1) % SAMPLE_COUNT;
				long msSinceLast = nowMs - this.sampleMs[lastIndex];
				if (msSinceLast >= 0 && msSinceLast < MS_BETWEEN_SAMPLES)
				{
					return;
				}
				
				double blocksSinceLast = Math.hypot(x - this.sampleX[lastIndex], z - this.sampleZ[lastIndex]);
				if (msSinceLast < 0
					|| msSinceLast > MAX_MS_BETWEEN_SAMPLES
					|| blocksSinceLast * 1_000.0 / msSinceLast > MAX_BLOCKS_PER_SECOND)
				{
					this.count = 0;
					this.motion = STANDING_STILL;
				}
			}
			
			this.sampleX[this.nextIndex] = x;
			this.sampleZ[this.nextIndex] = z;
			this.sampleMs[this.nextIndex] = nowMs;
			this.nextIndex = (this.nextIndex + 1) % SAMPLE_COUNT;
			this.count = Math.min(this.count + 1, SAMPLE_COUNT);
			
			int oldestIndex = (this.nextIndex + SAMPLE_COUNT - this.count) % SAMPLE_COUNT;
			long measuredMs = nowMs - this.sampleMs[oldestIndex];
			if (measuredMs < MIN_MEASURED_MS)
			{
				return;
			}
			
			double movedX = x - this.sampleX[oldestIndex];
			double movedZ = z - this.sampleZ[oldestIndex];
			double movedBlocks = Math.hypot(movedX, movedZ);
			double blocksPerSecond = movedBlocks * 1_000.0 / measuredMs;
			this.motion = (blocksPerSecond >= MIN_BLOCKS_PER_SECOND)
				? new PlayerMotion(movedX / movedBlocks, movedZ / movedBlocks, blocksPerSecond)
				: STANDING_STILL;
		}
	}
	
	//endregion
	
	
	
}
