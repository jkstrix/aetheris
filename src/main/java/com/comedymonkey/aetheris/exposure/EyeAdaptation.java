package com.comedymonkey.aetheris.exposure;

/**
 * Automatic exposure's arithmetic (docs/phases/13-automatic-exposure.md): how bright the meter's histogram says the
 * scene is, what exposure that asks for, and how the exposure follows it over the game's own time. There is no graphics
 * here, so all of it is tested without a graphics card.
 * <p>
 * The engine's exposure was, and with automatic exposure off still is, a rule: 0.62 in full daylight, 1.0 at night, by
 * the game's daylight (terrain.TerrainRenderer.exposure), with an ease against the sun's glare on top. The owner dialled
 * that in over many evenings, so this does not throw it away; it is the anchor. The scene's own brightness is turned
 * into an exposure by a curve that gives the rule's day exposure for a usual view by day and its night exposure for a
 * dark one (a cave by torchlight, a field under the moon), closes further for what is brighter than any usual day (a
 * lava lake, a sky full of sun) and opens a little further for what is darker than any usual night. Where that differs
 * from what the rule gives by less than {@link #IGNORED} stops the rule is kept exactly; beyond {@link #HEEDED} stops the
 * difference is taken whole; in between it is eased in. So a usual day and a usual night come out as the rule has them,
 * and the exposure moves only where the rule is wrong: a cave by day, which the rule exposes for sunlight, and lava or a
 * blazing sky, which the rule at night exposes for moonlight.
 * <p>
 * Brightness is measured in stops, as photographers do: one stop is twice as bright. The meter's number for a scene is
 * the base-2 logarithm of its light before exposure, in the units of the picture's curve (lib/lighting.glsl,
 * {@code toScreen}): a pixel with light {@code L} is drawn as {@code 1 - exp(-L * exposure)} before its gamma.
 * <p>
 * For one thread.
 */
public final class EyeAdaptation {
	/**
	 * How bright a usual view by day is, in the meter's units: a sunlit landscape with some sky in it. Worked out from the
	 * lighting's own numbers (the sun's full strength 1.3, the fill 1.0, a grassy ground of a fifth reflectance, a blue sky
	 * drawn at about two thirds of white, at the day exposure of 0.62) to about -1.5, and put a quarter of a stop above
	 * that, since an estimate too low would turn a usual day down and one too high only leaves it alone. Not measured in
	 * the game: the report shows what the meter reads (see the phase note on setting it from that).
	 */
	static final double DAY_SCENE = -1.25;
	/**
	 * How far either side of {@link #DAY_SCENE}, in stops, a view still counts as a usual day and keeps the day exposure:
	 * looking down at the grass, which is about a stop darker, or across a bright valley under a white sky.
	 */
	static final double DAY_WIDTH = 1.0;
	/**
	 * At and below this a scene is dark and has the night exposure: a cave lit by torches as the owner set caves to look
	 * at night (about a fifth of white on the screen at an exposure of 1), and darker. Between this and the usual day the
	 * exposure goes over from the night's to the day's, evenly in stops.
	 */
	static final double DARK_SCENE = -5.0;
	/**
	 * Below this the eye opens further than the night exposure: a cave with no light in it, a night with no moon. A usual
	 * moonlit night is about -7.5 by the lighting's numbers, so it is clear of this by a stop and a half.
	 */
	static final double PITCH_DARK = -9.0;
	/** How much further the eye opens, in stops, for each stop darker than {@link #PITCH_DARK}; and the most it opens beyond the night exposure. */
	static final double OPENING = 0.25, MOST_OPEN = 0.5;
	/**
	 * How much the eye closes, in stops, for each stop brighter than the brightest usual day; and the most it closes below
	 * the day exposure. Three quarters, so that a view of nothing but bright sky, about two stops above a usual day, is
	 * turned down by most of a stop, and a lava lake at night by more than one.
	 */
	static final double CLOSING = 0.75, MOST_CLOSED = 1.0;
	/**
	 * A difference from the rule smaller than this, in stops, is left alone; one larger than {@link #HEEDED} is taken
	 * whole. So small changes in what is in view (turning round in a field, the jitter of an upscaler moving every edge by
	 * a fraction of a pixel) never move the exposure, and a usual scene is exactly as the rule has it.
	 */
	static final double IGNORED = 0.15, HEEDED = 0.45;
	/**
	 * How long the eye takes, in the game's seconds, to go most of the way (all but a share of 1/e) to a new exposure:
	 * slowly when it has to open (into the dark), quickly when it has to close (into the light), as eyes and cameras do.
	 */
	static final double OPENING_SECONDS = 1.6, CLOSING_SECONDS = 0.35;
	/** Within this many stops of where it is going the exposure is put exactly there, so a settled scene has exactly the rule's exposure. */
	static final double SETTLED = 1.0e-3;
	/**
	 * The shares of the metered picture left out of its average: the darkest (deep shadow, the black of a cave's far
	 * end), and the brightest (the sun's disc, a torch's flame), which are the very things that should not swing the
	 * exposure of everything else. The sun itself is left to the glare ease.
	 */
	static final double DARKEST_LEFT_OUT = 0.10, BRIGHTEST_LEFT_OUT = 0.05;

