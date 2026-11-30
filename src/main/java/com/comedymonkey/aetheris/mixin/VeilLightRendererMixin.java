package com.comedymonkey.aetheris.mixin;

import java.util.List;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.comedymonkey.aetheris.compat.veil.VeilLights;

import foundry.veil.api.client.render.light.renderer.LightRenderHandle;

/**
 * Keeps Veil from drawing, over the engine's frame, a light the engine has already lit itself (compat.veil.VeilLights).
 * <p>
 * Veil's point and area lights are drawn by an {@code InstancedLightRenderer}, which first makes a list of the lights
 * it will draw this time ({@code prepareLights}: every light whose {@code isVisible} says it is in view) and then draws
 * that list. This takes out of the finished list the lights the engine has lit this frame, and nothing else: Veil's
 * other lights, its other passes (the first-person one after the hand, other mods' views of the world drawn through
 * Veil) and everything Veil does with the list afterwards are as they were. Outside the stretch of the frame in which
 * the engine has lit them (VeilLights says when), the list is left whole.
 * <p>
 * Applied only when Veil is installed (AetherisMixinPlugin.OPTIONAL); the engine does not depend on it. The injection is
 * not required: should a later Veil change the method, the game still starts, and VeilLights, seeing that this never
 * ran, leaves Veil to draw its lights on what the game and other mods draw and keeps them out of the engine's relight of
 * those pixels instead.
 */
@Mixin(targets = "foundry.veil.api.client.render.light.renderer.InstancedLightRenderer", remap = false)
public abstract class VeilLightRendererMixin {
	/** The lights to be drawn this time, as {@code prepareLights} has just made the list (Veil's own handles). */
	@Shadow
	@Final
	private List<?> visibleLights;

	@Inject(method = "prepareLights", at = @At("TAIL"), require = 0, remap = false)
	private void aetheris$leaveOutEngineLit(CallbackInfo ci) {
		VeilLights.listMade();
		if (!VeilLights.lightingAny() || visibleLights.isEmpty())
			return;
		visibleLights.removeIf(handle -> VeilLights.litByEngine(((LightRenderHandle<?>) handle).getLightData()));
	}
}
