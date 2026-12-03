package com.comedymonkey.aetheris.terrain;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import java.util.Map;

import org.joml.Matrix4fc;

import com.comedymonkey.aetheris.gfx.api.BufferBinding;
import com.comedymonkey.aetheris.gfx.api.BufferDesc;
import com.comedymonkey.aetheris.gfx.api.BufferUsage;
import com.comedymonkey.aetheris.gfx.api.GfxDevice;
import com.comedymonkey.aetheris.gfx.api.GpuBuffer;
import com.comedymonkey.aetheris.gfx.api.GpuFence;
import com.comedymonkey.aetheris.gfx.api.GpuProgram;
import com.comedymonkey.aetheris.gfx.api.GpuSampler;
import com.comedymonkey.aetheris.gfx.api.GpuTexture;
import com.comedymonkey.aetheris.gfx.api.ProgramDesc;
import com.comedymonkey.aetheris.gfx.api.TextureBinding;
import com.comedymonkey.aetheris.memory.MemoryCategory;
import com.comedymonkey.aetheris.shader.GlslPreprocessor;

/**
 * The GPU's side of choosing which of another renderer's parts are drawn (PartCulling; Flywheel's, through the engine's
 * Flywheel backend, docs/phases/15-flywheel-parts-out-of-sight.md): this frame's entries are sent to a buffer the parts'
 * vertex shader reads, and those in view are tested against the depth pyramid the terrain built from what it drew this
 * frame (shaders/cull/parts.comp), which leaves out of the drawing the parts it hides. How many it hid comes back a frame
 * or two later, without anything waiting for it, for the report.
 * <p>
 * The renderer tells it each frame whether there is a pyramid ({@link #frame}): there is none in a frame the terrain drew
 * no sections, and the parts in view are then all drawn. Its program and buffers are made when it is first given
 * something, so a world in which nothing of the kind is drawn holds none of it. Render thread only.
 */
public final class PartOcclusion implements AutoCloseable {
	private static final int UNIFORM_BYTES = 96;
	/** How often how many parts were hidden is read back for the report: once in this many tests run. */
	private static final int COUNT_EVERY = 32;

