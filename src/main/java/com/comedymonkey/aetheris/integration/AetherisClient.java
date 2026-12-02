package com.comedymonkey.aetheris.integration;

import org.joml.Matrix4f;
import org.lwjgl.glfw.GLFW;

import com.comedymonkey.aetheris.core.ActivationBlocker;
import com.comedymonkey.aetheris.core.Engine;
import com.comedymonkey.aetheris.core.EngineController;
import com.comedymonkey.aetheris.diag.FrameSegments;
import com.comedymonkey.aetheris.diag.WholeFrame;
import com.comedymonkey.aetheris.integration.material.McPbrAtlases;
import com.comedymonkey.aetheris.scene.SectionKey;
import com.comedymonkey.aetheris.terrain.TerrainRenderer;
import com.comedymonkey.aetheris.terrain.TerrainStreamer;
import com.mojang.blaze3d.shaders.FogShape;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.InputConstants;

import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.phys.Vec3;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.neoforged.neoforge.event.level.ChunkEvent;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterGuiLayersEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.client.settings.KeyConflictContext;
import net.neoforged.neoforge.common.NeoForge;

/**
 * Where the game's events and the mod's mixins reach the engine. Everything here runs on the render thread, and does
 * nothing beyond asking the {@link EngineController}, which does nothing while the engine is off.
 */
public final class AetherisClient {
	/** -Daetheris.devScreenshots and -Daetheris.devTraced, read once: neither changes while the game runs (review TD3). */
	private static final boolean DEV_SCREENSHOTS = Boolean.getBoolean("aetheris.devScreenshots"), DEV_TRACED = Boolean.getBoolean("aetheris.devTraced");

	public static final String MOD_ID = "aetheris";

	private static final KeyMapping TOGGLE_ENGINE = new KeyMapping("key.aetheris.toggle_engine", KeyConflictContext.IN_GAME,
		InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_F10, "key.categories.aetheris");
	private static final KeyMapping NEXT_LAYER = new KeyMapping("key.aetheris.next_layer", KeyConflictContext.IN_GAME,
		InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_F8, "key.categories.aetheris");
	private static final KeyMapping TOGGLE_LIGHTING = new KeyMapping("key.aetheris.toggle_lighting", KeyConflictContext.IN_GAME,
		InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_F7, "key.categories.aetheris");
	private static final KeyMapping TOGGLE_OVERLAY = new KeyMapping("key.aetheris.toggle_overlay", KeyConflictContext.IN_GAME,
		InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_F9, "key.categories.aetheris");

	private static EngineController controller;
	/**
	 * Whether Veil is installed. Its lights are then given to the engine each frame, and kept from being drawn twice
	 * (compat.veil.VeilLights, a class that names Veil's and so is reached only behind this).
	 */
	private static final boolean VEIL = net.neoforged.fml.ModList.get() != null && net.neoforged.fml.ModList.get().isLoaded("veil");
	/** How far the eye has closed against glare, eased from frame to frame (TerrainRenderer.setGlareAdapt). */
	private static float glareAdapt = 1;
	/** Where each frame's time goes, measured whoever is rendering. */
	private static final FrameSegments SEGMENTS = new FrameSegments();

	public static FrameSegments segments() {
		return SEGMENTS;
	}

	private AetherisClient() {}

	/** Called once, as the mod is constructed. */
	public static void install(IEventBus modBus) {
		controller = new EngineController(new McHost(), AetherisConfig::settings);
		// the versions of the mods whose insides the engine reads, said once, with a warning for any not tested (review TD19)
		TestedVersions.logInstalled();
		// the engine's own Flywheel backend, registered with Flywheel's own as mods are constructed (only with Flywheel there)
		FlywheelFeed.register();
		modBus.addListener((RegisterKeyMappingsEvent event) -> {
			event.register(TOGGLE_ENGINE);
			event.register(TOGGLE_OVERLAY);
			event.register(NEXT_LAYER);
			event.register(TOGGLE_LIGHTING);
		});
		modBus.addListener(McPbrAtlases::onStitched);
		modBus.addListener(DrownedGlow::onAddLayers);
		modBus.addListener(GlowSquidGlow::onAddLayers);
		// (the textures creatures and block entities are drawn with, whose colours the ray tracer is told: another resource
		// pack may make every one of them another)
		modBus.addListener((net.neoforged.neoforge.client.event.RegisterClientReloadListenersEvent event) -> event
			.registerReloadListener((net.minecraft.server.packs.resources.ResourceManagerReloadListener) resources -> TextureLooks.forget()));
		// Far terrain, the client's end. The link is the renderer's one source of tiles whatever kind of world this is:
		// in singleplayer it reads the store of the client's own server; on a server with the mod it asks that server and
		// keeps what arrives; on a server without it, it keeps what this client captures from the chunks it is sent.
		farLink = com.comedymonkey.aetheris.integration.far.net.client.FarClientNet.install();
		// (when the world, the dimension or the kind of world changes, every tile the renderer holds is of the wrong place)
		farLink.onSwitched(() -> farSwitches++);
		// The client captures chunks itself only where no server does it for it. (It is installed even so: it also keeps
		// the texture colours that the client's own server gives its tiles.)
		com.comedymonkey.aetheris.integration.far.capture.client.ClientFarCapture.install(
			level -> farLink.mode() == com.comedymonkey.aetheris.integration.far.net.FarClientLink.Mode.LOCAL ? farLink.sink() : null);
		com.comedymonkey.aetheris.integration.far.FarWiring.materials(com.comedymonkey.aetheris.integration.far.capture.client.ClientFarCapture::materials);
		modBus.addListener((RegisterGuiLayersEvent event) ->
			event.registerAboveAll(ResourceLocation.fromNamespaceAndPath(MOD_ID, "overlay"), new DebugOverlay(controller)));
		NeoForge.EVENT_BUS.addListener((RenderFrameEvent.Pre event) -> {
			SEGMENTS.mark(FrameSegments.FRAME_START, System.nanoTime());
			// (the whole frame's ledger, while anyone is looking: the last frame ends here and this one starts)
			FrameMarks.frameStart(controller);
			// (the dev tools, in a dev run: DevHooks)
			DevHooks.HOOKS.frameStart();
			TerrainStreamer terrain = terrain();
			if (terrain != null) {
				Vec3 camera = Minecraft.getInstance().gameRenderer.getMainCamera().getPosition();
				terrain.setCamera(camera.x, camera.y, camera.z);
			}
			controller.frameStart(System.nanoTime());
			// (automatic exposure reads the measurement due this frame and sets its exposure; nothing while it is off)
			AutoExposure.frameStarted(Minecraft.getInstance());
			// (frame generation forgets what it was given for the last frame; nothing runs while it is off)
			FrameGenerating.frameStarted();
			fancyNotFabulous();
			stencilForVeil();
			WholeFrame.flow(WholeFrame.BEFORE_WORLD);
		});
		NeoForge.EVENT_BUS.addListener((RenderFrameEvent.Post event) -> {
			SEGMENTS.mark(FrameSegments.FRAME_END, System.nanoTime());
			WholeFrame.flow(WholeFrame.FRAME_END);
			withVeil(() -> com.comedymonkey.aetheris.compat.veil.VeilLights.close());
			// (should the frame have been cut short between the world and the hand, the main target is never left lent)
			RenderSize.end(Minecraft.getInstance());
			controller.frameEnd();
			DevHooks.HOOKS.afterFrame(controller);
			WholeFrame.flow(WholeFrame.GAME_BLIT);
		});
		NeoForge.EVENT_BUS.addListener(AetherisClient::keys);
		NeoForge.EVENT_BUS.addListener(AetherisClient::fogColour);
		NeoForge.EVENT_BUS.addListener(AetherisClient::fogDistance);
		NeoForge.EVENT_BUS.addListener(AetherisVideoScreen::onOpening);
		NeoForge.EVENT_BUS.addListener(AetherisClient::chunkLoaded);
		NeoForge.EVENT_BUS.addListener(AetherisClient::chunkUnloaded);
	}

	/**
	 * The alpha, of 255, that what is drawn at full brightness carries in the frame (mixin.LightTextureMixin puts it in
	 * the game's light texture; foreign/light.frag looks for it). The game's own shaders read that texel whole and
	 * write 239; Flywheel reads the light texture between texels, a quarter of this one and the rest its neighbours',
	 * and writes 251. The shader takes anything from 237 to 252 as the mark.
	 */
	public static final int FULL_BRIGHT_MARK = 239;

	/** The engine's controller; null only before the mod is constructed. */
	public static EngineController controller() {
		return controller;
	}

	/** The sub-pixel jitter's sequence (stage U1 of docs/architecture/13-upscaling-and-frame-generation.md). */
	private static final com.comedymonkey.aetheris.upscale.Jitter JITTER = new com.comedymonkey.aetheris.upscale.Jitter();
	/**
	 * The world's projection as it was left after this frame's shift, and the shift, in clip space for each unit of w;
	 * the shift is 0 in a frame that was not shifted. A projection handed to the engine is known to carry the shift by
	 * being equal to this one: another mod that draws the world again from a view of its own (Veil's perspective
	 * renderer) hands the engine a projection that was never shifted.
	 */
	private static final Matrix4f jitteredProjection = new Matrix4f();
	private static boolean jitteredThisFrame;
	private static float jitterClipX, jitterClipY;

