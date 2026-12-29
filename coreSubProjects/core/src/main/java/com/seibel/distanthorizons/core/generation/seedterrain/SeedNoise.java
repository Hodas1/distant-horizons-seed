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

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.function.DoubleSupplier;
import java.util.function.IntUnaryOperator;
import java.util.function.Supplier;

/**
 * The parts of Minecraft's (1.18+) noise that decide the shape of the overworld, without needing any Minecraft code. <br><br>
 *
 * This isn't faster because the formulas are different, it gives the same values.
 * It's faster because the callers know how large a column is,
 * so octaves which are too small to be seen can be skipped,
 * and because whole rows are calculated at once instead of single points.
 */
public final class SeedNoise
{
	private SeedNoise() { }
	
	
	
	//========//
	// random //
	//========//
	//region
	
	/** Xoroshiro128++ seeded in the same way as Minecraft */
	public static final class Random
	{
		private long low;
		private long high;
		
		public Random(long low, long high)
		{
			this.low = low;
			this.high = high;
			if ((this.low | this.high) == 0L)
			{
				this.low = -7046029254386353131L;
				this.high = 7640891576956012809L;
			}
		}
		
		public static Random fromSeed(long seed)
		{
			long low = seed ^ 7640891576956012809L;
			long high = low + -7046029254386353131L;
			return new Random(mix(low), mix(high));
		}
		private static long mix(long value)
		{
			value = (value ^ (value >>> 30)) * -4658895280553007687L;
			value = (value ^ (value >>> 27)) * -7723592293110705685L;
			return value ^ (value >>> 31);
		}
		
		public long nextLong()
		{
			long low = this.low;
			long high = this.high;
			long result = Long.rotateLeft(low + high, 17) + low;
			high ^= low;
			this.low = Long.rotateLeft(low, 49) ^ high ^ (high << 21);
			this.high = Long.rotateLeft(high, 28);
			return result;
		}
		
		public double nextDouble() { return (this.nextLong() >>> 11) * 1.1102230246251565E-16; }
		
		public int nextInt(int bound)
		{
			long value = this.nextLong() & 0xFFFFFFFFL;
			long product = value * bound;
			long remainder = product & 0xFFFFFFFFL;
			if (remainder < bound)
			{
				int threshold = Integer.remainderUnsigned(~bound + 1, bound);
				while (remainder < threshold)
				{
					value = this.nextLong() & 0xFFFFFFFFL;
					product = value * bound;
					remainder = product & 0xFFFFFFFFL;
				}
			}
			return (int) (product >> 32);
		}
		
		public boolean nextBoolean() { return (this.nextLong() & 1L) != 0L; }
		
		public RandomFactory fork() { return new RandomFactory(this.nextLong(), this.nextLong()); }
	}
	
	public static final class RandomFactory
	{
		private final long low;
		private final long high;
		
		private RandomFactory(long low, long high)
		{
			this.low = low;
			this.high = high;
		}
		
		/** @param positionHash {@link SeedBedrockSolver#getPositionHash} */
		public Random at(long positionHash) { return new Random(positionHash ^ this.low, this.high); }
		
		public Random fromName(String name)
		{
			try
			{
				ByteBuffer hash = ByteBuffer.wrap(MessageDigest.getInstance("MD5").digest(name.getBytes(StandardCharsets.UTF_8)));
				return new Random(hash.getLong() ^ this.low, hash.getLong() ^ this.high);
			}
			catch (NoSuchAlgorithmException e)
			{
				throw new IllegalStateException(e);
			}
		}
	}
	
	//endregion
	
	
	
	//========//
	// perlin //
	//========//
	//region
	
	/** a single octave */
	public static final class Octave
	{
		private static final float[] GRADIENT_X = { 1, -1, 1, -1, 1, -1, 1, -1, 0, 0, 0, 0, 1, 0, -1, 0 };
		private static final float[] GRADIENT_Y = { 1, 1, -1, -1, 0, 0, 0, 0, 1, -1, 1, -1, 1, -1, 1, -1 };
		private static final float[] GRADIENT_Z = { 0, 0, 0, 0, 1, 1, -1, -1, 1, 1, -1, -1, 0, 1, 0, -1 };
		
