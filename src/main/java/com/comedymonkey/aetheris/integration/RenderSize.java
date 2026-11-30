package com.comedymonkey.aetheris.integration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.comedymonkey.aetheris.upscale.RenderScale;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.platform.Window;

import net.minecraft.client.Minecraft;

/**
 * The world drawn at a render size smaller than the window (stage U3 of
 * docs/architecture/13-upscaling-and-frame-generation.md; the research and the choice are in docs/phases/11-upscaling.md).
 * <p>
 * The way taken is "smaller targets", as Veil's own perspective renderer does it: from the moment the game has made the
 * world's projection until it is about to draw the hand, the game's main target lends itself the framebuffer, textures
 * and size of a smaller target of the mod's own, and the window says it is that size. Everything that asks the main
 * target or the window for its size or its textures during the world (the game, Flywheel, Sable, Aeronautics, Veil's
 * wrapper of {@code minecraft:main}, the engine itself) then sees one smaller frame. Three things that are sized only
 * when the window is resized are sized with it: Veil's screen-sized buffers (compat.veil.VeilSizes, at the render size
 * as the world starts and at the window's size as it ends), and the game's entity-outline post chain (at the render
 * size whenever that or the window changes; it is drawn into only during the world and laid over the window stretched).
 * When the world is drawn the main target is itself again, the window its own size, and the picture is brought up to
 * the window's size into the main target's own colour (integration.AetherisClient.worldFinished).
 * <p>
 * At a render scale of 100, or with the engine off, nothing here does anything: no target is made, nothing is lent,
 * nothing is resized. All on the render thread.
 */
final class RenderSize {
	private static final Logger LOGGER = LoggerFactory.getLogger("Aetheris");

	/** The smaller target the world is drawn into; null while the world is drawn at the window's size. */
	private static TextureTarget target;
	/** Whether the main target is lending itself the smaller target's framebuffer now, and what it had of its own. */
	private static boolean lent;
	private static int ownFramebuffer, ownColour, ownDepth, ownWidth, ownHeight, ownViewWidth, ownViewHeight, ownWindowWidth, ownWindowHeight;
	/**
	 * The size the game's entity-outline chain was last given here (0 while it has the game's own size), and whether the
	 * game has resized it since (the window changed size).
	 */
	private static int outlineWidth, outlineHeight;
	private static boolean outlineResized;
	/** Set when Veil could not be driven: render scale is then not used for the session. */
	private static boolean veilFailed;
	/** The size Veil's screen-sized buffers were last given here; 0 while they are as Veil itself sized them, to the window. */
	private static int veilWidth, veilHeight;
	private static final boolean VEIL = net.neoforged.fml.ModList.get() != null && net.neoforged.fml.ModList.get().isLoaded("veil");
	/** This frame's sizes: the window's (output) and the world's (render); equal when the world is not scaled. */
	private static int outputWidth, outputHeight, renderWidth, renderHeight;

	private RenderSize() {}

	/**
	 * The world is about to be drawn (the game has made its projection): lends the main target the smaller target when
	 * the world is to be drawn smaller this frame, and otherwise makes sure nothing is lent or resized.
	 *
	 * @param percent the render scale asked for; 100 or more for the window's size
	 */
	static void begin(Minecraft mc, int percent) {
		if (lent)
			end(mc);
		RenderTarget main = mc.getMainRenderTarget();
		outputWidth = renderWidth = main.width;
		outputHeight = renderHeight = main.height;
		boolean wanted = RenderScale.scaled(percent) && !veilFailed && !mc.gameRenderer.isPanoramicMode();
		if (!wanted) {
			release(mc);
			return;
		}
		renderWidth = RenderScale.renderSide(outputWidth, percent);
		renderHeight = RenderScale.renderSide(outputHeight, percent);
		if (target == null) {
			target = new TextureTarget(renderWidth, renderHeight, true, Minecraft.ON_OSX);
			LOGGER.info("The world is drawn at {}x{} for a window of {}x{}", renderWidth, renderHeight, outputWidth, outputHeight);
		} else if (target.width != renderWidth || target.height != renderHeight) {
			target.resize(renderWidth, renderHeight, Minecraft.ON_OSX);
			LOGGER.info("The world is drawn at {}x{} for a window of {}x{}", renderWidth, renderHeight, outputWidth, outputHeight);
		}
		// (a main target with a stencil buffer, which some mods ask for, is lent one with a stencil buffer too)
		if (main.isStencilEnabled() && !target.isStencilEnabled())
			target.enableStencil();
		lend(mc, main);
		// Veil's buffers are given the render size once, when it changes, and not each frame: remaking them twice a frame,
		// as this first did, took 3.3 ms of CPU time a frame on the owner's machine, more than the smaller world saved.
		if (VEIL && (veilWidth != renderWidth || veilHeight != renderHeight)) {
			try {
				com.comedymonkey.aetheris.compat.veil.VeilSizes.resize(renderWidth, renderHeight);
				veilWidth = renderWidth;
				veilHeight = renderHeight;
			} catch (LinkageError | RuntimeException e) {
				veilFailed = true;
				LOGGER.warn("Veil's buffers could not be sized to the render size ({}); the world is drawn at the window's size for this session", e.toString());
				end(mc);
				release(mc);
				renderWidth = outputWidth;
				renderHeight = outputHeight;
				return;
			}
		}
		// the entity outlines are drawn during the world into the chain's own targets: they are made the render size, with
		// the main target lent, so that the chain's flat projection is the render size's too (PostChain.resize reads it)
		if (outlineResized || outlineWidth != renderWidth || outlineHeight != renderHeight) {
			mc.levelRenderer.resize(renderWidth, renderHeight);
			outlineWidth = renderWidth;
			outlineHeight = renderHeight;
			outlineResized = false;
		}
		main.bindWrite(true);
	}

