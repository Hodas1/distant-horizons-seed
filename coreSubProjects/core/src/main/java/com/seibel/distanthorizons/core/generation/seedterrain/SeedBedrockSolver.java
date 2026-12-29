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
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.OptionalLong;
import java.util.function.BooleanSupplier;
import java.util.function.LongPredicate;

/**
 * Calculates the seed of a world from the pattern of its bedrock. <br><br>
 *
 * Minecraft decides for each block on its own if it's bedrock, with a random number that only depends on
 * the block's position and a secret number that comes from the seed. In the Nether that's the old random
 * generator of Java, which only has 48 bits: <br>
 * <code> random = ((positionHash ^ secret) * MULTIPLIER + INCREMENT) mod 2^48 </code>, and there is bedrock if
 * it's in the lowest (or for the roof in the highest) 20%. <br><br>
 *
 * Trying all 2^48 secrets would take hours. But if the hashes of two bedrock blocks end with the same bits,
 * those bits cancel each other out in the difference of both random numbers. That difference has to be below 20% too,
 * so each pair says something about the upper bits of the secret alone. With the blocks of a few hundred
 * chunks there are enough of those pairs to find the secret bit by bit, which takes less than a second. <br><br>
 *
 * The secret gives the lower 48 bits of the seed. The upper 16 bits don't change anything about the Nether's bedrock,
 * they are found by comparing all 65,536 possibilities with the Overworld. The Overworld alone isn't enough,
 * its random generator has 128 bits.
 */
public final class SeedBedrockSolver
{
	/** in these layers bedrock is rare, so each of its blocks says the most about the seed */
	public static final int OVERWORLD_Y = -60;
	public static final int NETHER_FLOOR_Y = 4;
	public static final int NETHER_ROOF_Y = 123;
	/** how much of these layers is bedrock */
	public static final double BEDROCK_SHARE = 0.2;
	
	private static final String FLOOR_NAME = "minecraft:bedrock_floor";
	private static final String ROOF_NAME = "minecraft:bedrock_roof";
	
	/** java.util.Random */
	private static final long MULTIPLIER = 0x5DEECE66DL;
	private static final long INVERSE_MULTIPLIER = 0xDFE05BCB1365L;
	private static final long INCREMENT = 0xBL;
	private static final int BITS = 48;
	private static final long MASK = (1L << BITS) - 1;
	
	/** Minecraft compares the upper 24 bits as a float */
	private static final int FLOAT_BITS = 24;
	private static final long FLOOR_END = 3_355_444L;
	private static final long ROOF_START = 13_421_773L;
	private static final long BEDROCK_RANGE = FLOOR_END << (BITS - FLOAT_BITS);
	
	private static final int MAX_PAIRS_PER_BIT = 48;
	/** share of wrong secrets that pass the test of a single pair */
	private static final double WRONG_PAIR_SHARE = 2 * BEDROCK_SHARE;
	/** about ten seconds */
	private static final double MAX_STEPS = 4.0E9;
	private static final int STEPS_BETWEEN_CANCEL_CHECKS = 1 << 20;
	
	/** 
	 * Below 100% since bedrock may have been placed by an admin. <br>
	 * A wrong secret only gets 20%.
	 */
	private static final double MIN_MATCH_SHARE = 0.95;
	private static final double MIN_OVERWORLD_MATCH_SHARE = 0.99;
	/** how much worse all other seeds have to be */
	private static final int MIN_MORE_DIFFERENCES = 3;
	/** the bedrock of about 8 chunks */
	public static final int MIN_OVERWORLD_COUNT = 400;
	private static final int MIN_NETHER_COUNT = 40;
	private static final long UPPER_BITS_COUNT = 1L << (Long.SIZE - BITS);
	private static final int MAX_CHECK_COUNT = 2_000;
	
	
	
	private SeedBedrockSolver() { }
	
	
	
	//===========//
	// positions //
	//===========//
	//region
	
	/** the same as Minecraft's Mth.getSeed() */
	public static long getPositionHash(int x, int y, int z)
	{
		long hash = (long) (x * 3129871) ^ ((long) z * 116129781L) ^ (long) y;
		hash = hash * hash * 42317861L + hash * 11L;
		return hash >> 16;
	}
	
	//endregion
	
	
	
	//========//
	// nether //
	//========//
	//region
	
	/**
	 * @param floorHashes {@link SeedBedrockSolver#getPositionHash} of the bedrock at {@link SeedBedrockSolver#NETHER_FLOOR_Y}
	 * @param roofHashes the same at {@link SeedBedrockSolver#NETHER_ROOF_Y}
	 * @return false if {@link SeedBedrockSolver#findStructureSeeds} would be too slow, it's faster with more bedrock
	 */
	public static boolean hasEnoughNetherBedrock(long[] floorHashes, long[] roofHashes)
	{
		return new PairTable(getLarger(floorHashes, roofHashes)).estimateSteps() < MAX_STEPS
			&& Math.min(floorHashes.length, roofHashes.length) >= MIN_NETHER_COUNT;
	}
	
