package com.comedymonkey.aetheris.terrain;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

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
 * (a frame or two later; nothing waits for it) the vertices are made into quads again (CapturedShapes) and given to the
 * tracer as its parts, with how each looks, for mirrored rays ({@link #poll}). The shadows and reflections of what turns
 * are therefore that frame or two behind it.
 * <p>
 * Making the quads again costs about 35 ns a quad on the CPU (IdleStructuresMeasurements: 0.35 ms for ten thousand), and
 * the tracer builds its structure of them again each time it is given them. Much of what Flywheel draws does not move
 * from one frame to the next (a chest, a machine standing still, wherever it is in the loaded world, in sight or not):
 * what comes back is then the same, byte for byte, as what came back last time, and is neither made into quads again nor
 * given to the tracer again, which has it already. Copying and comparing costs about a twentieth of the making
 * (docs/phases/15-idle-cost-of-moving-structures.md). A frame with nothing written down asks nothing of the GPU at all:
 * no copy and no fence.
 * <p>
 * One capture is in flight at a time: a frame that begins while the last one's has not come back writes nothing down.
 * Render thread only.
 */
public final class ShapeCapture implements AutoCloseable {
	/** The most quads given to the tracer (SunTracer.setParts takes as many), and the vertices written down for them. */
	public static final int MOST_QUADS = 60_000, MOST_VERTICES = MOST_QUADS * 4;

	private final GfxDevice device;
	private final GpuBuffer written, readback;
	private final List<BufferBinding> binding;
	private final ByteBuffer corners = ByteBuffer.allocateDirect(MOST_QUADS * 4 * CapturedShapes.CORNER_BYTES).order(ByteOrder.nativeOrder());
	private final ByteBuffer looks = ByteBuffer.allocateDirect(MOST_QUADS * ShapeLooks.BYTES).order(ByteOrder.nativeOrder());
	private final ArrayList<CapturedShapes.Draw> recording = new ArrayList<>();
	private List<CapturedShapes.Draw> inFlight = List.of();
	private GpuFence fence;
	private int used, inFlightUsed;
	private boolean recordingThisFrame;
	/** A frame with nothing written down has ended: its (empty) result is there to be taken at the next poll. */
	private boolean emptyReady;
	private int originX, originY, originZ, flightX, flightY, flightZ;
	private int quadsGiven;
	/**
	 * What the quads in {@link #corners} were last made from: the vertices as they came back (in {@code held}, the first
	 * {@code heldUsed} of them), the draws and the place they were drawn from. {@code incoming} is where the next result is
	 * copied to be compared with it; the two change places when it differs. Both grow as they are needed.
	 */
	private ByteBuffer held, incoming;
	private int heldUsed, heldQuads, heldX, heldY, heldZ;
	private List<CapturedShapes.Draw> heldDraws;
	/** The tracer the quads in {@link #corners} were last given to, or null. */
	private SunTracer givenTo;
	/** How many results have come back, and how many of them were the same as the one before (for the report). */
	private long results, unchanged;

	/** @param bindingIndex the storage buffer binding the vertex shaders write at */
	public ShapeCapture(GfxDevice device, int bindingIndex) {
		this.device = device;
		long bytes = (long) MOST_VERTICES * CapturedShapes.VERTEX_BYTES;
		this.written = device.createBuffer(new BufferDesc("flywheel/captured vertices", bytes, BufferUsage.GPU_ONLY, MemoryCategory.FRAME));
		this.readback = device.createBuffer(new BufferDesc("flywheel/captured vertices read-back", bytes, BufferUsage.CPU_READ_PERSISTENT, MemoryCategory.FRAME));
		this.binding = List.of(new BufferBinding(bindingIndex, written));
	}

	/**
	 * A frame's drawing begins: from here to {@link #endFrame} draws may be written down, relative to this place in the
	 * world (the other renderer's own origin), unless the last frame's are still on their way back.
	 *
	 * @return whether this frame's draws are written down
	 */
	public boolean beginFrame(int x, int y, int z) {
		recording.clear();
		used = 0;
		recordingThisFrame = fence == null;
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
	 * @param triangles the mesh's triangles as indices of its vertices; null for a mesh of quads in order
	 * @return the place of its first vertex, or -1 when it is not to be written down (none this frame, or no room)
	 */
	public int reserve(int vertices, int instances, int[] triangles) {
		if (!recordingThisFrame || vertices <= 0 || instances <= 0)
			return -1;
		long wanted = (long) vertices * instances;
		if (used + wanted > MOST_VERTICES)
			return -1;
		int base = used;
		used += (int) wanted;
		recording.add(new CapturedShapes.Draw(base, vertices, instances, triangles));
		return base;
	}

	/**
	 * The frame's draws are written: what they wrote is sent on its way back. When nothing was written down there is
	 * nothing to send and nothing to wait for: the empty result is there for the next poll at once.
	 */
	public void endFrame() {
		if (!recordingThisFrame)
			return;
		recordingThisFrame = false;
		inFlight = List.copyOf(recording);
		inFlightUsed = used;
		flightX = originX;
		flightY = originY;
		flightZ = originZ;
		if (used == 0) {
			emptyReady = true;
			return;
		}
		device.copyBuffer(written, 0, readback, 0, (long) used * CapturedShapes.VERTEX_BYTES);
		fence = device.createFence();
	}

	/**
	 * A frame in which there is nothing at all to write down (nothing of the other renderer's can be drawn), at this place
	 * in the world. Only when the tracer may still hold parts from before (the last result gave it some) is an empty frame
	 * written down, once, so that it loses them; its result is there at the next poll, with nothing asked of the GPU.
	 * Otherwise nothing at all is done: no frame, no result, no copy and no fence (docs/phases/15-flywheel-parts-out-of-sight.md,
	 * E14). A result already on its way is waited for: once it has come and given the tracer its parts, the next such frame
	 * takes them away.
	 */
	public void idle(int x, int y, int z) {
		if (fence != null || emptyReady || quadsGiven == 0)
			return;
		beginFrame(x, y, z);
		endFrame();
	}

	/**
	 * Gives the tracer what has come back since the last call, if anything has: the quads of every draw written down,
	 * relative to the place they were drawn from. Nothing waits for the GPU. What is the same as what this tracer was last
	 * given is not given again.
	 *
	 * @return whether anything came back (given to the tracer or not, because it has it already)
	 */
	public boolean poll(SunTracer tracer) {
		if (emptyReady) {
			emptyReady = false;
		} else {
			if (fence == null || !fence.isSignaled())
				return false;
			fence.close();
			fence = null;
		}
		results++;
		boolean same = sameAsHeld();
		if (same)
			unchanged++;
		else
			heldQuads = inFlightUsed == 0 ? 0 : CapturedShapes.assemble(held, inFlightUsed, inFlight, corners, looks, MOST_QUADS);
		// (a tracer not given these yet has had none of them: a new one is given them even when they have not changed)
		int before = tracer != null && tracer == givenTo ? quadsGiven : 0;
		if (tracer != null && (!same || tracer != givenTo) && (heldQuads > 0 || before > 0)) {
			tracer.setParts(corners, looks, heldQuads, heldX, heldY, heldZ);
			givenTo = tracer;
		}
		quadsGiven = heldQuads;
		return true;
	}

	/**
	 * Whether what has just come back is what the quads in {@link #corners} were made from. When it is not it becomes so:
	 * it is kept, with its draws and place, for the next to be compared with.
	 */
	private boolean sameAsHeld() {
		// (at most MOST_VERTICES of sixteen bytes: under four megabytes)
		int bytes = inFlightUsed * CapturedShapes.VERTEX_BYTES;
		if (bytes > 0) {
			if (incoming == null || incoming.capacity() < bytes)
				incoming = ByteBuffer.allocateDirect(Math.min(MOST_VERTICES * CapturedShapes.VERTEX_BYTES, Math.max(1 << 16, Integer.highestOneBit(bytes) << 1)))
					.order(ByteOrder.nativeOrder());
			// (copied once from the mapped memory, which may be slow to read; compared and made into quads from the copy)
			incoming.put(0, readback.mapped(), 0, bytes);
		}
		// (as many vertices as were held means a held buffer with them in it, when there are any)
		boolean same = heldDraws != null && inFlightUsed == heldUsed && flightX == heldX && flightY == heldY && flightZ == heldZ && inFlight.equals(heldDraws)
			&& (bytes == 0 || incoming.slice(0, bytes).mismatch(held.slice(0, bytes)) == -1);
		if (same)
			return true;
		ByteBuffer swap = held;
		held = incoming;
		incoming = swap;
		heldUsed = inFlightUsed;
		heldDraws = inFlight;
		heldX = flightX;
		heldY = flightY;
		heldZ = flightZ;
		return false;
	}

	/** How many quads the tracer was last given. */
	public int quadsGiven() {
		return quadsGiven;
	}

	/** What has come back so far, in words, for the report. */
	public String describe() {
		return String.format(java.util.Locale.ROOT, "%,d quads given; %d of %d results the same as the one before, not made into quads again", quadsGiven, unchanged, results);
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
