package com.comedymonkey.aetheris.terrain;

import java.util.Map;

/**
 * How the draw commands the culling shader writes (cull/sections.comp) are laid out, for the CPU that sizes, empties and
 * draws them. The shader is given these numbers as defines ({@link #defines}), so the two cannot disagree on them.
 * <p>
 * There is a list for each kind of quad and each mesh buffer. The kinds are those no fragment of which the G-buffer's
 * shader may throw away, drawn with that shader built without {@code discard} so that the depth test is made before it
 * runs, and the rest (holes, the End portal's surface), drawn with it as it is. Every pass writes its commands into the
 * same lists, each pass's being drawn before the next is chosen; each pass has counts of its own, and after them a count
 * of the sections each pass drew, for the overlay.
 */
public final class CulledLists {
	/** The culling passes: the view's two, the sun's two shadow maps, and one face of a light's shadow pictures. */
	static final int PASSES = 5;
	/** The kinds of quad, each drawn from lists of its own: 0 for those no fragment of which may be thrown away, 1 for the rest. */
	static final int KINDS = 2;
	/** The most commands one section writes into one list. */
	static final int PER_SECTION = 1;
	/** The fewest sections a list has room for. */
	private static final int LEAST_ROOM = 256;

	private CulledLists() {}

	/** Where in the counts the count of a pass's list of a kind of quad for a mesh buffer is, with room for {@code blocks} buffers. */
	static int countAt(int pass, int kind, int block, int blocks) {
		return (pass * KINDS + kind) * blocks + block;
	}

	/** How many counts all the lists of one pass take, from {@code countAt(pass, 0, 0, blocks)} on. */
	static int countsOfPass(int blocks) {
		return KINDS * blocks;
	}

	/** Where in the counts the number of sections a pass drew is. */
	static int sectionsDrawnAt(int pass, int blocks) {
		return PASSES * KINDS * blocks + pass;
	}

	/** How many numbers the counts take in all. */
	static int countsLength(int blocks) {
		return PASSES * KINDS * blocks + PASSES;
	}

	/** Where a list's first command is, in commands, for lists of {@code listCapacity} commands. */
	static long commandAt(int kind, int block, int blocks, int listCapacity) {
		return ((long) kind * blocks + block) * listCapacity;
	}

	/** How many commands all the lists take, for lists of {@code listCapacity} commands. */
	static long commandsLength(int blocks, int listCapacity) {
		return (long) KINDS * blocks * listCapacity;
	}

	/**
	 * How many commands each list must have room for when one mesh buffer holds at most {@code mostSections} sections:
	 * that many sections' worth, rounded up to a power of two so that the lists are made again seldom as sections come.
	 */
	static int listCapacity(int mostSections) {
		int sections = Math.max(LEAST_ROOM, Integer.highestOneBit(Math.max(1, mostSections - 1)) * 2);
		return sections * PER_SECTION;
	}

	/** The defines cull/sections.comp is built with (public for the tests of other packages that build it). */
	public static Map<String, String> defines() {
		return Map.of("PASSES", PASSES + "u", "KINDS", KINDS + "u");
	}
}
