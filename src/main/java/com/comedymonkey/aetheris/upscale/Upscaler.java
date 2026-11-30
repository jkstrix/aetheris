package com.comedymonkey.aetheris.upscale;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import java.util.Map;

import com.comedymonkey.aetheris.diag.StageTimings;
import com.comedymonkey.aetheris.gfx.api.BufferDesc;
import com.comedymonkey.aetheris.gfx.api.BufferUsage;
import com.comedymonkey.aetheris.gfx.api.FramebufferDesc;
import com.comedymonkey.aetheris.gfx.api.GfxDevice;
import com.comedymonkey.aetheris.gfx.api.GpuBuffer;
import com.comedymonkey.aetheris.gfx.api.GpuFramebuffer;
import com.comedymonkey.aetheris.gfx.api.GpuProgram;
import com.comedymonkey.aetheris.gfx.api.GpuSampler;
import com.comedymonkey.aetheris.gfx.api.GpuTexture;
import com.comedymonkey.aetheris.gfx.api.ProgramDesc;
import com.comedymonkey.aetheris.gfx.api.SamplerDesc;
import com.comedymonkey.aetheris.gfx.api.TextureBinding;
import com.comedymonkey.aetheris.gfx.api.TextureDesc;
import com.comedymonkey.aetheris.gfx.api.TextureFormat;
import com.comedymonkey.aetheris.memory.MemoryCategory;
import com.comedymonkey.aetheris.shader.GlslPreprocessor;

/**
 * Brings the world, once it is drawn, up to the window's size in the main target's own colour (stages U3 and U4 of
 * docs/architecture/13-upscaling-and-frame-generation.md).
 * <ul>
 * <li>{@link #stretch}: the world drawn smaller, stretched smoothly (bilinear) into the window's colour.</li>
 * <li>{@link #temporal}: the engine's own temporal upscaler (shaders/upscale/temporal.frag). It keeps a history at the
 * window's size, two pictures that turn about, and each frame mixes the jittered samples into it by the motion vectors,
 * then copies the result into the window's colour. With the world drawn at the window's size it is temporal
 * anti-aliasing.</li>
 * </ul>
 * Both work on the colour the frame has, after tone mapping, as the owner decided (docs/phases/11-upscaling.md).
 */
public final class Upscaler implements AutoCloseable {
	/** What one frame of the temporal upscaler is given. */
	public record Frame(long sourceHandle, long depthHandle, int renderWidth, int renderHeight, long outputHandle, int outputWidth, int outputHeight,
		GpuTexture motion, float jitterPixelX, float jitterPixelY, long frame, boolean reset) {}

	private static final int UNIFORM_BYTES = 32;
	private static final int STRETCH = 0, TEMPORAL = 1, DLSS = 2;
	private final GfxDevice device;
	private final GpuProgram stretchProgram, temporalProgram, copyProgram, packProgram;
	/** Closed with this, before anything of its own: what brings the picture up by other means (DLSS) and holds textures of the device's. */
	private AutoCloseable attached;
	private final GpuSampler smooth, exact;
	private final GpuBuffer uniforms;
	private final ByteBuffer uniformBytes = ByteBuffer.allocateDirect(UNIFORM_BYTES).order(ByteOrder.nativeOrder());
	private final StageTimings timings;
	/** The game's textures as last imported, by the identifiers they were imported from, and the framebuffer over the output. */
	private GpuTexture source, depth, output;
	private long sourceHandle = -1, depthHandle = -1, outputHandle = -1;
	private GpuFramebuffer outputTarget;
	/** The history: two pictures at the window's size, the one written this frame and the one read; and which is which. */
	private final GpuTexture[] history = new GpuTexture[2];
	private final GpuFramebuffer[] historyTarget = new GpuFramebuffer[2];
	private int historyWidth, historyHeight, turn;
	/** The frame the history was last written in; it is read only in the frame after. */
	private long historyFrame = Long.MIN_VALUE;
	private int passes;
	private boolean historyRead;

	public Upscaler(GfxDevice device, GlslPreprocessor.SourceLoader shaders) {
		this.device = device;
		this.stretchProgram = program(device, shaders, "upscale/stretch", "util/blit.frag");
		this.temporalProgram = program(device, shaders, "upscale/temporal", "upscale/temporal.frag");
		this.copyProgram = program(device, shaders, "upscale/copy", "util/copy.frag");
		this.packProgram = program(device, shaders, "upscale/dlss pack", "upscale/dlss_pack.frag");
		this.smooth = device.createSampler(new SamplerDesc("upscale/smooth", true, SamplerDesc.Mips.NONE));
		this.exact = device.createSampler(new SamplerDesc("upscale/exact", false, SamplerDesc.Mips.NONE));
		this.uniforms = device.createBuffer(new BufferDesc("upscale/frame uniforms", UNIFORM_BYTES, BufferUsage.DYNAMIC, MemoryCategory.FRAME));
		this.timings = new StageTimings(device, "stretch", "temporal", "dlss");
	}

