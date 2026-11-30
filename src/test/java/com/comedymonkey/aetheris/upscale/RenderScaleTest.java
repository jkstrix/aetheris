package com.comedymonkey.aetheris.upscale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** The render size for each step of the render scale (stage U3), and how it agrees with the jitter's phases. */
class RenderScaleTest {
	@Test
	void nativeIsTheWindowsSize() {
		assertFalse(RenderScale.scaled(100));
		assertEquals(3840, RenderScale.renderSide(3840, 100));
		assertEquals(2160, RenderScale.renderSide(2160, 100));
		assertEquals(1, RenderScale.factor(100));
	}

	/** The named steps are DLSS's factors exactly, as the table in the guide's section 3.7.1.1 has them. */
	@Test
	void theNamedStepsAreDlsssFactors() {
		assertEquals(1.5, RenderScale.factor(RenderScale.QUALITY));
		assertEquals(1.724, RenderScale.factor(RenderScale.BALANCED));
		assertEquals(2, RenderScale.factor(RenderScale.PERFORMANCE));
		assertEquals(2560, RenderScale.renderSide(3840, RenderScale.QUALITY));
		assertEquals(1440, RenderScale.renderSide(2160, RenderScale.QUALITY));
		assertEquals(2227, RenderScale.renderSide(3840, RenderScale.BALANCED));
		assertEquals(1920, RenderScale.renderSide(3840, RenderScale.PERFORMANCE));
		assertEquals(1080, RenderScale.renderSide(2160, RenderScale.PERFORMANCE));
		// and with them the jitter has the guide's least number of phases for each mode
		assertEquals(18, Jitter.phases(3840, RenderScale.renderSide(3840, RenderScale.QUALITY)));
		assertEquals(24, Jitter.phases(3840, RenderScale.renderSide(3840, RenderScale.BALANCED)));
		assertEquals(32, Jitter.phases(3840, RenderScale.renderSide(3840, RenderScale.PERFORMANCE)));
	}

	@Test
	void aPercentageBetweenTheStepsIsTakenAsItIs() {
		assertTrue(RenderScale.scaled(75));
		assertEquals(2880, RenderScale.renderSide(3840, 75));
		assertEquals("other", RenderScale.stepName(75));
		assertEquals("balanced", RenderScale.stepName(58));
		// held to 50 at the least
		assertEquals(1920, RenderScale.renderSide(3840, 10));
		assertEquals(1, RenderScale.renderSide(1, 50), "never less than a pixel");
	}
}