	/**
	 * From the mixin, just before the game makes the world's projection the frame's. First, while the engine draws, the
	 * world is set to be drawn at its render size this frame (stage U3, {@link RenderSize}: at a render scale of 100 that
	 * does nothing). Then the projection is shifted by this frame's jitter while jitter is wanted, and otherwise left
	 * exactly as it is. The shift is a translation in clip space put in front of the whole projection, so it moves every
	 * point on the screen by the same fraction of a pixel of the render size whatever its depth, and leaves depth, the far
	 * and near planes and the view bobbing the game has folded in as they were.
	 */
	public static void worldProjection(Matrix4f projection) {
		WholeFrame.enter(WholeFrame.RENDER_SIZE);
		try {
			sizeAndJitter(projection);
		} finally {
			WholeFrame.leave(WholeFrame.RENDER_SIZE);
		}
	}

	private static void sizeAndJitter(Matrix4f projection) {
		jitteredThisFrame = false;
		jitterClipX = jitterClipY = 0;
		Minecraft mc = Minecraft.getInstance();
		boolean drawing = controller != null && controller.drawsTerrain() && mc.level != null;
		if (drawing) {
			try {
				RenderSize.begin(mc, AetherisConfig.RENDER_SCALE.get());
			} catch (RuntimeException | Error e) {
				RenderSize.stop(mc);
				controller.fail("setting the world's render size", e);
				drawing = false;
			}
		} else if (RenderSize.scaled()) {
			RenderSize.stop(mc);
		}
		if (!drawing || !jitterWanted()) {
			JITTER.reset();
			return;
		}
		JITTER.advance(RenderSize.outputWidth(), RenderSize.renderWidth());
		jitterClipX = JITTER.clipX(RenderSize.renderWidth());
		jitterClipY = JITTER.clipY(RenderSize.renderHeight());
		projection.translateLocal(jitterClipX, jitterClipY, 0);
		jitteredProjection.set(projection);
		jitteredThisFrame = true;
	}

	/** Whether the world is to be drawn with jitter: asked for, or wanted by the temporal upscaler, which is built on it. */
	private static boolean jitterWanted() {
		return AetherisConfig.JITTER.get() || AetherisConfig.TEMPORAL_UPSCALER.get() || AetherisConfig.DLSS.get();
	}

	/** DLSS while it is in use (stage N2); null before it is first wanted, after it is switched off, and when it cannot be used. */
	private static DlssUpscaling dlss;
	/** Why DLSS is not in use though asked for, in a player's words; null when it is in use or not asked for. Kept until the setting is switched off. */
	private static String dlssRefused;
	/** The engine DLSS was started for: a new engine has a new device, and what was made on the old one went with it. */
	private static Engine dlssEngine;

	/**
	 * Whether this frame is to be brought up by DLSS: it is asked for and is, or can be, started. Starting it happens here
	 * the first time, and takes seconds while NVIDIA's library loads; a failure is remembered, logged once, and the engine's
	 * own temporal upscaler does the work instead until the setting is switched off and on.
	 */
	private static boolean dlssWanted(Engine engine) {
		if (!AetherisConfig.DLSS.get()) {
			if (dlss != null && dlssEngine == engine)
				engine.upscaler().attach(null);
			dlss = null;
			dlssRefused = null;
			return false;
		}
		if (dlss != null && dlssEngine == engine)
			return true;
		if (dlssRefused != null && dlssEngine == engine)
			return false;
		dlss = null;
		dlssEngine = engine;
		Minecraft mc = Minecraft.getInstance();
		try {
			String version = net.neoforged.fml.ModList.get().getModContainerById(MOD_ID).map(mod -> mod.getModInfo().getVersion().toString()).orElse("unknown");
			DlssUpscaling started = DlssUpscaling.open(controller.engine().device(), mc.gameDirectory.toPath(), version);
			engine.upscaler().attach(started);
			dlss = started;
			dlssRefused = null;
			return true;
		} catch (com.comedymonkey.aetheris.gfx.vk.Dlss.Unavailable | LinkageError | RuntimeException e) {
			dlssRefused = e.getMessage();
			LOGGER.warn("DLSS is not in use: {}. Aetheris's own upscaler is used instead", dlssRefused);
			return false;
		}
	}

	/** One frame by DLSS; false, with DLSS given up for this engine, when it fails. */
	private static boolean dlssFrame(Engine engine, com.comedymonkey.aetheris.upscale.Upscaler.Frame frame) {
		try {
			dlss.frame(engine.upscaler(), frame);
			return true;
		} catch (RuntimeException | Error e) {
			dlssRefused = "it failed while running: " + e;
			LOGGER.warn("DLSS is not in use: {}. Aetheris's own upscaler is used instead", dlssRefused, e);
			try {
				engine.upscaler().attach(null);
			} catch (RuntimeException closing) {
				LOGGER.warn("DLSS could not be closed cleanly", closing);
			}
			dlss = null;
			return false;
		}
	}

	/** Why DLSS is not in use though asked for, for the settings screen and the report; null when there is nothing to say. */
	public static String dlssRefused() {
		return AetherisConfig.DLSS.get() ? dlssRefused : null;
	}

	/** Where the camera was, and in which world, at the last frame the temporal upscaler ran: to know a teleport by. */
	private static double upscaledX = Double.NaN, upscaledY, upscaledZ;
	private static ClientLevel upscaledLevel;
	/** How far the camera may move in one frame before the temporal upscaler's history is taken to show another place. */
	private static final double TELEPORT_BLOCKS = 8;
	/** How this frame's world was brought up to the window's size, for the dev report. */
	private static String upscaledHow = "none";

	/**
	 * From the mixin: the world is drawn, the hand and the entity outlines too, and the interface is next. The main target is
	 * given back its own textures if it had lent itself the render-size ones, and the world is brought up to the
	 * window's size into the main target's own colour: by the temporal upscaler while it is on (stage U4; at a render
	 * scale of 100 that is temporal anti-aliasing), otherwise, when the world was drawn smaller, by a smooth stretch.
	 * The temporal upscaler stands aside while a debug layer is shown, and in a frame without motion vectors.
	 */
	public static void worldFinished() {
		WholeFrame.enter(WholeFrame.WORLD_FINISHED);
		try {
			bringUpToSize();
		} finally {
			WholeFrame.leave(WholeFrame.WORLD_FINISHED);
			WholeFrame.flow(WholeFrame.GAME_INTERFACE);
		}
	}

	private static void bringUpToSize() {
		Minecraft mc = Minecraft.getInstance();
		boolean lent = RenderSize.lent();
		RenderTarget main = mc.getMainRenderTarget();
		long source = lent ? RenderSize.renderColour() : main.getColorTextureId();
		long depth = lent ? RenderSize.renderDepth() : main.getDepthTextureId();
		RenderSize.end(mc);
		upscaledHow = "none";
		Engine engine = controller == null ? null : controller.engine();
		if (engine == null || mc.level == null || !controller.drawsTerrain()) {
			// (the portal crossing forgets its player and lets go of what it held)
			PortalCrossing.standAside(engine);
			return;
		}
		TerrainRenderer renderer = engine.terrainRenderer();
		boolean steady = renderer.debugLayer() == TerrainRenderer.DebugLayer.NONE && renderer.motionVectors() != null;
		boolean byDlss = steady && dlssWanted(engine);
		boolean temporal = steady && (byDlss || AetherisConfig.TEMPORAL_UPSCALER.get());
		try {
			if (temporal) {
				Vec3 camera = mc.gameRenderer.getMainCamera().getPosition();
				boolean reset = mc.level != upscaledLevel || Double.isNaN(upscaledX)
					|| Math.abs(camera.x - upscaledX) + Math.abs(camera.y - upscaledY) + Math.abs(camera.z - upscaledZ) > TELEPORT_BLOCKS;
				upscaledX = camera.x;
				upscaledY = camera.y;
				upscaledZ = camera.z;
				upscaledLevel = mc.level;
				com.comedymonkey.aetheris.upscale.Upscaler.Frame frame = new com.comedymonkey.aetheris.upscale.Upscaler.Frame(source, depth, RenderSize.renderWidth(),
					RenderSize.renderHeight(), main.getColorTextureId(), main.width, main.height, renderer.motionVectors(), jitteredThisFrame ? JITTER.pixelX() : 0,
					jitteredThisFrame ? JITTER.pixelY() : 0, engine.frames(), reset);
				boolean dlssRan = false;
				if (byDlss) {
					WholeFrame.enter(WholeFrame.DLSS);
					dlssRan = dlssFrame(engine, frame);
					WholeFrame.leave(WholeFrame.DLSS);
				}
				if (dlssRan) {
					upscaledHow = dlss.describe();
				} else {
					engine.upscaler().temporal(frame);
					upscaledHow = engine.upscaler().historyRead() ? "temporal" : "temporal (history started again)";
				}
			} else {
				if (!AetherisConfig.TEMPORAL_UPSCALER.get() && !AetherisConfig.DLSS.get())
					engine.upscaler().releaseHistory();
				if (lent && engine.upscaler().stretch(source, RenderSize.renderWidth(), RenderSize.renderHeight(), main.getColorTextureId(), main.width, main.height))
					upscaledHow = "stretched";
			}
		} catch (RuntimeException | Error e) {
			controller.fail("bringing the world up to the window's size", e);
		}
		// motion blur, at the window's size, after the upscaler and before frame generation is given the frame (only while
		// it is on; it puts back what it touches)
		WholeFrame.enter(WholeFrame.MOTION_BLUR);
		try {
			MotionBlurring.worldFinished(engine, main.getColorTextureId(), main.width, main.height);
		} catch (RuntimeException | Error e) {
			controller.fail("drawing motion blur", e);
		}
		WholeFrame.leave(WholeFrame.MOTION_BLUR);
		// the portal crossing, over the world and the hand, after motion blur (the tear is not smeared by the camera's
		// motion) and before frame generation is given the frame (docs/phases/16-the-portal-crossing.md); with no crossing it
		// touches nothing
		WholeFrame.enter(WholeFrame.PORTAL_CROSSING);
		try {
			PortalCrossing.worldFinished(engine, main.getColorTextureId(), main.width, main.height);
		} catch (RuntimeException | Error e) {
			controller.fail("drawing the portal crossing", e);
		}
		WholeFrame.leave(WholeFrame.PORTAL_CROSSING);
		// frame generation is given the frame as it is now, before the interface, with depth, motion and the camera (only
		// while it runs; it puts back what it touches, as the upscaler does)
		if (FrameGenerating.active()) {
			WholeFrame.enter(WholeFrame.GENERATION_FRAME);
			FrameGenerating.worldFinished(engine, depth, RenderSize.renderWidth(), RenderSize.renderHeight(), main.getColorTextureId(), main.width, main.height,
				jitteredThisFrame ? jitterClipX : 0, jitteredThisFrame ? jitterClipY : 0);
			WholeFrame.leave(WholeFrame.GENERATION_FRAME);
		} else
			engine.upscaler().releaseFrameGeneration();
		// (the upscaler puts back whatever framebuffer and viewport were bound, which with the world scaled is the main
		// target as RenderSize.end bound it; with nothing done here no state is touched, so the frame is as it always was)
	}

