package com.comedymonkey.aetheris.integration;

import org.joml.Matrix4f;

import com.comedymonkey.aetheris.core.Engine;
import com.comedymonkey.aetheris.core.EngineController;
import com.comedymonkey.aetheris.diag.FrameSegments;
import com.comedymonkey.aetheris.diag.WholeFrame;
import com.comedymonkey.aetheris.gfx.api.GpuTexture;
import com.comedymonkey.aetheris.integration.material.McPbrAtlases;
import com.comedymonkey.aetheris.terrain.TerrainRenderer;
import com.comedymonkey.aetheris.terrain.TerrainStreamer;
import com.mojang.blaze3d.shaders.FogShape;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.pipeline.RenderTarget;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.phys.Vec3;
import net.minecraft.core.SectionPos;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterGuiLayersEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.common.NeoForge;

/**
 * Where the game's events and the mod's mixins reach the engine. Everything here runs on the render thread, and does
 * nothing beyond asking the {@link EngineController}, which does nothing while the engine is off.
 */
public final class AetherisClient {
	/** -Daetheris.devScreenshots and -Daetheris.devTraced, read once: neither changes while the game runs (review TD3). */
	private static final boolean DEV_SCREENSHOTS = Boolean.getBoolean("aetheris.devScreenshots"), DEV_TRACED = Boolean.getBoolean("aetheris.devTraced");

	public static final String MOD_ID = "aetheris";

	private static EngineController controller;
	/** How far the eye has closed against glare, eased from frame to frame (RendererSettings.glareAdapt). */
	private static float glareAdapt = 1;
	/** Where each frame's time goes, measured whoever is rendering. */
	private static final FrameSegments SEGMENTS = new FrameSegments();

	public static FrameSegments segments() {
		return SEGMENTS;
	}

	private AetherisClient() {}

	/** Called once, as the mod is constructed. */
	/** Whether Veil's lights are lit by the engine (off: Veil draws them; see the frame, Veil's lights). */
	private static final boolean VEIL_LIGHTS_IN = Boolean.getBoolean("aetheris.veilLights");

