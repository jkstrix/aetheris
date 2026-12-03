package com.comedymonkey.aetheris.mixin;

import java.util.List;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;

import com.comedymonkey.aetheris.integration.GameCompileWalk;

import net.minecraft.client.Camera;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.SectionOcclusionGraph;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.culling.Frustum;

import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.ObjectListIterator;

/**
 * The game's {@code compileSections} walks only its visible sections that are dirty, in the order of the list, rather
 * than every visible section to find them (integration.GameCompileWalk; review of the CPU at 32 chunks, change D). The
 * walk's {@code iterator} call is wrapped, and so are the two places the list is made again or added to, to keep each
 * section's place in it: all three calls are made exactly as before, and the game asks each section it is given the same
 * questions, so it builds and schedules the same sections in the same order. Where the walk cannot vouch for that, the
 * game walks its own list as it did. Applied only with -Daetheris.compileDirtyOnly=true
 * (AetherisMixinPlugin.COMPILE_DIRTY_ONLY); a mixin of its own, not LevelRendererMixin, so that the engine does not
 * depend on it.
 */
@Mixin(LevelRenderer.class)
public abstract class CompileSectionsMixin {
	/** The list made again for a new view (it has just been emptied): each section added is stamped as it comes. */
	@WrapOperation(method = "applyFrustum", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/client/renderer/SectionOcclusionGraph;addSectionsInFrustum(Lnet/minecraft/client/renderer/culling/Frustum;Ljava/util/List;)V"))
	private void aetheris$listMade(SectionOcclusionGraph graph, Frustum frustum, List<SectionRenderDispatcher.RenderSection> visible, Operation<Void> original) {
		GameCompileWalk.rebuildBegun(visible);
		try {
			original.call(graph, frustum, visible);
		} finally {
			GameCompileWalk.rebuildEnded(visible);
		}
	}

	/** The graph's update, which adds the sections newly seen since the last frame to the end of the list: those are stamped. */
	@WrapOperation(method = "setupRender", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/client/renderer/SectionOcclusionGraph;update(ZLnet/minecraft/client/Camera;Lnet/minecraft/client/renderer/culling/Frustum;Ljava/util/List;)V"))
	private void aetheris$listAddedTo(SectionOcclusionGraph graph, boolean smartCull, Camera camera, Frustum frustum,
		List<SectionRenderDispatcher.RenderSection> visible, Operation<Void> original) {
		int from = GameCompileWalk.appendBegun(visible);
		original.call(graph, smartCull, camera, frustum, visible);
		GameCompileWalk.appendEnded(visible, from);
	}

	/** The walk to build the dirty sections: given the dirty ones, in order, or the whole list where that cannot be vouched for. */
	@WrapOperation(method = "compileSections", at = @At(value = "INVOKE",
		target = "Lit/unimi/dsi/fastutil/objects/ObjectArrayList;iterator()Lit/unimi/dsi/fastutil/objects/ObjectListIterator;"))
	private ObjectListIterator<SectionRenderDispatcher.RenderSection> aetheris$dirtyWalk(ObjectArrayList<SectionRenderDispatcher.RenderSection> visible,
		Operation<ObjectListIterator<SectionRenderDispatcher.RenderSection>> original) {
		ObjectListIterator<SectionRenderDispatcher.RenderSection> dirty = GameCompileWalk.walk(visible);
		return dirty != null ? dirty : original.call(visible);
	}
}
