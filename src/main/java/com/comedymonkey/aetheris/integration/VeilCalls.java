package com.comedymonkey.aetheris.integration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.comedymonkey.aetheris.core.EngineController;
import com.mojang.blaze3d.pipeline.RenderTarget;

import net.minecraft.client.Minecraft;

/**
 * Every call the frame makes into compat.veil.VeilLights, and the main target's stencil that Veil's light pass needs.
 * Taken out of AetherisClient (review TD12). Whether Veil is installed does not change while the game runs, and a Veil
 * that could not be reached stays so for the session, so the two flags here are rightly the process's. Render thread
 * only.
 */
final class VeilCalls {
	private static final Logger LOGGER = LoggerFactory.getLogger("Aetheris");
	/**
	 * Whether Veil is installed. Its lights are then given to the engine each frame, and kept from being drawn twice
	 * (compat.veil.VeilLights, a class that names Veil's and so is reached only behind this).
	 */
	private static final boolean VEIL = net.neoforged.fml.ModList.get() != null && net.neoforged.fml.ModList.get().isLoaded("veil");
	/** Set when a call into compat.veil.VeilLights could not be linked: Veil is then left entirely to itself. */
	private static boolean veilBroken;

	private VeilCalls() {}

	/**
	 * Makes a call into compat.veil.VeilLights, only if Veil is installed. That class names Veil's, and is first loaded by
	 * the first such call; should the Veil installed lack one of them, that call fails to link, which is reported once and
	 * leaves Veil to itself, never switching the engine off.
	 * (Each call is written as a lambda, not a method reference: a reference to one of VeilLights's methods is resolved,
	 * loading the class, where it is written, before this could ask whether Veil is there.)
	 */
	static void run(Runnable call) {
		if (!VEIL || veilBroken)
			return;
		try {
			call.run();
		} catch (LinkageError e) {
			veilBroken = true;
			LOGGER.warn("Veil is installed but its lights could not be reached ({}); Veil goes on drawing them itself", e.toString());
		}
	}

	/** For the dev remote: a point light of Veil at this place (compat.veil.VeilLights.devLight); nothing without Veil. */
	static void devLight(double x, double y, double z, boolean stopped) {
		run(() -> com.comedymonkey.aetheris.compat.veil.VeilLights.devLight(x, y, z, stopped));
	}

	/** For the dev remote: Veil's light framebuffer and the main target as OpenGL has them, into the log. */
	static void devBuffers() {
		run(() -> LOGGER.info("Dev: {}", com.comedymonkey.aetheris.compat.veil.VeilLights.devBuffers()));
	}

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
	 *
	 * @param controller the engine's controller; null before the mod is constructed
	 */
	static void stencil(EngineController controller) {
		if (!VEIL || controller == null || !controller.drawsTerrain())
			return;
		RenderTarget main = Minecraft.getInstance().getMainRenderTarget();
		if (main.isStencilEnabled())
			return;
		main.enableStencil();
		LOGGER.info("The main target is given a stencil buffer, as Veil's light pass needs of it to copy its depth");
	}
}
