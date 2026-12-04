package com.comedymonkey.aetheris.integration;

import java.util.Arrays;

import com.comedymonkey.aetheris.terrain.AddedLights;

/**
 * Light from light-giving blocks lying on the ground as items, and held in item frames (a torch dropped in a cave, a sea
 * lantern thrown on the floor, a lantern on the wall in a glow item frame): which of them are given to the renderer as
 * light sources, each frame. The game gives such an item no light; here each is one of the lights the lighting chooses
 * among, as a glow squid is (CreatureLights), lighting terrain, creatures and the haze, with shadows. It is drawing only:
 * the game's light levels, and so mob spawning and everything else in play, are not touched.
 * <p>
 * Many items must not cost much nor crowd out the world's own lamps, so of the items in range each frame:
 * <ul>
 * <li>those whose light cannot reach anything in view are left out ({@link #inView});</li>
 * <li>items in a pile (within {@link #PILE} of one already chosen) are one light, as bright as the brightest of them: the
 * game's light levels do not add up either, and forty torches thrown in a heap are not forty lights;</li>
 * <li>the nearest are chosen, measured to the edge of each light's reach (a lantern whose light the camera stands in
 * before a torch farther off), and no more than {@link #MOST} of them;</li>
 * <li>the renderer is told only when what was chosen has changed ({@link #changed}): an item lying still gives the same
 * light every frame, and the renderer chooses all its lights again each time it is told.</li>
 * </ul>
 * Nothing is made while choosing: the candidates' arrays are kept and used again.
 * <p>
 * Part of the engine's light sources. On by default since the owner saw it (2026-12-03: "Looks good", "Yes, all on");
 * the setting Item Lights (AetherisConfig.ITEM_LIGHTS) switches it, and {@code -Daetheris.itemLights=false} still turns it off.
 */
final class ItemLights {
	/** {@code -Daetheris.itemLights=false}, which turns item lights off whatever the setting says. Read once. */
	private static final boolean HELD_OFF = "false".equals(System.getProperty("aetheris.itemLights"));

	/** Whether light-giving items on the ground and in item frames give light: the setting (AetherisConfig.ITEM_LIGHTS). */
	static boolean on() {
		return !HELD_OFF && AetherisConfig.SPEC.isLoaded() && AetherisConfig.ITEM_LIGHTS.get();
	}
	/** The most item lights given at once, of the 64 the lighting chooses among. */
	static final int MOST = 24;
	/** Items closer than this to a light already chosen, in blocks, are part of it. */
	static final double PILE = 1.0;
	/** The most items looked at in a frame; past that, the rest are passed over (a thousand light-giving items in range). */
	static final int MOST_LOOKED_AT = 1024;

	private final double[] x = new double[MOST_LOOKED_AT], y = new double[MOST_LOOKED_AT], z = new double[MOST_LOOKED_AT],
		reach = new double[MOST_LOOKED_AT], red = new double[MOST_LOOKED_AT], green = new double[MOST_LOOKED_AT], blue = new double[MOST_LOOKED_AT];
	/** Each candidate's place in the order: how far it is (to the edge of its reach), with its number in the low bits. */
	private final long[] order = new long[MOST_LOOKED_AT];
	private int count;
	/** The lights chosen, as they are given: where each is chosen into its place, how bright it is made by its pile. */
	private final double[] chosenReach = new double[MOST];
	private final int[] chosenFrom = new int[MOST];
	/** What was last given, to tell whether it has changed. */
	private double[] given = new double[0];

	/** Starts a frame's choosing. */
	void clear() {
		count = 0;
	}

	/** How many items were looked at this frame. */
	int lookedAt() {
		return count;
	}

