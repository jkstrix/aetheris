package com.comedymonkey.aetheris.diag;

import java.util.List;

import com.comedymonkey.aetheris.diag.FrameLedger.Kind;
import com.comedymonkey.aetheris.gfx.api.GfxDevice;
import com.comedymonkey.aetheris.gfx.api.GpuTimestamps;

/**
 * The frame ledger the game's frames are told in, and the parts they are told in (docs/phases/15-the-whole-frame-accounted-for.md).
 * <p>
 * There is a ledger only while someone is looking: the overlay is shown or a development report may be asked for. At
 * any other time every mark below is one read of a field that holds nothing, and nothing is timed, read back or kept;
 * the hooks that exist only to mark the game's stages are not even registered (integration.FrameMarks).
 * <p>
 * For the render thread only.
 */
public final class WholeFrame {
	private WholeFrame() {}

	/** The parts of the game's frames. */
	public static final FrameLedger.Parts PARTS = new FrameLedger.Parts();

	// ---- in the order a frame passes them. The game's course through the frame (flow):
	/** The engine's work at the frame's start (RenderFrameEvent.Pre), but what is separated inside it. */
	public static final int FRAME_START = PARTS.define("engine: frame start (and reading back this ledger's readings)", Kind.ENGINE);
	/** From there to the game's starting the world: camera, light texture, picking, other mods' frame start. */
	public static final int BEFORE_WORLD = PARTS.define("before the world (camera, light texture, picking, other mods' frame start)", Kind.UNSEPARATED);
	public static final int GAME_BEFORE_TERRAIN = PARTS.define("game: light updates, culling, clear, its own sky", Kind.GAME);
	public static final int GAME_TERRAIN_SETUP = PARTS.define("game: terrain setup, section compiling, its empty solid layer", Kind.GAME);
	public static final int GAME_CUTOUT = PARTS.define("game: its empty cutout layers", Kind.GAME);
	public static final int GAME_ENTITIES = PARTS.define("game: entities", Kind.GAME);
	public static final int GAME_BLOCK_ENTITIES = PARTS.define("game: block entities", Kind.GAME);
	public static final int GAME_BEFORE_TRANSLUCENT = PARTS.define("game: breaking, outline, debug, batches, solid particles", Kind.GAME);
	public static final int GAME_TRIPWIRE = PARTS.define("game: lines, tripwire", Kind.GAME);
	public static final int GAME_PARTICLES = PARTS.define("game: particles", Kind.GAME);
	public static final int GAME_CLOUDS_WEATHER = PARTS.define("game: clouds and weather", Kind.GAME);
	public static final int GAME_WORLD_END = PARTS.define("game: world border, debug", Kind.GAME);
	public static final int GAME_AFTER_LEVEL = PARTS.define("game: after the world pass", Kind.GAME);
	public static final int GAME_HAND = PARTS.define("game: the hand and the screen's overlays", Kind.GAME);
	public static final int GAME_AFTER_HAND = PARTS.define("game: entity outlines, post effects", Kind.GAME);
	public static final int GAME_INTERFACE = PARTS.define("game: the interface", Kind.GAME);
	/** From the end of the engine's frame end (RenderFrameEvent.Post) to the buffer swap: other mods' frame end, the blit to the window. */
	public static final int GAME_BLIT = PARTS.define("game: other mods' frame end, blit to the window", Kind.GAME);
	/** RenderSystem.flipFrame before its swap: the window's events and queued render calls. */
	public static final int GAME_EVENTS = PARTS.define("game: window events, queued render calls", Kind.GAME);
	/** From the buffer swap to the next frame's start: events, the frame limiter and the client tick are separated out of it. */
	public static final int BETWEEN_FRAMES = PARTS.define("between frames (events, sound, server tasks)", Kind.UNSEPARATED);
	public static final int GAME_TICK = PARTS.define("game: client tick", Kind.GAME);
	/** Every mod listening at one of the game's stage events in the world pass (RenderLevelStageEvent), but AFTER_LEVEL. */
	public static final int MODS_AT_STAGES = PARTS.define("other mods at the game's stage events", Kind.OTHER_MODS);
	/** Every mod listening at the AFTER_LEVEL stage event: Veil's lights, among others. */
	public static final int MODS_AFTER_LEVEL = PARTS.define("other mods at the end of the world (AFTER_LEVEL: Veil's lights and others)", Kind.OTHER_MODS);

