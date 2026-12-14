package com.comedymonkey.aetheris.integration;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** Lights other mods say a creature carries (OtherModLights): what is taken as a light, which wins, and a mod that fails. */
class OtherModLightsTest {
	@AfterEach
	void forget() {
		OtherModLights.clear();
	}

	@Test
	void anAnswerIsALightOnlyIfItIsFourNumbersAndSomeLight() {
		assertNull(OtherModLights.valid(null));
		assertNull(OtherModLights.valid("a lamp"));
		assertNull(OtherModLights.valid(new float[] {15, 1, 1}));
		assertNull(OtherModLights.valid(new double[] {15, 1, 1, 1}));
		assertNull(OtherModLights.valid(new float[] {Float.NaN, 1, 1, 1}));
		assertNull(OtherModLights.valid(new float[] {15, 1, Float.POSITIVE_INFINITY, 1}));
		// no reach, or no colour, is no light
		assertNull(OtherModLights.valid(new float[] {0, 1, 1, 1}));
		assertNull(OtherModLights.valid(new float[] {15, 0, 0, 0}));
		assertArrayEquals(new float[] {15, 0.8f, 0.95f, 1.15f}, OtherModLights.valid(new float[] {15, 0.8f, 0.95f, 1.15f}));
	}

	@Test
	void anAnswerIsHeldToWhatTheEnginesLightsMayBe() {
		assertArrayEquals(new float[] {15, OtherModLights.MOST_COLOUR, 0, 1}, OtherModLights.valid(new float[] {40, 9, -3, 1}));
	}

	@Test
	void ofSeveralModsTheLightThatReachesFarthestIsTaken() {
		assertFalse(OtherModLights.any());
		assertNull(OtherModLights.of("someone"));
		OtherModLights.add("near", creature -> new float[] {6, 1, 1, 1});
		OtherModLights.add("none", creature -> null);
		OtherModLights.add("far", creature -> "someone".equals(creature) ? new float[] {14, 0.8f, 0.95f, 1.15f} : null);
		assertArrayEquals(new float[] {14, 0.8f, 0.95f, 1.15f}, OtherModLights.of("someone"));
		assertArrayEquals(new float[] {6, 1, 1, 1}, OtherModLights.of("anyone else"));
	}

	@Test
	void aModWhoseLightsFailIsLeftOutAndTheOthersStillCount() {
		AtomicInteger asked = new AtomicInteger();
		OtherModLights.add("broken", creature -> {
			asked.incrementAndGet();
			throw new IllegalStateException("no lamp");
		});
		OtherModLights.add("lamp", creature -> new float[] {15, 1, 1, 1});
		assertArrayEquals(new float[] {15, 1, 1, 1}, OtherModLights.of("someone"));
		assertArrayEquals(new float[] {15, 1, 1, 1}, OtherModLights.of("someone"));
		// asked once: dropped after it failed
		assertEquals(1, asked.get());
	}

	@Test
	void anyErrorInALightLeavesThatModOutRatherThanFailingTheFrame() {
		OtherModLights.add("assert", creature -> {
			throw new AssertionError("no lamp");
		});
		OtherModLights.add("deep", creature -> {
			throw new StackOverflowError();
		});
		OtherModLights.add("lamp", creature -> new float[] {12, 1, 1, 1});
		assertArrayEquals(new float[] {12, 1, 1, 1}, OtherModLights.of("someone"));
		assertTrue(OtherModLights.any());
		OtherModLights.clear();
		OtherModLights.add("assert", creature -> {
			throw new AssertionError("no lamp");
		});
		OtherModLights.of("someone");
		assertFalse(OtherModLights.any());
	}

	@Test
	void aMessageThatFailsOrIsNotAFunctionIsLeftOut() {
		OtherModLights.arrived("missing", () -> {
			throw new NoClassDefFoundError("their/Optional");
		});
		OtherModLights.arrived("wrong", () -> "a lamp");
		assertFalse(OtherModLights.any());
		OtherModLights.arrived("lamp", () -> (java.util.function.Function<Object, Object>) creature -> new float[] {15, 1, 1, 1});
		assertTrue(OtherModLights.any());
	}
}
