package com.comedymonkey.aetheris.integration.terrain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.mesh.SectionMesh;
import com.comedymonkey.aetheris.terrain.AddedLights;

/**
 * The lights cast by blocks whose textures have glowing parts (the setting Glowing Textures Give Light), as a section
 * keeps them: few, each an added light that terrain shadows.
 */
class TextureLightsTest {
	/** A block's offer: where its light is, how much, its colour, and its four blocks cubed. */
	private static void offer(float[] into, int at, int x, int y, int z, float power, float red, float green, float blue) {
		int base = at * TextureLights.OFFERED;
		into[base] = x + 0.5f;
		into[base + 1] = y + 1.25f;
		into[base + 2] = z + 0.5f;
		into[base + 3] = power;
		into[base + 4] = red;
		into[base + 5] = green;
		into[base + 6] = blue;
		into[base + 7] = (x >> 2) + (y >> 2) * 4 + (z >> 2) * 16;
	}

	@Test
	void oneBlockIsOneAddedLightThatTerrainShadows() {
		float[] offered = new float[TextureLights.OFFERED];
		offer(offered, 0, 3, 5, 9, 0.09f, 1, 0.5f, 0);
		float[] lights = TextureLights.thinned(offered, 1, 64);
		assertEquals(SectionMesh.LIGHT_FLOATS, lights.length);
		assertEquals(3.5f, lights[0]);
		assertEquals(6.25f, lights[1]);
		assertEquals(9.5f, lights[2]);
		// a reach of 2 and ten times the square root of its power
		assertEquals(5, lights[3], 1e-4);
		assertEquals(TextureLights.reach(0.09f), lights[3]);
		float bright = TextureLights.brightness(5);
		assertEquals(bright, lights[4], 1e-4);
		assertEquals(bright * 0.5f, lights[5], 1e-4);
		assertTrue(AddedLights.isAdded(lights[6]), "an added light: the game's light levels know nothing of it");
		// (128 marks and no more: shadowed, not shared, shining all round; and no blue)
		assertEquals(128 * 8, lights[6], 1e-3);
	}

	@Test
	void theBlocksOfFourCubedAreOneLightAsStrongAsAllOfThem() {
		float[] offered = new float[TextureLights.OFFERED * 4];
		offer(offered, 0, 0, 0, 0, 0.01f, 1, 0, 0);
		offer(offered, 1, 1, 0, 0, 0.03f, 1, 0, 0);
		offer(offered, 2, 2, 0, 0, 0.02f, 0, 0, 1);
		// (and one in the next four along, a light of its own)
		offer(offered, 3, 4, 0, 0, 0.01f, 1, 1, 1);
		float[] lights = TextureLights.thinned(offered, 4, 64);
		assertEquals(2 * SectionMesh.LIGHT_FLOATS, lights.length);
		// the stronger first, standing where the strongest of its blocks is
		assertEquals(1.5f, lights[0]);
		assertEquals(TextureLights.reach(0.06f), lights[3], 1e-5);
		// red twice as strong as blue in the mix
		assertEquals(2, lights[4] / (lights[6] - 128 * 8), 1e-3);
		assertEquals(4.5f, lights[7]);
		assertEquals(TextureLights.reach(0.01f), lights[10], 1e-5);
	}

	@Test
	void aWallOfThemIsNoStrongerThanOneBlockGlowingAllOverAndASectionKeepsTheStrongest() {
		float[] offered = new float[TextureLights.OFFERED * 4096];
		int count = 0;
		for (int z = 0; z < 16; z++)
			for (int y = 0; y < 16; y++)
				for (int x = 0; x < 16; x++)
					offer(offered, count++, x, y, z, y < 4 ? 0.5f : 0.001f, 1, 1, 1);
		float[] lights = TextureLights.thinned(offered, count, 64);
		assertEquals(TextureLights.MOST_PER_SECTION * SectionMesh.LIGHT_FLOATS, lights.length);
		for (int i = 0; i < lights.length; i += SectionMesh.LIGHT_FLOATS) {
			assertTrue(lights[i + 1] < 5, "the bright blocks at the bottom, not the faint ones over them");
			assertEquals(12, lights[i + 3], 1e-5);
			assertEquals(1.6f, lights[i + 4], 1e-5);
		}
		// only as many as the section's own lights leave room for; none where they leave none
		assertEquals(3 * SectionMesh.LIGHT_FLOATS, TextureLights.thinned(offered, count, 3).length);
		assertEquals(0, TextureLights.thinned(offered, count, 0).length);
		assertEquals(0, TextureLights.thinned(offered, 0, 64).length);
	}