	/** From the mixin: the window was resized, and the game with it resized its targets and post chains. */
	public static void windowResized() {
		RenderSize.windowResized();
	}

	/** From the mixin: a target's textures are about to be destroyed. */
	public static void targetToBeDestroyed(RenderTarget target) {
		RenderSize.targetToBeDestroyed(Minecraft.getInstance(), target);
	}

	/**
	 * The state of upscaling in words, for the dev report: the size the world is drawn at and the size it is shown at,
	 * whether this frame's world is shifted, by which phase of how many, whether motion vectors were made, with the GPU
	 * time their pass takes, and how the world was brought up to the window's size, with the GPU time of the stretch and
	 * of the temporal upscaler (each smoothed over recent frames in which it ran).
	 */
	public static String upscalingState() {
		String jitter = jitteredThisFrame
			? String.format(java.util.Locale.ROOT, "phase %d of %d (%+.3f, %+.3f px)", JITTER.phase(), JITTER.phases(), JITTER.pixelX(), JITTER.pixelY())
			: "off";
		Engine engine = controller == null ? null : controller.engine();
		String motion = engine == null || engine.terrainRenderer().motionVectors() == null ? "not made"
			: String.format(java.util.Locale.ROOT, "made, %.3f ms GPU", engine.terrainRenderer().motionGpuMillis());
		String upscale = engine == null ? "none" : String.format(java.util.Locale.ROOT, "%s (stretch %.3f ms GPU, temporal %.3f ms GPU)", upscaledHow,
			engine.upscaler().stretchGpuMillis(), engine.upscaler().temporalGpuMillis());
		return "render " + RenderSize.renderWidth() + "x" + RenderSize.renderHeight() + ", output " + RenderSize.outputWidth() + "x" + RenderSize.outputHeight()
			+ "; jitter " + jitter + "; motion vectors " + motion + "; upscaler " + upscale;
	}

	/** From the mixin: the game starts drawing the world. */
	public static void levelStart() {
		SEGMENTS.mark(FrameSegments.WORLD_START, System.nanoTime());
		WholeFrame.flow(WholeFrame.GAME_BEFORE_TERRAIN);
		WholeFrame.enter(WholeFrame.LEVEL_START);
		try {
			startLevel();
		} finally {
			WholeFrame.leave(WholeFrame.LEVEL_START);
		}
	}

	private static void startLevel() {
		// Sable's plot grid, read once for each world, before the game builds any chunk of it this frame
		ClientLevel level = Minecraft.getInstance().level;
		if (level != gridLevel) {
			gridLevel = level;
			MovingStructureFeed.readGrid(level);
		}
		if (controller != null && controller.isActive())
			controller.levelStart();
		// with the engine off, Veil draws all its lights as it always does
		else
			withVeil(() -> com.comedymonkey.aetheris.compat.veil.VeilLights.stop());
	}

	/** The world Sable's plot grid was last read for (MovingStructureFeed.readGrid). */
	private static ClientLevel gridLevel;

	/**
	 * From the mixin: the game marks a section to be built again, before its own record of sections hears of it (Sable
	 * takes those of its plots there and tells no one else). Only plot sections are taken here; the rest come through
	 * {@link #sectionChanged}.
	 */
	public static void sectionDirtied(int sectionX, int sectionY, int sectionZ) {
		if (MovingStructureFeed.isPlot(sectionX, sectionZ))
			MovingStructureFeed.plotSectionChanged(sectionX, sectionY, sectionZ);
	}

	/** From the mixin: the game has drawn the world. */
	public static void levelEnd() {
		SEGMENTS.mark(FrameSegments.WORLD_END, System.nanoTime());
		WholeFrame.enter(WholeFrame.LEVEL_END);
		try {
			endLevel();
		} finally {
			WholeFrame.leave(WholeFrame.LEVEL_END);
			WholeFrame.flow(WholeFrame.GAME_AFTER_LEVEL);
		}
	}

	private static void endLevel() {
		if (controller != null && controller.isActive()) {
			controller.levelEnd();
			// frame generation keeps the world's depth here, before the game clears it for the hand (only while it runs)
			Engine engine = controller.engine();
			if (engine != null && controller.drawsTerrain() && FrameGenerating.active()) {
				Minecraft mc = Minecraft.getInstance();
				long depth = RenderSize.lent() ? RenderSize.renderDepth() : mc.getMainRenderTarget().getDepthTextureId();
				WholeFrame.enter(WholeFrame.GENERATION_DEPTH);
				try {
					FrameGenerating.levelDrawn(engine, depth, RenderSize.renderWidth(), RenderSize.renderHeight());
				} catch (RuntimeException | Error e) {
					controller.fail("keeping the world's depth for frame generation", e);
				}
				WholeFrame.leave(WholeFrame.GENERATION_DEPTH);
			}
			// motion blur makes its streaks here, from the world's depth, before the game clears it for the hand (only while
			// it is on; off, it lets go of what it held and touches nothing)
			if (engine != null && controller.drawsTerrain()) {
				Minecraft mc = Minecraft.getInstance();
				WholeFrame.enter(WholeFrame.BLUR_STREAKS);
				try {
					MotionBlurring.levelDrawn(engine, RenderSize.lent() ? RenderSize.renderDepth() : mc.getMainRenderTarget().getDepthTextureId());
				} catch (RuntimeException | Error e) {
					controller.fail("making motion blur's streaks", e);
				}
				WholeFrame.leave(WholeFrame.BLUR_STREAKS);
			}
		}
	}

	/** From the mixin, on the game's chunk-building threads too: whether the engine draws terrain, so the game must not. */
	public static boolean drawsTerrain() {
		return controller != null && controller.drawsTerrain();
	}

	/**
	 * From the mixin, on the render thread: whether every terrain section the engine can draw is drawn, for another mod
	 * that asks the game before it takes a picture (E7); true when the engine does not draw the terrain, leaving the
	 * game's own answer to stand.
	 */
	public static boolean allSectionsDrawn() {
		Engine engine = drawsTerrain() ? controller.engine() : null;
		return engine == null || engine.terrain().allDrawn();
	}

	/** From the mixin: how many sections the engine draws something of, to add to the game's count (E7); 0 when it does not draw the terrain. */
	public static int drawnSections() {
		Engine engine = drawsTerrain() ? controller.engine() : null;
		return engine == null ? 0 : engine.terrain().drawnSections();
	}

