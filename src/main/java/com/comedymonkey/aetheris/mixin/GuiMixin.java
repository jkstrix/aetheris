package com.comedymonkey.aetheris.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.comedymonkey.aetheris.integration.PortalCrossing;

import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.GuiGraphics;

/**
 * Leaves out the game's purple overlay of a Nether portal (the portal block's texture stretched over the screen, which
 * Gui.renderCameraOverlays draws while the player's portal strength is above nothing and they do not have the Confusion
 * effect) while the Portal Crossing draws the crossing in its place (docs/phases/16-the-portal-crossing.md). Otherwise the
 * game's overlay is drawn exactly as before. Not required: if this does not apply, the overlay simply stays, and the
 * engine starts as ever (it is not in AetherisMixinPlugin's list of what the engine depends on).
 */
@Mixin(Gui.class)
public abstract class GuiMixin {
	@Inject(method = "renderPortalOverlay", at = @At("HEAD"), cancellable = true, require = 0)
	private void aetheris$noPortalOverlay(GuiGraphics graphics, float strength, CallbackInfo ci) {
		if (PortalCrossing.hidesPortalOverlay())
			ci.cancel();
	}
}