	// ---- the engine's work, entered and left inside the game's course
	public static final int STREAMING = PARTS.define("engine: terrain streaming", Kind.ENGINE);
	public static final int RENDER_SIZE = PARTS.define("engine: render size and jitter", Kind.ENGINE);
	public static final int LEVEL_START = PARTS.define("engine: start of the world", Kind.ENGINE);
	public static final int VIEW = PARTS.define("engine: the frame's view and settings", Kind.ENGINE);
	public static final int SKY = PARTS.define("engine: sky, outside its stage", Kind.ENGINE);
	public static final int TEXTURE_LOOKS = PARTS.define("engine: texture colours for the rays", Kind.ENGINE);
	public static final int ENTITY_CAPTURE = PARTS.define("engine: entities into the ray scene", Kind.ENGINE);
	public static final int BLOCK_ENTITY_CAPTURE = PARTS.define("engine: block entities into the ray scene", Kind.ENGINE);
	/** The signs' text the engine draws in the game's place (integration.SignTexts): both its batches, each where it is drawn. */
	public static final int SIGN_TEXT = PARTS.define("engine: signs' text", Kind.ENGINE);
	public static final int CREATURE_LIGHTS = PARTS.define("engine: creatures' lights", Kind.ENGINE);
	public static final int WATERFALLS = PARTS.define("engine: waterfalls (landings found, foam's field told, spray)", Kind.ENGINE);
	public static final int VEIL_LIGHTS = PARTS.define("engine: Veil's lights", Kind.ENGINE);
	public static final int MOVING_STRUCTURES = PARTS.define("engine: moving structures (Sable, Create)", Kind.ENGINE);
	public static final int FLYWHEEL = PARTS.define("engine: Flywheel's frame", Kind.ENGINE);
	public static final int SOLID_PASS = PARTS.define("engine: solid pass, outside its stages", Kind.ENGINE);
	public static final int STRUCTURES_AND_GUEST = PARTS.define("engine: moving structures and Flywheel into the G-buffer", Kind.ENGINE);
	// inside the solid pass, its work outside the stages, piece by piece (2026-12-04, finding the hitches as chunks load)
	public static final int SUN_MAPS_BOOKS = PARTS.define("engine: the sun maps' bookkeeping", Kind.ENGINE);
	public static final int CHOOSING_LIGHTS = PARTS.define("engine: choosing the lights", Kind.ENGINE);
	public static final int FAR_LAMPS = PARTS.define("engine: far lamps told", Kind.ENGINE);
	public static final int FAR_LAMPS_GATHER = PARTS.define("engine: far lamps gathered", Kind.ENGINE);
	public static final int FAR_LAMPS_MARK = PARTS.define("engine: far lamps marked", Kind.ENGINE);
	public static final int FAR_LAMPS_UPLOAD = PARTS.define("engine: far lamps sent to the GPU", Kind.ENGINE);
	public static final int CULL_BUFFERS = PARTS.define("engine: culling's buffers and last frame's counts", Kind.ENGINE);
	public static final int LAMP_SHADOWS = PARTS.define("engine: lamps' shadow pictures", Kind.ENGINE);
	public static final int BENDING = PARTS.define("engine: finding what bends", Kind.ENGINE);
	// inside that, Flywheel's pass, piece by piece (compat.flywheel, terrain.ShapeCapture; docs/phases/15-flywheel-parts-out-of-sight.md)
	public static final int FLYWHEEL_WAIT = PARTS.define("Flywheel: waiting for its frame work at the G-buffer pass", Kind.WAIT);
	public static final int FLYWHEEL_CHOOSING = PARTS.define("Flywheel: choosing what is drawn and written down", Kind.ENGINE);
	public static final int FLYWHEEL_SEND = PARTS.define("Flywheel: parts' entries sent and tested against the depth pyramid", Kind.ENGINE);
	public static final int FLYWHEEL_FOREIGN = PARTS.define("Flywheel: graphics state saved, bound and put back round its drawing", Kind.ENGINE);
	public static final int FLYWHEEL_PREPARE = PARTS.define("Flywheel: its preparing (uniforms, instance buffers, meshes, light)", Kind.ENGINE);
	public static final int FLYWHEEL_DRAWS = PARTS.define("Flywheel: draws into the G-buffer", Kind.ENGINE);
	public static final int FLYWHEEL_CAPTURE_SEND = PARTS.define("Flywheel's parts for the tracer: copied for the CPU, fenced", Kind.ENGINE);
	public static final int FLYWHEEL_READ_BACK = PARTS.define("Flywheel's parts for the tracer: read back", Kind.ENGINE);
	public static final int FLYWHEEL_QUADS = PARTS.define("Flywheel's parts for the tracer: compared and made into quads", Kind.ENGINE);
	public static final int FLYWHEEL_TO_TRACER = PARTS.define("Flywheel's parts for the tracer: handed to the tracer", Kind.ENGINE);
	public static final int RAYS = PARTS.define("engine: rays, outside the tracer", Kind.ENGINE);
	public static final int BLENDED_PASS = PARTS.define("engine: blended pass, outside its stages", Kind.ENGINE);
	public static final int LATE_RAYS = PARTS.define("engine: late rays, outside the tracer", Kind.ENGINE);
	public static final int BLOOM = PARTS.define("engine: bloom", Kind.ENGINE);
	public static final int LEVEL_END = PARTS.define("engine: after the world (motion vectors)", Kind.ENGINE);
	public static final int BLUR_STREAKS = PARTS.define("engine: motion blur's streaks", Kind.ENGINE);
	public static final int GENERATION_DEPTH = PARTS.define("engine: frame generation, the world's depth", Kind.ENGINE);
	public static final int BEFORE_HAND = PARTS.define("engine: before the hand (picture kept, exposure)", Kind.ENGINE);
	public static final int HAND = PARTS.define("engine: the hand (relight, blur, frame generation)", Kind.ENGINE);
	public static final int WORLD_FINISHED = PARTS.define("engine: bringing the world up to size", Kind.ENGINE);
	public static final int DLSS = PARTS.define("engine: DLSS, outside its hand-overs", Kind.ENGINE);
	public static final int MOTION_BLUR = PARTS.define("engine: motion blur", Kind.ENGINE);
	public static final int PORTAL_CROSSING = PARTS.define("engine: the portal crossing", Kind.ENGINE);
	public static final int GENERATION_FRAME = PARTS.define("engine: frame generation, the frame", Kind.ENGINE);
	public static final int OVERLAY = PARTS.define("engine: Aetheris's overlay text", Kind.ENGINE);
	public static final int FRAME_END = PARTS.define("engine: frame end (development scripts)", Kind.ENGINE);
	public static final int PRESENTING = PARTS.define("engine: presenting through Vulkan, outside what is separated", Kind.ENGINE);