	/**
	 * From the mixin: the game is about to draw one of its terrain layers. The engine draws its own terrain at the two
	 * points that matter: everything opaque where the game draws its solid layer, and everything blended where the game
	 * draws its translucent layer.
	 */
	public static void terrainLayer(RenderType layer, double cameraX, double cameraY, double cameraZ, Matrix4f modelView, Matrix4f projection) {
		if (controller == null || !controller.isActive())
			return;
		TerrainRenderer.Pass pass;
		if (layer == RenderType.solid())
			pass = TerrainRenderer.Pass.OPAQUE;
		else if (layer == RenderType.translucent())
			pass = TerrainRenderer.Pass.TRANSLUCENT;
		else
			return;
		Minecraft mc = Minecraft.getInstance();
		if (mc.level == null)
			return;
		TerrainRenderer renderer = controller.engine().terrainRenderer();
		TerrainRenderer.View view;
		// what is done here is the engine's work as much as the drawing is: a failure switches the engine off, with its
		// reason, and does not go up into the game's frame
		try {
			WholeFrame.enter(WholeFrame.VIEW);
			view = view(mc, renderer, cameraX, cameraY, cameraZ, modelView, projection);
			WholeFrame.leave(WholeFrame.VIEW);
			float partial = mc.getTimer().getGameTimeDeltaPartialTick(false);
			// what the rays are sent through besides the terrain, before the engine's own passes begin
			if (pass == TerrainRenderer.Pass.OPAQUE) {
				// With rays, entities cast their shadows by being in what the rays are sent through. Without rays they have
				// the round patch the game draws under them, as in the game itself, and the engine draws no shadow map of
				// entities at all: drawn through another mod's framebuffers (Veil's) that pass put far-off creatures on the
				// screen as dark shapes and left its map empty, and no guard on it held (the owner, asked whether entities
				// should simply have the game's shadows when ray tracing is off: "yeah that works for the shadows").
				boolean byRays = renderer.sunTracer() != null && AetherisConfig.ENTITY_SHADOWS.get();
				entitiesByRays = byRays;
				// (the textures the captures below find their colours in, a few read back a frame)
				WholeFrame.enter(WholeFrame.TEXTURE_LOOKS);
				TextureLooks.frame(controller.engine().device());
				WholeFrame.leave(WholeFrame.TEXTURE_LOOKS);
				// With traced reflections creatures and the player are seen in water, glass and polished blocks: they are in
				// what the rays are sent through for that even with entity shadows off, where only mirrored rays meet them.
				WholeFrame.enter(WholeFrame.ENTITY_CAPTURE);
				// (the captures and their writers are made with the first tracer, not with the engine: review INT-10)
				capturesMade |= renderer.sunTracer() != null;
				if (byRays || renderer.sunTracer() != null && renderer.mirrorsByRays()) {
					EntityCapture.update(mc, renderer, ENTITY_RAY_REACH, partial, cameraX, cameraY, cameraZ, byRays);
				} else if (capturesMade) {
					EntityCapture.noFrame();
					if (renderer.sunTracer() != null)
						renderer.sunTracer().setEntities(null, 0, 0, 0, 0);
					EntityCapture.forget();
				}
				WholeFrame.leave(WholeFrame.ENTITY_CAPTURE);
				// Block entities (chests, signs, beds) are part of the world, as the terrain is: with rays they cast shadows
				// whatever the entity shadows setting, and within the same reach as entities, for the same reason.
				WholeFrame.enter(WholeFrame.BLOCK_ENTITY_CAPTURE);
				if (capturesMade)
					BlockEntityCapture.update(mc, renderer, ENTITY_RAY_REACH, partial, cameraX, cameraY, cameraZ);
				WholeFrame.leave(WholeFrame.BLOCK_ENTITY_CAPTURE);
				// creatures that give light (glow squids), where they are this frame
				WholeFrame.enter(WholeFrame.CREATURE_LIGHTS);
				CreatureLights.update(mc, renderer, partial, cameraX, cameraY, cameraZ);
				WholeFrame.leave(WholeFrame.CREATURE_LIGHTS);
				// Lights other mods make through Veil, as they are this frame (their flicker and warm-up with them). The
				// engine chooses among them with its own lights in the solid pass that follows.
				WholeFrame.enter(WholeFrame.VEIL_LIGHTS);
				withVeil(() -> com.comedymonkey.aetheris.compat.veil.VeilLights.push(renderer, AetherisConfig.VEIL_LIGHTS.get(),
					AetherisConfig.VEIL_LIGHT_STRENGTH.get() / 100.0));
				WholeFrame.leave(WholeFrame.VEIL_LIGHTS);
				// Sable's sub-levels and Create's contraptions as they are this frame, and the frame's matrices for what
				// Flywheel draws into the G-buffer (docs/phases/13-create-and-sub-levels.md)
				long preparing = System.nanoTime();
				WholeFrame.enter(WholeFrame.MOVING_STRUCTURES);
				MovingStructureFeed.update(mc, renderer, partial, cameraX, cameraY, cameraZ);
				WholeFrame.leave(WholeFrame.MOVING_STRUCTURES);
				WholeFrame.enter(WholeFrame.FLYWHEEL);
				FlywheelFeed.frame(mc, renderer, modelView, projection, partial, controller.engine().frames());
				WholeFrame.leave(WholeFrame.FLYWHEEL);
				MovingStructureFeed.prepared(System.nanoTime() - preparing);
			}
		} catch (RuntimeException | Error e) {
			controller.fail("preparing the terrain pass", e);
			return;
		} finally {
			// (the frame's list of entities, shared by the captures above, is not held past them)
			FrameEntities.clear();
		}
		int part = pass == TerrainRenderer.Pass.OPAQUE ? WholeFrame.SOLID_PASS : WholeFrame.BLENDED_PASS;
		WholeFrame.enter(part);
		controller.drawTerrain(pass, view);
		// The blended pass is the engine's last before Veil draws its lights over the world (at the end of the game's
		// drawing of it): from here until the hand, Veil leaves out the lights the engine has lit.
		if (pass == TerrainRenderer.Pass.TRANSLUCENT && controller.isActive())
			withVeil(() -> com.comedymonkey.aetheris.compat.veil.VeilLights.terrainDrawn(renderer));
		WholeFrame.leave(part);
	}

	/** Set when a call into compat.veil.VeilLights could not be linked: Veil is then left entirely to itself. */
	private static boolean veilBroken;

	/**
	 * Makes a call into compat.veil.VeilLights, only if Veil is installed. That class names Veil's, and is first loaded by
	 * the first such call; should the Veil installed lack one of them, that call fails to link, which is reported once and
	 * leaves Veil to itself, never switching the engine off.
	 * (Each call is written as a lambda, not a method reference: a reference to one of VeilLights's methods is resolved,
	 * loading the class, where it is written, before this could ask whether Veil is there.)
	 */
	/** For the dev remote: a point light of Veil at this place (compat.veil.VeilLights.devLight); nothing without Veil. */
	static void devVeilLight(double x, double y, double z, boolean stopped) {
		withVeil(() -> com.comedymonkey.aetheris.compat.veil.VeilLights.devLight(x, y, z, stopped));
	}

	/** For the dev remote: Veil's light framebuffer and the main target as OpenGL has them, into the log. */
	static void devVeilBuffers() {
		withVeil(() -> LOGGER.info("Dev: {}", com.comedymonkey.aetheris.compat.veil.VeilLights.devBuffers()));
	}

	private static void withVeil(Runnable call) {
		if (!VEIL || veilBroken)
			return;
		try {
			call.run();
		} catch (LinkageError e) {
			veilBroken = true;
			LOGGER.warn("Veil is installed but its lights could not be reached ({}); Veil goes on drawing them itself", e.toString());
		}
	}

	/** How far the game's own light from the sky is from its night level (0) to its day level (1); 0 where there is no sky. */
	static float daylight(Minecraft mc, float partial) {
		return mc.level.dimensionType().hasSkyLight() ? Math.min(1, Math.max(0, (mc.level.getSkyDarken(partial) - 0.2f) / 0.8f)) : 0;
	}

	/** Gives the renderer the player's settings and says what the game is drawing this frame, from where. */
	private static TerrainRenderer.View view(Minecraft mc, TerrainRenderer renderer, double cameraX, double cameraY, double cameraZ, Matrix4f modelView,
		Matrix4f projection) {
		// asking for the light layer makes the game publish its lightmap texture, as its own terrain layers do
		mc.gameRenderer.lightTexture().turnOnLightLayer();
		float[] fog = RenderSystem.getShaderFogColor();
		RenderTarget main = mc.getMainRenderTarget();
		float partial = mc.getTimer().getGameTimeDeltaPartialTick(false);
		// The sky's light and colours are the same for every pass of a frame (the sky, the solid pass, the blended pass),
		// and the game's own sky colour alone reads the biomes at a couple of hundred points: worked out once a frame.
		long frame = controller.engine().frames();
		boolean fresh = frame != skyFrame || mc.level != skyLevel;
		if (fresh) {
			skyFrame = frame;
			skyLevel = mc.level;
			skyLightNow = SkyLight.of(mc.level, partial);
			// in an eclipse of the sun the sunlight goes as the sun is covered
			skyEclipse = SkyLight.eclipse(mc.level);
			float left = 1 - 0.95f * SkyLight.sunCovered(skyEclipse);
			skyLightNow[3] *= left;
			skyLightNow[4] *= left;
			skyLightNow[5] *= left;
			skyColour = mc.level.getSkyColor(mc.gameRenderer.getMainCamera().getPosition(), partial);
			skySun = SkyLight.sun(mc.level, partial);
			skyDaylight = daylight(mc, partial);
		}
		float[] light = skyLightNow, sun = skySun;
		float eclipse = skyEclipse, daylight = skyDaylight;
		Vec3 sky = skyColour;
		// The player's settings are given to the renderer once a frame, before its first pass. Given again before each
		// pass, a setting that changed between two passes of one frame (the config file is reloaded on another thread)
		// could close a shadow map that the later pass still meant to read.
		if (fresh)
			settings(mc, renderer, sun, true);
		// the shift this projection carries: this frame's, when it is the projection the shift was put into
		boolean shifted = jitteredThisFrame && projection.equals(jitteredProjection);
		// the clock moving effects are timed by (water, clouds, flicker): the game's, or held still at -Daetheris.devClock ticks
		// for stills that can be compared from one run to another (tools/bench/check.ps1)
		long heldClock = Long.getLong("aetheris.devClock", -1L);
		double clock = heldClock >= 0 ? heldClock : mc.level.getGameTime() + (double) partial;
		return new TerrainRenderer.View(new Matrix4f(projection).mul(modelView), cameraX, cameraY, cameraZ,
			main.width, main.height, main.getDepthTextureId(), main.getColorTextureId(), mc.getTextureManager().getTexture(InventoryMenu.BLOCK_ATLAS).getId(), RenderSystem.getShaderTexture(2),
			fog[0], fog[1], fog[2], fog[3], RenderSystem.getShaderFogStart(), RenderSystem.getShaderFogEnd(),
			RenderSystem.getShaderFogShape() == FogShape.CYLINDER, mc.level.effects().constantAmbientLight(), light[0], light[1], light[2],
			light[3], light[4], light[5], (float) (clock % 3600) / 20f, (float) sky.x, (float) sky.y, (float) sky.z,
			daylight, projection.m22(), projection.m32(), sun[0], sun[1], sun[2], mc.level.getStarBrightness(partial), mc.level.getMoonPhase(),
			SkyLight.aurora(mc.level, partial, daylight), cloudsWanted(mc) ? mc.level.effects().getCloudHeight() - (float) cameraY : Float.NaN,
			(float) (clock * 0.03 % 4096), 0.49f + 0.36f * mc.level.getRainLevel(partial), eclipse,
			shifted ? jitterClipX : 0, shifted ? jitterClipY : 0, shifted ? JITTER.phase() : 0, shifted ? JITTER.phases() : 0);
	}

