package tests;

import com.seibel.distanthorizons.core.pos.DhSectionPos;
import com.seibel.distanthorizons.core.pos.blockPos.DhBlockPos;
import com.seibel.distanthorizons.core.pos.blockPos.DhBlockPos2D;
import com.seibel.distanthorizons.core.render.PlayerMotion;
import org.junit.Assert;
import org.junit.Test;

public class PlayerMotionTest
{
	private static final DhBlockPos2D PLAYER_POS = new DhBlockPos2D(32, 32);
	
	private static int getPriority(PlayerMotion motion, int blockOffsetX, int blockOffsetZ)
	{
		long pos = DhSectionPos.encodeContaining(DhSectionPos.SECTION_BLOCK_DETAIL_LEVEL, new DhBlockPos(PLAYER_POS.x + blockOffsetX, 0, PLAYER_POS.z + blockOffsetZ));
		return motion.getRingPriority(pos, PLAYER_POS, 1.0);
	}
	
	/** moves with the given speed for 2 seconds, with 20 ticks per second */
	private static PlayerMotion track(PlayerMotion.Tracker tracker, long startMs, double startX, double blocksPerSecond)
	{
		for (int i = 0; i <= 40; i++)
		{
			tracker.update(startX + (blocksPerSecond * i / 20.0), 0.0, startMs + (i * 50L));
		}
		return tracker.getMotion();
	}
	
	
	
	@Test
	public void aheadGoesFirst()
	{
		for (double speed : new double[] { 4.3, 10.0, 33.0, 100.0 })
		{
			PlayerMotion motion = new PlayerMotion(1.0, 0.0, speed);
			int ahead = getPriority(motion, 320, 0);
			int side = getPriority(motion, 0, 320);
			int behind = getPriority(motion, -320, 0);
			Assert.assertTrue("speed " + speed + ": ahead " + ahead + " side " + side, ahead < side);
			Assert.assertTrue("speed " + speed + ": side " + side + " behind " + behind, side < behind);
		}
	}
	
	@Test
	public void closestRingIsDoneBeforeFartherOnes()
	{
		// while walking everything next to the player is still more important than what's far ahead
		PlayerMotion walking = new PlayerMotion(1.0, 0.0, 4.3);
		Assert.assertTrue(getPriority(walking, -64, 0) < getPriority(walking, 512, 0));
		
		// while flying it's the other way around
		PlayerMotion flying = new PlayerMotion(1.0, 0.0, 60.0);
		Assert.assertTrue(getPriority(flying, 320, 0) < getPriority(flying, -192, 0));
	}
	
	@Test
	public void fasterReachesFartherAhead()
	{
		int slow = getPriority(new PlayerMotion(1.0, 0.0, 10.0), 448, 0);
		int fast = getPriority(new PlayerMotion(1.0, 0.0, 80.0), 448, 0);
		Assert.assertTrue("slow " + slow + " fast " + fast, fast < slow);
	}
	
	@Test
	public void detailIsPreparedAhead()
	{
		PlayerMotion motion = new PlayerMotion(1.0, 0.0, 50.0);
		Assert.assertEquals(200.0, motion.getUpcomingDistance(PLAYER_POS, PLAYER_POS.x + 300, PLAYER_POS.z), 0.01);
		Assert.assertEquals(0.0, motion.getUpcomingDistance(PLAYER_POS, PLAYER_POS.x + 80, PLAYER_POS.z), 0.01);
		Assert.assertEquals(300.0, motion.getUpcomingDistance(PLAYER_POS, PLAYER_POS.x - 300, PLAYER_POS.z), 0.01);
		Assert.assertEquals(300.0, motion.getUpcomingDistance(PLAYER_POS, PLAYER_POS.x, PLAYER_POS.z + 300), 0.01);
	}
	
	@Test
	public void trackerMeasuresSpeed()
	{
		PlayerMotion.Tracker tracker = new PlayerMotion.Tracker();
		PlayerMotion motion = track(tracker, 1_000L, 0.0, 30.0);
		Assert.assertTrue(motion.isMoving);
		Assert.assertEquals(30.0, motion.blocksPerSecond, 0.5);
		
		// stopping takes about a second to notice
		Assert.assertFalse(track(tracker, 3_050L, 60.0, 0.0).isMoving);
	}
	
	@Test
	public void teleportsAndPausesAreNotMovement()
	{
		PlayerMotion.Tracker tracker = new PlayerMotion.Tracker();
		track(tracker, 1_000L, 0.0, 0.0);
		tracker.update(5_000.0, 0.0, 3_100L);
		Assert.assertFalse(tracker.getMotion().isMoving);
		
		tracker.update(5_010.0, 0.0, 9_000L);
		Assert.assertFalse(tracker.getMotion().isMoving);
	}
	
}
