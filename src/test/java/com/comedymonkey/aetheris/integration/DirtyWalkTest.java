package com.comedymonkey.aetheris.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.Test;

import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.ObjectListIterator;

/**
 * The walk of the game's dirty sections (DirtyWalk, for GameCompileWalk): two copies of a model world from the same
 * seed, one walked as the game walks, the whole list every frame, and one by the dirty sections where that can be
 * vouched for, build and schedule the same sections in the same order every frame, through lists made again and added
 * to (a section twice included), marks from builds while the walk runs and between frames, light coming on and going,
 * another mod's list in the game's place, and frames the engine was off in.
 */
class DirtyWalkTest {
	/** A section of the model, with what the game's walk asks of it and the stamp the walk keeps on it. */
	private static final class Section {
		final int id;
		boolean dirty = true, light, near, player;
		int stampedFor, stampedAt;

		Section(int id) {
			this.id = id;
		}
	}

	/** One copy of the model world: its sections, the game's list and its number, and how its walk is given. */
	private static final class World {
		final List<Section> pool = new ArrayList<>();
		final ObjectArrayList<Section> visible = new ObjectArrayList<>();
		final ObjectArrayList<Section> other = new ObjectArrayList<>();
		final DirtyWalk<Section> walker;
		final boolean dirtyOnly;
		long number;
		int fastWalks;

		World(int size, boolean dirtyOnly) {
			this.dirtyOnly = dirtyOnly;
			for (int i = 0; i < size; i++)
				pool.add(new Section(i));
			walker = new DirtyWalk<>(new DirtyWalk.Sections<>() {
				@Override
				public int stampedFor(Section section) {
					return section.stampedFor;
				}

				@Override
				public int stampedAt(Section section) {
					return section.stampedAt;
				}

				@Override
				public void stamp(Section section, int walk, int place) {
					section.stampedFor = walk;
					section.stampedAt = place;
				}

				@Override
				public boolean dirty(Section section) {
					return section.dirty;
				}
			});
		}

		/** RenderSection.setDirty, which the mixin hears. */
		void setDirty(Section section, boolean player) {
			boolean was = section.dirty;
			section.dirty = true;
			section.player = player | (was && section.player);
			walker.dirtied(section);
		}

		/** RenderSection.reset, as a section is made, moved or let go of. */
		void reset(Section section) {
			section.dirty = true;
			walker.dirtied(section);
		}

		/** LevelRenderer.compileSections as the game writes it, over the walk it is given; what it built, in order. */
		List<String> compile(List<Section> list, boolean engineOn, boolean own) {
			ObjectListIterator<Section> walk;
			if (!dirtyOnly)
				walk = ((ObjectArrayList<Section>) list).listIterator();
			else if (!engineOn || !own) {
				walker.lose();
				walk = ((ObjectArrayList<Section>) list).listIterator();
			} else {
				walk = walker.dirtyOnly(list, number);
				if (walk != null)
					fastWalks++;
				else
					walk = walker.stamped(list, number, ((ObjectArrayList<Section>) list).listIterator());
			}
			List<String> built = new ArrayList<>();
			List<Section> later = new ArrayList<>();
			while (walk.hasNext()) {
				Section section = walk.next();
				if (section.dirty && section.light) {
					if (section.near || section.dirty && section.player) {
						built.add("now " + section.id);
						buildNow(section);
						section.dirty = false;
						section.player = false;
					} else
						later.add(section);
				}
			}
			for (Section section : later) {
				built.add("later " + section.id);
				section.dirty = false;
				section.player = false;
			}
			return built;
		}

		/** A build on the render thread: its cancelled task marks it dirty again, and some mark another section. */
		private void buildNow(Section section) {
			if (section.id % 3 == 0)
				setDirty(section, false);
			if (section.id % 5 == 0)
				setDirty(pool.get((section.id * 7 + 3) % pool.size()), false);
			if (section.id % 11 == 0)
				reset(pool.get((section.id * 13 + 1) % pool.size()));
		}
	}

