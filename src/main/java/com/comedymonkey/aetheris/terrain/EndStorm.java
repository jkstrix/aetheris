package com.comedymonkey.aetheris.terrain;

/**
 * The storm over the End's main island (work list O6, E4 and E5; docs/analysis/2026-12-03-end-atmosphere-plan.md): when and
 * where its bolts strike, and how bright each one's flash is as it goes. Nothing here is random from frame to frame: a bolt
 * is a sum of the game's time alone, so everyone in a world at the same time sees the same bolts, and a still with the
 * game's clock held (-Daetheris.devClock) is the same from one run to the next. Nothing here touches the world: a bolt is a
 * picture and a sound, never a strike.
 * <p>
 * Comfort and safety (the plan's section of that name, built in): each flash brightens over {@link #RISE} seconds, several
 * frames at any frame rate and never one, and fades smoothly after. How often (the owner, 2026-12-04: "needs to average one
 * a minute so it doesn't annoy people"): time is cut into slots of a minute, and each slot has exactly one bolt, at a moment
 * drawn from the middle four fifths of it, so there is one a minute on average and never two within twelve seconds. Bolts
 * are struck only during the dragon fight (integration.EndLook).
 */
public final class EndStorm {
	/** The storm's floor and roof, as heights in the world: high above the island and its pillars (the tallest reach about 104). */
	public static final float LOW = 255, HIGH = 335;
	/** How far from the island's centre (0, 0) its bolts strike, at most, in blocks. */
	public static final float RADIUS = 380;
	/** A slot of time, in seconds: exactly one bolt strikes in each. */
	public static final double SLOT = 60;
	/** The share of a slot at each end in which its bolt never strikes: so two bolts are at least twice this many slots apart. */
	static final double MARGIN = 0.1;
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

	/** The bolt of a slot of time. */
	static Bolt bolt(long slot) {
		long h = mixed(slot);
		double start = slot * SLOT + (MARGIN + unit(h, 1) * (1 - 2 * MARGIN)) * SLOT;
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

	/** The brightest bolt now, at this many seconds of the game's time; null for none. */
	public static Lit lit(double seconds) {
		long slot = (long) Math.floor(seconds / SLOT);
		Lit best = null;
		for (long s = slot; s > slot - SLOTS_BACK; s--) {
			Bolt bolt = bolt(s);
			float brightness = envelope(seconds - bolt.start()) * bolt.peak();
			if (brightness > 0 && (best == null || brightness > best.brightness()))
				best = new Lit(bolt, brightness);
		}
		return best;
	}

	/** The newest bolt to have struck by this many seconds, among the last few slots; null for none. */
	public static Bolt newest(double seconds) {
		long slot = (long) Math.floor(seconds / SLOT);
		for (long s = slot; s > slot - SLOTS_BACK; s--) {
			Bolt bolt = bolt(s);
			if (bolt.start() <= seconds)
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