	private final GfxDevice device;
	private final GlslPreprocessor.SourceLoader shaders;
	private GpuProgram program;
	private boolean programFailed;
	private GpuBuffer entries, tests, uniforms, hidden, hiddenBack;
	private ByteBuffer entryBytes, testBytes;
	private final ByteBuffer uniformBytes = ByteBuffer.allocateDirect(UNIFORM_BYTES).order(ByteOrder.nativeOrder());
	private final ByteBuffer zero = ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder());
	private GpuFence hiddenFence;
	private int testsInFlight;
	/** Tests run so far, and at which the count on its way back was fenced. */
	private long sends, fencedAt;
	private GpuTexture pyramid;
	private GpuSampler pyramidSampler;
	/** Of the last count to come back: how many parts were hidden, of how many tested. */
	private int lastHidden = -1, lastTested;

	public PartOcclusion(GfxDevice device, GlslPreprocessor.SourceLoader shaders) {
		this.device = device;
		this.shaders = shaders;
	}

	/** This frame's depth pyramid, built from what the terrain drew this frame, and how it is sampled; null for none. */
	public void frame(GpuTexture pyramid, GpuSampler sampler) {
		this.pyramid = pyramid;
		this.pyramidSampler = sampler;
	}

	/** Whether this frame's parts in view can be tested against a pyramid. */
	public boolean hasPyramid() {
		return pyramid != null && pyramidSampler != null && !programFailed;
	}

	/**
	 * Sends this frame's entries, and tests those in view against the pyramid when there is one: after this the entries'
	 * buffer ({@link #entries}) holds them with the bit of each hidden part cleared.
	 *
	 * @param viewProjection the matrix the parts are drawn with, from their places to clip space
	 */
	public void send(Matrix4fc viewProjection, PartCulling.Lists lists) {
		takeHiddenCount();
		int size = Math.max(lists.size(), 1);
		if (entries == null || entries.sizeBytes() < size * 4L) {
			if (entries != null)
				entries.close();
			int room = Integer.highestOneBit(size - 1 | 255) << 1;
			entries = device.createBuffer(new BufferDesc("parts' entries", room * 4L, BufferUsage.DYNAMIC, MemoryCategory.FRAME));
			entryBytes = ByteBuffer.allocateDirect(room * 4).order(ByteOrder.nativeOrder());
		}
		if (lists.size() == 0)
			return;
		lists.putEntries(entryBytes);
		device.writeBuffer(entries, 0, entryBytes.slice(0, lists.size() * 4));
		if (lists.testCount() == 0 || !hasPyramid() || !programReady())
			return;
		int count = lists.testCount();
		if (tests == null || tests.sizeBytes() < (long) count * PartCulling.TEST_BYTES) {
			if (tests != null)
				tests.close();
			int room = Integer.highestOneBit(count - 1 | 255) << 1;
			tests = device.createBuffer(new BufferDesc("parts' tests", (long) room * PartCulling.TEST_BYTES, BufferUsage.DYNAMIC, MemoryCategory.FRAME));
			testBytes = ByteBuffer.allocateDirect(room * PartCulling.TEST_BYTES).order(ByteOrder.nativeOrder());
		}
		lists.putTests(testBytes);
		device.writeBuffer(tests, 0, testBytes.slice(0, count * PartCulling.TEST_BYTES));
		viewProjection.get(0, uniformBytes);
		int levels = 32 - Integer.numberOfLeadingZeros(Math.max(pyramid.width(), pyramid.height()));
		uniformBytes.putFloat(64, pyramid.width()).putFloat(68, pyramid.height()).putFloat(72, levels).putFloat(76, 0);
		uniformBytes.putInt(80, count).putInt(84, 0).putInt(88, 0).putInt(92, 0);
		device.writeBuffer(uniforms, 0, uniformBytes);
		device.writeBuffer(hidden, 0, zero);
		device.dispatchCompute(program, List.of(new BufferBinding(0, tests), new BufferBinding(1, entries), new BufferBinding(2, hidden)),
			List.of(new TextureBinding(TextureUnits.Cull.PYRAMID_DEPTH, pyramid, pyramidSampler)), List.of(), uniforms, (count + 63) / 64, 1, 1);
		// How many it hid, on its way back for the report: one count in flight at a time, started once in COUNT_EVERY sends
		// and asked after only from a few sends later. Nothing waits for it; but asking a fence is a call some drivers make
		// the CPU wait on until their own thread has caught up with what was sent before (a threaded driver), so it is asked
		// seldom, not every frame.
		if (hiddenFence == null && sends % COUNT_EVERY == 0) {
			device.copyBuffer(hidden, 0, hiddenBack, 0, 4);
			hiddenFence = device.createFence();
			fencedAt = sends;
			testsInFlight = count;
		}
		sends++;
	}

	private boolean programReady() {
		if (program != null)
			return true;
		try {
			program = device.createProgram(ProgramDesc.compute("cull/parts", GlslPreprocessor.process("cull/parts.comp", shaders, Map.of()).source()));
		} catch (RuntimeException e) {
			// (without it the parts in view are all drawn, as they were before there was a test)
			org.slf4j.LoggerFactory.getLogger("Aetheris").warn("The parts' depth test could not be made ({}); parts in view are all drawn", e.toString());
			programFailed = true;
			return false;
		}
		uniforms = device.createBuffer(new BufferDesc("parts' test numbers", UNIFORM_BYTES, BufferUsage.DYNAMIC, MemoryCategory.FRAME));
		hidden = device.createBuffer(new BufferDesc("parts hidden", 4, BufferUsage.DYNAMIC, MemoryCategory.FRAME));
		hiddenBack = device.createBuffer(new BufferDesc("parts hidden, read back", 4, BufferUsage.CPU_READ_PERSISTENT, MemoryCategory.FRAME));
		return true;
	}

	private void takeHiddenCount() {
		if (hiddenFence == null || sends - fencedAt < 3 || !hiddenFence.isSignaled())
			return;
		hiddenFence.close();
		hiddenFence = null;
		lastHidden = hiddenBack.mapped().getInt(0);
		lastTested = testsInFlight;
	}

	/** The entries' buffer, bound for the vertex shader at {@code index}; empty before anything has been sent. */
	public List<BufferBinding> entries(int index) {
		return entries == null ? List.of() : List.of(new BufferBinding(index, entries));
	}

	/** How many parts the last count that came back found hidden, and of how many in view; -1 before any. */
	public int lastHidden() {
		return lastHidden;
	}

	public int lastTested() {
		return lastTested;
	}

	@Override
	public void close() {
		if (hiddenFence != null)
			hiddenFence.close();
		hiddenFence = null;
		for (GpuBuffer buffer : new GpuBuffer[] {entries, tests, uniforms, hidden, hiddenBack})
			if (buffer != null)
				buffer.close();
		entries = tests = uniforms = hidden = hiddenBack = null;
		if (program != null)
			program.close();
		program = null;
	}
}
