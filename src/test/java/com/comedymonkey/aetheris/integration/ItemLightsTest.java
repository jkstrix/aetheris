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

/** Light from items on the ground and in frames (ItemLights): which are chosen, piles, the view, and that nothing in play is touched. */
class ItemLightsTest {
	private static final int N = AddedLights.NUMBERS;

	@Test
	void theNearestAreChosenAndNoMoreThanTheMost() {
		ItemLights items = new ItemLights();
		items.clear();
		// forty torches two blocks apart along x, offered farthest first
		for (int i = 39; i >= 0; i--)
			items.offer(i * 2, 64, 0, i * 2 - 14, 14, 0.9, 0.6, 0.3);
		double[] into = new double[ItemLights.MOST * N];
		assertEquals(ItemLights.MOST, items.choose(into, 0));
		Set<Double> chosen = new HashSet<>();
		for (int i = 0; i < ItemLights.MOST; i++)
			chosen.add(into[i * N]);
		for (int i = 0; i < ItemLights.MOST; i++)
			assertTrue(chosen.contains((double) i * 2), "the torch at " + i * 2 + " is among the nearest");
	}

	@Test
	void aPileIsOneLightAsBrightAsItsBrightest() {
		ItemLights items = new ItemLights();
		items.clear();
		// a torch, and a sea lantern half a block from it a little farther off, and a soul torch well apart
		items.offer(0, 64, 0, 2, 14, 0.9, 0.6, 0.3);
		items.offer(0.5, 64, 0, 2.2, 15, 0.7, 0.8, 1.0);
		items.offer(5, 64, 0, 4, 10, 0.2, 0.5, 0.9);
		double[] into = new double[ItemLights.MOST * N];
		assertEquals(2, items.choose(into, 0));
		// the pile where its nearest is, as far and as bright as the sea lantern
		assertEquals(0, into[0]);
		assertEquals(15, into[3]);
		assertEquals(0.7, into[4], 1.0e-9);
		assertEquals(5, into[N]);
		// and a thousand torches thrown in one heap are one light
		items.clear();
		for (int i = 0; i < 1000; i++)
			items.offer(i % 10 * 0.05, 64, i / 10 * 0.005, 3, 14, 0.9, 0.6, 0.3);
		assertEquals(1, items.choose(new double[ItemLights.MOST * N], 0));
	}

	@Test
	void itemLightsGoAfterTheLightsAlreadyThere() {
		ItemLights items = new ItemLights();
		items.clear();
		items.offer(3, 64, 3, 1, 14, 0.9, 0.6, 0.3);
		double[] into = new double[3 * N];
		java.util.Arrays.fill(into, 0, N, 7);
		assertEquals(1, items.choose(into, 1));
		assertEquals(7, into[0], "the light before is left as it was");
		assertEquals(3, into[N]);
		assertEquals(0, into[2 * N + 3], "nothing past what was chosen");
	}

	@Test
	void onlyLightsThatCanReachWhatIsInViewAreOffered() {
		double half = ItemLights.halfView(70, 16.0 / 9.0);
		assertTrue(half > Math.toRadians(50) && half < Math.toRadians(75));
		// looking along +z: a torch ahead, one behind, one behind but whose light the camera stands in, one beside the
		// view whose light reaches into it
		assertTrue(ItemLights.inView(0, 0, 20, 14, 0, 0, 1, half));
		assertFalse(ItemLights.inView(0, 0, -20, 14, 0, 0, 1, half));
		assertTrue(ItemLights.inView(0, 0, -5, 14, 0, 0, 1, half));
		assertFalse(ItemLights.inView(-30, 0, -2, 6, 0, 0, 1, half));
		assertTrue(ItemLights.inView(-30, 0, -2, 25, 0, 0, 1, half));
	}

	@Test
	void theRendererIsToldOnlyWhenTheLightsHaveChanged() {
		ItemLights items = new ItemLights();
		double[] lights = {1, 2, 3, 14, 0.9, 0.6, 0.3};
		assertTrue(items.changed(lights, N));
		assertFalse(items.changed(lights.clone(), N), "an item lying still");
		lights[1] = 2.01;
		assertTrue(items.changed(lights, N), "an item that moved");
		assertTrue(items.changed(lights, 0), "all gone");
		assertFalse(items.changed(lights, 0));
	}

	@Test
	void onByDefaultAndTouchingNothingInPlay() throws IOException {
		assertTrue(AetherisConfig.ITEM_LIGHTS.getDefault(), "on by default, at the owner's word (2026-12-03)");
		Path sources = Path.of(System.getProperty("aetheris.mainSources")).resolve("com/comedymonkey/aetheris/integration");
		String items = Files.readString(sources.resolve("ItemLights.java")), creatures = Files.readString(sources.resolve("CreatureLights.java"));
		assertTrue(items.contains("HELD_OFF = \"false\".equals(System.getProperty(\"aetheris.itemLights\"));"), "-Daetheris.itemLights=false still holds them off");
		// Drawing only: nothing here asks the game's light engine anything, sets a light level or a block, or reaches the
		// server's world, so light levels, relighting and mob spawning (which reads the server's light levels) are as
		// they were.
		for (String source : new String[] {items, creatures})
			for (String banned : new String[] {"LightEngine", "LightLayer", "getLightEngine", "setBlock", "checkBlock", "sendBlockUpdated", "ServerLevel",
				"getSingleplayerServer", "updateNeighbourShapes", "onBlockStateChange"})
				assertFalse(source.contains(banned), banned);
	}
}
