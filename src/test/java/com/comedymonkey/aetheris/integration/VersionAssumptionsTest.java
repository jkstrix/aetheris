package com.comedymonkey.aetheris.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * What the mod assumes of the Java, LWJGL and game it runs on, held to the ones the unit tests run with, which are the
 * game's (docs/architecture/05-compatibility-layer.md, section 9; review TD15). Each assumption has a fallback in the
 * game; these fail at the version change that breaks one, before a player finds it as a feature quietly missing.
 */
class VersionAssumptionsTest {
	@Test
	void theJavaIsTheOneMinecraftRequires() {
		// (the scratch stack's reach into LWJGL, gfx.vk.LargeStackThread, is proven on this Java; sun.misc.Unsafe, its
		// fallback, is deprecated for removal from Java 23)
		assertEquals(21, Runtime.version().feature());
	}

	@Test
	void theVulkanBindingInTheJarIsTheGamesLwjgl() {
		// build.gradle packs lwjgl-vulkan at this version and tells the test; LWJGL's own modules must all be one version
		String binding = System.getProperty("aetheris.lwjglBinding");
		assertNotNull(binding, "the build says which Vulkan binding it packs");
		String game = org.lwjgl.Version.getVersion();
		assertTrue(game.startsWith(binding + "+") || game.equals(binding) || game.startsWith(binding + " "),
			"the game's LWJGL is " + game + " and the Vulkan binding packed is " + binding + ": they must be the same version");
	}

	@Test
	void theGamesGraphicsStateRecordHasTheFieldsTheEngineReads() {
		// (McStateRecord falls back to asking the driver when it cannot; this is the game version it was written for)
		assertNotNull(McStateRecord.find(), "GlStateManager's private fields are where McStateRecord looks for them");
	}
}
