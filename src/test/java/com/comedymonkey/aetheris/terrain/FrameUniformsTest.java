package com.comedymonkey.aetheris.terrain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;

/**
 * The frame's uniform block is filled where the shaders read it, member by member (review TR13): every member of
 * lib/terrain_frame.glsl's TerrainFrame has a constant in FrameUniforms named as the shader names it, at the offset std140
 * gives it, and every such constant names a member. The renderer writes and reads the block only by those constants.
 */
class FrameUniformsTest {
	private static final Path ROOT = Path.of(System.getProperty("aetheris.mainSources")).resolveSibling("resources").resolve("assets/aetheris/shaders");

	/** Each member of the block by its name, with its offset as std140 lays it out (every member is a mat4 or a four-part vector, or an array of them). */
	private static Map<String, Integer> members() throws IOException {
		String source = Files.readString(ROOT.resolve("lib/terrain_frame.glsl"));
		int start = source.indexOf("uniform TerrainFrame {"), end = source.indexOf("};", start);
		assertTrue(start >= 0 && end > start, "the block was not found");
		String block = source.substring(start, end);
		Matcher member = Pattern.compile("^[ \t]*(mat4|vec4|ivec4|uvec4)[ \t]+([A-Za-z0-9_]+)(?:[\\[]([0-9]+|END_AFTER_NETHER)[\\]])?;", Pattern.MULTILINE).matcher(block);
		Map<String, Integer> offsets = new LinkedHashMap<>();
		int bytes = 0, room = 0;
		while (member.find()) {
			// (the room the End's atmosphere's variants declare for the Nether's members, which are counted already and have
			// constants of their own: terrain.EndAtmosphere.defines)
			if ("END_AFTER_NETHER".equals(member.group(3))) {
				room++;
				continue;
			}
			offsets.put(member.group(2), bytes);
			bytes += (member.group(1).equals("mat4") ? 64 : 16) * (member.group(3) == null ? 1 : Integer.parseInt(member.group(3)));
		}
		long declared = block.lines().filter(line -> line.strip().endsWith(";") && !line.strip().startsWith("//")).count();
		assertEquals(declared, offsets.size() + room, "the block has a member that is not a mat4 or a four-part vector; this test must learn its size");
		offsets.put("BYTES", bytes);
		return offsets;
	}

	/** The constant a member is written at: uFogColor at FOG_COLOR. */
	private static String constantOf(String member) {
		return member.substring(1).replaceAll("([a-z0-9])([A-Z])", "$1_$2").toUpperCase(java.util.Locale.ROOT);
	}

	@Test
	void everyMemberIsWrittenWhereTheShaderReadsIt() throws Exception {
		Map<String, Integer> members = members();
		for (Map.Entry<String, Integer> member : members.entrySet()) {
			String name = member.getKey().equals("BYTES") ? "BYTES" : constantOf(member.getKey());
			Field constant;
			try {
				constant = FrameUniforms.class.getDeclaredField(name);
			} catch (NoSuchFieldException e) {
				throw new AssertionError(member.getKey() + " has no constant " + name + " in FrameUniforms", e);
			}
			constant.setAccessible(true);
			assertEquals(member.getValue(), constant.getInt(null), name + " (" + member.getKey() + ")");
		}
	}

	@Test
	void everyConstantNamesAMember() throws Exception {
		Map<String, Integer> members = members();
		java.util.Set<String> names = new java.util.HashSet<>();
		for (String member : members.keySet())
			names.add(member.equals("BYTES") ? "BYTES" : constantOf(member));
		for (Field field : FrameUniforms.class.getDeclaredFields())
			if (Modifier.isStatic(field.getModifiers()) && field.getType() == int.class && !Modifier.isPrivate(field.getModifiers()))
				assertTrue(names.contains(field.getName()), field.getName() + " is not a member of lib/terrain_frame.glsl's block");
	}
}
