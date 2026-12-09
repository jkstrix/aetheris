package com.comedymonkey.aetheris.integration;

import com.comedymonkey.aetheris.mixin.AetherisMixinPlugin;

import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;

import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.ObjectListIterator;

/**
 * The game's walk of its visible sections to build those marked dirty ({@code compileSections}), given only those that
 * are dirty, in the order the whole walk meets them, while the engine draws the terrain (DirtyWalk;
 * docs/analysis/2026-12-09-extra-fps-same-picture.md, section 3).
 * <p>
 * A first trial of this (change D of docs/reviews/2026-12-03-cpu-at-32-chunks.md, about 0.15 ms at 32 chunks standing
 * still) stamped each section as the game's graph filled the list, through three more hooks there. Here the whole walk
 * the game makes anyway, after any change to its list, does the stamping, so only the game's own walk and the dirty mark
 * are hooked, and any doubt gives the game its whole walk. Sable's hook at the end of {@code compileSections} still runs,
 * on its own sections.
 * <p>
 * Used only for the game's own list (GameSectionWalk says which, and its number), with VisibleSectionsMixin and
 * SectionDirtyMixin both applied (CompileWalkMixin wraps the walk). Otherwise, and with the engine off, the game walks its
 * own list as it did. That trial was taken out the evening it went in, suspected of a pause as a world loaded, and the
 * same pause was then seen without it; {@code -Daetheris.dirtyWalk=false} gives the whole walk, to rule this in or out
 * quickly. Render thread only, but {@link #dirtied}.
 */
public final class GameCompileWalk {
	private static final DirtyWalk<SectionRenderDispatcher.RenderSection> WALK = new DirtyWalk<>(new DirtyWalk.Sections<>() {
		@Override
		public int stampedFor(SectionRenderDispatcher.RenderSection section) {
			return ((SectionStamp) section).aetheris$stampedFor();
		}

		@Override
		public int stampedAt(SectionRenderDispatcher.RenderSection section) {
			return ((SectionStamp) section).aetheris$stampedAt();
		}

		@Override
		public void stamp(SectionRenderDispatcher.RenderSection section, int walk, int place) {
			((SectionStamp) section).aetheris$stamp(walk, place);
		}

		@Override
		public boolean dirty(SectionRenderDispatcher.RenderSection section) {
			return section.isDirty();
		}
	});
	/** On unless {@code -Daetheris.dirtyWalk=false}, so that it can be ruled in or out in the game without a build. */
	private static final boolean ON = Boolean.parseBoolean(System.getProperty("aetheris.dirtyWalk", "true"));
	/** Whether both mixins this needs are applied. */
	private static boolean watched;

	private GameCompileWalk() {}

	/** A section was marked dirty (SectionDirtyMixin). Any thread. */
	public static void dirtied(SectionRenderDispatcher.RenderSection section) {
		WALK.dirtied(section);
	}

	/**
	 * The game's walk of {@code visible} to build its dirty sections, given only those that are dirty; or null, for the
	 * whole walk ({@link #whole}).
	 */
	public static ObjectListIterator<SectionRenderDispatcher.RenderSection> dirtyOnly(ObjectArrayList<SectionRenderDispatcher.RenderSection> visible) {
		return used(visible) ? WALK.dirtyOnly(visible, GameSectionWalk.listNumber()) : null;
	}

	/** The whole walk of {@code visible}, as {@code all}, the game's own iterator, goes through it: stamped as it goes. */
	public static ObjectListIterator<SectionRenderDispatcher.RenderSection> whole(ObjectArrayList<SectionRenderDispatcher.RenderSection> visible,
		ObjectListIterator<SectionRenderDispatcher.RenderSection> all) {
		if (!used(visible)) {
			WALK.lose();
			return all;
		}
		return WALK.stamped(visible, GameSectionWalk.listNumber(), all);
	}

	private static boolean used(ObjectArrayList<SectionRenderDispatcher.RenderSection> visible) {
		return ON && AetherisClient.drawsTerrain() && watched() && GameSectionWalk.isOwn(visible);
	}

	/** Forgets the list, when the world is replaced or closed. */
	public static void clear() {
		WALK.lose();
	}

	private static boolean watched() {
		// (a mixin is applied as its target class is loaded, so only a yes is kept)
		if (!watched)
			watched = AetherisMixinPlugin.applied("VisibleSectionsMixin") && AetherisMixinPlugin.applied("SectionDirtyMixin");
		return watched;
	}
}
