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

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

/**
 * Calculates the lower 48 bits of a world seed (the "structure seed") from where structures were placed. <br><br>
 *
 * Each kind of structure splits the world into square regions, "spacing" chunks wide. Every region has exactly
 * one chunk where the structure can start, picked with the old random generator of Java that only uses
 * the lower 48 bits of the seed: <br>
 * <code> random = (regionX * 341873128712 + regionZ * 132897987541 + seed + salt) </code>,
 * <code> chunkX = regionX * spacing + random.nextInt(spacing - separation) </code>, then the same for Z. <br><br>
 *
 * Trying all 2^48 possibilities would take hours. But the lowest bits of that random generator only depend on
 * the lowest bits of the seed, and <code>nextInt(n)</code> with an even n keeps some of them: with n = 24 the
 * result modulo 8 is the 3 bits above bit 17 of the random state. So the lowest 20 bits of the seed are found
 * first from the even ranges (temples, huts, igloos, outposts, shipwrecks, ocean ruins, villages).
 * For the upper bits the random state is built backwards from the result of the structure that allows
 * the fewest states (a ruined portal allows only one in 25), then the seed is calculated from that state
 * and compared with all other structures. <br><br>
 *
 * The upper 16 bits of the seed don't change where structures are, they come from the bedrock of the Overworld
 * (see {@link SeedBedrockSolver#findSeed}).
 */
public final class SeedStructureSolver
{
	/** java.util.Random */
	private static final long MULTIPLIER = 0x5DEECE66DL;
	private static final long INVERSE_MULTIPLIER = 0xDFE05BCB1365L;
	private static final long INCREMENT = 0xBL;
	private static final int BITS = 48;
	private static final long MASK = (1L << BITS) - 1;
	/** the random number generator returns its state from this bit on with next(31) */
	private static final int NEXT_INT_SHIFT = BITS - 31;
	private static final long REGION_X_MULTIPLIER = 341873128712L;
	private static final long REGION_Z_MULTIPLIER = 132897987541L;
	
	/** how many seeds can be tried at most before giving up, a few seconds with a few threads */
	public static final double MAX_STEPS = 4.0E9;
	/** 
	 * More than this means there aren't enough structures to tell the seeds apart. 
	 * Each of them has 65,536 possible upper bits that have to be compared with the Overworld's bedrock.
	 */
	public static final int MAX_RESULT_COUNT = 16;
	private static final int STEPS_BETWEEN_CANCEL_CHECKS = 1 << 20;
	
	
	
	//============//
	// placements //
	//============//
	//region
	
	/** how Minecraft places one kind of structure (values from data/minecraft/worldgen/structure_set) */
	public static final class Placement
	{
		public static final Placement VILLAGE = new Placement("village", 34, 8, 10387312, false);
		public static final Placement DESERT_PYRAMID = new Placement("desert_pyramid", 32, 8, 14357617, false);
		public static final Placement IGLOO = new Placement("igloo", 32, 8, 14357618, false);
		public static final Placement JUNGLE_TEMPLE = new Placement("jungle_temple", 32, 8, 14357619, false);
		public static final Placement SWAMP_HUT = new Placement("swamp_hut", 32, 8, 14357620, false);
		public static final Placement PILLAGER_OUTPOST = new Placement("pillager_outpost", 32, 8, 165745296, false);
		public static final Placement OCEAN_RUIN = new Placement("ocean_ruin", 20, 8, 14357621, false);
		public static final Placement SHIPWRECK = new Placement("shipwreck", 24, 4, 165745295, false);
		public static final Placement RUINED_PORTAL = new Placement("ruined_portal", 40, 15, 34222645, false);
		public static final Placement ANCIENT_CITY = new Placement("ancient_city", 24, 8, 20083232, false);
		public static final Placement TRAIL_RUINS = new Placement("trail_ruins", 34, 8, 83469867, false);
		public static final Placement TRIAL_CHAMBERS = new Placement("trial_chambers", 34, 12, 94251327, false);
		public static final Placement MONUMENT = new Placement("monument", 32, 5, 10387313, true);
		public static final Placement MANSION = new Placement("mansion", 80, 20, 10387319, true);
		
		public final String name;
		public final int spacing;
		public final int separation;
		public final int salt;
		/** the average of two random numbers instead of one */
		public final boolean triangular;
		/** spacing - separation, the range of nextInt */
		public final int range;
		/** how many of the lowest bits of nextInt's result are also the random state's bits, 0 for triangular and powers of two */
		public final int liftableBits;
		
