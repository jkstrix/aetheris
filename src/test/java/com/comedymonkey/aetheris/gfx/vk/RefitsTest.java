package com.comedymonkey.aetheris.gfx.vk;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.scene.SectionKey;

/**
 * When a structure may be refitted rather than built in full (Refits; review RT-A2): only while every slot holds what it
 * held at the last full build, never more than so many frames in a row, never with refitting switched off; and that the
 * sections' run says when a slot has been given to another key (PlacedRun.layout) and not when a key is only put again.
 */
class RefitsTest {
	private static long[] layout(long... numbers) {
		return numbers;
	}

	@Test
	void theSameLayoutIsRefittedUntilAFullBuildIsDueAndAnyChangeIsBuiltInFull() {
		Refits refits = new Refits(true, 60);
		long[] still = layout(100, 7, 0, 0, 3, 42);
		assertFalse(refits.mayRefit(still, still.length), "the first is built in full");
		for (int frame = 1; frame < 60; frame++)
			assertTrue(refits.mayRefit(still, still.length), "frame " + frame + " is refitted");
		assertFalse(refits.mayRefit(still, still.length), "every sixtieth in full, whatever happens");
		assertTrue(refits.mayRefit(still, still.length));
		// any number changed: an instance more or less, a slot given to another key, another set of shapes, another moving
		// structure or the same ones in another order
		for (int changed = 0; changed < still.length; changed++) {
			long[] other = still.clone();
			other[changed]++;
			assertFalse(refits.mayRefit(other, other.length), "number " + changed + " changed");
			assertTrue(refits.mayRefit(other, other.length), "and the same again is refitted");
			assertFalse(refits.mayRefit(still, still.length), "back as it was: in full");
		}
		// a moving structure more or less, at the end of the layout
		assertFalse(refits.mayRefit(layout(100, 7, 0, 0, 3, 42, 43), 7));
		assertFalse(refits.mayRefit(still, still.length));
		// only the first length numbers are read
		long[] longer = layout(100, 7, 0, 0, 3, 42, 99, 99);
		assertTrue(refits.mayRefit(longer, still.length));
		int[] counts = refits.takeCounts();
		assertEquals(1 + 1 + 2 * still.length + 2, counts[0], "full builds");
		assertEquals(59 + 1 + still.length + 1, counts[1], "refits");
		assertArrayEquals(new int[] {0, 0}, refits.takeCounts(), "counted afresh");
	}

	@Test
	void switchedOffEveryBuildIsInFullAndForgettingMakesTheNextInFull() {
		Refits off = new Refits(false, 60);
		long[] still = layout(10, 1, 0, 0, 0);
		for (int frame = 0; frame < 5; frame++)
			assertFalse(off.mayRefit(still, still.length));
		assertFalse(off.on());
		Refits on = new Refits(true, 60);
		assertFalse(on.mayRefit(still, still.length));
		assertTrue(on.mayRefit(still, still.length));
		on.forget();
		assertFalse(on.mayRefit(still, still.length), "after a build with nothing in it");
		assertTrue(on.mayRefit(still, still.length));
		assertFalse(on.mayRefit(still, 0), "nothing to say what is where: in full");
	}

	@Test
	void theSectionsRunsLayoutChangesWhenASlotIsGivenToAnotherKeyAndNotWhenAKeyIsPutAgain() {
		PlacedRun run = new PlacedRun(true, 1024, 32, 3);
		try {
			run.camera(0, 70, 0, 0.5f, 0.5f, 0.5f, 0.5, 70.5, 0.5);
			long a = SectionKey.pack(0, 4, 0), b = SectionKey.pack(1, 4, 0), c = SectionKey.pack(2, 4, 0);
			int layout = run.layout();
			run.putSection(a, 1, 10, 0, 0, 0, 0);
			assertTrue(run.layout() != layout, "a key made");
			layout = run.layout();
			run.putSection(a, 1, 11, 0, 0, 0, 0);
			assertEquals(layout, run.layout(), "built anew or compacted: its slot is the same thing's still");
			run.camera(3, 70, 0, 0.25f, 0.5f, 0.5f, 3.25, 70.5, 0.5);
			assertEquals(layout, run.layout(), "the camera moving moves every instance alike");
			run.putSection(b, 1, 12, 0, 0, 0, 0);
			run.putSection(c, 1, 13, 0, 0, 0, 0);
			layout = run.layout();
			run.remove(a);
			assertTrue(run.layout() != layout, "let go of: the last moved into its slot");
			layout = run.layout();
			run.remove(a);
			assertEquals(layout, run.layout(), "not in the run: nothing changes");
			run.reorder(new int[] {1, 0});
			assertTrue(run.layout() != layout, "put in another order");
			layout = run.layout();
			run.moveTo(5);
			assertTrue(run.layout() != layout, "moved to another first instance number");
			layout = run.layout();
			run.moveTo(5);
			assertEquals(layout, run.layout());
			run.clear();
			assertTrue(run.layout() != layout, "emptied");
		} finally {
			run.close();
		}
	}
}
