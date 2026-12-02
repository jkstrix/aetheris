package com.comedymonkey.aetheris.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** One renderer that throws is left out of the ray tracer's capture alone, by its class, and named once (review INT-3). */
class LeftOutRenderersTest {
	private static final class Throws {}

	private static final class Draws {}

	@Test
	void onlyTheRendererThatThrewIsLeftOutAndEveryObjectOfItsClass() {
		LeftOutRenderers leftOut = new LeftOutRenderers("entity");
		assertTrue(leftOut.none());
		assertFalse(leftOut.leftOut(new Throws()));
		assertTrue(leftOut.failed(new Throws(), "a creature", new ClassCastException("not the game's buffer source")));
		assertFalse(leftOut.none());
		assertTrue(leftOut.leftOut(new Throws()), "known by its class: one renderer draws every thing of its kinds");
		assertFalse(leftOut.leftOut(new Draws()));
		assertFalse(leftOut.leftOut(null), "a thing drawn without a renderer is not a left-out one");
	}

	@Test
	void aRendererIsLeftOutAndSaidSoOnce() {
		LeftOutRenderers leftOut = new LeftOutRenderers("block entity");
		assertTrue(leftOut.failed(new Throws(), "a chest", new NullPointerException()));
		assertFalse(leftOut.failed(new Throws(), "a chest", new NullPointerException()));
		assertFalse(leftOut.failed(null, "a chest", new NullPointerException()), "no renderer found: nothing more is left out");
		assertEquals(1, leftOut.count());
	}
}