	private static com.comedymonkey.aetheris.far.FarTileSource farSource;
	private static com.comedymonkey.aetheris.integration.far.net.FarClientLink farLink;
	/** Counts the times the link has changed what it reads from; part of the number that tells the renderer one world from another. */
	private static volatile int farSwitches;
	/**
	 * How far from the camera far terrain's columns are one block wide ({@code -Daetheris.farDetail}, for trying other
	 * distances; read every frame, so the dev remote's "prop" changes it while the game runs). Each coarser level reaches
	 * twice as far as the one before, so a shorter distance draws coarser columns nearer: about a quarter of the quads for
	 * half the distance, and a picture that is not the approved one.
	 */
	private static int farDetail() {
		return Math.max(16, Integer.getInteger("aetheris.farDetail", 384));
	}

	private static volatile float farLimit;

	/**
	 * From the mixin: how far the game's view must reach, in blocks, for the engine's far terrain to fit inside it; 0
	 * when the engine is not drawing far terrain.
	 */
	public static float farLimit() {
		return controller != null && controller.drawsTerrain() && Minecraft.getInstance().level != null ? farLimit : 0;
	}

	/** For development: tiles the client still means to ask the server for. */
	static int farTilesWaiting() {
		return farLink == null ? 0 : farLink.tilesWaiting();
	}

	/** For development: tiles asked for that have not arrived yet. */
	static int farTilesUnanswered() {
		return farLink == null ? 0 : farLink.tilesUnanswered();
	}

	/** Where far terrain's data comes from: the client's link to the world's far terrain (see where it is installed). */
	private static com.comedymonkey.aetheris.far.FarTileSource farSource() {
		// a made-up world to develop far terrain against, only when asked for, in a dev run (-Daetheris.devFar=true)
		if (farSource == null)
			farSource = DevHooks.HOOKS.farSource();
		return farSource != null ? farSource : farLink;
	}

	/**
	 * While the engine draws far terrain the game's fog stands back to where far terrain ends; left where it is, at the
	 * render distance, it would hide all of it. Only the ordinary fog of distance in the open air is moved: fog in water
	 * or lava, or from blindness or darkness, ends much nearer and is left alone.
	 */
	private static void fogDistance(net.neoforged.neoforge.client.event.ViewportEvent.RenderFog event) {
		Minecraft mc = Minecraft.getInstance();
		Engine engine = controller == null ? null : controller.engine();
		// Under water the game's fog is put out of sight altogether while the engine lights the world: the water's own
		// colouring of what is seen through it is the engine's (shaders/lib/look.glsl, lookWater), on the terrain and on
		// the creatures alike. Left in, the game's fog painted every squid and fish one flat blue in water that was no
		// longer that blue (the owner: "we should really get rid of the blue on the things, it looks dumb").
		if (engine != null && controller.drawsTerrain() && mc.level != null && AetherisConfig.ENGINE_LIGHTING.get()
			&& event.getType() == net.minecraft.world.level.material.FogType.WATER) {
			event.setNearPlaneDistance(4096);
			event.setFarPlaneDistance(8192);
			event.setCanceled(true);
			return;
		}
		if (engine == null || !controller.drawsTerrain() || mc.level == null || !engine.terrainRenderer().drawsFarTerrain()
			|| event.getMode() != net.minecraft.client.renderer.FogRenderer.FogMode.FOG_TERRAIN
			|| event.getType() != net.minecraft.world.level.material.FogType.NONE
			|| event.getFarPlaneDistance() < mc.options.getEffectiveRenderDistance() * 16 * 0.9f)
			return;
		float reach = engine.terrainRenderer().farReachBlocks();
		// the air's haze gathers gently over the whole distance (the engine's own, sky/volumetric.frag); the fog that takes
		// the end of the world into the sky's colour keeps to the last third of it, and is complete just before far terrain
		// thins out against the sky (far/terrain.frag)
		event.setNearPlaneDistance(reach * 0.62f);
		event.setFarPlaneDistance(reach * 0.97f);
		event.setCanceled(true);
	}

	private static long skyFrame = -1, glareAt;
	private static net.minecraft.client.multiplayer.ClientLevel skyLevel;
	private static float[] skyLightNow, skySun;
	private static float skyEclipse, skyDaylight;
	private static Vec3 skyColour;

	private static boolean tookFabulous;

	/**
	 * With Veil installed, the main target is given a stencil buffer while the engine draws, if no mod has given it one.
	 * <p>
	 * Veil's light pass copies the main target's depth into its own light framebuffer before it draws its lights, so that
	 * a light is not drawn on what stands in front of it. OpenGL makes such a copy only between depth buffers of the very
	 * same format. Veil's light framebuffer holds depth and stencil in one (DEPTH32F_STENCIL8, seen on the card), which
	 * is exactly what NeoForge gives a target whose stencil is switched on ({@code RenderTarget.enableStencil}); the main
	 * target without it holds plain depth, the copy is refused ("GL_INVALID_OPERATION error generated. Depth formats do
	 * not match", once for every light pass with a light of Veil in view) and Veil's lights are drawn against whatever
	 * depth its framebuffer last held. That is so with Aetheris switched off as well: the fault is not of the engine's
	 * making, but the engine draws into the main target and is where the cure belongs while it does.
	 * <p>
	 * Switching the stencil on is what other mods do (Create's library among them) and cannot be undone for a target:
	 * it stays on when the engine is switched off, which harms nothing. The smaller target the world is drawn into at a
	 * render scale under 100 follows the main target's (RenderSize).
	 */
	private static void stencilForVeil() {
		if (!VEIL || controller == null || !controller.drawsTerrain())
			return;
		com.mojang.blaze3d.pipeline.RenderTarget main = Minecraft.getInstance().getMainRenderTarget();
		if (main.isStencilEnabled())
			return;
		main.enableStencil();
		LOGGER.info("The main target is given a stencil buffer, as Veil's light pass needs of it to copy its depth");
	}

	/**
	 * The game's Fabulous graphics draws see-through things into targets of their own and puts the picture together
	 * afterwards; the engine draws them itself, into the game's main target, and the two cannot both be done. So while
	 * the engine draws, Fabulous is set down to Fancy and the player is told; when the engine stops, the player's choice
	 * is put back, unless they have chosen something else in the meantime. (docs/architecture/00, section 3.)
	 */
	private static void fancyNotFabulous() {
		Minecraft mc = Minecraft.getInstance();
		net.minecraft.client.OptionInstance<net.minecraft.client.GraphicsStatus> graphics = mc.options.graphicsMode();
		boolean drawing = controller != null && controller.drawsTerrain();
		if (drawing && graphics.get() == net.minecraft.client.GraphicsStatus.FABULOUS) {
			tookFabulous = true;
			graphics.set(net.minecraft.client.GraphicsStatus.FANCY);
			mc.levelRenderer.allChanged();
			org.slf4j.LoggerFactory.getLogger("Aetheris").info("Fabulous graphics is set to Fancy while Aetheris draws");
			net.minecraft.client.gui.components.toasts.SystemToast.addOrUpdate(mc.getToasts(),
				net.minecraft.client.gui.components.toasts.SystemToast.SystemToastId.PERIODIC_NOTIFICATION,
				net.minecraft.network.chat.Component.translatable("aetheris.toast.title"), net.minecraft.network.chat.Component.translatable("aetheris.toast.fancy"));
		} else if (!drawing && tookFabulous) {
			tookFabulous = false;
			if (graphics.get() == net.minecraft.client.GraphicsStatus.FANCY) {
				graphics.set(net.minecraft.client.GraphicsStatus.FABULOUS);
				if (mc.level != null)
					mc.levelRenderer.allChanged();
			}
		}
	}

	/** Gives the renderer the player's settings; see where it is called. */
	private static final org.slf4j.Logger LOGGER = org.slf4j.LoggerFactory.getLogger("Aetheris");
	private static final TracerSwitch tracerSwitch = new TracerSwitch();
	private static int tracedShadowsFrames;

