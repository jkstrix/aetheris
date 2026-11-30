package com.comedymonkey.aetheris.crossing;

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
 * The Portal Crossing's one pass (docs/phases/16-the-portal-crossing.md): once the world, the hand and everything after
 * them are drawn and brought up to the window's size, and before frame generation is given the frame and before the
 * interface, the window's colour is copied and drawn back over itself by shaders/crossing/crossing.frag: the tear closing
 * in, the world seen through it falling inward, the lightning and the flashes. Three draws: the copy; the tear, once for
 * each of the portal's pixels on the screen, into a small picture of its own (the tear is blocky, and working it out for
 * every pixel of a 4K window cost some 0.6 ms of a fast card where this costs next to nothing); and the crossing at the
 * window's size, which reads both.
 * <p>
 * Nothing exists until the first frame that draws it. When the crossing is over ({@link #idle}) the copy of the window's
 * colour, the one large thing held, is let go of at once; {@link #release} lets go of everything, the programs too, and
 * is called when the setting, the look or the engine is off, and after a while with no crossing.
 */
public final class CrossingPass implements AutoCloseable {
	/** The size of shaders/crossing/crossing.frag's uniform block: six vec4 and two arrays of MOST_BOLTS vec4. */
	public static final int UNIFORM_BYTES = 6 * 16 + 2 * CrossingTimeline.MOST_BOLTS * 16;
	/** Where in the block each part is written (std140: each a vec4). */
	static final int TIME_AT = 0, CROSSING_AT = 16, MOTION_AT = 32, BEAT_AT = 48, FLASH_AT = 64, COUNT_AT = 80, BOLT_WHERE_AT = 96,
		BOLT_LOOK_AT = BOLT_WHERE_AT + CrossingTimeline.MOST_BOLTS * 16;
	/**
	 * How many of the portal's pixels up the screen the tear's own picture holds: shaders/crossing/crossing.frag's
	 * SCREEN_BLOCKS_HIGH may be up to a tenth of this (sixteen pixels to a block). Across, as many as the window's shape
	 * asks; both even, so that the middle of the screen is at the picture's middle.
	 */
	public static final int TEAR_CELLS_UP = 160;

	/**
	 * What a frame's pass is given.
	 *
	 * @param colourHandle the main target's own colour, at the window's size, as a texture identifier in the graphics API
	 * @param strength     how far the crossing has gone, 0 to 1 (nothing is drawn at 0)
	 * @param arriving     whether the tear is burning away (arriving) rather than closing (going in)
	 * @param flashes      whether lightning and flashes may be shown: false with the game's Hide Lightning Flashes on
	 * @param distortion   the game's Distortion Effects, 0 to 1: scales the breathing and drifting of the tear (the turning
	 *                     and the rush are scaled in the timeline)
	 * @param pull         how far the world falls inward and is twisted, as a multiple of the design's: the Distortion
	 *                     Effects times the owner's multiplier
	 * @param timeline     what happens over time: angles, the heartbeat, the bolts, the flash
	 * @param frame        the engine's frame number
	 */
	public record Frame(long colourHandle, int width, int height, float strength, boolean arriving, boolean flashes, float distortion, float pull,
		CrossingTimeline timeline, long frame) {}

	private final GfxDevice device;
	private final GlslPreprocessor.SourceLoader shaders;
	private final ByteBuffer uniformBytes = ByteBuffer.allocateDirect(UNIFORM_BYTES).order(ByteOrder.nativeOrder());
	/** Made at the first frame that draws the crossing, let go of by {@link #release}. */
	private GpuProgram copyProgram, tearProgram, crossingProgram;
	private GpuSampler exact, smooth;
	private GpuBuffer uniforms;
	private StageTimings timings;
	private boolean timed = true;
	/** The copy of the window's colour the crossing reads, and the window's colour it writes into, imported by its identifier. */
	private GpuTexture copy, shown;
	private GpuFramebuffer copyTarget, shownTarget;
	/** The tear, one texel for each of the portal's pixels on the screen. */
	private GpuTexture tear;
	private GpuFramebuffer tearTarget;
	private long shownHandle = -1;
	private long drawnFrame = Long.MIN_VALUE;

	/** Makes nothing on the device: that waits for the first frame that draws the crossing. */
	public CrossingPass(GfxDevice device, GlslPreprocessor.SourceLoader shaders) {
		this.device = device;
		this.shaders = shaders;
	}

	/**
	 * The crossing over the window's colour. Nothing is done, made or read at a strength of 0.
	 *
	 * @return whether it was drawn
	 */
	public boolean draw(Frame frame) {
		if (!(frame.strength() > 0) || frame.width() <= 0 || frame.height() <= 0)
			return false;
		make();
		ensureCopy(frame.width(), frame.height());
		ensureTear(tearCellsAcross(frame.width(), frame.height()));
		importShown(frame.colourHandle());
		writeUniforms(frame);
		GfxDevice.StateScope scope = device.preserveState();
		try {
			device.writeBuffer(uniforms, 0, uniformBytes);
			timings.begin(0);
			device.pushDebugGroup("portal crossing");
			device.drawFullscreen(copyProgram, copyTarget, List.of(new TextureBinding(0, shown, exact)), null);
			device.drawFullscreen(tearProgram, tearTarget, List.of(), uniforms);
			device.drawFullscreen(crossingProgram, shownTarget, List.of(new TextureBinding(0, copy, smooth), new TextureBinding(1, tear, exact)), uniforms);
			device.popDebugGroup();
			timings.end(0);
		} finally {
			scope.close();
		}
		drawnFrame = frame.frame();
		return true;
	}

	/** The block shaders/crossing/crossing.frag reads; the layout is described there member by member. */
	void writeUniforms(Frame frame) {
		CrossingTimeline timeline = frame.timeline();
		ByteBuffer b = uniformBytes;
		for (int i = 0; i < UNIFORM_BYTES; i += 4)
			b.putFloat(i, 0);
		b.putFloat(TIME_AT, timeline.riftSeconds());
		b.putFloat(CROSSING_AT, Math.min(1, frame.strength())).putFloat(CROSSING_AT + 4, frame.arriving() ? 1 : 0)
			.putFloat(CROSSING_AT + 8, (float) frame.width() / frame.height()).putFloat(CROSSING_AT + 12, frame.flashes() ? 1 : 0);
		b.putFloat(MOTION_AT, timeline.turn()).putFloat(MOTION_AT + 4, timeline.rush()).putFloat(MOTION_AT + 8, frame.pull())
			.putFloat(MOTION_AT + 12, Math.max(0, Math.min(1, frame.distortion())));
		b.putFloat(BEAT_AT, timeline.beatPhase()).putFloat(BEAT_AT + 4, timeline.beatRate()).putFloat(BEAT_AT + 12, frame.height());
		b.putFloat(FLASH_AT, timeline.flashColour()).putFloat(FLASH_AT + 4, frame.flashes() ? timeline.flashAmount() : 0).putFloat(FLASH_AT + 8, timeline.flashAngle())
			.putFloat(FLASH_AT + 12, timeline.flashReach());
		List<CrossingTimeline.Bolt> bolts = frame.flashes() ? timeline.bolts() : List.of();
		int count = Math.min(bolts.size(), CrossingTimeline.MOST_BOLTS);
		b.putFloat(COUNT_AT, count).putFloat(COUNT_AT + 4, tearCellsAcross(frame.width(), frame.height())).putFloat(COUNT_AT + 8, TEAR_CELLS_UP);
		for (int i = 0; i < count; i++) {
			CrossingTimeline.Bolt bolt = bolts.get(i);
			int where = BOLT_WHERE_AT + i * 16, look = BOLT_LOOK_AT + i * 16;
			b.putFloat(where, bolt.from()).putFloat(where + 4, bolt.to()).putFloat(where + 8, bolt.reach()).putFloat(where + 12, bolt.kind());
			b.putFloat(look, bolt.colour()).putFloat(look + 4, bolt.brightness()).putFloat(look + 8, bolt.seed()).putFloat(look + 12, bolt.age());
		}
	}

	/** The numbers as last written, for the tests. */
	ByteBuffer uniformBytes() {
		return uniformBytes.duplicate().order(ByteOrder.nativeOrder());
	}

	private void make() {
		if (crossingProgram != null)
			return;
		try {
			copyProgram = program("crossing/copy", "util/copy.frag", Map.of());
			tearProgram = program("crossing/the tear", "crossing/crossing.frag", Map.of("TEAR", ""));
			crossingProgram = program("crossing/the crossing", "crossing/crossing.frag", Map.of());
			exact = device.createSampler(new SamplerDesc("crossing/exact", false, SamplerDesc.Mips.NONE));
			// (the world seen through the opening is read between pixels as it falls inward)
			smooth = device.createSampler(new SamplerDesc("crossing/smooth", true, SamplerDesc.Mips.NONE));
			uniforms = device.createBuffer(new BufferDesc("crossing/frame uniforms", UNIFORM_BYTES, BufferUsage.DYNAMIC, MemoryCategory.FRAME));
			timings = new StageTimings(device, "portal crossing");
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

	/** How many of the portal's pixels across the tear's picture holds for a window of this shape: enough, and even. */
	public static int tearCellsAcross(int width, int height) {
		return 2 * (int) Math.ceil(TEAR_CELLS_UP / 2.0 * width / Math.max(1, height));
	}

	private void ensureTear(int across) {
		if (tear != null && tear.width() == across)
			return;
		closeTear();
		tear = device.createTexture(TextureDesc.of("crossing/the tear", across, TEAR_CELLS_UP, TextureFormat.RGBA16F, MemoryCategory.FRAME));
		tearTarget = device.createFramebuffer(new FramebufferDesc("crossing/the tear", List.of(tear), null));
	}

	private void closeTear() {
		if (tear == null)
			return;
		tearTarget.close();
		tear.close();
		tearTarget = null;
		tear = null;
	}

	private void ensureCopy(int width, int height) {
		if (copy != null && copy.width() == width && copy.height() == height)
			return;
		closeCopy();
		copy = device.createTexture(TextureDesc.of("crossing/the window's colour, copied", width, height, TextureFormat.RGBA8, MemoryCategory.FRAME));
		copyTarget = device.createFramebuffer(new FramebufferDesc("crossing/the window's colour, copied", List.of(copy), null));
	}

	/** The window's colour, imported again only when its identifier changes, with a framebuffer to draw into it. */
	private void importShown(long handle) {
		if (handle == shownHandle)
			return;
		forgetShown();
		shown = device.importTexture("crossing/the window's colour", handle);
		shownTarget = device.createFramebuffer(new FramebufferDesc("crossing/the window's colour", List.of(shown), null));
		shownHandle = handle;
	}

	/** The game has remade its targets' textures: identifiers may name new textures, so nothing imported is trusted afterwards. */
	public void targetsRemade() {
		forgetShown();
	}

	private void forgetShown() {
		if (shownTarget != null)
			shownTarget.close();
		if (shown != null)
			shown.close();
		shownTarget = null;
		shown = null;
		shownHandle = -1;
	}

	private void closeCopy() {
		if (copy == null)
			return;
		copyTarget.close();
		copy.close();
		copyTarget = null;
		copy = null;
	}

	/** No crossing this frame: the window-sized copy, the tear's picture and what was imported are let go of at once; the programs are kept. */
	public void idle() {
		closeCopy();
		closeTear();
		forgetShown();
	}

	/** A frame starts: the stage's times that have come back are taken in. */
	public void frameStarted() {
		if (timings != null)
			timings.endFrame();
	}

	/** Whether the pass is timed (only while the figures are shown or written down). */
	public void setTimed(boolean timed) {
		this.timed = timed;
		if (timings != null)
			timings.setWanted(timed);
	}

	/** Whether anything is held on the device: false until the first frame that draws the crossing, and after {@link #release}. */
	public boolean made() {
		return crossingProgram != null;
	}

	/** Whether the copy of the window's colour is held (it is, only while a crossing is drawn). */
	public boolean holdsCopy() {
		return copy != null;
	}

	/** Whether the crossing was drawn in this frame. */
	public boolean drawnIn(long frame) {
		return drawnFrame == frame;
	}

	/** The pass's GPU time, smoothed, in milliseconds (while timed). */
	public double gpuMillis() {
		return timings == null ? 0 : timings.gpuMillis(0);
	}

	/** Lets go of everything on the device: afterwards this holds nothing until it next draws. */
	public void release() {
		idle();
		drawnFrame = Long.MIN_VALUE;
		if (timings != null)
			timings.close();
		timings = null;
		if (uniforms != null)
			uniforms.close();
		uniforms = null;
		if (exact != null)
			exact.close();
		if (smooth != null)
			smooth.close();
		exact = smooth = null;
		for (GpuProgram program : new GpuProgram[] {copyProgram, tearProgram, crossingProgram})
			if (program != null)
				program.close();
		copyProgram = tearProgram = crossingProgram = null;
	}

	@Override
	public void close() {
		release();
	}
}
