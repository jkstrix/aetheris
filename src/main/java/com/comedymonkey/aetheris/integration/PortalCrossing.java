package com.comedymonkey.aetheris.integration;

import java.util.Locale;

import com.comedymonkey.aetheris.core.Engine;
import com.comedymonkey.aetheris.core.EngineController;
import com.comedymonkey.aetheris.crossing.Crossing;
import com.comedymonkey.aetheris.crossing.CrossingOverrides;
import com.comedymonkey.aetheris.crossing.CrossingPass;
import com.comedymonkey.aetheris.crossing.CrossingStrength;
import com.comedymonkey.aetheris.terrain.TerrainRenderer;

import com.mojang.blaze3d.pipeline.RenderTarget;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ReceivingLevelScreen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.effect.MobEffects;

/**
 * Where the Portal Crossing meets the game (docs/phases/16-the-portal-crossing.md); crossing.Crossing decides, frame by
 * frame, and crossing.CrossingPass draws.
 * <ul>
 * <li>The game's wobble ({@link #wobble}, from mixin.GameRendererMixin), its purple overlay ({@link #hidesPortalOverlay},
 * mixin.GuiMixin) and its purple loading screen between the worlds ({@link #coversLoadingScreen},
 * mixin.ReceivingLevelScreenMixin) give way while the crossing replaces them: the setting and the look on, the engine
 * drawing the picture, a player without the Confusion effect.</li>
 * <li>Once the world has been brought up to the window's size, after motion blur and before frame generation is given
 * the frame and before the interface ({@link #worldFinished}): the crossing itself, over the world and the hand.</li>
 * </ul>
 * With the setting off, the look off or the engine off, every one of those hooks leaves the game exactly as it was and
 * nothing is drawn, made or read. Render thread only.
 */
public final class PortalCrossing {
	private static final Crossing CROSSING = new Crossing();
	/** The engine's frame in which the crossing was drawn as all tear (between the worlds), for the loading screen. */
	private static long allTearFrame = Long.MIN_VALUE;

	private PortalCrossing() {}

	/** Whether the player has the setting and the look on (the engine and the player are asked separately). */
	static boolean wanted() {
		return AetherisConfig.SPEC.isLoaded() && AetherisConfig.PORTAL_CROSSING.get() && AetherisConfig.LOOK.get() > 0;
	}

	private static Crossing.Conditions conditions(Engine engine) {
		EngineController controller = AetherisClient.controller();
		boolean draws = engine != null && controller != null && controller.drawsTerrain();
		// (the picture as the player sees it: not a debug layer in its place, nor a panoramic screenshot's six views)
		return new Crossing.Conditions(AetherisConfig.SPEC.isLoaded() && AetherisConfig.PORTAL_CROSSING.get(), AetherisConfig.SPEC.isLoaded() && AetherisConfig.LOOK.get() > 0,
			draws, draws && engine.terrainRenderer().debugLayer() == TerrainRenderer.DebugLayer.NONE && !Minecraft.getInstance().gameRenderer.isPanoramicMode());
	}

	/** Whether the game's own effects of a portal give way to the crossing this frame. */
	private static boolean replacesGame() {
		if (!wanted())
			return false;
		EngineController controller = AetherisClient.controller();
		Minecraft mc = Minecraft.getInstance();
		LocalPlayer player = mc.player;
		return Crossing.replacesGame(conditions(controller == null ? null : controller.engine()), player != null && mc.level != null,
			player != null && player.hasEffect(MobEffects.CONFUSION));
	}

	/**
	 * From the mixin: the game's strength for its wobble, as it interpolated it (GameRenderer.renderLevel). While the
	 * crossing replaces it, nothing: the projection is not warped. Otherwise exactly what the game worked out.
	 */
	public static float wobble(float strength) {
		return strength > 0 && replacesGame() ? 0 : strength;
	}

	/** From the mixin: whether the game's purple overlay is left out (Gui.renderPortalOverlay). */
	public static boolean hidesPortalOverlay() {
		return replacesGame();
	}

	/**
	 * From the mixin: whether the Nether portal's loading screen leaves out its purple background, the crossing having
	 * been drawn this frame as all tear beneath it. When it was not (it failed, or anything else), the screen is the
	 * game's own.
	 */
	public static boolean coversLoadingScreen() {
		EngineController controller = AetherisClient.controller();
		Engine engine = controller == null ? null : controller.engine();
		return engine != null && allTearFrame == engine.frames() && engine.crossing().drawnIn(engine.frames()) && replacesGame();
	}

