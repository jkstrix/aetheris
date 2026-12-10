package com.comedymonkey.aetheris.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.Test;

import it.unimi.dsi.fastutil.objects.ObjectArrayList;

/**
 * The visible sections with something wanted, kept from frame to frame (KeptSections, for GameSectionWalk): whatever
 * happens to the list and the sections, as the game does it and tells of it, the list kept is the one a walk of the
 * whole list would find, in the same order; and it is found again only when something that decides it has changed.
 */
class KeptSectionsTest {
	/** A section of the model: whether it has the thing wanted, which its compiled state decides. */
	private static final class Section {
		boolean wanted;
	}

	@Test
	void whateverTheGameDoesTheKeptListIsTheOneTheWholeWalkFinds() {
		for (int seed = 0; seed < 40; seed++) {
			Random random = new Random(seed);
			List<Section> pool = new ArrayList<>();
			for (int i = 0; i < 300; i++) {
				Section section = new Section();
				section.wanted = random.nextInt(8) == 0;
				pool.add(section);
			}
			KeptSections<Section> kept = new KeptSections<>(section -> section.wanted);
			ObjectArrayList<Section> visible = new ObjectArrayList<>();
			ObjectArrayList<Section> other = new ObjectArrayList<>();
			long frame = 0, list = 0;
			for (int step = 0; step < 3000; step++) {
				switch (random.nextInt(9)) {
					case 0 -> {
						// a build done, or a section reset: told of when it gains or loses what is wanted
						Section section = pool.get(random.nextInt(pool.size()));
						boolean now = random.nextInt(8) == 0;
						if (now != section.wanted)
							kept.changed();
						section.wanted = now;
					}
					case 1 -> {
						// the list made again for a new view
						visible.clear();
						for (Section section : pool)
							if (random.nextInt(3) == 0)
								visible.add(section);
						list++;
					}
					case 2 -> {
						// the graph's update adds newly seen sections to the end, untold
						for (int i = random.nextInt(4); i > 0; i--)
							visible.add(pool.get(random.nextInt(pool.size())));
					}
					case 3 -> {
						// everything rebuilt: the list emptied
						visible.clear();
						list++;
					}
					case 4 -> frame++;
					case 5 -> frame += 2 + random.nextInt(3); // frames the walk was not asked in (the engine off)
					case 6 -> {
						// Veil's view from another camera walks a list of its own, emptied and filled untold, so not watched,
						// in a drawing of the world of its own
						frame++;
						other.clear();
						for (Section section : pool)
							if (random.nextInt(5) == 0)
								other.add(section);
						assertEquals(whole(other), kept.of(other, frame, list, false));
						if (random.nextBoolean())
							assertEquals(whole(other), kept.of(other, frame, list, false));
					}
					default -> assertEquals(whole(visible), kept.of(visible, frame, list, true), "seed " + seed + ", step " + step);
				}
			}
		}
	}

	@Test
	void whileNothingChangesTheListIsNotFoundAgain() {
		List<Section> pool = new ArrayList<>();
		for (int i = 0; i < 100; i++) {
			Section section = new Section();
			section.wanted = i % 10 == 0;
			pool.add(section);
		}
		KeptSections<Section> kept = new KeptSections<>(section -> section.wanted);
		ObjectArrayList<Section> visible = new ObjectArrayList<>(pool);
		kept.of(visible, 1, 0, true);
		for (long frame = 1; frame < 50; frame++)
			for (int layer = 0; layer < 6; layer++)
				kept.of(visible, frame, 0, true);
		assertEquals(1, kept.made);

		// a section gaining what is wanted, the list made again, added to, another list, a frame not asked in
		pool.get(5).wanted = true;
		kept.changed();
		assertEquals(whole(visible), kept.of(visible, 50, 0, true));
		assertEquals(2, kept.made);
		assertEquals(whole(visible), kept.of(visible, 51, 1, true));
		assertEquals(3, kept.made);
		visible.add(pool.get(10));
		assertEquals(whole(visible), kept.of(visible, 52, 1, true));
		assertEquals(4, kept.made);
		kept.of(new ObjectArrayList<>(pool), 53, 1, true);
		kept.of(visible, 53, 1, true);
		assertEquals(6, kept.made);
		kept.of(visible, 55, 1, true);
		assertEquals(7, kept.made);
		kept.forget();
		kept.of(visible, 56, 1, true);
		assertEquals(8, kept.made);
	}

	@Test
	void aChangeNoOneToldOfAtEitherEndIsCaught() {
		List<Section> pool = new ArrayList<>();
		for (int i = 0; i < 20; i++) {
			Section section = new Section();
			section.wanted = true;
			pool.add(section);
		}
		KeptSections<Section> kept = new KeptSections<>(section -> section.wanted);
		ObjectArrayList<Section> visible = new ObjectArrayList<>(pool.subList(0, 10));
		kept.of(visible, 1, 0, true);
		visible.clear();
		visible.addAll(pool.subList(10, 20));
		assertEquals(whole(visible), kept.of(visible, 2, 0, true));
	}

	@Test
	void withoutTheHooksItIsFoundOnceAFrameAsBefore() {
		List<Section> pool = new ArrayList<>();
		for (int i = 0; i < 30; i++) {
			Section section = new Section();
			section.wanted = i % 3 == 0;
			pool.add(section);
		}
		KeptSections<Section> kept = new KeptSections<>(section -> section.wanted);
		ObjectArrayList<Section> visible = new ObjectArrayList<>(pool);
		for (long frame = 1; frame <= 10; frame++) {
			pool.get((int) frame).wanted ^= true;
			assertEquals(whole(visible), kept.of(visible, frame, 0, false));
			for (int layer = 0; layer < 5; layer++)
				kept.of(visible, frame, 0, false);
		}
		assertEquals(10, kept.made);
	}

	private static List<Section> whole(List<Section> visible) {
		List<Section> wanted = new ArrayList<>();
		for (Section section : visible)
			if (section.wanted)
				wanted.add(section);
		return wanted;
	}
}