	// ---- inside the tracer (trace.TracedSun), on the CPU
	public static final int TRACER_FREEING = PARTS.define("tracer: letting go of what frames have finished with", Kind.ENGINE);
	public static final int TRACER_BUILDING = PARTS.define("tracer: recording structures' builds", Kind.ENGINE);
	public static final int TRACER_PLACING = PARTS.define("tracer: placing structures in the top level", Kind.ENGINE);
	public static final int TRACER_RECORDING = PARTS.define("tracer: recording the rays", Kind.ENGINE);
	public static final int TRACER_SUBMITTING = PARTS.define("tracer: submitting the rays", Kind.ENGINE);
	public static final int TRACER_LATE_RECORDING = PARTS.define("tracer: recording the late rays", Kind.ENGINE);
	public static final int TRACER_LATE_SUBMITTING = PARTS.define("tracer: submitting the late rays", Kind.ENGINE);

	// ---- hand-overs between OpenGL and Vulkan: on the CPU the calls; on the GPU, for the one that takes Vulkan's work
	// back, OpenGL waiting for it. Grouped with the Vulkan submission they hand over.
	public static final int HAND_RAYS_OUT = PARTS.define("frame rays: to Vulkan (OpenGL's signal)", Kind.HAND_OVER, "rays");
	public static final int HAND_RAYS_BACK = PARTS.define("frame rays: back to OpenGL (OpenGL's wait)", Kind.HAND_OVER, "rays");
	public static final int HAND_LATE_OUT = PARTS.define("late rays: to Vulkan", Kind.HAND_OVER, "late rays");
	public static final int HAND_LATE_BACK = PARTS.define("late rays: back to OpenGL", Kind.HAND_OVER, "late rays");
	public static final int HAND_DLSS_OUT = PARTS.define("DLSS: its input to Vulkan", Kind.HAND_OVER, "DLSS");
	public static final int HAND_DLSS_BACK = PARTS.define("DLSS: its output back to OpenGL", Kind.HAND_OVER, "DLSS");
	public static final int HAND_PRESENT_BACK = PARTS.define("presented frame: OpenGL waits for the last to be read", Kind.HAND_OVER, "presenting");
	public static final int HAND_PRESENT_COPY = PARTS.define("presented frame: copied into the shared image", Kind.HAND_OVER, "presenting");
	public static final int HAND_PRESENT_OUT = PARTS.define("presented frame: to Vulkan", Kind.HAND_OVER, "presenting");
	// OpenGL's queue held for Vulkan, for each wait of OpenGL's: a wait, shown with the hand-over it belongs to. On the
	// GPU only; found where the driver holds OpenGL's queue, the stretch round the flush before the wait (FrameLedger.attribute)
	public static final int HELD_RAYS = PARTS.define("frame rays: OpenGL held for Vulkan (a wait)", Kind.HAND_OVER, "rays");
	public static final int HELD_LATE = PARTS.define("late rays: OpenGL held for Vulkan (a wait)", Kind.HAND_OVER, "late rays");
	public static final int HELD_DLSS = PARTS.define("DLSS: OpenGL held for Vulkan (a wait)", Kind.HAND_OVER, "DLSS");
	public static final int HELD_PRESENT = PARTS.define("presented frame: OpenGL held for Vulkan (a wait)", Kind.HAND_OVER, "presenting");

