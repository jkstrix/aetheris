package com.comedymonkey.aetheris.terrain;

/**
 * Light sources from outside the engine that the game's light levels know nothing of, such as another mod's dynamic
 * lights (compat.veil.VeilLights reads Veil's): how they are written for {@link TerrainRenderer#setAddedLights}, seven
 * numbers each, and read back.
 * <p>
 * The seven numbers are those every light the lighting pass is given has: where it is in the world (x, y, z), how far it
 * reaches in blocks, and red, green and blue. What sets an added light apart rides in the colour, as the terrain's own
 * lights carry their marks (integration.terrain.McTerrainSource): the whole part of blue, in steps of {@link #STEP}, is
 * a number of marks, and an added light's are {@link #ADDED} or more, which no light-giving block's reach (theirs are 0
 * to 126). Above {@link #ADDED}:
 * <ul>
 * <li>{@link #SHADOWLESS}: terrain does not stop its light (the light's maker asked for none to; it takes no shadow
 * pictures and its rays are not read);</li>
 * <li>{@link #SHARED}: something else, Veil, also draws this light on what the game and other mods draw, so the pass
 * that relights those pixels must leave it out;</li>
 * <li>{@link #CONE} times a number from 0 to {@link #MOST_CONE}: 0 for a light that shines all round; otherwise a light
 * that shines one way, fading to nothing at that number's share of a full turn from that way. The way is then in the
 * whole parts of red and green, in steps of {@link #STEP}, as a direction folded onto an octahedron and each of its two
 * numbers counted in {@link #WAY_STEPS} steps from -1 to 1.</li>
 * </ul>
 * lib/lighting.glsl (directBlockLight) takes the numbers apart again; the two must agree. The colour itself is light as
 * the engine adds it, linear, and is held below {@link #MOST_COLOUR} so it cannot reach into the marks.
 */
public final class AddedLights {
	/** How many numbers each light takes. */
	public static final int NUMBERS = 7;
	/** The steps the marks and the way are counted in, above the colour (McTerrainSource.AIM_STEP is the same). */
	static final double STEP = 8;
	/** The marks every added light has at least. */
	static final int ADDED = 128;
	/** Added to the marks of a light whose light terrain does not stop. */
	static final int SHADOWLESS = 1;
	/** Added to the marks of a light that something else also draws on what the game and other mods draw. */
	static final int SHARED = 2;
	/** The marks of a light that shines one way go up by this much for each step of its spread. */
	static final int CONE = 4;
	/** A spread of a full turn, in the steps the marks count it in. */
	static final int MOST_CONE = 255;
	/** How many steps each of the way's two numbers is counted in. */
	static final int WAY_STEPS = 255;
	/** The strongest a light's colour may be, in each of red, green and blue. */
	public static final double MOST_COLOUR = 7.99;

	private AddedLights() {}

	/**
	 * Writes a light that shines all round.
	 *
	 * @param into     where to write it: seven numbers from {@code at}
	 * @param reach    how far its light goes, in blocks: none at all at this distance and beyond
	 * @param red      its colour, as linear light added to what the surface receives; held to 0 to {@link #MOST_COLOUR}
	 * @param shadowed whether terrain stops its light
	 * @param shared   whether something else also draws it on what the game and other mods draw
	 * @return whether it was written: a light that is nowhere (not a finite place), reaches nowhere or has no number for a
	 *         colour is not
	 */
	public static boolean point(double[] into, int at, double x, double y, double z, double reach, double red, double green, double blue, boolean shadowed,
		boolean shared) {
		if (!usable(x, y, z, reach, red, green, blue))
			return false;
		write(into, at, x, y, z, reach, red, green, blue, marks(shadowed, shared, 0), 0, 0);
		return true;
	}

