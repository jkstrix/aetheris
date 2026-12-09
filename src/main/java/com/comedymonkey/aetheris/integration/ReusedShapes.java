package com.comedymonkey.aetheris.integration;

import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.Map;

/**
 * Which things' quads a capture writes without drawing them again through the game's renderers (EntityCapture), in a
 * writer that keeps the last capture's quads (ShapeWriter). Drawing a creature again is most of what a capture costs
 * (docs/phases/15-cost-of-entities-in-the-ray-scene.md).
 * <p>
 * <b>Near things</b> ({@link #reuse}) are what is examined closely, and are given as drawing them would give them, every
 * frame. One whose mark has not changed is copied from the capture before. A thing is told by a mark the caller works out
 * each frame from whatever of it says it may have changed (EntityCapture.mark: where it is, which way it faces, its tick,
 * its pose and equipment, its synched data). What a mark cannot see is what moves between ticks without changing any of
 * that (an idle player's arms swaying with the time, a spinning item): such a thing comes out otherwise when drawn at
 * another moment of the same tick. So the first time in each tick that a thing would be copied it is drawn instead and
 * compared with what it was (it is "tried"): the same, and it is copied for the rest of the tick; not the same, and it is
 * drawn afresh in every capture for the rest of the tick. A thing found steady through a tick, drawn at the next because
 * its tick is in its mark, and coming out the same, is steady through that tick too without being tried (see
 * {@link #drawn}). Its quads are therefore always what drawing it would give, but for a thing that does not change
 * between two moments of a tick and yet does between two others, or that starts to change between ticks with nothing in
 * its mark to say so (an animation the server starts by an entity event, a sheep putting its head down to eat): that is
 * drawn afresh from the next tick, a twentieth of a second later. In a real world almost every creature moves or turns
 * its head every frame, so near things are mostly drawn: what this saves is what stands still (armour stands, item frames,
 * creatures without their wits).
 * <p>
 * <b>Far things</b> ({@link #reuseMoved}) are not drawn every frame at all: a creature's shadow or reflection fifty or a
 * hundred blocks off is a few pixels, and whether its legs are at this frame's pose or at one of a tick ago cannot be
 * seen there. Such a thing is drawn through the game's renderer when it is due (once in so many ticks, as the caller
 * says), the draws spread over the frames by a budget a capture; on the frames between, its last quads are moved
 * rigidly, carried as far as it has gone and turned as far as its body has turned since (ShapeWriter.copyLastMoved), so
 * that it still glides and turns smoothly and only its limbs keep to the draws. What a mirror would show at once (its
 * colours: dyed, hurt, dying, what it holds and wears, a texture read) is a change of its "changes" mark, and it is drawn
 * that frame, budget or not.
 * <p>
 * Quads are taken only from the capture just before, while the textures' means they were written with still hold
 * (TextureLooks.generation), and when none of them was cut off by the writer's limit (nor, to be copied as they are,
 * written with a texture not yet known). The order things come in is the caller's, so the quads come out in the order
 * drawing them all would give.
 * <p>
 * Knows nothing of the game: a thing is any object, kept apart from others by identity. Render thread only.
 */
final class ReusedShapes {
	/** A mark no thing has: given to one whose quads were last moved or drawn as far, so that they are never copied as they are. */
	private static final long MOVED = 0x8000_0000_0000_0001L;

	/** What is known of a thing from the capture it was last written down in. */
	private static final class Entry {
		long mark = MOVED, changes;
		/** Where its quads are in that capture's writing, and how many. */
		int from, count;
		/** The capture, and the textures' generation, it was written down in. */
		long capture;
		int generation;
		/** Whether any of its quads were written with a texture not yet known, or cut off by the writer's limit. */
		boolean unknown, cutOff = true;
		/** Left out because the writer was full: not drawn again until there is room. */
		boolean omitted;
		/** Drawn by {@link #reuseStill} and come out the same as at the capture before: copied until it is due to be drawn again. */
		boolean still;
		/** The textures not yet known in the capture it was drawn in (some of them its own), while it is so. */
		Object[] unknownTextures;
		/** The tick it was last written down in, and last drawn in. */
		long tickTaken = Long.MIN_VALUE, drawnTick = Long.MIN_VALUE;
		/** The tick it was found the same at another moment of the tick (so copied for the rest of it), and the tick it was found not to be. */
		long steadyTick = Long.MIN_VALUE, changingTick = Long.MIN_VALUE;
		/** Where it was and which way it faced (degrees, as the game turns its model) when its quads were last written down; NaN for not known. */
		double placedX = Double.NaN, placedY, placedZ;
		float placedYaw;
		/** The placement of the sub-level it stands in when it was last drawn (a copy), or null for one in the world itself. */
		double[] placedBy;
		/** The tick its quads last came out otherwise than in the capture before, or were new (see {@link #keepLately}). */
		long changedTick = Long.MIN_VALUE;
	}

