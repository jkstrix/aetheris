package com.comedymonkey.aetheris.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import com.comedymonkey.aetheris.integration.VulkanPresenting;
import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.mojang.blaze3d.pipeline.RenderTarget;

import net.minecraft.client.Minecraft;

/**
 * Leaves out the game's blit of its finished picture into the window's OpenGL back buffer in a frame that Aetheris
 * presents through Vulkan, where that back buffer is never swapped (integration.VulkanPresenting, review VK6). Only the
 * one call at the end of the game's frame is wrapped, not the blit itself, so any other use of it is untouched, and
 * other mods' wrappers of the same call still run. The engine does not depend on it: without it the blit is made as
 * before and simply not shown, so it is not required.
 */
@Mixin(Minecraft.class)
public abstract class MinecraftMixin {
	@WrapWithCondition(method = "runTick", at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/pipeline/RenderTarget;blitToScreen(II)V"), require = 0)
	private boolean aetheris$blitToBackBuffer(RenderTarget target, int width, int height) {
		return VulkanPresenting.blitsToBackBuffer(target, width, height);
	}
}
