package com.comedymonkey.aetheris.integration;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.concurrent.ConcurrentLinkedQueue;

import it.unimi.dsi.fastutil.objects.ObjectListIterator;

/**
 * The game's walk of its visible sections to build those marked dirty, given only the visible sections that are dirty,
 * in the order the full walk would meet them (review of the CPU at 32 chunks, docs/reviews/2026-12-03-cpu-at-32-chunks.md,
 * change D; GameCompileWalk is this for the game's own sections, and says where each call comes from).
 * <p>
 * The game's {@code compileSections} walks its whole list of visible sections every frame, 27,733 of them at 32 chunks,
 * to find the few marked dirty, and builds or schedules those in the list's order. Here every visible section that is
 * dirty is known without the walk, from three things kept up to date as they happen:
 * <ul>
 * <li>each section's place in the list, stamped on it as the list is made again or added to ({@link #rebuildBegun},
 * {@link #added}, {@link #appendBegun}), with a number that changes each time the list is made again, so a stamp from
 * an older list counts for nothing;</li>
 * <li>the sections found dirty as they were stamped, and those the last walk was given (some stay dirty: those the game
 * did not build, their light not yet on);</li>
 * <li>every section marked dirty since the last walk, from any thread ({@link #dirtied}).</li>
 * </ul>
 * Those of them that are dirty and stamped for the list as it is now are given to the walk in the order of their
 * places, so it meets the same dirty sections in the same order as the full walk, and asks each the same questions
 * (whether it is dirty, its light, how near): it builds and schedules exactly what it would have. A section marked dirty
 * while the walk runs, by the build of an earlier one, is put into the walk's remaining order if its place is still
 * ahead, as the full walk would yet meet it, and kept for the next walk if not. A section the walk was given that is no
 * longer dirty is asked and passed over by the game, as in the full walk.
 * <p>
 * Whatever this cannot account for gives the full walk back ({@link #walk} answers null) until the list is next made
 * again: a walk of a list it did not stamp (Veil's view from another camera puts its own list in the game's place), a
 * list whose length is not what its stamps say (the game empties it when the world is replaced), a section not at the
 * place it was stamped with, or a section in the list twice ({@link #twice}). Render thread only, but {@link #dirtied}.
 *
 * @param <S> a section
 */
public final class DirtySectionWalk<S> {
	/** What the walk needs of a section. */
	public interface Sections<S> {
		/** The list a section was last stamped for (0 for none yet). */
		int stampedFor(S section);

		/** Its place in that list. */
		int stampedAt(S section);

		void stamp(S section, int list, int place);

		boolean dirty(S section);
	}

	private final Sections<S> sections;
	private final Comparator<S> byPlace;
	/** The list the stamps are for, or null while they are for none (the full walk is given back). */
	private List<S> tracked;
	/** The number of the list as it is now; 0 is never one. */
	private int list;
	/** How long the stamps say the list is. */
	private int length;
	private boolean rebuilding;
	/**
	 * Whether the list has a section twice. The full walk meets such a section at each place, and schedules it twice
	 * when it is dirty at both (it marks those it schedules as built only after the walk), which one place a section
	 * cannot say; so the full walk is given until the list is next made again. The graph adds each section once as it
	 * makes the list, and twice only in the moment its update has added sections of a new graph to the end of the old
	 * list, before the list is made again from the new one.
	 */
	private boolean twice;
	/** Sections found dirty as they were stamped, and those the last walk was given. */
	private final ArrayList<S> candidates = new ArrayList<>();
	/** Sections marked dirty since the last walk, from any thread. */
	private final ConcurrentLinkedQueue<S> marked = new ConcurrentLinkedQueue<>();
	private final Walk walk = new Walk();

	public DirtySectionWalk(Sections<S> sections) {
		this.sections = sections;
		this.byPlace = Comparator.comparingInt(sections::stampedAt);
	}

	/** A section was marked dirty (or made again, which marks it dirty). Any thread. */
	public void dirtied(S section) {
		marked.add(section);
	}

