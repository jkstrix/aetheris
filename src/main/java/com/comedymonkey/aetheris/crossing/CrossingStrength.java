package com.comedymonkey.aetheris.crossing;

/**
 * How far into a Nether portal's crossing the player is, frame by frame, worked out from the game's own numbers
 * (docs/phases/16-the-portal-crossing.md). The game keeps one strength on the player, {@code spinningEffectIntensity},
 * with the last tick's beside it: it rises by 0.0125 a tick while the player stands in a portal (0 to 1 in four seconds,
 * when a survival player is sent through; a creative player is sent at once), falls by 0.05 a tick afterwards, and is
 * frozen while the loading screen between the worlds is shown (LocalPlayer.aiStep does not move it then). The game
 * interpolates it by the frame's partial tick for its wobble and its purple overlay, and so does this.
 * <p>
 * What the strength alone cannot say is whether it is falling because the player stepped back out of the portal or
 * because they have arrived on the other side. The dimension change is told by the player itself: the game makes a new
 * player object for the new world and copies the two numbers into it (ClientPacketListener.handleRespawn). So a new
 * player that comes with a strength above nothing has crossed. From then on:
 * <ul>
 * <li>While the loading screen is shown, the crossing is held at its height, the screen all tear ({@link Phase#BETWEEN}).
 * The copied numbers are not interpolated there: they stand still while the partial tick goes on round, and the
 * interpolated strength would run up and back twenty times a second. So is the one frame the game draws with the
 * loading screen before the new player is made, the old player's strength above nothing.</li>
 * <li>Afterwards the tear burns away ({@link Phase#ARRIVING}): at the game's own falling strength, but never faster than
 * {@link #ARRIVAL_SECONDS} of game time from the first frame without the loading screen, so that a creative player,
 * sent through after a single tick, still sees the arrival. The first frames in the new world can show the copied
 * numbers still rising (the old player's last tick), which is not taken for going in again; only a rise after the
 * strength has been seen to fall is.</li>
 * </ul>
 * No game classes here: integration.PortalCrossing hands in the numbers. Render thread only.
 */
public final class CrossingStrength {
	/** Ticks of game time in a second. */
	private static final float TICKS_A_SECOND = 20;
	/**
	 * The longest the arrival takes, in seconds of game time, at the least: the game's own strength falls from 1 in a
	 * second (0.05 a tick), so for a survival player the two agree.
	 */
	public static final float ARRIVAL_SECONDS = 1.0f;

	/** Where in a crossing the player is. */
	public enum Phase {
		/** No crossing: nothing is drawn. */
		NONE,
		/** The strength is rising, or held at the top while the game waits to send the player through. */
		GOING_IN,
		/** The strength is falling without the player having crossed: they stepped back out. Drawn as going in, unwinding. */
		BACKING_OUT,
		/** The loading screen between the worlds is shown: held at the height of the crossing, all tear. */
		BETWEEN,
		/** In the new world: the tear burns away from the middle. */
		ARRIVING
	}

	/** This frame's crossing: how far, 0 to 1, and in which phase. */
	public record Moment(float strength, Phase phase) {
		public static final Moment NONE = new Moment(0, Phase.NONE);

		/** Whether there is anything to draw. */
		public boolean shown() {
			return phase != Phase.NONE && strength > 0;
		}

		public boolean arriving() {
			return phase == Phase.ARRIVING;
		}
	}

	/** The player seen last frame, by identity: a different one is a new player object. */
	private Object player;
	/** This frame's strength, as last given, for telling whether a new player came out of a crossing. */
	private float lastShown;
	/** The player has crossed and the arrival has not finished. */
	private boolean crossed;
	/** Since crossing, the game's strength has been seen to fall: a rise after that is going in again. */
	private boolean fell;
	/** The tick and partial tick of the first frame without the loading screen since crossing; unset before it. */
	private boolean arrivalStarted;
	private int arrivalTick;
	private float arrivalPartial;
	/** The arrival's strength at the last frame: it only ever falls. */
	private float arrivalShown = 1;

	/**
	 * This frame's crossing.
	 *
	 * @param player        the player, by identity (any object that is the same for the same player object)
	 * @param before        the player's strength at the last tick ({@code oSpinningEffectIntensity})
	 * @param now           the player's strength at this tick ({@code spinningEffectIntensity})
	 * @param partial       how far between the two this frame is, 0 to 1, as the game's renderLevel asks it
	 * @param loadingScreen whether the loading screen between the worlds is shown
	 * @param ticks         how many ticks the player has lived (its {@code tickCount}): the arrival's clock
	 */
	public Moment frame(Object player, float before, float now, float partial, boolean loadingScreen, int ticks) {
		boolean replaced = this.player != null && player != this.player;
		this.player = player;
		if (replaced && (lastShown > 0 || Math.max(before, now) > 0)) {
			crossed = true;
			fell = false;
			arrivalStarted = false;
		}
		Moment moment = crossed ? crossed(before, now, partial, loadingScreen, ticks) : ordinary(before, now, partial, loadingScreen);
		lastShown = moment.shown() ? moment.strength() : 0;
		return moment;
	}

	/** The strength between the last tick's and this tick's, exactly as the game's Mth.lerp gives it. */
	public static float interpolated(float before, float now, float partial) {
		return before + partial * (now - before);
	}

	private Moment ordinary(float before, float now, float partial, boolean loadingScreen) {
		if (loadingScreen)
			// the loading screen with a strength, before the new player is made: the frame the game draws as it switches
			// worlds (Minecraft.setLevel sets the screen and forces a tick while the old player is still the game's). The
			// worlds are being switched, so it is between them already: all tear, as the frames after it
			return Math.max(before, now) > 0 ? new Moment(1, Phase.BETWEEN) : Moment.NONE;
		float strength = clamp(interpolated(before, now, partial));
		if (strength <= 0)
			return Moment.NONE;
		return new Moment(strength, now < before ? Phase.BACKING_OUT : Phase.GOING_IN);
	}

	private Moment crossed(float before, float now, float partial, boolean loadingScreen, int ticks) {
		if (loadingScreen)
			return new Moment(1, Phase.BETWEEN);
		if (now < before) {
			fell = true;
		} else if (now > before && fell) {
			// back into a portal on the other side, after the arrival had begun
			crossed = false;
			return ordinary(before, now, partial, false);
		}
		if (!arrivalStarted) {
			arrivalStarted = true;
			arrivalTick = ticks;
			arrivalPartial = partial;
			arrivalShown = 1;
		}
		float clock = Math.max(0, ticks - arrivalTick + partial - arrivalPartial) / TICKS_A_SECOND;
		// (never rising on the way: the copied numbers' last rise, 0.9875 to 1, ends after the arrival has begun)
		float strength = Math.min(arrivalShown, Math.max(clamp(interpolated(before, now, partial)), 1 - clock / ARRIVAL_SECONDS));
		arrivalShown = strength;
		if (strength <= 0) {
			crossed = false;
			return Moment.NONE;
		}
		return new Moment(strength, Phase.ARRIVING);
	}

	/** Forgets everything: no player, no crossing (when the crossing is not drawn at all, or the player is gone). */
	public void forget() {
		player = null;
		lastShown = 0;
		crossed = fell = arrivalStarted = false;
	}

	private static float clamp(float value) {
		return Math.max(0, Math.min(1, value));
	}
}
