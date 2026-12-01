package com.comedymonkey.aetheris.integration;

import com.comedymonkey.aetheris.core.Engine;
import com.comedymonkey.aetheris.core.EngineController;
import com.comedymonkey.aetheris.diag.WholeFrame;

import net.neoforged.bus.api.EventPriority;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.common.NeoForge;

/**
 * Where the game's frame reaches the whole frame's ledger (diag.WholeFrame) at points that are not the engine's own:
 * the game's stage events in the world pass, its client tick, its buffer swap and frame limiter (from the mixin).
 * <p>
 * The ledger runs only while the overlay is shown or a development report may be asked for. Until it first runs, the
 * listeners here are not registered at all, so a player who never opens the overlay has not one call more a frame; once
 * registered they stay, and while the ledger is not running each returns after reading one field.
 * <p>
 * The stage events are listened to twice, first of all listeners and last of all: what other mods do at a stage falls
 * between the two and is shown as theirs, and what the game does from one stage to the next as the game's. Should
 * another mod also listen first or last, which of the two runs first is the order they were registered in, and its work
 * at that stage is then shown as the game's.
 */
public final class FrameMarks {
	private static boolean registered;

	private FrameMarks() {}

	/**
	 * Whether anyone is looking: the overlay's full report is shown, or this is a development run that may write a
	 * report. Not for the overlay's summary alone, which is what a player leaves up to watch the frame rate: the ledger's
	 * timestamp queries (up to 384 a frame, each read back by its own calls) were in the number it showed, for one line of
	 * totals the summary now leaves out while it is not kept (review INT-6). The property {@code aetheris.wholeFrame} set
	 * to {@code off} (the dev remote's "prop aetheris.wholeFrame off") stops the ledger even so, for measuring what the
	 * ledger itself costs: the frame's time with it and without it.
	 */
	static boolean wanted() {
		if ("off".equals(System.getProperty("aetheris.wholeFrame")))
			return false;
		return DebugOverlay.mode() == 2 || DEV_REPORTS;
	}

	/**
	 * Whether this is a development run that may write a report: read once, as neither changes while the game runs (they
	 * were read in four places every frame: review TD3).
	 */
	static final boolean DEV_REPORTS = Boolean.getBoolean("aetheris.devScreenshots") || DevRemote.ENABLED;

	/** A frame starts (first thing in the frame's start event). */
	static void frameStart(EngineController controller) {
		boolean wanted = wanted();
		Engine engine = controller == null ? null : controller.engine();
		WholeFrame.frameStart(wanted, engine == null ? null : engine.device());
		if (wanted && !registered) {
			registered = true;
			NeoForge.EVENT_BUS.addListener(EventPriority.HIGHEST, RenderLevelStageEvent.class, FrameMarks::stageBegins);
			NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, RenderLevelStageEvent.class, FrameMarks::stageEnds);
			NeoForge.EVENT_BUS.addListener(EventPriority.HIGHEST, ClientTickEvent.Pre.class, event -> WholeFrame.enter(WholeFrame.GAME_TICK));
			NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, ClientTickEvent.Post.class, event -> WholeFrame.leave(WholeFrame.GAME_TICK));
		}
	}

	private static void stageBegins(RenderLevelStageEvent event) {
		if (!WholeFrame.on())
			return;
		WholeFrame.enter(event.getStage() == RenderLevelStageEvent.Stage.AFTER_LEVEL ? WholeFrame.MODS_AFTER_LEVEL : WholeFrame.MODS_AT_STAGES);
	}

	private static void stageEnds(RenderLevelStageEvent event) {
		if (!WholeFrame.on())
			return;
		RenderLevelStageEvent.Stage stage = event.getStage();
		WholeFrame.leave(stage == RenderLevelStageEvent.Stage.AFTER_LEVEL ? WholeFrame.MODS_AFTER_LEVEL : WholeFrame.MODS_AT_STAGES);
		int next = afterStage(stage);
		// (a stage another mod registered for a render type of its own is not on the game's course: the game goes on in
		// the part it was in)
		if (next >= 0)
			WholeFrame.flow(next);
	}

	/** The part of the game's course that follows a stage: what the game does from it to the next. -1 for a stage not on that course. */
	static int afterStage(RenderLevelStageEvent.Stage stage) {
		if (stage == RenderLevelStageEvent.Stage.AFTER_SKY)
			return WholeFrame.GAME_TERRAIN_SETUP;
		if (stage == RenderLevelStageEvent.Stage.AFTER_SOLID_BLOCKS || stage == RenderLevelStageEvent.Stage.AFTER_CUTOUT_MIPPED_BLOCKS_BLOCKS)
			return WholeFrame.GAME_CUTOUT;
		if (stage == RenderLevelStageEvent.Stage.AFTER_CUTOUT_BLOCKS)
			return WholeFrame.GAME_ENTITIES;
		if (stage == RenderLevelStageEvent.Stage.AFTER_ENTITIES)
			return WholeFrame.GAME_BLOCK_ENTITIES;
		if (stage == RenderLevelStageEvent.Stage.AFTER_BLOCK_ENTITIES)
			return WholeFrame.GAME_BEFORE_TRANSLUCENT;
		if (stage == RenderLevelStageEvent.Stage.AFTER_TRANSLUCENT_BLOCKS)
			return WholeFrame.GAME_TRIPWIRE;
		if (stage == RenderLevelStageEvent.Stage.AFTER_TRIPWIRE_BLOCKS)
			return WholeFrame.GAME_PARTICLES;
		if (stage == RenderLevelStageEvent.Stage.AFTER_PARTICLES)
			return WholeFrame.GAME_CLOUDS_WEATHER;
		if (stage == RenderLevelStageEvent.Stage.AFTER_WEATHER)
			return WholeFrame.GAME_WORLD_END;
		if (stage == RenderLevelStageEvent.Stage.AFTER_LEVEL)
			return WholeFrame.GAME_HAND;
		return -1;
	}

	/** From the mixin: RenderSystem.flipFrame begins (the window's events, the queued render calls, then the swap). */
	public static void flipBegins() {
		WholeFrame.flow(WholeFrame.GAME_EVENTS);
	}

	/**
	 * From the mixin, at the buffer swap, once it is known who presents: OpenGL's swap, which follows at once, is timed
	 * as a wait (the driver holds the CPU there for the GPU, and for vertical sync); with the picture presented through
	 * Vulkan, there is no swap.
	 */
	public static void swapDecided(boolean openGlSwaps) {
		if (openGlSwaps)
			WholeFrame.flow(WholeFrame.WAIT_GL_SWAP);
	}

	/** From the mixin: the buffer swap is over (or was left out); the time to the next frame's start is between frames. */
	public static void swapped() {
		WholeFrame.flow(WholeFrame.BETWEEN_FRAMES);
	}

	/** From the mixin: the game's frame limiter starts and stops waiting. */
	public static void limiterBegins() {
		WholeFrame.enter(WholeFrame.WAIT_LIMITER);
	}

	public static void limiterEnds() {
		WholeFrame.leave(WholeFrame.WAIT_LIMITER);
	}
}