		public Placement(String name, int spacing, int separation, int salt, boolean triangular)
		{
			this.name = name;
			this.spacing = spacing;
			this.separation = separation;
			this.salt = salt;
			this.triangular = triangular;
			this.range = spacing - separation;
			boolean isPowerOfTwo = (this.range & (this.range - 1)) == 0;
			this.liftableBits = (triangular || isPowerOfTwo) ? 0 : Math.min(Integer.numberOfTrailingZeros(this.range), 3);
		}
		
		/** @return the chunk X and Z where this structure can start in the region with the given chunk */
		public int[] getStartChunk(long seed, int chunkX, int chunkZ)
		{
			int regionX = Math.floorDiv(chunkX, this.spacing);
			int regionZ = Math.floorDiv(chunkZ, this.spacing);
			long[] state = { getRegionState(seed, regionX, regionZ, this.salt) };
			int offsetX = this.nextOffset(state);
			int offsetZ = this.nextOffset(state);
			return new int[] { regionX * this.spacing + offsetX, regionZ * this.spacing + offsetZ };
		}
		private int nextOffset(long[] state)
		{
			return this.triangular 
				? (nextInt(state, this.range) + nextInt(state, this.range)) / 2 
				: nextInt(state, this.range);
		}
		
		@Override 
		public String toString() { return this.name; }
	}
	
	/** a structure that was found */
	public static final class Observation
	{
		public final Placement placement;
		public final int regionX;
		public final int regionZ;
		public final int offsetX;
		public final int offsetZ;
		
		/** @param chunkX the chunk where the structure starts */
		public Observation(Placement placement, int chunkX, int chunkZ)
		{
			this.placement = placement;
			this.regionX = Math.floorDiv(chunkX, placement.spacing);
			this.regionZ = Math.floorDiv(chunkZ, placement.spacing);
			this.offsetX = chunkX - this.regionX * placement.spacing;
			this.offsetZ = chunkZ - this.regionZ * placement.spacing;
		}
		
		/** false if the structure can't start in this chunk at all */
		public boolean isPossible()
		{
			int max = this.placement.range - 1;
			return this.offsetX >= 0 && this.offsetX <= max && this.offsetZ >= 0 && this.offsetZ <= max;
		}
		
		/** how much this structure says about the seed */
		public double getBits() { return 2 * Math.log(this.placement.range) / Math.log(2); }
		
		@Override
		public boolean equals(Object other)
		{
			if (!(other instanceof Observation))
			{
				return false;
			}
			Observation observation = (Observation) other;
			return observation.placement == this.placement && observation.regionX == this.regionX && observation.regionZ == this.regionZ;
		}
		@Override
		public int hashCode() { return (this.placement.salt * 31 + this.regionX) * 31 + this.regionZ; }
		
		boolean matches(long seed)
		{
			long[] state = { getRegionState(seed, this.regionX, this.regionZ, this.placement.salt) };
			return this.placement.nextOffset(state) == this.offsetX 
				&& this.placement.nextOffset(state) == this.offsetZ;
		}
	}
	
	//endregion
	
	
	
	//=========//
	// solving //
	//=========//
	//region
	
	/** a rough estimate of how many steps {@link #findStructureSeeds} needs, compared with {@link #MAX_STEPS} */
	public static double estimateSteps(List<Observation> observations)
	{
		List<Observation> list = distinct(observations);
		int lowBitCount = getLowBitCount(list);
		Observation pivot = getPivot(list, lowBitCount);
		if (lowBitCount == 0 || pivot == null)
		{
			return Double.POSITIVE_INFINITY;
		}
		
		double lowCandidates = Math.pow(2, lowBitCount - getLiftedBits(list, lowBitCount));
		return (1L << lowBitCount) + Math.max(1, lowCandidates) * getPivotStateCount(pivot, lowBitCount);
	}
	
	/** @return roughly how many structure seeds fit these structures */
	public static double estimateResultCount(List<Observation> observations)
	{
		List<Observation> list = distinct(observations);
		int lowBitCount = getLowBitCount(list);
		double bits = Math.min(getLiftedBits(list, lowBitCount), lowBitCount);
		for (Observation observation : list)
		{
			bits += observation.getBits() - 2 * getLiftableBits(observation, lowBitCount);
		}
		return Math.max(1, Math.pow(2, BITS - bits));
	}
	
	/** @return true if {@link #findStructureSeeds} can be tried with these structures */
	public static boolean isSolvable(List<Observation> observations)
	{ return estimateSteps(observations) <= MAX_STEPS && estimateResultCount(observations) <= MAX_RESULT_COUNT / 4.0; }
	
