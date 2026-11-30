package com.comedymonkey.aetheris.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.comedymonkey.aetheris.integration.FrameMarks;
import com.comedymonkey.aetheris.integration.VulkanPresenting;
import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.mojang.blaze3d.systems.RenderSystem;

/**
 * Leaves OpenGL's buffer swap out of a frame whose finished picture Aetheris has presented through Vulkan
 * (integration.VulkanPresenting). The game swaps in one place, {@code RenderSystem.flipFrame}, which
 * {@code Window.updateDisplay} calls once a frame after the main target has been blitted to the window: it polls the
 * window's events, runs queued render calls, clears the tesselator, calls {@code GLFW.glfwSwapBuffers} and polls again.
 * Only the swap call is wrapped, so everything else there runs as before, and while the setting is off, or the moment
 * presenting through Vulkan fails, the swap is made exactly as the game makes it. The call is wrapped, not redirected,
 * so other mods' wrappers of the same call still run.
 * <p>
 * Also tells the whole frame's ledger (diag.WholeFrame, through integration.FrameMarks) where the swap and the game's
 * frame limiter begin and end. Those injections only mark points, and are not required: should a later game move what
 * they look for, the game starts as before and the ledger shows that stretch of the frame unseparated.
 */
@Mixin(RenderSystem.class)
public abstract class RenderSystemMixin {
	@WrapWithCondition(method = "flipFrame", at = @At(value = "INVOKE", target = "Lorg/lwjgl/glfw/GLFW;glfwSwapBuffers(J)V"))
	private static boolean aetheris$swapBuffers(long window) {
		boolean swaps = VulkanPresenting.openGlSwaps();
		FrameMarks.swapDecided(swaps);
		return swaps;
	}

	@Inject(method = "flipFrame", at = @At("HEAD"), require = 0)
	private static void aetheris$flipBegins(long window, CallbackInfo ci) {
		FrameMarks.flipBegins();
	}

	/** Just after the swap: the second of flipFrame's two polls of the window's events. */
	@Inject(method = "flipFrame", at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/systems/RenderSystem;pollEvents()V", ordinal = 1), require = 0)
	private static void aetheris$swapped(long window, CallbackInfo ci) {
		FrameMarks.swapped();
	}

	@Inject(method = "limitDisplayFPS", at = @At("HEAD"), require = 0)
	private static void aetheris$limiterBegins(int framerate, CallbackInfo ci) {
		FrameMarks.limiterBegins();
	}

	@Inject(method = "limitDisplayFPS", at = @At("RETURN"), require = 0)
	private static void aetheris$limiterEnds(int framerate, CallbackInfo ci) {
		FrameMarks.limiterEnds();
	}
}
