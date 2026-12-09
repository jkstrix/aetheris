package com.comedymonkey.aetheris.mixin;

import java.util.concurrent.atomic.AtomicReference;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import com.comedymonkey.aetheris.integration.GameSectionWalk;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;

import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;

/**
 * Says when a section's compiled state is replaced, so that what is kept of the game's visible sections from one frame to
 * the next is found again when it could have changed (integration.GameSectionWalk). The game replaces it in two places
 * only: as a build is done ({@code setCompiled}, on a worker thread or the render thread), and as the section is made,
 * moved or let go of ({@code reset}). The set is wrapped, not replaced: it is made exactly as before, and the state it
 * replaced is read just before it. Not depended on (AetherisMixinPlugin): without it the walks find their lists again
 * once a frame, as before.
 */
@Mixin(SectionRenderDispatcher.RenderSection.class)
public abstract class CompiledSectionMixin {
	@WrapOperation(method = "setCompiled(Lnet/minecraft/client/renderer/chunk/SectionRenderDispatcher$CompiledSection;)V",
		at = @At(value = "INVOKE", target = "Ljava/util/concurrent/atomic/AtomicReference;set(Ljava/lang/Object;)V"))
	private void aetheris$built(AtomicReference<Object> compiled, Object now, Operation<Void> original) {
		Object was = compiled.get();
		original.call(compiled, now);
		GameSectionWalk.compiledChanged(was, now);
	}

	@WrapOperation(method = "reset()V", at = @At(value = "INVOKE", target = "Ljava/util/concurrent/atomic/AtomicReference;set(Ljava/lang/Object;)V"))
	private void aetheris$reset(AtomicReference<Object> compiled, Object now, Operation<Void> original) {
		Object was = compiled.get();
		original.call(compiled, now);
		GameSectionWalk.compiledChanged(was, now);
	}
}
