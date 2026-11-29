package com.comedymonkey.worldrender.integration;

import org.joml.Matrix4f;
import org.lwjgl.glfw.GLFW;

import com.comedymonkey.worldrender.core.ActivationBlocker;
import com.comedymonkey.worldrender.core.Engine;
import com.comedymonkey.worldrender.core.EngineController;
import com.comedymonkey.worldrender.diag.FrameSegments;
import com.comedymonkey.worldrender.integration.material.McPbrAtlases;
import com.comedymonkey.worldrender.scene.SectionKey;
import com.comedymonkey.worldrender.terrain.TerrainRenderer;
import com.comedymonkey.worldrender.terrain.TerrainStreamer;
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
public final class WorldRenderClient {
	public static final String MOD_ID = "worldrender";

	private static final KeyMapping TOGGLE_ENGINE = new KeyMapping("key.worldrender.toggle_engine", KeyConflictContext.IN_GAME,
		InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_F10, "key.categories.worldrender");
	private static final KeyMapping NEXT_LAYER = new KeyMapping("key.worldrender.next_layer", KeyConflictContext.IN_GAME,
		InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_F8, "key.categories.worldrender");
	private static final KeyMapping TOGGLE_LIGHTING = new KeyMapping("key.worldrender.toggle_lighting", KeyConflictContext.IN_GAME,
		InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_F7, "key.categories.worldrender");
	private static final KeyMapping TOGGLE_OVERLAY = new KeyMapping("key.worldrender.toggle_overlay", KeyConflictContext.IN_GAME,
		InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_F9, "key.categories.worldrender");

	private static EngineController controller;
	/** How far the eye has closed against glare, eased from frame to frame (TerrainRenderer.setGlareAdapt). */
	private static float glareAdapt = 1;
	/** Where each frame's time goes, measured whoever is rendering. */
	private static final FrameSegments SEGMENTS = new FrameSegments();

	public static FrameSegments segments() {
		return SEGMENTS;
	}

	private WorldRenderClient() {}

	/** Called once, as the mod is constructed. */
	public static void install(IEventBus modBus) {
		controller = new EngineController(new McHost(), WorldRenderConfig::settings);
		modBus.addListener((RegisterKeyMappingsEvent event) -> {
			event.register(TOGGLE_ENGINE);
			event.register(TOGGLE_OVERLAY);
			event.register(NEXT_LAYER);
			event.register(TOGGLE_LIGHTING);
		});
		modBus.addListener(McPbrAtlases::onStitched);
		modBus.addListener((RegisterGuiLayersEvent event) ->
			event.registerAboveAll(ResourceLocation.fromNamespaceAndPath(MOD_ID, "overlay"), new DebugOverlay(controller)));
		NeoForge.EVENT_BUS.addListener((RenderFrameEvent.Pre event) -> {
			SEGMENTS.mark(FrameSegments.FRAME_START, System.nanoTime());
			TerrainStreamer terrain = terrain();
			if (terrain != null) {
				Vec3 camera = Minecraft.getInstance().gameRenderer.getMainCamera().getPosition();
				terrain.setCamera(camera.x, camera.y, camera.z);
			}
			controller.frameStart(System.nanoTime());
		});
		NeoForge.EVENT_BUS.addListener((RenderFrameEvent.Post event) -> {
			SEGMENTS.mark(FrameSegments.FRAME_END, System.nanoTime());
			controller.frameEnd();
			DevScreenshots.afterFrame(controller);
		});
		NeoForge.EVENT_BUS.addListener(WorldRenderClient::keys);
		NeoForge.EVENT_BUS.addListener(WorldRenderClient::fogColour);
		NeoForge.EVENT_BUS.addListener(WorldRenderVideoScreen::onOpening);
		NeoForge.EVENT_BUS.addListener(WorldRenderClient::chunkLoaded);
		NeoForge.EVENT_BUS.addListener(WorldRenderClient::chunkUnloaded);
	}

	/** The engine's controller; null only before the mod is constructed. */
	public static EngineController controller() {
		return controller;
	}

	/** From the mixin: the game starts drawing the world. */
	public static void levelStart() {
		SEGMENTS.mark(FrameSegments.WORLD_START, System.nanoTime());
		if (controller != null && controller.isActive())
			controller.levelStart();
	}

	/** From the mixin: the game has drawn the world. */
	public static void levelEnd() {
		SEGMENTS.mark(FrameSegments.WORLD_END, System.nanoTime());
		if (controller != null && controller.isActive())
			controller.levelEnd();
	}

