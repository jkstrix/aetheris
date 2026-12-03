package com.comedymonkey.aetheris.terrain;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import com.comedymonkey.aetheris.diag.WholeFrame;
import com.comedymonkey.aetheris.gfx.api.BufferBinding;
import com.comedymonkey.aetheris.gfx.api.BufferDesc;
import com.comedymonkey.aetheris.gfx.api.BufferUsage;
import com.comedymonkey.aetheris.gfx.api.GfxDevice;
import com.comedymonkey.aetheris.gfx.api.GpuBuffer;
import com.comedymonkey.aetheris.gfx.api.GpuFence;
import com.comedymonkey.aetheris.memory.MemoryCategory;

/**
 * Brings back from the GPU the shapes of what another renderer moves there itself, for the ray tracer: Flywheel's
 * kinetic parts and block entity visuals, whose turning Flywheel works out in its vertex shaders, so that nothing on the
 * CPU knows where their vertices are. The engine's Flywheel backend has each vertex shader also write where its vertex
 * ended up into a buffer of this class's ({@link #buffer}, at the place {@link #reserve} gives the draw); once the frame's
 * draws are written ({@link #endFrame}) the buffer is copied to memory the CPU can read, and when the GPU has done that
 * (a frame or two later; nothing ever waits for it: the fence is only asked whether it has passed) the vertices are made
 * into quads again (CapturedShapes) and given to the tracer as its parts, with how each looks, for mirrored rays
 * ({@link #poll}). The shadows and reflections of what turns are therefore that frame or two behind it.
 * <p>
 * <b>Only what changed is written down</b> (docs/phases/15-flywheel-parts-out-of-sight.md, second part). Each draw is
 * written down under a key of its own (the backend's draw), and what came back of it is kept, with its quads. A frame's
 * plan is the draws whose parts the tracer is to have, in order: each either written down this frame
 * ({@link #reserve}: its parts moved, turn, changed, or it is new) or kept from before ({@link #keep}: still, and held
 * here). The tracer is given the quads of the plan's draws, those written down made again from what comes back, those
 * kept copied from what is held. A frame whose plan is what the last plan was and writes nothing down does nothing at
 * all: no copy, no fence, no result. So still lamps, signs and machines cost nothing after they are first written down,
 * and turning machines only their own draws.
 * <p>
 * What comes back the same, byte for byte, as what is held for its draw is not made into quads again, and when the whole
 * plan is unchanged the tracer is not given it again (it has it), unless it is a tracer that has not had it. The places
 * are relative to the other renderer's origin (Flywheel's render origin, which moves only when the camera has gone some
 * 256 blocks from it); when it moves, nothing held is kept.
 * <p>
 * One capture is in flight at a time: a frame that begins while the last one's has not come back writes nothing down
 * ({@link #canRecord}). Render thread only.
 * <p>
 * <b>Parts spinning fast</b> (LMP20, SpinningParts; {@code -Daetheris.blurredSpinners=true}, off by default). Each draw
 * made into quads again is set, instance by instance, against what came back of it last time, where its layout is the
 * same (the same mesh, as many instances, as many quads: each instance's corners then come back in the same order), and
 * the turn of each is fitted over the frames between the two. Those found turning fast are given to a tracer that takes
 * them apart (SunTracer.setSpinners) with the cylinder each sweeps, and left out of the parts it is given (setParts).
 * Every result that changes anything is then laid out whole, the parts and the fast parts apart. With it off nothing of
 * this is done or kept.
 */
public final class ShapeCapture implements AutoCloseable {
	/** The most quads given to the tracer (SunTracer.setParts takes as many), and the vertices written down for them. */
	public static final int MOST_QUADS = 60_000, MOST_VERTICES = MOST_QUADS * 4;

	/** A draw in a frame's plan: written down this frame (with where), or kept from before ({@code draw} null). */
	private record Planned(Object key, CapturedShapes.Draw draw) {}

	/**
	 * What is held of one draw: its shape, what came back of it, and the quads made of that. While fast parts are told
	 * apart (spinners): the quads made last time ({@code previous}, how many), the frame what came back was drawn in, and
	 * for each instance its cylinder where it is spinning fast (null for none at all).
	 */
	private static final class Held {
		CapturedShapes.Draw shape;
		ByteBuffer vertices, corners, looks;
		int vertexBytes, quads;
		ByteBuffer previous;
		int previousQuads;
		long frame;
		SpinningParts.Spin[] spins;
	}