		private final double offsetX;
		private final double offsetY;
		private final double offsetZ;
		/** twice as long as necessary so the index doesn't need to be wrapped as often */
		private final byte[] permutations = new byte[512];
		
		public Octave(Random random) { this(random::nextDouble, random::nextInt); }
		/** The Nether still uses the same random numbers as before Minecraft 1.18 */
		public Octave(java.util.Random legacyRandom) { this(legacyRandom::nextDouble, legacyRandom::nextInt); }
		/** @param nextInt returns a random number between 0 and the given number (exclusive) */
		private Octave(DoubleSupplier nextDouble, IntUnaryOperator nextInt)
		{
			this.offsetX = nextDouble.getAsDouble() * 256.0;
			this.offsetY = nextDouble.getAsDouble() * 256.0;
			this.offsetZ = nextDouble.getAsDouble() * 256.0;
			for (int i = 0; i < 256; i++)
			{
				this.permutations[i] = (byte) i;
			}
			for (int i = 0; i < 256; i++)
			{
				int swapIndex = i + nextInt.applyAsInt(256 - i);
				byte old = this.permutations[i];
				this.permutations[i] = this.permutations[swapIndex];
				this.permutations[swapIndex] = old;
			}
			System.arraycopy(this.permutations, 0, this.permutations, 256, 256);
		}
		
		private static double wrap(double value) { return value - Math.floor(value / 3.3554432E7 + 0.5) * 3.3554432E7; }
		
		private static float smooth(float value) { return value * value * value * (value * (value * 6.0f - 15.0f) + 10.0f); }
		
		private static float gradient(int hash, float x, float y, float z)
		{
			int index = hash & 15;
			return GRADIENT_X[index] * x + GRADIENT_Y[index] * y + GRADIENT_Z[index] * z;
		}
		
		public float get(double x, double y, double z) { return this.getSmeared(x, y, z, 0.0, 0.0); }
		
		/** The strange handling of Y is needed to get the same terrain as Minecraft. */
		public float getSmeared(double x, double y, double z, double yStep, double maxY)
		{
			double noiseX = wrap(x) + this.offsetX;
			double noiseY = wrap(y) + this.offsetY;
			double noiseZ = wrap(z) + this.offsetZ;
			double floorX = Math.floor(noiseX);
			double floorY = Math.floor(noiseY);
			double floorZ = Math.floor(noiseZ);
			float deltaX = (float) (noiseX - floorX);
			double deltaYExact = noiseY - floorY;
			float deltaY = (float) deltaYExact;
			float deltaZ = (float) (noiseZ - floorZ);
			
			float gradientY = deltaY;
			if (yStep != 0.0)
			{
				double limitedY = (maxY >= 0.0 && maxY < deltaYExact) ? maxY : deltaYExact;
				gradientY = (float) (deltaYExact - Math.floor(limitedY / yStep + 1.0E-7) * yStep);
			}
			
			byte[] permutations = this.permutations;
			int gridX = (int) (long) floorX & 255;
			int gridY = (int) (long) floorY & 255;
			int gridZ = (int) (long) floorZ & 255;
			int hashX0 = permutations[gridX] & 255;
			int hashX1 = permutations[gridX + 1] & 255;
			int hash00 = permutations[hashX0 + gridY] & 255;
			int hash01 = permutations[hashX0 + gridY + 1] & 255;
			int hash10 = permutations[hashX1 + gridY] & 255;
			int hash11 = permutations[hashX1 + gridY + 1] & 255;
			
			float v000 = gradient(permutations[hash00 + gridZ], deltaX, gradientY, deltaZ);
			float v100 = gradient(permutations[hash10 + gridZ], deltaX - 1, gradientY, deltaZ);
			float v010 = gradient(permutations[hash01 + gridZ], deltaX, gradientY - 1, deltaZ);
			float v110 = gradient(permutations[hash11 + gridZ], deltaX - 1, gradientY - 1, deltaZ);
			float v001 = gradient(permutations[hash00 + gridZ + 1], deltaX, gradientY, deltaZ - 1);
			float v101 = gradient(permutations[hash10 + gridZ + 1], deltaX - 1, gradientY, deltaZ - 1);
			float v011 = gradient(permutations[hash01 + gridZ + 1], deltaX, gradientY - 1, deltaZ - 1);
			float v111 = gradient(permutations[hash11 + gridZ + 1], deltaX - 1, gradientY - 1, deltaZ - 1);
			
			float smoothX = smooth(deltaX);
			float smoothY = smooth(deltaY);
			float smoothZ = smooth(deltaZ);
			float bottom0 = v000 + smoothX * (v100 - v000);
			float top0 = v010 + smoothX * (v110 - v010);
			float bottom1 = v001 + smoothX * (v101 - v001);
			float top1 = v011 + smoothX * (v111 - v011);
			float value0 = bottom0 + smoothY * (top0 - bottom0);
			float value1 = bottom1 + smoothY * (top1 - bottom1);
			return value0 + smoothZ * (value1 - value0);
		}
		
