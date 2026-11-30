package com.comedymonkey.aetheris.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.comedymonkey.aetheris.integration.GlowMarks;

import net.minecraft.client.renderer.RenderStateShard;

/**
 * Marks what glows of a creature as it is drawn: a spider's, an enderman's and a phantom's eyes, a breeze's and a
 * warden's glowing parts, the drowned's eyes and mouth and a glow squid's bright parts (integration.GlowMarks). Once a
 * render type has set the game's state up for drawing, the alpha of what it draws is made a mark the engine reads back
 * when it relights the creature (foreign/light.frag); its colour is blended as the game blends it. Only while the engine
 * draws and relights entities; otherwise nothing is changed.
 */
@Mixin(RenderStateShard.class)
public abstract class RenderStateShardMixin {
	@Inject(method = "setupRenderState", at = @At("TAIL"))
	private void aetheris$markGlow(CallbackInfo ci) {
		GlowMarks.setUp((RenderStateShard) (Object) this);
	}

	@Inject(method = "clearRenderState", at = @At("TAIL"))
	private void aetheris$unmarkGlow(CallbackInfo ci) {
		GlowMarks.clear((RenderStateShard) (Object) this);
	}
}
