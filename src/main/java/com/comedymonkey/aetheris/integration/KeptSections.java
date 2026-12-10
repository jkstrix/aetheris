package com.comedymonkey.aetheris.integration;

import java.util.List;
import java.util.function.Predicate;

import it.unimi.dsi.fastutil.objects.ObjectArrayList;

/**
 * The game's visible sections that have something a walk wants (any geometry, for its layer walks; any block entities,
 * for theirs), in the order of its
 * list, kept from one frame to the next while nothing that decides them has changed (GameSectionWalk).
 * <p>
 * Which sections are kept depends on two things only: the list, and what each of its sections was last compiled to. The
 * list is emptied and made again only in places the game tells of (a new number for the list, from GameSectionWalk), and
 * the graph's update only adds to its end, which its length shows. A section's compiled state is set in two places, both
 * heard of, from any thread ({@link #changed}). So the kept list is made again only when one of those has happened, when
 * another list is walked, or when a frame went by without the walk being asked (the engine was off). Its length and its
 * two ends are also checked against the list, as a guard against a change made somewhere no one tells of.
 * <p>
 * Without those hooks, and for a list that is not the game's own (Veil's view from another camera puts its own list in
 * the game's place, and empties and fills it untold), {@code watched} is false, and it is made again once a frame, as
 * before.
 *
 * @param <S> a section
 */
final class KeptSections<S> {
	private final Predicate<S> wanted;
	private final ObjectArrayList<S> kept = new ObjectArrayList<>();
	/** Set from any thread when a section's compiled state changes in a way that can change what is kept. */
	private volatile boolean stale = true;
	private List<S> madeFrom;
	private int madeFromSize = -1;
	private S first, last;
	private long madeForList = -1;
	private long madeIn = Long.MIN_VALUE;
	private long askedIn = Long.MIN_VALUE;
	/** How many times the list has been made (for the tests). */
	int made;

	KeptSections(Predicate<S> wanted) {
		this.wanted = wanted;
	}

	/** A section's compiled state changed in a way that can change what is kept. Any thread. */
	void changed() {
		stale = true;
	}

	/**
	 * The sections of {@code visible} that are wanted, in its order, in frame {@code frame}, with {@code list} the number
	 * of the game's list as it is now; {@code watched}, whether every change to this list and to the sections is heard of
	 * (never for a list of another mod's, which empties and fills its own untold).
	 */
	ObjectArrayList<S> of(List<S> visible, long frame, long list, boolean watched) {
		int size = visible.size();
		boolean same = visible == madeFrom && size == madeFromSize;
		if (same && watched)
			same = !stale && list == madeForList && (frame == askedIn || frame == askedIn + 1)
				&& (size == 0 || visible.get(0) == first && visible.get(size - 1) == last);
		else if (same)
			same = frame == madeIn;
		askedIn = frame;
		if (!same) {
			// (cleared before the walk: a change heard of while it runs makes it again next time)
			stale = false;
			kept.clear();
			for (int i = 0; i < size; i++) {
				S section = visible.get(i);
				if (wanted.test(section))
					kept.add(section);
			}
			madeFrom = visible;
			madeFromSize = size;
			first = size == 0 ? null : visible.get(0);
			last = size == 0 ? null : visible.get(size - 1);
			madeForList = list;
			madeIn = frame;
			made++;
		}
		return kept;
	}

	/** Forgets the list, when the world is replaced or closed. */
	void forget() {
		kept.clear();
		madeFrom = null;
		madeFromSize = -1;
		first = last = null;
		madeIn = Long.MIN_VALUE;
		stale = true;
	}
}
