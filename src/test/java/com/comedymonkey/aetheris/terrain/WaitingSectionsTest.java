package com.comedymonkey.aetheris.terrain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import java.util.TreeSet;

import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.scene.SectionKey;

/** The sections waiting for a neighbour, found by column (review TR3). */
class WaitingSectionsTest {
	@Test
	void takesExactlyTheNineColumnsRound() {
		WaitingSections waiting = new WaitingSections();
		// a 5 by 5 square of columns round the origin, three sections high, negative places included
		for (int x = -2; x <= 2; x++)
			for (int z = -2; z <= 2; z++)
				for (int y = -4; y <= 4; y += 4)
					waiting.add(SectionKey.pack(x, y, z));
		assertEquals(75, waiting.size());

		Set<String> taken = new TreeSet<>();
		waiting.takeAround(-1, 0, section -> taken.add(SectionKey.x(section) + "," + SectionKey.y(section) + "," + SectionKey.z(section)));
		// columns x -2..0, z -1..1: nine columns of three
		assertEquals(27, taken.size());
		for (String each : taken) {
			String[] at = each.split(",");
			int x = Integer.parseInt(at[0]), z = Integer.parseInt(at[2]);
			assertTrue(x >= -2 && x <= 0 && z >= -1 && z <= 1, each);
		}
		assertEquals(48, waiting.size());

		// taken out once: asking again round the same place finds nothing
		waiting.takeAround(-1, 0, section -> taken.add("again"));
		assertEquals(27, taken.size());
	}

	@Test
	void addingTwiceAndRemovingKeepTheCount() {
		WaitingSections waiting = new WaitingSections();
		long a = SectionKey.pack(10, 3, -7), b = SectionKey.pack(10, 4, -7);
		waiting.add(a);
		waiting.add(a);
		waiting.add(b);
		assertEquals(2, waiting.size());
		waiting.remove(a);
		waiting.remove(a);
		assertEquals(1, waiting.size());
		waiting.remove(b);
		assertTrue(waiting.isEmpty());
		// a column emptied by removal is gone: nothing is taken from it later
		waiting.takeAround(10, -7, section -> {
			throw new AssertionError("nothing should be left");
		});
	}

	@Test
	void clearForgetsEverything() {
		WaitingSections waiting = new WaitingSections();
		for (int i = 0; i < 100; i++)
			waiting.add(SectionKey.pack(i, 0, -i));
		waiting.clear();
		assertTrue(waiting.isEmpty());
		waiting.takeAround(5, -5, section -> {
			throw new AssertionError("cleared");
		});
	}
}
