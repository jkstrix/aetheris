package com.comedymonkey.aetheris.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/**
 * The two questions another mod asks the game about its sections (Dailies, before it takes a picture; E7), which
 * LevelRendererMixin answers for the engine's terrain: they are there, with the answers the mixin changes.
 */
class SectionQuestionsTest {
	@Test
	void theGameAsksWhatTheMixinAnswers() throws Exception {
		Class<?> levelRenderer = Class.forName("net.minecraft.client.renderer.LevelRenderer", false, SectionQuestionsTest.class.getClassLoader());
		assertEquals(boolean.class, levelRenderer.getMethod("hasRenderedAllSections").getReturnType());
		assertEquals(int.class, levelRenderer.getMethod("countRenderedSections").getReturnType());
	}
}