		/**
		 * Adds the values of a horizontal slice (y = 0) to a grid. <br><br>
		 *
		 * Inside a noise cell everything except for Z is constant for a whole row,
		 * so the 8 gradients can be reduced to two lines,
		 * which only have to be calculated again when the row enters the next cell.
		 *
		 * @param out indexed by [x * sizeZ + z]
		 */
		public void addSlice(float[] out, int sizeX, int sizeZ, double minX, double minZ, double step, float amplitude, Row row)
		{
			minX = wrap(minX);
			double noiseMinZ = wrap(minZ) + this.offsetZ;
			float floatStep = (float) step;
			for (int x = 0; x < sizeX; x++)
			{
				row.set(this, minX + x * step, 0.0, 0.0, 0.0);
				int z = 0;
				while (z < sizeZ)
				{
					double noiseZ = noiseMinZ + z * step;
					double floorZ = Math.floor(noiseZ);
					row.enterCell(this, (int) (long) floorZ);
					
					// this loop is simple enough for the JVM to calculate multiple columns at once
					int count = Math.max(1, Math.min(sizeZ - z, (int) Math.ceil((floorZ + 1.0 - noiseZ) / step)));
					addCell(out, x * sizeZ + z, count, (float) (noiseZ - floorZ), floatStep, row.base0, row.slope0, row.base1, row.slope1, amplitude);
					z += count;
				}
			}
		}
		private static void addCell(float[] out, int start, int count, float firstDelta, float step, float base0, float slope0, float base1, float slope1, float amplitude)
		{
			for (int i = 0; i < count; i++)
			{
				float deltaZ = firstDelta + i * step;
				float value0 = base0 + slope0 * deltaZ;
				float value1 = base1 + slope1 * (deltaZ - 1.0f);
				float smoothZ = deltaZ * deltaZ * deltaZ * (deltaZ * (deltaZ * 6.0f - 15.0f) + 10.0f);
				out[start + i] += amplitude * (value0 + smoothZ * (value1 - value0));
			}
		}
		
		/**
		 * Adds the values of some columns with the same X and Y.
		 *
		 * @param out the value of the column at columns[i] is added to out[i]
		 * @param columns has to be sorted
		 */
		public void addRow(float[] out, int[] columns, int count, double x, double y, double minZ, double step, double yStep, double maxY, float amplitude, Row row)
		{
			row.set(this, wrap(x), y, yStep, maxY);
			double noiseMinZ = wrap(minZ) + this.offsetZ;
			int lastCell = Integer.MIN_VALUE;
			for (int i = 0; i < count; i++)
			{
				double noiseZ = noiseMinZ + columns[i] * step;
				int cell = (int) noiseZ;
				if (cell > noiseZ)
				{
					cell--;
				}
				if (cell != lastCell)
				{
					row.enterCell(this, cell);
					lastCell = cell;
				}
				float deltaZ = (float) (noiseZ - cell);
				float value0 = row.base0 + row.slope0 * deltaZ;
				float value1 = row.base1 + row.slope1 * (deltaZ - 1.0f);
				out[i] += amplitude * (value0 + smooth(deltaZ) * (value1 - value0));
			}
		}
		
	}
	
