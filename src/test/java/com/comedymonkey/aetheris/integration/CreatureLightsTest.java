package com.comedymonkey.aetheris.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.terrain.AddedLights;

/** The creatures that give light (CreatureLights; review INT-11): which are kept, how far and how bright, and the switch. */
class CreatureLightsTest {
	@Test
	void theNearestAreKeptWhenThereAreMoreThanThePlaces() {
		int places = 4;
		double[] into = new double[places * AddedLights.NUMBERS], apart = new double[places];
		int count = 0;
		// ten lights at distances 10, 9, ... 1 along x: the four nearest are kept, whatever the order they came in
		for (int i = 10; i >= 1; i--)
			count = CreatureLights.keep(into, apart, count, i * i, i, 64, 0, 6, 0.5, 0.4, 0.3);
		assertEquals(places, count);
		Set<Double> kept = new HashSet<>();
		for (int i = 0; i < count; i++)
			kept.add(into[i * AddedLights.NUMBERS]);
		assertEquals(Set.of(1.0, 2.0, 3.0, 4.0), kept);
		// one no nearer than the farthest kept changes nothing
		assertEquals(places, CreatureLights.keep(into, apart, count, 16, 99, 64, 0, 6, 0.5, 0.4, 0.3));
		for (int i = 0; i < count; i++)
			assertFalse(into[i * AddedLights.NUMBERS] == 99);
		// and one that is no light (no number for a place) takes no place
		assertEquals(0, CreatureLights.keep(new double[places * AddedLights.NUMBERS], new double[places], 0, 1, Double.NaN, 64, 0, 6, 0.5, 0.4, 0.3));
	}

	@Test
	void eachKindGivesAsMuchLightAsAFittingBlockWould() {
		// a magma cube of each of the game's sizes, the bigger the farther, never past the most
		assertEquals(6, CreatureLights.magmaCube(1));
		assertEquals(8, CreatureLights.magmaCube(2));
		assertEquals(12, CreatureLights.magmaCube(4));
		assertEquals(12, CreatureLights.magmaCube(40));
		// a torch's level held: as far as its level, as bright close by as the carried light of that level (lib/lighting.glsl)
		double[] torch = CreatureLights.asAdded(14, CreatureLights.FIRE);
		assertEquals(14, torch[0]);
		assertEquals(1.1 * 14 / 15, torch[1], 1.0e-6);
		assertEquals(Math.pow(0.85, 2.2) * 0.8 * 14 / 15, torch[2], 1.0e-6);
		assertEquals(Math.pow(0.65, 2.2) * 0.55 * 14 / 15, torch[3], 1.0e-6);
		// every colour within what an added light may carry
		for (double level : new double[] {CreatureLights.BLAZE, CreatureLights.BURNING, CreatureLights.FIREBALL, 15})
			for (double part : CreatureLights.asAdded(level, CreatureLights.FIRE))
				assertTrue(part >= 0 && part < 16);
		for (int i = 1; i < 4; i++)
			assertTrue(CreatureLights.asAdded(15, CreatureLights.FIRE)[i] < AddedLights.MOST_COLOUR);
		assertTrue(CreatureLights.ALLAY_BLUE < AddedLights.MOST_COLOUR);
	}

	@Test
	void onlyTheGlowSquidGivesLightUnlessTheSwitchIsOn() throws IOException {
		assertFalse(CreatureLights.MORE, "off by default (a changed picture)");
		String source = Files.readString(Path.of(System.getProperty("aetheris.mainSources")).resolve("com/comedymonkey/aetheris/integration/CreatureLights.java"));
		assertTrue(source.contains("Boolean.parseBoolean(System.getProperty(\"aetheris.moreCreatureLights\", \"false\"))"));
		// other kinds are asked about only while it is on (what a creature wears or holds whose texture glows is asked
		// about either way: GlowLights, at the owner's word of 2026-12-08, "they just need to cast light with the aetheris on")
		assertTrue(source.replaceAll("\\s+", " ").contains("double[] light = more ? moreLight(mc, entity) : null, worn = wornLight(mc, entity);"));
		// (that is, while MORE is, or wherever the Nether's atmosphere is drawn: work list O4, the owner's decision of 2026-12-03)
		assertTrue(source.contains("boolean more = MORE || NetherLook.on(mc);"));
	}
}