	private final GfxDevice device;
	private final GpuBuffer written, readback;
	private final List<BufferBinding> binding;
	/** The quads given to the tracer, the plan's draws one after another. */
	private final ByteBuffer corners = ByteBuffer.allocateDirect(MOST_QUADS * 4 * CapturedShapes.CORNER_BYTES).order(ByteOrder.nativeOrder());
	private final ByteBuffer looks = ByteBuffer.allocateDirect(MOST_QUADS * ShapeLooks.BYTES).order(ByteOrder.nativeOrder());
	private final ArrayList<Planned> recording = new ArrayList<>();
	private List<Planned> inFlight = List.of();
	private GpuFence fence;
	private int used, inFlightUsed;
	private boolean recordingThisFrame;
	/** A frame with nothing written down but a new plan has ended: its result is there to be taken at the next poll. */
	private boolean emptyReady;
	private int originX, originY, originZ, flightX, flightY, flightZ;
	/** The keys of the last plan sent, and where it was drawn from: a frame with the same and nothing written down does nothing. */
	private List<Object> lastPlan = List.of();
	private int lastX, lastY, lastZ;
	/** What is held of each draw of the last result, and where it was drawn from (valid once a result has come). */
	private Map<Object, Held> held = new HashMap<>(), spare = new HashMap<>();
	private boolean heldValid;
	private int heldX, heldY, heldZ;
	/** What is in {@link #corners}: the plan's keys in order, where each one's quads begin, how many it has. */
	private final ArrayList<Object> givenKeys = new ArrayList<>();
	private int[] givenStarts = new int[64], givenCounts = new int[64];
	private int quadsGiven;
	/** Where the next result is copied to from the read-back's memory, once, to be compared and made into quads from. */
	private ByteBuffer incoming;
	/** The tracer the quads in {@link #corners} were last given to, or null. */
	private SunTracer givenTo;
	/** For the report: results come back, of them the same as the one before; frames written down, and frames that only kept. */
	private long results, unchanged, writtenFrames, keptFrames;
	/** Whether parts spinning fast are told apart (LMP20, SpinningParts.ON); and with it, what is given of them apart. */
	private final boolean spinners;
	private final ByteBuffer fastCorners, fastLooks, proxies;
	private int fastGiven, proxiesGiven;
	/** Frames counted by poll, which is asked once a frame, and the frame the capture in flight was drawn in. */
	private long frames, flightFrame;

	/** @param bindingIndex the storage buffer binding the vertex shaders write at */
	public ShapeCapture(GfxDevice device, int bindingIndex) {
		this(device, bindingIndex, SpinningParts.ON);
	}

	/** @param spinners whether parts spinning fast are told apart (LMP20; SpinningParts.ON) */
	ShapeCapture(GfxDevice device, int bindingIndex, boolean spinners) {
		this.spinners = spinners;
		this.fastCorners = spinners ? ByteBuffer.allocateDirect(MOST_QUADS * 4 * CapturedShapes.CORNER_BYTES).order(ByteOrder.nativeOrder()) : null;
		this.fastLooks = spinners ? ByteBuffer.allocateDirect(MOST_QUADS * ShapeLooks.BYTES).order(ByteOrder.nativeOrder()) : null;
		this.proxies = spinners ? ByteBuffer.allocateDirect(SpinningParts.MOST_PROXIES * SpinningParts.PROXY_BYTES).order(ByteOrder.nativeOrder()) : null;
		this.device = device;
		long bytes = (long) MOST_VERTICES * CapturedShapes.VERTEX_BYTES;
		this.written = device.createBuffer(new BufferDesc("flywheel/captured vertices", bytes, BufferUsage.GPU_ONLY, MemoryCategory.FRAME));
		this.readback = device.createBuffer(new BufferDesc("flywheel/captured vertices read-back", bytes, BufferUsage.CPU_READ_PERSISTENT, MemoryCategory.FRAME));
		this.binding = List.of(new BufferBinding(bindingIndex, written));
	}

	/** Whether a frame begun now could write down (no result is on its way back or waiting to be taken). */
	public boolean canRecord() {
		return fence == null && !emptyReady;
	}

	/**
	 * Whether what came back of a draw, drawn from this place, is held, so that a frame may {@link #keep} it rather than
	 * write it down again.
	 */
	public boolean holds(Object key, int x, int y, int z) {
		return heldValid && x == heldX && y == heldY && z == heldZ && held.containsKey(key);
	}

