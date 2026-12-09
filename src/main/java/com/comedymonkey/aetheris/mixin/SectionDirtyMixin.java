package com.comedymonkey.aetheris.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.comedymonkey.aetheris.integration.GameCompileWalk;
import com.comedymonkey.aetheris.integration.SectionStamp;

import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;

/**
 * Each of the game's sections keeps its place in the last whole walk of the visible list, and says when it is marked
 * dirty, for the walk of the dirty sections (integration.GameCompileWalk). The game sets the mark in two places only:
 * {@code setDirty}, and {@code reset}, which writes the field itself as a section is made (its origin set), moved or let
 * go of. A cancelled build calls {@code setDirty} on a worker thread, so the word is passed on from any thread. Additive:
 * nothing the game does here is changed. Not depended on (AetherisMixinPlugin): without it the game walks its whole list.
 */
@Mixin(SectionRenderDispatcher.RenderSection.class)
public abstract class SectionDirtyMixin implements SectionStamp {
	/** The whole walk this section was last stamped in (0 for none), and its place in it. Render thread only. */
	@Unique
	private int aetheris$walk, aetheris$place;

	@Override
	public int aetheris$stampedFor() {
		return aetheris$walk;
	}

	@Override
	public int aetheris$stampedAt() {
		return aetheris$place;
	}

	@Override
	public void aetheris$stamp(int walk, int place) {
		aetheris$walk = walk;
		aetheris$place = place;
	}

	@Inject(method = "setDirty(Z)V", at = @At("TAIL"))
	private void aetheris$dirtied(boolean playerChanged, CallbackInfo ci) {
		GameCompileWalk.dirtied((SectionRenderDispatcher.RenderSection) (Object) this);
	}

	@Inject(method = "reset()V", at = @At("TAIL"))
	private void aetheris$reset(CallbackInfo ci) {
		GameCompileWalk.dirtied((SectionRenderDispatcher.RenderSection) (Object) this);
	}
}
