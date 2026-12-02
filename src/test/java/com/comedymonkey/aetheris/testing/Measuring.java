package com.comedymonkey.aetheris.testing;

/**
 * Whether this run is one of measuring: {@code AETHERIS_MEASURE=1}, which also switches on the measuring classes (the
 * far terrain and store measurements). A test that holds a wall-clock time asserts it only then (review TD13): on a
 * machine busy with the game and other builds a healthy build can miss any such bound, and a test that fails with
 * nothing wrong teaches people to ignore a failure.
 */
public final class Measuring {
	private Measuring() {}

	public static boolean on() {
		return "1".equals(System.getenv("AETHERIS_MEASURE"));
	}
}