	/**
	 * A frame's drawing begins: from here to {@link #endFrame} draws may be written down or kept, relative to this place in
	 * the world (the other renderer's own origin), unless the last frame's are still on their way back.
	 *
	 * @return whether this frame's draws are written down
	 */
	public boolean beginFrame(int x, int y, int z) {
		recording.clear();
		used = 0;
		recordingThisFrame = canRecord();
		originX = x;
		originY = y;
		originZ = z;
		return recordingThisFrame;
	}

	/** The buffer to bind for the draws to write into. */
	public List<BufferBinding> buffer() {
		return binding;
	}

	/** How many vertices the buffer has room for, which the shaders check each place against. */
	public int limit() {
		return MOST_VERTICES;
	}

	/**
	 * A draw to be written down: {@code instances} times a mesh of {@code vertices} vertices.
	 *
	 * @param key       the draw, by which what comes back of it is held (a key equal to one held is the same draw)
	 * @param triangles the mesh's triangles as indices of its vertices; null for a mesh of quads in order
	 * @return the place of its first vertex, or -1 when it is not to be written down (none this frame, or no room)
	 */
	public int reserve(Object key, int vertices, int instances, int[] triangles) {
		if (!recordingThisFrame || vertices <= 0 || instances <= 0)
			return -1;
		long wanted = (long) vertices * instances;
		if (used + wanted > MOST_VERTICES)
			return -1;
		int base = used;
		used += (int) wanted;
		recording.add(new Planned(Objects.requireNonNull(key), new CapturedShapes.Draw(base, vertices, instances, triangles)));
		return base;
	}

	/** The same, keyed by its place among this frame's draws (the first, the second, ...). */
	public int reserve(int vertices, int instances, int[] triangles) {
		return reserve(Integer.valueOf(recording.size()), vertices, instances, triangles);
	}

	/**
	 * A draw whose parts the tracer is to have as they were last written down: nothing of it is written this frame.
	 *
	 * @return whether it is held (if it is not, the tracer goes without it until it is written down)
	 */
	public boolean keep(Object key) {
		if (!recordingThisFrame)
			return false;
		recording.add(new Planned(Objects.requireNonNull(key), null));
		return holds(key, originX, originY, originZ);
	}

	/**
	 * The frame's draws are written: what they wrote is sent on its way back. When nothing was written down and the plan is
	 * the last one again, nothing at all is done; when nothing was written down but the plan is new (a draw kept or let
	 * go of, nothing at all any more), its result is there for the next poll at once, with no copy and no fence.
	 */
	public void endFrame() {
		if (!recordingThisFrame)
			return;
		recordingThisFrame = false;
		ArrayList<Object> keys = new ArrayList<>(recording.size());
		for (Planned planned : recording)
			keys.add(planned.key());
		if (used == 0 && keys.equals(lastPlan) && (keys.isEmpty() || originX == lastX && originY == lastY && originZ == lastZ))
			return;
		inFlight = List.copyOf(recording);
		inFlightUsed = used;
		flightX = lastX = originX;
		flightY = lastY = originY;
		flightZ = lastZ = originZ;
		flightFrame = frames;
		lastPlan = keys;
		if (used == 0) {
			keptFrames++;
			emptyReady = true;
			return;
		}
		writtenFrames++;
		WholeFrame.enter(WholeFrame.FLYWHEEL_CAPTURE_SEND);
		device.copyBuffer(written, 0, readback, 0, (long) used * CapturedShapes.VERTEX_BYTES);
		fence = device.createFence();
		WholeFrame.leave(WholeFrame.FLYWHEEL_CAPTURE_SEND);
	}

	/**
	 * A frame in which there is nothing at all to write down or keep (nothing of the other renderer's can be drawn or is in
	 * reach), at this place in the world: an empty plan. When the tracer has parts from before it is told once that they
	 * are gone; otherwise nothing at all is done (docs/phases/15-flywheel-parts-out-of-sight.md, E14).
	 */
	public void idle(int x, int y, int z) {
		if (!canRecord())
			return;
		beginFrame(x, y, z);
		endFrame();
	}