	/**
	 * {@code visible} is about to be made again from the start (the game has just emptied it). Every section the old list
	 * had is forgotten: what is dirty in the new one is found as it is added, and the sections marked since the last walk
	 * are let go of, as each one in the new list is looked at afresh (after they are let go of, so none marked meanwhile
	 * is missed).
	 */
	public void rebuildBegun(List<S> visible) {
		list = list == Integer.MAX_VALUE ? 1 : list + 1;
		tracked = visible;
		rebuilding = true;
		twice = false;
		candidates.clear();
		marked.clear();
		length = 0;
		// (the game empties the list first; anything left in it is stamped where it is)
		for (int i = 0, n = visible.size(); i < n; i++)
			note(visible.get(i), i);
	}

	/**
	 * The game's own add to {@code visible} while it is made again, which found it {@code before} long and was asked to
	 * add {@code section}.
	 */
	public void added(List<S> visible, int before, S section) {
		if (!rebuilding || visible != tracked)
			return;
		int now = visible.size();
		if (now == before)
			return;
		if (before != length || now != before + 1 || visible.get(before) != section) {
			lose();
			return;
		}
		note(section, before);
	}

	/** {@code visible} has been made again. */
	public void rebuildEnded(List<S> visible) {
		if (!rebuilding)
			return;
		rebuilding = false;
		if (visible != tracked || visible.size() != length)
			lose();
	}

	/**
	 * The game is about to bring its visible sections up to date for sections built or loaded since the last frame,
	 * which adds those newly seen to the end of {@code visible}. Answers its length now, for {@link #appendEnded}.
	 */
	public int appendBegun(List<S> visible) {
		return visible.size();
	}

	/** The update {@link #appendBegun} spoke of is done: what it added is stamped. */
	public void appendEnded(List<S> visible, int from) {
		if (tracked == null || visible != tracked)
			return;
		int now = visible.size();
		if (from != length || now < from) {
			lose();
			return;
		}
		for (int i = from; i < now; i++)
			note(visible.get(i), i);
	}

	/**
	 * What the game's walk of {@code visible} to build its dirty sections is to go through: its dirty sections, in the
	 * order of their places; or null, for the walk of the whole list, when this cannot vouch for that.
	 */
	public ObjectListIterator<S> walk(List<S> visible) {
		if (visible != tracked || rebuilding) {
			if (tracked == null)
				marked.clear();
			return null;
		}
		int n = visible.size();
		if (n != length) {
			lose();
			return null;
		}
		if (twice) {
			// (the list made again reads every mark afresh)
			marked.clear();
			return null;
		}
		for (S section; (section = marked.poll()) != null;)
			candidates.add(section);
		ArrayList<S> order = walk.order;
		order.clear();
		for (int i = 0, c = candidates.size(); i < c; i++) {
			S section = candidates.get(i);
			if (sections.stampedFor(section) != list || !sections.dirty(section))
				continue;
			int at = sections.stampedAt(section);
			if (at >= n || visible.get(at) != section) {
				lose();
				return null;
			}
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
		walk.begin(visible);
		return walk;
	}

	/** Forgets the list, so the full walk is given back until it is next made again. */
	public void lose() {
		tracked = null;
		rebuilding = false;
		twice = false;
		list = list == Integer.MAX_VALUE ? 1 : list + 1;
		length = 0;
		candidates.clear();
		marked.clear();
	}

	/** Whether the stamps are for a list (for the tests). */
	boolean tracking() {
		return tracked != null;
	}

	/**
	 * A section found at {@code place} in the list: stamped, and a candidate if dirty; or, if it was stamped for this
	 * list already, the list has it twice, and the full walk is given until the list is next made again.
	 */
	private void note(S section, int place) {
		length = place + 1;
		if (sections.stampedFor(section) == list) {
			twice = true;
			return;
		}
		sections.stamp(section, list, place);
		if (sections.dirty(section))
			candidates.add(section);
	}

	/** The walk the game is given; one, used again each frame. */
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
			return next < order.size();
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
		 * into the order still to come if their place is ahead of the walk, as the full walk would meet them yet, and kept
		 * for the next walk if not, as the full walk has passed them.
		 */
		private void takeMarked() {
			if (marked.isEmpty())
				return;
			for (S section; (section = marked.poll()) != null;) {
				if (sections.stampedFor(section) != list || !sections.dirty(section))
					continue;
				int place = sections.stampedAt(section);
				if (place >= visible.size() || visible.get(place) != section) {
					// (the list changed under the walk, which the game never does: the full walk from the next frame)
					lose();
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
