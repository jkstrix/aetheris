package com.comedymonkey.aetheris.integration.terrain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;

/**
 * What floats on water rides the swell the water is drawn with only while the game's side works it out as the shader
 * does: WaterSwell's trains of waves and its swell size are lib/water.glsl's, and the corners it moves are those
 * terrain/forward.vert moves.
 */
class WaterSwellTest {
	private static final Path SHADERS = Path.of(System.getProperty("aetheris.mainSources")).resolveSibling("resources").resolve("assets/aetheris/shaders");

	@Test
	void theTrainsAreTheShaders() throws IOException {
		String water = Files.readString(SHADERS.resolve("lib/water.glsl"));
		int from = water.indexOf("const vec4 trains[6]"), to = water.indexOf(";", from);
		assertTrue(from >= 0, "lib/water.glsl's trains were not found");
		Matcher train = Pattern.compile("vec4\\(([-0-9.]+),\\s*([-0-9.]+),\\s*([-0-9.]+),\\s*([-0-9.]+)\\)").matcher(water.substring(from, to));
		List<double[]> trains = new ArrayList<>();
		while (train.find())
			trains.add(new double[] {Double.parseDouble(train.group(1)), Double.parseDouble(train.group(2)), Double.parseDouble(train.group(3)),
				Double.parseDouble(train.group(4))});
		assertEquals(WaterSwell.TRAINS.length, trains.size(), "as many trains");
		for (int i = 0; i < trains.size(); i++)
			for (int k = 0; k < 4; k++)
				assertEquals(trains.get(i)[k], WaterSwell.TRAINS[i][k], "train " + i + ", number " + k);
	}

	@Test
	void theSizeAndTheCornersMovedAreTheShaders() throws IOException {
		String water = Files.readString(SHADERS.resolve("lib/water.glsl")).replace("\r\n", "\n");
		assertTrue(water.contains("float waterSwellSize(float open) {\n\treturn 0.35 + 2.2 * open;\n}"), "lib/water.glsl's swell size is WaterSwell.corner's");
		String vertex = Files.readString(SHADERS.resolve("terrain/forward.vert"));
		assertTrue(vertex.contains("- 0.8889) < 0.02"), "the corners at still water's height are moved, as WaterSwell.STILL and STILL_NEAR say");
		assertTrue(vertex.contains("clamp((float(aMaterial & 0xFFu) / 255.0 * 8.0 - 1.0) / 6.0, 0.0, 1.0)"), "how open a corner is, as WaterSwell.corner works it out");
		assertTrue(vertex.contains("waterSwell(waterPlace(vPosition), uTime.x, slope) * waterSwellSize(vOpen) * uTime.y"), "the swell as WaterSwell.corner moves a corner");
	}
}
