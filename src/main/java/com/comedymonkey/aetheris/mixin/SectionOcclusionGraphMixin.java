package com.comedymonkey.aetheris.mixin;

import java.util.List;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;

import com.comedymonkey.aetheris.integration.GameCompileWalk;

import net.minecraft.client.renderer.SectionOcclusionGraph;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;

/**
 * Each section the visibility graph adds to the game's list of visible sections as the list is made again is stamped
 * with its place there, while the graph has it in hand, for the walk of the dirty sections (integration.GameCompileWalk;
 * review of the CPU at 32 chunks, change D). The add is wrapped, not replaced: it is made exactly as before, and only
 * what it did is looked at. Applied only with -Daetheris.compileDirtyOnly=true (AetherisMixinPlugin.COMPILE_DIRTY_ONLY).
 */
@Mixin(SectionOcclusionGraph.class)
public abstract class SectionOcclusionGraphMixin {
	@WrapOperation(method = "addSectionsInFrustum", at = @At(value = "INVOKE", target = "Ljava/util/List;add(Ljava/lang/Object;)Z"))
	private boolean aetheris$added(List<SectionRenderDispatcher.RenderSection> visible, Object section, Operation<Boolean> original) {
		int before = visible.size();
		boolean added = original.call(visible, section);
		GameCompileWalk.added(visible, before, (SectionRenderDispatcher.RenderSection) section);
		return added;
	}
}
