package com.comedymonkey.aetheris.mixin;

import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;

import com.comedymonkey.aetheris.integration.AetherisClient;
import com.comedymonkey.aetheris.integration.GameSectionWalk;
import com.comedymonkey.aetheris.integration.TerrainChanges;

import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;

import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.ObjectListIterator;

/**
 * Tells the engine when the game starts and finishes drawing the world, and answers for its terrain where other mods ask the
 * game about its sections. Additive injections only, but for the sky and the list each terrain layer's walk is given
 * (aetheris$layerWalk, a wrap: the game asks the same questions of fewer sections): other mods (Veil, Sable, Flywheel)
 * inject into the same method and must keep finding it as it is
 * (docs/architecture/05-compatibility-layer.md, section 1).
 */
@Mixin(LevelRenderer.class)
public abstract class LevelRendererMixin {
	/**
	 * Whether the game's terrain is all drawn, which a mod asks before it takes a picture (Dailies, which waits on it for
	 * its exports; open item R-D.1). While the engine draws the terrain the game still builds its sections, without their
	 * geometry, so its own answer (its queue of sections to build is empty) says yes long before the engine's terrain is
	 * meshed. The game's answer is kept, and the engine's streamer's joined to it (TerrainStreamer.allDrawn, review TR14;
	 * E7): all is drawn when both have nothing left to build.
	 */
	@ModifyReturnValue(method = "hasRenderedAllSections", at = @At("RETURN"))
	private boolean aetheris$allSectionsDrawn(boolean gameDrawn) {
		return gameDrawn && AetherisClient.allSectionsDrawn();
	}

	/**
	 * How many sections are drawn, which the same mods read (and the debug screen shows): while the engine draws the
	 * terrain the game's sections have no geometry and its own count is near nothing, so the engine's count of sections
	 * with something drawn is added to it (TerrainStreamer.drawnSections; E7). What the game still draws itself (Sable's
	 * sub-levels, where the engine does not draw them) stays in the game's count.
	 */
	@ModifyReturnValue(method = "countRenderedSections", at = @At("RETURN"))
	private int aetheris$sectionsDrawn(int gameDrawn) {
		return gameDrawn + AetherisClient.drawnSections();
	}

	@Inject(method = "renderLevel", at = @At("HEAD"))
	private void aetheris$levelStart(DeltaTracker delta, boolean renderBlockOutline, Camera camera, GameRenderer gameRenderer,
		LightTexture lightTexture, Matrix4f frustumMatrix, Matrix4f projectionMatrix, CallbackInfo ci) {
		GameSectionWalk.frameBegun();
		AetherisClient.levelStart();
	}

	/**
	 * The game is about to draw one of its terrain layers. Other mods hook the same point (a mod that cancels the layer
	 * here, as Dailies does to hide terrain, stops the engine's terrain with it when its hook runs first; Distant Horizons
	 * draws from here, and keeps the engine off: core.IncompatibleMods).
	 */
	@Inject(method = "renderSectionLayer", at = @At("HEAD"))
	private void aetheris$terrainLayer(RenderType layer, double cameraX, double cameraY, double cameraZ, Matrix4f modelView, Matrix4f projection,
		CallbackInfo ci) {
		AetherisClient.terrainLayer(layer, cameraX, cameraY, cameraZ, modelView, projection);
	}

	/**
	 * The game's walk of its visible sections to draw one terrain layer: while the engine draws the terrain, given only
	 * the visible sections the game has any geometry for, found once a frame, in the same order (GameSectionWalk; review
	 * of the CPU at 32 chunks, change B). The call is wrapped, not replaced, and the game's list itself is untouched for
	 * everything else that reads it (block entities, other mods).
	 */
	@WrapOperation(method = "renderSectionLayer", at = @At(value = "INVOKE",
		target = "Lit/unimi/dsi/fastutil/objects/ObjectArrayList;listIterator(I)Lit/unimi/dsi/fastutil/objects/ObjectListIterator;"))
	private ObjectListIterator<SectionRenderDispatcher.RenderSection> aetheris$layerWalk(ObjectArrayList<SectionRenderDispatcher.RenderSection> visible, int index,
		Operation<ObjectListIterator<SectionRenderDispatcher.RenderSection>> original) {
		return AetherisClient.drawsTerrain() ? GameSectionWalk.walk(visible, index) : original.call(visible, index);
	}

