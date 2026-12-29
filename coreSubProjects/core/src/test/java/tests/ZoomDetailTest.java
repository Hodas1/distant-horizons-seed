package tests;

import com.seibel.distanthorizons.core.render.QuadTree.RecentSectionCache;
import com.seibel.distanthorizons.core.render.ZoomDetail;
import org.junit.Assert;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;

public class ZoomDetailTest
{
	/** 1080 pixels high, FOV 70 with a 6x zoom */
	private static final double PIXELS_PER_TANGENT = 540.0 / Math.tan(Math.toRadians(35.0)) * 6.0;
	
	
	
	@Test
	public void columnAreaDependsOnTheView()
	{
		double flat = ZoomDetail.getColumnArea(16.0, 8_000.0, -80.0, 0.0, PIXELS_PER_TANGENT);
		double hills = ZoomDetail.getColumnArea(16.0, 8_000.0, -80.0, 0.5, PIXELS_PER_TANGENT);
		double fromAbove = ZoomDetail.getColumnArea(16.0, 8_000.0, -8_000.0, 0.0, PIXELS_PER_TANGENT);
		
		// flat ground far away is only a thin line
		Assert.assertTrue("flat " + flat, flat < ZoomDetail.MIN_COLUMN_AREA_IN_PIXELS);
		Assert.assertTrue("hills " + hills, hills > ZoomDetail.MIN_COLUMN_AREA_IN_PIXELS);
		Assert.assertTrue("from above " + fromAbove, fromAbove > hills);
		// the camera can be above or below
		Assert.assertEquals(flat, ZoomDetail.getColumnArea(16.0, 8_000.0, 80.0, 0.0, PIXELS_PER_TANGENT), 0.0001);
	}
	
	@Test
	public void smallerColumnsAreFourTimesLessImportant()
	{
		double large = ZoomDetail.getColumnArea(16.0, 4_000.0, -80.0, 0.3, PIXELS_PER_TANGENT);
		double small = ZoomDetail.getColumnArea(8.0, 4_000.0, -80.0, 0.3, PIXELS_PER_TANGENT);
		Assert.assertEquals(large / 4.0, small, 0.0001);
	}
	
	@Test
	public void recentSectionsAreKeptUntilTheLimit()
	{
		ArrayList<String> closed = new ArrayList<>();
		RecentSectionCache<String> cache = new RecentSectionCache<>(100L, 1_000L, closed::add);
		
		cache.add(1L, "a", 5L, 40L, 0L);
		cache.add(2L, "b", 6L, 40L, 100L);
		Assert.assertTrue(cache.contains(1L));
		Assert.assertTrue(closed.isEmpty());
		
		// too many bytes, the oldest is removed
		cache.add(3L, "c", 7L, 40L, 200L);
		Assert.assertEquals(Arrays.asList("a"), closed);
		Assert.assertNull(cache.take(1L));
		
		// whoever takes something has to close it
		RecentSectionCache.Entry<String> entry = cache.take(2L);
		Assert.assertNotNull(entry);
		Assert.assertEquals("b", entry.value);
		Assert.assertEquals(6L, entry.coverage);
		Assert.assertEquals(1, cache.size());
		
		// too old
		cache.add(4L, "d", 0L, 40L, 1_100L);
		cache.removeOld(1_250L);
		Assert.assertEquals(Arrays.asList("a", "c"), closed);
		
		// the section changed
		cache.remove(4L);
		cache.remove(4L);
		Assert.assertEquals(Arrays.asList("a", "c", "d"), closed);
		Assert.assertEquals(0, cache.size());
	}
	
	@Test
	public void addingTheSamePositionAgainClosesTheOldValue()
	{
		ArrayList<String> closed = new ArrayList<>();
		RecentSectionCache<String> cache = new RecentSectionCache<>(100L, 1_000L, closed::add);
		cache.add(1L, "old", 0L, 60L, 0L);
		cache.add(1L, "new", 0L, 60L, 10L);
		Assert.assertEquals(Arrays.asList("old"), closed);
		
		cache.clear();
		Assert.assertEquals(Arrays.asList("old", "new"), closed);
	}
	
}
