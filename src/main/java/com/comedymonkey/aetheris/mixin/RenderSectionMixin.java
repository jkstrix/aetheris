package com.comedymonkey.aetheris.mixin;

import java.util.stream.Collector;
import java.util.stream.Stream;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import com.comedymonkey.aetheris.integration.SectionBuffersOnUse;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;

import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;

/**
 * While the engine draws the terrain, a section's vertex buffers are made when first asked for, not all as the section is
 * made (integration.SectionBuffersOnUse: at 32 chunks the game held the render thread 14 to 16 seconds making buffers the
 * engine never draws from). The game's own map is made otherwise, so with the engine off sections are made as the game
 * makes them. Wrapped, not replaced, so other mods' hooks here keep working; not depended on (AetherisMixinPlugin): without
 * it the game makes every buffer, as before.
 */
@Mixin(SectionRenderDispatcher.RenderSection.class)
public abstract class RenderSectionMixin {
	@WrapOperation(method = "<init>", at = @At(value = "INVOKE", target = "Ljava/util/stream/Stream;collect(Ljava/util/stream/Collector;)Ljava/lang/Object;"))
	private Object aetheris$buffersOnUse(Stream<?> stream, Collector<?, ?, ?> collector, Operation<Object> original) {
		return SectionBuffersOnUse.wanted() ? new SectionBuffersOnUse() : original.call(stream, collector);
	}
}
