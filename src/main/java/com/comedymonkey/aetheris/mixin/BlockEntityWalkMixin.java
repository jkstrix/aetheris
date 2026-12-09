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
 * The game draws its block entities by walking its whole list of visible sections and asking each for the block entities
 * its compiled state lists. While the engine draws the terrain that walk is given only the visible sections whose list
 * has any, in the same order, kept from frame to frame (integration.GameSectionWalk.blockEntityWalk;
 * docs/analysis/2026-12-09-extra-fps-same-picture.md, section 3): it draws the same block entities in the same order.
 * The walk's {@code iterator} call in renderLevel (its one walk of the list) is wrapped, not replaced; the list itself is
 * untouched for everything else that reads it. Not depended on (AetherisMixinPlugin): without it the game walks its own
 * list.
 */
@Mixin(LevelRenderer.class)
public abstract class BlockEntityWalkMixin {
	@WrapOperation(method = "renderLevel", at = @At(value = "INVOKE",
		target = "Lit/unimi/dsi/fastutil/objects/ObjectArrayList;iterator()Lit/unimi/dsi/fastutil/objects/ObjectListIterator;"))
	private ObjectListIterator<SectionRenderDispatcher.RenderSection> aetheris$blockEntityWalk(ObjectArrayList<SectionRenderDispatcher.RenderSection> visible,
		Operation<ObjectListIterator<SectionRenderDispatcher.RenderSection>> original) {
		ObjectListIterator<SectionRenderDispatcher.RenderSection> kept = AetherisClient.drawsTerrain() ? GameSectionWalk.blockEntityWalk(visible) : null;
		return kept != null ? kept : original.call(visible);
	}
}
