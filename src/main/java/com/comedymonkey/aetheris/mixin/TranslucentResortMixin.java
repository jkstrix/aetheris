package com.comedymonkey.aetheris.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import com.comedymonkey.aetheris.integration.AetherisClient;
import com.comedymonkey.aetheris.integration.GameSectionWalk;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;

import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;

import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.ObjectListIterator;

/**
 * While the camera moves, the game's translucent layer walks its whole list of visible sections to sort up to 15 of them
 * again. While the engine draws the terrain it is given only the visible sections that have any geometry, in the same
 * order, as the layer walks are (integration.GameSectionWalk.resortWalk; docs/analysis/2026-12-09-extra-fps-same-picture.md,
 * section 3): only those can have a translucent layer, so it sorts the same sections. The walk's {@code iterator} call is
 * wrapped, not replaced; the list itself is untouched. Not depended on (AetherisMixinPlugin): without it the game walks
 * its own list.
 */
@Mixin(LevelRenderer.class)
public abstract class TranslucentResortMixin {
	@WrapOperation(method = "renderSectionLayer", at = @At(value = "INVOKE",
		target = "Lit/unimi/dsi/fastutil/objects/ObjectArrayList;iterator()Lit/unimi/dsi/fastutil/objects/ObjectListIterator;"))
	private ObjectListIterator<SectionRenderDispatcher.RenderSection> aetheris$resortWalk(ObjectArrayList<SectionRenderDispatcher.RenderSection> visible,
		Operation<ObjectListIterator<SectionRenderDispatcher.RenderSection>> original) {
		return AetherisClient.drawsTerrain() ? GameSectionWalk.resortWalk(visible) : original.call(visible);
	}
}
