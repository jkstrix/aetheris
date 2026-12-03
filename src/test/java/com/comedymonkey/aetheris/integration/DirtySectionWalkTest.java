package com.comedymonkey.aetheris.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.Test;

import it.unimi.dsi.fastutil.objects.ObjectArrayList;

/**
 * The walk of the dirty sections against the game's walk of all its visible sections (DirtySectionWalk; review of the
 * CPU at 32 chunks, change D), on a model of the game's sections, their dirty marks and its list of visible sections.
 * Two copies of the same world are run side by side from the same seed, one walked as the game walks and one walked
 * with the dirty sections alone, through everything the game does to them: the list made again (with a section twice in
 * it now and then), sections added to its end, marks set (on the render thread and as a worker's cancelled build would),
 * sections moved, light coming on, a build that marks another section dirty, the list emptied as when the world is
 * replaced, and a walk of another list in its place (Veil's other camera). Each frame both must build the same sections
 * in the same order, the same of them at once, and be left with the same marks.
 */
class DirtySectionWalkTest {
	/** A section of the model: the game's mark and its light, and the stamp the mixin keeps on it. */
	private static final class Section {
		final int id;
		boolean dirty = true, fromPlayer, light = true;
		int list, place;

		Section(int id) {
			this.id = id;
		}
	}

	private static final DirtySectionWalk.Sections<Section> SECTIONS = new DirtySectionWalk.Sections<>() {
		@Override
		public int stampedFor(Section section) {
			return section.list;
		}

		@Override
		public int stampedAt(Section section) {
			return section.place;
		}

		@Override
		public void stamp(Section section, int list, int place) {
			section.list = list;
			section.place = place;
		}

		@Override
		public boolean dirty(Section section) {
			return section.dirty;
		}
	};

	/** One copy of the world; {@code walk} null for the game's own walk. */
	private static final class World {
		final Section[] all;
		final ObjectArrayList<Section> visible = new ObjectArrayList<>();
		final ObjectArrayList<Section> other = new ObjectArrayList<>();
		final DirtySectionWalk<Section> walk;
		final Random random;
		int dirtyWalks;

		World(int sections, long seed, boolean dirtyOnly) {
			all = new Section[sections];
			for (int i = 0; i < sections; i++)
				all[i] = new Section(i);
			walk = dirtyOnly ? new DirtySectionWalk<>(SECTIONS) : null;
			random = new Random(seed);
		}

		/** The game's setDirty (also a worker's cancelled build). */
		void setDirty(Section section, boolean fromPlayer) {
			boolean was = section.dirty;
			section.dirty = true;
			section.fromPlayer = fromPlayer | (was && section.fromPlayer);
			if (walk != null)
				walk.dirtied(section);
		}

		/** The game's reset: the section moved or emptied. */
		void reset(Section section) {
			section.dirty = true;
			if (walk != null)
				walk.dirtied(section);
		}

		Section any() {
			return all[random.nextInt(all.length)];
		}

		/** applyFrustum: emptied, then the graph's sections in view added one by one. */
		void rebuild() {
			visible.clear();
			if (walk != null)
				walk.rebuildBegun(visible);
			// (the graph's sections in view, each once; now and then one twice, which the game does not do here)
			List<Section> shuffled = new ArrayList<>(List.of(all));
			java.util.Collections.shuffle(shuffled, random);
			int n = random.nextInt(all.length);
			for (int i = 0; i < n; i++) {
				Section section = random.nextInt(200) == 0 && !visible.isEmpty() ? visible.get(random.nextInt(visible.size())) : shuffled.get(i);
				int before = visible.size();
				visible.add(section);
				if (walk != null)
					walk.added(visible, before, section);
			}
			if (walk != null)
				walk.rebuildEnded(visible);
		}

		/** The graph's update in setupRender: sections newly seen added to the end. */
		void append() {
			int from = walk != null ? walk.appendBegun(visible) : visible.size();
			// (sections newly seen; now and then one already in the list, as when a new graph's are added to the old list)
			for (int i = random.nextInt(6); i > 0; i--) {
				Section section = any();
				if (!visible.contains(section) || random.nextInt(20) == 0)
					visible.add(section);
			}
			if (walk != null)
				walk.appendEnded(visible, from);
		}

		/** compileSections, as the game has it; what it builds, in order, "s" at once and "a" scheduled. */
		List<String> compile(boolean otherCamera) {
			ObjectArrayList<Section> list = otherCamera ? other : visible;
			Iterator<Section> sections = null;
			if (walk != null) {
				sections = walk.walk(list);
				if (sections != null)
					dirtyWalks++;
			}
			if (sections == null)
				sections = list.iterator();
			List<String> built = new ArrayList<>();
			List<Section> later = new ArrayList<>();
			while (sections.hasNext()) {
				Section section = sections.next();
				if (section.dirty && section.light) {
					boolean near = random.nextInt(5) == 0;
					if (near || section.fromPlayer) {
						built.add("s" + section.id);
						// a build now can mark another section dirty, ahead of the walk or behind it
						if (random.nextInt(3) == 0)
							setDirty(any(), false);
						section.dirty = false;
						section.fromPlayer = false;
					} else {
						later.add(section);
					}
				}
			}
			for (Section section : later) {
				built.add("a" + section.id);
				section.dirty = false;
				section.fromPlayer = false;
			}
			return built;
		}