	private final ShapeWriter writer;
	private final Map<Object, Entry> entries = new IdentityHashMap<>();
	private long capture, tick;
	private int generation, budget;
	private boolean texturesNew;
	/** Where this capture's and the last capture's shapes are kept relative to. */
	private double anchorX = Double.NaN, anchorY, anchorZ, lastAnchorX = Double.NaN, lastAnchorY, lastAnchorZ;
	/** The thing being drawn: its entry, where its quads begin, how many unknown quads there were before it, whether it is being tried, and where it was. */
	private Entry drawing;
	private int drawingFrom, drawingUnknown, triedFrom, triedCount;
	private boolean trying, wasSteady;
	/** Whether the thing being drawn came by {@link #reuseStill}, and whether its last quads are at hand to compare it with. */
	private boolean drawingStill, stillComparable;
	private double drawingX, drawingY, drawingZ;
	private float drawingYaw;
	/** The placement of the sub-level the thing being drawn stands in (the caller's array, copied when it is drawn), or null. */
	private double[] drawingPlacement;
	private long drawingChanges;
	/** How many things the capture drew, copied, tried (also drawn) and moved: for measuring and the engine's report. */
	private int drawn, copied, tried, moved;
	/**
	 * For how many ticks a thing whose quads came out otherwise counts as changed lately (0: not kept), and the runs of
	 * quads of the things that do in this capture, first quad and count each (see {@link #keepLately}).
	 */
	private int latelyTicks;
	private int[] lately = new int[32];
	private int latelyRuns;
	/** Whether the thing being drawn has its quads of the capture just before at hand, at the same place, to be compared with. */
	private boolean drawingComparable;

	/** @param writer a writer that keeps the last capture's quads ({@link ShapeWriter#ShapeWriter(int, boolean)}) */
	ReusedShapes(ShapeWriter writer) {
		this.writer = writer;
	}

	/**
	 * Keeps, for each capture from now on, the runs of quads of the things that changed lately ({@link #lately}): whose
	 * quads came out otherwise than in the capture before (or were new) within the last {@code ticks} ticks, by bytes, not
	 * by marks. BlockEntityCapture gives them to the tracer, which keeps those apart from the still ones (INT-4). A thing
	 * drawn now and then that comes out otherwise each time (a far banner, drawn once in four ticks) stays in them while
	 * the window is longer than the time between its draws.
	 */
	void keepLately(int ticks) {
		latelyTicks = Math.max(ticks, 0);
	}

	/**
	 * The runs of quads of this capture of the things that changed lately (see {@link #keepLately}), two numbers each: the
	 * first quad and how many, in order and not touching (runs side by side are one). Read only as far as {@link #latelyRuns}.
	 */
	int[] lately() {
		return lately;
	}

	/** How many runs {@link #lately} holds for this capture. */
	int latelyRuns() {
		return latelyRuns;
	}

	/** A thing's quads are written down in this capture: its run kept if it changed lately. */
	private void noteRun(Entry entry) {
		if (latelyTicks == 0 || entry.count <= 0 || entry.changedTick == Long.MIN_VALUE || tick - entry.changedTick >= latelyTicks)
			return;
		if (latelyRuns > 0 && lately[latelyRuns * 2 - 2] + lately[latelyRuns * 2 - 1] == entry.from) {
			lately[latelyRuns * 2 - 1] += entry.count;
			return;
		}
		if (latelyRuns * 2 == lately.length)
			lately = java.util.Arrays.copyOf(lately, lately.length * 2);
		lately[latelyRuns * 2] = entry.from;
		lately[latelyRuns * 2 + 1] = entry.count;
		latelyRuns++;
	}

