package com.comedymonkey.worldrender.terrain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.Random;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.comedymonkey.worldrender.scene.SectionKey;

class DirtyQueueTest {
	private static long distance(long section, int x, int y, int z) {
		long dx = SectionKey.x(section) - x, dy = SectionKey.y(section) - y, dz = SectionKey.z(section) - z;
		return dx * dx + dy * dy + dz * dz;
	}

	/** Whatever is added, dealt with and added again, and wherever the camera goes, the queue hands out what a plain search of every section would. */
	@Test
	void itHandsOutTheNearestAsAPlainSearchWould() {
		Random random = new Random(7);
		DirtyQueue queue = new DirtyQueue();
		Set<Long> plain = new HashSet<>();
		int cameraX = 0, cameraY = 4, cameraZ = 0;
		for (int round = 0; round < 400; round++) {
			for (int i = random.nextInt(200); i > 0; i--) {
				long section = SectionKey.pack(random.nextInt(120) - 60, random.nextInt(24) - 4, random.nextInt(120) - 60);
				assertEquals(plain.add(section), queue.add(section));
			}
			if (random.nextInt(10) == 0)
				cameraX += random.nextInt(3) - 1;
			if (random.nextInt(40) == 0)
				cameraZ += 5;
			int count = 1 + random.nextInt(64);
			long[] nearest = queue.nearest(count, cameraX, cameraY, cameraZ);
			assertEquals(Math.min(count, plain.size()), nearest.length);
			int x = cameraX, y = cameraY, z = cameraZ;
			long[] expected = plain.stream().mapToLong(distanceOf -> distance(distanceOf, x, y, z)).sorted().limit(nearest.length).toArray();
			Set<Long> handed = new HashSet<>();
			for (int i = 0; i < nearest.length; i++) {
				assertTrue(plain.contains(nearest[i]), "a section handed out is one that is waiting");
				assertTrue(handed.add(nearest[i]), "and is handed out once");
				assertEquals(expected[i], distance(nearest[i], x, y, z), "and they come nearest first, none nearer left behind");
			}
			// most are dealt with, as the streamer deals with what it has room for
			for (long section : nearest)
				if (random.nextInt(4) != 0) {
					assertTrue(queue.remove(section));
					plain.remove(section);
				}
			assertEquals(plain.size(), queue.size());
		}
	}

	/** Joining a world at a long view distance: a hundred thousand sections wait, and 64 are taken a frame. */
	@Test
	void aWorldsWorthOfSectionsIsNotSearchedEveryFrame() {
		DirtyQueue queue = new DirtyQueue();
		for (int x = -64; x < 64; x++)
			for (int z = -64; z < 64; z++)
				for (int y = 0; y < 6; y++)
					queue.add(SectionKey.pack(x, y, z));
		assertEquals(98304, queue.size());
		long start = System.nanoTime();
		int frames = 0;
		while (queue.size() > 60000) {
			for (long section : queue.nearest(64, 0, 3, 0))
				queue.remove(section);
			frames++;
		}
		double millis = (System.nanoTime() - start) / 1.0e6 / frames;
		System.out.printf(java.util.Locale.ROOT, "DirtyQueue: %d frames of 64 sections from 98304 waiting, %.4f ms a frame, %d passes over them all%n", frames,
			millis, queue.passes());
		// the same with the search it replaced: every waiting section looked at, every frame
		it.unimi.dsi.fastutil.longs.LongOpenHashSet waiting = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
		for (int x = -64; x < 64; x++)
			for (int z = -64; z < 64; z++)
				for (int y = 0; y < 6; y++)
					waiting.add(SectionKey.pack(x, y, z));
		start = System.nanoTime();
		int plainFrames = 0;
		while (waiting.size() > 60000) {
			long[] best = new long[64], bestDistance = new long[64];
			int filled = 0;
			for (var all = waiting.iterator(); all.hasNext();) {
				long section = all.nextLong(), far = distance(section, 0, 3, 0);
				if (filled == 64 && far >= bestDistance[63])
					continue;
				int at = filled < 64 ? filled++ : 63;
				while (at > 0 && bestDistance[at - 1] > far) {
					best[at] = best[at - 1];
					bestDistance[at] = bestDistance[at - 1];
					at--;
				}
				best[at] = section;
				bestDistance[at] = far;
			}
			for (int i = 0; i < filled; i++)
				waiting.remove(best[i]);
			plainFrames++;
		}
		System.out.printf(java.util.Locale.ROOT, "DirtyQueue: the search it replaced, same work: %.4f ms a frame%n", (System.nanoTime() - start) / 1.0e6 / plainFrames);
		assertTrue(queue.passes() <= frames / 16 + 1, "a pass over every section serves many frames: " + queue.passes() + " passes in " + frames + " frames");
	}
}
