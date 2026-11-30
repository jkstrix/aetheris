package com.comedymonkey.aetheris.crossing;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Everything in the crossing that happens over time rather than over the screen (docs/phases/16-the-portal-crossing.md):
 * the angles the tear has turned through, how far its depth has rushed outward, the heartbeat, which bolts of lightning
 * are alive and the flashes. shaders/crossing/crossing.frag draws what this says; what it all looks like is decided
 * there. This is moved on once a frame by the game's time, so a paused game holds still and a recording made at a fixed
 * step of game time comes out the same however fast it is made.
 * <p>
 * Why here and not in the shader: the turning and the rush must be added up over time (a speed that grows with the
 * strength, multiplied by the time, would whip the pattern round each time the strength changed), and the flashes must
 * be rationed over the whole screen, which only works where every bolt and heartbeat is known at once. That ration is
 * the promise to people who must not be shown fast flashing: a flash over the whole screen starts at most once in
 * {@link #FLASH_GAP} of game time, so never more than three times a second, and each has faded to nothing before the
 * next may start ({@link #FLASH_LENGTH}). Bolts themselves are thin lines and may come faster. With the game's Hide
 * Lightning Flashes on there are no bolts and no flashes at all, and the heartbeat is not quickened.
 * <p>
 * Bolts are chosen as the brief asks: the crossing's own clock in short steps ({@link #BOLT_STEP}), each step hashed
 * with a number of this crossing's own, so they differ every time and do not depend on the frame rate.
 * <p>
 * No game classes here. Render thread only.
 */
public final class CrossingTimeline {
	/** The most bolts alive at once: shaders/crossing/crossing.frag's MOST_BOLTS, which must be the same. */
	public static final int MOST_BOLTS = 8;
	/** The small whirlpools in the tear: shaders/crossing/crossing.frag's VORTICES, which must be the same. */
	public static final int VORTICES = 4;
	/**
	 * The first layer's angle is brought back by this much now and then, so that it never grows past what a float holds
	 * well: a thousand whole turns, so that every layer whose speed is the first's times a number of two decimal places
	 * comes back to where it was (the shader's turning speeds are such numbers).
	 */
	public static final double TURN_WRAP = 2 * Math.PI * 1000;
	/** Likewise for the rush: the depth's stars repeat after this much of it (shaders/crossing/crossing.frag's RUSH_WRAP). */
	public static final float RUSH_WRAP = 4096;

	// ---- the heartbeat
	/** The portal's own heartbeat, beats a second (lib/rift.glsl's riftBeat: 54 in 180 seconds). */
	static final float BEAT_RATE = 54f / 180f;
	/** How much faster it beats at the full crossing: 1 + this times the strength, so three times at 1. */
	static final float BEAT_QUICKENS = 2;

	// ---- the turning and the rush
	/** How fast the tear's first layer turns, radians a second, at the start: the portal's own skin's turn (6 in 180 seconds). */
	static final float TURN_SLOWEST = (float) (2 * Math.PI * 6 / 180);
	/** And at the full crossing; between the two by the strength to this power. */
	static final float TURN_FASTEST = 3.2f, TURN_CURVE = 1.5f;
	/** How fast the depth behind the tear rushes outward at the full crossing, in its own measure a second, and its curve. */
	static final float RUSH_FASTEST = 1.6f, RUSH_CURVE = 2;

	// ---- bolts
	/** The step the crossing's clock is cut into for choosing bolts, seconds. */
	static final float BOLT_STEP = 1 / 40f;
	/** No bolts below this strength; above it, up to this many a second at the full crossing, by the strength to this power. */
	static final float BOLTS_FROM = 0.15f, BOLTS_A_SECOND = 14, BOLT_CURVE = 1.5f;
	/** In the last half second going in (from this strength) and between the worlds, this many times as many. */
	static final float FINALE_FROM = 0.875f, FINALE_BOLTS = 1.5f;
	/** Arriving, this share as many ("a few"), and this many at once as the arrival starts. */
	static final float ARRIVING_BOLTS = 0.35f;
	static final int ARRIVAL_BURST = 3;
	/** How long a bolt lives, seconds: a few frames. */
	static final float BOLT_SHORTEST = 0.07f, BOLT_LONGEST = 0.18f;
	/** How often a bolt restrikes while it lives, seconds: its brightness is chosen again at each. */
	static final float RESTRIKE = 1 / 60f;
	/** The share of bolts that leap between two whirlpools; the rest go outward from the rim of the opening. */
	static final float BETWEEN_WHIRLPOOLS = 0.3f;
	/**
	 * How often each colour is chosen: white-violet, hot magenta, electric blue-violet, red-orange, and now and then a
	 * sickly green, as a shock. The colours themselves are the shader's (BOLT_COLOURS), by these places.
	 */
	static final float[] COLOUR_ODDS = {0.30f, 0.25f, 0.25f, 0.17f, 0.03f};
	/** The shader's colour for the heartbeat's flash, after the bolts' five. */
	static final int HEARTBEAT_COLOUR = 5;

	// ---- flashes over the whole screen
	/** The least time from the start of one flash to the start of the next, seconds: more than a third of a second. */
	public static final float FLASH_GAP = 0.34f;
	/** How long a flash takes to fade to nothing, seconds; less than the gap, so one has gone before the next. */
	public static final float FLASH_LENGTH = 0.22f;
	/** How strong a flash is at its start, before the owner's multiplier: a heartbeat's (times the strength, from BEAT_FLASH_FROM), a bolt's, the finale's, the arrival's. */
	static final float BEAT_FLASH = 0.45f, BEAT_FLASH_FROM = 0.2f, BOLT_FLASH = 0.5f, FINALE_FLASH = 0.7f, ARRIVAL_FLASH = 1.0f;
	/** The strongest a flash may be made by the owner's multiplier. */
	static final float STRONGEST_FLASH = 2;
	/** How long the arrival's flash may wait for the gap before it is given up, seconds. */
	static final float ARRIVAL_FLASH_WAITS = 0.5f;
	/** A step of game time longer than this, or backwards, is a jump (another world's clock, a command), not time passing. */
	static final double LONGEST_STEP = 0.25;

	/** What the game's settings and the owner's multipliers ask of the timeline. */
	public record Settings(float distortion, boolean flashes, float bolts, float flash, float turn) {
		public static final Settings PLAIN = new Settings(1, true, 1, 1, 1);
	}

	/** A bolt as the shader is told it. kind 0: from the rim at angle {@code from} out to angle {@code to}, {@code reach} of the way to the edge; kind 1: from whirlpool {@code from} to whirlpool {@code to}. */
	public record Bolt(int kind, float from, float to, float reach, int colour, float brightness, float seed, float age) {}

	private static final class Live {
		double start;
		float life, from, to, reach, seed;
		int kind, colour;
		boolean alive;
	}

	private final Live[] bolts = new Live[MOST_BOLTS];
	private final List<Bolt> shown = new ArrayList<>(MOST_BOLTS);
	private boolean started;
	private long crossingSeed;
	/** The game's time at the last frame, seconds; the crossing's own clock, made of the steps between frames that were time passing. */
	private double lastSeconds, clock;
	private float riftSeconds;
	private double turn, rush;
	private float beatPhase, beatRate = 1;
	private long nextBoltStep;
	private boolean wasArriving;
	/** The flash under way: when it started on the crossing's clock, how strong, its colour and where it came from. */
	private double flashStart = Double.NEGATIVE_INFINITY;
	private float flashPeak, flashAngle, flashReach;
	private int flashColour;
	private float flashAmount;
	/** The arrival's flash, waiting for the gap; NaN for none. */
	private double arrivalFlashAsked = Double.NaN;
	/** The game's time of the last flash's start, kept from one crossing to the next: a crossing begun at once after another may not flash sooner. */
	private double lastFlashGameSeconds = Double.NEGATIVE_INFINITY;
	private int flashesStarted, boltsStarted;

	public CrossingTimeline() {
		for (int i = 0; i < MOST_BOLTS; i++)
			bolts[i] = new Live();
	}

	/**
	 * Moves on to this frame.
	 *
	 * @param gameSeconds the game's time, seconds, not wrapped (the level's game time and the partial tick, over 20)
	 * @param levelRift   the time the portal's own look is drawn at now (uTime.x, wrapping at 180): where the crossing's
	 *                    rift clock and heartbeat start, so that at the first touch of the portal they agree with it
	 * @param strength    this frame's strength, 0 to 1
	 * @param phase       this frame's phase
	 */
	public void advance(double gameSeconds, float levelRift, float strength, CrossingStrength.Phase phase, Settings settings) {
		double step;
		if (!started) {
			start(gameSeconds, levelRift);
			step = 0;
		} else {
			double moved = gameSeconds - lastSeconds;
			step = moved < 0 || moved > LONGEST_STEP ? 0 : moved;
		}
		lastSeconds = gameSeconds;
		clock += step;
		riftSeconds = (float) ((riftSeconds + step) % 180);
		float s = Math.max(0, Math.min(1, strength));
		boolean arriving = phase == CrossingStrength.Phase.ARRIVING;
		boolean finale = phase == CrossingStrength.Phase.BETWEEN || phase == CrossingStrength.Phase.GOING_IN && s >= FINALE_FROM;
		float still = Math.max(0, Math.min(1, settings.distortion()));

		// the turning and the rush, added up (see the class's comment)
		turn += step * turnSpeed(s) * still * settings.turn();
		if (turn >= TURN_WRAP)
			turn -= TURN_WRAP;
		rush += step * RUSH_FASTEST * Math.pow(s, RUSH_CURVE) * still;
		if (rush >= RUSH_WRAP)
			rush -= RUSH_WRAP;

		// the heartbeat: quickened only where it may flash
		beatRate = settings.flashes() ? 1 + BEAT_QUICKENS * s : 1;
		beatPhase += (float) (step * BEAT_RATE * beatRate);
		boolean stroke = beatPhase >= 1;
		beatPhase -= (float) Math.floor(beatPhase);

		Request best = null;
		if (!settings.flashes()) {
			for (Live bolt : bolts)
				bolt.alive = false;
			arrivalFlashAsked = Double.NaN;
		} else {
			if (arriving && !wasArriving) {
				arrivalFlashAsked = clock;
				for (int i = 0; i < ARRIVAL_BURST; i++)
					spawn(Long.MIN_VALUE + i, clock);
			}
			best = bolts(s, arriving, finale, settings.bolts());
			if (stroke && s >= BEAT_FLASH_FROM)
				best = stronger(best, new Request(BEAT_FLASH * s, HEARTBEAT_COLOUR, 0, -1));
			if (finale) {
				long slot = (long) Math.floor(clock / FLASH_GAP);
				best = stronger(best, new Request(FINALE_FLASH, colour(hash(slot, 101)), (float) (hash(slot, 102) * 2 * Math.PI), (float) hash(slot, 103)));
			}
		}
		wasArriving = arriving;
		flash(best, gameSeconds, settings);
		gatherShown();
	}

	/** How fast the first layer turns at this strength, radians a second, before the game's Distortion Effects and the owner's multiplier. */
	static float turnSpeed(float strength) {
		return TURN_SLOWEST + (TURN_FASTEST - TURN_SLOWEST) * (float) Math.pow(strength, TURN_CURVE);
	}

	/** Bolts a second at this strength, before the owner's multiplier. */
	static float boltsASecond(float strength, boolean arriving, boolean finale) {
		if (strength <= BOLTS_FROM && !arriving)
			return 0;
		float rate = BOLTS_A_SECOND * (float) Math.pow(Math.max(0, (strength - BOLTS_FROM) / (1 - BOLTS_FROM)), BOLT_CURVE);
		if (arriving)
			rate = BOLTS_A_SECOND * ARRIVING_BOLTS * strength;
		return finale ? rate * FINALE_BOLTS : rate;
	}

	private record Request(float peak, int colour, float angle, float reach) {}

	private static Request stronger(Request a, Request b) {
		return a == null || b.peak() > a.peak() ? b : a;
	}

	/** Every bolt step since the last frame, each a bolt or not by its hash; the strongest flash they ask for. */
	private Request bolts(float s, boolean arriving, boolean finale, float multiplier) {
		long now = (long) Math.floor(clock / BOLT_STEP);
		float chance = boltsASecond(s, arriving, finale) * multiplier * BOLT_STEP;
		Request best = null;
		// (after a long gap, only the last second's steps: what was missed then is past)
		for (long k = Math.max(nextBoltStep, now - (long) (1 / BOLT_STEP)); k <= now; k++) {
			if (chance <= 0 || hash(k, 1) >= chance)
				continue;
			Live bolt = spawn(k, k * BOLT_STEP);
			best = stronger(best, new Request(BOLT_FLASH, bolt.colour, bolt.kind == 0 ? bolt.from : 0, bolt.kind == 0 ? bolt.reach * 0.5f : -1));
		}
		nextBoltStep = now + 1;
		return best;
	}

	/**
	 * A new bolt from this step's hash, started at {@code start} on the crossing's clock. When every place is taken, the
	 * bolt furthest through its life gives way to it.
	 */
	private Live spawn(long step, double start) {
		Live free = null;
		double furthest = -1;
		for (Live bolt : bolts) {
			double through = bolt.alive ? (clock - bolt.start) / bolt.life : 2;
			if (through > furthest) {
				furthest = through;
				free = bolt;
			}
		}
		free.alive = true;
		free.start = start;
		boltsStarted++;
		free.life = (float) (BOLT_SHORTEST + (BOLT_LONGEST - BOLT_SHORTEST) * hash(step, 2));
		free.kind = hash(step, 3) < BETWEEN_WHIRLPOOLS ? 1 : 0;
		if (free.kind == 0) {
			free.from = (float) (hash(step, 4) * 2 * Math.PI);
			free.to = free.from + (float) ((hash(step, 5) - 0.5) * 0.9);
			free.reach = (float) (0.35 + 0.65 * hash(step, 6));
		} else {
			int from = (int) (hash(step, 4) * VORTICES), to = (from + 1 + (int) (hash(step, 5) * (VORTICES - 1))) % VORTICES;
			free.from = from;
			free.to = to;
			free.reach = 0;
		}
		free.colour = colour(hash(step, 7));
		free.seed = (float) (hash(step, 8) * 1000);
		return free;
	}

	private static int colour(double chosen) {
		double sum = 0;
		for (int i = 0; i < COLOUR_ODDS.length; i++) {
			sum += COLOUR_ODDS[i];
			if (chosen < sum)
				return i;
		}
		return 0;
	}

	/**
	 * The flash over the whole screen: the arrival's if it is waiting, otherwise the strongest asked for this frame, started
	 * only when the last started at least {@link #FLASH_GAP} ago; what is not started is dropped (the arrival's waits a
	 * little). Then how strong the one under way is now: from its peak down to nothing over {@link #FLASH_LENGTH}.
	 */
	private void flash(Request asked, double gameSeconds, Settings settings) {
		if (!Double.isNaN(arrivalFlashAsked)) {
			if (clock - arrivalFlashAsked > ARRIVAL_FLASH_WAITS)
				arrivalFlashAsked = Double.NaN;
			else
				asked = new Request(ARRIVAL_FLASH, 0, 0, -1);
		}
		float peak = asked == null ? 0 : Math.min(STRONGEST_FLASH, asked.peak() * settings.flash());
		if (settings.flashes() && peak > 0 && clock - flashStart >= FLASH_GAP) {
			flashStart = clock;
			flashPeak = peak;
			flashColour = asked.colour();
			flashAngle = asked.angle();
			flashReach = asked.reach();
			lastFlashGameSeconds = gameSeconds;
			flashesStarted++;
			if (!Double.isNaN(arrivalFlashAsked))
				arrivalFlashAsked = Double.NaN;
		}
		double age = clock - flashStart;
		float left = settings.flashes() && age < FLASH_LENGTH ? (float) (1 - age / FLASH_LENGTH) : 0;
		flashAmount = flashPeak * left * left;
	}

	private void gatherShown() {
		shown.clear();
		for (Live bolt : bolts) {
			if (!bolt.alive)
				continue;
			double age = clock - bolt.start;
			if (age >= bolt.life) {
				bolt.alive = false;
				continue;
			}
			float through = (float) (age / bolt.life);
			// each restrike chooses its brightness again: a bolt flickers while it lives, and fades
			float restrike = 0.55f + 0.45f * (float) hash((long) Math.floor(age / RESTRIKE) * 7919L + (long) bolt.seed, 9);
			shown.add(new Bolt(bolt.kind, bolt.from, bolt.to, bolt.reach, bolt.colour, (float) Math.sqrt(1 - through) * restrike, bolt.seed, through));
		}
	}

	private void start(double gameSeconds, float levelRift) {
		started = true;
		crossingSeed = mix(Double.doubleToLongBits(gameSeconds) ^ 0x5DEECE66DL);
		clock = 0;
		riftSeconds = ((levelRift % 180) + 180) % 180;
		turn = rush = 0;
		// in step with the portal's own heartbeat at the moment the crossing starts
		beatPhase = (float) (riftSeconds * BEAT_RATE - Math.floor(riftSeconds * BEAT_RATE));
		nextBoltStep = 0;
		wasArriving = false;
		arrivalFlashAsked = Double.NaN;
		for (Live bolt : bolts)
			bolt.alive = false;
		// (a flash in the crossing before counts against this one's first)
		double since = gameSeconds - lastFlashGameSeconds;
		flashStart = since >= 0 && since < FLASH_GAP ? -since : Double.NEGATIVE_INFINITY;
		flashAmount = flashPeak = 0;
	}

	/** The crossing is over (or not drawn): everything starts again with the next. */
	public void forget() {
		started = false;
		shown.clear();
		flashAmount = 0;
		turn = rush = 0;
	}

	/** A number from 0 to 1 for this step and purpose, the same each time for this crossing, different for the next. */
	private double hash(long step, int purpose) {
		return (mix(crossingSeed ^ mix(step * 0x9E3779B97F4A7C15L + purpose)) >>> 11) * 0x1.0p-53;
	}

	private static long mix(long z) {
		z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
		z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
		return z ^ (z >>> 31);
	}

	// ---- what the shader is told

	/** The crossing's rift clock: the time lib/rift.glsl's pieces are drawn at (uTime.x), seconds, wrapping at 180. */
	public float riftSeconds() {
		return riftSeconds;
	}

	/** The angle the tear's first layer has turned through, radians (brought back by {@link #TURN_WRAP} now and then). */
	public float turn() {
		return (float) turn;
	}

	/** How far the depth behind the tear has rushed outward, in its own measure (brought back by {@link #RUSH_WRAP}). */
	public float rush() {
		return (float) rush;
	}

	/** Where in its beat the heartbeat is, 0 to 1 (0 is the stroke), and how many times the portal's rate it beats at. */
	public float beatPhase() {
		return beatPhase;
	}

	public float beatRate() {
		return beatRate;
	}

	/** The flash over the whole screen now: how strong (0 for none), its colour (the shader's palette), and where it comes from (angle, and reach: -1 the middle, otherwise the share of the way from the rim to the edge). */
	public float flashAmount() {
		return flashAmount;
	}

	public int flashColour() {
		return flashColour;
	}

	public float flashAngle() {
		return flashAngle;
	}

	public float flashReach() {
		return flashReach;
	}

	/** How many flashes over the whole screen have started since this was made (for the report and the tests). */
	public int flashesStarted() {
		return flashesStarted;
	}

	/** How many bolts have started since this was made (for the tests). */
	int boltsStarted() {
		return boltsStarted;
	}

	/** The bolts alive now, at most {@link #MOST_BOLTS}. */
	public List<Bolt> bolts() {
		return Collections.unmodifiableList(shown);
	}
}
