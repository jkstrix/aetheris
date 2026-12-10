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
 * <p>
 * With the float scene (review SH15; terrain.TerrainRenderer.sceneFloatOn) the temporal upscaler, DLSS and the stretch
 * for motion blur may be given the world's finished picture in sixteen-bit floats in place of the game's eight-bit frame
 * (terrain.TerrainRenderer.finishedScene), and then bring it up into a picture in floats at the window's size (the
 * finished picture, or the temporal upscaler's history itself), which motion blur works on in turn and
 * {@link #quantise} at last cuts to the window's eight bits, once, with the screen's grain.
 */
public final class Upscaler implements AutoCloseable {
	/** What one frame of the temporal upscaler is given. */
	public record Frame(long sourceHandle, long depthHandle, int renderWidth, int renderHeight, long outputHandle, int outputWidth, int outputHeight,
		GpuTexture motion, float jitterPixelX, float jitterPixelY, long frame, boolean reset) {}

	private static final int UNIFORM_BYTES = 32;
	private static final int STRETCH = 0, TEMPORAL = 1, DLSS = 2;
	private final GfxDevice device;
	private final GpuProgram stretchProgram, temporalProgram, copyProgram, packProgram;
	/**
	 * The float scene's way out (review SH15): the finished picture in sixteen-bit floats at the window's size, which what
	 * brings the float scene up writes and motion blur works on, and the pass that cuts it to the window's eight bits with
	 * the screen's grain (util/quantise.frag). Made only when first asked for: with the float scene off, never.
	 */
	private GpuTexture finished;
	private GpuFramebuffer finishedTarget;
	private GpuProgram quantiseProgram;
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
	/**
	 * What frame generation is given of the world (docs/phases/12-frame-generation.md): made only once it is first asked
	 * for, so that with frame generation never switched on nothing of it exists. The world's depth kept at the end of the
	 * world pass, at the render size, and the frame it was kept in; the program that turns depth and motion over into the
	 * shared pictures; those pictures as imported, by their identifiers and the number of the making they belong to.
	 */
	private final GlslPreprocessor.SourceLoader shaders;
	private GpuProgram generationProgram;
	private GpuTexture worldDepth;
	private GpuFramebuffer worldDepthTarget;
	private long worldDepthFrame = Long.MIN_VALUE;
	/** The hands' depth kept for frame generation, and the frame it was kept in. */
	private GpuTexture handsDepth;
	private GpuFramebuffer handsDepthTarget;
	private long handsDepthFrame = Long.MIN_VALUE;
	private GpuTexture generationDepth, generationMotion;
	private GpuFramebuffer generationTarget;
	private long generationTargets = Long.MIN_VALUE;
	/**
	 * What DLSS Ray Reconstruction is told of the surfaces (shaders/upscale/rr_guides.frag) and the camera's matrix it reads
	 * them with: made only when first asked for, so that with ray reconstruction never switched on nothing of it exists.
	 */
	private GpuProgram guidesProgram;
	private GpuBuffer guidesUniforms;
	private final ByteBuffer guidesBytes = ByteBuffer.allocateDirect(96).order(ByteOrder.nativeOrder());

	/**
	 * The G-buffer's layers ray reconstruction's guides are made from (terrain/gbuffer.frag says what each holds), with the
	 * matrix from clip space to the world round the camera, without the jitter, and the two that make it, the camera's
	 * turn (world round the camera to view) and its projection (view to clip), as ray reconstruction is given them: each
	 * sixteen numbers column by column. And for the specular hit distance (RR plan step 5): the tracer's answers to this
	 * frame's mirrored rays (vk/traced_light.comp, mirrored: how far each went, in alpha), and the depth of the nearest
	 * see-through surface (water, glass, ice: trace/water.frag and trace/seethrough.frag draw it), under which no distance is
	 * given; each null where there is none this frame.
	 */
	public record Surfaces(GpuTexture albedo, GpuTexture normal, GpuTexture material, float[] inverseViewProjection, float[] worldToView, float[] viewToClip,
		GpuTexture mirrored, GpuTexture seeThrough) {}

	public Upscaler(GfxDevice device, GlslPreprocessor.SourceLoader shaders) {
		this.device = device;
		this.shaders = shaders;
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
		GfxDevice.StateScope scope = device.preserveState(1);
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
		temporal(frame, null, false);
	}

	/**
	 * One frame of the temporal upscaler, from the float scene where it is given one (review SH15): this frame's samples,
	 * read from it in place of the frame's colour, mixed into the history, which is then the picture brought up, at the
	 * window's size in sixteen-bit floats, and is not copied into the window's colour ({@link #quantise} does that later).
	 *
	 * @param scene the world's finished picture in floats at the render size (terrain.TerrainRenderer.finishedScene), or
	 *              null for the frame's colour, as {@link #temporal(Frame)}
	 * @param own   whether the picture returned is to be one that may be drawn into (motion blur will): the history is
	 *              then copied into the finished picture, which is returned; otherwise the history itself is, which must
	 *              not be drawn into (the next frame reads it)
	 * @return the picture brought up, in floats; null when the frame's colour was read, and the window's colour written
	 */
	public GpuTexture temporal(Frame frame, GpuTexture scene, boolean own) {
		ensureHistory(frame.outputWidth(), frame.outputHeight());
		historyRead = !frame.reset() && historyFrame == frame.frame() - 1;
		GpuTexture colour = scene != null ? scene : importSource(frame.sourceHandle());
		GpuTexture depthTexture = importDepth(frame.depthHandle());
		if (scene == null)
			importOutput(frame.outputHandle());
		else if (own)
			ensureFinished(frame.outputWidth(), frame.outputHeight());
		GpuTexture result = null;
		uniformBytes.putFloat(0, frame.renderWidth()).putFloat(4, frame.renderHeight()).putFloat(8, frame.outputWidth()).putFloat(12, frame.outputHeight());
		uniformBytes.putFloat(16, frame.jitterPixelX()).putFloat(20, frame.jitterPixelY()).putFloat(24, historyRead ? 1 : 0).putFloat(28, 0);
		GfxDevice.StateScope scope = device.preserveState(4);
		try {
			device.writeBuffer(uniforms, 0, uniformBytes);
			timings.begin(TEMPORAL);
			device.pushDebugGroup("upscale: temporal");
			int write = turn ^ 1;
			device.drawFullscreen(temporalProgram, historyTarget[write], List.of(new TextureBinding(0, colour, exact), new TextureBinding(1, frame.motion(), exact),
				new TextureBinding(2, depthTexture, exact), new TextureBinding(3, history[turn], smooth)), uniforms);
			if (scene == null) {
				device.drawFullscreen(copyProgram, outputTarget, List.of(new TextureBinding(0, history[write], exact)), null);
			} else if (own) {
				device.drawFullscreen(copyProgram, finishedTarget, List.of(new TextureBinding(0, history[write], exact)), null);
				result = finished;
			} else {
				result = history[write];
			}
			device.popDebugGroup();
			timings.end(TEMPORAL);
			turn = write;
			historyFrame = frame.frame();
			passes++;
		} finally {
			scope.close();
		}
		return result;
	}

	/**
	 * Writes what DLSS reads into three pictures on memory shared with Vulkan (shaders/upscale/dlss_pack.frag): the world
	 * as drawn, its depth as a plain number, and its motion in pixels of the render size.
	 *
	 * @param target a framebuffer over those three pictures in that order, at the render size
	 */
	public void dlssPack(Frame frame, GpuFramebuffer target) {
		dlssPack(frame, target, null);
	}

	/**
	 * As {@link #dlssPack(Frame, GpuFramebuffer)}, the world read from the float scene where it is given one (review SH15).
	 *
	 * @param scene the world's finished picture in floats at the render size (terrain.TerrainRenderer.finishedScene), or
	 *              null for the frame's colour
	 */
	public void dlssPack(Frame frame, GpuFramebuffer target, GpuTexture scene) {
		historyFrame = Long.MIN_VALUE;
		GpuTexture colour = scene != null ? scene : importSource(frame.sourceHandle());
		GpuTexture depthTexture = importDepth(frame.depthHandle());
		uniformBytes.putFloat(0, frame.renderWidth()).putFloat(4, frame.renderHeight()).putFloat(8, frame.outputWidth()).putFloat(12, frame.outputHeight());
		uniformBytes.putFloat(16, frame.jitterPixelX()).putFloat(20, frame.jitterPixelY()).putFloat(24, 0).putFloat(28, 0);
		GfxDevice.StateScope scope = device.preserveState(3);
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
	 * Writes what DLSS Ray Reconstruction is told of the surfaces into four pictures on memory shared with Vulkan
	 * (shaders/upscale/rr_guides.frag): the diffuse albedo, the specular albedo, the normals with roughness in alpha, and the
	 * specular hit distance.
	 * Timed with {@link #dlssPack}'s passes, after it.
	 *
	 * @param target a framebuffer over those four pictures in that order, at the render size
	 * @param scene  the world's finished picture in floats, or null for the frame's colour, as {@link #dlssPack} was given
	 */
	public void reconstructionGuides(Frame frame, GpuFramebuffer target, GpuTexture scene, Surfaces surfaces) {
		if (guidesProgram == null) {
			guidesProgram = program(device, shaders, "upscale/ray reconstruction guides", "upscale/rr_guides.frag");
			guidesUniforms = device.createBuffer(new BufferDesc("upscale/ray reconstruction's camera", guidesBytes.capacity(), BufferUsage.DYNAMIC, MemoryCategory.FRAME));
		}
		GpuTexture colour = scene != null ? scene : importSource(frame.sourceHandle());
		GpuTexture depthTexture = importDepth(frame.depthHandle());
		guidesBytes.putFloat(0, frame.renderWidth()).putFloat(4, frame.renderHeight()).putFloat(8, frame.outputWidth()).putFloat(12, frame.outputHeight());
		for (int i = 0; i < 16; i++)
			guidesBytes.putFloat(16 + 4 * i, surfaces.inverseViewProjection()[i]);
		// (whether there are mirrored rays' answers, and a see-through depth, this frame)
		guidesBytes.putFloat(80, surfaces.mirrored() != null ? 1 : 0).putFloat(84, surfaces.seeThrough() != null ? 1 : 0).putFloat(88, 0).putFloat(92, 0);
		GfxDevice.StateScope scope = device.preserveState(7);
		try {
			device.writeBuffer(guidesUniforms, 0, guidesBytes);
			device.pushDebugGroup("upscale: what ray reconstruction is told of the surfaces");
			device.drawFullscreen(guidesProgram, target, List.of(new TextureBinding(0, surfaces.albedo(), exact), new TextureBinding(1, surfaces.normal(), exact),
				new TextureBinding(2, surfaces.material(), exact), new TextureBinding(3, colour, exact), new TextureBinding(4, depthTexture, exact),
				// (where there is none, a picture that is bound, never read: the numbers above say so)
				new TextureBinding(5, surfaces.mirrored() != null ? surfaces.mirrored() : colour, exact),
				new TextureBinding(6, surfaces.seeThrough() != null ? surfaces.seeThrough() : depthTexture, exact)),
				guidesUniforms);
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
		dlssOutput(upscaled, outputHandle, false);
	}

	/**
	 * As {@link #dlssOutput(GpuTexture, long)}, or with the float scene (review SH15) into the finished picture in floats at
	 * the window's size in place of the window's colour, which is returned ({@link #quantise} cuts it to the window's
	 * colour later).
	 *
	 * @param toFinished whether what DLSS made goes into the finished picture
	 * @return the finished picture; null when the window's colour was written
	 */
	public GpuTexture dlssOutput(GpuTexture upscaled, long outputHandle, boolean toFinished) {
		return dlssOutput(upscaled, outputHandle, toFinished, true);
	}

	/**
	 * As {@link #dlssOutput(GpuTexture, long, boolean)}, or, where the finished picture need not be one that may be drawn
	 * into, with no copy at all: what DLSS made is itself returned as the finished picture, as the temporal upscaler's
	 * history is ({@link #temporal(Frame, GpuTexture, boolean)}). It is Vulkan's picture, which the next frame's DLSS writes
	 * again, and must not be drawn into ({@link #isHistory} says so of it); what reads the finished picture reads the same
	 * numbers at the same pixels the copy of it held (util/copy.frag copied texel for texel, into the same format).
	 *
	 * @param own whether the picture returned is to be one that may be drawn into (the finishing of ray reconstruction's
	 *            light draws into it): what DLSS made is then copied into the finished picture as before
	 */
	public GpuTexture dlssOutput(GpuTexture upscaled, long outputHandle, boolean toFinished, boolean own) {
		borrowed = null;
		if (toFinished && !own) {
			borrowed = upscaled;
			timings.end(DLSS);
			return upscaled;
		}
		GpuFramebuffer into;
		if (toFinished) {
			ensureFinished(upscaled.width(), upscaled.height());
			into = finishedTarget;
		} else {
			importOutput(outputHandle);
			into = outputTarget;
		}
		GfxDevice.StateScope scope = device.preserveState(1);
		try {
			device.pushDebugGroup("upscale: what DLSS made");
			device.drawFullscreen(copyProgram, into, List.of(new TextureBinding(0, upscaled, exact)), null);
			device.popDebugGroup();
			timings.end(DLSS);
			passes++;
		} finally {
			scope.close();
		}
		return toFinished ? finished : null;
	}

	/** The framebuffer of the finished picture in floats, as last made (for a pass that finishes it in place); null before. */
	public GpuFramebuffer finishedTarget() {
		return finishedTarget;
	}

	/**
	 * The framebuffer of the finished picture in floats at this size, made (again) if it is not: for motion blur to gather
	 * into from the history, which must not be drawn into ({@link #isHistory}).
	 */
	public GpuFramebuffer finishedTarget(int width, int height) {
		ensureFinished(width, height);
		return finishedTarget;
	}

	/** The finished picture in floats, as last made; null before. */
	public GpuTexture finished() {
		return finished;
	}

	/**
	 * Whether a picture is one of the temporal upscaler's history, which its next frame reads, so is not to be drawn into;
	 * or what DLSS made, given out as the finished picture with no copy ({@link #dlssOutput(GpuTexture, long, boolean,
	 * boolean)}), which is Vulkan's to write and not to be drawn into either.
	 */
	public boolean isHistory(GpuTexture picture) {
		return picture != null && (picture == history[0] || picture == history[1] || picture == borrowed);
	}

	/** What DLSS made, where the last {@link #dlssOutput} gave it out as the finished picture itself; null otherwise. */
	private GpuTexture borrowed;

	/**
	 * The float scene (review SH15) stretched smoothly up to the window's size into the finished picture in floats, which
	 * is returned: for motion blur to work on where nothing else brings the world up, and it was drawn smaller. The history
	 * is not kept by this, so a temporal frame after it starts afresh.
	 *
	 * @param scene the world's finished picture in floats at the render size (terrain.TerrainRenderer.finishedScene)
	 */
	public GpuTexture stretchFinished(GpuTexture scene, int outputWidth, int outputHeight) {
		historyFrame = Long.MIN_VALUE;
		ensureFinished(outputWidth, outputHeight);
		GfxDevice.StateScope scope = device.preserveState(1);
		try {
			timings.begin(STRETCH);
			device.pushDebugGroup("upscale: the float scene stretched to the window");
			device.drawFullscreen(stretchProgram, finishedTarget, List.of(new TextureBinding(0, scene, smooth)), null);
			device.popDebugGroup();
			timings.end(STRETCH);
			passes++;
		} finally {
			scope.close();
		}
		return finished;
	}

	/**
	 * The finished picture in floats (review SH15: what brought the float scene up to the window's size, motion blur
	 * worked on it) cut to the window's eight bits into its colour, once, with the screen's grain of half a step
	 * (util/quantise.frag), so that its gradients do not band. The program is made the first time this is asked for.
	 *
	 * @param picture      the finished picture, at the window's size
	 * @param outputHandle the main target's own colour
	 */
	public void quantise(GpuTexture picture, long outputHandle) {
		if (quantiseProgram == null)
			quantiseProgram = program(device, shaders, "upscale/quantise", "util/quantise.frag");
		importOutput(outputHandle);
		GfxDevice.StateScope scope = device.preserveState(1);
		try {
			device.pushDebugGroup("upscale: the finished picture cut to the window's colour");
			device.drawFullscreen(quantiseProgram, outputTarget, List.of(new TextureBinding(0, picture, exact)), null);
			device.popDebugGroup();
		} finally {
			scope.close();
		}
	}

	/** The finished picture in floats at the window's size, made again when that changes. */
	private void ensureFinished(int width, int height) {
		if (finished != null && finished.width() == width && finished.height() == height)
			return;
		releaseFinished();
		finished = device.createTexture(TextureDesc.of("upscale/finished picture in floats", width, height, TextureFormat.RGBA16F, MemoryCategory.FRAME));
		finishedTarget = device.createFramebuffer(new FramebufferDesc("upscale/finished picture in floats", List.of(finished), null));
	}

	/** Lets go of the finished picture in floats, while the float scene is not brought up this way (review SH15). */
	public void releaseFinished() {
		if (finished == null)
			return;
		finishedTarget.close();
		finished.close();
		finishedTarget = null;
		finished = null;
	}

	/**
	 * Keeps the world's depth for frame generation, at the end of the world pass of the frame's main view: the game clears
	 * the depth before it draws the hand, and frame generation needs the depth of what the picture shows
	 * (shaders/upscale/fg_pack.frag reads it back). Made at the render size when first wanted and again when that changes.
	 *
	 * @param depthHandle the frame's depth as the world left it, as a texture identifier in the graphics API
	 * @param frame       the engine's frame number, which the depth is then known to belong to
	 */
	public void frameGenerationWorldDepth(long depthHandle, int renderWidth, int renderHeight, long frame) {
		if (worldDepth == null || worldDepth.width() != renderWidth || worldDepth.height() != renderHeight) {
			closeWorldDepth();
			worldDepth = device.createTexture(TextureDesc.of("frame generation/the world's depth", renderWidth, renderHeight, TextureFormat.R32F, MemoryCategory.FRAME));
			worldDepthTarget = device.createFramebuffer(new FramebufferDesc("frame generation/the world's depth", List.of(worldDepth), null));
		}
		GpuTexture from = importDepth(depthHandle);
		GfxDevice.StateScope scope = device.preserveState(1);
		try {
			device.pushDebugGroup("frame generation: the world's depth, kept");
			device.drawFullscreen(copyProgram, worldDepthTarget, List.of(new TextureBinding(0, from, exact)), null);
			device.popDebugGroup();
		} finally {
			scope.close();
		}
		worldDepthFrame = frame;
	}

	/**
	 * Keeps the depth of the hands for frame generation, taken as soon as the game has drawn them, from the depth they
	 * were drawn into, which then holds them alone (the game clears it before it draws them). That is the main target's
	 * own depth, or with Veil installed the depth of Veil's first-person framebuffer, which the main target's depth never
	 * receives: read from the main target at the end of the frame, as it first was, the hand had no depth with Veil, and
	 * frame generation was given the world's depth and the camera's motion for it.
	 *
	 * @param handDepth the depth the hands were just drawn into
	 * @param frame     the engine's frame number, which the depth is then known to belong to
	 */
	public void frameGenerationHandDepth(GpuTexture handDepth, long frame) {
		int width = handDepth.width(), height = handDepth.height();
		if (handsDepth == null || handsDepth.width() != width || handsDepth.height() != height) {
			closeHandsDepth();
			handsDepth = device.createTexture(TextureDesc.of("frame generation/the hands' depth", width, height, TextureFormat.R32F, MemoryCategory.FRAME));
			handsDepthTarget = device.createFramebuffer(new FramebufferDesc("frame generation/the hands' depth", List.of(handsDepth), null));
		}
		GfxDevice.StateScope scope = device.preserveState(1);
		try {
			device.pushDebugGroup("frame generation: the hands' depth, kept");
			device.drawFullscreen(copyProgram, handsDepthTarget, List.of(new TextureBinding(0, handDepth, exact)), null);
			device.popDebugGroup();
		} finally {
			scope.close();
		}
		handsDepthFrame = frame;
	}

	/**
	 * Writes what frame generation reads of the world into two pictures on memory shared with Vulkan, turned over so their
	 * first row is the top of the screen (shaders/upscale/fg_pack.frag): the depth, and the motion in render pixels with y
	 * down. Once the world is drawn and brought up to the window's size.
	 *
	 * @param frameDepthHandle the frame's depth now, after the hand, at the render size
	 * @param motion           this frame's motion vectors (terrain.TerrainRenderer.motionVectors)
	 * @param depthTarget      the shared depth picture's identifier in the graphics API, R32F at the render size
	 * @param motionTarget     the shared motion picture's, RG16F at the render size
	 * @param targets          a number that changes whenever those pictures are made again, so that a new picture under an
	 *                         identifier OpenGL gave out before is never taken for the old one
	 * @param frame            the engine's frame number: the world's depth is used if it was kept in this frame
	 */
	public void frameGenerationPack(long frameDepthHandle, GpuTexture motion, int renderWidth, int renderHeight, long depthTarget, long motionTarget, long targets,
		long frame) {
		if (generationProgram == null)
			generationProgram = program(device, shaders, "upscale/frame generation pack", "upscale/fg_pack.frag");
		if (targets != generationTargets) {
			closeGenerationTargets();
			generationDepth = device.importTexture("frame generation/depth", depthTarget);
			generationMotion = device.importTexture("frame generation/motion", motionTarget);
			generationTarget = device.createFramebuffer(new FramebufferDesc("frame generation/what it is given", List.of(generationDepth, generationMotion), null));
			generationTargets = targets;
		}
		// (the hands' own depth where it was kept this frame; the frame's depth as it is now where no hands were drawn)
		boolean hands = handsDepthFrame == frame && handsDepth != null && handsDepth.width() == renderWidth && handsDepth.height() == renderHeight;
		GpuTexture frameDepth = hands ? handsDepth : importDepth(frameDepthHandle);
		boolean kept = worldDepthFrame == frame && worldDepth != null && worldDepth.width() == renderWidth && worldDepth.height() == renderHeight;
		uniformBytes.putFloat(0, renderWidth).putFloat(4, renderHeight).putFloat(8, 0).putFloat(12, 0);
		uniformBytes.putFloat(16, kept ? 1 : 0).putFloat(20, 0).putFloat(24, 0).putFloat(28, 0);
		GfxDevice.StateScope scope = device.preserveState(3);
		try {
			device.writeBuffer(uniforms, 0, uniformBytes);
			device.pushDebugGroup("frame generation: depth and motion, turned over");
			// (with no world depth kept, the frame's depth is bound in its place and not read past the first test)
			device.drawFullscreen(generationProgram, generationTarget, List.of(new TextureBinding(0, kept ? worldDepth : frameDepth, exact),
				new TextureBinding(1, frameDepth, exact), new TextureBinding(2, motion, exact)), uniforms);
			device.popDebugGroup();
		} finally {
			scope.close();
		}
	}

	/** Lets go of what frame generation was given, while it is not in use: the kept depth and the imported pictures. */
	public void releaseFrameGeneration() {
		closeWorldDepth();
		closeHandsDepth();
		closeGenerationTargets();
		worldDepthFrame = Long.MIN_VALUE;
		handsDepthFrame = Long.MIN_VALUE;
	}

	private void closeHandsDepth() {
		if (handsDepth == null)
			return;
		handsDepthTarget.close();
		handsDepth.close();
		handsDepthTarget = null;
		handsDepth = null;
	}

	private void closeWorldDepth() {
		if (worldDepth == null)
			return;
		worldDepthTarget.close();
		worldDepth.close();
		worldDepthTarget = null;
		worldDepth = null;
	}

	private void closeGenerationTargets() {
		if (generationTarget == null)
			return;
		// (the pictures themselves are the presenter's; only the framebuffer over them is this one's)
		generationTarget.close();
		generationTarget = null;
		generationDepth = generationMotion = null;
		generationTargets = Long.MIN_VALUE;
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
		releaseFrameGeneration();
		releaseFinished();
		if (quantiseProgram != null)
			quantiseProgram.close();
		if (generationProgram != null)
			generationProgram.close();
		if (guidesProgram != null) {
			guidesProgram.close();
			guidesUniforms.close();
		}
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
