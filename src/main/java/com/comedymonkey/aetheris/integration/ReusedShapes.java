package com.comedymonkey.aetheris.integration;

import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.Map;

/**
 * Which things' quads a capture copies from the capture before rather than drawing them again (EntityCapture): a
 * creature that has not moved, turned or changed since keeps the quads it was drawn as, in a writer that keeps the last
 * capture's (ShapeWriter). Drawing a creature again through the game's renderer is most of what a capture costs
 * (docs/phases/15-cost-of-entities-in-the-ray-scene.md), and before this every creature in reach was drawn again
 * whenever any one of them moved.
 * <p>
 * A thing is told by a mark the caller works out each frame from whatever of it says it may have changed
 * (EntityCapture.mark: where it is, which way it faces, its tick, its pose and equipment, its synched data). What a mark
 * cannot see is what moves between ticks without changing any of that (an idle player's arms swaying with the time, a
 * spinning item, a model turned towards the camera): such a thing comes out otherwise when drawn at another moment of the
 * same tick. So the first time in each tick that a thing would be copied it is drawn instead and compared with what it
 * was (it is "tried"): the same, and it is copied for the rest of the tick; not the same, and it is drawn afresh in every
 * capture for the rest of the tick, as every thing used to be. A thing found steady through a tick, drawn at the next
 * because its tick is in its mark, and coming out the same, is steady through that tick too without being tried (see
 * {@link #drawn}): a creature standing still is drawn once a tick. Its quads are therefore always what drawing it would
 * give, but for a thing that does not change between two moments of a tick and yet does between two others, or that
 * starts to change between ticks with nothing in its mark to say so (an animation the server starts by an entity event, a
 * sheep putting its head down to eat): that is drawn afresh from the next tick, a twentieth of a second later.
 * <p>
 * Quads are copied only from the capture just before, while the textures' means they were written with still hold
 * (TextureLooks.generation), and when none of them was written with a texture not yet known or cut off by the writer's
 * limit. The order things come in is the caller's, so the quads come out in the order drawing them all would give.
 * <p>
 * Knows nothing of the game: a thing is any object, kept apart from others by identity. Render thread only.
 */
final class ReusedShapes {
	/** What is known of a thing from the capture it was last written down in. */
	private static final class Entry {
		long mark;
		/** Where its quads are in that capture's writing, and how many. */
		int from, count;
		/** The capture, and the textures' generation, it was written down in. */
		long capture;
		int generation;
		/** Whether its quads may be copied: none of them unknown or cut off. */
		boolean whole;
		/** The tick it was last written down in. */
		long tickTaken = Long.MIN_VALUE;
		/** The tick it was found the same at another moment of the tick (so copied for the rest of it), and the tick it was found not to be. */
		long steadyTick = Long.MIN_VALUE, changingTick = Long.MIN_VALUE;
	}

	private final ShapeWriter writer;
	private final Map<Object, Entry> entries = new IdentityHashMap<>();
	private long capture, tick;
	private int generation;
	/** The thing being drawn: its entry, where its quads begin, how many unknown quads there were before it, whether it is being tried, and where it was. */
	private Entry drawing;
	private int drawingFrom, drawingUnknown, triedFrom, triedCount;
	private boolean trying, wasSteady;
	/** How many things the capture drew, copied and tried (the last two also drawn): for measuring and the engine's report. */
	private int drawn, copied, tried;

	/** @param writer a writer that keeps the last capture's quads ({@link ShapeWriter#ShapeWriter(int, boolean)}) */
	ReusedShapes(ShapeWriter writer) {
		this.writer = writer;
	}

	/**
	 * A capture begins, after the writer's ({@link ShapeWriter#begin}).
	 *
	 * @param gameTick   the game's tick now: a thing found the same at another moment of a tick is copied for the rest of it
	 * @param generation the textures' generation now (TextureLooks.generation)
	 */
	void begin(long gameTick, int generation) {
		capture++;
		tick = gameTick;
		this.generation = generation;
		drawing = null;
		drawn = copied = tried = 0;
	}

	/**
	 * The next thing, in the order the capture takes them: its quads are copied from the last capture where they cannot
	 * have changed, and this says so; otherwise it is to be drawn into the writer now, and {@link #drawn} called after.
	 *
	 * @param key  the thing, by identity
	 * @param mark what of it says it may have changed, worked out now
	 * @return whether its quads were copied (and it is not to be drawn)
	 */
	boolean reuse(Object key, long mark) {
		writer.thing();
		Entry entry = entries.get(key);
		if (entry == null) {
			entry = new Entry();
			entries.put(key, entry);
		}
		boolean last = entry.whole && entry.capture == capture - 1 && entry.generation == generation, same = last && entry.mark == mark;
		if (same && entry.steadyTick == tick && entry.changingTick != tick) {
			int at = writer.quads();
			entry.whole = writer.copyLast(entry.from, entry.count);
			entry.from = at;
			entry.capture = capture;
			entry.tickTaken = tick;
			copied++;
			return true;
		}
		// tried: drawn and compared, the first time in a tick it would be copied
		trying = same && entry.changingTick != tick;
		// (steady through the tick it was last written down in, and its quads from then at hand to compare with)
		wasSteady = last && entry.steadyTick == entry.tickTaken;
		triedFrom = entry.from;
		triedCount = entry.count;
		entry.mark = mark;
		drawing = entry;
		drawingFrom = writer.quads();
		drawingUnknown = writer.unknownQuads();
		return false;
	}

	/** The thing {@link #reuse} said was to be drawn has been drawn into the writer. */
	void drawn() {
		writer.thing();
		Entry entry = drawing;
		drawing = null;
		int count = writer.quads() - drawingFrom;
		if (trying) {
			tried++;
			if (count == triedCount && writer.sameAsLast(drawingFrom, triedFrom, count))
				entry.steadyTick = tick;
			else
				entry.changingTick = tick;
		} else {
			drawn++;
			// Drawn because its mark changed. If it was steady through the tick it was last drawn in and comes out the same
			// now, it is taken as steady through this tick too, and copied for the rest of it without being tried: a thing
			// still from one tick to the next. Whatever moves between ticks by the game's interpolation (from where it was
			// at the last tick to where it is at this one) comes out otherwise at any moment past the tick, and what moves
			// with the time itself was never steady. Otherwise whether it is steady is to be found again.
			entry.steadyTick = wasSteady && count == triedCount && writer.sameAsLast(drawingFrom, triedFrom, count) ? tick : Long.MIN_VALUE;
		}
		entry.from = drawingFrom;
		entry.count = count;
		entry.capture = capture;
		entry.tickTaken = tick;
		entry.generation = generation;
		// (none of it written with a texture not yet known, nor cut off: what drawing it again would give)
		entry.whole = !writer.full() && writer.unknownQuads() == drawingUnknown;
	}

	/** The capture is finished: what was not in it is forgotten. */
	void finish() {
		for (Iterator<Entry> it = entries.values().iterator(); it.hasNext();)
			if (it.next().capture != capture)
				it.remove();
	}

	/** Forgets everything, so that the next capture draws every thing (the writer's last capture is another's, or none). */
	void forget() {
		entries.clear();
	}

	/** How many things the last capture drew afresh (changed, or new). */
	int drawnCount() {
		return drawn;
	}

	/** How many things the last capture copied from the one before. */
	int copiedCount() {
		return copied;
	}

	/** How many things the last capture tried: drew, though unchanged by their marks, to compare with the one before. */
	int triedCount() {
		return tried;
	}
}