	/**
	 * Writes a light that shines one way: full along that way, fading to nothing at {@code spread} from it.
	 *
	 * @param wayX   the way it shines, any length but 0 (one of no length is written as a light that shines all round)
	 * @param spread how far from that way its light reaches, in radians, more than 0 and at most a full turn (more is
	 *               taken as a full turn)
	 * @return as {@link #point}, and also not written for a spread that is not more than 0
	 */
	public static boolean spot(double[] into, int at, double x, double y, double z, double reach, double red, double green, double blue, boolean shadowed,
		boolean shared, double wayX, double wayY, double wayZ, double spread) {
		if (!usable(x, y, z, reach, red, green, blue) || !(spread > 0))
			return false;
		double length = Math.sqrt(wayX * wayX + wayY * wayY + wayZ * wayZ);
		if (!(length > 1.0e-9) || !Double.isFinite(length)) {
			write(into, at, x, y, z, reach, red, green, blue, marks(shadowed, shared, 0), 0, 0);
			return true;
		}
		int cone = (int) Math.max(1, Math.min(MOST_CONE, Math.round(spread / (2 * Math.PI) * MOST_CONE)));
		double[] folded = fold(wayX / length, wayY / length, wayZ / length);
		write(into, at, x, y, z, reach, red, green, blue, marks(shadowed, shared, cone), steps(folded[0]), steps(folded[1]));
		return true;
	}

	private static boolean usable(double x, double y, double z, double reach, double red, double green, double blue) {
		return Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z) && reach > 0 && Double.isFinite(reach) && !Double.isNaN(red)
			&& !Double.isNaN(green) && !Double.isNaN(blue);
	}

	private static int marks(boolean shadowed, boolean shared, int cone) {
		return ADDED + (shadowed ? 0 : SHADOWLESS) + (shared ? SHARED : 0) + CONE * cone;
	}

	private static void write(double[] into, int at, double x, double y, double z, double reach, double red, double green, double blue, int marks, int across,
		int up) {
		into[at] = x;
		into[at + 1] = y;
		into[at + 2] = z;
		into[at + 3] = reach;
		into[at + 4] = colour(red) + STEP * across;
		into[at + 5] = colour(green) + STEP * up;
		into[at + 6] = colour(blue) + STEP * marks;
	}

	private static double colour(double channel) {
		return Math.max(0, Math.min(MOST_COLOUR, channel));
	}

	/** A direction of length 1 folded onto an octahedron: two numbers from -1 to 1 (lib/lighting.glsl unfolds it). */
	static double[] fold(double x, double y, double z) {
		double sum = Math.abs(x) + Math.abs(y) + Math.abs(z);
		double u = x / sum, v = y / sum;
		if (z < 0) {
			double foldedU = (1 - Math.abs(v)) * (u >= 0 ? 1 : -1), foldedV = (1 - Math.abs(u)) * (v >= 0 ? 1 : -1);
			u = foldedU;
			v = foldedV;
		}
		return new double[] {u, v};
	}

	/** A direction folded by {@link #fold} unfolded again, of length 1: what the shader does. */
	static double[] unfold(double u, double v) {
		double x = u, y = v, z = 1 - Math.abs(u) - Math.abs(v);
		double t = Math.max(-z, 0);
		x += x >= 0 ? -t : t;
		y += y >= 0 ? -t : t;
		double length = Math.sqrt(x * x + y * y + z * z);
		return new double[] {x / length, y / length, z / length};
	}

	private static int steps(double folded) {
		return (int) Math.max(0, Math.min(WAY_STEPS, Math.round((folded * 0.5 + 0.5) * WAY_STEPS)));
	}

	/** The marks a light's blue carries (0 to 126 for a light-giving block's, {@link #ADDED} and up for an added light's). */
	static int marks(double blue) {
		return (int) Math.floor(blue / STEP);
	}

	/** Whether a light, by its blue, is an added light. */
	public static boolean isAdded(double blue) {
		return marks(blue) >= ADDED;
	}

	/** Whether a light, by its blue, is an added light whose light terrain does not stop. */
	static boolean shadowless(double blue) {
		int marks = marks(blue);
		return marks >= ADDED && ((marks - ADDED) & SHADOWLESS) != 0;
	}
}