	/** Everything about a row of columns that's the same for all of them. */
	public static final class Row
	{
		private int hash00, hash01, hash10, hash11;
		private float weight00, weight01, weight10, weight11;
		private float deltaX, gradientY;
		
		/** the two lines that a row is reduced to while it's inside a cell */
		private float base0, slope0, base1, slope1;
		private int lastCell;
		
		/** @param x has to be wrapped */
		private void set(Octave octave, double x, double y, double yStep, double maxY)
		{
			byte[] permutations = octave.permutations;
			double noiseX = x + octave.offsetX;
			double noiseY = Octave.wrap(y) + octave.offsetY;
			double floorX = Math.floor(noiseX);
			double floorY = Math.floor(noiseY);
			double deltaYExact = noiseY - floorY;
			this.deltaX = (float) (noiseX - floorX);
			this.gradientY = (float) deltaYExact;
			if (yStep != 0.0)
			{
				double limitedY = (maxY >= 0.0 && maxY < deltaYExact) ? maxY : deltaYExact;
				this.gradientY = (float) (deltaYExact - Math.floor(limitedY / yStep + 1.0E-7) * yStep);
			}
			
			int gridX = (int) (long) floorX & 255;
			int gridY = (int) (long) floorY & 255;
			int hashX0 = permutations[gridX] & 255;
			int hashX1 = permutations[gridX + 1] & 255;
			this.hash00 = permutations[hashX0 + gridY] & 255;
			this.hash01 = permutations[hashX0 + gridY + 1] & 255;
			this.hash10 = permutations[hashX1 + gridY] & 255;
			this.hash11 = permutations[hashX1 + gridY + 1] & 255;
			
			// weights of the 4 vertical edges of the cell
			float smoothX = Octave.smooth(this.deltaX);
			float smoothY = Octave.smooth((float) deltaYExact);
			this.weight00 = (1 - smoothX) * (1 - smoothY);
			this.weight01 = (1 - smoothX) * smoothY;
			this.weight10 = smoothX * (1 - smoothY);
			this.weight11 = smoothX * smoothY;
			this.lastCell = Integer.MIN_VALUE;
		}
		
		private void enterCell(Octave octave, int cell)
		{
			if (cell == this.lastCell + 1)
			{
				this.base0 = this.base1;
				this.slope0 = this.slope1;
			}
			else
			{
				this.calculateEdge(octave.permutations, cell & 255);
				this.base0 = this.base1;
				this.slope0 = this.slope1;
			}
			this.calculateEdge(octave.permutations, (cell & 255) + 1);
			this.lastCell = cell;
		}
		private void calculateEdge(byte[] permutations, int gridZ)
		{
			int g00 = permutations[this.hash00 + gridZ] & 15;
			int g01 = permutations[this.hash01 + gridZ] & 15;
			int g10 = permutations[this.hash10 + gridZ] & 15;
			int g11 = permutations[this.hash11 + gridZ] & 15;
			float x0 = this.deltaX;
			float x1 = x0 - 1.0f;
			float y0 = this.gradientY;
			float y1 = y0 - 1.0f;
			this.base1 = this.weight00 * (Octave.GRADIENT_X[g00] * x0 + Octave.GRADIENT_Y[g00] * y0)
				+ this.weight01 * (Octave.GRADIENT_X[g01] * x0 + Octave.GRADIENT_Y[g01] * y1)
				+ this.weight10 * (Octave.GRADIENT_X[g10] * x1 + Octave.GRADIENT_Y[g10] * y0)
				+ this.weight11 * (Octave.GRADIENT_X[g11] * x1 + Octave.GRADIENT_Y[g11] * y1);
			this.slope1 = this.weight00 * Octave.GRADIENT_Z[g00] + this.weight01 * Octave.GRADIENT_Z[g01]
				+ this.weight10 * Octave.GRADIENT_Z[g10] + this.weight11 * Octave.GRADIENT_Z[g11];
		}
	}
	
	//endregion
	
	
	
	//=================//
	// combined noises //
	//=================//
	//region
	
	/** Two stacks of octaves with a slightly different scale. */
	public static final class Normal
	{
		private static final double SECOND_SCALE = 1.0181268882175227;
		