	/**
	 * A section is to be built again, said here before the game's record of sections hears of it: Sable takes those of
	 * its plots out of that record's method and tells no one else, and the engine draws them (docs/phases/
	 * 13-create-and-sub-levels.md). Additive; nothing is changed.
	 */
	@Inject(method = "setSectionDirty(IIIZ)V", at = @At("HEAD"))
	private void aetheris$sectionDirty(int sectionX, int sectionY, int sectionZ, boolean reRenderOnMainThread, CallbackInfo ci) {
		TerrainChanges.sectionDirtied(sectionX, sectionY, sectionZ);
	}

	/** The game is rebuilding all its chunks: the engine's meshes are rebuilt too. */
	@Inject(method = "allChanged", at = @At("TAIL"))
	private void aetheris$allChanged(CallbackInfo ci) {
		TerrainChanges.allChanged();
	}

	/** The world was replaced or closed: the engine's meshes of the old one go. */
	@Inject(method = "setLevel", at = @At("HEAD"))
	private void aetheris$setLevel(ClientLevel level, CallbackInfo ci) {
		GameSectionWalk.clear();
		AetherisClient.levelChanged(level == null);
	}

	/**
	 * The game is about to draw the ordinary sky: every reason not to (a dimension with a sky of its own, a foggy
	 * dimension, the camera in lava or powder snow, Blindness, Darkness) has already been ruled out above this point.
	 * The engine draws its own sky and the game's is skipped. This is the mod's one cancelling injection in this class;
	 * it removes no other mod's injection point (docs/architecture/11-sky-and-atmosphere.md, section 4.1).
	 */
	@Inject(method = "renderSky", cancellable = true, at = @At(value = "INVOKE", ordinal = 0,
		target = "Lnet/minecraft/client/renderer/DimensionSpecialEffects;skyType()Lnet/minecraft/client/renderer/DimensionSpecialEffects$SkyType;"))
	private void aetheris$sky(Matrix4f modelView, Matrix4f projection, float partialTick, Camera camera, boolean foggy, Runnable fogSetup, CallbackInfo ci) {
		if (AetherisClient.sky(modelView, projection))
			ci.cancel();
	}

	/**
	 * The game's own clouds are not drawn while the engine draws clouds. The call is wrapped, not removed: with the
	 * engine's clouds off it is made exactly as before, and the player's clouds setting is never touched.
	 */
	@com.llamalad7.mixinextras.injector.v2.WrapWithCondition(method = "renderLevel", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/client/renderer/LevelRenderer;renderClouds(Lcom/mojang/blaze3d/vertex/PoseStack;Lorg/joml/Matrix4f;Lorg/joml/Matrix4f;FDDD)V"))
	private boolean aetheris$gameClouds(LevelRenderer renderer, com.mojang.blaze3d.vertex.PoseStack pose, Matrix4f modelView, Matrix4f projection,
		float partialTick, double cameraX, double cameraY, double cameraZ) {
		return !AetherisClient.drawsClouds();
	}

	@Inject(method = "renderLevel", at = @At("RETURN"))
	private void aetheris$levelEnd(DeltaTracker delta, boolean renderBlockOutline, Camera camera, GameRenderer gameRenderer,
		LightTexture lightTexture, Matrix4f frustumMatrix, Matrix4f projectionMatrix, CallbackInfo ci) {
		AetherisClient.levelEnd();
	}
}