	@Test
	void aStrongerLightReachesFartherAndIsBrighter() {
		assertEquals(2, TextureLights.reach(0));
		assertEquals(12, TextureLights.reach(1));
		assertEquals(12, TextureLights.reach(7), "no stronger than one block glowing all over");
		assertTrue(TextureLights.reach(0.2f) > TextureLights.reach(0.1f));
		assertTrue(TextureLights.brightness(12) > TextureLights.brightness(4));
	}

	/**
	 * The game's light levels know nothing of these lights, so far off, where a lamp is lit by those levels, nothing would
	 * stop one going through walls: they are no far lamps, and the share handed to the far rule at the edge of the lights
	 * chosen comes to nothing. Held by the text, as the two rules are a line each.
	 */
	@Test
	void theyAreNoFarLampsAndFadeOutAtTheEdgeOfTheLightsChosen() throws java.io.IOException {
		String far = java.nio.file.Files.readString(java.nio.file.Path.of(System.getProperty("aetheris.mainSources")).resolve("com/comedymonkey/aetheris/terrain/FarLamps.java"));
		String chosen = java.nio.file.Files.readString(java.nio.file.Path.of(System.getProperty("aetheris.mainSources")).resolve("com/comedymonkey/aetheris/terrain/ChosenLights.java"));
		String mesher = java.nio.file.Files.readString(java.nio.file.Path.of(System.getProperty("aetheris.mainSources")).resolve("com/comedymonkey/aetheris/integration/terrain/McTerrainSource.java"));
		assertTrue(far.contains("if (AddedLights.isAdded(blue))\n\t\t\t\treturn;\n\t\t\tlight(x, y, z, reach, red, green, blue, 0, -1);"), "not gathered as a far lamp");
		assertTrue(far.contains("if (a == TERRAIN_ADDED)\n\t\t\t\tnearPairs[i] = TERRAIN_ADDED_PAIR;"));
		assertTrue(far.contains("static final float TERRAIN_ADDED_PAIR = 40;"), "more than any light level, and the 1.4 a block the far rule allows over a light's reach");
		assertTrue(chosen.contains("AddedLights.isAdded(terrainLights[at + 6]) ? FarLamps.TERRAIN_ADDED : -1);"));
		// the world's own blocks only, and after the section's own lights, in the room they leave
		assertTrue(mesher.contains("TextureLights.Gathering glowingTextures = world ? TextureLights.gathering() : null;"));
		assertTrue(mesher.contains("glowingTextures.lights(MAX_LIGHTS_PER_SECTION - lightCount);"));
	}

	@Test
	void aGlowsColourAsALampsKeepsItsHueMadeStrongAndAGreyGlowIsPlainLight() {
		float[] orange = TextureLights.lampColour(1, 0.2f, 0);
		assertEquals(1.15f, orange[0], 1e-5);
		assertTrue(orange[1] > 0.3f && orange[1] < orange[0]);
		assertEquals(0, orange[2], 1e-6);
		float[] pale = TextureLights.lampColour(0.5f, 0.5f, 0.52f);
		assertEquals(1, pale[0]);
		assertEquals(1, pale[2]);
		// the hue made stronger: the least part taken down
		float[] cyan = TextureLights.lampColour(0.3f, 0.9f, 1);
		assertTrue(cyan[0] / cyan[2] < Math.pow(0.3, 1 / 2.2));
	}
}