	private static GpuProgram program(GfxDevice device, GlslPreprocessor.SourceLoader shaders, String name, String fragment) {
		return device.createProgram(ProgramDesc.graphics(name, GlslPreprocessor.process("lib/fullscreen.vert", shaders, Map.of()).source(),
			GlslPreprocessor.process(fragment, shaders, Map.of()).source()));
	}

	/**
	 * Stretches this frame's world up to the window's size, smoothly. The history is not kept by this, so a temporal
	 * frame after it starts afresh.
	 *
	 * @param sourceHandle the colour the world was drawn into, as a texture identifier in the graphics API
	 * @param outputHandle the main target's own colour, at the window's size
	 * @return whether anything was drawn: false when the two are the same size
	 */
	public boolean stretch(long sourceHandle, int renderWidth, int renderHeight, long outputHandle, int outputWidth, int outputHeight) {
		historyFrame = Long.MIN_VALUE;
		if (renderWidth == outputWidth && renderHeight == outputHeight)
			return false;
		GpuTexture from = importSource(sourceHandle);
		importOutput(outputHandle);
		GfxDevice.StateScope scope = device.preserveState();
		try {
			timings.begin(STRETCH);
			device.pushDebugGroup("upscale: stretch to the window");
			device.drawFullscreen(stretchProgram, outputTarget, List.of(new TextureBinding(0, from, smooth)), null);
			device.popDebugGroup();
			timings.end(STRETCH);
			passes++;
		} finally {
			scope.close();
		}
		return true;
	}

	/**
	 * One frame of the temporal upscaler: this frame's samples mixed into the history, which is then copied into the
	 * window's colour. The history is read when it was written in the frame just before, at this size, and no reset was
	 * asked for; otherwise it starts from this frame alone.
	 */
	public void temporal(Frame frame) {
		ensureHistory(frame.outputWidth(), frame.outputHeight());
		historyRead = !frame.reset() && historyFrame == frame.frame() - 1;
		GpuTexture colour = importSource(frame.sourceHandle());
		GpuTexture depthTexture = importDepth(frame.depthHandle());
		importOutput(frame.outputHandle());
		uniformBytes.putFloat(0, frame.renderWidth()).putFloat(4, frame.renderHeight()).putFloat(8, frame.outputWidth()).putFloat(12, frame.outputHeight());
		uniformBytes.putFloat(16, frame.jitterPixelX()).putFloat(20, frame.jitterPixelY()).putFloat(24, historyRead ? 1 : 0).putFloat(28, 0);
		GfxDevice.StateScope scope = device.preserveState();
		try {
			device.writeBuffer(uniforms, 0, uniformBytes);
			timings.begin(TEMPORAL);
			device.pushDebugGroup("upscale: temporal");
			int write = turn ^ 1;
			device.drawFullscreen(temporalProgram, historyTarget[write], List.of(new TextureBinding(0, colour, exact), new TextureBinding(1, frame.motion(), exact),
				new TextureBinding(2, depthTexture, exact), new TextureBinding(3, history[turn], smooth)), uniforms);
			device.drawFullscreen(copyProgram, outputTarget, List.of(new TextureBinding(0, history[write], exact)), null);
			device.popDebugGroup();
			timings.end(TEMPORAL);
			turn = write;
			historyFrame = frame.frame();
			passes++;
		} finally {
			scope.close();
		}
	}

	/**
	 * Writes what DLSS reads into three pictures on memory shared with Vulkan (shaders/upscale/dlss_pack.frag): the world
	 * as drawn, its depth as a plain number, and its motion in pixels of the render size.
	 *
	 * @param target a framebuffer over those three pictures in that order, at the render size
	 */
	public void dlssPack(Frame frame, GpuFramebuffer target) {
		historyFrame = Long.MIN_VALUE;
		GpuTexture colour = importSource(frame.sourceHandle());
		GpuTexture depthTexture = importDepth(frame.depthHandle());
		uniformBytes.putFloat(0, frame.renderWidth()).putFloat(4, frame.renderHeight()).putFloat(8, frame.outputWidth()).putFloat(12, frame.outputHeight());
		uniformBytes.putFloat(16, frame.jitterPixelX()).putFloat(20, frame.jitterPixelY()).putFloat(24, 0).putFloat(28, 0);
		GfxDevice.StateScope scope = device.preserveState();
		try {
			device.writeBuffer(uniforms, 0, uniformBytes);
			timings.begin(DLSS);
			device.pushDebugGroup("upscale: what DLSS is given");
			device.drawFullscreen(packProgram, target, List.of(new TextureBinding(0, colour, exact), new TextureBinding(1, frame.motion(), exact),
				new TextureBinding(2, depthTexture, exact)), uniforms);
			device.popDebugGroup();
		} finally {
			scope.close();
		}
	}

