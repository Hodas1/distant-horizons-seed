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

package com.seibel.distanthorizons.core.render.QuadTree;

import org.jetbrains.annotations.Nullable;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.function.Consumer;

/**
 * Keeps the sections that were only needed while zoomed in for a short time. <br>
 * Most players zoom in on the same place more than once,
 * without this everything would have to be created and uploaded again each time.
 */
public final class RecentSectionCache<T>
{
	public static final class Entry<T>
	{
		public final T value;
		/** see {@link LodRenderSection#coverage} */
		public final long coverage;
		private final long byteCount;
		private final long addedMs;
		
		private Entry(T value, long coverage, long byteCount, long addedMs)
		{
			this.value = value;
			this.coverage = coverage;
			this.byteCount = byteCount;
			this.addedMs = addedMs;
		}
	}
	
	/** the oldest ones are at the start */
	private final LinkedHashMap<Long, Entry<T>> entryByPos = new LinkedHashMap<>();
	private final long maxByteCount;
	private final long maxAgeMs;
	/** called for everything that isn't needed anymore */
	private final Consumer<T> closer;
	private long byteCount = 0L;
	
	
	
	public RecentSectionCache(long maxByteCount, long maxAgeMs, Consumer<T> closer)
	{
		this.maxByteCount = maxByteCount;
		this.maxAgeMs = maxAgeMs;
		this.closer = closer;
	}
	
	/** @param coverage see {@link LodRenderSection#coverage} */
	public synchronized void add(long pos, T value, long coverage, long byteCount, long nowMs)
	{
		this.remove(pos);
		this.entryByPos.put(pos, new Entry<>(value, coverage, byteCount, nowMs));
		this.byteCount += byteCount;
		this.removeOld(nowMs);
	}
	
	/** The caller has to close the returned value. */
	@Nullable
	public synchronized Entry<T> take(long pos)
	{
		Entry<T> entry = this.entryByPos.remove(pos);
		if (entry != null)
		{
			this.byteCount -= entry.byteCount;
		}
		return entry;
	}
	
	public synchronized boolean contains(long pos) { return this.entryByPos.containsKey(pos); }
	
	/** should be called if the section changed */
	public synchronized void remove(long pos)
	{
		Entry<T> entry = this.entryByPos.remove(pos);
		if (entry != null)
		{
			this.byteCount -= entry.byteCount;
			this.closer.accept(entry.value);
		}
	}
	
	public synchronized void removeOld(long nowMs)
	{
		Iterator<Entry<T>> iterator = this.entryByPos.values().iterator();
		while (iterator.hasNext())
		{
			Entry<T> entry = iterator.next();
			if (this.byteCount <= this.maxByteCount
				&& nowMs - entry.addedMs <= this.maxAgeMs)
			{
				break;
			}
			iterator.remove();
			this.byteCount -= entry.byteCount;
			this.closer.accept(entry.value);
		}
	}
	
	public synchronized void clear()
	{
		for (Entry<T> entry : this.entryByPos.values())
		{
			this.closer.accept(entry.value);
		}
		this.entryByPos.clear();
		this.byteCount = 0L;
	}
	
	public synchronized int size() { return this.entryByPos.size(); }
	
}