	/** A capture begins, after the writer's, for things all near and kept relative to the same place. */
	void begin(long gameTick, int generation) {
		begin(gameTick, generation, 0, 0, 0, 0, false);
	}

	/**
	 * A capture begins, after the writer's ({@link ShapeWriter#begin}).
	 *
	 * @param gameTick    the game's tick now
	 * @param generation  the textures' generation now (TextureLooks.generation)
	 * @param anchorX     where this capture's shapes are kept relative to (in the terms the places given are in)
	 * @param farBudget   how many far things that are due may be drawn in this capture (one that must be, new or changed, is
	 *                    drawn whatever is left)
	 * @param texturesNew whether a texture not known in the last capture is known now: far things written with one are drawn
	 */
	void begin(long gameTick, int generation, double anchorX, double anchorY, double anchorZ, int farBudget, boolean texturesNew) {
		capture++;
		tick = gameTick;
		this.generation = generation;
		lastAnchorX = this.anchorX;
		lastAnchorY = this.anchorY;
		lastAnchorZ = this.anchorZ;
		this.anchorX = anchorX;
		this.anchorY = anchorY;
		this.anchorZ = anchorZ;
		budget = farBudget;
		this.texturesNew = texturesNew;
		drawing = null;
		drawn = copied = tried = moved = 0;
		latelyRuns = 0;
	}

	private Entry entry(Object key) {
		writer.thing();
		Entry entry = entries.get(key);
		if (entry == null) {
			entry = new Entry();
			entries.put(key, entry);
		}
		return entry;
	}

	/** Whether a thing's quads from the last capture are there, whole, and written with the textures' means that hold now. */
	private boolean atHand(Entry entry) {
		return entry.capture == capture - 1 && !entry.cutOff && !entry.omitted && entry.generation == generation;
	}

	/** The writer has no room: this thing is not drawn and does not ask again until the limit moves. */
	void omitted(Object key) {
		Entry entry = entry(key);
		entry.omitted = true;
		entry.cutOff = false;
		entry.count = 0;
		entry.from = writer.quads();
		entry.capture = capture;
		entry.tickTaken = tick;
		entry.steadyTick = Long.MIN_VALUE;
		entry.still = false;
	}

	/**
	 * A near thing, in the order the capture takes them: its quads are copied from the last capture where they cannot have
	 * changed, and this says so; otherwise it is to be drawn into the writer now, and {@link #drawn} called after.
	 *
	 * @param key  the thing, by identity
	 * @param mark what of it says it may have changed, worked out now
	 * @return whether its quads were copied (and it is not to be drawn)
	 */
	boolean reuse(Object key, long mark) {
		return reuse(key, mark, 0, Double.NaN, 0, 0, 0);
	}

	/**
	 * As {@link #reuse(Object, long)}, saying also its changes mark and where it is and which way it faces (as for
	 * {@link #reuseMoved}), so that it can be moved when it is far in a later capture.
	 */
	boolean reuse(Object key, long mark, long changes, double x, double y, double z, float yaw) {
		Entry entry = entry(key);
		if (entry.omitted && entry.capture == capture - 1) {
			omitted(key);
			return true;
		}
		boolean last = atHand(entry) && !entry.unknown && anchorX == lastAnchorX && anchorY == lastAnchorY && anchorZ == lastAnchorZ,
			same = last && entry.mark == mark;
		if (same && entry.steadyTick == tick && entry.changingTick != tick) {
			int at = writer.quads();
			entry.cutOff = !writer.copyLast(entry.from, entry.count);
			entry.from = at;
			entry.capture = capture;
			entry.tickTaken = tick;
			copied++;
			noteRun(entry);
			return true;
		}
		// tried: drawn and compared, the first time in a tick it would be copied
		trying = same && entry.changingTick != tick;
		// (steady through the tick it was last written down in, and its quads from then at hand to compare with)
		wasSteady = last && entry.steadyTick == entry.tickTaken;
		toDraw(entry, mark, changes, x, y, z, yaw);
		return false;
	}

