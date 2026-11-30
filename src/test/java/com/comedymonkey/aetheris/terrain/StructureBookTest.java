package com.comedymonkey.aetheris.terrain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.junit.jupiter.api.Test;

/**
 * The ray tracer's bookkeeping of its structures (StructureBook), played through as the tracer does each frame: build
 * what waits, show what is built, and destroy what was let go of only once no frame still in flight can be using it.
 * Payloads and structures are names here; what was discarded and destroyed is written down.
 */
class StructureBookTest {
	private static final int FRAMES = 3;
	private static final float[] TURNED = {0, 0, 1, 0, 1, 0, -1, 0, 0};

	private final List<String> discarded = new ArrayList<>(), destroyed = new ArrayList<>();

	private StructureBook<String, String> sections() {
		return StructureBook.inPlace(FRAMES, discarded::add, destroyed::add);
	}

	private StructureBook<String, String> moving() {
		return StructureBook.moving(FRAMES, discarded::add, destroyed::add);
	}

	/** Builds everything waiting, each structure named after what it was built from. */
	private static void buildAll(StructureBook<String, String> book) {
		StructureBook.Pending<String> next;
		while ((next = book.nextPending()) != null)
			book.built(next, "built " + next.payload());
	}

	/** What is shown this frame: key to structure, and to where it is placed. */
	private static Map<Long, String> shown(StructureBook<String, String> book) {
		Map<Long, String> shown = new TreeMap<>();
		book.forEachShown((key, built, placement) -> shown.put(key, built + (placement == null ? "" : " at " + placement.x())));
		return shown;
	}

	@Test
	void aSectionIsShownOnceBuiltAndNotBefore() {
		StructureBook<String, String> book = sections();
		book.frame(1);
		book.store(5, "mesh a");
		assertEquals(Map.of(), shown(book), "nothing until it is built");
		assertEquals(1, book.waitingCount());
		buildAll(book);
		assertEquals(Map.of(5L, "built mesh a"), shown(book));
		assertEquals(0, book.waitingCount());
		assertEquals(1, book.builtCount());
	}

	@Test
	void aSectionStoredAgainStopsBeingShownAtOnceAndIsDestroyedOnlyWhenNoFrameCanUseIt() {
		StructureBook<String, String> book = sections();
		book.frame(1);
		book.store(5, "mesh a");
		buildAll(book);
		// its mesh's range in the arena may be given to another section the moment it is stored again: the old structure,
		// whose quads the shader would read from there, must not be in the next frame
		book.store(5, "mesh b");
		assertEquals(Map.of(), shown(book), "the old structure is not shown while the new one waits");
		book.frame(2);
		book.frame(3);
		assertEquals(List.of(), destroyed, "frames 1 to 3 may still be on the GPU");
		book.frame(4);
		assertEquals(List.of("built mesh a"), destroyed, "three frames on, it is destroyed");
		buildAll(book);
		assertEquals(Map.of(5L, "built mesh b"), shown(book));
	}

	@Test
	void aMeshReplacedBeforeItWasBuiltIsDiscardedNotBuilt() {
		StructureBook<String, String> book = sections();
		book.store(5, "mesh a");
		book.store(6, "mesh x");
		book.store(5, "mesh b");
		List<String> builtFrom = new ArrayList<>();
		StructureBook.Pending<String> next;
		while ((next = book.nextPending()) != null) {
			builtFrom.add(next.payload());
			book.built(next, "built " + next.payload());
		}
		assertEquals(List.of("mesh x", "mesh b"), builtFrom, "oldest first, the out-of-date one passed over");
		assertEquals(List.of("mesh a"), discarded, "and handed back to be freed");
	}

	@Test
	void aReleasedSectionIsShownNoMoreAndWhatWaitedForItIsDiscarded() {
		StructureBook<String, String> book = sections();
		book.frame(10);
		book.store(5, "mesh a");
		buildAll(book);
		book.store(5, "mesh b");
		book.release(5);
		assertNull(book.nextPending(), "nothing left to build");
		assertEquals(List.of("mesh b"), discarded);
		assertEquals(Map.of(), shown(book));
		book.frame(13);
		assertEquals(List.of("built mesh a"), destroyed);
		book.release(99);
		book.frame(20);
		assertEquals(List.of("built mesh a"), destroyed, "letting go of what was never known changes nothing");
	}

	@Test
	void onlyTheMeshAtTheHeadOfTheLineCanHaveBeenBuilt() {
		StructureBook<String, String> book = sections();
		book.store(1, "first");
		book.store(2, "second");
		StructureBook.Pending<String> first = book.nextPending();
		book.built(first, "built first");
		assertThrows(IllegalStateException.class, () -> book.built(first, "again"));
	}

	@Test
	void sectionsArePlacedByTheirKeyAlone() {
		StructureBook<String, String> book = sections();
		book.store(1, "mesh");
		assertThrows(IllegalStateException.class, () -> book.place(1, new StructureBook.Placement(TURNED, 0, 0, 0)));
	}