		private final Octave[] octaves;
		private final double[] frequencies;
		private final float[] amplitudes;
		
		/** @param name for example "minecraft:erosion" */
		public Normal(RandomFactory worldRandom, String name, int firstOctave, double[] octaveAmplitudes)
		{
			Random random = worldRandom.fromName(name);
			int octaveCount = octaveAmplitudes.length;
			int usedCount = 0;
			int firstUsed = Integer.MAX_VALUE;
			int lastUsed = Integer.MIN_VALUE;
			for (int i = 0; i < octaveCount; i++)
			{
				if (octaveAmplitudes[i] != 0.0)
				{
					usedCount++;
					firstUsed = Math.min(firstUsed, i);
					lastUsed = Math.max(lastUsed, i);
				}
			}
			
			this.octaves = new Octave[usedCount * 2];
			this.frequencies = new double[usedCount * 2];
			this.amplitudes = new float[usedCount * 2];
			
			double valueFactor = (1.0 / 6.0) / (0.1 * (1.0 + 1.0 / (lastUsed - firstUsed + 1)));
			double highestAmplitude = Math.pow(2.0, octaveCount - 1) / (Math.pow(2.0, octaveCount) - 1.0);
			int index = 0;
			for (int stack = 0; stack < 2; stack++)
			{
				RandomFactory stackRandom = random.fork();
				for (int i = 0; i < octaveCount; i++)
				{
					if (octaveAmplitudes[i] != 0.0)
					{
						this.octaves[index] = new Octave(stackRandom.fromName("octave_" + (firstOctave + i)));
						this.frequencies[index] = Math.pow(2.0, firstOctave + i) * (stack == 0 ? 1.0 : SECOND_SCALE);
						this.amplitudes[index] = (float) (octaveAmplitudes[i] * highestAmplitude * Math.pow(0.5, i) * valueFactor);
						index++;
					}
				}
			}
		}
		
		public float get(double x, double y, double z)
		{
			float value = 0;
			for (int i = 0; i < this.octaves.length; i++)
			{
				double frequency = this.frequencies[i];
				value += this.amplitudes[i] * this.octaves[i].get(x * frequency, y * frequency, z * frequency);
			}
			return value;
		}
		
		/**
		 * Fills a grid with a horizontal slice (y = 0).
		 *
		 * @param scale noise units per block
		 * @param tolerance octaves that can't change the value by more than this are skipped
		 */
		public void fillSlice(float[] out, int sizeX, int sizeZ, double minBlockX, double minBlockZ, double blockStep, double scale, float tolerance, Row row)
		{
			java.util.Arrays.fill(out, 0, sizeX * sizeZ, 0.0f);
			for (int i = 0; i < this.octaves.length; i++)
			{
				if (this.amplitudes[i] < tolerance)
				{
					continue;
				}
				double frequency = this.frequencies[i] * scale;
				this.octaves[i].addSlice(out, sizeX, sizeZ, minBlockX * frequency, minBlockZ * frequency, blockStep * frequency, this.amplitudes[i], row);
			}
		}
	}
	
	/** Decides which biome the Nether has, can be the temperature or the vegetation. */
	public static final class NetherBiome
	{
		private static final int OCTAVES = 2;
		/** the first octave is this many times as large as one with a frequency of 1 */
		private static final int FIRST_OCTAVE = 7;
		private static final double SECOND_SCALE = 1.0181268882175227;
		private static final float FIRST_AMPLITUDE = (float) ((2.0 / 3.0) * (1.0 / 6.0) / (0.1 * 1.5));
		/** random numbers used by a single octave */
		private static final int NUMBERS_PER_OCTAVE = 262;
		
		/** the ones of the first stack, then the ones of the second one */
		private final Octave[] octaves = new Octave[OCTAVES * 2];
		
