package com.comedymonkey.aetheris.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import net.minecraft.world.item.ItemDisplayContext;

/** The glow of items and armour (ItemGlow, ArmourGlow): what glows and when, and where its texture is found. */
class ItemGlowTest {
	@Test
	void anItemGlowsInTheWorldAndTheHandAndNotInTheInterface() {
		assertTrue(ItemGlow.glows(true, ItemDisplayContext.FIRST_PERSON_RIGHT_HAND, false));
		assertTrue(ItemGlow.glows(true, ItemDisplayContext.THIRD_PERSON_LEFT_HAND, false));
		assertTrue(ItemGlow.glows(true, ItemDisplayContext.GROUND, false));
		assertTrue(ItemGlow.glows(true, ItemDisplayContext.FIXED, false));
		assertFalse(ItemGlow.glows(true, ItemDisplayContext.GUI, false));
		// outside the stretches of the frame whose items are drawn into the world's picture (and with the engine not
		// drawing, which never opens one: vanilla)
		assertFalse(ItemGlow.glows(false, ItemDisplayContext.GROUND, false));
		assertFalse(ItemGlow.glows(true, null, false), "faces drawn for no item the game said it was drawing");
		assertFalse(ItemGlow.glows(true, ItemDisplayContext.GROUND, true), "an item that is a block");
	}

	@Test
	void aPlaceInTheBlockAtlasIsTheSamePlaceOfItsTextureOnTheSheet() {
		// a texture from 0.25 to 0.5 across the atlas, lying 16 wide at 33 on a sheet 128 wide
		assertEquals(33 / 128f, ItemGlow.moved(0.25f, 0.25f, 0.5f, 33, 16, 128), 1e-6f);
		assertEquals(49 / 128f, ItemGlow.moved(0.5f, 0.25f, 0.5f, 33, 16, 128), 1e-6f);
		assertEquals(41 / 128f, ItemGlow.moved(0.375f, 0.25f, 0.5f, 33, 16, 128), 1e-6f);
		// never beyond the texture's own place, into its neighbour's
		assertEquals(49 / 128f, ItemGlow.moved(0.6f, 0.25f, 0.5f, 33, 16, 128), 1e-6f);
		assertEquals(33 / 128f, ItemGlow.moved(0.1f, 0.25f, 0.5f, 33, 16, 128), 1e-6f);
		assertEquals(33 / 128f, ItemGlow.moved(0.3f, 0.3f, 0.3f, 33, 16, 128), 1e-6f);
	}

	@Test
	void aGlowingTextureIsALampByHowMuchOfItGlowsAndInItsColour() {
		assertTrue(GlowLights.none(GlowLights.lamp(0, 1, 1, 1)));
		assertTrue(GlowLights.none(GlowLights.lamp(0.003f, 1, 1, 1)), "too faint to be a lamp");
		float[] faint = GlowLights.lamp(0.01f, 0.2f, 1, 0.9f), strong = GlowLights.lamp(0.4f, 0.2f, 1, 0.9f);
		assertFalse(GlowLights.none(faint));
		assertTrue(faint[0] >= 2 && faint[0] < strong[0] && strong[0] <= 15, "the more of it glows, the farther its light");
		assertEquals(strong[0] < 12 ? 12 : strong[0], GlowLights.lamp(4, 1, 1, 1)[0], "a texture glowing all over reaches as far as any does, and no farther");
		assertTrue(strong[2] > strong[1] && strong[2] >= strong[3], "its colour is the glow's");
	}

	@Test
	void anArmoursSpecularMapLiesBesideItsTexture() {
		assertEquals("textures/models/armor/diamond_layer_1_s.png", ArmourGlow.specularOf("textures/models/armor/diamond_layer_1.png"));
		assertEquals("textures/armour.v2/plate_s", ArmourGlow.specularOf("textures/armour.v2/plate"));
	}
}
