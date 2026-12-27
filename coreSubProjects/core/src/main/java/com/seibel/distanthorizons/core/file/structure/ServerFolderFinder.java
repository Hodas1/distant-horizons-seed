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

package com.seibel.distanthorizons.core.file.structure;

import com.seibel.distanthorizons.core.logging.DhLogger;
import com.seibel.distanthorizons.core.logging.DhLoggerBuilder;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Locale;

/**
 * Save folders are named after the server's name in the server list,
 * so without this everything would be lost after changing that name. <br>
 * Each level's folder contains the address of its server.
 */
public final class ServerFolderFinder
{
	private static final DhLogger LOGGER = new DhLoggerBuilder().build();
	
	public static final String ADDRESS_FILE_NAME = "server-address.txt";
	private static final String DEFAULT_PORT = ":25565";
	
	private ServerFolderFinder() { }
	
	
	
	/**
	 * @param rootFolder has one folder per server, those have one folder per level
	 * @param defaultFolder is always used if it already contains data
	 * @param address if empty the default folder is used
	 */
	public static File find(File rootFolder, File defaultFolder, String address)
	{
		address = cleanAddress(address);
		if (address.isEmpty() || hasData(defaultFolder))
		{
			return defaultFolder;
		}
		
		File newestFolder = null;
		long newestTime = Long.MIN_VALUE;
		File[] serverFolders = rootFolder.listFiles(File::isDirectory);
		if (serverFolders != null)
		{
			for (File serverFolder : serverFolders)
			{
				// the level's name contains a hash of the seed on most versions,
				// so other worlds on the same server aren't used
				File levelFolder = new File(serverFolder, defaultFolder.getName());
				long time = new File(levelFolder, ISaveStructure.DATABASE_NAME).lastModified();
				if (hasData(levelFolder)
					&& address.equals(readAddress(levelFolder))
					&& time > newestTime)
				{
					newestFolder = levelFolder;
					newestTime = time;
				}
			}
		}
		if (newestFolder == null)
		{
			return defaultFolder;
		}
		LOGGER.info("The server was renamed, continuing to use its old save folder ["+newestFolder+"].");
		return newestFolder;
	}
	private static boolean hasData(File levelFolder) { return new File(levelFolder, ISaveStructure.DATABASE_NAME).isFile(); }
	
	/** Does nothing if the address isn't known */
	public static void saveAddress(File levelFolder, String address)
	{
		address = cleanAddress(address);
		if (address.isEmpty() || address.equals(readAddress(levelFolder)))
		{
			return;
		}
		try
		{
			Files.write(new File(levelFolder, ADDRESS_FILE_NAME).toPath(), address.getBytes(StandardCharsets.UTF_8));
		}
		catch (IOException e)
		{
			LOGGER.warn("Unable to save the server's address in ["+levelFolder+"], error: ["+e.getMessage()+"].");
		}
	}
	@Nullable
	private static String readAddress(File levelFolder)
	{
		File file = new File(levelFolder, ADDRESS_FILE_NAME);
		if (!file.isFile())
		{
			return null;
		}
		try
		{
			return cleanAddress(new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
		}
		catch (IOException e)
		{
			return null;
		}
	}
	
	private static String cleanAddress(String address)
	{
		address = address.trim().toLowerCase(Locale.ROOT);
		return address.endsWith(DEFAULT_PORT) ? address.substring(0, address.length() - DEFAULT_PORT.length()) : address;
	}
	
}