	@Test
	void theSameSectionsAreBuiltInTheSameOrderEveryFrame() {
		int fast = 0;
		for (int seed = 0; seed < 40; seed++) {
			World game = new World(400, false);
			World ours = new World(400, true);
			Random random = new Random(seed);
			for (int frame = 0; frame < 2000; frame++) {
				int events = random.nextInt(6);
				for (int e = 0; e < events; e++) {
					int kind = random.nextInt(100);
					int a = random.nextInt(400);
					boolean flag = random.nextBoolean();
					if (kind < 30) {
						game.setDirty(game.pool.get(a), flag);
						ours.setDirty(ours.pool.get(a), flag);
					} else if (kind < 35) {
						game.reset(game.pool.get(a));
						ours.reset(ours.pool.get(a));
					} else if (kind < 55) {
						game.pool.get(a).light ^= true;
						ours.pool.get(a).light ^= true;
					} else if (kind < 65) {
						game.pool.get(a).near ^= true;
						ours.pool.get(a).near ^= true;
					} else if (kind < 70) {
						// the list made again for a new view
						long pick = random.nextLong();
						remake(game, pick);
						remake(ours, pick);
					} else if (kind < 75) {
						// the graph's update adds to the end, untold, now and then a section already there
						boolean again = random.nextInt(10) == 0 && !game.visible.isEmpty();
						Section added = again ? game.visible.get(random.nextInt(game.visible.size())) : game.pool.get(a);
						game.visible.add(added);
						ours.visible.add(ours.pool.get(added.id));
					} else if (kind < 76) {
						// everything rebuilt: the list emptied
						game.visible.clear();
						ours.visible.clear();
						game.number++;
						ours.number++;
					}
				}
				int how = random.nextInt(50);
				if (how == 0) {
					// Veil's view from another camera, its own list in the game's place
					long pick = random.nextLong();
					fill(game, game.other, pick);
					fill(ours, ours.other, pick);
					assertEquals(game.compile(game.other, true, false), ours.compile(ours.other, true, false), "seed " + seed + ", frame " + frame);
				}
				boolean engineOn = how != 1;
				assertEquals(game.compile(game.visible, engineOn, true), ours.compile(ours.visible, engineOn, true), "seed " + seed + ", frame " + frame);
			}
			for (int i = 0; i < 400; i++)
				assertEquals(game.pool.get(i).dirty, ours.pool.get(i).dirty);
			fast += ours.fastWalks;
		}
		// (and the walk of the dirty sections was given in most frames)
		assertEquals(true, fast > 40 * 2000 / 4, "fast walks: " + fast);
	}

	@Test
	void aSectionTwiceInTheListGivesTheWholeWalkUntilTheListIsMadeAgain() {
		World ours = new World(10, true);
		ours.visible.addAll(ours.pool);
		ours.visible.add(ours.pool.get(3));
		ours.compile(ours.visible, true, true);
		assertNull(ours.walker.dirtyOnly(ours.visible, ours.number));
		remake(ours, 1);
		ours.number++;
		ours.compile(ours.visible, true, true);
		assertNotNull(ours.walker.dirtyOnly(ours.visible, ours.number));
	}

	private static void remake(World world, long pick) {
		fill(world, world.visible, pick);
		world.number++;
	}

	private static void fill(World world, ObjectArrayList<Section> list, long pick) {
		Random random = new Random(pick);
		list.clear();
		for (Section section : world.pool)
			if (random.nextInt(3) == 0)
				list.add(section);
		// (the graph lists sections in the order it reached them, not by number)
		for (int i = list.size() - 1; i > 0; i--) {
			int j = random.nextInt(i + 1);
			Section swap = list.get(i);
			list.set(i, list.get(j));
			list.set(j, swap);
		}
	}
}