	/**
	 * Copies what DLSS wrote into the window's colour, and ends the timing {@link #dlssPack} began: the two OpenGL passes
	 * round DLSS, with the hand-over to Vulkan and back between them, are timed as one stage.
	 *
	 * @param upscaled     DLSS's output as OpenGL sees it, at the window's size
	 * @param outputHandle the main target's own colour
	 */
	public void dlssOutput(GpuTexture upscaled, long outputHandle) {
		importOutput(outputHandle);
		GfxDevice.StateScope scope = device.preserveState();
		try {
			device.pushDebugGroup("upscale: what DLSS made");
			device.drawFullscreen(copyProgram, outputTarget, List.of(new TextureBinding(0, upscaled, exact)), null);
			device.popDebugGroup();
			timings.end(DLSS);
			passes++;
		} finally {
			scope.close();
		}
	}

	/** The GPU time of the two OpenGL passes round DLSS and whatever of the hand-over the timer sees, smoothed, in milliseconds. */
	public double dlssGpuMillis() {
		return timings.gpuMillis(DLSS);
	}

	/** Has something closed when this is, before this lets go of anything; whatever was attached before is closed now. */
	public void attach(AutoCloseable with) {
		closeAttached();
		attached = with;
	}

	private void closeAttached() {
		AutoCloseable was = attached;
		attached = null;
		if (was != null) {
			try {
				was.close();
			} catch (RuntimeException e) {
				throw e;
			} catch (Exception e) {
				throw new IllegalStateException(e);
			}
		}
	}

	/** Whether the last temporal frame read the history (false for the first frame, after a gap, a reset or a resize). */
	public boolean historyRead() {
		return historyRead;
	}

	/** The two history pictures at the window's size, made again when that changes (and then not read until written). */
	private void ensureHistory(int width, int height) {
		if (history[0] != null && width == historyWidth && height == historyHeight)
			return;
		closeHistory();
		for (int i = 0; i < 2; i++) {
			history[i] = device.createTexture(TextureDesc.of("upscale/history " + i, width, height, TextureFormat.RGBA16F, MemoryCategory.FRAME));
			historyTarget[i] = device.createFramebuffer(new FramebufferDesc("upscale/history " + i, List.of(history[i]), null));
		}
		historyWidth = width;
		historyHeight = height;
		historyFrame = Long.MIN_VALUE;
	}

	private void closeHistory() {
		for (int i = 0; i < 2; i++) {
			if (history[i] == null)
				continue;
			historyTarget[i].close();
			history[i].close();
			history[i] = null;
		}
	}

	/** Lets go of the history, while the temporal upscaler is not in use: two pictures at the window's size. */
	public void releaseHistory() {
		closeHistory();
		historyFrame = Long.MIN_VALUE;
	}

	private GpuTexture importSource(long handle) {
		if (handle != sourceHandle) {
			source = device.importTexture("upscale/the world as drawn", handle);
			sourceHandle = handle;
		}
		return source;
	}

	private GpuTexture importDepth(long handle) {
		if (handle != depthHandle) {
			depth = device.importTexture("upscale/the world's depth", handle);
			depthHandle = handle;
		}
		return depth;
	}

	/** The window's colour, imported again only when its identifier changes, with a framebuffer to draw into it. */
	private void importOutput(long handle) {
		if (handle == outputHandle)
			return;
		if (outputTarget != null)
			outputTarget.close();
		output = device.importTexture("upscale/the window's colour", handle);
		outputTarget = device.createFramebuffer(new FramebufferDesc("upscale/the window's colour", List.of(output), null));
		outputHandle = handle;
	}

	/**
	 * The game has remade its targets' textures: identifiers may be given out again for new textures, so nothing imported
	 * is trusted afterwards, and the history starts again.
	 */
	public void targetsRemade() {
		sourceHandle = depthHandle = outputHandle = -1;
		historyFrame = Long.MIN_VALUE;
	}

	/** How many times the picture has been brought up to the window's size since the engine started. */
	public int passes() {
		return passes;
	}

	/** How long bringing the picture up takes; moved on once a frame by the engine, and timed only while wanted. */
	public StageTimings timings() {
		return timings;
	}

	/** The GPU time of the stretch, smoothed, in milliseconds (while timed). */
	public double stretchGpuMillis() {
		return timings.gpuMillis(STRETCH);
	}

	/** The GPU time of the temporal upscaler, both its passes, smoothed, in milliseconds (while timed). */
	public double temporalGpuMillis() {
		return timings.gpuMillis(TEMPORAL);
	}

	@Override
	public void close() {
		closeAttached();
		closeHistory();
		if (outputTarget != null)
			outputTarget.close();
		timings.close();
		uniforms.close();
		smooth.close();
		exact.close();
		packProgram.close();
		copyProgram.close();
		temporalProgram.close();
		stretchProgram.close();
	}
}