	/** From the mixin, on the game's chunk-building threads too: whether the engine draws terrain, so the game must not. */
	public static boolean drawsTerrain() {
		return controller != null && controller.drawsTerrain();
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
		TerrainRenderer.View view = view(mc, renderer, cameraX, cameraY, cameraZ, modelView, projection);
		float partial = mc.getTimer().getGameTimeDeltaPartialTick(false);
		// entities' shadows: the game draws them into the engine's map before the engine's own passes begin
		if (pass == TerrainRenderer.Pass.OPAQUE) {
			renderer.setEntityShadows(WorldRenderConfig.ENTITY_SHADOWS.get());
			TerrainRenderer.EntityShadowTarget target = renderer.beginEntityShadows(view);
			if (target != null)
				EntityShadows.draw(mc, target, target.reach(), partial, cameraX, cameraY, cameraZ);
		}
		controller.drawTerrain(pass, view);
	}

	/** How far the game's own light from the sky is from its night level (0) to its day level (1); 0 where there is no sky. */
	private static float daylight(Minecraft mc, float partial) {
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
		float[] light = SkyLight.of(mc.level, partial);
		// in an eclipse of the sun the sunlight goes as the sun is covered
		float eclipse = SkyLight.eclipse(mc.level);
		float left = 1 - 0.95f * SkyLight.sunCovered(eclipse);
		light[3] *= left;
		light[4] *= left;
		light[5] *= left;
		Vec3 sky = mc.level.getSkyColor(mc.gameRenderer.getMainCamera().getPosition(), partial);
		float[] sun = SkyLight.sun(mc.level, partial);
		float daylight = daylight(mc, partial);
		renderer.setPbrAtlases(McPbrAtlases.latest());
		renderer.setEngineLighting(WorldRenderConfig.ENGINE_LIGHTING.get());
		renderer.setShadows(WorldRenderConfig.SHADOWS.get(), WorldRenderConfig.SHADOW_DISTANCE.get(), WorldRenderConfig.shadowResolution());
		renderer.setRelightForeign(WorldRenderConfig.RELIGHT_ENTITIES.get());
		renderer.setWaterRipples(WorldRenderConfig.WATER_RIPPLES.get() ? 1 : 0);
		renderer.setReflections(WorldRenderConfig.REFLECTIONS.get());
		renderer.setClouds(WorldRenderConfig.CLOUDS.get());
		// The eye closes against glare: looking towards the sun the whole picture is made less bright, over about a second,
		// and opens again looking away. Only by day, and only while the engine draws the sky.
		org.joml.Vector3f look = mc.gameRenderer.getMainCamera().getLookVector();
		float[] sunWay = SkyLight.sun(mc.level, mc.getTimer().getGameTimeDeltaPartialTick(false));
		float facing = Math.max(0, look.x * sunWay[0] + look.y * sunWay[1] + look.z * sunWay[2]);
		float wanted = WorldRenderConfig.SKY.get() && sunWay[1] > -0.05f ? 1 - 0.30f * facing * facing * facing * facing * facing * facing : 1;
		glareAdapt += (wanted - glareAdapt) * 0.04f;
		renderer.setGlareAdapt(glareAdapt);
		renderer.setVolumetric(WorldRenderConfig.VOLUMETRIC.get() / 100f);
		renderer.setLightSources(WorldRenderConfig.LIGHT_SOURCES.get());
		renderer.setShadowedLights(WorldRenderConfig.LIGHT_SHADOWS.get());
		float[] held = WorldRenderConfig.HELD_LIGHTS.get() ? heldLight(mc) : null;
		if (held == null)
			renderer.setHeldLight(0, 1, 1, 1);
		else
			renderer.setHeldLight(held[0], held[1], held[2], held[3]);
		renderer.setRelief(WorldRenderConfig.PARALLAX.get() ? WorldRenderConfig.PARALLAX_DEPTH.get() / 100f : 0, WorldRenderConfig.PARALLAX_SHADOWS.get());
		return new TerrainRenderer.View(new Matrix4f(projection).mul(modelView), cameraX, cameraY, cameraZ,
			main.width, main.height, main.getDepthTextureId(), main.getColorTextureId(), mc.getTextureManager().getTexture(InventoryMenu.BLOCK_ATLAS).getId(), RenderSystem.getShaderTexture(2),
			fog[0], fog[1], fog[2], fog[3], RenderSystem.getShaderFogStart(), RenderSystem.getShaderFogEnd(),
			RenderSystem.getShaderFogShape() == FogShape.CYLINDER, mc.level.effects().constantAmbientLight(), light[0], light[1], light[2],
			light[3], light[4], light[5], (mc.level.getGameTime() % 3600 + partial) / 20f, (float) sky.x, (float) sky.y, (float) sky.z,
			daylight, projection.m22(), projection.m32(), sun[0], sun[1], sun[2], mc.level.getStarBrightness(partial), mc.level.getMoonPhase(),
			SkyLight.aurora(mc.level, partial, daylight), cloudsWanted(mc) ? mc.level.effects().getCloudHeight() - (float) cameraY : Float.NaN,
			(float) ((mc.level.getGameTime() + (double) partial) * 0.03 % 4096), 0.49f + 0.36f * mc.level.getRainLevel(partial), eclipse);
	}