		/** One frame of the game: some of what it does, then the walk. */
		List<String> frame() {
			for (int i = random.nextInt(4); i > 0; i--)
				setDirty(any(), random.nextBoolean());
			if (random.nextInt(8) == 0)
				reset(any());
			if (random.nextInt(6) == 0) {
				Section section = any();
				section.light = !section.light;
			}
			if (random.nextInt(10) == 0)
				for (Section section : all)
					section.light = true;
			int what = random.nextInt(100);
			if (what < 12)
				rebuild();
			else if (what < 40)
				append();
			else if (what < 42)
				visible.clear();
			else if (what < 44) {
				append();
				rebuild();
			}
			boolean otherCamera = random.nextInt(30) == 0;
			if (otherCamera) {
				other.clear();
				for (int i = random.nextInt(all.length); i > 0; i--)
					other.add(any());
			}
			return compile(otherCamera);
		}

		List<Boolean> marks() {
			List<Boolean> marks = new ArrayList<>();
			for (Section section : all)
				marks.add(section.dirty);
			return marks;
		}
	}

	@Test
	void theDirtyWalkBuildsWhatTheWholeWalkBuildsInTheSameOrder() {
		for (long seed = 1; seed <= 40; seed++) {
			World whole = new World(200, seed, false), dirty = new World(200, seed, true);
			int built = 0;
			for (int frame = 0; frame < 2000; frame++) {
				List<String> expected = whole.frame();
				assertEquals(expected, dirty.frame(), "seed " + seed + ", frame " + frame);
				assertEquals(whole.marks(), dirty.marks(), "seed " + seed + ", frame " + frame);
				built += expected.size();
			}
			assertTrue(built > 1000, "the model builds sections (" + built + ")");
			// (the model empties its list, walks another and has a section twice far more often than the game, each of
			// which gives the full walk until the list is next made again)
			assertTrue(dirty.dirtyWalks > 500, "many frames are walked by the dirty sections alone (" + dirty.dirtyWalks + " of 2000)");
		}
	}

	@Test
	void theWalkIsGivenTheDirtySectionsInTheListsOrder() {
		World world = new World(10, 0, true);
		for (Section section : world.all)
			section.dirty = false;
		// the list made again: 7, 3, 9, 1, 5
		world.visible.clear();
		world.walk.rebuildBegun(world.visible);
		for (int id : new int[] { 7, 3, 9, 1, 5 }) {
			int before = world.visible.size();
			world.visible.add(world.all[id]);
			world.walk.added(world.visible, before, world.all[id]);
		}
		world.walk.rebuildEnded(world.visible);
		world.setDirty(world.all[5], false);
		world.setDirty(world.all[3], false);
		world.setDirty(world.all[0], false); // not in view
		world.setDirty(world.all[7], false);
		Iterator<Section> walk = world.walk.walk(world.visible);
		assertNotNull(walk);
		List<Integer> given = new ArrayList<>();
		while (walk.hasNext()) {
			Section section = walk.next();
			given.add(section.id);
			// building 3 marks 1 (ahead) and 7 (behind) dirty
			if (section.id == 3) {
				world.all[7].dirty = false;
				world.setDirty(world.all[1], false);
				world.setDirty(world.all[7], false);
			}
		}
		assertEquals(List.of(7, 3, 1, 5), given);
		// the next walk meets 7 (marked again behind the walk) and 0 is still not in view; the rest are dirty yet too,
		// as nothing here built them
		walk = world.walk.walk(world.visible);
		given.clear();
		while (walk.hasNext())
			given.add(walk.next().id);
		assertEquals(List.of(7, 3, 1, 5), given);
	}

	@Test
	void whatItCannotVouchForGivesTheWholeWalkBack() {
		World world = new World(10, 0, true);
		assertNull(world.walk.walk(world.visible), "before the list is first made");
		world.rebuild();
		assertNotNull(world.walk.walk(world.visible));
		assertNull(world.walk.walk(world.other), "another list in the game's place");
		assertNotNull(world.walk.walk(world.visible), "and the game's own again");
		world.visible.add(world.all[0]);
		assertNull(world.walk.walk(world.visible), "a list changed where nothing stamped it");
		assertFalse(world.walk.tracking());
		world.append();
		assertNull(world.walk.walk(world.visible), "until it is made again");
		world.rebuild();
		assertTrue(world.walk.tracking());
		assertNotNull(world.walk.walk(world.visible));
	}
}
