package com.comedymonkey.worldrender.mixin;

import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.comedymonkey.worldrender.integration.WorldRenderClient;

import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.RenderType;

/**
 * Tells the engine when the game starts and finishes drawing the world. Additive injections only: other mods (Veil,
 * Sable, Flywheel, Distant Horizons) inject into the same method and must keep finding it as it is
 * (docs/architecture/05-compatibility-layer.md, section 1).
 */
@Mixin(LevelRenderer.class)
public abstract class LevelRendererMixin {
	@Inject(method = "renderLevel", at = @At("HEAD"))
	private void worldrender$levelStart(DeltaTracker delta, boolean renderBlockOutline, Camera camera, GameRenderer gameRenderer,
		LightTexture lightTexture, Matrix4f frustumMatrix, Matrix4f projectionMatrix, CallbackInfo ci) {
		WorldRenderClient.levelStart();
	}

	/**
	 * The game is about to draw one of its terrain layers. Other mods hook the same point (Distant Horizons draws from
	 * here; a mod that cancels the layer here, as Dailies does to hide terrain, stops the engine's terrain with it when
	 * its hook runs first).
	 */
	@Inject(method = "renderSectionLayer", at = @At("HEAD"))
	private void worldrender$terrainLayer(RenderType layer, double cameraX, double cameraY, double cameraZ, Matrix4f modelView, Matrix4f projection,
		CallbackInfo ci) {
		WorldRenderClient.terrainLayer(layer, cameraX, cameraY, cameraZ, modelView, projection);
	}

	/** The game is rebuilding all its chunks: the engine's meshes are rebuilt too. */
	@Inject(method = "allChanged", at = @At("TAIL"))
	private void worldrender$allChanged(CallbackInfo ci) {
		WorldRenderClient.allChanged();
	}

	/** The world was replaced or closed: the engine's meshes of the old one go. */
	@Inject(method = "setLevel", at = @At("HEAD"))
	private void worldrender$setLevel(ClientLevel level, CallbackInfo ci) {
		WorldRenderClient.levelChanged();
	}

	@Inject(method = "renderLevel", at = @At("RETURN"))
	private void worldrender$levelEnd(DeltaTracker delta, boolean renderBlockOutline, Camera camera, GameRenderer gameRenderer,
		LightTexture lightTexture, Matrix4f frustumMatrix, Matrix4f projectionMatrix, CallbackInfo ci) {
		WorldRenderClient.levelEnd();
	}
}
