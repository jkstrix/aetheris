package com.comedymonkey.aetheris.terrain;

import java.util.HashMap;
import java.util.Map;

import com.comedymonkey.aetheris.mesh.QuadGroups;

/**
 * How the draw commands the culling shader writes (cull/sections.comp) are laid out, for the CPU that sizes, empties and
 * draws them. The shader is given these numbers as defines ({@link #defines}), so the two cannot disagree on them.
 * <p>
 * There is a list for each kind of quad and each mesh buffer. The kinds are those no fragment of which the G-buffer's
 * shader may throw away, drawn with that shader built without {@code discard} so that the depth test is made before it
 * runs, and the rest (holes, the End portal's surface), drawn with it as it is. For the view's two passes each kind
 * has a list for each ring of distance from the camera ({@link #ring}), and the rings are drawn nearest first, so that
 * the depth test drops more of what is behind before it is shaded (review TR7); order cannot change the picture, the
 * depth test deciding what is seen. The sun's two maps put each section in a ring of distance along the light
 * ({@link #sunRing}), drawn nearest the sun first: their shader writes its depth no nearer than the rasteriser's
 * (depth_greater), so a fragment behind what is already in the map is dropped before it runs, and a map holds only the
 * nearest depth whatever the order. A light's pictures put every section in the first ring.
 * <p>
 * Within each kind the quads are grouped by the way they face (mesh.QuadGroups), and the view's two passes leave out the
 * groups that cannot face the camera ({@link #seen}; review TR6): a command is written for each run of wanted groups side
 * by side, so a section writes up to {@link #PER_SECTION} commands into a list. The sun's maps leave out the groups that
 * cannot face the sun ({@link #sunSeen}), with the same margin. A light's pictures take every group: the culling shader
 * is not told where the light is.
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
	/**
	 * Where a sun map's first ring ends and its second ends ({@link #sunRing}), in blocks along the light from the camera to
	 * the point of a section's box nearest the sun, less for nearer the sun: what stands well up towards the sun from the
	 * camera (hills, trees, roofs), the ground about the camera, and what lies under it, which the ground hides from the sun.
	 */
	static final float SUN_RING_NEAR = -16, SUN_RING_FAR = 16;
	/** The culling pass of a light's shadow pictures (TerrainRenderer.LIGHT_LIST); the sun's maps are 2 and 3. */
	static final int LIGHT_PASS = 4;
	/**
	 * Whether the sun's maps are drawn nearest the sun first and without the groups turned from it ({@link #sunRing},
	 * {@link #sunSeen}). On by default; {@code -Daetheris.sunMapOrder=false} draws them as a light's pictures are drawn, all
	 * in the first ring and every group, for timing it both ways. Read once.
	 */
	static final boolean SUN_ORDER = Boolean.parseBoolean(System.getProperty("aetheris.sunMapOrder", "true"));
	/** The passes below this one are put in rings, and leave out groups, by their own tests: the light's pass with SUN_ORDER, else the view's two alone. */
	static final int ORDERED_PASSES = SUN_ORDER ? LIGHT_PASS : 2;
	/**
	 * The most commands one section writes into one list: one for each run of wanted groups, and the runs are parted by
	 * groups left out, so of seven groups and the End portal's surface before them there are four runs at most.
	 */
	static final int PER_SECTION = 4;
	/**
	 * The margin of the test of facing, in blocks, and how much more it grows for each block of distance ({@link #seen}): for
	 * the eye's being a little off the camera's place (the view bobbing as the player walks shifts the projection by a
	 * tenth of a block or so), and for the rasteriser's rounding, which may take a face seen edge-on from just behind for
	 * one seen from just in front.
	 */
	static final float FACING_MARGIN = 1, FACING_SLOPE = 0.02f;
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

	/** How many rings a pass's sections are put in: the view's two passes and the sun's maps use them all, a light's pictures the first. */
	static int ringsOf(int pass) {
		return pass < ORDERED_PASSES ? RINGS : 1;
	}

	/**
	 * Which ring a box is in for a sun map, by how far along the light from the camera (at the origin) its point nearest the
	 * sun is; {@code light} is towards the sun (uSunDirection). The same as cull/sections.comp's sunRing, for the tests.
	 */
	static int sunRing(float lowX, float lowY, float lowZ, float highX, float highY, float highZ, float lightX, float lightY, float lightZ) {
		float away = -((lightX >= 0 ? highX : lowX) * lightX + (lightY >= 0 ? highY : lowY) * lightY + (lightZ >= 0 ? highZ : lowZ) * lightZ);
		return away < SUN_RING_NEAR ? 0 : away < SUN_RING_FAR ? 1 : 2;
	}

	/**
	 * Which groups of quads can face the sun in its maps, a bit for each group; {@code light} is towards the sun. A map looks
	 * along the light with no perspective, its rows and columns square to the light (SunShadowMaps: turned about it, which
	 * turns no quad's winding), so a quad of the group facing +x is wound to face the map, and is drawn, only while the light
	 * has some +x in it; the group of others always. The margin is {@link #seen}'s with the camera as far off as the sun:
	 * a block and {@link #FACING_SLOPE} more for each block away is FACING_SLOPE of the way round, so a group is left out
	 * only when the light comes from behind its faces by more than that. The same as cull/sections.comp's sunSeen, for the
	 * tests.
	 */
	static int sunSeen(float lightX, float lightY, float lightZ) {
		float length = (float) Math.sqrt(lightX * lightX + lightY * lightY + lightZ * lightZ);
		float x = lightX / length, y = lightY / length, z = lightZ / length;
		int groups = 1 << QuadGroups.OTHER;
		if (x > -FACING_SLOPE)
			groups |= 1 << QuadGroups.PLUS_X;
		if (x < FACING_SLOPE)
			groups |= 1 << QuadGroups.MINUS_X;
		if (y > -FACING_SLOPE)
			groups |= 1 << QuadGroups.PLUS_Y;
		if (y < FACING_SLOPE)
			groups |= 1 << QuadGroups.MINUS_Y;
		if (z > -FACING_SLOPE)
			groups |= 1 << QuadGroups.PLUS_Z;
		if (z < FACING_SLOPE)
			groups |= 1 << QuadGroups.MINUS_Z;
		return groups;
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

	/**
	 * The room to keep for something that holds {@code wanted} now, with {@code room} made: more when it outgrows it, and
	 * less only once it has fallen to a quarter of it or below (review TR10: the lists and the mesh buffers' share of them
	 * only ever grew, holding the largest world visited for the session), so that a world shrinking and growing a little
	 * does not have them made again and again. Both are powers of two in use.
	 */
	static int roomFor(int room, int wanted) {
		return wanted > room || wanted * 4 <= room ? wanted : room;
	}

	/**
	 * Which groups of quads (mesh.QuadGroups) can face the camera, at the origin, a bit for each group, when all of a
	 * section's quads lie in the box: the group facing +x only if the camera is on the +x side of the box's least x, give
	 * or take the margin, and so on; the group of others always. The same as cull/sections.comp's seen, for the tests.
	 */
	static int seen(float lowX, float lowY, float lowZ, float highX, float highY, float highZ) {
		float x = Math.max(lowX, Math.min(0, highX)), y = Math.max(lowY, Math.min(0, highY)), z = Math.max(lowZ, Math.min(0, highZ));
		float margin = FACING_MARGIN + FACING_SLOPE * (float) Math.sqrt(x * x + y * y + z * z);
		int groups = 1 << QuadGroups.OTHER;
		if (lowX < margin)
			groups |= 1 << QuadGroups.PLUS_X;
		if (highX > -margin)
			groups |= 1 << QuadGroups.MINUS_X;
		if (lowY < margin)
			groups |= 1 << QuadGroups.PLUS_Y;
		if (highY > -margin)
			groups |= 1 << QuadGroups.MINUS_Y;
		if (lowZ < margin)
			groups |= 1 << QuadGroups.PLUS_Z;
		if (highZ > -margin)
			groups |= 1 << QuadGroups.MINUS_Z;
		return groups;
	}

	/**
	 * The commands cull/sections.comp's drawKind writes for one kind's quads of a section, as pairs of first quad and count:
	 * the quads from {@code first} to {@code lead} always, then seven groups, group g ending at {@code ends[at + g]} (the
	 * last at {@code last}), each run of wanted groups side by side by one command, a group with no quads taken as wanted.
	 * The same as the shader's, for the tests.
	 */
	static java.util.List<int[]> commands(int[] ends, int at, int first, int lead, int last, int wanted) {
		java.util.List<int[]> commands = new java.util.ArrayList<>();
		boolean open = lead > first;
		int from = first, start = lead;
		for (int g = 0; g < QuadGroups.COUNT; g++) {
			int end = g + 1 < QuadGroups.COUNT ? Math.max(start, Math.min(last, ends[at + g])) : last;
			if ((wanted >> g & 1) != 0 || end == start) {
				if (!open)
					from = start;
				open = true;
			} else if (open) {
				if (start > from)
					commands.add(new int[] {from, start - from});
				open = false;
			}
			start = end;
		}
		if (open && last > from)
			commands.add(new int[] {from, last - from});
		return commands;
	}

	/** The defines cull/sections.comp is built with (public for the tests of other packages that build it). */
	public static Map<String, String> defines() {
		Map<String, String> defines = new HashMap<>();
		defines.put("PASSES", PASSES + "u");
		defines.put("KINDS", KINDS + "u");
		defines.put("RINGS", RINGS + "u");
		defines.put("RING_NEAR", Float.toString(RING_NEAR));
		defines.put("RING_FAR", Float.toString(RING_FAR));
		defines.put("SUN_RING_NEAR", Float.toString(SUN_RING_NEAR));
		defines.put("SUN_RING_FAR", Float.toString(SUN_RING_FAR));
		defines.put("ORDERED_PASSES", ORDERED_PASSES + "u");
		defines.put("GROUPS", QuadGroups.COUNT + "u");
		defines.put("GROUP_PLUS_X", QuadGroups.PLUS_X + "u");
		defines.put("GROUP_PLUS_Y", QuadGroups.PLUS_Y + "u");
		defines.put("GROUP_PLUS_Z", QuadGroups.PLUS_Z + "u");
		defines.put("GROUP_OTHER", QuadGroups.OTHER + "u");
		defines.put("GROUP_MINUS_Z", QuadGroups.MINUS_Z + "u");
		defines.put("GROUP_MINUS_Y", QuadGroups.MINUS_Y + "u");
		defines.put("GROUP_MINUS_X", QuadGroups.MINUS_X + "u");
		defines.put("FACING_MARGIN", Float.toString(FACING_MARGIN));
		defines.put("FACING_SLOPE", Float.toString(FACING_SLOPE));
		return defines;
	}
}