	private static void settings(Minecraft mc, TerrainRenderer renderer, float[] sun, boolean fresh) {
		// the stages are timed only while their figures are shown or being written down
		boolean timed = AetherisConfig.showOverlay() || FrameMarks.DEV_REPORTS;
		renderer.timings().setWanted(timed);
		controller.engine().upscaler().timings().setWanted(timed);
		renderer.setPbrAtlases(McPbrAtlases.latest());
		renderer.setEngineLighting(AetherisConfig.ENGINE_LIGHTING.get());
		renderer.setShadows(AetherisConfig.SHADOWS.get(), AetherisConfig.SHADOW_DISTANCE.get(), AetherisConfig.shadowResolution());
		renderer.setRelightForeign(AetherisConfig.RELIGHT_ENTITIES.get());
		renderer.setWaterRipples(AetherisConfig.WATER_RIPPLES.get() ? 1 : 0);
		renderer.setReflections(AetherisConfig.REFLECTIONS.get());
		// (the temporal upscaler is built on the motion vectors, so they are made while it is on)
		// (and frame generation is given them, so they are made while it is wanted too)
		renderer.setMotionVectors(AetherisConfig.MOTION_VECTORS.get() || AetherisConfig.TEMPORAL_UPSCALER.get() || AetherisConfig.DLSS.get() || FrameGenerating.wanted());
		renderer.setClouds(AetherisConfig.CLOUDS.get());
		// far terrain: out to what the player asks for, and only under a sky
		int near = mc.options.getEffectiveRenderDistance();
		int reach = AetherisConfig.FAR_TERRAIN.get();
		boolean far = reach > near && mc.level.dimensionType().hasSkyLight() && farSource() != null;
		farLimit = far ? reach * 16 + 64 : 0;
		// in singleplayer, the ground out to there that nobody has visited is asked for (a server with players over a
		// network does that from their requests)
		com.comedymonkey.aetheris.integration.far.FarFrontier.reach(far ? reach : 0);
		renderer.setFarTerrain(farSource(), far, System.identityHashCode(mc.level) * 31 + farSwitches, near, reach, farDetail());
		renderer.setFarFloor(mc.level.getMinBuildHeight());
		// The eye closes against glare: looking towards the sun the whole picture is made less bright, over about a second,
		// and opens again looking away. Only by day, and only while the engine draws the sky.
		org.joml.Vector3f look = mc.gameRenderer.getMainCamera().getLookVector();
		float[] sunWay = sun;
		float facing = Math.max(0, look.x * sunWay[0] + look.y * sunWay[1] + look.z * sunWay[2]);
		float wanted = AetherisConfig.SKY.get() && sunWay[1] > -0.05f ? 1 - 0.30f * facing * facing * facing * facing * facing * facing : 1;
		// (once a frame, and by the clock: it used to move on with every pass, three times a frame, and so faster the
		// higher the frame rate; the rate here is what it was at about 300 frames a second)
		// (with automatic exposure on, by the game's time instead, so a recording made at a fixed step of it is the same
		// however fast it is made: integration.AutoExposure)
		if (fresh && AutoExposure.active()) {
			glareAdapt = AutoExposure.easeGlare(mc, glareAdapt, wanted);
		} else if (fresh) {
			long now = System.nanoTime();
			float seconds = Math.min((now - glareAt) / 1.0e9f, 0.25f);
			glareAt = now;
			glareAdapt += (wanted - glareAdapt) * (1 - (float) Math.exp(-seconds * 36.0));
		}
		renderer.setGlareAdapt(glareAdapt);
		renderer.setVolumetric(AetherisConfig.VOLUMETRIC.get() / 100f);
		renderer.setLook(AetherisConfig.LOOK.get() / 100f);
		renderer.setBloom(AetherisConfig.BLOOM.get() / 100f);
		// traced shadows: made when switched on, closed when switched off (the renderer closes what it is given)
		renderer.setTracedReflections(AetherisConfig.TRACED_REFLECTIONS.get());
		renderer.setTracedFarTerrain(AetherisConfig.TRACED_FAR_TERRAIN.get());
		renderer.setTracedBounce(AetherisConfig.TRACED_BOUNCE.get() / 100f);
		renderer.setTracedRefraction(AetherisConfig.TRACED_REFRACTION.get());
		renderer.setTracedRayShares(AetherisConfig.TRACED_LAMP_RAYS.get(), AetherisConfig.TRACED_BOUNCE_RAYS.get());
		renderer.setTracedFaintLamps(AetherisConfig.TRACED_FAINT_LAMPS.get());
		boolean traced = (AetherisConfig.TRACED_SHADOWS.get() || DEV_TRACED) && AetherisConfig.SHADOWS.get() && AetherisConfig.ENGINE_LIGHTING.get();
		com.comedymonkey.aetheris.terrain.SunTracer tracerBefore = renderer.sunTracer();
		// (the driver's compiled pipeline is kept in the game's folder, so a restart does not compile it again; and the new
		// tracer is given to the renderer as it is made, so that a failure there counts as its failing to start)
		com.comedymonkey.aetheris.terrain.SunTracer tracer = tracerSwitch.next(traced, tracerBefore, () -> {
			com.comedymonkey.aetheris.terrain.SunTracer made = com.comedymonkey.aetheris.gfx.vk.TracedSun.create(controller.engine().device(),
				mc.gameDirectory.toPath().resolve(MOD_ID).resolve("vulkan-pipeline-cache.bin"));
			renderer.setSunTracer(made);
			return made;
		});
		renderer.setSunTracer(tracer);
		if (tracer != null && tracer != tracerBefore) {
			capturesMade = true;
			EntityCapture.forget();
			BlockEntityCapture.forget();
			LOGGER.info("Traced shadows are on");
		} else if (fresh && DEV_SCREENSHOTS && tracer != null && ++tracedShadowsFrames % 600 == 0) {
			LOGGER.info("{}", renderer.sunTracer().stats());
		}
		// under water: how deep the camera is, found by going up through the water from it, and what lies on the water
		net.minecraft.client.Camera eye = mc.gameRenderer.getMainCamera();
		boolean submerged = eye.getFluidInCamera() == net.minecraft.world.level.material.FogType.WATER;
		float depth = 0;
		boolean covered = false;
		if (submerged) {
			net.minecraft.core.BlockPos.MutableBlockPos at = eye.getBlockPosition().mutable();
			int top = at.getY();
			while (top - eye.getBlockPosition().getY() < 64 && mc.level.getFluidState(at.setY(top + 1)).is(net.minecraft.tags.FluidTags.WATER))
				top++;
			covered = !mc.level.getBlockState(at.setY(top + 1)).isAir();
			depth = top + 8f / 9f - (float) eye.getPosition().y;
		}
		renderer.setUnderwater(submerged, depth, covered);
		// the game's light where the eye is, for the light lamps give the air (of a lamp out of view, whether it could be
		// lighting the air round the eye at all)
		net.minecraft.core.BlockPos eyeAt = eye.getBlockPosition();
		renderer.setEyeLight(mc.level.getBrightness(net.minecraft.world.level.LightLayer.BLOCK, eyeAt),
			mc.level.getBrightness(net.minecraft.world.level.LightLayer.SKY, eyeAt));
		renderer.setLightSources(AetherisConfig.LIGHT_SOURCES.get());
		// (no farther than the game's render distance: beyond it there are no sections, and so no lamps, to light with)
		renderer.setLampDistance(Math.min(AetherisConfig.lampDistance(), mc.options.getEffectiveRenderDistance() * 16));
		renderer.setShadowedLights(AetherisConfig.LIGHT_SHADOWS.get());
		float[] held = AetherisConfig.HELD_LIGHTS.get() ? heldLight(mc) : null;
		if (held == null)
			renderer.setHeldLight(0, 1, 1, 1);
		else
			renderer.setHeldLight(held[0], held[1], held[2], held[3]);
		renderer.setHeldSides(held == null ? 0 : (int) held[4]);
		renderer.setRelief(AetherisConfig.PARALLAX.get() ? AetherisConfig.PARALLAX_DEPTH.get() / 100f : 0, AetherisConfig.PARALLAX_SHADOWS.get());
	}

	/** Whether clouds are wanted at all here: the dimension has them, and the player has not switched clouds off in the game. */
	private static boolean cloudsWanted(Minecraft mc) {
		return !Float.isNaN(mc.level.effects().getCloudHeight()) && mc.options.getCloudsType() != net.minecraft.client.CloudStatus.OFF;
	}

	/** Whether entities are in what the rays are sent through this frame, and so cast shadows of their true shape. */
	private static volatile boolean entitiesByRays;
	/**
	 * How far from the camera an entity is still given to the ray tracer and casts a shadow of its true shape: sixteen
	 * chunks. Beyond it an entity has the game's simple round shadow, so that a long view full of creatures does not cost
	 * the frame their shapes (the owner, 2026-11-30: "we should be sticking to simple shadows for entities over 16
	 * chunks so we don't kill frames"). It was 48 blocks, and an entity farther off than that had no shadow at all: the
	 * round one was left out for every entity alike. The block entities are given within the same reach, and so are
	 * Flywheel's parts (compat.flywheel.FlywheelGuest.REACH, docs/phases/15-flywheel-parts-out-of-sight.md).
	 */
	public static final float ENTITY_RAY_REACH = 16 * 16;

