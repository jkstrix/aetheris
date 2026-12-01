package com.comedymonkey.aetheris.terrain;

import java.util.Map;

/**
 * How the draw commands the culling shader writes (cull/sections.comp) are laid out, for the CPU that sizes, empties and
 * draws them. The shader is given these numbers as defines ({@link #defines}), so the two cannot disagree on them.
 * <p>
 * There is a list for each kind of quad and each mesh buffer. The kinds are those no fragment of which the G-buffer's
 * shader may throw away, drawn with that shader built without {@code discard} so that the depth test is made before it
 * runs, and the rest (holes, the End portal's surface), drawn with it as it is. For the view's two passes each kind
 * has a list for each ring of distance from the camera ({@link #ring}), and the rings are drawn nearest first, so that
 * the depth test drops more of what is behind before it is shaded (review TR7); order cannot change the picture, the
 * depth test deciding what is seen. The shadow pictures put every section in the first ring: their shader writes its own
 * depth, so gains nothing from the order.
 * <p>
 * Every pass writes its commands into the same lists, each pass's being drawn before the next is chosen; each pass has
 * counts of its own, and after them a count of the sections each pass drew, for the overlay.
 */
public final class CulledLists {
	/** The culling passes: the view's two, the sun's two shadow maps, and one face of a light's shadow pictures. */
	static final int PASSES = 5;
	/** The kinds of quad, each drawn from lists of its own: 0 for those no fragment of which may be thrown away, 1 for the rest. */
	static final int KINDS = 2;
	/** The rings of distance from the camera, each with lists of its own (the shader's ring has this many). */
	static final int RINGS = 3;
	/**
	 * Where the first ring ends and the second ends, in blocks from the camera to the nearest point of a section's box. The
	 * near ring is the few sections round the camera, in front of most of what is seen; the second the hills and woods
	 * near enough to stand in front of the rest.
	 */
	static final float RING_NEAR = 32, RING_FAR = 96;
	/** The most commands one section writes into one list. */
	static final int PER_SECTION = 1;
	/** The fewest sections a list has room for. */
	private static final int LEAST_ROOM = 256;

	private CulledLists() {}

	/**
	 * Where in the counts the count of a pass's list of a ring and a kind of quad for a mesh buffer is, with room for
	 * {@code blocks} buffers.
	 */
	static int countAt(int pass, int ring, int kind, int block, int blocks) {
		return ((pass * RINGS + ring) * KINDS + kind) * blocks + block;
	}

	/** How many counts all the lists of one pass take, from {@code countAt(pass, 0, 0, 0, blocks)} on. */
	static int countsOfPass(int blocks) {
		return RINGS * KINDS * blocks;
	}

	/** Where in the counts the number of sections a pass drew is. */
	static int sectionsDrawnAt(int pass, int blocks) {
		return PASSES * RINGS * KINDS * blocks + pass;
	}

	/** How many numbers the counts take in all. */
	static int countsLength(int blocks) {
		return PASSES * RINGS * KINDS * blocks + PASSES;
	}

	/** Where a list's first command is, in commands, for lists of {@code listCapacity} commands. */
	static long commandAt(int ring, int kind, int block, int blocks, int listCapacity) {
		return ((long) (ring * KINDS + kind) * blocks + block) * listCapacity;
	}

	/** How many commands all the lists take, for lists of {@code listCapacity} commands. */
	static long commandsLength(int blocks, int listCapacity) {
		return (long) RINGS * KINDS * blocks * listCapacity;
	}

	/** How many rings a pass's sections are put in: the view's two passes use them all, the shadow pictures the first. */
	static int ringsOf(int pass) {
		return pass < 2 ? RINGS : 1;
	}

	/**
	 * Which ring a box is in, by the distance from the camera to its nearest point; the camera at the origin. The same as
	 * cull/sections.comp's ring, for the tests.
	 */
	static int ring(float lowX, float lowY, float lowZ, float highX, float highY, float highZ) {
		float x = Math.max(lowX, Math.min(0, highX)), y = Math.max(lowY, Math.min(0, highY)), z = Math.max(lowZ, Math.min(0, highZ));
		float distance = (float) Math.sqrt(x * x + y * y + z * z);
		return distance < RING_NEAR ? 0 : distance < RING_FAR ? 1 : 2;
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
		return Map.of("PASSES", PASSES + "u", "KINDS", KINDS + "u", "RINGS", RINGS + "u", "RING_NEAR", Float.toString(RING_NEAR), "RING_FAR",
			Float.toString(RING_FAR));
	}
}
