package com.comedymonkey.aetheris.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import com.comedymonkey.aetheris.integration.GameCompileWalk;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;

import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;

import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.ObjectListIterator;

/**
 * The game's {@code compileSections} walks only its visible sections that are dirty, in the order of its list, while the
 * engine draws the terrain and that can be vouched for, rather than every visible section to find them
 * (integration.GameCompileWalk). The walk's {@code iterator} call is wrapped, not replaced: where the whole walk is given
 * it is the game's own call, and the game asks each section it is given the same questions, so it builds and schedules
 * the same sections in the same order. The method itself is left as it is, so other mods' hooks on it (Sable's, at its
 * end) still run. Not depended on (AetherisMixinPlugin): without it the game walks its whole list.
 */
@Mixin(LevelRenderer.class)
public abstract class CompileWalkMixin {
	@WrapOperation(method = "compileSections", at = @At(value = "INVOKE",
		target = "Lit/unimi/dsi/fastutil/objects/ObjectArrayList;iterator()Lit/unimi/dsi/fastutil/objects/ObjectListIterator;"))
	private ObjectListIterator<SectionRenderDispatcher.RenderSection> aetheris$dirtyWalk(ObjectArrayList<SectionRenderDispatcher.RenderSection> visible,
		Operation<ObjectListIterator<SectionRenderDispatcher.RenderSection>> original) {
		ObjectListIterator<SectionRenderDispatcher.RenderSection> dirty = GameCompileWalk.dirtyOnly(visible);
		return dirty != null ? dirty : GameCompileWalk.whole(visible, original.call(visible));
	}
}