	/**
	 * From the mixin: whether the engine gives this entity a shadow of its true shape, so the game's round patch under it
	 * is not wanted. It does only with ray tracing on, where the sun or moon can reach the entity: under a fairly open sky,
	 * in a dimension that has one, while the engine's entity shadows are on, and within {@link #ENTITY_RAY_REACH} of the
	 * camera.
	 */
	public static boolean shadowsEntity(net.minecraft.world.entity.Entity entity) {
		Minecraft mc = Minecraft.getInstance();
		return entitiesByRays && controller != null && controller.drawsTerrain() && mc.level != null && AetherisConfig.ENTITY_SHADOWS.get()
			&& AetherisConfig.SHADOWS.get() && AetherisConfig.ENGINE_LIGHTING.get() && mc.level.dimensionType().hasSkyLight()
			&& mc.level.getBrightness(net.minecraft.world.level.LightLayer.SKY, entity.blockPosition()) >= 10
			// (and only for the entities given to the ray tracer this frame, by the test that gave them: beyond the reach the
			// game's round patch is the shadow)
			&& EntityCapture.givenThisFrame(entity);
	}

	/**
	 * From the mixin: whether the engine is drawing the clouds, so the game must not draw its own. The game's are drawn
	 * whenever the engine's are not, for whatever reason.
	 */
	public static boolean drawsClouds() {
		Minecraft mc = Minecraft.getInstance();
		return controller != null && controller.drawsTerrain() && mc.level != null && AetherisConfig.CLOUDS.get() && AetherisConfig.ENGINE_LIGHTING.get()
			&& cloudsWanted(mc);
	}

	/**
	 * From the mixin: the game is about to draw its sky (the ordinary overworld kind, with nothing blocking it). The
	 * engine draws its own in its place.
	 *
	 * @return true when the engine has drawn the sky and the game must not
	 */
	public static boolean sky(Matrix4f modelView, Matrix4f projection) {
		Minecraft mc = Minecraft.getInstance();
		if (controller == null || !controller.drawsTerrain() || mc.level == null)
			return false;
		TerrainRenderer renderer = controller.engine().terrainRenderer();
		if (!AetherisConfig.SKY.get() || !AetherisConfig.ENGINE_LIGHTING.get()
			|| mc.level.effects().skyType() != net.minecraft.client.renderer.DimensionSpecialEffects.SkyType.NORMAL) {
			renderer.skyNotDrawn();
			return false;
		}
		Vec3 camera = mc.gameRenderer.getMainCamera().getPosition();
		WholeFrame.enter(WholeFrame.SKY);
		try {
			WholeFrame.enter(WholeFrame.VIEW);
			TerrainRenderer.View view = view(mc, renderer, camera.x, camera.y, camera.z, modelView, projection);
			WholeFrame.leave(WholeFrame.VIEW);
			renderer.drawSky(view);
		} catch (RuntimeException | Error e) {
			controller.fail("drawing the sky", e);
			return false;
		} finally {
			WholeFrame.leave(WholeFrame.SKY);
		}
		return true;
	}

	/**
	 * The fog colour the game is about to use. While the engine draws the sky, fog is the colour of that sky's horizon in
	 * the direction looked in, so that terrain, and what the game and other mods draw with the game's fog, fade into the
	 * sky that is actually there. Left alone under water, in lava and the like, where the game's colour is the fluid's.
	 */
	private static void fogColour(net.neoforged.neoforge.client.event.ViewportEvent.ComputeFogColor event) {
		Minecraft mc = Minecraft.getInstance();
		if (controller == null || !controller.drawsTerrain() || mc.level == null || !AetherisConfig.SKY.get() || !AetherisConfig.ENGINE_LIGHTING.get()
			|| mc.level.effects().skyType() != net.minecraft.client.renderer.DimensionSpecialEffects.SkyType.NORMAL
			|| event.getCamera().getFluidInCamera() != net.minecraft.world.level.material.FogType.NONE)
			return;
		float partial = (float) event.getPartialTick();
		float[] sun = SkyLight.sun(mc.level, partial);
		org.joml.Vector3f look = event.getCamera().getLookVector();
		// (with automatic exposure's change, which is exactly 1 while it is off)
		float[] colour = com.comedymonkey.aetheris.core.SkyModel.horizon(sun[0], sun[1], sun[2], look.x, look.z,
			TerrainRenderer.exposure(daylight(mc, partial)) * AutoExposure.gain());
		event.setRed(colour[0]);
		event.setGreen(colour[1]);
		event.setBlue(colour[2]);
	}

	/** The engine's terrain streamer, or null while the engine is off. */
	private static TerrainStreamer terrain() {
		Engine engine = controller == null ? null : controller.engine();
		return engine == null ? null : engine.terrain();
	}

	private static void chunkLoaded(ChunkEvent.Load event) {
		TerrainStreamer terrain = terrain();
		if (terrain == null || !event.getLevel().isClientSide())
			return;
		ChunkPos pos = event.getChunk().getPos();
		// (chunks come while the world is still loading, before it is first drawn: the grid is read for it here too)
		if (event.getLevel() != gridLevel && event.getLevel() instanceof ClientLevel arrived) {
			gridLevel = arrived;
			MovingStructureFeed.readGrid(arrived);
		}
		// one of Sable's plot chunks is not terrain: it is a moving structure's (MovingStructureFeed)
		if (MovingStructureFeed.isPlot(pos.x, pos.z))
			MovingStructureFeed.plotChunkLoaded(pos.x, pos.z, event.getChunk().getMinSection(), event.getChunk().getMaxSection());
		else
			announce(terrain, pos.x, pos.z, event.getChunk().getMinSection(), event.getChunk().getMaxSection());
	}

	private static void chunkUnloaded(ChunkEvent.Unload event) {
		TerrainStreamer terrain = terrain();
		if (terrain == null || !event.getLevel().isClientSide())
			return;
		ChunkPos pos = event.getChunk().getPos();
		if (MovingStructureFeed.isPlot(pos.x, pos.z))
			return;
		for (int y = event.getChunk().getMinSection(); y < event.getChunk().getMaxSection(); y++)
			terrain.remove(SectionKey.pack(pos.x, y, pos.z));
	}

	private static void announce(TerrainStreamer terrain, int chunkX, int chunkZ, int minSection, int maxSection) {
		for (int y = minSection; y < maxSection; y++)
			terrain.markDirty(SectionKey.pack(chunkX, y, chunkZ));
	}

	/** From the mixin: the game has remade a render target's textures. Only the game's main one matters to the engine. */
	public static void targetRemade(RenderTarget target) {
		Engine engine = controller == null ? null : controller.engine();
		if (engine != null && target == Minecraft.getInstance().getMainRenderTarget()) {
			engine.terrainRenderer().targetRemade();
			engine.upscaler().targetsRemade();
			engine.motionBlur().targetsRemade();
			engine.crossing().targetsRemade();
			engine.exposureMeter().targetsRemade();
		}
	}

	/** From the mixin: the game is about to draw the player's hand. */
	public static void handToBeDrawn() {
		WholeFrame.enter(WholeFrame.BEFORE_HAND);
		try {
			beforeHand();
		} finally {
			WholeFrame.leave(WholeFrame.BEFORE_HAND);
		}
	}

	private static void beforeHand() {
		// Veil draws its lights again after the hand, on the hand alone; the engine does not light the hand with them
		withVeil(() -> com.comedymonkey.aetheris.compat.veil.VeilLights.close());
		Engine engine = controller == null ? null : controller.engine();
		// (with the world drawn smaller than the window the hand is drawn at the render size with it, and the main target
		// is the render size's throughout, so the relight works there as at the window's size)
		if (engine == null || Minecraft.getInstance().level == null || !controller.drawsTerrain())
			return;
		try {
			engine.terrainRenderer().beforeHand();
		} catch (RuntimeException | Error e) {
			controller.fail("keeping the picture before the hand", e);
			return;
		}
		// the picture as it stands now, the world without the hand or the interface, is what automatic exposure measures
		AutoExposure.beforeHand(Minecraft.getInstance());
	}

	/**
	 * From the mixin: the game has drawn the hands, and is about to draw the screen's overlays (the inside of water, of a
	 * block, fire). Motion blur marks the hand here, while the depth the hands were drawn into holds them alone.
	 */
	public static void handsDrawn(net.minecraft.client.Camera camera) {
		WholeFrame.enter(WholeFrame.HAND);
		try {
			afterHands(camera);
		} finally {
			WholeFrame.leave(WholeFrame.HAND);
		}
	}

	private static void afterHands(net.minecraft.client.Camera camera) {
		Engine engine = controller == null ? null : controller.engine();
		if (engine == null || Minecraft.getInstance().level == null || !controller.drawsTerrain())
			return;
		// The hand is relit here, with only the hands drawn since the picture was kept, and not once the overlays are on
		// it too. The hand is found as whatever has changed since then, and under water the overlay changes every pixel
		// of the screen: the whole picture was then taken for the hand, and with a torch held its flame was drawn over
		// everything bright on that side of the screen (the owner, of a torch held under water: "they should cast light
		// but not look like everything is burning").
		handDrawn(camera);
		try {
			MotionBlurring.handsDrawn(engine);
		} catch (RuntimeException | Error e) {
			controller.fail("keeping the hand out of motion blur", e);
			return;
		}
		try {
			FrameGenerating.handsDrawn(engine);
		} catch (RuntimeException | Error e) {
			controller.fail("keeping the hands' depth for frame generation", e);
		}
	}