	/**
	 * Slow, shouldn't be called on the render thread.
	 *
	 * @return the lower 48 bits of all seeds that have the same bedrock in the Nether, there can be a few of them. <br>
	 *         Empty if the bedrock wasn't generated by Minecraft.
	 */
	public static List<Long> findStructureSeeds(long[] floorHashes, long[] roofHashes, BooleanSupplier isCancelled)
	{
		long[] hashes = getLarger(floorHashes, roofHashes);
		boolean isRoof = (hashes == roofHashes);
		
		PairTable pairs = new PairTable(hashes);
		if (pairs.estimateSteps() >= MAX_STEPS)
		{
			return Collections.emptyList();
		}
		
		ArrayList<Long> structureSeeds = new ArrayList<>();
		pairs.search(isCancelled, (secret) ->
		{
			if (!matchesNetherLayer(secret, hashes, isRoof))
			{
				return false;
			}
			
			// Different seeds can create the same random number, which one is the right one can't be known here.
			for (long factorySeed : reverseNextLong(secret))
			{
				for (long seed : reverseNextLong((factorySeed ^ getNameHash(isRoof)) & MASK))
				{
					if (matchesNether(seed, floorHashes, roofHashes))
					{
						structureSeeds.add(seed);
					}
				}
			}
			return !structureSeeds.isEmpty();
		});
		return structureSeeds;
	}
	private static long[] getLarger(long[] floorHashes, long[] roofHashes) { return (roofHashes.length > floorHashes.length) ? roofHashes : floorHashes; }
	
	/** The upper 16 bits of the seed don't matter here. */
	public static boolean matchesNether(long seed, long[] floorHashes, long[] roofHashes)
	{
		return matchesNetherLayer(getNetherSecret(seed, false), floorHashes, false)
			&& matchesNetherLayer(getNetherSecret(seed, true), roofHashes, true);
	}
	private static boolean matchesNetherLayer(long secret, long[] hashes, boolean isRoof)
	{
		int step = Math.max(hashes.length / MAX_CHECK_COUNT, 1);
		int count = 0;
		int matchCount = 0;
		for (int i = 0; i < hashes.length; i += step)
		{
			long state = ((hashes[i] ^ secret ^ MULTIPLIER) * MULTIPLIER + INCREMENT) & MASK;
			long value = state >>> (BITS - FLOAT_BITS);
			count++;
			if (isRoof ? value >= ROOF_START : value < FLOOR_END)
			{
				matchCount++;
			}
			else if (count - matchCount > 8 && matchCount < count / 2)
			{
				return false;
			}
		}
		return count > 0 && matchCount >= count * MIN_MATCH_SHARE;
	}
	
	/** the same steps as Minecraft: seed -> random of the dimension -> random of the layer */
	private static long getNetherSecret(long seed, boolean isRoof)
	{
		long factorySeed = nextLong(seed);
		return nextLong(factorySeed ^ getNameHash(isRoof)) & MASK;
	}
	private static long getNameHash(boolean isRoof) { return (isRoof ? ROOF_NAME : FLOOR_NAME).hashCode(); }
	
	//endregion
	
	
	
	//===========//
	// overworld //
	//===========//
	//region
	
	/**
	 * Some of the 65,536 possible seeds have almost the same bedrock in the Overworld, up to 99% of it can be in the same place.
	 * So all of them have to be compared, the best one is only used if it's clearly better than the others. 
	 *
	 * @param structureSeeds the result of {@link SeedBedrockSolver#findStructureSeeds}
	 * @param overworldHashes {@link SeedBedrockSolver#getPositionHash} of the bedrock at {@link SeedBedrockSolver#OVERWORLD_Y}
	 * @return empty if there isn't enough bedrock or if it's from a different world
	 */
	public static OptionalLong findSeed(List<Long> structureSeeds, long[] overworldHashes)
	{
		if (overworldHashes.length < MIN_OVERWORLD_COUNT)
		{
			return OptionalLong.empty();
		}
		
		long bestSeed = 0L;
		int fewestDifferences = Integer.MAX_VALUE;
		int secondFewestDifferences = Integer.MAX_VALUE;
		int maxDifferences = getMaxOverworldDifferences(overworldHashes);
		for (long structureSeed : structureSeeds)
		{
			for (long upperBits = 0; upperBits < UPPER_BITS_COUNT; upperBits++)
			{
				long seed = (upperBits << BITS) | (structureSeed & MASK);
				int differences = countOverworldDifferences(seed, overworldHashes, Math.min(secondFewestDifferences, maxDifferences + MIN_MORE_DIFFERENCES));
				if (differences < fewestDifferences)
				{
					secondFewestDifferences = fewestDifferences;
					fewestDifferences = differences;
					bestSeed = seed;
				}
				else if (differences < secondFewestDifferences)
				{
					secondFewestDifferences = differences;
				}
			}
		}
		return (fewestDifferences <= maxDifferences && secondFewestDifferences - fewestDifferences >= MIN_MORE_DIFFERENCES)
			? OptionalLong.of(bestSeed)
			: OptionalLong.empty();
	}
	/** For anything else that can tell which of the 65,536 seeds with the same lower 48 bits is the right one. */
	public static OptionalLong findSeed(List<Long> structureSeeds, LongPredicate isSeed)
	{
		for (long structureSeed : structureSeeds)
		{
			for (long upperBits = 0; upperBits < UPPER_BITS_COUNT; upperBits++)
			{
				long seed = (upperBits << BITS) | (structureSeed & MASK);
				if (isSeed.test(seed))
				{
					return OptionalLong.of(seed);
				}
			}
		}
		return OptionalLong.empty();
	}
	
