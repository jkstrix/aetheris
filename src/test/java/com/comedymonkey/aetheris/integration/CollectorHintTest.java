package com.comedymonkey.aetheris.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;

import org.junit.jupiter.api.Test;

/** The garbage collector's hint (CollectorHint): what to add, by the Java version, and nothing on a collector that does not pause the game. */
class CollectorHintTest {
	@Test
	void onJavasDefaultTheArgumentsForGenerationalZgc() {
		List<String> g1 = List.of("G1 Young Generation", "G1 Concurrent GC", "G1 Old Generation");
		assertEquals("-XX:+UseZGC -XX:+ZGenerational", CollectorHint.arguments(21, g1));
		// (from Java 23 ZGC is generational by itself, and Java 24 drops the second argument)
		assertEquals("-XX:+UseZGC", CollectorHint.arguments(23, g1));
		assertEquals("-XX:+UseZGC", CollectorHint.arguments(25, g1));
		// Parallel and Serial pause the game too
		assertEquals("-XX:+UseZGC -XX:+ZGenerational", CollectorHint.arguments(21, List.of("PS MarkSweep", "PS Scavenge")));
	}

	@Test
	void nothingOnACollectorThatDoesNotPauseTheGame() {
		assertNull(CollectorHint.arguments(21, List.of("ZGC Minor Cycles", "ZGC Minor Pauses", "ZGC Major Cycles", "ZGC Major Pauses")));
		assertNull(CollectorHint.arguments(21, List.of("ZGC Cycles", "ZGC Pauses")));
		assertNull(CollectorHint.arguments(21, List.of("Shenandoah Pauses", "Shenandoah Cycles")));
	}
}
