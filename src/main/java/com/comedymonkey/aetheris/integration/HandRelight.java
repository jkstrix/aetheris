package com.comedymonkey.aetheris.integration;

import com.comedymonkey.aetheris.core.Engine;
import com.comedymonkey.aetheris.core.EngineController;
import com.comedymonkey.aetheris.diag.WholeFrame;

import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.LightLayer;

/**
 * The player's hand, from the mixin (mixin.GameRendererMixin): the picture is kept before the game draws the hand, and
 * the hand is relit once it is drawn; motion blur and frame generation are told where the hands are. Taken out of
 * AetherisClient (review TD12). It keeps nothing of its own between calls. Render thread only.
 */
public final class HandRelight {
	private HandRelight() {}

	/** From the mixin: the game is about to draw the player's hand. */
	public static void toBeDrawn() {
		WholeFrame.enter(WholeFrame.BEFORE_HAND);
		try {
			beforeHand();
		} finally {
			WholeFrame.leave(WholeFrame.BEFORE_HAND);
		}
	}

	private static void beforeHand() {
		// Veil draws its lights again after the hand, on the hand alone; the engine does not light the hand with them
		VeilCalls.run(() -> com.comedymonkey.aetheris.compat.veil.VeilLights.close());
		EngineController controller = AetherisClient.controller();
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
	public static void handsDrawn(Camera camera) {
		WholeFrame.enter(WholeFrame.HAND);
		try {
			afterHands(camera);
		} finally {
			WholeFrame.leave(WholeFrame.HAND);
		}
	}

	private static void afterHands(Camera camera) {
		EngineController controller = AetherisClient.controller();
		Engine engine = controller == null ? null : controller.engine();
		if (engine == null || Minecraft.getInstance().level == null || !controller.drawsTerrain())
			return;
		// The hand is relit here, with only the hands drawn since the picture was kept, and not once the overlays are on
		// it too. The hand is found as whatever has changed since then, and under water the overlay changes every pixel
		// of the screen: the whole picture was then taken for the hand, and with a torch held its flame was drawn over
		// everything bright on that side of the screen (the owner, of a torch held under water: "they should cast light
		// but not look like everything is burning").
		drawn(camera);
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
	public static void finished(Camera camera) {
		WholeFrame.enter(WholeFrame.HAND);
		try {
			drawn(camera);
		} finally {
			WholeFrame.leave(WholeFrame.HAND);
			WholeFrame.flow(WholeFrame.GAME_AFTER_HAND);
		}
	}

	/** The game has drawn the player's hand. */
	private static void drawn(Camera camera) {
		EngineController controller = AetherisClient.controller();
		Engine engine = controller == null ? null : controller.engine();
		Minecraft mc = Minecraft.getInstance();
		if (engine == null || mc.level == null || !controller.drawsTerrain())
			return;
		// The game draws no hand with the interface hidden, in third person, or for a spectator, but still draws its
		// screen overlays here (the inside of water, of a block), and those can leave a depth over the whole screen: the
		// relight takes whatever has a depth for the hand, and would relight the entire picture.
		if (mc.options.hideGui || !mc.options.getCameraType().isFirstPerson() || mc.player == null || mc.player.isSpectator() || mc.player.isSleeping())
			return;
		BlockPos at = camera.getBlockPosition();
		try {
			// (the depth the hands were drawn into, as the main target names it now: its own, or with Veil its first-person
			// framebuffer's; imported afresh each frame and only forgotten on closing, as MotionBlurring.handsDrawn has it)
			com.comedymonkey.aetheris.gfx.api.GpuTexture depth = engine.device().importTexture("the hand's depth", mc.getMainRenderTarget().getDepthTextureId());
			try {
				engine.terrainRenderer().relightHand(mc.level.getBrightness(LightLayer.BLOCK, at), mc.level.getBrightness(LightLayer.SKY, at), depth);
			} finally {
				depth.close();
			}
		} catch (RuntimeException | Error e) {
			controller.fail("lighting the hand", e);
		}
	}
}