	/**
	 * The world, the hand, Veil's first-person pass and the entity outlines are drawn: the main target is itself again and
	 * the window its own size, for the interface. Does nothing when nothing is lent.
	 */
	static void end(Minecraft mc) {
		if (!lent)
			return;
		RenderTarget main = mc.getMainRenderTarget();
		main.frameBufferId = ownFramebuffer;
		((TargetTextures) main).aetheris$setTextures(ownColour, ownDepth);
		main.width = ownWidth;
		main.height = ownHeight;
		main.viewWidth = ownViewWidth;
		main.viewHeight = ownViewHeight;
		Window window = mc.getWindow();
		window.setWidth(ownWindowWidth);
		window.setHeight(ownWindowHeight);
		lent = false;
		// Veil's buffers stay the render size: nothing of Veil's draws into them from here to the end of the frame, once
		// its dynamic buffers are off (they are off already when it has drawn the hand; this is for a frame without one).
		if (VEIL && !veilFailed) {
			try {
				com.comedymonkey.aetheris.compat.veil.VeilSizes.worldSpanEnded();
			} catch (LinkageError | RuntimeException e) {
				veilFailed = true;
				LOGGER.warn("Veil's dynamic buffers could not be switched off for the interface ({}); render scale is not used for this session", e.toString());
			}
		}
		main.bindWrite(true);
	}

	private static void lend(Minecraft mc, RenderTarget main) {
		TargetTextures textures = (TargetTextures) main;
		ownFramebuffer = main.frameBufferId;
		ownColour = textures.aetheris$colourTexture();
		ownDepth = textures.aetheris$depthTexture();
		ownWidth = main.width;
		ownHeight = main.height;
		ownViewWidth = main.viewWidth;
		ownViewHeight = main.viewHeight;
		TargetTextures from = (TargetTextures) target;
		main.frameBufferId = target.frameBufferId;
		textures.aetheris$setTextures(from.aetheris$colourTexture(), from.aetheris$depthTexture());
		main.width = target.width;
		main.height = target.height;
		main.viewWidth = target.viewWidth;
		main.viewHeight = target.viewHeight;
		Window window = mc.getWindow();
		ownWindowWidth = window.getWidth();
		ownWindowHeight = window.getHeight();
		window.setWidth(target.width);
		window.setHeight(target.height);
		lent = true;
	}

	/** Lets go of the smaller target and gives the outline chain back the window's size, when the world is no longer scaled. */
	private static void release(Minecraft mc) {
		if (outlineWidth != 0) {
			// with nothing lent the chain reads the main target's own size
			mc.levelRenderer.resize(outputWidth, outputHeight);
			outlineWidth = outlineHeight = 0;
		}
		if (veilWidth != 0) {
			// (the main target is its own again here, so this is the window's size)
			veilWidth = veilHeight = 0;
			if (VEIL && !veilFailed) {
				try {
					com.comedymonkey.aetheris.compat.veil.VeilSizes.resize(outputWidth, outputHeight);
				} catch (LinkageError | RuntimeException e) {
					veilFailed = true;
					LOGGER.warn("Veil's buffers could not be sized back to the window ({})", e.toString());
				}
			}
		}
		if (target != null) {
			target.destroyBuffers();
			target = null;
			LOGGER.info("The world is drawn at the window's size again");
		}
	}

	/** Whether the main target is lending itself the smaller target now (during the world, while scaled). */
	static boolean lent() {
		return lent;
	}

	/** Whether this frame's world is drawn smaller than the window. */
	static boolean scaled() {
		return renderWidth != outputWidth || renderHeight != outputHeight;
	}

	static int outputWidth() {
		return outputWidth;
	}

	static int outputHeight() {
		return outputHeight;
	}

	static int renderWidth() {
		return renderWidth;
	}

	static int renderHeight() {
		return renderHeight;
	}

	/** The smaller target's colour texture, for bringing the world up to the window's size; 0 while there is none. */
	static int renderColour() {
		return target == null ? 0 : ((TargetTextures) target).aetheris$colourTexture();
	}

	/** The smaller target's depth texture, for the temporal upscaler; 0 while there is none. */
	static int renderDepth() {
		return target == null ? 0 : ((TargetTextures) target).aetheris$depthTexture();
	}

	/** The window has been resized: the game has given the outline chain the window's size again. */
	static void windowResized() {
		// (and Veil has sized its buffers to the window by its own hook into the same resize)
		veilWidth = veilHeight = 0;
		outlineResized = true;
	}

	/** A target's textures are about to be destroyed: if it is the main target, it is first given back its own. */
	static void targetToBeDestroyed(Minecraft mc, RenderTarget about) {
		if (lent && about == mc.getMainRenderTarget())
			end(mc);
	}

	/** The engine has stopped drawing: nothing stays lent, and the smaller target is let go of. */
	static void stop(Minecraft mc) {
		end(mc);
		RenderTarget main = mc.getMainRenderTarget();
		outputWidth = renderWidth = main.width;
		outputHeight = renderHeight = main.height;
		release(mc);
	}
}