	private final double dayLog2, nightLog2;
	/** The change from the rule's exposure in stops, as it stands. */
	private double stops;
	/** The last scene brightness the meter told of since the last reset; NaN for none yet. */
	private double sceneLog2 = Double.NaN;
	/** The game time of the last update, in seconds; NaN before the first. */
	private double seconds = Double.NaN;
	/** The next reading is taken at once, not eased towards. */
	private boolean snap = true;

	/**
	 * @param dayExposure   the rule's exposure in full daylight
	 * @param nightExposure the rule's exposure at night
	 */
	public EyeAdaptation(double dayExposure, double nightExposure) {
		if (!(dayExposure > 0) || !(nightExposure > 0))
			throw new IllegalArgumentException("exposures must be positive: " + dayExposure + ", " + nightExposure);
		this.dayLog2 = log2(dayExposure);
		this.nightLog2 = log2(nightExposure);
	}

	/**
	 * The average brightness of a histogram, in the histogram's own units, leaving out the darkest
	 * {@link #DARKEST_LEFT_OUT} and the brightest {@link #BRIGHTEST_LEFT_OUT} of its weight. A bin cut by either limit
	 * counts with the part of it inside. Each bin stands for the brightness at its middle.
	 *
	 * @param bins     the weight in each bin, darkest first; bins cover {@code lowLog2} to {@code highLog2} evenly
	 * @return NaN for an empty histogram
	 */
	public static double trimmedMeanLog2(long[] bins, double lowLog2, double highLog2) {
		long total = 0;
		for (long bin : bins)
			total += bin;
		if (total <= 0)
			return Double.NaN;
		double from = total * DARKEST_LEFT_OUT, to = total * (1 - BRIGHTEST_LEFT_OUT);
		double width = (highLog2 - lowLog2) / bins.length, sum = 0, weight = 0, before = 0;
		for (int i = 0; i < bins.length; i++) {
			double start = before, end = before + bins[i];
			before = end;
			double kept = Math.min(end, to) - Math.max(start, from);
			if (kept <= 0)
				continue;
			sum += kept * (lowLog2 + (i + 0.5) * width);
			weight += kept;
		}
		return sum / weight;
	}

	/**
	 * The exposure a scene of this brightness asks for by itself, before the rule is asked, as a base-2 logarithm:
	 * <ul>
	 * <li>a usual day ({@link #DAY_SCENE} give or take {@link #DAY_WIDTH}): the day exposure;</li>
	 * <li>brighter: closing by {@link #CLOSING} for each stop, at most {@link #MOST_CLOSED};</li>
	 * <li>between a usual day and {@link #DARK_SCENE}: from the day exposure to the night's, evenly in stops;</li>
	 * <li>dark, down to {@link #PITCH_DARK}: the night exposure;</li>
	 * <li>darker: opening by {@link #OPENING} for each stop, at most {@link #MOST_OPEN}.</li>
	 * </ul>
	 */
	public double wantedLog2(double sceneLog2) {
		double brightestDay = DAY_SCENE + DAY_WIDTH, dimmestDay = DAY_SCENE - DAY_WIDTH;
		if (sceneLog2 > brightestDay)
			return Math.max(dayLog2 - CLOSING * (sceneLog2 - brightestDay), dayLog2 - MOST_CLOSED);
		if (sceneLog2 >= dimmestDay)
			return dayLog2;
		if (sceneLog2 > DARK_SCENE)
			return nightLog2 + (dayLog2 - nightLog2) * (sceneLog2 - DARK_SCENE) / (dimmestDay - DARK_SCENE);
		if (sceneLog2 >= PITCH_DARK)
			return nightLog2;
		return Math.min(nightLog2 + OPENING * (PITCH_DARK - sceneLog2), nightLog2 + MOST_OPEN);
	}