	/** Whether clouds are wanted at all here: the dimension has them, and the player has not switched clouds off in the game. */
	private static boolean cloudsWanted(Minecraft mc) {
		return !Float.isNaN(mc.level.effects().getCloudHeight()) && mc.options.getCloudsType() != net.minecraft.client.CloudStatus.OFF;
	}

	/**
	 * From the mixin: whether the engine gives this entity a shadow of its true shape, so the game's round patch under it
	 * is not wanted. It does where the sun or moon can reach the entity: under a fairly open sky, in a dimension that has
	 * one, while the engine's entity shadows are on.
	 */
	public static boolean shadowsEntity(net.minecraft.world.entity.Entity entity) {
		Minecraft mc = Minecraft.getInstance();
		return controller != null && controller.drawsTerrain() && mc.level != null && WorldRenderConfig.ENTITY_SHADOWS.get()
			&& WorldRenderConfig.SHADOWS.get() && WorldRenderConfig.ENGINE_LIGHTING.get() && mc.level.dimensionType().hasSkyLight()
			&& mc.level.getBrightness(net.minecraft.world.level.LightLayer.SKY, entity.blockPosition()) >= 10;
	}

	/**
	 * From the mixin: whether the engine is drawing the clouds, so the game must not draw its own. The game's are drawn
	 * whenever the engine's are not, for whatever reason.
	 */
	public static boolean drawsClouds() {
		Minecraft mc = Minecraft.getInstance();
		return controller != null && controller.drawsTerrain() && mc.level != null && WorldRenderConfig.CLOUDS.get() && WorldRenderConfig.ENGINE_LIGHTING.get()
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
		if (!WorldRenderConfig.SKY.get() || !WorldRenderConfig.ENGINE_LIGHTING.get()
			|| mc.level.effects().skyType() != net.minecraft.client.renderer.DimensionSpecialEffects.SkyType.NORMAL) {
			renderer.skyNotDrawn();
			return false;
		}
		Vec3 camera = mc.gameRenderer.getMainCamera().getPosition();
		renderer.drawSky(view(mc, renderer, camera.x, camera.y, camera.z, modelView, projection));
		return true;
	}

	/**
	 * The fog colour the game is about to use. While the engine draws the sky, fog is the colour of that sky's horizon in
	 * the direction looked in, so that terrain, and what the game and other mods draw with the game's fog, fade into the
	 * sky that is actually there. Left alone under water, in lava and the like, where the game's colour is the fluid's.
	 */
	private static void fogColour(net.neoforged.neoforge.client.event.ViewportEvent.ComputeFogColor event) {
		Minecraft mc = Minecraft.getInstance();
		if (controller == null || !controller.drawsTerrain() || mc.level == null || !WorldRenderConfig.SKY.get() || !WorldRenderConfig.ENGINE_LIGHTING.get()
			|| mc.level.effects().skyType() != net.minecraft.client.renderer.DimensionSpecialEffects.SkyType.NORMAL
			|| event.getCamera().getFluidInCamera() != net.minecraft.world.level.material.FogType.NONE)
			return;
		float partial = (float) event.getPartialTick();
		float[] sun = SkyLight.sun(mc.level, partial);
		org.joml.Vector3f look = event.getCamera().getLookVector();
		float[] colour = com.comedymonkey.worldrender.core.SkyModel.horizon(sun[0], sun[1], sun[2], look.x, look.z, TerrainRenderer.exposure(daylight(mc, partial)));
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
		if (terrain != null && event.getLevel().isClientSide())
			announce(terrain, event.getChunk().getPos().x, event.getChunk().getPos().z, event.getChunk().getMinSection(), event.getChunk().getMaxSection());
	}

