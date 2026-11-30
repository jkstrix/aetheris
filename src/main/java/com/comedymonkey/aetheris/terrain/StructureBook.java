package com.comedymonkey.aetheris.terrain;

import java.util.ArrayDeque;
import java.util.function.Consumer;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;

/**
 * The bookkeeping of a ray tracer's bottom-level structures, kept apart from the GPU so that it can be tested without
 * one: what is waiting to be built, what is built and shown, where each moving one is placed, and what has been let go
 * of but may still be in a frame the GPU has not finished.
 * <p>
 * A structure is known by a number its owner chooses (a section's key, a moving structure's). Giving it a new mesh puts
 * it in line to be built; each frame the tracer builds what it has room for, oldest first, and says so ({@link #built});
 * a mesh given again before its last was built replaces it in the line. A structure let go of, or replaced, is handed
 * back to be destroyed only when no frame still in the GPU's hands can be using it: as many frames on as there may be
 * frames in flight.
 * <p>
 * Two kinds:
 * <ul>
 * <li>{@link #inPlace}: structures built from memory their owner can overwrite once it has given a new mesh (a section's
 * mesh in the geometry arena, whose old range may be given to another section at once). The old structure stops being
 * shown the moment a new mesh is given, and the section casts nothing until the new one is built: usually the same
 * frame.</li>
 * <li>{@link #moving}: structures built from the tracer's own copy, placed in the world by a transform given each time
 * they move (Create's contraptions, Sable's sub-levels). The old structure goes on being shown until the new one is
 * built, so a moving thing whose mesh changes does not blink out; and only one that has been placed is shown.</li>
 * </ul>
 * Called on one thread only.
 *
 * @param <P> what a structure is built from, while it waits (its vertices in ordinary memory, say)
 * @param <B> a built structure
 */
public final class StructureBook<P, B> {
	/** A mesh waiting to be built, with the number given to it, which says whether it is still the latest for its key. */
	public record Pending<P>(long key, int ticket, P payload) {}

	/**
	 * Where a moving structure is: a point of its mesh at {@code local} goes to {@code rotation} times {@code local} plus
	 * {@code (x, y, z)}, in the world's own coordinates.
	 *
	 * @param rotation three rows of three numbers; may scale as well as turn
	 */
	public record Placement(float[] rotation, double x, double y, double z) {
		public Placement {
			if (rotation.length != 9)
				throw new IllegalArgumentException("a rotation is nine numbers, three rows of three: " + rotation.length);
			rotation = rotation.clone();
		}
	}

	/** Told of each structure that is to be in this frame's top-level structure. */
	@FunctionalInterface
	public interface Visitor<B> {
		/** @param placement where it is; null for a structure that is placed by its key alone (a section) */
		void accept(long key, B built, Placement placement);
	}

	private record Retired<B>(B built, int freedAtFrame) {}

	private final int framesInFlight;
	private final boolean keepUntilReplaced;
	private final Consumer<P> discard;
	private final Consumer<B> destroy;
	/** The ticket of the latest mesh given for each key that is to be built. */
	private final Long2IntOpenHashMap tickets = new Long2IntOpenHashMap();
	private final ArrayDeque<Pending<P>> waiting = new ArrayDeque<>();
	private final Long2ObjectOpenHashMap<B> built = new Long2ObjectOpenHashMap<>();
	private final Long2ObjectOpenHashMap<Placement> placements = new Long2ObjectOpenHashMap<>();
	private final ArrayDeque<Retired<B>> retired = new ArrayDeque<>();
	private int nextTicket, frame;

	private StructureBook(int framesInFlight, boolean keepUntilReplaced, Consumer<P> discard, Consumer<B> destroy) {
		if (framesInFlight < 1)
			throw new IllegalArgumentException("at least one frame is in flight: " + framesInFlight);
		this.framesInFlight = framesInFlight;
		this.keepUntilReplaced = keepUntilReplaced;
		this.discard = discard;
		this.destroy = destroy;
	}

	/**
	 * Structures built from memory their owner may overwrite as soon as it has given a new mesh: see the class's notes.
	 *
	 * @param discard told of a waiting mesh that will not be built (replaced or let go of first), to free it
	 * @param destroy told of a built structure that no frame in flight can be using any more
	 */
	public static <P, B> StructureBook<P, B> inPlace(int framesInFlight, Consumer<P> discard, Consumer<B> destroy) {
		return new StructureBook<>(framesInFlight, false, discard, destroy);
	}

	/** Structures that move, from the tracer's own copy of their meshes: see the class's notes. */
	public static <P, B> StructureBook<P, B> moving(int framesInFlight, Consumer<P> discard, Consumer<B> destroy) {
		return new StructureBook<>(framesInFlight, true, discard, destroy);
	}