	// ---- waits
	public static final int WAIT_TRACER_FRAME = PARTS.define("tracer: waiting for an earlier frame's rays", Kind.WAIT);
	public static final int WAIT_TRACER_LATE = PARTS.define("tracer: waiting for an earlier frame's late rays", Kind.WAIT);
	/** OpenGL's glFlush at every hand-over to Vulkan: sends OpenGL's queued work, and blocks while the driver's queue is full. */
	public static final int WAIT_FLUSH = PARTS.define("OpenGL's flush at a hand-over to Vulkan", Kind.WAIT);

	static {
		PARTS.flush(WAIT_FLUSH);
		PARTS.semaphoreWait(HAND_RAYS_BACK, HELD_RAYS);
		PARTS.semaphoreWait(HAND_LATE_BACK, HELD_LATE);
		PARTS.semaphoreWait(HAND_DLSS_BACK, HELD_DLSS);
		PARTS.semaphoreWait(HAND_PRESENT_BACK, HELD_PRESENT);
	}
	public static final int WAIT_PRESENT_SLOT = PARTS.define("presenting: waiting for a free frame slot", Kind.WAIT);
	public static final int WAIT_ACQUIRE = PARTS.define("presenting: waiting for a swapchain image", Kind.WAIT);
	public static final int PRESENT_SUBMIT = PARTS.define("presenting: recording and submitting the blit", Kind.ENGINE);
	public static final int WAIT_QUEUE_PRESENT = PARTS.define("presenting: vkQueuePresentKHR (vsync waits here)", Kind.WAIT);
	public static final int WAIT_GENERATION_SET = PARTS.define("frame generation: waiting for a free set", Kind.WAIT);
	public static final int WAIT_GENERATION_FENCE = PARTS.define("frame generation: waiting for a set's last work", Kind.WAIT);
	public static final int GENERATION_SUBMIT = PARTS.define("frame generation: submitting", Kind.ENGINE);
	public static final int WAIT_GL_SWAP = PARTS.define("OpenGL's buffer swap (the driver's wait for the GPU, vsync)", Kind.WAIT);
	public static final int WAIT_LIMITER = PARTS.define("the game's frame limiter", Kind.WAIT);

