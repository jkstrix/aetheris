package com.comedymonkey.worldrender.terrain;

import java.util.Arrays;

import com.comedymonkey.worldrender.scene.SectionKey;

import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

/**
 * The sections waiting to be meshed, and which of them are nearest the camera.
 * <p>
 * Joining a world at a long view distance leaves a hundred thousand sections waiting, and the streamer asks for the
 * nearest few dozen every frame. Looking through all of them every frame to find those few cost most of a millisecond
 * a frame for as long as the world took to load. Here they are looked through once in a while: one pass picks the
 * nearest couple of thousand and puts them in order (the "front"), and the frames that follow take from the front.
 * Another pass is made when the front runs out, when the camera moves into another section (the order is then stale),
 * or when a great many sections have arrived since.
 * <p>
 * Sections that arrive between passes are kept apart and considered beside the front at every asking, so a section
 * that turns up right beside the camera is not kept waiting for the next pass. For one thread.
 */
final class DirtyQueue {
	/** How many of the nearest sections one pass puts in order. */
	private static final int FRONT = 2048;
	/** A pass is made once this many sections have arrived since the last. */
	private static final int MOST_ARRIVED = 1024;
	/** Distances (in sections, squared) are sorted into this many piles to find the nearest without sorting them all. */
	private static final int PILES = 1 << 16;

	private final LongOpenHashSet all = new LongOpenHashSet();
	/** The nearest sections as of the last pass, nearest first; some may since have left {@link #all}. */
	private long[] front = new long[0];
	private int frontAt, frontEnd;
	/** Sections added since the last pass. */
	private final LongArrayList arrived = new LongArrayList();
	private int passX, passY, passZ;
	private boolean passed;
	private final int[] piles = new int[PILES];
	private long[] packed = new long[0];
	private long passes;

	boolean add(long section) {
		if (!all.add(section))
			return false;
		arrived.add(section);
		return true;
	}

	boolean remove(long section) {
		return all.remove(section);
	}

	boolean contains(long section) {
		return all.contains(section);
	}

	void clear() {
		all.clear();
		arrived.clear();
		frontAt = frontEnd = 0;
		passed = false;
	}

	boolean isEmpty() {
		return all.isEmpty();
	}

	int size() {
		return all.size();
	}

	/** How many times all the waiting sections have been looked through; for tests and measurements. */
	long passes() {
		return passes;
	}

	/**
	 * Up to {@code count} of the waiting sections nearest the camera, nearest first. Nothing is taken out: the caller
	 * removes what it deals with.
	 *
	 * @param cameraX the section the camera is in; likewise the other two
	 */
	long[] nearest(int count, int cameraX, int cameraY, int cameraZ) {
		if (all.isEmpty())
			return new long[0];
		// what the front still holds, past any that have been dealt with
		while (frontAt < frontEnd && !all.contains(front[frontAt]))
			frontAt++;
		if (!passed || cameraX != passX || cameraY != passY || cameraZ != passZ || frontAt >= frontEnd || arrived.size() > MOST_ARRIVED)
			pass(cameraX, cameraY, cameraZ);
		// the front's next few, and whatever has arrived since the pass (less what has been dealt with), in one order
		int wanted = Math.min(count, all.size());
		long[] gathered = new long[wanted + arrived.size()];
		int found = 0;
		for (int i = frontAt; i < frontEnd && found < wanted; i++)
			if (all.contains(front[i]))
				gathered[found++] = front[i];
		for (int i = 0; i < arrived.size(); i++) {
			long section = arrived.getLong(i);
			if (all.contains(section))
				gathered[found++] = section;
			else {
				arrived.set(i, arrived.getLong(arrived.size() - 1));
				arrived.removeLong(arrived.size() - 1);
				i--;
			}
		}
		long[] order = new long[found];
		for (int i = 0; i < found; i++)
			order[i] = distance(gathered[i], cameraX, cameraY, cameraZ) << 22 | i;
		Arrays.sort(order);
		// (a section dealt with and then changed again since the pass is in the front and among the arrivals both)
		long[] nearest = new long[Math.min(wanted, found)];
		int kept = 0;
		for (int i = 0; i < found && kept < nearest.length; i++) {
			long section = gathered[(int) (order[i] & 0x3FFFFF)];
			boolean twice = false;
			for (int earlier = kept - 1; earlier >= 0 && !twice; earlier--)
				twice = nearest[earlier] == section;
			if (!twice)
				nearest[kept++] = section;
		}
		return kept == nearest.length ? nearest : Arrays.copyOf(nearest, kept);
	}

	private static long distance(long section, int cameraX, int cameraY, int cameraZ) {
		long dx = SectionKey.x(section) - cameraX, dy = SectionKey.y(section) - cameraY, dz = SectionKey.z(section) - cameraZ;
		return dx * dx + dy * dy + dz * dz;
	}

	/** Looks through every waiting section once and puts the nearest {@link #FRONT} of them in order. */
	private void pass(int cameraX, int cameraY, int cameraZ) {
		passes++;
		passed = true;
		passX = cameraX;
		passY = cameraY;
		passZ = cameraZ;
		arrived.clear();
		int keep = Math.min(FRONT, all.size());
		// how many sections lie at each distance, to find the distance the nearest `keep` of them lie within
		Arrays.fill(piles, 0);
		for (LongIterator each = all.iterator(); each.hasNext();)
			piles[(int) Math.min(distance(each.nextLong(), cameraX, cameraY, cameraZ), PILES - 1)]++;
		int within = 0, limit = 0;
		while (limit < PILES - 1 && within + piles[limit] < keep)
			within += piles[limit++];
		// those within it (a few more than `keep`, where several lie at the limit itself), sorted
		int most = within + piles[limit];
		if (packed.length < most)
			packed = new long[most];
		long[] sections = new long[most];
		int found = 0;
		for (LongIterator each = all.iterator(); each.hasNext();) {
			long section = each.nextLong();
			long distance = distance(section, cameraX, cameraY, cameraZ);
			if (Math.min(distance, PILES - 1) <= limit) {
				sections[found] = section;
				packed[found] = distance << 22 | found;
				found++;
			}
		}
		Arrays.sort(packed, 0, found);
		if (front.length < found)
			front = new long[found];
		for (int i = 0; i < found; i++)
			front[i] = sections[(int) (packed[i] & 0x3FFFFF)];
		frontAt = 0;
		frontEnd = found;
	}
}