	/**
	 * From the mixin, as the game's drawing of the hand returns: the hand is relit if it was not already, and what the
	 * game does next (entity outlines, post effects) is the game's.
	 */
	public static void handFinished(net.minecraft.client.Camera camera) {
		WholeFrame.enter(WholeFrame.HAND);
		try {
			handDrawn(camera);
		} finally {
			WholeFrame.leave(WholeFrame.HAND);
			WholeFrame.flow(WholeFrame.GAME_AFTER_HAND);
		}
	}

	/** The game has drawn the player's hand. */
	public static void handDrawn(net.minecraft.client.Camera camera) {
		Engine engine = controller == null ? null : controller.engine();
		Minecraft mc = Minecraft.getInstance();
		if (engine == null || mc.level == null || !controller.drawsTerrain())
			return;
		// The game draws no hand with the interface hidden, in third person, or for a spectator, but still draws its
		// screen overlays here (the inside of water, of a block), and those can leave a depth over the whole screen: the
		// relight takes whatever has a depth for the hand, and would relight the entire picture.
		if (mc.options.hideGui || !mc.options.getCameraType().isFirstPerson() || mc.player == null || mc.player.isSpectator() || mc.player.isSleeping())
			return;
		net.minecraft.core.BlockPos at = camera.getBlockPosition();
		try {
			engine.terrainRenderer().relightHand(mc.level.getBrightness(net.minecraft.world.level.LightLayer.BLOCK, at),
				mc.level.getBrightness(net.minecraft.world.level.LightLayer.SKY, at));
		} catch (RuntimeException | Error e) {
			controller.fail("lighting the hand", e);
		}
	}

	/**
	 * The light the player is carrying: the brighter of what is in either hand, taken as the light the thing would give
	 * if it were set down as a block.
	 *
	 * @return how far it reaches in blocks, its colour (red, green, blue), and which side of the screen a light is held
	 *         on (1 right, 2 left, 3 both) with four times the side a torch is held on added; or null if neither hand
	 *         holds a light
	 */
	private static float[] heldLight(Minecraft mc) {
		if (mc.player == null || mc.player.isSpectator())
			return null;
		float[] best = null;
		int sides = 0;
		boolean rightHanded = mc.options.mainHand().get() == net.minecraft.world.entity.HumanoidArm.RIGHT;
		for (net.minecraft.world.InteractionHand hand : net.minecraft.world.InteractionHand.values()) {
			if (!(mc.player.getItemInHand(hand).getItem() instanceof net.minecraft.world.item.BlockItem item))
				continue;
			net.minecraft.world.level.block.state.BlockState state = item.getBlock().defaultBlockState();
			int emission = state.getLightEmission(net.minecraft.world.level.EmptyBlockGetter.INSTANCE, net.minecraft.core.BlockPos.ZERO);
			if (emission > 0) {
				int side = (hand == net.minecraft.world.InteractionHand.MAIN_HAND) == rightHanded ? 1 : 2;
				sides |= side;
				// a torch burns with a flame (a redstone torch only glows)
				if (item.getBlock() instanceof net.minecraft.world.level.block.BaseTorchBlock && !(item.getBlock() instanceof net.minecraft.world.level.block.RedstoneTorchBlock))
					sides |= side << 2;
			}
			if (emission > 0 && (best == null || emission > best[0])) {
				float[] colour = com.comedymonkey.aetheris.integration.terrain.McTerrainSource.lightColour(state);
				best = new float[] {emission, colour[0], colour[1], colour[2], 0};
			}
		}
		if (best != null)
			best[4] = sides;
		return best;
	}

	/** From the mixin: a section's blocks or light changed. */
	public static void sectionChanged(int sectionX, int sectionY, int sectionZ) {
		com.comedymonkey.aetheris.integration.far.capture.client.ClientFarCapture.sectionChanged(sectionX, sectionY, sectionZ);
		if (MovingStructureFeed.isPlot(sectionX, sectionZ)) {
			MovingStructureFeed.plotSectionChanged(sectionX, sectionY, sectionZ);
			return;
		}
		TerrainStreamer terrain = terrain();
		if (terrain != null)
			terrain.markDirtyIfKnown(SectionKey.pack(sectionX, sectionY, sectionZ));
	}

	/**
	 * From the mixin: the game is rebuilding all its chunks (settings or resources changed, or the engine has just
	 * switched on). Every chunk loaded around the camera is announced again, which also catches chunks that loaded
	 * before the engine was on.
	 */
	public static void allChanged() {
		TerrainStreamer terrain = terrain();
		Minecraft mc = Minecraft.getInstance();
		ClientLevel level = mc.level;
		// (before the game builds its chunks again: which of them are Sable's plots is known by then)
		MovingStructureFeed.allChanged(level);
		if (terrain == null || level == null)
			return;
		terrain.markAllDirty();
		ChunkPos centre = new ChunkPos(mc.gameRenderer.getMainCamera().getBlockPosition());
		// the server may keep a couple of chunks more than the client's own render distance
		int radius = mc.options.getEffectiveRenderDistance() + 3;
		for (int z = centre.z - radius; z <= centre.z + radius; z++)
			for (int x = centre.x - radius; x <= centre.x + radius; x++)
				if (level.getChunkSource().getChunk(x, z, ChunkStatus.FULL, false) != null)
					announce(terrain, x, z, level.getMinSection(), level.getMaxSection());
	}

	/**
	 * From the mixin: the client's world was replaced or closed. Nothing of the mod's may keep the world left reachable
	 * (review INT-10): through the loading of the next one that doubled the heap's peak, and at the title screen, or with
	 * the engine switched off after use, it held the whole world for the rest of the session.
	 *
	 * @param closed whether there is no world after it (the game leaves a world for the title screen; a change of
	 *               dimension goes straight to the next)
	 */
	public static void levelChanged(boolean closed) {
		TerrainStreamer terrain = terrain();
		if (terrain != null)
			terrain.clear();
		// moving structures belong to the world left (a contraption's number is its entity's, which a new world gives out again)
		MovingStructureFeed.levelChanged(null);
		// (the entities and block entities kept to be copied from the last capture belong to the world left, and are let go
		// of; their captures are made only once there has been a tracer, and not loaded here before that)
		if (capturesMade) {
			EntityCapture.forget();
			BlockEntityCapture.forget();
		}
		Engine engine = controller == null ? null : controller.engine();
		if (engine != null)
			engine.terrainRenderer().structures().clear();
		// The worlds remembered to know a new one by: each is compared with the game's world by identity, which a new world
		// fails as nothing does, so forgetting them changes no answer.
		skyLevel = null;
		upscaledLevel = null;
		gridLevel = null;
		AutoExposure.levelChanged();
		// (the frame's context Flywheel's drawing was given holds the world, its renderer and the camera)
		FlywheelFeed.levelChanged();
		// The portal crossing keeps the player it saw last, to know the new player a dimension change makes: kept through
		// one, and forgotten with what the crossing held only when the world is left.
		if (closed)
			PortalCrossing.standAside(engine);
	}

	/** Whether the captures of entities and block entities have been made (once there was a tracer: their writers are some 17 MB). */
	private static boolean capturesMade;

	private static void keys(ClientTickEvent.Post event) {
		// (a switched setting for moving structures or Flywheel rebuilds the game's chunks: MovingStructureFeed)
		MovingStructureFeed.tick(Minecraft.getInstance());
		// (and what comes off Nether portals, while the engine draws: the look's part of them that is not a shader)
		TerrainStreamer lit = terrain();
		if (lit != null && controller.drawsTerrain()) {
			RiftParticles.tick(Minecraft.getInstance(), lit);
			VoidParticles.tick(Minecraft.getInstance(), lit);
		}
		while (TOGGLE_LIGHTING.consumeClick()) {
			boolean on = !AetherisConfig.ENGINE_LIGHTING.get();
			AetherisConfig.ENGINE_LIGHTING.set(on);
			AetherisConfig.SPEC.save();
			Minecraft.getInstance().gui.setOverlayMessage(Component.translatable(on ? "aetheris.lighting.engine" : "aetheris.lighting.vanilla"), false);
		}
		while (NEXT_LAYER.consumeClick()) {
			Engine engine = controller.engine();
			if (engine == null)
				continue;
			TerrainRenderer.DebugLayer layer = engine.terrainRenderer().debugLayer().next();
			engine.terrainRenderer().setDebugLayer(layer);
			Minecraft.getInstance().gui.setOverlayMessage(Component.translatable("aetheris.layer", layer.description()), false);
		}
		while (TOGGLE_OVERLAY.consumeClick()) {
			String state = DebugOverlay.cycle();
			AetherisConfig.SPEC.save();
			Minecraft.getInstance().gui.setOverlayMessage(Component.translatable("aetheris.overlay", state), false);
		}
		while (TOGGLE_ENGINE.consumeClick()) {
			boolean on = !AetherisConfig.ENABLED.get();
			AetherisConfig.ENABLED.set(on);
			AetherisConfig.SPEC.save();
			// switching on with something in the way changes nothing the player can see, so say why
			if (on && !controller.blockers().isEmpty()) {
				ActivationBlocker blocker = controller.blockers().get(0);
				Minecraft mc = Minecraft.getInstance();
				SystemToast.addOrUpdate(mc.getToasts(), SystemToast.SystemToastId.PERIODIC_NOTIFICATION,
					Component.translatable("aetheris.toast.title"), Component.translatable("aetheris.toast.blocked", blocker.message()));
			}
		}
	}
}