		/** @param offset 0 for the temperature, 1 for the vegetation */
		public NetherBiome(long seed, int offset)
		{
			java.util.Random random = new java.util.Random(seed + offset);
			for (int stack = 0; stack < 2; stack++)
			{
				// the smaller octaves aren't used but still need their random numbers
				for (int i = 0; i < (FIRST_OCTAVE + 1 - OCTAVES) * NUMBERS_PER_OCTAVE; i++)
				{
					random.nextInt();
				}
				for (int octave = OCTAVES - 1; octave >= 0; octave--)
				{
					this.octaves[stack * OCTAVES + octave] = new Octave(random);
				}
			}
		}
		
		/** All positions are in Minecraft's biome resolution, a quarter of a block position. */
		public void fillSlice(float[] out, int sizeX, int sizeZ, double minX, double minZ, double step, Row row)
		{
			java.util.Arrays.fill(out, 0, sizeX * sizeZ, 0.0f);
			for (int i = 0; i < this.octaves.length; i++)
			{
				int octave = i % OCTAVES;
				double frequency = Math.pow(2.0, octave - FIRST_OCTAVE) * (i < OCTAVES ? 1.0 : SECOND_SCALE);
				this.octaves[i].addSlice(out, sizeX, sizeZ, minX * frequency, minZ * frequency, step * frequency, FIRST_AMPLITUDE / (1 << octave), row);
			}
		}
	}
	
	/** The 3D noise that makes the difference between smooth hills and natural looking terrain, all of the Nether is made of it. */
	public static final class Blended
	{
		private static final double SCALE = 684.412;
		private static final double SCALE_XZ = SCALE * 0.25;
		private static final double MAIN_FACTOR_XZ = 80.0;
		
		private static final int LIMIT_OCTAVES = 16;
		private static final int MAIN_OCTAVES = 8;
		
		/** ordered from the smallest to the largest */
		private final Octave[] min;
		private final Octave[] max;
		private final Octave[] main;
		
		private final double scaleY;
		private final double mainFactorY;
		private final double smear;
		
		/** the Overworld's noise */
		public Blended(RandomFactory worldRandom) { this(createOctaves(worldRandom.fromName("minecraft:terrain")), 0.125, 160.0); }
		private static Supplier<Octave> createOctaves(Random random) { return () -> new Octave(random); }
		
		private Blended(Supplier<Octave> nextOctave, double scaleY, double mainFactorY)
		{
			this.min = create(nextOctave, LIMIT_OCTAVES);
			this.max = create(nextOctave, LIMIT_OCTAVES);
			this.main = create(nextOctave, MAIN_OCTAVES);
			this.scaleY = SCALE * scaleY;
			this.mainFactorY = mainFactorY;
			this.smear = this.scaleY * 8.0;
		}
		public static Blended createForNether(long seed)
		{
			java.util.Random random = new java.util.Random(seed);
			return new Blended(() -> new Octave(random), 0.375, 60.0);
		}
		private static Octave[] create(Supplier<Octave> nextOctave, int count)
		{
			Octave[] octaves = new Octave[count];
			for (int i = 0; i < count; i++)
			{
				octaves[i] = nextOctave.get();
			}
			return octaves;
		}
		
		/** Everything needed by {@link Blended#fillRow}, can be re-used. */
		public static final class RowBuffer
		{
			public final Row row = new Row();
			private final float[] main;
			private final float[] sum;
			private final int[] columns;
			private final int[] indices;
			
			public RowBuffer(int size)
			{
				this.main = new float[size];
				this.sum = new float[size];
				this.columns = new int[size];
				this.indices = new int[size];
			}
		}
		