	/**
	 * A far thing, in the order the capture takes them: its last quads are moved to where it is now, and this says so;
	 * unless it is to be drawn into the writer now, and {@link #drawn} called after: when it is new or its last quads are not
	 * at hand, when its changes mark is not what it was, when it was written with a texture that has become known, or when
	 * it is due (drawn {@code everyTicks} ticks ago or more) and the capture's budget allows.
	 *
	 * @param changes what of it says it looks otherwise (its colours, what it holds and wears; not where it is, nor its pose)
	 * @param x       where it is now, in the world, as the game draws it this frame
	 * @param yaw     which way it faces now, in degrees, as the game turns its model (a creature's body)
	 * @return whether its quads were moved (and it is not to be drawn)
	 */
	boolean reuseMoved(Object key, long changes, int everyTicks, double x, double y, double z, float yaw) {
		Entry entry = entry(key);
		if (entry.omitted && entry.capture == capture - 1) {
			omitted(key);
			return true;
		}
		boolean must = !movable(entry, changes);
		boolean due = tick - entry.drawnTick >= everyTicks;
		if (!must && !(due && budget > 0)) {
			moveLast(entry, x, y, z, yaw);
			return true;
		}
		if (!must)
			budget--;
		trying = false;
		wasSteady = false;
		toDraw(entry, MOVED, changes, x, y, z, yaw);
		return false;
	}

	/**
	 * A near thing found over the capture's time for drawing near things (EntityCapture's near-entity budget, review
	 * INT-5), in the order the capture takes them: copied as {@link #reuse} copies it where it cannot have changed; else its
	 * last quads moved to where it is now, as a far thing's are ({@link #reuseMoved}), when they can be (at hand, and it
	 * looks as it did: its changes mark the same, no texture since known) and it was drawn no more than {@code staleTicks}
	 * ticks ago; otherwise it is to be drawn into the writer now, as {@link #reuse} says, and {@link #drawn} called after. So
	 * a thing over the budget keeps its pose of a tick or two ago, gliding and turning with its body, and is drawn whatever
	 * the budget once that is up or the moment it looks otherwise.
	 *
	 * @return whether its quads were copied or moved (and it is not to be drawn)
	 */
	boolean reuseOverBudget(Object key, long mark, long changes, int staleTicks, double x, double y, double z, float yaw) {
		Entry entry = entries.get(key);
		if (entry == null || entry.omitted && entry.capture == capture - 1 || !movable(entry, changes) || tick - entry.drawnTick > staleTicks)
			return reuse(key, mark, changes, x, y, z, yaw);
		boolean same = !entry.unknown && anchorX == lastAnchorX && anchorY == lastAnchorY && anchorZ == lastAnchorZ && entry.mark == mark;
		if (same && entry.steadyTick == tick && entry.changingTick != tick)
			return reuse(key, mark, changes, x, y, z, yaw);
		entry(key);
		moveLast(entry, x, y, z, yaw);
		return true;
	}

	/** Whether a thing's last quads may be moved to where it is now: at hand, placed, and it looks as it did. */
	private boolean movable(Entry entry, long changes) {
		return atHand(entry) && !Double.isNaN(entry.placedX) && !Double.isNaN(lastAnchorX) && entry.changes == changes && !(entry.unknown && texturesNew);
	}

	/** Moves a thing's last quads to where it is now and turns them as its body has turned ({@link #reuseMoved}). */
	private void moveLast(Entry entry, double x, double y, double z, float yaw) {
		int at = writer.quads();
		// (as the game turns a model by 180 less its yaw: from as it faced then to as it faces now)
		double turn = Math.toRadians(entry.placedYaw - yaw);
		// (not moved at all, nor the anchor: the very bytes, which moving through the pivot and back would round)
		if (entry.placedX == x && entry.placedY == y && entry.placedZ == z && entry.placedYaw == yaw && lastAnchorX == anchorX && lastAnchorY == anchorY
			&& lastAnchorZ == anchorZ) {
			entry.cutOff = !writer.copyLast(entry.from, entry.count);
		} else {
			entry.cutOff = !writer.copyLastMoved(entry.from, entry.count, (float) (entry.placedX - lastAnchorX), (float) (entry.placedY - lastAnchorY),
				(float) (entry.placedZ - lastAnchorZ), (float) Math.cos(turn), (float) Math.sin(turn), (float) (x - anchorX), (float) (y - anchorY), (float) (z - anchorZ));
			// (its corners are others now: keepLately)
			entry.changedTick = tick;
		}
		entry.from = at;
		entry.capture = capture;
		entry.tickTaken = tick;
		entry.placedX = x;
		entry.placedY = y;
		entry.placedZ = z;
		entry.placedYaw = yaw;
		entry.placedBy = null;
		entry.mark = MOVED;
		entry.steadyTick = Long.MIN_VALUE;
		entry.still = false;
		// (moved grey: this capture is to be taken again, and it drawn, once its texture is known)
		if (entry.unknown)
			writer.stillUnknown(entry.unknownTextures, entry.count);
		moved++;
		noteRun(entry);
	}

