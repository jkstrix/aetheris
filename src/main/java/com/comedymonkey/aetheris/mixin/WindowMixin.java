package com.comedymonkey.aetheris.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.comedymonkey.aetheris.integration.VulkanPresenting;
import com.mojang.blaze3d.platform.Window;

/**
 * Tells the Vulkan presenter that the game's window is about to be destroyed, so that its swapchain, its surface and
 * the window it lays over the game's go first, while the game's window still exists. Additive: the game's own code runs
 * as before.
 */
@Mixin(Window.class)
public abstract class WindowMixin {
	@Inject(method = "close", at = @At("HEAD"))
	private void aetheris$closing(CallbackInfo ci) {
		VulkanPresenting.windowClosing();
	}
}
