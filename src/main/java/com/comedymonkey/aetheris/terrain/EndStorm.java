package com.comedymonkey.aetheris.terrain;

/**
 * The storm over the End's main island (work list O6, E4 and E5; docs/analysis/2026-12-03-end-atmosphere-plan.md): when and
 * where its bolts strike, and how bright each one's flash is as it goes. Nothing here is random from frame to frame: a bolt
 * is a sum of the game's time alone, so everyone in a world at the same time sees the same bolts, and a still with the
 * game's clock held (-Daetheris.devClock) is the same from one run to the next. Nothing here touches the world: a bolt is a
 * picture and a sound, never a strike.
 * <p>
 * Comfort and safety (the plan's section of that name, built in): time is cut into slots of half a second, and a slot has
 * at most one bolt, so there are never more than two flashes a second; each flash brightens over {@link #RISE} seconds,
 * several frames at any frame rate and never one, and fades smoothly after.
 */
public final class EndStorm {
	/** The storm's floor and roof, as heights in the world: high above the island and its pillars (the tallest reach about 104). */
	public static final float LOW = 255, HIGH = 335;
	/** How far from the island's centre (0, 0) its bolts strike, at most, in blocks. */
	public static final float RADIUS = 380;
	/** A slot of time, in seconds: at most one bolt strikes in each. */
	public static final double SLOT = 0.5;
	/** How long a flash takes to brighten, how quickly it fades after (its light falling by e in this long), and when it is gone. */
	public static final double RISE = 0.09, FADE = 0.30, GONE = 1.5;
	/** How many slots back a flash may still be bright from. */
	private static final int SLOTS_BACK = (int) Math.ceil(GONE / SLOT) + 1;

	private EndStorm() {}

	/**
	 * One bolt: when it strikes (seconds of the game's time), where in the storm (in the world), how bright at the most (0 to
	 * 1), its own number for its shape (0 to 1), and whether it reaches down out of the cloud.
	 */
	public record Bolt(double start, float x, float y, float z, float peak, float seed, boolean reachesDown) {}

	/** A bolt and how brightly it is lit now, 0 to 1 (its peak and its flash's rise and fall together). */
	public record Lit(Bolt bolt, float brightness) {}

	/**
	 * The chance of a bolt in a slot, by the storm's mood: 0 brooding (the dragon dead: about one every ten seconds), 1 at its
	 * wildest (the fight: more than one a second on average, never more than two).
	 */
	static double chance(float mood) {
		double m = Math.max(0, Math.min(1, mood));
		return 0.05 + 0.55 * m * m;
	}

	/** The bolt of a slot of time at this mood, or null for none. */
	static Bolt bolt(long slot, float mood) {
		long h = mixed(slot);
		if (unit(h, 0) >= chance(mood))
			return null;
		double start = slot * SLOT + unit(h, 1) * SLOT * 0.7;
		double angle = unit(h, 2) * Math.PI * 2, radius = RADIUS * Math.sqrt(unit(h, 3));
		float y = (float) (LOW + unit(h, 4) * (HIGH - LOW) * 0.5);
		return new Bolt(start, (float) (Math.cos(angle) * radius), y, (float) (Math.sin(angle) * radius), (float) (0.55 + 0.45 * unit(h, 5)), (float) unit(h, 6),
			unit(h, 7) < 0.35);
	}

	/** How bright a flash is {@code since} seconds after its bolt struck, 0 to 1: up smoothly over RISE, then down. */
	public static float envelope(double since) {
		if (since < 0 || since > GONE)
			return 0;
		if (since < RISE) {
			double s = since / RISE;
			return (float) (s * s * (3 - 2 * s));
		}
		// (eased to nought by GONE, so it ends without a step)
		double left = 1 - (since - RISE) / (GONE - RISE);
		return (float) (Math.exp(-(since - RISE) / FADE) * Math.min(1, left * 4));
	}

	/** The brightest bolt now, at this many seconds of the game's time and this mood; null for none. */
	public static Lit lit(double seconds, float mood) {
		long slot = (long) Math.floor(seconds / SLOT);
		Lit best = null;
		for (long s = slot; s > slot - SLOTS_BACK; s--) {
			Bolt bolt = bolt(s, mood);
			if (bolt == null)
				continue;
			float brightness = envelope(seconds - bolt.start()) * bolt.peak();
			if (brightness > 0 && (best == null || brightness > best.brightness()))
				best = new Lit(bolt, brightness);
		}
		return best;
	}

	/** The newest bolt to have struck by this many seconds, among the last few slots; null for none. */
	public static Bolt newest(double seconds, float mood) {
		long slot = (long) Math.floor(seconds / SLOT);
		for (long s = slot; s > slot - SLOTS_BACK; s--) {
			Bolt bolt = bolt(s, mood);
			if (bolt != null && bolt.start() <= seconds)
				return bolt;
		}
		return null;
	}

	/** A slot's number stirred (SplitMix64's finish), so that neighbouring slots have nothing to do with each other. */
	private static long mixed(long slot) {
		long z = slot * 0x9E3779B97F4A7C15L + 0x632BE59BD9B4E019L;
		z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
		z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
		return z ^ (z >>> 31);
	}

	/** The {@code which}th number from 0 to 1 drawn from a slot's stirred number. */
	private static double unit(long mixed, int which) {
		long z = mixed + which * 0x9E3779B97F4A7C15L;
		z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
		z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
		z ^= z >>> 31;
		return (z >>> 11) * 0x1.0p-53;
	}
}