		/**
		 * The same as {@link Blended#get} for some columns with the same X and Y.
		 *
		 * @param out out[i] is set to the value of the column at columns[i]
		 * @param columns has to be sorted
		 */
		public void fillRow(float[] out, int[] columns, int count, int blockX, int blockY, int minBlockZ, int step, int firstLimitOctave, int firstMainOctave, RowBuffer buffer)
		{
			double x = blockX * SCALE_XZ;
			double y = blockY * this.scaleY;
			double z = minBlockZ * SCALE_XZ;
			double stepZ = step * SCALE_XZ;
			
			float[] main = buffer.main;
			java.util.Arrays.fill(main, 0, count, 0.0f);
			for (int octave = MAIN_OCTAVES - 1; octave >= firstMainOctave; octave--)
			{
				float strength = 1 << octave;
				double frequencyXZ = 1.0 / strength / MAIN_FACTOR_XZ;
				double frequencyY = 1.0 / strength / this.mainFactorY;
				this.main[octave].addRow(main, columns, count, x * frequencyXZ, y * frequencyY, z * frequencyXZ, stepZ * frequencyXZ, this.smear * frequencyY, y * frequencyY, strength / 10.0f, buffer.row);
			}
			
			java.util.Arrays.fill(out, 0, count, 0.0f);
			for (int side = 0; side < 2; side++)
			{
				// most columns only need one of the two noises
				Octave[] octaves = (side == 0) ? this.min : this.max;
				int usedCount = 0;
				for (int i = 0; i < count; i++)
				{
					if (side == 0 ? main[i] < 1.0f : main[i] > -1.0f)
					{
						buffer.columns[usedCount] = columns[i];
						buffer.indices[usedCount] = i;
						usedCount++;
					}
				}
				if (usedCount == 0)
				{
					continue;
				}
				
				float[] sum = buffer.sum;
				java.util.Arrays.fill(sum, 0, usedCount, 0.0f);
				for (int octave = firstLimitOctave; octave < LIMIT_OCTAVES; octave++)
				{
					float strength = 1 << octave;
					double frequency = 1.0 / strength;
					octaves[octave].addRow(sum, buffer.columns, usedCount, x * frequency, y * frequency, z * frequency, stepZ * frequency, this.smear * frequency, y * frequency, strength / 65536.0f, buffer.row);
				}
				for (int i = 0; i < usedCount; i++)
				{
					int index = buffer.indices[i];
					float blend = Math.max(0.0f, Math.min(1.0f, (main[index] + 1.0f) / 2.0f));
					out[index] += sum[i] * (side == 0 ? 1.0f - blend : blend);
				}
			}
		}
		
		/**
		 * @param firstLimitOctave octaves below this are too small to be visible, 0 for the exact value.
		 *                         Octave 15 is about 190 blocks wide, each one below it is half as wide and half as strong.
		 * @param firstMainOctave the same for the noise which blends the other two together
		 */
		public float get(int blockX, int blockY, int blockZ, int firstLimitOctave, int firstMainOctave)
		{
			double x = blockX * SCALE_XZ;
			double y = blockY * this.scaleY;
			double z = blockZ * SCALE_XZ;
			
			// the largest octaves decide in most cases
			// which means the smaller ones aren't needed
			double mainX = x / MAIN_FACTOR_XZ;
			double mainY = y / this.mainFactorY;
			double mainZ = z / MAIN_FACTOR_XZ;
			double mainSmear = this.smear / this.mainFactorY;
			float mainSum = 0;
			for (int octave = MAIN_OCTAVES - 1; octave >= firstMainOctave; octave--)
			{
				float strength = 1 << octave;
				double frequency = 1.0 / strength;
				mainSum += strength * this.main[octave].getSmeared(mainX * frequency, mainY * frequency, mainZ * frequency, mainSmear * frequency, mainY * frequency);
				// the remaining octaves are together as strong as this one
				if (Math.abs(mainSum) > 10.0f + strength)
				{
					break;
				}
			}
			float blend = (mainSum / 10.0f + 1.0f) / 2.0f;
			
			float minSum = 0;
			float maxSum = 0;
			for (int octave = firstLimitOctave; octave < LIMIT_OCTAVES; octave++)
			{
				float strength = 1 << octave;
				double frequency = 1.0 / strength;
				if (blend < 1.0f)
				{
					minSum += strength * this.min[octave].getSmeared(x * frequency, y * frequency, z * frequency, this.smear * frequency, y * frequency);
				}
				if (blend > 0.0f)
				{
					maxSum += strength * this.max[octave].getSmeared(x * frequency, y * frequency, z * frequency, this.smear * frequency, y * frequency);
				}
			}
			minSum /= 512.0f;
			maxSum /= 512.0f;
			
			float value = (blend <= 0.0f) ? minSum : (blend >= 1.0f) ? maxSum : minSum + blend * (maxSum - minSum);
			return value / 128.0f;
		}
	}
	
	//endregion
	
}
