package com.comedymonkey.aetheris.integration;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.concurrent.ConcurrentLinkedQueue;

import it.unimi.dsi.fastutil.objects.ObjectListIterator;

/**
 * The game's walk of its visible sections to build those marked dirty, given only the visible sections that are dirty, in
 * the order the whole walk would meet them, while that can be vouched for (GameCompileWalk;
 * docs/analysis/2026-12-09-extra-fps-same-picture.md, section 3).
 * <p>
 * The game's {@code compileSections} walks its whole list of visible sections every frame, 27,733 of them at 32 chunks,
 * to find the few that are dirty, and builds or schedules those in the list's order. Here a whole walk is still given to
 * the game whenever the list may have changed since the last one (made again, emptied or added to, another mod's list in
 * its place), and each section it meets is stamped with its place as it goes, and noted if dirty. Until the list next
 * changes, the walk is given only the sections it could find dirty: those noted, and every section marked dirty since,
 * from any thread ({@link #dirtied}), that is stamped for the list as it is; sorted by place. The game asks each of them
 * the same questions as before (whether it is dirty, its light, how near), so it builds and schedules exactly what it
 * would have; a section it passes over (its light not yet on) is kept for the next walk. A section marked dirty while the
 * walk runs is put into the order still to come if its place is ahead, as the whole walk would yet meet it, and kept for
 * the next walk if not.
 * <p>
 * The whole walk is given again whenever this cannot vouch for the order: the list changed, a section in it twice (which
 * the whole walk meets twice), a section not at the place it was stamped with, the last walk not run to its end, more
 * candidates than a whole walk is worth, and in any case once every {@link #WHOLE_EVERY} walks, so that a mark set
 * somewhere no one tells of is found within that many frames. Render thread only, but {@link #dirtied}.
 *
 * @param <S> a section
 */
public final class DirtyWalk<S> {
	/** What the walk needs of a section. */
	public interface Sections<S> {
		/** The number of the whole walk that last stamped a section (0 for none yet). */
		int stampedFor(S section);

		/** Its place in that walk. */
		int stampedAt(S section);

		void stamp(S section, int walk, int place);

		boolean dirty(S section);
	}

	/** The whole walk is given at least this often. */
	static final int WHOLE_EVERY = 120;

	private final Sections<S> sections;
	private final Comparator<S> byPlace;
	/** The number of the last whole walk; 0 is never one. */
	private int stamping;
	/** The list it walked, or null when none can be vouched for. */
	private List<S> tracked;
	/** The game's number for the list as it was then (GameSectionWalk). */
	private long trackedNumber;
	private int length;
	private S first, last;
	private boolean twice;
	/** Whether the last walk given was run to its end. */
	private boolean ended;
	private int sinceWhole;
	/** Sections found dirty as they were met, and those the last walk was given. */
	private final ArrayList<S> candidates = new ArrayList<>();
	/** Sections marked dirty since, from any thread. */
	private final ConcurrentLinkedQueue<S> marked = new ConcurrentLinkedQueue<>();
	private final Whole whole = new Whole();
	private final Walk walk = new Walk();

	public DirtyWalk(Sections<S> sections) {
		this.sections = sections;
		this.byPlace = Comparator.comparingInt(sections::stampedAt);
	}

	/** A section was marked dirty (or made again, moved or let go of, which marks it dirty). Any thread. */
	public void dirtied(S section) {
		marked.add(section);
	}

	/**
	 * The walk of {@code visible}, the game's list as its number {@code number} says, given only its dirty sections; or
	 * null, for the whole walk ({@link #stamped}), where that cannot be vouched for.
	 */
	public ObjectListIterator<S> dirtyOnly(List<S> visible, long number) {
		int n = visible.size();
		if (visible != tracked || number != trackedNumber || twice || !ended || n != length || ++sinceWhole >= WHOLE_EVERY
			|| n > 0 && (visible.get(0) != first || visible.get(n - 1) != last))
			return null;
		for (S section; (section = marked.poll()) != null;)
			candidates.add(section);
		// (beyond this many a whole walk is quicker than sorting them)
		if (candidates.size() > n / 8 + 64)
			return null;
		ArrayList<S> order = walk.order;
		order.clear();
		for (int i = 0, c = candidates.size(); i < c; i++) {
			S section = candidates.get(i);
			if (sections.stampedFor(section) != stamping || !sections.dirty(section))
				continue;
			int at = sections.stampedAt(section);
			if (at >= n || visible.get(at) != section)
				return null;
			order.add(section);
		}
		order.sort(byPlace);
		// (a section can be among the candidates more than once: kept once, at its place)
		int kept = 0;
		for (int i = 0, c = order.size(); i < c; i++)
			if (kept == 0 || order.get(kept - 1) != order.get(i))
				order.set(kept++, order.get(i));
		order.subList(kept, order.size()).clear();
		// looked at again in the next walk; those the game builds are no longer dirty then and are passed over
		candidates.clear();
		candidates.addAll(order);
		ended = false;
		walk.begin(visible);
		return walk;
	}

