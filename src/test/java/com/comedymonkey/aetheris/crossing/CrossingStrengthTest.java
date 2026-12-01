package com.comedymonkey.aetheris.crossing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.crossing.CrossingStrength.Moment;
import com.comedymonkey.aetheris.crossing.CrossingStrength.Phase;

/**
 * How far into a crossing the player is (docs/phases/16-the-portal-crossing.md), from the game's own numbers as
 * LocalPlayer.handleConfusionTransitionEffect moves them (0.0125 a tick up in a portal, 0.05 a tick down after), and
 * across the dimension change, where ClientPacketListener.handleRespawn makes a new player and copies both numbers into
 * it, and the loading screen freezes them.
 */
class CrossingStrengthTest {
	private static final float UP = 0.0125f, DOWN = 0.05f;

	/** The strength is the game's own interpolation, Mth.lerp(partial, before, now), to the last bit. */
	@Test
	void theStrengthFollowsTheGamesInterpolation() {
		CrossingStrength strength = new CrossingStrength();
		Object player = new Object();
		float before = 0.3f, now = 0.3125f;
		for (float partial : new float[] {0, 0.25f, 0.5f, 0.731f, 0.999f}) {
			Moment moment = strength.frame(player, before, now, partial, false, 10);
			// (Mth.lerp: start + delta * (end - start))
			assertEquals(before + partial * (now - before), moment.strength(), 0f);
			assertEquals(Phase.GOING_IN, moment.phase());
		}
	}

	@Test
	void nothingAtNothing() {
		CrossingStrength strength = new CrossingStrength();
		Moment moment = strength.frame(new Object(), 0, 0, 0.5f, false, 0);
		assertFalse(moment.shown());
		assertEquals(Phase.NONE, moment.phase());
	}

	/** Rising is going in; held at the top while the game waits to send the player is still going in; falling without crossing is backing out. */
	@Test
	void risingFallingAndHeldAreToldApart() {
		CrossingStrength strength = new CrossingStrength();
		Object player = new Object();
		assertEquals(Phase.GOING_IN, strength.frame(player, 0, UP, 0.5f, false, 1).phase(), "the first tick in the portal");
		assertEquals(Phase.GOING_IN, strength.frame(player, 0.5f, 0.5f + UP, 0.5f, false, 2).phase());
		assertEquals(Phase.GOING_IN, strength.frame(player, 1, 1, 0.5f, false, 3).phase(), "held at the top");
		assertEquals(1, strength.frame(player, 1, 1, 0.5f, false, 3).strength());
		Moment out = strength.frame(player, 0.5f, 0.5f - DOWN, 0.5f, false, 4);
		assertEquals(Phase.BACKING_OUT, out.phase(), "stepped out before being sent");
		assertEquals(0.475f, out.strength(), 1e-6f);
	}

	/**
	 * Through a portal as a survival player: up for 80 ticks, a new player with the copied numbers behind the loading
	 * screen (all tear, held still however the partial tick goes round), then the arrival, which falls from 1 to nothing
	 * in a second and never rises on the way, even on the first frames when the copied numbers still say "rising".
	 */
	@Test
	void acrossTheDimensionChange() {
		CrossingStrength strength = new CrossingStrength();
		Object old = new Object();
		float s = 0;
		int tick = 100;
		for (; s < 1; tick++) {
			float before = s;
			s = Math.min(1, s + UP);
			for (float partial = 0; partial < 1; partial += 0.25f) {
				Moment moment = strength.frame(old, before, s, partial, false, tick);
				// (nothing yet at the very start of the first tick)
				assertEquals(before == 0 && partial == 0 ? Phase.NONE : Phase.GOING_IN, moment.phase());
			}
		}
		// the old player's last tick: 0.9875 to 1; the new player is given both
		Object arrived = new Object();
		for (float partial = 0; partial < 3; partial += 0.1f) {
			Moment between = strength.frame(arrived, 0.9875f, 1, partial % 1, true, 0);
			assertEquals(Phase.BETWEEN, between.phase());
			assertEquals(1, between.strength(), "held still, not run up and back by the partial tick");
		}
		// the loading screen goes; the first frames before the next tick still have the copied numbers
		float last = 2;
		int ticks = 30;
		Moment first = strength.frame(arrived, 0.9875f, 1, 0.6f, false, ticks);
		assertEquals(Phase.ARRIVING, first.phase(), "not taken for going in again");
		assertEquals(1, first.strength(), 1e-6f);
		last = first.strength();
		strength.frame(arrived, 0.9875f, 1, 0.9f, false, ticks);
		// then the game's strength falls 0.05 a tick
		float game = 1;
		int frames = 0;
		while (true) {
			ticks++;
			float before = game;
			game = Math.max(0, game - DOWN);
			boolean over = false;
			for (float partial = 0; partial < 1; partial += 0.2f) {
				Moment moment = strength.frame(arrived, before, game, partial, false, ticks);
				frames++;
				if (!moment.shown()) {
					over = true;
					break;
				}
				assertEquals(Phase.ARRIVING, moment.phase());
				assertTrue(moment.strength() <= last + 1e-6f, "never rising on the way: " + moment.strength() + " after " + last);
				last = moment.strength();
			}
			if (over)
				break;
			assertTrue(ticks < 60, "the arrival ends");
		}
		assertTrue(ticks - 30 <= 21, "in about a second of game time: " + (ticks - 30) + " ticks");
		assertTrue(frames > 50);
		assertFalse(strength.frame(arrived, 0, 0, 0.5f, false, ticks + 1).shown());
	}