	/** A new mesh for a structure, new or not: it waits to be built, in place of any mesh of its still waiting. */
	public void store(long key, P payload) {
		int ticket = ++nextTicket;
		tickets.put(key, ticket);
		waiting.add(new Pending<>(key, ticket, payload));
		if (!keepUntilReplaced)
			retire(built.remove(key));
	}

	/** A structure is let go of: it is shown no more, and nothing of its that waits is built. */
	public void release(long key) {
		tickets.remove(key);
		placements.remove(key);
		retire(built.remove(key));
	}

	/**
	 * Where a moving structure is now; it stays there until placed again. A structure not yet built is shown there once it
	 * is; one that is not known (never given a mesh, or let go of) is not placed.
	 *
	 * @throws IllegalStateException for structures placed by their key alone
	 */
	public void place(long key, Placement placement) {
		if (!keepUntilReplaced)
			throw new IllegalStateException("these structures are placed by their key alone");
		if (tickets.containsKey(key) || built.containsKey(key))
			placements.put(key, placement);
	}

	/**
	 * The oldest mesh waiting to be built that is still the latest for its key, left at the head of the line; null if
	 * there is none. Those passed over on the way, being out of date, are discarded.
	 */
	public Pending<P> nextPending() {
		while (!waiting.isEmpty()) {
			Pending<P> next = waiting.peekFirst();
			// (tickets are numbered from 1, and a key with none reads as 0)
			if (tickets.get(next.key()) == next.ticket())
				return next;
			waiting.pollFirst();
			discard.accept(next.payload());
		}
		return null;
	}

	/**
	 * The mesh {@link #nextPending} gave has been built: it leaves the line and its structure is the one shown from this
	 * frame on, the one it replaces being retired. The payload is the caller's again (it is not discarded here).
	 *
	 * @throws IllegalStateException if it is not the one at the head of the line
	 */
	public void built(Pending<P> pending, B structure) {
		if (waiting.peekFirst() != pending)
			throw new IllegalStateException("only the mesh at the head of the line can have been built");
		waiting.pollFirst();
		tickets.remove(pending.key());
		retire(built.put(pending.key(), structure));
	}

	/**
	 * A new frame, numbered one more than the last for each call by the tracer: whatever was retired so many frames ago
	 * that no frame still in flight can use it is destroyed. To be called once it is known that the frame
	 * {@code framesInFlight} before this one has finished on the GPU.
	 */
	public void frame(int number) {
		frame = number;
		while (!retired.isEmpty() && frame - retired.peekFirst().freedAtFrame() >= framesInFlight)
			destroy.accept(retired.pollFirst().built());
	}

	/**
	 * What has taken the place of part of a built structure, which the caller has changed where it stands (a compacted copy
	 * of its bottom-level structure in place of the one first built): the part given up is destroyed, as a retired
	 * structure is, when no frame still in flight can be using it.
	 *
	 * @param old the part given up, as something to destroy
	 */
	public void replaced(B old) {
		retire(old);
	}

	/**
	 * Whether a mesh given for a key is waiting to be built (for a structure built in place, nothing of it is shown
	 * meanwhile).
	 */
	public boolean waiting(long key) {
		return tickets.containsKey(key);
	}

	/** The structure built and shown for a key, or null if there is none (not yet built, or let go of, or replaced). */
	public B builtFor(long key) {
		return built.get(key);
	}

	/** Where a moving structure was last placed, or null if it has not been (or is placed by its key alone). */
	public Placement placementFor(long key) {
		return placements.get(key);
	}

	private void retire(B old) {
		if (old != null)
			retired.add(new Retired<>(old, frame));
	}

	/** Every structure to be shown this frame: all built ones, or for moving ones all that are built and placed. */
	public void forEachShown(Visitor<B> visitor) {
		for (var entry : built.long2ObjectEntrySet()) {
			Placement placement = placements.get(entry.getLongKey());
			if (keepUntilReplaced && placement == null)
				continue;
			visitor.accept(entry.getLongKey(), entry.getValue(), placement);
		}
	}

	/** Every built structure, shown or not. */
	public Iterable<B> allBuilt() {
		return built.values();
	}

	public int builtCount() {
		return built.size();
	}

	/** Meshes in line, out-of-date ones not yet passed over among them. */
	public int waitingCount() {
		return waiting.size();
	}

	/**
	 * Everything is let go of at once, when the GPU has finished with all of it: what waits is discarded and every
	 * structure, shown or retired, destroyed.
	 */
	public void clear() {
		for (Pending<P> next : waiting)
			discard.accept(next.payload());
		waiting.clear();
		tickets.clear();
		placements.clear();
		for (B structure : built.values())
			destroy.accept(structure);
		built.clear();
		for (Retired<B> old : retired)
			destroy.accept(old.built());
		retired.clear();
	}
}
