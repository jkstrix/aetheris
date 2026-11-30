package com.comedymonkey.aetheris.upscale;

import java.util.List;
import java.util.Map;

import com.comedymonkey.aetheris.diag.StageTimings;
import com.comedymonkey.aetheris.gfx.api.FramebufferDesc;
import com.comedymonkey.aetheris.gfx.api.GfxDevice;
import com.comedymonkey.aetheris.gfx.api.GpuFramebuffer;
import com.comedymonkey.aetheris.gfx.api.GpuProgram;
import com.comedymonkey.aetheris.gfx.api.GpuSampler;
import com.comedymonkey.aetheris.gfx.api.GpuTexture;
import com.comedymonkey.aetheris.gfx.api.ProgramDesc;
import com.comedymonkey.aetheris.gfx.api.SamplerDesc;
import com.comedymonkey.aetheris.gfx.api.TextureBinding;
import com.comedymonkey.aetheris.shader.GlslPreprocessor;

/**
 * Brings the world, once it is drawn, up to the window's size in the main target's own colour (stages U3 and U4 of
 * docs/architecture/13-upscaling-and-frame-generation.md). With the world drawn at the window's size it has nothing to do.
 * With the world drawn smaller it stretches the picture smoothly (bilinear) into the window's colour.
 * <p>
 * It works on the colour the frame has, after tone mapping, as the owner decided (docs/phases/11-upscaling.md).
 */
public final class Upscaler implements AutoCloseable {
	private final GfxDevice device;
	private final GpuProgram stretchProgram;
	private final GpuSampler smooth;
	private final StageTimings timings;
	private static final int STRETCH = 0;
	/** The game's textures as last imported, by the identifiers they were imported from, and the framebuffer over the output. */
	private GpuTexture source, output;
	private long sourceHandle = -1, outputHandle = -1;
	private GpuFramebuffer outputTarget;
	private int passes;

	public Upscaler(GfxDevice device, GlslPreprocessor.SourceLoader shaders) {
		this.device = device;
		this.stretchProgram = device.createProgram(ProgramDesc.graphics("upscale/stretch", GlslPreprocessor.process("lib/fullscreen.vert", shaders, Map.of()).source(),
			GlslPreprocessor.process("util/blit.frag", shaders, Map.of()).source()));
		this.smooth = device.createSampler(new SamplerDesc("upscale/smooth", true, SamplerDesc.Mips.NONE));
		this.timings = new StageTimings(device, "stretch");
	}

	/**
	 * Brings this frame's world up to the window's size.
	 *
	 * @param sourceHandle the colour the world was drawn into, as a texture identifier in the graphics API
	 * @param outputHandle the main target's own colour, at the window's size
	 * @return whether anything was drawn: false when the two are the same size
	 */
	public boolean resolve(long sourceHandle, int renderWidth, int renderHeight, long outputHandle, int outputWidth, int outputHeight) {
		if (renderWidth == outputWidth && renderHeight == outputHeight)
			return false;
		GpuTexture from = imported(sourceHandle, true);
		// (importing the output makes the framebuffer drawn into)
		imported(outputHandle, false);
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

	/** The game's texture behind an identifier, imported again only when the identifier changes; the output gets a framebuffer. */
	private GpuTexture imported(long handle, boolean isSource) {
		if (isSource) {
			if (handle != sourceHandle) {
				source = device.importTexture("upscale/world at render size", handle);
				sourceHandle = handle;
			}
			return source;
		}
		if (handle != outputHandle) {
			if (outputTarget != null)
				outputTarget.close();
			output = device.importTexture("upscale/the window's colour", handle);
			outputTarget = device.createFramebuffer(new FramebufferDesc("upscale/the window's colour", List.of(output), null));
			outputHandle = handle;
		}
		return output;
	}

	/**
	 * The game has remade its targets' textures: identifiers may be given out again for new textures, so nothing imported
	 * is trusted afterwards.
	 */
	public void targetsRemade() {
		sourceHandle = outputHandle = -1;
	}

	/** How many times the picture has been brought up to the window's size since the engine started. */
	public int passes() {
		return passes;
	}

	/** How long bringing the picture up takes; moved on once a frame by the engine, and timed only while wanted. */
	public StageTimings timings() {
		return timings;
	}

	/** The GPU time of bringing the picture up to the window's size, smoothed, in milliseconds (while timed). */
	public double gpuMillis() {
		return timings.gpuMillis(STRETCH);
	}

	@Override
	public void close() {
		if (outputTarget != null)
			outputTarget.close();
		timings.close();
		smooth.close();
		stretchProgram.close();
	}
}