	// ---- Vulkan's own GPU work, by submission
	public static final int VK_RAYS_COMPACTION = PARTS.define("compaction", Kind.VULKAN, "rays");
	public static final int VK_RAYS_BUILDS = PARTS.define("structures built", Kind.VULKAN, "rays");
	public static final int VK_RAYS_SHAPES = PARTS.define("entities' and parts' structures", Kind.VULKAN, "rays");
	public static final int VK_RAYS_TOP = PARTS.define("top level", Kind.VULKAN, "rays");
	// (the frame's rays in three, batch 14's 14.0: the lamps' kept pictures made (trace.LampKeeping), the mirrored and bounced
	// rays where they are sent apart, and the sun's and lamps' rays; together they are what the report called "frame rays")
	public static final int VK_RAYS_LAMP_PICTURES = PARTS.define("frame rays: lamp pictures", Kind.VULKAN, "rays");
	public static final int VK_RAYS_MIRRORED = PARTS.define("frame rays: mirrored and bounced", Kind.VULKAN, "rays");
	public static final int VK_RAYS_TRACE = PARTS.define("frame rays: sun and lamps", Kind.VULKAN, "rays");
	public static final int VK_RAYS_MAPS = PARTS.define("sun maps", Kind.VULKAN, "rays");
	public static final int VK_LATE = PARTS.define("late rays", Kind.VULKAN, "late rays");
	public static final int VK_DLSS = PARTS.define("DLSS", Kind.VULKAN, "DLSS");
	public static final int VK_GENERATION = PARTS.define("frame generation", Kind.VULKAN, "frame generation");
	public static final int VK_PRESENT_BLIT = PARTS.define("presenting blit", Kind.VULKAN, "presenting");

	private static FrameLedger ledger;
	private static GfxDevice ledgerDevice;
	private static GpuTimestamps timestamps;

	/**
	 * A frame starts: the ledger is made when someone has begun looking and dropped when nobody is, and told the frame
	 * has started. Its GPU readings are taken on the engine's device while there is one; without it (vanilla rendering)
	 * only the CPU is timed.
	 *
	 * @param wanted whether the overlay is shown or a development report may be asked for
	 * @param device the engine's device, or null while the engine is off
	 */
	public static void frameStart(boolean wanted, GfxDevice device) {
		if (!wanted) {
			stop();
			return;
		}
		if (ledger == null) {
			ledger = new FrameLedger(PARTS, System::nanoTime, null);
			ledgerDevice = null;
		}
		if (device != ledgerDevice) {
			GpuTimestamps made = device == null ? null : device.createTimestamps("whole frame", FrameLedger.timestampsNeeded());
			ledger.useTimestamps(made);
			closeTimestamps();
			timestamps = made;
			ledgerDevice = device;
		}
		ledger.frameStart(FRAME_START);
	}

	/** Lets go of the ledger and its GPU readings: nobody is looking, or the engine's device is about to close. */
	public static void stop() {
		if (ledger == null)
			return;
		ledger.close();
		ledger = null;
		ledgerDevice = null;
		closeTimestamps();
	}

	/** The engine's device is closing: what was made on it goes first, and the ledger goes on timing the CPU alone. */
	public static void deviceClosing(GfxDevice device) {
		if (ledger == null || device != ledgerDevice)
			return;
		ledger.useTimestamps(null);
		closeTimestamps();
		ledgerDevice = null;
	}

	private static void closeTimestamps() {
		if (timestamps != null)
			timestamps.close();
		timestamps = null;
	}

	/** Whether frames are being told. */
	public static boolean on() {
		return ledger != null;
	}

	/** The number of the frame being told, for Vulkan's readings to be given back with; 0 when none is. */
	public static long frame() {
		FrameLedger told = ledger;
		return told == null ? 0 : told.frame();
	}

	public static void enter(int part) {
		FrameLedger told = ledger;
		if (told != null)
			told.enter(part);
	}

	public static void leave(int part) {
		FrameLedger told = ledger;
		if (told != null)
			told.leave(part);
	}

	public static void flow(int part) {
		FrameLedger told = ledger;
		if (told != null)
			told.flow(part);
	}

	/** Vulkan's GPU time for a part of the work submitted in frame {@code frame}; see {@link FrameLedger#vulkan}. */
	public static void vulkan(long frame, int part, long nanos) {
		FrameLedger told = ledger;
		if (told != null && frame > 0)
			told.vulkan(frame, part, nanos);
	}

	/** The frame's totals and each kind's, in one line, for the overlay's summary; null before any frame is counted. */
	public static String summary() {
		FrameLedger told = ledger;
		return told == null || told.frames() == 0 ? null : told.summary();
	}

	/** The frame's GPU time over the ledger's last {@link FrameLedger#WINDOW} frames, in milliseconds; NaN when none is known. */
	public static double gpuTotalMillis() {
		FrameLedger told = ledger;
		return told == null || told.gpuFrames() == 0 ? Double.NaN : told.gpuTotalMillis();
	}

	/** The ledger's report; one line saying it is not running when nobody is looking. */
	public static List<String> lines() {
		FrameLedger told = ledger;
		return told == null ? List.of("whole frame: not being told (shown with the overlay, and in development runs)") : told.lines();
	}
}
