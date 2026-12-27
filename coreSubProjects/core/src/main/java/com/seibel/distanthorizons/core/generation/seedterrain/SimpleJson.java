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
import java.util.LinkedHashMap;

/** Just enough JSON to read Minecraft's terrain files: objects are maps, arrays are lists and numbers are doubles. */
final class SimpleJson
{
	private final String text;
	private int index = 0;
	
	private SimpleJson(String text) { this.text = text; }
	
	public static Object parse(String text) { return new SimpleJson(text).readValue(); }
	
	
	
	private Object readValue()
	{
		char character = this.peek();
		if (character == '{')
		{
			this.index++;
			LinkedHashMap<String, Object> map = new LinkedHashMap<>();
			while (this.peek() != '}')
			{
				String key = this.readString();
				this.expect(':');
				map.put(key, this.readValue());
				this.skipComma();
			}
			this.index++;
			return map;
		}
		else if (character == '[')
		{
			this.index++;
			ArrayList<Object> list = new ArrayList<>();
			while (this.peek() != ']')
			{
				list.add(this.readValue());
				this.skipComma();
			}
			this.index++;
			return list;
		}
		else if (character == '"')
		{
			return this.readString();
		}
		
		int start = this.index;
		while (this.index < this.text.length() && ",]} \t\r\n".indexOf(this.text.charAt(this.index)) < 0)
		{
			this.index++;
		}
		String word = this.text.substring(start, this.index);
		switch (word)
		{
			case "true":
				return true;
			case "false":
				return false;
			case "null":
				return null;
			default:
				return Double.valueOf(word);
		}
	}
	
	private String readString()
	{
		this.expect('"');
		StringBuilder builder = new StringBuilder();
		while (this.text.charAt(this.index) != '"')
		{
			if (this.text.charAt(this.index) == '\\')
			{
				// none of the needed files have special characters
				this.index++;
			}
			builder.append(this.text.charAt(this.index++));
		}
		this.index++;
		return builder.toString();
	}
	
	/** @return the next character that isn't whitespace, without reading it */
	private char peek()
	{
		while (Character.isWhitespace(this.text.charAt(this.index)))
		{
			this.index++;
		}
		return this.text.charAt(this.index);
	}
	private void expect(char character)
	{
		if (this.peek() != character)
		{
			throw new IllegalArgumentException("Expected [" + character + "] at [" + this.index + "]");
		}
		this.index++;
	}
	private void skipComma()
	{
		if (this.peek() == ',')
		{
			this.index++;
		}
	}
	
}