	/**
	 * Gives the tracer what has come back since the last call, if anything has, and only once its fence has passed: never
	 * waits. The quads of every draw of the plan, those written down made again (unless what came back is what is held for
	 * them), those kept copied from what is held. What is the same as what this tracer was last given is not given again.
	 *
	 * @return whether anything came back (given to the tracer or not, because it has it already)
	 */
	public boolean poll(SunTracer tracer) {
		frames++;
		if (emptyReady) {
			emptyReady = false;
		} else {
			if (fence == null || !fence.isSignaled())
				return false;
			fence.close();
			fence = null;
		}
		results++;
		int bytes = inFlightUsed * CapturedShapes.VERTEX_BYTES;
		if (bytes > 0) {
			WholeFrame.enter(WholeFrame.FLYWHEEL_READ_BACK);
			if (incoming == null || incoming.capacity() < bytes)
				incoming = ByteBuffer.allocateDirect(Math.min(MOST_VERTICES * CapturedShapes.VERTEX_BYTES, Math.max(1 << 16, Integer.highestOneBit(bytes) << 1)))
					.order(ByteOrder.nativeOrder());
			// (copied once from the mapped memory, which may be slow to read; compared and made into quads from the copy)
			incoming.put(0, readback.mapped(), 0, bytes);
			WholeFrame.leave(WholeFrame.FLYWHEEL_READ_BACK);
		}
		WholeFrame.enter(WholeFrame.FLYWHEEL_QUADS);
		boolean moved = !heldValid || flightX != heldX || flightY != heldY || flightZ != heldZ;
		Map<Object, Held> next = spare;
		next.clear();
		ArrayList<Object> remade = new ArrayList<>();
		for (Planned planned : inFlight) {
			Held kept = moved ? null : held.get(planned.key());
			CapturedShapes.Draw draw = planned.draw();
			if (draw == null) {
				// (kept from before: held, or, if it is not, left out until it is written down)
				if (kept != null) {
					stood(kept, planned.key(), remade);
					next.put(planned.key(), kept);
				}
				continue;
			}
			int at = draw.base() * CapturedShapes.VERTEX_BYTES, length = draw.vertices() * draw.instances() * CapturedShapes.VERTEX_BYTES;
			if (at + length > bytes)
				continue;
			if (kept != null && sameShape(kept.shape, draw) && kept.vertexBytes == length && incoming.slice(at, length).mismatch(kept.vertices.slice(0, length)) == -1) {
				stood(kept, planned.key(), remade);
				next.put(planned.key(), kept);
				continue;
			}
			Held made = kept != null ? kept : new Held();
			// (while fast parts are told apart: what was made of it last time kept aside to set this time's against, where
			// its layout is the same)
			boolean comparable = spinners && kept != null && sameShape(kept.shape, draw) && kept.quads > 0;
			if (comparable) {
				ByteBuffer last = made.corners;
				made.corners = made.previous;
				made.previous = last;
				made.previousQuads = made.quads;
			}
			fill(made, draw, at, length);
			if (spinners) {
				made.spins = comparable ? spins(made, (int) Math.max(1, flightFrame - made.frame)) : null;
				made.frame = flightFrame;
			}
			next.put(planned.key(), made);
			remade.add(planned.key());
		}
		spare = held;
		held = next;
		heldValid = true;
		heldX = flightX;
		heldY = flightY;
		heldZ = flightZ;
		WholeFrame.leave(WholeFrame.FLYWHEEL_QUADS);
		// the plan's draws in order, as what is given to the tracer is laid out
		boolean sameLayout = !moved && givenKeys.size() == countHeld();
		if (sameLayout) {
			int i = 0;
			for (Planned planned : inFlight) {
				Held one = held.get(planned.key());
				if (one == null)
					continue;
				if (!givenKeys.get(i).equals(planned.key()) || givenCounts[i] != one.quads) {
					sameLayout = false;
					break;
				}
				i++;
			}
		}
		boolean same = sameLayout && remade.isEmpty();
		if (same)
			unchanged++;
		int before = tracer != null && tracer == givenTo ? quadsGiven + fastGiven : 0;
		if (!same) {
			WholeFrame.enter(WholeFrame.FLYWHEEL_TO_TRACER);
			if (sameLayout && !spinners) {
				// (only the draws made again are copied into place)
				for (int i = 0; i < givenKeys.size(); i++)
					if (remade.contains(givenKeys.get(i)))
						place(held.get(givenKeys.get(i)), givenStarts[i], givenCounts[i]);
			} else {
				// (laid out whole; with fast parts told apart, apart from the rest where the tracer takes them so)
				layOut(spinners && tracer != null && tracer.takesSpinners());
			}
			WholeFrame.leave(WholeFrame.FLYWHEEL_TO_TRACER);
		}
		// (a tracer not given these yet has had none of them: a new one is given them even when they have not changed)
		if (tracer != null && (!same || tracer != givenTo) && (quadsGiven + fastGiven > 0 || before > 0)) {
			WholeFrame.enter(WholeFrame.FLYWHEEL_TO_TRACER);
			give(tracer);
			WholeFrame.leave(WholeFrame.FLYWHEEL_TO_TRACER);
			givenTo = tracer;
		}
		return true;
	}

