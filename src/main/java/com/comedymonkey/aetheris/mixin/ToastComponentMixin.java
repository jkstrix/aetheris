package com.comedymonkey.aetheris.mixin;

import java.util.Deque;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.comedymonkey.aetheris.integration.hud.Toasts;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.toasts.Toast;
import net.minecraft.client.gui.components.toasts.ToastComponent;

/**
 * The toasts drawn as Aetheris's cards and ribbons (integration.hud.Toasts) in place of the game's slots, while the HUD's
 * messages are Aetheris's; the toasts showing there found as the game finds its own; and cleared with the game's. Not
 * depended on: without it, the game's toasts.
 */
@Mixin(ToastComponent.class)
public abstract class ToastComponentMixin {
	@Shadow
	@Final
	private Deque<Toast> queued;

	@Inject(method = "render", at = @At("HEAD"), cancellable = true, require = 0)
	private void aetheris$render(GuiGraphics graphics, CallbackInfo ci) {
		if (Toasts.render((ToastComponent) (Object) this, graphics, queued))
			ci.cancel();
	}

	@Inject(method = "getToast", at = @At("HEAD"), cancellable = true, require = 0)
	private void aetheris$find(Class<? extends Toast> type, Object token, CallbackInfoReturnable<Toast> cir) {
		Toast found = Toasts.find(type, token);
		if (found != null)
			cir.setReturnValue(found);
	}

	@Inject(method = "clear", at = @At("HEAD"), require = 0)
	private void aetheris$clear(CallbackInfo ci) {
		Toasts.clear();
	}
}