	/**
	 * @param threadCount how many threads may try the upper bits at the same time
	 * @return all structure seeds where these structures would be, empty if there are none or too many
	 */
	public static List<Long> findStructureSeeds(List<Observation> observations, int threadCount, BooleanSupplier isCancelled)
	{
		List<Observation> list = distinct(observations);
		for (Observation observation : list)
		{
			if (!observation.isPossible())
			{
				return Collections.emptyList();
			}
		}
		if (list.isEmpty() || estimateSteps(list) > MAX_STEPS)
		{
			return Collections.emptyList();
		}
		
		// the ones that say the most about the seed first, so most wrong seeds are thrown out after one check
		list.sort(Comparator.comparingDouble(Observation::getBits).reversed());
		Observation[] sorted = list.toArray(new Observation[0]);
		
		int lowBitCount = getLowBitCount(list);
		Observation pivot = getPivot(list, lowBitCount);
		List<Long> lowCandidates = findLowBits(sorted, lowBitCount);
		
		List<Long> results = Collections.synchronizedList(new ArrayList<>());
		AtomicBoolean stop = new AtomicBoolean(false);
		tryUpperBits(sorted, pivot, lowCandidates, lowBitCount, threadCount, results, stop, isCancelled);
		if (stop.get())
		{
			return Collections.emptyList();
		}
		
		ArrayList<Long> sortedResults = new ArrayList<>(results);
		Collections.sort(sortedResults);
		return sortedResults;
	}
	
	/** lowest bits of the seed that fit what the even ranges say about the lowest bits of the random state */
	private static List<Long> findLowBits(Observation[] observations, int lowBitCount)
	{
		long lowMask = (1L << lowBitCount) - 1;
		ArrayList<Long> candidates = new ArrayList<>();
		for (long low = 0; low <= lowMask; low++)
		{
			boolean matches = true;
			for (int i = 0; i < observations.length && matches; i++)
			{
				Observation observation = observations[i];
				int bitCount = getLiftableBits(observation, lowBitCount);
				if (bitCount <= 0)
				{
					continue;
				}
				
				int bitMask = (1 << bitCount) - 1;
				long state = getRegionState(low, observation.regionX, observation.regionZ, observation.placement.salt);
				state = (state * MULTIPLIER + INCREMENT) & lowMask;
				matches = ((state >>> NEXT_INT_SHIFT) & bitMask) == (observation.offsetX & bitMask);
				state = (state * MULTIPLIER + INCREMENT) & lowMask;
				matches = matches && ((state >>> NEXT_INT_SHIFT) & bitMask) == (observation.offsetZ & bitMask);
			}
			if (matches)
			{
				candidates.add(low);
			}
		}
		return candidates;
	}
	
	/** 
	 * Builds the random state after the pivot's first random number backwards: its lowest bits come from 
	 * the low candidate, the result of nextInt(range) only allows every (range / 2^knownBits)th value for the rest.
	 */
	private static void tryUpperBits(
			Observation[] observations, Observation pivot, List<Long> lowCandidates, int lowBitCount, int threadCount, 
			List<Long> results, AtomicBoolean stop, BooleanSupplier isCancelled)
	{
		long lowMask = (1L << lowBitCount) - 1;
		int knownBitCount = lowBitCount - NEXT_INT_SHIFT;
		int range = pivot.placement.range;
		int divisor = gcd(1 << knownBitCount, range);
		// state = (high << lowBitCount) | stateLow, next31 = (high << knownBitCount) | knownBits,
		// so next31 % range == offsetX  <=>  high % step == first
		long step = range / divisor;
		long inverseHighFactor = modInverse(((1L << knownBitCount) / divisor) % step, step);
		long highCount = 1L << (31 - knownBitCount);
		long regionValue = pivot.regionX * REGION_X_MULTIPLIER + pivot.regionZ * REGION_Z_MULTIPLIER + pivot.placement.salt;
		
		int count = Math.max(1, threadCount);
		Thread[] threads = new Thread[count];
		for (int t = 0; t < count; t++)
		{
			int threadIndex = t;
			Runnable runnable = () ->
			{
				long steps = 0;
				for (int lowIndex = threadIndex; lowIndex < lowCandidates.size() && !stop.get(); lowIndex += count)
				{
					long low = lowCandidates.get(lowIndex);
					long stateLow = ((((regionValue + low) ^ MULTIPLIER) * MULTIPLIER) + INCREMENT) & lowMask;
					long knownBits = stateLow >>> NEXT_INT_SHIFT;
					long difference = Math.floorMod(pivot.offsetX - knownBits, (long) range);
					if (difference % divisor != 0)
					{
						continue;
					}
					long first = ((difference / divisor) % step) * inverseHighFactor % step;
					
					for (long high = first; high < highCount && !stop.get(); high += step)
					{
						long state = (high << lowBitCount) | stateLow;
						long seed = (((((state - INCREMENT) * INVERSE_MULTIPLIER) & MASK) ^ MULTIPLIER) - regionValue) & MASK;
						boolean matches = true;
						for (int i = 0; i < observations.length && matches; i++)
						{
							matches = observations[i].matches(seed);
						}
						if (matches)
						{
							results.add(seed);
							if (results.size() > MAX_RESULT_COUNT)
							{
								stop.set(true);
							}
						}
						if ((++steps % STEPS_BETWEEN_CANCEL_CHECKS) == 0 && isCancelled.getAsBoolean())
						{
							stop.set(true);
						}
					}
				}
			};
			if (t == count - 1)
			{
				runnable.run();
			}
			else
			{
				threads[t] = new Thread(runnable, "DH-Seed Finder Helper");
				threads[t].setDaemon(true);
				threads[t].setPriority(Thread.MIN_PRIORITY);
				threads[t].start();
			}
		}
		for (Thread thread : threads)
		{
			if (thread != null)
			{
				try
				{
					thread.join();
				}
				catch (InterruptedException e)
				{
					stop.set(true);
					Thread.currentThread().interrupt();
				}
			}
		}
	}
	