	/**
	 * Where the exposure is going, as a change from the rule's in stops: what the scene asks for less what the rule gives,
	 * left out when small and taken whole when large (see {@link #IGNORED}), with the player's compensation added.
	 *
	 * @param ruleExposure the rule's exposure this frame, before the glare ease
	 * @param compensation the player's own change, in stops
	 */
	public double targetStops(double sceneLog2, double ruleExposure, double compensation) {
		double wanted = wantedLog2(sceneLog2) - log2(ruleExposure);
		return wanted * smoothstep(IGNORED, HEEDED, Math.abs(wanted)) + compensation;
	}

	/**
	 * Moves the exposure on to the game time {@code gameSeconds}, towards what the latest reading asks for, and returns
	 * the change from the rule's exposure in stops. How far it moves depends on how much game time has passed since the
	 * last update and on nothing else: the same game time in one step or in a hundred comes to the same, so the frame
	 * rate does not matter, a paused game holds still, and a recording made at a fixed step of game time (Dailies) comes
	 * out the same however fast it is made.
	 * <p>
	 * After a {@link #reset}, until the first reading, the change is the compensation alone (the rule's exposure); the
	 * first reading is then taken at once.
	 *
	 * @param sceneLog2    a new reading of the scene's brightness, or NaN when there is none this time; the last one is
	 *                     kept until the next
	 * @param ruleExposure the rule's exposure this frame
	 * @param compensation the player's own change, in stops
	 */
	public double update(double gameSeconds, double sceneLog2, double ruleExposure, double compensation) {
		// (time that goes backwards, as when the server corrects the client's clock, moves nothing)
		double passed = Double.isNaN(seconds) ? 0 : Math.max(0, gameSeconds - seconds);
		seconds = Double.isNaN(seconds) ? gameSeconds : Math.max(seconds, gameSeconds);
		if (!Double.isNaN(sceneLog2)) {
			this.sceneLog2 = sceneLog2;
			if (snap) {
				snap = false;
				stops = targetStops(sceneLog2, ruleExposure, compensation);
				return stops;
			}
		}
		if (Double.isNaN(this.sceneLog2)) {
			stops = compensation;
			return stops;
		}
		double target = targetStops(this.sceneLog2, ruleExposure, compensation);
		double time = target > stops ? OPENING_SECONDS : CLOSING_SECONDS;
		stops += (target - stops) * -Math.expm1(-passed / time);
		if (Math.abs(target - stops) < SETTLED)
			stops = target;
		return stops;
	}

	/**
	 * Starts again: what was measured belongs to another place (a teleport, another dimension, the first frame, the
	 * meter interrupted). The exposure is the rule's until the next reading, which is then taken at once.
	 */
	public void reset() {
		snap = true;
		sceneLog2 = Double.NaN;
		stops = 0;
		// (another world's clock may stand anywhere, behind this one's too)
		seconds = Double.NaN;
	}

	/** The change from the rule's exposure in stops, as of the last update. */
	public double stops() {
		return stops;
	}

	/** The last scene brightness read since the last reset, in the meter's units; NaN for none. */
	public double sceneLog2() {
		return sceneLog2;
	}

	static double log2(double value) {
		return Math.log(value) / Math.log(2);
	}

	private static double smoothstep(double edge0, double edge1, double x) {
		double t = Math.max(0, Math.min(1, (x - edge0) / (edge1 - edge0)));
		return t * t * (3 - 2 * t);
	}
}
