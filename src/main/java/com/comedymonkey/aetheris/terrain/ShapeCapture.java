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
	private int originX, originY, originZ, flightX, flightY, flightZ;
	private int quadsGiven;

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

	/** The frame's draws are written: what they wrote is sent on its way back. */
	public void endFrame() {
		if (!recordingThisFrame)
			return;
		recordingThisFrame = false;
		inFlight = List.copyOf(recording);
		inFlightUsed = used;
		flightX = originX;
		flightY = originY;
		flightZ = originZ;
		if (used > 0)
			device.copyBuffer(written, 0, readback, 0, (long) used * CapturedShapes.VERTEX_BYTES);
		fence = device.createFence();
	}

	/**
	 * Gives the tracer what has come back since the last call, if anything has: the quads of every draw written down,
	 * relative to the place they were drawn from. Nothing waits for the GPU.
	 *
	 * @return whether the tracer was given anything new
	 */
	public boolean poll(SunTracer tracer) {
		if (fence == null || !fence.isSignaled())
			return false;
		fence.close();
		fence = null;
		int quads = inFlightUsed == 0 ? 0 : CapturedShapes.assemble(readback.mapped(), inFlightUsed, inFlight, corners, looks, MOST_QUADS);
		if (tracer != null && (quads > 0 || quadsGiven > 0))
			tracer.setParts(corners, looks, quads, flightX, flightY, flightZ);
		quadsGiven = quads;
		return true;
	}

	/** How many quads the tracer was last given. */
	public int quadsGiven() {
		return quadsGiven;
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
