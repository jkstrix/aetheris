package com.comedymonkey.aetheris.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;

import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.testing.JavaSources;

/**
 * Aeronautics' levitite look over the engine's picture (integration.LevititeLook; R-10.3): off unless switched on, only
 * Aeronautics' two levitite layers are kept, and they are kept only where the game's section builder builds a block's
 * model, not its fluids or other mods' extra geometry.
 */
class LevititeLookTest {
	@Test
	void offUnlessSwitchedOn() {
		if (System.getProperty("aetheris.levititeLook") == null)
			assertFalse(LevititeLook.ON, "off by default: the game's sections are built without any blocks while the engine draws them, as before");
	}

	@Test
	void onlyAeronauticsTwoLevititeLayers() {
		assertTrue(LevititeLook.isLevititeLayer("aeronautics:levitite"));
		assertTrue(LevititeLook.isLevititeLayer("aeronautics:levitite_ghosts"));
		// the block's plain model stays the engine's, and so does everything else
		for (String other : new String[] {"solid", "cutout_mipped", "cutout", "translucent", "tripwire", "aeronautics:levitite_blend", "levitite", "aeronautics:levitite_ghosts2",
			"", null})
			assertFalse(LevititeLook.isLevititeLayer(other), String.valueOf(other));
	}

	@Test
	void keptOnlyWhereABlockModelIsBuilt() throws IOException {
		String mixin = JavaSources.withoutComments(Files.readString(JavaSources.mainSources().resolve("com/comedymonkey/aetheris/mixin/SectionCompilerMixin.java")));
		assertEquals(1, mixin.split("LevititeLook\\.kept\\(", -1).length - 1, "asked once");
		int asked = mixin.indexOf("LevititeLook.kept(renderType)");
		int blocks = mixin.indexOf("aetheris$blocks"), fluids = mixin.indexOf("aetheris$fluids");
		assertTrue(blocks >= 0 && fluids > blocks && asked > blocks && asked < fluids, "in the condition on renderBatched, the block model's");
	}
}