	/** Only for seeds the player knows, a random seed passes this about once in 100,000 tries. */
	public static boolean matchesOverworld(long seed, long[] overworldHashes)
	{
		int maxDifferences = getMaxOverworldDifferences(overworldHashes);
		return overworldHashes.length >= MIN_OVERWORLD_COUNT
			&& countOverworldDifferences(seed, overworldHashes, maxDifferences + 1) <= maxDifferences;
	}
	
	private static int getMaxOverworldDifferences(long[] overworldHashes)
	{ return (int) (Math.min(overworldHashes.length, MAX_CHECK_COUNT) * (1.0 - MIN_OVERWORLD_MATCH_SHARE)); }
	/** @return how many blocks shouldn't be bedrock, stops counting at the given limit */
	private static int countOverworldDifferences(long seed, long[] overworldHashes, int limit)
	{
		SeedNoise.RandomFactory factory = SeedNoise.Random.fromSeed(seed).fork().fromName(FLOOR_NAME).fork();
		int count = Math.min(overworldHashes.length, MAX_CHECK_COUNT);
		int differences = 0;
		for (int i = 0; i < count && differences < limit; i++)
		{
			// evenly spread out, blocks that are close to each other say less
			long hash = overworldHashes[(int) ((long) i * overworldHashes.length / count)];
			if (factory.at(hash).nextLong() >>> (Long.SIZE - FLOAT_BITS) >= FLOOR_END)
			{
				differences++;
			}
		}
		return differences;
	}
	
	//endregion
	
	
	
	//========//
	// random //
	//========//
	//region
	
	/** the first nextLong() of a java.util.Random with the given seed */
	private static long nextLong(long seed)
	{
		long state = (((seed ^ MULTIPLIER) & MASK) * MULTIPLIER + INCREMENT) & MASK;
		long upper = (int) (state >>> 16);
		state = (state * MULTIPLIER + INCREMENT) & MASK;
		long lower = (int) (state >>> 16);
		return (upper << 32) + lower;
	}
	
	/** @return the lower 48 bits of all seeds with a {@link SeedBedrockSolver#nextLong} that has the given lower 48 bits, one on average */
	private static List<Long> reverseNextLong(long lowerBits)
	{
		ArrayList<Long> seeds = new ArrayList<>(2);
		int lower = (int) lowerBits;
		long upperEnd = ((lowerBits - lower) >>> 32) & 0xFFFFL;
		for (long unknownBits = 0; unknownBits < (1L << 16); unknownBits++)
		{
			long state = ((lower & 0xFFFFFFFFL) << 16) | unknownBits;
			state = ((state - INCREMENT) * INVERSE_MULTIPLIER) & MASK;
			if (((state >>> 16) & 0xFFFFL) == upperEnd)
			{
				state = ((state - INCREMENT) * INVERSE_MULTIPLIER) & MASK;
				seeds.add(state ^ MULTIPLIER);
			}
		}
		return seeds;
	}
	
	//endregion
	
	
	
	//================//
	// helper classes //
	//================//
	//region
	
	/** 
	 * Pairs of positions, sorted by the lowest bit in which their hashes are different. <br>
	 * Pairs that share many of the lower bits are rare, but those are needed to know the upper bits first.
	 */
	private static final class PairTable
	{
		/** the bits that are different, by the index of the lowest one */
		private final long[][] differentBits = new long[BITS][];
		/** the value of those bits in the first one of both hashes */
		private final long[][] firstValues = new long[BITS][];
		private final int[] counts = new int[BITS];
		