	@Test
	void aMovingStructureIsShownOnlyOnceItIsBuiltAndPlaced() {
		StructureBook<String, String> book = moving();
		book.store(7, "ship");
		book.place(7, new StructureBook.Placement(TURNED, 100, 64, -3));
		assertEquals(Map.of(), shown(book), "placed but not built");
		buildAll(book);
		assertEquals(Map.of(7L, "built ship at 100.0"), shown(book));

		book.store(8, "cart");
		buildAll(book);
		assertEquals(Map.of(7L, "built ship at 100.0"), shown(book), "built but never placed: not shown");
		book.place(8, new StructureBook.Placement(TURNED, 5, 0, 0));
		book.place(7, new StructureBook.Placement(TURNED, 101, 64, -3));
		assertEquals(Map.of(7L, "built ship at 101.0", 8L, "built cart at 5.0"), shown(book), "each where it was placed last");
	}

	@Test
	void aMovingStructureGivenANewMeshGoesOnBeingShownUntilTheNewOneIsBuilt() {
		StructureBook<String, String> book = moving();
		book.frame(1);
		book.store(7, "ship");
		book.place(7, new StructureBook.Placement(TURNED, 100, 64, -3));
		buildAll(book);
		book.store(7, "ship with a mast");
		assertEquals(Map.of(7L, "built ship at 100.0"), shown(book), "the old one meanwhile, where it was");
		book.frame(2);
		buildAll(book);
		assertEquals(Map.of(7L, "built ship with a mast at 100.0"), shown(book), "the new one in its place, placed as the old was");
		book.frame(4);
		assertEquals(List.of(), destroyed, "retired at frame 2, so in flight until frame 5");
		book.frame(5);
		assertEquals(List.of("built ship"), destroyed);
	}

	@Test
	void aReleasedMovingStructureIsForgottenWithWhereItWas() {
		StructureBook<String, String> book = moving();
		book.store(7, "ship");
		book.place(7, new StructureBook.Placement(TURNED, 100, 64, -3));
		buildAll(book);
		book.release(7);
		assertEquals(Map.of(), shown(book));
		book.place(7, new StructureBook.Placement(TURNED, 1, 2, 3));
		book.store(7, "another ship");
		buildAll(book);
		assertEquals(Map.of(), shown(book), "a placement given while it was not known is not kept, nor the old one");
		book.place(9, new StructureBook.Placement(TURNED, 1, 2, 3));
		assertEquals(Map.of(), shown(book));
	}

	@Test
	void aPlacementIsNineNumbersAndKeptAsGiven() {
		assertThrows(IllegalArgumentException.class, () -> new StructureBook.Placement(new float[6], 0, 0, 0));
		float[] rotation = TURNED.clone();
		StructureBook.Placement placement = new StructureBook.Placement(rotation, 0, 0, 0);
		rotation[0] = 9;
		assertEquals(0, placement.rotation()[0], "changing the caller's numbers afterwards does not move it");
	}

	@Test
	void clearingDiscardsWhatWaitsAndDestroysEverythingElse() {
		StructureBook<String, String> book = sections();
		book.store(1, "one");
		book.store(2, "two");
		buildAll(book);
		book.store(1, "one again");
		book.store(3, "three");
		book.clear();
		assertEquals(List.of("one again", "three"), discarded);
		destroyed.sort(null);
		assertEquals(List.of("built one", "built two"), destroyed, "the retired one and the shown one alike");
		assertEquals(0, book.builtCount());
		assertEquals(0, book.waitingCount());
		assertNull(book.nextPending());
		assertTrue(shown(book).isEmpty());
	}

	/** A compacted copy takes the place of a structure's first build (RT19): the first goes as a retired one would. */
	@Test
	void aPartReplacedInPlaceIsDestroyedOnlyWhenNoFrameCanUseIt() {
		StructureBook<String, String> book = sections();
		book.frame(1);
		book.store(5, "mesh a");
		buildAll(book);
		assertEquals("built mesh a", book.builtFor(5));
		assertNull(book.builtFor(6), "nothing built for a key never given");
		book.frame(4);
		book.replaced("first build of a");
		assertEquals(Map.of(5L, "built mesh a"), shown(book), "what is shown is the caller's, changed where it stands");
		book.frame(5);
		book.frame(6);
		assertEquals(List.of(), destroyed, "frames 4 to 6 may still be reading the first build");
		book.frame(7);
		assertEquals(List.of("first build of a"), destroyed);
		// a structure let go of, or stored again, is built for its key no more
		book.release(5);
		assertNull(book.builtFor(5));
		book.store(8, "mesh c");
		buildAll(book);
		book.store(8, "mesh d");
		assertNull(book.builtFor(8), "replaced by a mesh still waiting");
		// and clearing destroys what was given up, if it is still waiting
		book.replaced("first build of c");
		book.clear();
		assertTrue(destroyed.contains("first build of c"));
	}

	@Test
	void atLeastOneFrameIsInFlight() {
		assertThrows(IllegalArgumentException.class, () -> StructureBook.<String, String>inPlace(0, discarded::add, destroyed::add));
	}
}
