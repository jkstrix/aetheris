package com.comedymonkey.aetheris.blur;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import java.util.Map;

import org.joml.Matrix4f;
import org.joml.Matrix4fc;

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
 * Motion blur (docs/phases/13-motion-blur.md): each surface smeared along the way it moved on the screen while a
 * camera's shutter would have been open, for a share of each step of game time ({@link ShutterClock} decides what it is
 * measured against). Camera motion only: the world is taken to stand still, as for the motion vectors.
 * <p>
 * Three moments in a frame, each a call here:
 * <ol>
 * <li>{@link #velocity}, at the end of the world pass, at the render size: from the world's depth, every pixel's streak
 * and distance (shaders/blur/velocity.frag) into a picture of the blur's own, before the game clears the depth for the
 * hand.</li>
 * <li>{@link #hand}, once the hands are drawn and before the screen's overlays: the hand marked in that picture
 * (shaders/blur/hand.frag), so it is neither blurred nor smeared over the world.</li>
 * <li>{@link #gather}, once the world has been brought up to the window's size and before the interface: the longest
 * streak in each tile and among its neighbours (shaders/blur/tiles.frag, neighbours.frag), then the gather itself at the
 * window's size (shaders/blur/gather.frag) from a copy of the window's colour into it.</li>
 * </ol>
 * A still frame runs none of them ({@link #still}): one with no reference, or whose reference is this same view, which
 * gives every pixel a streak too short for the gather to draw.
 * Nothing exists until the first frame that asks for it, and {@link #release} lets go of everything, the programs too:
 * with motion blur off this holds no object on the device and runs no pass.
 */
public final class MotionBlur implements AutoCloseable {
	/** The size of shaders/lib/motion_blur.glsl's uniform block, which every pass reads: two mat4 and four vec4. */
	public static final int UNIFORM_BYTES = 192;
	/**
	 * The longest streak, in pixels of the shown picture, that a frame can be shown to have everywhere for it to be still:
	 * the gather draws nothing where no streak reaches half a pixel, and the rest is room for the rounding of the
	 * shaders' own sums.
	 */
	static final double STILL_PIXELS = 0.2;
	/** For timing both ways: every pass runs in a still frame too, as it did before such frames were left out. */
	private static final boolean STILL_DRAWN = Boolean.getBoolean("aetheris.blurStillDrawn");
	/** A tile's side is the window's height over this many pixels, held between the next two; the longest half-streak is one tile. */
	private static final float TILES_UP = 40;
	private static final int LEAST_TILE = 8, MOST_TILE = 64;
	private static final int VELOCITY = 0, HAND = 1, GATHER = 2;

	/**
	 * What the first pass of a frame is given.
	 *
	 * @param depthHandle  the world's depth as the world pass left it, as a texture identifier in the graphics API
	 * @param drawn        this frame's view-projection as drawn, its jitter in it, from camera-relative positions to clip space
	 * @param jitterX      this frame's jitter in clip space for each unit of w (0 in a frame not shifted)
	 * @param reference    the view measured against, without its jitter ({@link ShutterClock#referenceView}); null for none,
	 *                     and then nothing is blurred
	 * @param movedX       where the camera is now less where it was at the reference, in blocks
	 * @param halfShutter  {@link #halfShutter} for this frame
	 * @param frame        the engine's frame number: the later passes run only in the frame this one ran in
	 */
	public record Frame(long depthHandle, int renderWidth, int renderHeight, int shownWidth, int shownHeight, Matrix4fc drawn, float jitterX, float jitterY,
		Matrix4fc reference, float movedX, float movedY, float movedZ, float halfShutter, long frame) {}

	private final GfxDevice device;
	private final GlslPreprocessor.SourceLoader shaders;
	private final ByteBuffer uniformBytes = ByteBuffer.allocateDirect(UNIFORM_BYTES).order(ByteOrder.nativeOrder());
	private final Matrix4f scratch = new Matrix4f();
	/** Made at the first frame that asks for the blur, let go of by {@link #release}. */
	private GpuProgram velocityProgram, handProgram, acrossProgram, downProgram, neighboursProgram, copyProgram, gatherProgram;
	/** The gather that writes every pixel, made the first time it is asked for (only with the float scene's temporal upscaler). */
	private GpuProgram gatherEveryProgram;
	private GpuSampler exact;
	private GpuBuffer uniforms;
	private StageTimings timings;
	private boolean timed = true;
	/** The blur's velocity picture, at the render size. */
	private GpuTexture velocity;
	private GpuFramebuffer velocityTarget;
	/** The tiles' pictures: across (a texel for each tile across and each row of the render size), the tiles, and their neighbourhoods. */
	private GpuTexture across, tiles, neighbours;
	private GpuFramebuffer acrossTarget, tilesTarget, neighboursTarget;
	private int tileSide, tilesAcross, tilesUp, acrossRows;
	/** The copy of the window's colour the gather reads, and the window's colour it writes into, imported by its identifier. */
	private GpuTexture copy, shown;
	private GpuFramebuffer copyTarget, shownTarget;
	private long shownHandle = -1;
	/**
	 * With the float scene (review SH15): the copy in sixteen-bit floats of the picture in floats the world was brought up
	 * into, and a framebuffer over that picture, with the picture it was made over. Made only when first asked for.
	 */
	private GpuTexture floatCopy, floatShown;
	private GpuFramebuffer floatCopyTarget, floatShownTarget;
	/** The world's depth as last imported, by its identifier. */
	private GpuTexture depth;
	private long depthHandle = -1;
	/** The frame the velocity picture was made in, and the window's size it was made for. */
	private long velocityFrame = Long.MIN_VALUE;
	/** The last frame found still, in which no pass runs. */
	private long stillFrame = Long.MIN_VALUE;
	private int shownWidth, shownHeight;
	private boolean handMarked, gathered;

	/** Makes nothing on the device: that waits for the first frame that asks for the blur. */
	public MotionBlur(GfxDevice device, GlslPreprocessor.SourceLoader shaders) {
		this.device = device;
		this.shaders = shaders;
	}

	/** A tile's side in pixels of the window, for a window this many pixels high: also the longest half-streak. */
	public static int tileSide(int shownHeight) {
		return Math.max(LEAST_TILE, Math.min(MOST_TILE, Math.round(shownHeight / TILES_UP)));
	}

	/** How many tiles of this side cover a side of the window this many pixels long. */
	public static int tiles(int side, int tileSide) {
		return (side + tileSide - 1) / tileSide;
	}

	/**
	 * What a surface's movement on the screen since the reference is multiplied by to give half its streak: half the
	 * shutter, as a share of the step (the streak is centred on where the surface is drawn), and half that again while
	 * frame generation shows a frame between each two drawn, since each frame is then shown for half the step. (NVIDIA's
	 * frame generation guide asks for the blur to be halved for one generated frame.)
	 *
	 * @param shutterPercent  how long the shutter is open, as a percentage of each step of game time
	 * @param framesGenerated whether a frame is generated between each two drawn
	 */
	public static float halfShutter(int shutterPercent, boolean framesGenerated) {
		float share = Math.max(0, Math.min(100, shutterPercent)) / 100f;
		return share * 0.5f * (framesGenerated ? 0.5f : 1f);
	}

	/**
	 * The first pass of a frame: every pixel's streak and distance, at the render size, into the blur's velocity picture.
	 * Also writes the numbers every pass of this frame reads. In a still frame ({@link #still}) nothing is drawn, and
	 * neither are the later passes.
	 */
	public void velocity(Frame frame) {
		make();
		if (!STILL_DRAWN && still(frame)) {
			// (nothing the gather would draw: no pass runs this frame, and the picture is left as it is)
			velocityFrame = stillFrame = frame.frame();
			shownWidth = frame.shownWidth();
			shownHeight = frame.shownHeight();
			handMarked = gathered = false;
			return;
		}
		ensureVelocity(frame.renderWidth(), frame.renderHeight());
		ensureTiles(frame.shownWidth(), frame.shownHeight(), frame.renderHeight());
		GpuTexture from = importDepth(frame.depthHandle());
		writeUniforms(frame);
		GfxDevice.StateScope scope = device.preserveState();
		try {
			device.writeBuffer(uniforms, 0, uniformBytes);
			timings.begin(VELOCITY);
			device.pushDebugGroup("motion blur: streaks");
			device.drawFullscreen(velocityProgram, velocityTarget, List.of(new TextureBinding(0, from, exact)), uniforms);
			device.popDebugGroup();
			timings.end(VELOCITY);
		} finally {
			scope.close();
		}
		velocityFrame = frame.frame();
		stillFrame = Long.MIN_VALUE;
		shownWidth = frame.shownWidth();
		shownHeight = frame.shownHeight();
		handMarked = gathered = false;
	}

	/**
	 * Whether no pixel of this frame can have a streak the gather would draw. With no reference, every streak is nought
	 * (shaders/blur/velocity.frag). With the camera in the very place of the reference, a pixel's streak is how far the
	 * reference puts the point the pixel shows from where this frame's view, its jitter taken out, puts it. The streaks
	 * shader takes that point from the inverted view the uniforms are given; so this view inverted, as they are given it,
	 * then the reference, is the jitter's translation the other way plus a difference, which is worked out here. The point
	 * is at x, y and depth between -1 and 1 on the screen, and that difference moves it on the screen by no more than the
	 * sums below, whatever it shows. When that is under {@link #STILL_PIXELS} the frame is still: the reference is this
	 * same view, rounding aside. A held reference from another place, or that looked another way, is not.
	 */
	public static boolean still(Frame frame) {
		if (frame.reference() == null)
			return true;
		if (frame.movedX() != 0 || frame.movedY() != 0 || frame.movedZ() != 0)
			return false;
		// (the view as drawn, inverted in floats as writeUniforms gives it to the shaders; then the reference, in doubles)
		Matrix4f inverse = new Matrix4f(frame.drawn()).invert();
		org.joml.Matrix4d through = new org.joml.Matrix4d().set(frame.reference()).mul(new org.joml.Matrix4d().set(inverse));
		// less the jitter's translation the other way: what is left is the difference
		through.m00(through.m00() - 1).m11(through.m11() - 1).m22(through.m22() - 1).m33(through.m33() - 1);
		through.m30(through.m30() + frame.jitterX()).m31(through.m31() + frame.jitterY());
		double across = 0, up = 0, w = 0;
		for (int column = 0; column < 4; column++) {
			across += Math.abs(through.get(column, 0));
			up += Math.abs(through.get(column, 1));
			w += Math.abs(through.get(column, 3));
		}
		if (!(w < 0.5))
			return false;
		// (how far the reference moves the point on the screen, as a share of the screen's width and height, at most)
		double x = (across + (1 + Math.abs(frame.jitterX())) * w) / (1 - w) * 0.5, y = (up + (1 + Math.abs(frame.jitterY())) * w) / (1 - w) * 0.5;
		double streak = Math.hypot(x * frame.shownWidth(), y * frame.shownHeight()) * Math.abs(frame.halfShutter());
		return streak <= STILL_PIXELS;
	}

	/** Whether the last frame the streaks were asked for was still, so that no pass ran in it. */
	public boolean wasStill() {
		return stillFrame != Long.MIN_VALUE && stillFrame == velocityFrame;
	}

	private void writeUniforms(Frame frame) {
		scratch.set(frame.drawn()).invert().get(0, uniformBytes);
		boolean known = frame.reference() != null;
		(known ? scratch.set(frame.reference()) : scratch.identity()).get(64, uniformBytes);
		uniformBytes.putFloat(128, frame.movedX()).putFloat(132, frame.movedY()).putFloat(136, frame.movedZ()).putFloat(140, known ? 1 : 0);
		uniformBytes.putFloat(144, frame.renderWidth()).putFloat(148, frame.renderHeight()).putFloat(152, frame.shownWidth()).putFloat(156, frame.shownHeight());
		uniformBytes.putFloat(160, frame.halfShutter()).putFloat(164, tileSide).putFloat(168, tileSide).putFloat(172, 0);
		uniformBytes.putFloat(176, frame.jitterX()).putFloat(180, frame.jitterY()).putFloat(184, tilesAcross).putFloat(188, tilesUp);
	}

	/**
	 * Marks the hand in this frame's velocity picture, from the depth the hands were just drawn into. Nothing is done in
	 * a frame without a velocity picture, or when that depth is not the render size (it then cannot be the hand's).
	 *
	 * @param handDepth the depth the hands were drawn into, imported for this frame (the identifier can name a new texture
	 *                  of another size from one frame to the next: Veil remakes its first-person framebuffer when the
	 *                  main target's size changes)
	 * @return whether the hand was marked
	 */
	public boolean hand(GpuTexture handDepth, long frame) {
		if (velocityFrame != frame || stillFrame == frame || velocity == null || handDepth.width() != velocity.width() || handDepth.height() != velocity.height())
			return false;
		GfxDevice.StateScope scope = device.preserveState();
		try {
			timings.begin(HAND);
			device.pushDebugGroup("motion blur: the hand");
			device.drawFullscreen(handProgram, velocityTarget, List.of(new TextureBinding(0, handDepth, exact)), uniforms);
			device.popDebugGroup();
			timings.end(HAND);
		} finally {
			scope.close();
		}
		handMarked = true;
		return true;
	}

	/**
	 * The blur itself, into the window's colour: the tiles, their neighbourhoods, a copy of the window's colour, and the
	 * gather from it. Only in the frame the velocity picture was made in, for the window's size it was made for.
	 *
	 * @param colourHandle the main target's own colour, at the window's size, as a texture identifier in the graphics API
	 * @return whether the blur was drawn
	 */
	public boolean gather(long colourHandle, int width, int height, long frame) {
		gathered = false;
		if (velocityFrame != frame || stillFrame == frame || velocity == null || width != shownWidth || height != shownHeight)
			return false;
		ensureCopy(width, height);
		importShown(colourHandle);
		GfxDevice.StateScope scope = device.preserveState();
		try {
			timings.begin(GATHER);
			device.pushDebugGroup("motion blur: gather");
			device.drawFullscreen(acrossProgram, acrossTarget, List.of(new TextureBinding(0, velocity, exact)), uniforms);
			device.drawFullscreen(downProgram, tilesTarget, List.of(new TextureBinding(0, across, exact)), uniforms);
			device.drawFullscreen(neighboursProgram, neighboursTarget, List.of(new TextureBinding(0, tiles, exact)), uniforms);
			device.drawFullscreen(copyProgram, copyTarget, List.of(new TextureBinding(0, shown, exact)), null);
			device.drawFullscreen(gatherProgram, shownTarget, List.of(new TextureBinding(0, copy, exact), new TextureBinding(1, velocity, exact),
				new TextureBinding(2, neighbours, exact)), uniforms);
			device.popDebugGroup();
			timings.end(GATHER);
		} finally {
			scope.close();
		}
		gathered = true;
		return true;
	}

	/**
	 * The blur itself, as {@link #gather(long, int, int, long)}, into the picture in floats the float scene was brought up
	 * into (review SH15; upscale.Upscaler), from a copy of it in floats: the blur is then worked out uncut, and the picture
	 * is cut to the window's colour after it.
	 *
	 * @param picture the world brought up to the window's size, in sixteen-bit floats
	 * @return whether the blur was drawn
	 */
	public boolean gather(GpuTexture picture, long frame) {
		gathered = false;
		int width = picture.width(), height = picture.height();
		if (velocityFrame != frame || stillFrame == frame || velocity == null || width != shownWidth || height != shownHeight)
			return false;
		if (floatCopy == null || floatCopy.width() != width || floatCopy.height() != height) {
			closeFloatCopy();
			floatCopy = device.createTexture(TextureDesc.of("blur/the picture in floats, copied", width, height, TextureFormat.RGBA16F, MemoryCategory.FRAME));
			floatCopyTarget = device.createFramebuffer(new FramebufferDesc("blur/the picture in floats, copied", List.of(floatCopy), null));
		}
		if (floatShown != picture) {
			forgetFloatShown();
			floatShownTarget = device.createFramebuffer(new FramebufferDesc("blur/the picture in floats", List.of(picture), null));
			floatShown = picture;
		}
		GfxDevice.StateScope scope = device.preserveState();
		try {
			timings.begin(GATHER);
			device.pushDebugGroup("motion blur: gather, in floats");
			device.drawFullscreen(acrossProgram, acrossTarget, List.of(new TextureBinding(0, velocity, exact)), uniforms);
			device.drawFullscreen(downProgram, tilesTarget, List.of(new TextureBinding(0, across, exact)), uniforms);
			device.drawFullscreen(neighboursProgram, neighboursTarget, List.of(new TextureBinding(0, tiles, exact)), uniforms);
			device.drawFullscreen(copyProgram, floatCopyTarget, List.of(new TextureBinding(0, picture, exact)), null);
			device.drawFullscreen(gatherProgram, floatShownTarget, List.of(new TextureBinding(0, floatCopy, exact), new TextureBinding(1, velocity, exact),
				new TextureBinding(2, neighbours, exact)), uniforms);
			device.popDebugGroup();
			timings.end(GATHER);
		} finally {
			scope.close();
		}
		gathered = true;
		return true;
	}

	/**
	 * Whether {@link #gather} would draw in this frame for a window of this size: the frame's streaks were made, for this
	 * size, and the frame is not still.
	 */
	public boolean willGather(int width, int height, long frame) {
		return velocityFrame == frame && stillFrame != frame && velocity != null && width == shownWidth && height == shownHeight;
	}

	/**
	 * The blur itself, as {@link #gather(GpuTexture, long)}, from a picture in floats that must not be drawn into (the
	 * temporal upscaler's history, which its next frame reads) into another of the same size, with no copy made first.
	 * Every pixel of that one is written (shaders/blur/gather.frag, EVERY_PIXEL): where the gather would draw, what it
	 * draws; elsewhere the picture's own pixel, as the copy it was gathered over held it.
	 *
	 * @param picture the world brought up to the window's size, in sixteen-bit floats, only read
	 * @param into    a framebuffer over a picture in sixteen-bit floats of that size
	 * @return whether the blur was drawn; when not, nothing was written
	 */
	public boolean gather(GpuTexture picture, GpuFramebuffer into, long frame) {
		gathered = false;
		if (!willGather(picture.width(), picture.height(), frame) || into.width() != picture.width() || into.height() != picture.height())
			return false;
		if (gatherEveryProgram == null)
			gatherEveryProgram = program("blur/gather, every pixel", "blur/gather.frag", Map.of("EVERY_PIXEL", ""));
		GfxDevice.StateScope scope = device.preserveState();
		try {
			timings.begin(GATHER);
			device.pushDebugGroup("motion blur: gather, in floats, into a picture of its own");
			device.drawFullscreen(acrossProgram, acrossTarget, List.of(new TextureBinding(0, velocity, exact)), uniforms);
			device.drawFullscreen(downProgram, tilesTarget, List.of(new TextureBinding(0, across, exact)), uniforms);
			device.drawFullscreen(neighboursProgram, neighboursTarget, List.of(new TextureBinding(0, tiles, exact)), uniforms);
			device.drawFullscreen(gatherEveryProgram, into, List.of(new TextureBinding(0, picture, exact), new TextureBinding(1, velocity, exact),
				new TextureBinding(2, neighbours, exact)), uniforms);
			device.popDebugGroup();
			timings.end(GATHER);
		} finally {
			scope.close();
		}
		gathered = true;
		return true;
	}

	private void closeFloatCopy() {
		if (floatCopy == null)
			return;
		floatCopyTarget.close();
		floatCopy.close();
		floatCopyTarget = null;
		floatCopy = null;
	}

	/** Forgets the picture in floats drawn into, and closes the framebuffer over it (the picture is not this one's). */
	private void forgetFloatShown() {
		if (floatShownTarget != null)
			floatShownTarget.close();
		floatShownTarget = null;
		floatShown = null;
	}

	/** The programs, samplers, uniform buffer and timers, at the first frame that asks for them. */
	private void make() {
		if (velocityProgram != null)
			return;
		try {
			velocityProgram = program("blur/streaks", "blur/velocity.frag", Map.of());
			handProgram = program("blur/hand", "blur/hand.frag", Map.of());
			acrossProgram = program("blur/tiles across", "blur/tiles.frag", Map.of("ACROSS", ""));
			downProgram = program("blur/tiles", "blur/tiles.frag", Map.of());
			neighboursProgram = program("blur/neighbours", "blur/neighbours.frag", Map.of());
			copyProgram = program("blur/copy", "util/copy.frag", Map.of());
			gatherProgram = program("blur/gather", "blur/gather.frag", Map.of());
			exact = device.createSampler(new SamplerDesc("blur/exact", false, SamplerDesc.Mips.NONE));
			uniforms = device.createBuffer(new BufferDesc("blur/frame uniforms", UNIFORM_BYTES, BufferUsage.DYNAMIC, MemoryCategory.FRAME));
			timings = new StageTimings(device, "streaks", "hand", "gather");
			timings.setWanted(timed);
		} catch (RuntimeException | Error e) {
			// (a shader the driver will not take: nothing half-made is left behind)
			release();
			throw e;
		}
	}

	private GpuProgram program(String name, String fragment, Map<String, String> defines) {
		return device.createProgram(ProgramDesc.graphics(name, GlslPreprocessor.process("lib/fullscreen.vert", shaders, Map.of()).source(),
			GlslPreprocessor.process(fragment, shaders, defines).source()));
	}

	private void ensureVelocity(int width, int height) {
		if (velocity != null && velocity.width() == width && velocity.height() == height)
			return;
		closeVelocity();
		velocity = device.createTexture(TextureDesc.of("blur/streaks", width, height, TextureFormat.RGBA16F, MemoryCategory.FRAME));
		velocityTarget = device.createFramebuffer(new FramebufferDesc("blur/streaks", List.of(velocity), null));
	}

	private void ensureTiles(int shownWidth, int shownHeight, int renderHeight) {
		int side = tileSide(shownHeight), wide = tiles(shownWidth, side), high = tiles(shownHeight, side);
		if (across != null && side == tileSide && wide == tilesAcross && high == tilesUp && renderHeight == acrossRows)
			return;
		closeTiles();
		tileSide = side;
		tilesAcross = wide;
		tilesUp = high;
		acrossRows = renderHeight;
		across = device.createTexture(TextureDesc.of("blur/tiles across", wide, renderHeight, TextureFormat.RG16F, MemoryCategory.FRAME));
		acrossTarget = device.createFramebuffer(new FramebufferDesc("blur/tiles across", List.of(across), null));
		tiles = device.createTexture(TextureDesc.of("blur/tiles", wide, high, TextureFormat.RG16F, MemoryCategory.FRAME));
		tilesTarget = device.createFramebuffer(new FramebufferDesc("blur/tiles", List.of(tiles), null));
		neighbours = device.createTexture(TextureDesc.of("blur/neighbours", wide, high, TextureFormat.RG16F, MemoryCategory.FRAME));
		neighboursTarget = device.createFramebuffer(new FramebufferDesc("blur/neighbours", List.of(neighbours), null));
	}

	private void ensureCopy(int width, int height) {
		if (copy != null && copy.width() == width && copy.height() == height)
			return;
		closeCopy();
		copy = device.createTexture(TextureDesc.of("blur/the window's colour, copied", width, height, TextureFormat.RGBA8, MemoryCategory.FRAME));
		copyTarget = device.createFramebuffer(new FramebufferDesc("blur/the window's colour, copied", List.of(copy), null));
	}

	private GpuTexture importDepth(long handle) {
		if (handle != depthHandle) {
			// (closing an imported texture only forgets it: the game's own is never deleted)
			if (depth != null)
				depth.close();
			depth = device.importTexture("blur/the world's depth", handle);
			depthHandle = handle;
		}
		return depth;
	}

	/** The window's colour, imported again only when its identifier changes, with a framebuffer to draw into it. */
	private void importShown(long handle) {
		if (handle == shownHandle)
			return;
		forgetShown();
		shown = device.importTexture("blur/the window's colour", handle);
		shownTarget = device.createFramebuffer(new FramebufferDesc("blur/the window's colour", List.of(shown), null));
		shownHandle = handle;
	}

	/**
	 * The game has remade its targets' textures: identifiers may be given out again for new textures, so nothing imported
	 * is trusted afterwards.
	 */
	public void targetsRemade() {
		forgetDepth();
		forgetShown();
	}

	/** Forgets the world's depth as imported (closing an imported texture never deletes the game's own). */
	private void forgetDepth() {
		if (depth != null)
			depth.close();
		depth = null;
		depthHandle = -1;
	}

	/** Forgets the window's colour as imported, and closes the framebuffer over it. */
	private void forgetShown() {
		if (shownTarget != null)
			shownTarget.close();
		if (shown != null)
			shown.close();
		shownTarget = null;
		shown = null;
		shownHandle = -1;
	}

	/** A frame starts: the stages' times that have come back are taken in. */
	public void frameStarted() {
		if (timings != null)
			timings.endFrame();
	}

	/** Whether the passes are timed (only while the figures are shown or written down). */
	public void setTimed(boolean timed) {
		this.timed = timed;
		if (timings != null)
			timings.setWanted(timed);
	}

	/** Whether anything is held on the device: false until the first frame that asks for the blur, and after {@link #release}. */
	public boolean made() {
		return velocityProgram != null;
	}

	/** Whether the hand was marked in the last frame's velocity picture, and whether that frame was blurred. */
	public boolean handMarked() {
		return handMarked;
	}

	public boolean gathered() {
		return gathered;
	}

	/** A tile's side, and how many tiles across and up, as last made (0 before). */
	public int tileSide() {
		return tileSide;
	}

	public int tilesAcross() {
		return tilesAcross;
	}

	public int tilesUp() {
		return tilesUp;
	}

	/** The GPU time of each part, smoothed, in milliseconds (while timed): the streaks, the hand, and the tiles, copy and gather together. */
	public double streaksGpuMillis() {
		return timings == null ? 0 : timings.gpuMillis(VELOCITY);
	}

	public double handGpuMillis() {
		return timings == null ? 0 : timings.gpuMillis(HAND);
	}

	public double gatherGpuMillis() {
		return timings == null ? 0 : timings.gpuMillis(GATHER);
	}

	/** Lets go of everything on the device, while the blur is off: afterwards this holds nothing until it is next asked for. */
	public void release() {
		closeVelocity();
		closeTiles();
		closeCopy();
		closeFloatCopy();
		forgetFloatShown();
		forgetShown();
		forgetDepth();
		velocityFrame = stillFrame = Long.MIN_VALUE;
		handMarked = gathered = false;
		if (timings != null)
			timings.close();
		timings = null;
		if (uniforms != null)
			uniforms.close();
		uniforms = null;
		if (exact != null)
			exact.close();
		exact = null;
		for (GpuProgram program : new GpuProgram[] {velocityProgram, handProgram, acrossProgram, downProgram, neighboursProgram, copyProgram, gatherProgram,
			gatherEveryProgram})
			if (program != null)
				program.close();
		velocityProgram = handProgram = acrossProgram = downProgram = neighboursProgram = copyProgram = gatherProgram = gatherEveryProgram = null;
	}

	private void closeVelocity() {
		if (velocity == null)
			return;
		velocityTarget.close();
		velocity.close();
		velocityTarget = null;
		velocity = null;
	}

	private void closeTiles() {
		if (across == null)
			return;
		neighboursTarget.close();
		neighbours.close();
		tilesTarget.close();
		tiles.close();
		acrossTarget.close();
		across.close();
		neighboursTarget = tilesTarget = acrossTarget = null;
		neighbours = tiles = across = null;
		tileSide = tilesAcross = tilesUp = acrossRows = 0;
	}

	private void closeCopy() {
		if (copy == null)
			return;
		copyTarget.close();
		copy.close();
		copyTarget = null;
		copy = null;
	}

	@Override
	public void close() {
		release();
	}
}