	private static void chunkUnloaded(ChunkEvent.Unload event) {
		TerrainStreamer terrain = terrain();
		if (terrain == null || !event.getLevel().isClientSide())
			return;
		ChunkPos pos = event.getChunk().getPos();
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
		if (engine != null && target == Minecraft.getInstance().getMainRenderTarget())
			engine.terrainRenderer().targetRemade();
	}

	/** From the mixin: the game has drawn the player's hand. */
	public static void handDrawn(net.minecraft.client.Camera camera) {
		Engine engine = controller == null ? null : controller.engine();
		Minecraft mc = Minecraft.getInstance();
		if (engine == null || mc.level == null || !controller.drawsTerrain())
			return;
		net.minecraft.core.BlockPos at = camera.getBlockPosition();
		engine.terrainRenderer().relightHand(mc.level.getBrightness(net.minecraft.world.level.LightLayer.BLOCK, at),
			mc.level.getBrightness(net.minecraft.world.level.LightLayer.SKY, at));
	}

	/**
	 * The light the player is carrying: the brighter of what is in either hand, taken as the light the thing would give
	 * if it were set down as a block.
	 *
	 * @return how far it reaches in blocks and its colour (red, green, blue), or null if neither hand holds a light
	 */
	private static float[] heldLight(Minecraft mc) {
		if (mc.player == null || mc.player.isSpectator())
			return null;
		float[] best = null;
		for (net.minecraft.world.InteractionHand hand : net.minecraft.world.InteractionHand.values()) {
			if (!(mc.player.getItemInHand(hand).getItem() instanceof net.minecraft.world.item.BlockItem item))
				continue;
			net.minecraft.world.level.block.state.BlockState state = item.getBlock().defaultBlockState();
			int emission = state.getLightEmission(net.minecraft.world.level.EmptyBlockGetter.INSTANCE, net.minecraft.core.BlockPos.ZERO);
			if (emission > 0 && (best == null || emission > best[0])) {
				float[] colour = com.comedymonkey.worldrender.integration.terrain.McTerrainSource.lightColour(state);
				best = new float[] {emission, colour[0], colour[1], colour[2]};
			}
		}
		return best;
	}

	/** From the mixin: a section's blocks or light changed. */
	public static void sectionChanged(int sectionX, int sectionY, int sectionZ) {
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

	/** From the mixin: the client's world was replaced or closed. */
	public static void levelChanged() {
		TerrainStreamer terrain = terrain();
		if (terrain != null)
			terrain.clear();
	}

	private static void keys(ClientTickEvent.Post event) {
		while (TOGGLE_LIGHTING.consumeClick()) {
			boolean on = !WorldRenderConfig.ENGINE_LIGHTING.get();
			WorldRenderConfig.ENGINE_LIGHTING.set(on);
			WorldRenderConfig.SPEC.save();
			Minecraft.getInstance().gui.setOverlayMessage(Component.translatable(on ? "worldrender.lighting.engine" : "worldrender.lighting.vanilla"), false);
		}
		while (NEXT_LAYER.consumeClick()) {
			Engine engine = controller.engine();
			if (engine == null)
				continue;
			TerrainRenderer.DebugLayer layer = engine.terrainRenderer().debugLayer().next();
			engine.terrainRenderer().setDebugLayer(layer);
			Minecraft.getInstance().gui.setOverlayMessage(Component.translatable("worldrender.layer", layer.description()), false);
		}
		while (TOGGLE_OVERLAY.consumeClick()) {
			String state = DebugOverlay.cycle();
			WorldRenderConfig.SPEC.save();
			Minecraft.getInstance().gui.setOverlayMessage(Component.translatable("worldrender.overlay", state), false);
		}
		while (TOGGLE_ENGINE.consumeClick()) {
			boolean on = !WorldRenderConfig.ENABLED.get();
			WorldRenderConfig.ENABLED.set(on);
			WorldRenderConfig.SPEC.save();
			// switching on with something in the way changes nothing the player can see, so say why
			if (on && !controller.blockers().isEmpty()) {
				ActivationBlocker blocker = controller.blockers().get(0);
				Minecraft mc = Minecraft.getInstance();
				SystemToast.addOrUpdate(mc.getToasts(), SystemToast.SystemToastId.PERIODIC_NOTIFICATION,
					Component.translatable("worldrender.toast.title"), Component.translatable("worldrender.toast.blocked", blocker.message()));
			}
		}
	}
}