	/**
	 * The whole walk of {@code visible}, the game's list as its number {@code number} says, as {@code all} goes through
	 * it: each section stamped with its place as it is met, and noted if dirty.
	 */
	public ObjectListIterator<S> stamped(List<S> visible, long number, ObjectListIterator<S> all) {
		stamping = stamping == Integer.MAX_VALUE ? 1 : stamping + 1;
		tracked = visible;
		trackedNumber = number;
		length = 0;
		twice = false;
		ended = false;
		sinceWhole = 0;
		candidates.clear();
		// (the whole walk reads every mark afresh; those set from now on are kept for the next)
		marked.clear();
		whole.begin(all);
		return whole;
	}

	/** Forgets the list: the whole walk is given until one is stamped again. */
	public void lose() {
		tracked = null;
		candidates.clear();
		marked.clear();
	}

	/** The whole walk, stamping as it goes. */
	private final class Whole implements ObjectListIterator<S> {
		private ObjectListIterator<S> all;

		void begin(ObjectListIterator<S> all) {
			this.all = all;
		}

		@Override
		public boolean hasNext() {
			boolean more = all.hasNext();
			if (!more && !ended) {
				ended = true;
				int n = tracked == null ? -1 : tracked.size();
				// (a walk that was not of the list as it is, place by place, vouches for nothing)
				if (n != length)
					lose();
				else if (n > 0) {
					first = tracked.get(0);
					last = tracked.get(n - 1);
				}
			}
			return more;
		}

		@Override
		public S next() {
			S section = all.next();
			int place = length++;
			if (sections.stampedFor(section) == stamping)
				twice = true;
			else
				sections.stamp(section, stamping, place);
			if (sections.dirty(section))
				candidates.add(section);
			return section;
		}

		@Override
		public boolean hasPrevious() {
			return all.hasPrevious();
		}

		@Override
		public S previous() {
			throw new UnsupportedOperationException();
		}

		@Override
		public int nextIndex() {
			return all.nextIndex();
		}

		@Override
		public int previousIndex() {
			return all.previousIndex();
		}
	}

	/** The walk of the dirty sections. */
	private final class Walk implements ObjectListIterator<S> {
		final ArrayList<S> order = new ArrayList<>();
		private List<S> visible;
		private int next;
		/** The place of the section given last, -1 before the first. */
		private int at;

		void begin(List<S> visible) {
			this.visible = visible;
			next = 0;
			at = -1;
		}

		@Override
		public boolean hasNext() {
			takeMarked();
			boolean more = next < order.size();
			if (!more)
				ended = true;
			return more;
		}

		@Override
		public S next() {
			takeMarked();
			if (next >= order.size())
				throw new NoSuchElementException();
			S section = order.get(next++);
			at = sections.stampedAt(section);
			return section;
		}

		/**
		 * Sections marked dirty since the walk began (by the build of a section it has given, or by another thread): put
		 * into the order still to come if their place is ahead of the walk, as the whole walk would meet them yet, and kept
		 * for the next walk if not, as the whole walk has passed them.
		 */
		private void takeMarked() {
			if (marked.isEmpty())
				return;
			for (S section; (section = marked.poll()) != null;) {
				if (sections.stampedFor(section) != stamping || !sections.dirty(section))
					continue;
				int place = sections.stampedAt(section);
				if (place >= visible.size() || visible.get(place) != section) {
					// (the list changed under the walk, which the game never does: the whole walk next time)
					tracked = null;
					continue;
				}
				candidates.add(section);
				if (place <= at)
					continue;
				int low = next, high = order.size();
				while (low < high) {
					int mid = (low + high) >>> 1;
					if (sections.stampedAt(order.get(mid)) < place)
						low = mid + 1;
					else
						high = mid;
				}
				if (low < order.size() && order.get(low) == section)
					continue;
				order.add(low, section);
			}
		}

		@Override
		public boolean hasPrevious() {
			return false;
		}

		@Override
		public S previous() {
			throw new UnsupportedOperationException();
		}

		@Override
		public int nextIndex() {
			throw new UnsupportedOperationException();
		}

		@Override
		public int previousIndex() {
			throw new UnsupportedOperationException();
		}
	}
}