	/**
	 * Offers an item's light: where it is (and how far from the camera, to the edge of its reach, which may be less
	 * than 0 where the camera is in its light), how far it reaches and its colour, as {@link AddedLights#point} takes
	 * them. False once {@link #MOST_LOOKED_AT} have been offered.
	 */
	boolean offer(double x, double y, double z, double away, double reach, double red, double green, double blue) {
		if (count == MOST_LOOKED_AT || !Double.isFinite(away))
			return false;
		this.x[count] = x;
		this.y[count] = y;
		this.z[count] = z;
		this.reach[count] = reach;
		this.red[count] = red;
		this.green[count] = green;
		this.blue[count] = blue;
		// (in 1024ths of a block, from 64 blocks inside the light: far past anything in range; the number in the low ten bits)
		long distance = Math.max(0, Math.min((1L << 40) - 1, Math.round((away + 64) * 1024)));
		order[count] = distance << 10 | count;
		count++;
		return true;
	}

	/**
	 * Chooses among this frame's offers and writes them as added lights into {@code into} from light {@code at} on.
	 *
	 * @return how many lights were written
	 */
	int choose(double[] into, int at) {
		Arrays.sort(order, 0, count);
		int chosen = 0;
		for (int i = 0; i < count; i++) {
			int one = (int) (order[i] & 1023);
			int pile = -1;
			for (int c = 0; c < chosen && pile < 0; c++) {
				int other = chosenFrom[c];
				double dx = x[one] - x[other], dy = y[one] - y[other], dz = z[one] - z[other];
				if (dx * dx + dy * dy + dz * dz < PILE * PILE)
					pile = c;
			}
			if (pile >= 0) {
				// (part of a pile already chosen, where it is: the pile is as bright as its brightest)
				if (reach[one] > chosenReach[pile]) {
					chosenReach[pile] = reach[one];
					int place = (at + pile) * AddedLights.NUMBERS;
					AddedLights.point(into, place, into[place], into[place + 1], into[place + 2], reach[one], red[one], green[one], blue[one], true, false);
				}
				continue;
			}
			if (chosen == MOST)
				continue;
			if (!AddedLights.point(into, (at + chosen) * AddedLights.NUMBERS, x[one], y[one], z[one], reach[one], red[one], green[one], blue[one], true, false))
				continue;
			chosenFrom[chosen] = one;
			chosenReach[chosen] = reach[one];
			chosen++;
		}
		return chosen;
	}

	/**
	 * Whether {@code lights} (the first {@code numbers} of them) differ from what was given last time this was asked; and
	 * remembers them as given.
	 */
	boolean changed(double[] lights, int numbers) {
		if (Arrays.equals(lights, 0, numbers, given, 0, given.length))
			return false;
		given = Arrays.copyOf(lights, numbers);
		return true;
	}

	/**
	 * Whether a light could fall on anything in view: its reach round it touches the cone the camera sees, of half the
	 * angle {@code halfView} (radians, from the middle of the view to its corners) round the way it looks.
	 *
	 * @param dx   where the light is, from the camera
	 * @param look the way the camera looks, of length 1
	 */
	static boolean inView(double dx, double dy, double dz, double reach, double lookX, double lookY, double lookZ, double halfView) {
		double distance = Math.sqrt(dx * dx + dy * dy + dz * dz);
		if (distance <= reach)
			return true;
		double widest = halfView + Math.asin(reach / distance);
		if (widest >= Math.PI)
			return true;
		return (dx * lookX + dy * lookY + dz * lookZ) / distance >= Math.cos(widest);
	}

	/**
	 * Half the angle the camera sees, from the middle of the view to a corner, in radians: from its field of view up and
	 * down (degrees) and the screen's width over its height, with a little to spare for the field of view's changes
	 * (sprinting, a spyglass's drawing in).
	 */
	static double halfView(double fieldOfView, double aspect) {
		double up = Math.tan(Math.toRadians(fieldOfView) / 2);
		return Math.min(Math.PI, Math.atan(up * Math.sqrt(1 + aspect * aspect)) + Math.toRadians(10));
	}
}
