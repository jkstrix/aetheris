package com.comedymonkey.aetheris.mixin;

import java.util.Map;
import java.util.UUID;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.comedymonkey.aetheris.integration.hud.BossBars;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.BossHealthOverlay;
import net.minecraft.client.gui.components.LerpingBossEvent;

/**
 * The boss bars drawn as Aetheris's inline rows (integration.hud.BossBars) in place of the game's, while the HUD's
 * messages are Aetheris's. Not depended on: without it, the game's bars.
 */
@Mixin(BossHealthOverlay.class)
public abstract class BossHealthOverlayMixin {
	@Shadow
	@Final
	Map<UUID, LerpingBossEvent> events;

	@Inject(method = "render", at = @At("HEAD"), cancellable = true, require = 0)
	private void aetheris$render(GuiGraphics graphics, CallbackInfo ci) {
		if (BossBars.render(graphics, events))
			ci.cancel();
	}
}