	/**
	 * The game sets the loading screen and draws one frame before it makes the new player: that frame, with the old player
	 * still the game's, is already between the worlds (all tear, not the old player's strength), for a survival player at
	 * the top and for a creative one sent after a tick alike; and the new player after it is taken as crossed.
	 */
	@Test
	void theFrameBeforeTheNewPlayerIsBetweenTheWorlds() {
		for (float top : new float[] {1, UP}) {
			CrossingStrength strength = new CrossingStrength();
			Object old = new Object(), arrived = new Object();
			strength.frame(old, Math.max(0, top - UP), top, 0.5f, false, 9);
			Moment forced = strength.frame(old, Math.max(0, top - UP), top, 0.5f, true, 9);
			assertEquals(Phase.BETWEEN, forced.phase());
			assertEquals(1, forced.strength());
			assertEquals(Phase.BETWEEN, strength.frame(arrived, Math.max(0, top - UP), top, 0.5f, true, 0).phase());
			assertEquals(Phase.ARRIVING, strength.frame(arrived, Math.max(0, top - UP), top, 0.5f, false, 3).phase());
		}
		// a loading screen with no strength (another way between the worlds) is nothing
		assertFalse(new CrossingStrength().frame(new Object(), 0, 0, 0.5f, true, 0).shown());
	}

	/** A creative player is sent after a single tick: the arrival still takes its second, by the player's own ticks. */
	@Test
	void aCreativePlayersArrivalStillTakesItsSecond() {
		CrossingStrength strength = new CrossingStrength();
		Object old = new Object(), arrived = new Object();
		assertTrue(strength.frame(old, 0, UP, 0.5f, false, 7).shown());
		assertEquals(Phase.BETWEEN, strength.frame(arrived, 0, UP, 0.5f, true, 0).phase());
		assertEquals(1, strength.frame(arrived, 0, UP, 0.5f, false, 4).strength(), 1e-6f, "the tear is whole as the screen goes");
		// the game's strength is nothing after one tick; the arrival goes on by its clock
		Moment half = strength.frame(arrived, UP, 0, 0.5f, false, 14);
		assertEquals(Phase.ARRIVING, half.phase());
		assertEquals(0.5f, half.strength(), 1e-4f, "half a second in, half burnt away");
		assertFalse(strength.frame(arrived, 0, 0, 0.5f, false, 24).shown(), "gone after a second");
	}

	/** Back into a portal on the other side, once the arrival has been seen to fall: going in again. */
	@Test
	void backInAfterArriving() {
		CrossingStrength strength = new CrossingStrength();
		Object old = new Object(), arrived = new Object();
		strength.frame(old, 0.9875f, 1, 0.5f, false, 9);
		strength.frame(arrived, 0.9875f, 1, 0.5f, true, 0);
		assertEquals(Phase.ARRIVING, strength.frame(arrived, 1, 0.95f, 0.5f, false, 3).phase());
		assertEquals(Phase.ARRIVING, strength.frame(arrived, 0.95f, 0.9f, 0.5f, false, 4).phase());
		assertEquals(Phase.GOING_IN, strength.frame(arrived, 0.9f, 0.9125f, 0.5f, false, 5).phase());
	}

	/** A new player with no strength (another kind of portal, a respawn) has not crossed. */
	@Test
	void aNewPlayerWithoutStrengthHasNotCrossed() {
		CrossingStrength strength = new CrossingStrength();
		strength.frame(new Object(), 0, 0, 0.5f, false, 1);
		assertFalse(strength.frame(new Object(), 0, 0, 0.5f, true, 0).shown());
		assertFalse(strength.frame(new Object(), 0, 0, 0.5f, false, 0).shown());
	}

	/** Forgotten (switched off, the player gone), the next player is not taken for one that crossed. */
	@Test
	void forgettingForgetsThePlayer() {
		CrossingStrength strength = new CrossingStrength();
		strength.frame(new Object(), 0.5f, 0.5125f, 0.5f, false, 1);
		strength.forget();
		Moment moment = strength.frame(new Object(), 0.5f, 0.5125f, 0.5f, false, 1);
		assertEquals(Phase.GOING_IN, moment.phase());
	}
}