	/** Gives a tracer what was last laid out: the parts, and the fast parts apart where it takes them so. */
	private void give(SunTracer tracer) {
		tracer.setParts(corners, looks, quadsGiven, heldX, heldY, heldZ);
		if (spinners && tracer.takesSpinners())
			tracer.setSpinners(fastCorners, fastLooks, fastGiven, proxies, proxiesGiven, heldX, heldY, heldZ);
	}

	/**
	 * A draw whose parts came back as they were, or were kept from before (still, either way): while fast parts are told
	 * apart, it is spinning no longer, and the frame of what is held is this one; if it was spinning, it is laid out again.
	 */
	private void stood(Held one, Object key, List<Object> remade) {
		if (!spinners)
			return;
		one.frame = flightFrame;
		if (one.spins != null) {
			one.spins = null;
			remade.add(key);
		}
	}

	/**
	 * Each instance's cylinder where it is spinning fast, from the quads made last time and this time (as many of each),
	 * over the frames between; null where none is.
	 */
	private static SpinningParts.Spin[] spins(Held one, int framesBetween) {
		if (one.previous == null || one.previousQuads != one.quads || one.quads == 0)
			return null;
		int instances = one.shape.instances(), per = perInstance(one);
		if (per <= 0)
			return null;
		java.nio.FloatBuffer before = one.previous.duplicate().clear().order(one.previous.order()).asFloatBuffer(),
			now = one.corners.duplicate().clear().order(one.corners.order()).asFloatBuffer();
		SpinningParts.Spin[] found = null;
		for (int k = 0; k < instances && k * per < one.quads; k++) {
			SpinningParts.Spin spin = SpinningParts.spin(before, now, k * per, Math.min(per, one.quads - k * per), framesBetween);
			if (spin == null)
				continue;
			if (found == null)
				found = new SpinningParts.Spin[instances];
			found[k] = spin;
		}
		return found;
	}

	/** How many quads each instance of a held draw makes (they come one instance after another). */
	private static int perInstance(Held one) {
		CapturedShapes.Draw alone = new CapturedShapes.Draw(0, one.shape.vertices(), 1, one.shape.triangles());
		return CapturedShapes.quadsOf(alone);
	}

	/**
	 * Gives a tracer that has not had them the parts last made (one made since they came back: another renderer, rays
	 * switched on), there being no new result to give it while nothing changes.
	 */
	public void offer(SunTracer tracer) {
		if (tracer == null || tracer == givenTo || quadsGiven + fastGiven == 0)
			return;
		WholeFrame.enter(WholeFrame.FLYWHEEL_TO_TRACER);
		give(tracer);
		WholeFrame.leave(WholeFrame.FLYWHEEL_TO_TRACER);
		givenTo = tracer;
	}

	private int countHeld() {
		int count = 0;
		for (Planned planned : inFlight)
			if (held.containsKey(planned.key()))
				count++;
		return count;
	}

	private static boolean sameShape(CapturedShapes.Draw a, CapturedShapes.Draw b) {
		return a != null && a.vertices() == b.vertices() && a.instances() == b.instances() && a.triangles() == b.triangles();
	}

	/** Keeps what came back of a draw, and makes its quads. */
	private void fill(Held one, CapturedShapes.Draw draw, int at, int length) {
		one.shape = draw;
		if (one.vertices == null || one.vertices.capacity() < length)
			one.vertices = ByteBuffer.allocateDirect(length).order(ByteOrder.nativeOrder());
		one.vertices.put(0, incoming, at, length);
		one.vertexBytes = length;
		CapturedShapes.Draw alone = new CapturedShapes.Draw(0, draw.vertices(), draw.instances(), draw.triangles());
		int quads = Math.min(CapturedShapes.quadsOf(alone), MOST_QUADS);
		if (one.corners == null || one.corners.capacity() < quads * 4 * CapturedShapes.CORNER_BYTES) {
			one.corners = ByteBuffer.allocateDirect(Math.max(quads, 1) * 4 * CapturedShapes.CORNER_BYTES).order(ByteOrder.nativeOrder());
			one.looks = ByteBuffer.allocateDirect(Math.max(quads, 1) * ShapeLooks.BYTES).order(ByteOrder.nativeOrder());
		}
		one.quads = CapturedShapes.assemble(one.vertices, draw.vertices() * draw.instances(), List.of(alone), one.corners, one.looks, quads);
	}

