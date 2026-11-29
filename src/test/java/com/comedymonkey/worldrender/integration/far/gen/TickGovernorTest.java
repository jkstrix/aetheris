package com.comedymonkey.worldrender.integration.far.gen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class TickGovernorTest {
	private static void run(TickGovernor governor, int ticks, double millis, boolean busy) {
		for (int i = 0; i < ticks; i++)
			governor.tick(millis, busy ? governor.limit() : 0);
	}

	@Test
	void startsSmall() {
		TickGovernor governor = new TickGovernor(8, 50);
		assertEquals(2, governor.allowed());
		assertEquals(1, new TickGovernor(1, 50).allowed());
	}

	@Test
	void growsWhileTicksAreShortAndEverySlotIsInUse() {
		TickGovernor governor = new TickGovernor(8, 50);
		run(governor, TickGovernor.STEP_TICKS, 10, true);
		assertEquals(3, governor.allowed());
		run(governor, TickGovernor.STEP_TICKS * 10, 10, true);
		assertEquals(8, governor.allowed(), "never more than the most");
	}

	@Test
	void doesNotGrowWhileSlotsStandEmpty() {
		TickGovernor governor = new TickGovernor(8, 50);
		run(governor, 200, 10, false);
		assertEquals(2, governor.allowed());
	}

	@Test
	void doesNotGrowWhileTicksAreMiddling() {
		TickGovernor governor = new TickGovernor(8, 50);
		run(governor, 400, 36, true);
		assertEquals(2, governor.allowed());
		assertFalse(governor.behind());
	}

	@Test
	void longTicksHalveItAndStopNewWork() {
		TickGovernor governor = new TickGovernor(8, 50);
		run(governor, TickGovernor.STEP_TICKS * 10, 10, true);
		assertEquals(8, governor.limit());
		run(governor, 60, 48, true);
		assertTrue(governor.behind());
		assertEquals(0, governor.allowed());
		assertTrue(governor.limit() <= 4, "halved at least once, was " + governor.limit());
		// and it does not go below one
		run(governor, 400, 48, true);
		assertEquals(1, governor.limit());
	}

	@Test
	void recoversWhenTicksAreShortAgain() {
		TickGovernor governor = new TickGovernor(8, 50);
		run(governor, 400, 48, true);
		assertEquals(0, governor.allowed());
		run(governor, 60, 10, true);
		assertFalse(governor.behind());
		assertTrue(governor.allowed() >= 1);
	}

	/**
	 * A tick that overran is followed by a pause before anything new is started, long enough for the server to catch
	 * up; one such tick does not halve the limit, though.
	 */
	@Test
	void oneSlowTickHoldsNewWorkOffForAWhileAndNoLonger() {
		TickGovernor governor = new TickGovernor(8, 50);
		run(governor, 100, 10, false);
		int before = governor.limit();
		governor.tick(400, 0);
		assertTrue(governor.behind(), "the tick after an autosave starts nothing");
		for (int tick = 0; tick < TickGovernor.HOLD_OFF_TICKS - 1; tick++) {
			governor.tick(10, 0);
			assertTrue(governor.behind(), "nor do the ticks that follow, while the server catches up");
		}
		governor.tick(10, 0);
		assertFalse(governor.behind(), "after which work starts again");
		// the running average took a knock, but one tick does not halve the limit
		assertEquals(before, governor.limit());
	}
}