	/**
	 * A thing that is drawn whatever it was before (a near block entity, drawn each time as it always was): it is to be
	 * drawn into the writer now, and {@link #drawn} called after; known from then on, to be moved if it is far later.
	 */
	void drawNext(Object key, long changes, double x, double y, double z, float yaw) {
		Entry entry = entry(key);
		trying = false;
		wasSteady = false;
		toDraw(entry, MOVED, changes, x, y, z, yaw);
	}

	/**
	 * A thing that stands where it is and is drawn there (a near block entity), in the order the capture takes them. It is
	 * to be drawn into the writer now, and {@link #drawn} called after, when the caller says it must be ({@code drawAnyway}:
	 * the first capture of a tick, at which such things are always drawn), and whenever its quads from the capture just
	 * before are not at hand, its changes mark is not what it was, or its last drawing did not come out the same as the
	 * one before it. Otherwise (its last two drawings were the same) its quads are copied from the capture just before,
	 * and this says so.
	 * <p>
	 * So between the drawings at each tick, only what was seen to change is drawn again. A thing that stood still at its
	 * last two drawings and starts to change between two ticks is drawn again from the next tick's first capture, as it
	 * was when nothing near it changed (the captures were then taken once a tick); whatever the game changes in its tick
	 * (a chest's lid, a block entity's own animation) is seen at that first capture.
	 *
	 * @param changes what of it says it looks otherwise (its block state)
	 * @param x       where it is, in the world (it does not move: a thing given at another place is drawn)
	 * @return whether its quads were copied (and it is not to be drawn)
	 */
	boolean reuseStill(Object key, long changes, boolean drawAnyway, double x, double y, double z) {
		return reuseStill(key, changes, drawAnyway, x, y, z, null);
	}

	/**
	 * As {@link #reuseStill(Object, long, boolean, double, double, double)}, for a thing that stands in a sub-level (one of
	 * Sable's), at {@code x, y, z} of its plot: copied only while the sub-level's placement is, number for number, what it
	 * was when the thing was last drawn.
	 *
	 * @param placement the sub-level's placement (scene.StructurePlacement), kept unchanged by the caller until it has
	 *                  called {@link #drawn} or {@link #failed}, and copied then; null for a thing in the world itself
	 */
	boolean reuseStill(Object key, long changes, boolean drawAnyway, double x, double y, double z, double[] placement) {
		Entry entry = entry(key);
		if (!drawAnyway && entry.omitted && entry.capture == capture - 1) {
			omitted(key);
			return true;
		}
		boolean last = atHand(entry) && !entry.unknown && entry.changes == changes && entry.placedX == x && entry.placedY == y && entry.placedZ == z
			&& java.util.Arrays.equals(entry.placedBy, placement) && anchorX == lastAnchorX && anchorY == lastAnchorY && anchorZ == lastAnchorZ;
		if (!drawAnyway && last && entry.still) {
			int at = writer.quads();
			entry.cutOff = !writer.copyLast(entry.from, entry.count);
			entry.from = at;
			entry.capture = capture;
			entry.tickTaken = tick;
			copied++;
			noteRun(entry);
			return true;
		}
		trying = false;
		wasSteady = false;
		toDraw(entry, MOVED, changes, x, y, z, 0);
		drawingStill = true;
		stillComparable = last;
		drawingPlacement = placement;
		return false;
	}

