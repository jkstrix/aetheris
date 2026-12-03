package com.comedymonkey.aetheris.far.render;

import com.comedymonkey.aetheris.far.FarTileKey;

/**
 * Which level of detail far terrain is drawn at, by distance from the camera.
 * <p>
 * Level 0 (a column a block wide) is drawn out to the detail distance, level 1 to twice that, level 2 to four times,
 * and so on until the reach is covered; the last level goes on to the reach. So a column is never much smaller on the
 * screen than at the far edge of level 0, and never more than twice that size. Each level but the last is also drawn
 * through a band beyond its own distance, in which it and the next are dissolved into one another.
 * <p>
 * Distances are over the ground. With a lift (review FAR16), the camera is taken to be that many blocks above the
 * highest ground near it, and each level is drawn only out to where the ground is as far from the camera, in a straight
 * line, as that level's distance: the same rule, a column never smaller on the screen than at the edge of level 0, kept
 * from the air. Each ring is made no narrower than half what it is on the ground (a level at most one coarser).
 *
 * @param detail how far level 0 is drawn, in blocks
 * @param reach  how far anything is drawn, in blocks
 * @param lift   how far the camera is above the highest ground near it, in blocks; 0 for distances over the ground alone
 */
public record FarRings(int detail, int reach, int lift) {
	/** The width of the band in which two levels are both drawn, as a share of the distance at which it begins. */
	public static final double BAND = 0.15;
	/** Patches are asked for this many blocks before they are needed, so that they are there when they are. */
	private static final double EARLY = 24;

	public FarRings {
		if (detail < 16 || reach < 0 || lift < 0)
			throw new IllegalArgumentException("detail " + detail + ", reach " + reach + ", lift " + lift);
	}

	/** Rings by distance over the ground alone. */
	public FarRings(int detail, int reach) {
		this(detail, reach, 0);
	}

	/** The coarsest level drawn as a ring of its own. */
	public int top() {
		int level = 0;
		while (level < FarTileKey.MAX_LEVEL && takeover(level) < reach)
			level++;
		return level;
	}

	/** The coarsest level asked for at all: one above the top, to lie under the rest while they arrive. */
	public int fallbackTop() {
		return Math.min(FarTileKey.MAX_LEVEL, top() + 1);
	}

	/** The distance at which the level above takes over from this one. */
	public float takeover(int level) {
		float ground = (float) detail * (1 << level);
		if (lift == 0)
			return ground;
		double squared = (double) ground * ground - (double) lift * lift;
		return (float) Math.max(Math.sqrt(Math.max(squared, 0)), ground * 0.5);
	}

	/** How far out patches of a level are wanted. */
	public double loadOuter(int level) {
		return Math.min(reach, level >= top() ? reach : takeover(level) * (1 + BAND)) + EARLY;
	}

	/**
	 * Whether the patch of a level whose least corner is at a place is wanted for that level's ring, seen from the camera.
	 */
	public boolean wants(int level, double cameraX, double cameraZ, double patchX, double patchZ) {
		double size = FarMesher.COLUMNS << level;
		if (nearest(cameraX, cameraZ, patchX, patchZ, size) >= loadOuter(level))
			return false;
		return level == 0 || farthest(cameraX, cameraZ, patchX, patchZ, size) > takeover(level - 1) - EARLY;
	}

	/** How far it is over the ground from a point to the nearest point of a square. */
	public static double nearest(double fromX, double fromZ, double x, double z, double size) {
		double dx = Math.max(Math.max(x - fromX, fromX - x - size), 0), dz = Math.max(Math.max(z - fromZ, fromZ - z - size), 0);
		return Math.sqrt(dx * dx + dz * dz);
	}

	/** And to its farthest corner. */
	public static double farthest(double fromX, double fromZ, double x, double z, double size) {
		double dx = Math.max(Math.abs(x - fromX), Math.abs(x + size - fromX)), dz = Math.max(Math.abs(z - fromZ), Math.abs(z + size - fromZ));
		return Math.sqrt(dx * dx + dz * dz);
	}
}
