package com.comedymonkey.aetheris.trace;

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
	void theSameInputsAreKeptOnlyWhereARefitWouldBeAndAnyChangeIsRefitted() {
		Refits refits = new Refits(true, 60, true);
		long[] still = layout(100, 7, 0, 0, 3, 42), inputs = layout(5, 0, 11, 0, 123, 456);
		assertEquals(Refits.FULL, refits.decide(still, still.length, inputs, inputs.length), "the first is built in full");
		assertEquals(Refits.KEEP, refits.decide(still, still.length, inputs, inputs.length), "nothing changed: kept");
		// any input changed: refitted, and then kept while it stays so
		for (int changed = 0; changed < inputs.length; changed++) {
			long[] other = inputs.clone();
			other[changed]++;
			assertEquals(Refits.REFIT, refits.decide(still, still.length, other, other.length), "input " + changed + " changed");
			assertEquals(Refits.KEEP, refits.decide(still, still.length, other, other.length), "and the same again is kept");
			assertEquals(Refits.REFIT, refits.decide(still, still.length, inputs, inputs.length), "back as it was: refitted, not kept");
		}
		// an instance more or less among the inputs
		assertEquals(Refits.REFIT, refits.decide(still, still.length, layout(5, 0, 11, 0, 123, 456, 789), 7));
		assertEquals(Refits.REFIT, refits.decide(still, still.length, inputs, inputs.length));
		// only the first givenLength are read
		assertEquals(Refits.KEEP, refits.decide(still, still.length, layout(5, 0, 11, 0, 123, 456, 99), inputs.length));
		// the layout changed: in full, whatever the inputs say
		long[] moved = layout(100, 8, 0, 0, 3, 42);
		assertEquals(Refits.FULL, refits.decide(moved, moved.length, inputs, inputs.length));
		assertEquals(Refits.KEEP, refits.decide(moved, moved.length, inputs, inputs.length));
		// forgotten (a build with nothing in it): in full, and the inputs are not taken as known
		refits.forget();
		assertEquals(Refits.FULL, refits.decide(moved, moved.length, inputs, inputs.length));
		assertEquals(Refits.KEEP, refits.decide(moved, moved.length, inputs, inputs.length));
		// inputs not known: never kept, and the next known ones are refitted
		assertEquals(Refits.REFIT, refits.decide(moved, moved.length, null, 0));
		assertEquals(Refits.REFIT, refits.decide(moved, moved.length, inputs, inputs.length));
		assertEquals(Refits.KEEP, refits.decide(moved, moved.length, inputs, inputs.length));
		assertTrue(refits.takeKept() > 0);
		assertEquals(0, refits.takeKept(), "counted afresh");
	}

	@Test
	void keptFramesCountTowardsTheFullBuildsSoTheyComeOnTheFramesTheyCameOnBefore() {
		// The same frames given to one that refits and one that keeps as well: every full build on the same frame, every
		// frame kept one the other refitted, and kept only where the inputs are those of its last build or refit.
		Refits refitting = new Refits(true, 60), keeping = new Refits(true, 60, true);
		java.util.Random random = new java.util.Random(20261209);
		long[] layout = layout(100, 7, 0, 0, 3, 42), inputs = layout(1, 0, 1, 0, 9, 9, 9, 9);
		long[] lastGiven = null;
		int kept = 0, full = 0;
		for (int frame = 0; frame < 2000; frame++) {
			int roll = random.nextInt(100);
			if (roll < 2)
				layout[1]++;
			else if (roll < 20)
				inputs[random.nextInt(inputs.length)]++;
			boolean refit = refitting.mayRefit(layout, layout.length);
			int how = keeping.decide(layout, layout.length, inputs, inputs.length);
			assertEquals(refit, how != Refits.FULL, "frame " + frame + ": a full build on the same frame");
			if (how == Refits.KEEP) {
				kept++;
				assertArrayEquals(lastGiven, inputs, "frame " + frame + ": kept only with the inputs of its last build or refit");
			} else {
				lastGiven = inputs.clone();
				if (how == Refits.FULL)
					full++;
			}
		}
		assertTrue(kept > 0 && full > 2, "kept " + kept + ", in full " + full);
		assertEquals(refitting.takeCounts()[0], keeping.takeCounts()[0], "as many full builds");
	}

	@Test
	void switchedOffNothingIsKept() {
		long[] still = layout(10, 1, 0, 0, 0), inputs = layout(1, 2, 3);
		Refits noKeeping = new Refits(true, 60, false);
		assertEquals(Refits.FULL, noKeeping.decide(still, still.length, inputs, inputs.length));
		for (int frame = 0; frame < 5; frame++)
			assertEquals(Refits.REFIT, noKeeping.decide(still, still.length, inputs, inputs.length));
		assertFalse(noKeeping.keeps());
		Refits noRefits = new Refits(false, 60, true);
		for (int frame = 0; frame < 5; frame++)
			assertEquals(Refits.FULL, noRefits.decide(still, still.length, inputs, inputs.length), "with refitting off, every build is in full");
		assertFalse(noRefits.keeps());
		assertEquals(0, noRefits.takeKept());
	}

	@Test
	void aRunsEditsChangeWheneverAnInstanceMayHaveChangedAndOnlyThen() {
		PlacedRun run = new PlacedRun(true, 1024, 32, 3);
		try {
			run.camera(0, 70, 0, 0.5f, 0.5f, 0.5f, 0.5, 70.5, 0.5);
			long a = SectionKey.pack(0, 4, 0), b = SectionKey.pack(1, 4, 0), c = SectionKey.pack(2, 4, 0);
			long edits = run.edits();
			run.putSection(a, 1, 10, 0, 0, 0, 0);
			assertTrue(run.edits() != edits, "a key made");
			edits = run.edits();
			run.putSection(a, 1, 10, 0, 0, 0, 0);
			assertTrue(run.edits() != edits, "put again, even as it was");
			edits = run.edits();
			run.putSection(a, 1, 11, 0, 0, 0, 0);
			assertTrue(run.edits() != edits, "built anew or compacted: another structure, though its slot is the same");
			run.putSection(b, 1, 12, 0, 0, 0, 0);
			run.putSection(c, 1, 13, 0, 0, 0, 0);
			// nothing that changes an instance: the same edits, and the same bytes
			edits = run.edits();
			byte[] before = bytes(run);
			run.camera(0, 70, 0, 0.5f, 0.5f, 0.5f, 0.5, 70.5, 0.5);
			run.remove(SectionKey.pack(9, 9, 9));
			run.moveTo(0);
			long instances = org.lwjgl.system.MemoryUtil.nmemAlloc(1 << 20), table = org.lwjgl.system.MemoryUtil.nmemAlloc(1 << 20);
			run.writeTo(0, run.count(), instances, table);
			org.lwjgl.system.MemoryUtil.nmemFree(instances);
			org.lwjgl.system.MemoryUtil.nmemFree(table);
			assertEquals(edits, run.edits(), "the camera where it was, a key not in the run let go of, the same first number, a region written");
			assertArrayEquals(before, bytes(run));
			// the camera moved, even by a fraction: every place
			run.camera(0, 70, 0, 0.25f, 0.5f, 0.5f, 0.25, 70.5, 0.5);
			assertTrue(run.edits() != edits, "the camera moved");
			edits = run.edits();
			run.remove(b);
			assertTrue(run.edits() != edits, "let go of");
			edits = run.edits();
			run.reorder(new int[] {1, 0});
			assertTrue(run.edits() != edits, "put in another order");
			edits = run.edits();
			run.moveTo(5);
			assertTrue(run.edits() != edits, "moved to another first instance number");
			edits = run.edits();
			run.clear();
			assertTrue(run.edits() != edits, "emptied");
		} finally {
			run.close();
		}
	}

	@Test
	void farTerrainsRunSaysAPatchAddedOrDroppedAndNotAnotherFirstNumber() {
		// Far terrain's own top level is built from the run's instances alone (writeApart): it may be refitted while the
		// same patches are in the same entries, whatever the run's first instance number, and in full when one is added,
		// dropped or put in another order (PlacedRun.entries).
		PlacedRun run = new PlacedRun(false, 1024, 32, 3);
		try {
			run.camera(0, 0, 0, 0, 0, 0, 0.5, 70.5, 0.5);
			com.comedymonkey.aetheris.terrain.StructureBook.Placement where = new com.comedymonkey.aetheris.terrain.StructureBook.Placement(
				new float[] {4, 0, 0, 0, 1, 0, 0, 0, 4}, 1024, 0, 2048);
			int entries = run.entries();
			run.putPlaced(1, where, 0x20, 0, 10, 0, 0, 3, 0);
			run.putPlaced(2, where, 0x20, 0, 11, 0, 0, 3, 0);
			assertTrue(run.entries() != entries, "patches added");
			Refits refits = new Refits(true, 60, true);
			long[] layout = {run.count(), run.entries()}, inputs = {run.edits(), 0};
			assertEquals(Refits.FULL, refits.decide(layout, 2, inputs, 2));
			entries = run.entries();
			long edits = run.edits();
			run.moveTo(4000);
			run.putPlaced(1, where, 0x20, 1, 12, 0, 0, 3, 0);
			run.camera(0, 0, 0, 0, 0, 0, 1.5, 70.5, 0.5);
			assertEquals(entries, run.entries(), "another first number, a patch built anew or shown otherwise, the camera moved");
			assertTrue(run.edits() != edits, "and yet the instances' bytes are not the same");
			layout = new long[] {run.count(), run.entries()};
			inputs = new long[] {run.edits(), 0};
			assertEquals(Refits.REFIT, refits.decide(layout, 2, inputs, 2), "the same patches in the same slots: refitted");
			assertEquals(Refits.KEEP, refits.decide(layout, 2, inputs, 2), "nothing more: kept");
			inputs[1]++;
			assertEquals(Refits.REFIT, refits.decide(layout, 2, inputs, 2), "a patch's structure built or compacted: refitted, not kept");
			run.putPlaced(3, where, 0x20, 0, 13, 0, 0, 3, 0);
			assertTrue(run.entries() != entries, "a patch added");
			entries = run.entries();
			run.remove(2);
			assertTrue(run.entries() != entries, "a patch dropped");
			entries = run.entries();
			run.reorder(new int[] {1, 0});
			assertTrue(run.entries() != entries, "put in another order");
			entries = run.entries();
			run.remove(99);
			assertEquals(entries, run.entries(), "one not in the run");
			assertEquals(Refits.FULL, refits.decide(new long[] {run.count(), run.entries()}, 2, new long[] {run.edits(), 1}, 2), "a patch added or dropped: in full");
			run.clear();
			assertTrue(run.entries() != entries, "emptied");
		} finally {
			run.close();
		}
	}

	/** The run's instances, as they are in ordinary memory. */
	private static byte[] bytes(PlacedRun run) {
		byte[] all = new byte[run.count() * PlacedRun.INSTANCE_BYTES];
		for (int i = 0; i < all.length; i++)
			all[i] = org.lwjgl.system.MemoryUtil.memGetByte(run.instance(0) + i);
		return all;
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