	private void toDraw(Entry entry, long mark, long changes, double x, double y, double z, float yaw) {
		drawingStill = false;
		drawingPlacement = null;
		// (what it is compared with to say whether it changed: its quads of the capture just before, where they are whole
		// and were written at the same place relative to the same anchor; keepLately)
		drawingComparable = latelyTicks > 0 && atHand(entry) && entry.placedX == x && entry.placedY == y && entry.placedZ == z && entry.placedYaw == yaw
			&& anchorX == lastAnchorX && anchorY == lastAnchorY && anchorZ == lastAnchorZ;
		triedFrom = entry.from;
		triedCount = entry.count;
		entry.mark = mark;
		drawing = entry;
		drawingFrom = writer.quads();
		drawingUnknown = writer.unknownQuads();
		drawingChanges = changes;
		drawingX = x;
		drawingY = y;
		drawingZ = z;
		drawingYaw = yaw;
	}

	/** The thing {@link #reuse} or {@link #reuseMoved} said was to be drawn has been drawn into the writer. */
	void drawn() {
		writer.thing();
		Entry entry = drawing;
		drawing = null;
		int count = writer.quads() - drawingFrom;
		entry.still = false;
		// (whether it came out as at the capture just before, where that was worked out on the way: keepLately)
		boolean known = false, same = false;
		if (drawingStill) {
			drawn++;
			// (still, and so copied until it must be drawn, when it came out byte for byte as at the capture just before)
			entry.still = stillComparable && count == triedCount && writer.sameAsLast(drawingFrom, triedFrom, count);
			entry.steadyTick = Long.MIN_VALUE;
			known = stillComparable;
			same = entry.still;
		} else if (trying) {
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
		if (latelyTicks > 0) {
			if (!known)
				same = drawingComparable && count == triedCount && writer.sameAsLast(drawingFrom, triedFrom, count);
			if (!same)
				entry.changedTick = tick;
		}
		entry.from = drawingFrom;
		entry.count = count;
		entry.capture = capture;
		entry.tickTaken = tick;
		entry.drawnTick = tick;
		entry.generation = generation;
		entry.changes = drawingChanges;
		entry.placedX = drawingX;
		entry.placedY = drawingY;
		entry.placedZ = drawingZ;
		entry.placedYaw = drawingYaw;
		if (drawingPlacement == null)
			entry.placedBy = null;
		else if (entry.placedBy != null && entry.placedBy.length == drawingPlacement.length)
			System.arraycopy(drawingPlacement, 0, entry.placedBy, 0, drawingPlacement.length);
		else
			entry.placedBy = drawingPlacement.clone();
		drawingPlacement = null;
		entry.unknown = writer.unknownQuads() != drawingUnknown;
		entry.unknownTextures = entry.unknown ? writer.unknownTextures().toArray() : null;
		entry.cutOff = writer.full();
		entry.omitted = false;
		noteRun(entry);
	}

	/**
	 * The thing {@link #reuse}, {@link #reuseMoved}, {@link #reuseStill} or {@link #drawNext} said was to be drawn could
	 * not be: its renderer threw (review INT-3). What of it was written down is taken back, and it has no quads in this
	 * capture; given again, it is drawn afresh.
	 */
	void failed() {
		writer.abandon(drawingFrom);
		Entry entry = drawing;
		drawing = null;
		entry.mark = MOVED;
		entry.from = writer.quads();
		entry.count = 0;
		entry.capture = capture;
		entry.tickTaken = tick;
		entry.cutOff = true;
		entry.omitted = false;
		entry.still = false;
		entry.unknown = false;
		entry.unknownTextures = null;
		entry.steadyTick = Long.MIN_VALUE;
		entry.placedX = Double.NaN;
		entry.placedBy = null;
		drawingPlacement = null;
	}

	/** Whether this thing has quads in the capture just finished (or was copied or moved with some). */
	boolean hasQuads(Object key) {
		Entry entry = entries.get(key);
		return entry != null && entry.capture == capture && entry.count > 0 && !entry.omitted;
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
		anchorX = Double.NaN;
	}

	/** How many things the last capture drew afresh (changed, new, or far and due). */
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

	/** How many far things the last capture moved from where they were in the one before, without drawing them. */
	int movedCount() {
		return moved;
	}
}
