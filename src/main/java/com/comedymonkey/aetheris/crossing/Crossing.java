package com.comedymonkey.aetheris.crossing;

/**
 * The Portal Crossing frame by frame (docs/phases/16-the-portal-crossing.md): whether it is drawn at all, how far it has
 * gone ({@link CrossingStrength}), what happens over time ({@link CrossingTimeline}), and the pass that draws it
 * ({@link CrossingPass}). integration.PortalCrossing gathers what the game says into a {@link Frame}; nothing here names
 * the game, so all of it can be tried without one.
 * <p>
 * It is drawn only while the setting is on, the look is on, the engine draws the world (and shows the picture, not a
 * debug layer), and the strength comes from a portal: a player with the Confusion effect keeps the game's own wobble,
 * whose strength the game keeps in the same place, and nothing of this is drawn. While any of that is not so, nothing is
 * drawn, made or read, and what the pass held is let go of. Render thread only.
 */
public final class Crossing {
	/** How long, in seconds of game time, the pass's programs are kept after a crossing before they are let go of too. */
	static final double KEPT_AFTER = 30;

	/** What must be so for the crossing to be drawn in place of the game's own effects, besides there being a crossing. */
	public record Conditions(boolean settingOn, boolean lookOn, boolean engineDraws, boolean pictureShown) {
		public boolean allowed() {
			return settingOn && lookOn && engineDraws && pictureShown;
		}
	}

	/**
	 * The player, as the crossing needs it.
	 *
	 * @param identity the player object (a new one is made for the new world)
	 * @param confused whether it has the Confusion effect
	 * @param before   its strength at the last tick ({@code oSpinningEffectIntensity})
	 * @param now      its strength at this tick ({@code spinningEffectIntensity})
	 * @param ticks    how many ticks it has lived
	 */
	public record Player(Object identity, boolean confused, float before, float now, int ticks) {}

	/**
	 * Everything a frame is given.
	 *
	 * @param player        null when there is no player
	 * @param partial       how far between the last tick and this one the frame is, as the game's renderLevel asks it
	 * @param loadingScreen whether the loading screen between the worlds is shown
	 * @param gameSeconds   the game's time, seconds, not wrapped
	 * @param riftSeconds   the time the portal's own look is drawn at (uTime.x, wrapping at 180)
	 * @param distortion    the game's Distortion Effects, 0 to 1
	 * @param hideFlashes   the game's Hide Lightning Flashes
	 * @param overrides     the owner's properties, read this frame
	 * @param colourHandle  the window's colour, as a texture identifier in the graphics API
	 * @param frame         the engine's frame number
	 */
	public record Frame(Conditions conditions, Player player, float partial, boolean loadingScreen, double gameSeconds, float riftSeconds, float distortion,
		boolean hideFlashes, CrossingOverrides overrides, long colourHandle, int width, int height, long frame) {}

	private final CrossingStrength strength = new CrossingStrength();
	private final CrossingTimeline timeline = new CrossingTimeline();
	private CrossingStrength.Moment moment = CrossingStrength.Moment.NONE;
	/** The game's time the last crossing ended at, for letting go of the programs a while after; NaN while one is drawn. */
	private double endedAt = Double.NaN;

	/**
	 * Whether the game's own wobble and purple overlay give way to the crossing: everything allowed, a player, and not the
	 * Confusion effect (whose wobble the game draws from the same strength, and which stays the game's).
	 */
	public static boolean replacesGame(Conditions conditions, boolean player, boolean confused) {
		return conditions.allowed() && player && !confused;
	}

	/** This frame's crossing, drawn by the pass when there is one. */
	public CrossingStrength.Moment frame(Frame frame, CrossingPass pass) {
		if (!frame.conditions().allowed() || frame.player() == null) {
			standAside(pass);
			return moment;
		}
		CrossingOverrides overrides = frame.overrides();
		CrossingStrength.Moment now;
		if (overrides.strength() != null) {
			float held = overrides.strength();
			now = held > 0 ? new CrossingStrength.Moment(held, overrides.arriving() ? CrossingStrength.Phase.ARRIVING : CrossingStrength.Phase.GOING_IN)
				: CrossingStrength.Moment.NONE;
		} else if (frame.player().confused()) {
			strength.forget();
			now = CrossingStrength.Moment.NONE;
		} else {
			Player player = frame.player();
			now = strength.frame(player.identity(), player.before(), player.now(), frame.partial(), frame.loadingScreen(), player.ticks());
		}
		moment = now;
		if (!now.shown()) {
			timeline.forget();
			pass.idle();
			if (Double.isNaN(endedAt) || frame.gameSeconds() < endedAt)
				endedAt = frame.gameSeconds();
			else if (pass.made() && frame.gameSeconds() - endedAt > KEPT_AFTER)
				pass.release();
			return now;
		}
		endedAt = Double.NaN;
		float distortion = Math.max(0, Math.min(1, frame.distortion()));
		boolean flashes = !frame.hideFlashes();
		timeline.advance(frame.gameSeconds(), frame.riftSeconds(), now.strength(), now.phase(),
			new CrossingTimeline.Settings(distortion, flashes, overrides.bolts(), overrides.flash(), overrides.turn()));
		pass.draw(new CrossingPass.Frame(frame.colourHandle(), frame.width(), frame.height(), now.strength(), now.arriving(), flashes, distortion,
			distortion * overrides.pull(), timeline, frame.frame()));
		return now;
	}

	/** Not drawn at all (switched off, the look off, the engine not drawing, no player): everything forgotten and let go of. */
	public void standAside(CrossingPass pass) {
		strength.forget();
		timeline.forget();
		moment = CrossingStrength.Moment.NONE;
		endedAt = Double.NaN;
		if (pass != null && pass.made())
			pass.release();
	}

	/** The crossing as last decided. */
	public CrossingStrength.Moment moment() {
		return moment;
	}

	public CrossingTimeline timeline() {
		return timeline;
	}
}