	/**
	 * Puts every held draw of the plan into what is given to the tracer, one after another, as far as there is room; with
	 * {@code split} (fast parts told apart, to a tracer that takes them), each instance found spinning fast into the fast
	 * parts' quads instead, with its cylinder, as far as there is room for those (the rest given as parts).
	 */
	private void layOut(boolean split) {
		givenKeys.clear();
		int quads = 0, fast = 0, proxyCount = 0;
		for (Planned planned : inFlight) {
			Held one = held.get(planned.key());
			if (one == null)
				continue;
			int count = Math.min(one.quads, MOST_QUADS - quads);
			int i = givenKeys.size();
			if (givenStarts.length == i) {
				givenStarts = java.util.Arrays.copyOf(givenStarts, i * 2);
				givenCounts = java.util.Arrays.copyOf(givenCounts, i * 2);
			}
			givenKeys.add(planned.key());
			givenStarts[i] = quads;
			givenCounts[i] = count;
			if (split && one.spins != null) {
				int per = perInstance(one);
				for (int k = 0; k < one.spins.length && k * per < one.quads; k++) {
					int from = k * per, n = Math.min(per, one.quads - from);
					SpinningParts.Spin spin = one.spins[k];
					if (spin != null && proxyCount < SpinningParts.MOST_PROXIES && fast + n <= MOST_QUADS) {
						copy(one, from, fastCorners, fastLooks, fast, n);
						SpinningParts.put(proxies, proxyCount++, spin);
						fast += n;
					} else {
						n = Math.min(n, MOST_QUADS - quads);
						copy(one, from, corners, looks, quads, n);
						quads += n;
					}
				}
				givenCounts[i] = quads - givenStarts[i];
				continue;
			}
			place(one, quads, count);
			quads += count;
		}
		quadsGiven = quads;
		fastGiven = fast;
		proxiesGiven = proxyCount;
	}

	/** Copies {@code count} of a held draw's quads, from its {@code from}th, into quads and looks from their {@code to}th. */
	private static void copy(Held one, int from, ByteBuffer intoCorners, ByteBuffer intoLooks, int to, int count) {
		if (count <= 0)
			return;
		intoCorners.put(to * 4 * CapturedShapes.CORNER_BYTES, one.corners, from * 4 * CapturedShapes.CORNER_BYTES, count * 4 * CapturedShapes.CORNER_BYTES);
		intoLooks.put(to * ShapeLooks.BYTES, one.looks, from * ShapeLooks.BYTES, count * ShapeLooks.BYTES);
	}

	private void place(Held one, int start, int count) {
		if (count <= 0)
			return;
		corners.put(start * 4 * CapturedShapes.CORNER_BYTES, one.corners, 0, count * 4 * CapturedShapes.CORNER_BYTES);
		looks.put(start * ShapeLooks.BYTES, one.looks, 0, count * ShapeLooks.BYTES);
	}

	/** How many quads the tracer was last given. */
	public int quadsGiven() {
		return quadsGiven;
	}

	/** What has come back so far, in words, for the report. */
	public String describe() {
		return String.format(java.util.Locale.ROOT, "%,d quads given; %d of %d results the same as the one before, not made into quads again; written down in %d frames, "
			+ "%d frames only kept or let go of", quadsGiven, unchanged, results, writtenFrames, keptFrames)
			+ (spinners ? String.format(java.util.Locale.ROOT, "; %d parts spinning fast, %,d quads, given apart (LMP20)", proxiesGiven, fastGiven) : "");
	}

	/** How many quads were last given apart as parts spinning fast, and how many such parts (LMP20). */
	int fastGiven() {
		return fastGiven;
	}

	int spinnersGiven() {
		return proxiesGiven;
	}

	@Override
	public void close() {
		if (fence != null)
			fence.close();
		fence = null;
		written.close();
		readback.close();
	}
}
