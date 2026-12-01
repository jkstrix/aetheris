package com.comedymonkey.aetheris.mixin;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.comedymonkey.aetheris.integration.PortalCrossing;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.ReceivingLevelScreen;

/**
 * The loading screen between the worlds, for a Nether portal, is the portal block's purple texture stretched over the
 * whole screen. While the Portal Crossing has drawn the crossing as all tear beneath it this frame
 * (docs/phases/16-the-portal-crossing.md), that background is left out, so the player stays inside the tear between the
 * worlds; the screen's words are drawn over it as ever. In any other frame (another kind of crossing, the crossing off or
 * not drawn) the screen is the game's own. Not required: if this does not apply, the purple screen simply stays.
 */
@Mixin(ReceivingLevelScreen.class)
public abstract class ReceivingLevelScreenMixin {
	@Shadow
	@Final
	private ReceivingLevelScreen.Reason reason;

	@Inject(method = "renderBackground", at = @At("HEAD"), cancellable = true, require = 0)
	private void aetheris$tearBetweenTheWorlds(GuiGraphics graphics, int mouseX, int mouseY, float partialTick, CallbackInfo ci) {
		if (reason == ReceivingLevelScreen.Reason.NETHER_PORTAL && PortalCrossing.coversLoadingScreen())
			ci.cancel();
	}
}