	//endregion
	
	
	
	//=========//
	// helpers //
	//=========//
	//region
	
	/** the random state is only known up to this bit, more bits than needed only make trying the rest slower */
	private static int getLowBitCount(List<Observation> observations)
	{
		int maxLiftableBits = 0;
		for (Observation observation : observations)
		{
			maxLiftableBits = Math.max(maxLiftableBits, observation.placement.liftableBits);
		}
		return (maxLiftableBits == 0) ? 0 : NEXT_INT_SHIFT + maxLiftableBits;
	}
	
	private static int getLiftableBits(Observation observation, int lowBitCount)
	{ return Math.max(0, Math.min(observation.placement.liftableBits, lowBitCount - NEXT_INT_SHIFT)); }
	private static int getLiftedBits(List<Observation> observations, int lowBitCount)
	{
		int bits = 0;
		for (Observation observation : observations)
		{
			bits += 2 * getLiftableBits(observation, lowBitCount);
		}
		return bits;
	}
	
	/** the structure whose first random number allows the fewest random states, null if none can be used */
	private static Observation getPivot(List<Observation> observations, int lowBitCount)
	{
		Observation pivot = null;
		for (Observation observation : observations)
		{
			Placement placement = observation.placement;
			boolean isPowerOfTwo = (placement.range & (placement.range - 1)) == 0;
			if (placement.triangular || isPowerOfTwo || lowBitCount == 0)
			{
				continue;
			}
			if (pivot == null || getPivotStateCount(observation, lowBitCount) < getPivotStateCount(pivot, lowBitCount))
			{
				pivot = observation;
			}
		}
		return pivot;
	}
	private static double getPivotStateCount(Observation pivot, int lowBitCount)
	{
		int knownBitCount = lowBitCount - NEXT_INT_SHIFT;
		int step = pivot.placement.range / gcd(1 << knownBitCount, pivot.placement.range);
		return Math.pow(2, 31 - knownBitCount) / step;
	}
	
	private static int gcd(int a, int b) { return (b == 0) ? a : gcd(b, a % b); }
	/** @return x with (value * x) % modulus == 1, value and modulus have to be coprime */
	private static long modInverse(long value, long modulus)
	{
		if (modulus == 1)
		{
			return 0;
		}
		for (long x = 1; x < modulus; x++)
		{
			if ((value * x) % modulus == 1)
			{
				return x;
			}
		}
		throw new IllegalArgumentException("["+value+"] has no inverse modulo ["+modulus+"]");
	}
	
	private static List<Observation> distinct(List<Observation> observations)
	{
		ArrayList<Observation> list = new ArrayList<>();
		for (Observation observation : observations)
		{
			if (!list.contains(observation))
			{
				list.add(observation);
			}
		}
		return list;
	}
	
	/** WorldgenRandom.setLargeFeatureWithSalt */
	private static long getRegionState(long seed, int regionX, int regionZ, int salt)
	{
		long value = regionX * REGION_X_MULTIPLIER + regionZ * REGION_Z_MULTIPLIER + seed + salt;
		return (value ^ MULTIPLIER) & MASK;
	}
	
	/** java.util.Random.nextInt(bound) */
	private static int nextInt(long[] state, int bound)
	{
		if ((bound & (bound - 1)) == 0)
		{
			return (int) ((bound * (long) next31(state)) >> 31);
		}
		
		int bits;
		int value;
		do
		{
			bits = next31(state);
			value = bits % bound;
		}
		while (bits - value + (bound - 1) < 0);
		return value;
	}
	private static int next31(long[] state)
	{
		state[0] = (state[0] * MULTIPLIER + INCREMENT) & MASK;
		return (int) (state[0] >>> NEXT_INT_SHIFT);
	}
	
	//endregion
	
}
