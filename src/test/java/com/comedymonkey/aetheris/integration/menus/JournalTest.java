package com.comedymonkey.aetheris.integration.menus;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** The Journal's reckoning: states, Next up's order, step names, the search, and where a tree opens. */
class JournalTest {
	@Test
	void anAdvancementIsEarnedInProgressOrNotStarted() {
		assertEquals(Journal.State.EARNED, Journal.state(1, true));
		assertEquals(Journal.State.EARNED, Journal.state(0, true));
		assertEquals(Journal.State.PROGRESS, Journal.state(3, false));
		assertEquals(Journal.State.OPEN, Journal.state(0, false));
	}

	@Test
	void nextUpTakesTheClosestToDoneAndNeverOneStepOrEarnedOnes() {
		assertTrue(Journal.closeness(4, 5, false) > Journal.closeness(3, 5, false));
		assertTrue(Journal.closeness(8, 10, false) > Journal.closeness(4, 5, false), "more steps done wins a tie");
		assertEquals(-1, Journal.closeness(0, 5, false));
		assertEquals(-1, Journal.closeness(5, 5, true));
		assertEquals(-1, Journal.closeness(1, 1, false));
		assertEquals(-1, Journal.closeness(0, 1, false));
	}

	@Test
	void aStepWithoutAGameNameIsMadeReadable() {
		assertEquals("Snowy taiga", Journal.prettify("minecraft:snowy_taiga"));
		assertEquals("Apple", Journal.prettify("apple"));
		assertEquals("Deep dark", Journal.prettify("biomes/deep_dark"));
		assertEquals("Has the recipe", Journal.prettify("has_the_recipe"));
		assertEquals("_", Journal.prettify("_"));
	}

	@Test
	void anAdvancementIsFoundByTitleOrDescriptionInAnyCase() {
		assertTrue(Journal.matches("", "Diamonds!", "Acquire diamonds"));
		assertTrue(Journal.matches("DIAMOND", "Diamonds!", "Acquire diamonds"));
		assertTrue(Journal.matches("acquire", "Diamonds!", "Acquire diamonds"));
		assertFalse(Journal.matches("nether", "Diamonds!", "Acquire diamonds"));
	}

	@Test
	void aSmallTreeFitsTheViewAndABigOneOpensAtItsRoot() {
		double[] small = Journal.fit(0, 0, 200, 100, 50, 10, 600, 300, false);
		assertTrue(small[0] <= Journal.FIT_MOST_SCALE && small[0] >= Journal.LEAST_SCALE);
		// centred: the tree's middle at the view's middle
		assertEquals(300, small[1] + 100 * small[0], 1e-9);
		assertEquals(150, small[2] + 50 * small[0], 1e-9);
		double[] big = Journal.fit(0, 0, 2000, 3000, 1500, 140, 600, 300, false);
		assertEquals(Journal.BIG_TREE_SCALE, big[0]);
		assertEquals(150, big[2] + 1500 * big[0], 1e-9);
		double[] whole = Journal.fit(0, 0, 2000, 3000, 1500, 140, 600, 300, true);
		assertEquals(Journal.LEAST_SCALE, whole[0]);
	}

	@Test
	void zoomStaysWithinItsBounds() {
		assertEquals(Journal.MOST_SCALE, Journal.zoomed(2.0, 1.5));
		assertEquals(Journal.LEAST_SCALE, Journal.zoomed(0.31, 0.5));
		assertEquals(1.5, Journal.zoomed(1.0, 1.5), 1e-9);
	}
}
