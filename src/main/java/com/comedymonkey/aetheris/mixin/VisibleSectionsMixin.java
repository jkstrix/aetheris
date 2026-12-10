package com.comedymonkey.aetheris.mixin;

import java.util.List;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.comedymonkey.aetheris.integration.GameSectionWalk;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;

import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.SectionOcclusionGraph;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.culling.Frustum;

/**
 * Says when the game has emptied its list of visible sections or made it again, and which list is its own, so that what
 * is kept from that list from one frame to the next is found again (integration.GameSectionWalk). The game does that in
 * three places: as it makes the list again for a new view (the graph's fill of the list it has just emptied, wrapped
 * here and made exactly as before), and as everything is rebuilt; and as the world is replaced, which LevelRendererMixin
 * already hears. The graph's update only adds to the end of the list, which its length shows. Nothing is changed. Not
 * depended on (AetherisMixinPlugin): without it the walks find their lists again once a frame, as before.
 */
@Mixin(LevelRenderer.class)
public abstract class VisibleSectionsMixin {
	@WrapOperation(method = "applyFrustum(Lnet/minecraft/client/renderer/culling/Frustum;)V", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/client/renderer/SectionOcclusionGraph;addSectionsInFrustum(Lnet/minecraft/client/renderer/culling/Frustum;Ljava/util/List;)V"))
	private void aetheris$listMade(SectionOcclusionGraph graph, Frustum frustum, List<SectionRenderDispatcher.RenderSection> visible,
		Operation<Void> original) {
		try {
			original.call(graph, frustum, visible);
		} finally {
			GameSectionWalk.listMade(visible);
		}
	}

	@Inject(method = "allChanged()V", at = @At("TAIL"))
	private void aetheris$listEmptied(CallbackInfo ci) {
		GameSectionWalk.listChanged();
	}
}