		private BooleanSupplier isCancelled;
		private LongPredicate isSecret;
		private int stepsUntilCancelCheck = STEPS_BETWEEN_CANCEL_CHECKS;
		private boolean cancelled = false;
		
		
		
		PairTable(long[] hashes)
		{
			for (int bit = 0; bit < BITS; bit++)
			{
				this.differentBits[bit] = new long[MAX_PAIRS_PER_BIT];
				this.firstValues[bit] = new long[MAX_PAIRS_PER_BIT];
			}
			
			// hashes with the same lower bits are next to each other if the order of the bits is reversed
			long[] reversedHashes = new long[hashes.length];
			for (int i = 0; i < hashes.length; i++)
			{
				reversedHashes[i] = Long.reverse(hashes[i] & MASK) >>> (Long.SIZE - BITS);
			}
			Arrays.sort(reversedHashes);
			this.addPairs(reversedHashes, 0, reversedHashes.length, 0);
		}
		/** @param bit all lower bits are the same between start and end */
		private void addPairs(long[] reversedHashes, int start, int end, int bit)
		{
			if (end - start < 2 || bit >= BITS)
			{
				return;
			}
			
			// every pair with one hash from each side has its first difference at this bit
			long reversedBit = 1L << (BITS - 1 - bit);
			int middle = start;
			for (int low = start, high = end; low < high; )
			{
				middle = (low + high) >>> 1;
				if ((reversedHashes[middle] & reversedBit) == 0L)
				{
					low = ++middle;
				}
				else
				{
					high = middle;
				}
			}
			
			int pairCount = Math.min(middle - start, end - middle);
			for (int i = 0; i < pairCount && this.counts[bit] < MAX_PAIRS_PER_BIT; i++)
			{
				long first = Long.reverse(reversedHashes[start + i]) >>> (Long.SIZE - BITS);
				long second = Long.reverse(reversedHashes[middle + i]) >>> (Long.SIZE - BITS);
				int index = this.counts[bit]++;
				this.differentBits[bit][index] = first ^ second;
				this.firstValues[bit][index] = first & (first ^ second);
			}
			
			this.addPairs(reversedHashes, start, middle, bit + 1);
			this.addPairs(reversedHashes, middle, end, bit + 1);
		}
		
		
		
		double estimateSteps()
		{
			double stepCount = 0.0;
			double openCount = 1.0;
			for (int bit = BITS - 3; bit >= 0; bit--)
			{
				openCount *= 2.0;
				stepCount += openCount;
				openCount = Math.max(openCount * Math.pow(WRONG_PAIR_SHARE, this.counts[bit]), 1.0);
			}
			return stepCount;
		}
		
		boolean search(BooleanSupplier isCancelled, LongPredicate isSecret)
		{
			this.isCancelled = isCancelled;
			this.isSecret = isSecret;
			// The highest bit has no effect on the difference of two random numbers, and inverting all others only changes its sign. 
			// So the second-highest bit doesn't need to be tried here.
			return this.search(0L, BITS - 3);
		}
		/** @param upperBits everything above the given bit is already known */
		private boolean search(long upperBits, int bit)
		{
			if (bit < 0)
			{
				return this.testSecret(upperBits)
					|| this.testSecret(~upperBits & MASK);
			}
			
			if (--this.stepsUntilCancelCheck <= 0)
			{
				this.stepsUntilCancelCheck = STEPS_BETWEEN_CANCEL_CHECKS;
				this.cancelled = this.cancelled || this.isCancelled.getAsBoolean();
			}
			if (this.cancelled)
			{
				return false;
			}
			
			return (this.isPossible(upperBits, bit) && this.search(upperBits, bit - 1))
				|| (this.isPossible(upperBits | (1L << bit), bit) && this.search(upperBits | (1L << bit), bit - 1));
		}
		private boolean isPossible(long secret, int bit)
		{
			long[] differentBits = this.differentBits[bit];
			long[] firstValues = this.firstValues[bit];
			int count = this.counts[bit];
			for (int i = 0; i < count; i++)
			{
				long different = differentBits[i];
				// (secret ^ first) - (secret ^ second)
				long difference = (((secret & different) ^ firstValues[i]) << 1) - different;
				if (((difference * MULTIPLIER + BEDROCK_RANGE - 1) & MASK) >= 2 * BEDROCK_RANGE - 1)
				{
					return false;
				}
			}
			return true;
		}
		private boolean testSecret(long scrambledSecret)
		{
			// java.util.Random scrambles its seed first
			long secret = scrambledSecret ^ MULTIPLIER;
			return this.isSecret.test(secret)
				|| this.isSecret.test(secret ^ (1L << (BITS - 1)));
		}
	}
	
	//endregion
	
}