	/**
	 * From the mixin, as the Nether portal's loading screen is about to draw its background: {@link #coversLoadingScreen},
	 * and besides, in a frame in which the world was not drawn, the crossing drawn now beneath the screen. The game draws
	 * one such frame as it switches worlds (Minecraft.setLevel's forced tick renders with the world left out), so the
	 * crossing had not been drawn beneath the screen and the purple flashed through. While the conditions hold, the
	 * crossing is worked out and drawn now into the main target; the player having a portal's strength, it is held all tear
	 * (CrossingStrength: the old player is still the game's then, and the loading screen with a strength is between the
	 * worlds) and the background is left out. Otherwise (no strength, another kind of crossing) nothing is drawn and the
	 * screen is the game's own.
	 */
	public static boolean coverLoadingScreen() {
		if (coversLoadingScreen())
			return true;
		EngineController controller = AetherisClient.controller();
		Engine engine = controller == null ? null : controller.engine();
		Minecraft mc = Minecraft.getInstance();
		if (engine == null || mc.level == null || !controller.drawsTerrain() || engine.crossing().drawnIn(engine.frames()) || !replacesGame())
			return false;
		RenderTarget main = mc.getMainRenderTarget();
		try {
			worldFinished(engine, main.getColorTextureId(), main.width, main.height);
		} catch (RuntimeException | Error e) {
			controller.fail("drawing the portal crossing beneath the loading screen", e);
			return false;
		}
		return coversLoadingScreen();
	}

	/**
	 * The world is drawn and brought up to the window's size, motion blur is done, and the interface is next: the crossing,
	 * into the main target's own colour.
	 */
	static void worldFinished(Engine engine, long colourHandle, int width, int height) {
		CrossingPass pass = engine.crossing();
		Minecraft mc = Minecraft.getInstance();
		LocalPlayer player = mc.player;
		Crossing.Conditions conditions = conditions(engine);
		Crossing.Player who = player == null || mc.level == null ? null
			: new Crossing.Player(player, player.hasEffect(MobEffects.CONFUSION), player.oSpinningEffectIntensity, player.spinningEffectIntensity, player.tickCount);
		// (the partial tick as GameRenderer.renderLevel asks it for the wobble: held while the game is paused)
		float partial = mc.getTimer().getGameTimeDeltaPartialTick(true);
		// the game's time, and the time the portal's own look is drawn at (AetherisClient.view: wrapping at 180 seconds)
		float lookPartial = mc.getTimer().getGameTimeDeltaPartialTick(false);
		long gameTime = mc.level == null ? 0 : mc.level.getGameTime();
		pass.setTimed(AetherisConfig.showOverlay() || Boolean.getBoolean("aetheris.devScreenshots") || DevRemote.ENABLED);
		Crossing.Frame frame = new Crossing.Frame(conditions, who, partial, mc.screen instanceof ReceivingLevelScreen, (gameTime + (double) partial) / 20.0,
			(gameTime % 3600 + lookPartial) / 20f, mc.options.screenEffectScale().get().floatValue(), mc.options.hideLightningFlash().get(),
			CrossingOverrides.read(System::getProperty), colourHandle, width, height, engine.frames());
		CrossingStrength.Moment moment = CROSSING.frame(frame, pass);
		allTearFrame = moment.phase() == CrossingStrength.Phase.BETWEEN && pass.drawnIn(engine.frames()) ? engine.frames() : Long.MIN_VALUE;
	}

	/** The engine is not drawing the world this frame: the crossing forgets what it knew and lets go of what it held. */
	static void standAside(Engine engine) {
		CROSSING.standAside(engine == null ? null : engine.crossing());
		allTearFrame = Long.MIN_VALUE;
	}

	/** Whether a crossing was drawn at the last frame. */
	static boolean underWay() {
		return CROSSING.moment().shown();
	}

	/** The state of the crossing in words, for the overlay's full report. */
	static String describe(Engine engine) {
		if (!AetherisConfig.SPEC.isLoaded() || !AetherisConfig.PORTAL_CROSSING.get())
			return "Portal crossing: off";
		if (AetherisConfig.LOOK.get() <= 0)
			return "Portal crossing: on, but the look is off, so the game's own";
		if (engine == null)
			return "Portal crossing: on, waiting for Aetheris to draw";
		CrossingStrength.Moment moment = CROSSING.moment();
		if (!moment.shown())
			return engine.crossing().made() ? "Portal crossing: on, none now (its programs kept a while)" : "Portal crossing: on, none now, nothing held";
		return String.format(Locale.ROOT, "Portal crossing: %s at %.3f; %d bolts; flash %.2f; %d flashes so far; GPU %.3f ms",
			moment.phase().name().toLowerCase(Locale.ROOT).replace('_', ' '), moment.strength(), CROSSING.timeline().bolts().size(),
			CROSSING.timeline().flashAmount(), CROSSING.timeline().flashesStarted(), engine.crossing().gpuMillis());
	}
}
