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
 * Each of the game's sections keeps its place in the game's list of visible sections, and says when it is marked dirty,
 * for the walk of the dirty sections (integration.GameCompileWalk; review of the CPU at 32 chunks, change D). The game
 * sets the mark in two places only: {@code setDirty}, and {@code reset}, as a section is made (its origin set), moved,
 * emptied or let go of. A cancelled build calls {@code setDirty} on a worker thread, so the word is passed on from any
 * thread. Additive: nothing the game does here is changed. Applied only with -Daetheris.compileDirtyOnly=true
 * (AetherisMixinPlugin.COMPILE_DIRTY_ONLY).
 */
@Mixin(SectionRenderDispatcher.RenderSection.class)
public abstract class RenderSectionMixin implements SectionStamp {
	/** The list this section was last stamped for (0 for none), and its place in it. Render thread only. */
	@Unique
	private int aetheris$list, aetheris$place;

	@Override
	public int aetheris$stampedFor() {
		return aetheris$list;
	}

	@Override
	public int aetheris$stampedAt() {
		return aetheris$place;
	}

	@Override
	public void aetheris$stamp(int list, int place) {
		aetheris$list = list;
		aetheris$place = place;
	}

	@Inject(method = "setDirty", at = @At("TAIL"))
	private void aetheris$dirtied(boolean playerChanged, CallbackInfo ci) {
		GameCompileWalk.dirtied((SectionRenderDispatcher.RenderSection) (Object) this);
	}

	@Inject(method = "reset", at = @At("TAIL"))
	private void aetheris$reset(CallbackInfo ci) {
		GameCompileWalk.dirtied((SectionRenderDispatcher.RenderSection) (Object) this);
	}
}
