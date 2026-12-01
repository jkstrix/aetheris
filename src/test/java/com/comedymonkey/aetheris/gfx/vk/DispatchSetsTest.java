package com.comedymonkey.aetheris.gfx.vk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

/** The descriptor sets kept for dispatches, let go of when anything they name is closed, found by look-up, not by a walk. */
class DispatchSetsTest {
	/** What a dispatch bound, as the device's own key is: a program and the things bound with it. */
	private record Bound(Object program, List<Object> others) {
		List<Object> named() {
			List<Object> named = new java.util.ArrayList<>(others);
			named.add(0, program);
			return named;
		}
	}

	private final DispatchSets<Bound, String> sets = new DispatchSets<>(Bound::named);
	private final Object paint = new Object(), turn = new Object(), steps = new Object(), image = new Object(), other = new Object();

	@Test
	void setsAreFoundAgainByWhatWasBound() {
		Bound bound = new Bound(paint, List.of(steps, image));
		sets.put(bound, "set 1");
		assertEquals("set 1", sets.get(new Bound(paint, List.of(steps, image))));
		assertNull(sets.get(new Bound(paint, List.of(image, steps))));
		assertThrows(IllegalStateException.class, () -> sets.put(bound, "set 2"));
	}

	@Test
	void closingSomethingNoSetNamesForgetsNothing() {
		sets.put(new Bound(paint, List.of(steps)), "set 1");
		assertFalse(sets.names(other));
		assertEquals(List.of(), sets.forget(other));
		assertEquals(1, sets.size());
	}

	@Test
	void closingSomethingForgetsEverySetThatNamesItAndOnlyThose() {
		sets.put(new Bound(paint, List.of(steps, image)), "paint");
		sets.put(new Bound(turn, List.of(image)), "turn");
		sets.put(new Bound(turn, List.of(steps)), "turn steps");
		assertEquals(List.of("paint", "turn"), sets.forget(image));
		assertEquals(1, sets.size());
		assertFalse(sets.names(image));
		assertFalse(sets.names(paint), "paint was named by a forgotten set alone");
		assertTrue(sets.names(turn));
		assertEquals(List.of("turn steps"), sets.forget(steps));
		assertEquals(0, sets.size());
		assertFalse(sets.names(turn), "nothing is left leading to a set that is gone");
	}

	@Test
	void objectsAreToldApartByIdentity() {
		String a = new String("same"), b = new String("same");
		sets.put(new Bound(paint, List.of(a)), "a");
		assertFalse(sets.names(b));
		assertEquals(List.of(), sets.forget(b));
		assertEquals(List.of("a"), sets.forget(a));
	}
}
