package com.comedymonkey.aetheris.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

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
 */
@Mixin(RenderSystem.class)
public abstract class RenderSystemMixin {
	@WrapWithCondition(method = "flipFrame", at = @At(value = "INVOKE", target = "Lorg/lwjgl/glfw/GLFW;glfwSwapBuffers(J)V"))
	private static boolean aetheris$swapBuffers(long window) {
		return VulkanPresenting.openGlSwaps();
	}
}