	public static void install(IEventBus modBus) {
		controller = new EngineController(new McHost(), AetherisConfig::settings);
		// the versions of the mods whose insides the engine reads, said once, with a warning for any not tested (review TD19)
		TestedVersions.logInstalled();
		// the engine's own Flywheel backend, registered with Flywheel's own as mods are constructed (only with Flywheel there)
		FlywheelFeed.register();
		modBus.addListener(KeyPresses::register);
		modBus.addListener(McPbrAtlases::onStitched);
		// (armour's glow is made from its textures, which may have changed with the packs: ArmourGlow)
		modBus.addListener((net.neoforged.neoforge.client.event.TextureAtlasStitchedEvent event) -> ArmourGlow.forget());
		// (where the block atlas's textures lie, for the ray tracer's opacity micromaps: AtlasRegionCapture)
		modBus.addListener(AtlasRegionCapture::onStitched);
		// the engine's own specular maps, a resource pack inside the mod (integration.material.BuiltInPbr)
		modBus.addListener(com.comedymonkey.aetheris.integration.material.BuiltInPbr::register);
		// the mod's torches, whose flames give off light (BuiltInTorches)
		modBus.addListener(BuiltInTorches::register);
		modBus.addListener(DrownedGlow::onAddLayers);
		// lights other mods say a creature carries or wears (OtherModLights: a lamp on a backpack)
		modBus.addListener(OtherModLights::take);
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
		// (what the client's textures' palette entries stand for is kept by name, its own server's tiles' too, so that stored
		// far terrain takes the colours of another resource pack; when those change, what is drawn from it is drawn again)
		com.comedymonkey.aetheris.integration.far.FarWiring.names(com.comedymonkey.aetheris.integration.far.capture.client.ClientFarCapture.names());
		com.comedymonkey.aetheris.integration.far.capture.client.ClientFarCapture.onStoredRecoloured(() -> farRecolours++);
		modBus.addListener((RegisterGuiLayersEvent event) ->
			event.registerAboveAll(ResourceLocation.fromNamespaceAndPath(MOD_ID, "overlay"), new DebugOverlay(controller)));
		NeoForge.EVENT_BUS.addListener((RenderFrameEvent.Pre event) -> {
			SEGMENTS.mark(FrameSegments.FRAME_START, System.nanoTime());
			// (for saying what the game was doing if it stops drawing: HangWatch)
			HangWatch.frame();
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
			VeilCalls.stencil(controller);
			WholeFrame.flow(WholeFrame.BEFORE_WORLD);
		});
		NeoForge.EVENT_BUS.addListener((RenderFrameEvent.Post event) -> {
			SEGMENTS.mark(FrameSegments.FRAME_END, System.nanoTime());
			WholeFrame.flow(WholeFrame.FRAME_END);
			VeilCalls.run(() -> com.comedymonkey.aetheris.compat.veil.VeilLights.close());
			// (should the frame have been cut short between the world and the hand, the main target is never left lent)
			RenderSize.end(Minecraft.getInstance());
			controller.frameEnd();
			DevHooks.HOOKS.afterFrame(controller);
			WholeFrame.flow(WholeFrame.GAME_BLIT);
		});
		NeoForge.EVENT_BUS.addListener(AetherisClient::tick);
		NeoForge.EVENT_BUS.addListener(GameFog::colour);
		NeoForge.EVENT_BUS.addListener(GameFog::distance);
		com.comedymonkey.aetheris.integration.menus.Menus.setUp();
		NeoForge.EVENT_BUS.addListener(com.comedymonkey.aetheris.integration.menus.Menus::onOpening);
		NeoForge.EVENT_BUS.addListener(com.comedymonkey.aetheris.integration.menus.Menus::onRender);
		NeoForge.EVENT_BUS.addListener(net.neoforged.bus.api.EventPriority.LOWEST, com.comedymonkey.aetheris.integration.menus.Menus::onInitPost);
		NeoForge.EVENT_BUS.addListener(com.comedymonkey.aetheris.integration.menus.LastPlayed::onLoggingIn);
		// the HUD's messages: an advancement's toast taken for a ribbon (integration.hud.Ribbons)
		NeoForge.EVENT_BUS.addListener(com.comedymonkey.aetheris.integration.hud.Ribbons::onToastAdd);
		DevHooks.HOOKS.registerListeners();
		NeoForge.EVENT_BUS.addListener(com.comedymonkey.aetheris.integration.settings.SuggestionScreen::onTitleInit);
		NeoForge.EVENT_BUS.addListener(TerrainChanges::chunkLoaded);
		NeoForge.EVENT_BUS.addListener(TerrainChanges::chunkUnloaded);
		NeoForge.EVENT_BUS.addListener(CollectorHint::loggedIn);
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

	/** Upscaling's memory for the session: the frame's jitter, DLSS, and where the temporal upscaler last saw the camera. */
	private static final Upscaling UPSCALING = new Upscaling();

	/**
	 * From the mixin, just before the game makes the world's projection the frame's: the world's render size and this
	 * frame's jitter are set (Upscaling.sizeAndJitter).
	 */
	public static void worldProjection(Matrix4f projection) {
		WholeFrame.enter(WholeFrame.RENDER_SIZE);
		try {
			UPSCALING.sizeAndJitter(controller, projection);
		} finally {
			WholeFrame.leave(WholeFrame.RENDER_SIZE);
		}
	}

	/** Why DLSS is not in use though asked for, for the settings screen and the report; null when there is nothing to say. */
	public static String dlssRefused() {
		return UPSCALING.dlssRefused();
	}

	/**
	 * From the mixin: the world is drawn, the hand and the entity outlines too, and the interface is next. The main target is
	 * given back its own textures if it had lent itself the render-size ones, and the world is brought up to the
	 * window's size into the main target's own colour (Upscaling.bringUp); then motion blur, the portal crossing and frame
	 * generation are given the frame, in that order.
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
		UPSCALING.notBroughtUp();
		Engine engine = controller == null ? null : controller.engine();
		if (engine == null || mc.level == null || !controller.drawsTerrain()) {
			// (the portal crossing forgets its player and lets go of what it held)
			PortalCrossing.standAside(engine);
			return;
		}
		// (with the float scene, in a frame that took it, brought up into a picture in floats, not the main target's colour:
		// review SH15, Upscaling.bringUp)
		GpuTexture finished = UPSCALING.bringUp(controller, engine, mc, main, lent, source, depth);
		// motion blur, at the window's size, after the upscaler and before frame generation is given the frame (only while
		// it is on; it puts back what it touches): on that picture in floats where there is one, or from it into another
		WholeFrame.enter(WholeFrame.MOTION_BLUR);
		try {
			finished = MotionBlurring.worldFinished(engine, main.getColorTextureId(), main.width, main.height, finished);
		} catch (RuntimeException | Error e) {
			controller.fail("drawing motion blur", e);
		}
		WholeFrame.leave(WholeFrame.MOTION_BLUR);
		// the picture in floats cut to the main target's colour, once, with the screen's grain, before the portal crossing and
		// frame generation, which take the frame from there as before
		if (finished != null) {
			try {
				engine.upscaler().quantise(finished, main.getColorTextureId());
			} catch (RuntimeException | Error e) {
				controller.fail("cutting the float scene to the window's colour", e);
				return;
			}
		}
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
				UPSCALING.clipX(), UPSCALING.clipY());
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

	/** The state of upscaling in words, for the dev report (Upscaling.state). */
	public static String upscalingState() {
		return UPSCALING.state(controller == null ? null : controller.engine());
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
		TerrainChanges.readGridFor(Minecraft.getInstance().level);
		if (controller != null && controller.isActive())
			controller.levelStart();
		// with the engine off, Veil draws all its lights as it always does
		else
			VeilCalls.run(() -> com.comedymonkey.aetheris.compat.veil.VeilLights.stop());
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
				// and the things the relighting of what others drew treats apart: in a lamp's block, on water
				EntityLightBoxes.update(mc, renderer, partial, cameraX, cameraY, cameraZ);
				WholeFrame.leave(WholeFrame.CREATURE_LIGHTS);
				// the Nether's heat volume's seeds, found in the world a section at a time while its atmosphere is drawn (work
				// list O4, N2); nothing otherwise
				NetherHeatScan.frame(mc, renderer, cameraX, cameraY, cameraZ);
				// what touches the water round the camera: the ripples' field and splashes (batch 3 of the water's work)
				// (and the swell of still water, which boats and floating items ride as they are drawn)
				com.comedymonkey.aetheris.integration.terrain.WaterSwell.frame(mc, renderer);
				com.comedymonkey.aetheris.integration.terrain.WaterContact.frame(mc, renderer, cameraX, cameraY, cameraZ,
					AetherisConfig.WATER_RIPPLE_SIMULATION.get() && AetherisConfig.WATER_RIPPLES.get(), AetherisConfig.WATER_ENTITY_SPLASHES.get(),
					AetherisConfig.WATER_ITEMS_SIT.get());
				// and where waterfalls land: their foam on the water (which needs the flow and the waves, as living water's parts
				// do), and their spray and mist thrown up from it
				WholeFrame.enter(WholeFrame.WATERFALLS);
				com.comedymonkey.aetheris.integration.terrain.WaterfallSpray.frame(mc, renderer, cameraX, cameraY, cameraZ, AetherisConfig.WATERFALL_SPRAY.get(),
					AetherisConfig.WATERFALL_FOAM.get() && AetherisConfig.WATER_FLOW.get() && AetherisConfig.WATER_RIPPLES.get(),
					AetherisConfig.WATERFALL_MIST.get());
				WholeFrame.leave(WholeFrame.WATERFALLS);
				// and its tall lava falls, as landmarks (N4)
				NetherFalls.frame(mc, renderer, cameraX, cameraY, cameraZ);
				// Lights other mods make through Veil, as they are this frame (their flicker and warm-up with them). The
				// engine chooses among them with its own lights in the solid pass that follows. Off, and no longer a setting
				// (the owner's decision of 2026-12-02): in the engine's lighting Flight Goggles Compat's lamps stopped short at
				// a block's edge a few blocks away, where Veil drawing them itself fades them smoothly (work list LMP21);
				// -Daetheris.veilLights=true brings them in again, to work on that.
				WholeFrame.enter(WholeFrame.VEIL_LIGHTS);
				VeilCalls.run(() -> com.comedymonkey.aetheris.compat.veil.VeilLights.push(renderer, VEIL_LIGHTS_IN, 1.0));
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
			VeilCalls.run(() -> com.comedymonkey.aetheris.compat.veil.VeilLights.terrainDrawn(renderer));
		WholeFrame.leave(part);
	}

	/** How far the game's own light from the sky is from its night level (0) to its day level (1); 0 where there is no sky. */
	static float daylight(Minecraft mc, float partial) {
		return mc.level.dimensionType().hasSkyLight() ? Math.min(1, Math.max(0, (mc.level.getSkyDarken(partial) - 0.2f) / 0.8f)) : 0;
	}

	/**
	 * The clock moving effects are timed by (water, clouds, flicker), in ticks: the game's, or held still at
	 * -Daetheris.devClock ticks for stills that can be compared from one run to another (tools/bench/check.ps1). The frame's
	 * seconds (uTime.x) are this, wrapped to 3600 ticks, over 20; what moves with the water on the game's side (WaterSwell)
	 * reads it too.
	 */
	public static double clock(Minecraft mc, float partial) {
		long heldClock = Long.getLong("aetheris.devClock", -1L);
		return heldClock >= 0 ? heldClock : mc.level.getGameTime() + (double) partial;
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
		boolean fresh = skyFrame == null || !skyFrame.isOf(frame, mc.level);
		if (fresh) {
			// (the End's storm moved on and its bolt found, before the sky is read: work list O6, EndLook)
			EndLook.frame(mc, renderer, partial);
			skyFrame = SkyFrame.read(mc, frame, partial);
		}
		float[] light = skyFrame.light(), sun = skyFrame.sun();
		float eclipse = skyFrame.eclipse(), daylight = skyFrame.daylight();
		Vec3 sky = skyFrame.colour();
		// The player's settings are given to the renderer once a frame, before its first pass. Given again before each
		// pass, a setting that changed between two passes of one frame (the config file is reloaded on another thread)
		// could close a shadow map that the later pass still meant to read.
		if (fresh)
			settings(mc, renderer, sun, true);
		// (before every pass: a panoramic screenshot draws the world six times over within one frame, and no pass of it takes
		// the float scene, TerrainRenderer.SCENE_FLOAT)
		renderer.setPanoramic(mc.gameRenderer.isPanoramicMode());
		// the shift this projection carries: this frame's, when it is the projection the shift was put into
		boolean shifted = UPSCALING.shifted(projection);
		// the clock moving effects are timed by (water, clouds, flicker)
		double clock = clock(mc, partial);
		return new TerrainRenderer.View(new Matrix4f(projection).mul(modelView), cameraX, cameraY, cameraZ,
			main.width, main.height, main.getDepthTextureId(), main.getColorTextureId(), mc.getTextureManager().getTexture(InventoryMenu.BLOCK_ATLAS).getId(), RenderSystem.getShaderTexture(2),
			fog[0], fog[1], fog[2], fog[3], RenderSystem.getShaderFogStart(), RenderSystem.getShaderFogEnd(),
			RenderSystem.getShaderFogShape() == FogShape.CYLINDER, mc.level.effects().constantAmbientLight(), light[0], light[1], light[2],
			light[3], light[4], light[5], (float) (clock % 3600) / 20f, (float) sky.x, (float) sky.y, (float) sky.z,
			daylight, projection.m22(), projection.m32(), sun[0], sun[1], sun[2], mc.level.getStarBrightness(partial), mc.level.getMoonPhase(),
			SkyLight.aurora(mc.level, partial, daylight), cloudsWanted(mc) ? mc.level.effects().getCloudHeight() - (float) cameraY : Float.NaN,
			(float) (clock * 0.03 % 4096), 0.49f + 0.36f * mc.level.getRainLevel(partial), eclipse,
			shifted ? UPSCALING.clipX() : 0, shifted ? UPSCALING.clipY() : 0, shifted ? UPSCALING.phase() : 0, shifted ? UPSCALING.phases() : 0);
	}

	private static com.comedymonkey.aetheris.far.FarTileSource farSource;
	private static com.comedymonkey.aetheris.integration.far.net.FarClientLink farLink;
	/** Counts the times the link has changed what it reads from; part of the number that tells the renderer one world from another. */
	private static volatile int farSwitches;
	/** How often the colours stored far terrain is given have changed, and how many of those the renderer has been told of. */
	private static volatile int farRecolours;
	private static int farRecoloursTold;
	/**
	 * How far from the camera far terrain's columns are one block wide when {@code -Daetheris.farDetail} chooses it, for
	 * trying other distances (read every frame, so the dev remote's "prop" changes it while the game runs); 0 leaves it to
	 * the setting (AetherisConfig.FAR_DETAIL). Each coarser level reaches twice as far as the one before, so a shorter
	 * distance draws coarser columns nearer: about a quarter of the quads for half the distance.
	 */
	private static int farDetail() {
		Integer asked = Integer.getInteger("aetheris.farDetail");
		return asked == null ? 0 : Math.max(16, asked);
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

	/** For development: one line of what the client has asked the server for and received. */
	static String farLinkStats() {
		return farLink == null ? "none" : farLink.stats();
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

	/** The sky as it was read for the last frame drawn, and in which world (SkyFrame); null before the first and after a change of world. */
	private static SkyFrame skyFrame;
	private static long glareAt;

	private static boolean tookFabulous;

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
		// far water as see-through as the water texture near water is drawn with
		renderer.setWaterOpacity(com.comedymonkey.aetheris.integration.far.capture.client.ClientFarCapture.waterOpacity());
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
		// the game's light where the eye is, for the light lamps give the air (of a lamp out of view, whether it could be
		// lighting the air round the eye at all)
		net.minecraft.core.BlockPos eyeAt = eye.getBlockPosition();
		// The settings, with what the game says about the moment, go to the renderer as one record (AetherisConfig reads
		// each setting it takes from the config; review INT-14).
		com.comedymonkey.aetheris.terrain.RendererSettings settings = AetherisConfig.rendererSettings(AetherisConfig.LOADED,
			new AetherisConfig.Moment(FrameGenerating.wanted(), farSource(), mc.level.dimensionType().hasSkyLight(),
				System.identityHashCode(mc.level) * 31 + farSwitches, mc.options.getEffectiveRenderDistance(), farDetail(), glareAdapt, submerged, depth, covered,
				mc.level.getBrightness(net.minecraft.world.level.LightLayer.BLOCK, eyeAt), mc.level.getBrightness(net.minecraft.world.level.LightLayer.SKY, eyeAt),
				() -> heldLight(mc), NetherLook.inNether(mc), NetherLook.nightVision(mc), EndLook.inEnd(mc)));
		farLimit = settings.farOn() ? settings.farReach() * 16 + 64 : 0;
		// in singleplayer, the ground out to there that nobody has visited is asked for (a server with players over a
		// network does that from their requests)
		com.comedymonkey.aetheris.integration.far.FarFrontier.reach(settings.farOn() ? settings.farReach() : 0);
		renderer.apply(settings);
		// (glass's mirrored rays are the tracer's, which reads them where it is drawn: told here, as the renderer is)
		com.comedymonkey.aetheris.terrain.GlassMirrors.set(AetherisConfig.GLASS_MIRRORS.get());
		// (and how the rays' answers are steadied, which the rays pick up at the start of the next frame)
		com.comedymonkey.aetheris.terrain.SharedSteadying.set(AetherisConfig.DENOISER.get() == 1);
		if (farRecolours != farRecoloursTold) {
			farRecoloursTold = farRecolours;
			renderer.farEveryTileChanged();
		}
		// (the player is told when Aetheris goes from one of its two modes to the other)
		McHost.modeDrawing(AetherisConfig.vulkan());
		// traced shadows: made when switched on, closed when switched off (the renderer closes what it is given)
		boolean traced = AetherisConfig.vulkan() && (AetherisConfig.TRACED_SHADOWS.get() || DEV_TRACED) && AetherisConfig.SHADOWS.get() && AetherisConfig.ENGINE_LIGHTING.get();
		com.comedymonkey.aetheris.terrain.SunTracer tracerBefore = renderer.sunTracer();
		// (the driver's compiled pipeline is kept in the game's folder, so a restart does not compile it again; and the new
		// tracer is given to the renderer as it is made, so that a failure there counts as its failing to start)
		com.comedymonkey.aetheris.terrain.SunTracer tracer = tracerSwitch.next(traced, tracerBefore, () -> {
			com.comedymonkey.aetheris.terrain.SunTracer made = com.comedymonkey.aetheris.trace.TracedSun.create(controller.engine().device(),
				mc.gameDirectory.toPath().resolve(MOD_ID).resolve("vulkan-pipeline-cache.bin"));
			renderer.setSunTracer(made);
			return made;
		});
		renderer.setSunTracer(tracer);
		if (tracer != null && tracer != tracerBefore) {
			// (the captures notice the new tracer themselves, and let go of what they took for the last)
			capturesMade = true;
			LOGGER.info("Traced shadows are on");
		} else if (fresh && DEV_SCREENSHOTS && tracer != null && ++tracedShadowsFrames % 600 == 0) {
			LOGGER.info("{}", renderer.sunTracer().stats());
		}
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
		// (the ordinary kind; or the End's, which the engine draws in the End with its atmosphere: EndLook.drawsSky)
		net.minecraft.client.renderer.DimensionSpecialEffects.SkyType type = mc.level.effects().skyType();
		if (!AetherisConfig.SKY.get() || !AetherisConfig.ENGINE_LIGHTING.get()
			|| type != net.minecraft.client.renderer.DimensionSpecialEffects.SkyType.NORMAL
				&& !(type == net.minecraft.client.renderer.DimensionSpecialEffects.SkyType.END && EndLook.drawsSky(mc))) {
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

	/** The engine's terrain streamer, or null while the engine is off. */
	private static TerrainStreamer terrain() {
		Engine engine = controller == null ? null : controller.engine();
		return engine == null ? null : engine.terrain();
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

	/**
	 * The light the player is carrying: the brighter of what is in either hand, taken as the light the thing would give
	 * if it were set down as a block, glowing armour, and what other mods say the player wears (OtherModLights).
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
		// (armour worn whose texture glows gives light too, from no hand: GlowLights)
		for (net.minecraft.world.item.ItemStack worn : mc.player.getArmorSlots()) {
			float[] glow = GlowLights.of(worn);
			if (glow != null && (best == null || glow[0] > best[0]))
				best = new float[] {glow[0], glow[1], glow[2], glow[3], 0};
		}
		// (and a light another mod says the player wears, also from no hand: OtherModLights). A light held in a hand wins
		// over it whatever its level: a torch taken in hand is meant to light the way, so its warm light shows, not the
		// worn lamp's
		float[] other = OtherModLights.of(mc.player);
		boolean worn = false;
		if (other != null && (best == null || other[0] > best[0])) {
			best = new float[] {other[0], other[1], other[2], other[3], 0};
			worn = true;
		}
		for (net.minecraft.world.InteractionHand hand : net.minecraft.world.InteractionHand.values()) {
			if (!(mc.player.getItemInHand(hand).getItem() instanceof net.minecraft.world.item.BlockItem item)) {
				// an item whose texture glows (a weapon, a tool) is a light carried on that side, as a lantern is
				float[] glow = GlowLights.of(mc.player.getItemInHand(hand));
				if (glow != null) {
					sides |= (hand == net.minecraft.world.InteractionHand.MAIN_HAND) == rightHanded ? 1 : 2;
					if (best == null || worn || glow[0] > best[0]) {
						best = new float[] {glow[0], glow[1], glow[2], glow[3], 0};
						worn = false;
					}
				}
				continue;
			}
			net.minecraft.world.level.block.state.BlockState state = item.getBlock().defaultBlockState();
			int emission = state.getLightEmission(net.minecraft.world.level.EmptyBlockGetter.INSTANCE, net.minecraft.core.BlockPos.ZERO);
			if (emission > 0) {
				int side = (hand == net.minecraft.world.InteractionHand.MAIN_HAND) == rightHanded ? 1 : 2;
				sides |= side;
				// a torch burns with a flame (a redstone torch only glows); painted over the hand only where the torch has no
				// flame of its own (the mod's torches, BuiltInTorches, have one: the game's torch and soul torch)
				if (item.getBlock() instanceof net.minecraft.world.level.block.BaseTorchBlock && !(item.getBlock() instanceof net.minecraft.world.level.block.RedstoneTorchBlock)
					&& !(ownFlame(item.getBlock()) && BuiltInTorches.inUse(mc)))
					sides |= side << 2;
			}
			if (emission > 0 && (best == null || worn || emission > best[0])) {
				float[] colour = com.comedymonkey.aetheris.integration.terrain.McTerrainSource.lightColour(state);
				best = new float[] {emission, colour[0], colour[1], colour[2], 0};
				worn = false;
			}
		}
		if (best != null)
			best[4] = sides;
		return best;
	}

	/** Whether the mod's torches (BuiltInTorches) give this torch a modelled flame of its own. */
	private static boolean ownFlame(net.minecraft.world.level.block.Block block) {
		return block == net.minecraft.world.level.block.Blocks.TORCH || block == net.minecraft.world.level.block.Blocks.SOUL_TORCH;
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
		skyFrame = null;
		UPSCALING.levelChanged();
		TerrainChanges.levelChanged();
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

	private static void tick(ClientTickEvent.Post event) {
		// (a switched setting for moving structures or Flywheel rebuilds the game's chunks: MovingStructureFeed)
		MovingStructureFeed.tick(Minecraft.getInstance());
		// (and what comes off Nether portals, while the engine draws: the look's part of them that is not a shader)
		TerrainStreamer lit = terrain();
		if (lit != null && controller.drawsTerrain()) {
			RiftParticles.tick(Minecraft.getInstance(), lit);
			VoidParticles.tick(Minecraft.getInstance(), lit);
			// (and the Nether's, while its atmosphere is drawn: work list O4, N6)
			NetherParticles.tick(Minecraft.getInstance(), lit);
			// (and whether the End's dragon is dead, for its storm's mood, and what drifts in its air: work list O6, EndLook)
			EndLook.tick(Minecraft.getInstance());
		}
		// (living water's switches, which the mesher writes into the water: a change meshes the world again)
		if (com.comedymonkey.aetheris.integration.terrain.LivingWater.set(AetherisConfig.WATER_FLOW.get(), AetherisConfig.WATER_TURBULENCE.get(),
			AetherisConfig.WATERFALL_SURFACES.get(), AetherisConfig.WATER_FLOW_REFRACTION.get(), AetherisConfig.WATER_FLOW_HIGHLIGHTS.get(),
			AetherisConfig.WATER_IMPACTS.get(), AetherisConfig.WATER_FOAM.get())
			&& Minecraft.getInstance().level != null)
			Minecraft.getInstance().levelRenderer.allChanged();
		// (and the lights that blocks with glowing textures cast, which the mesher records with the terrain's own: a change
		// of the switch, or of what the textures give, meshes the world again)
		if (com.comedymonkey.aetheris.integration.terrain.TextureLights.set(AetherisConfig.textureLights() && AetherisConfig.LIGHT_SOURCES.get())
			&& Minecraft.getInstance().level != null)
			Minecraft.getInstance().levelRenderer.allChanged();
		KeyPresses.consume(controller);
	}
}
