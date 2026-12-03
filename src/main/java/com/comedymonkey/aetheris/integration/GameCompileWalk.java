package com.comedymonkey.aetheris.integration;

import java.util.List;

import com.comedymonkey.aetheris.mixin.AetherisMixinPlugin;

import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;

import it.unimi.dsi.fastutil.objects.ObjectListIterator;

/**
 * The game's {@code compileSections}, which walks every visible section each frame to build those marked dirty, given
 * only the visible sections that are dirty, in the same order (review of the CPU at 32 chunks,
 * docs/reviews/2026-12-03-cpu-at-32-chunks.md, change D). How, and why the game then builds and schedules exactly what it
 * did, is DirtySectionWalk's; this is where the game's own calls reach it:
 * <ul>
 * <li>a section marked dirty, by its {@code setDirty} or made again (moved, emptied) by its {@code reset}, on whatever
 * thread (mixin.RenderSectionMixin: the only places the game sets the mark; a cancelled build sets it on a worker);</li>
 * <li>the list made again, in {@code LevelRenderer.applyFrustum}, and each section the visibility graph adds to it there
 * (mixin.CompileSectionsMixin, mixin.SectionOcclusionGraphMixin);</li>
 * <li>sections added to its end by the graph's update in {@code setupRender} (mixin.CompileSectionsMixin);</li>
 * <li>and the walk itself, a wrap of its {@code iterator} call in {@code compileSections}, the method's one
 * (mixin.CompileSectionsMixin).</li>
 * </ul>
 * Those are all the places the game changes the list or the mark (CompileWalkTargetsTest holds them to the game's
 * bytecode); the list is also emptied when the world is replaced, which shows as a list shorter than its stamps say,
 * and the full walk is given back until it is next made. Of the mods here, only Veil touches the list, putting its own in
 * the game's place while it draws the world from another camera, and a walk of that is the full walk; Sable's hook on
 * {@code compileSections} runs after the walk and builds its own sections. The game's list itself is never changed.
 * <p>
 * Switched on by -Daetheris.compileDirtyOnly=true, off by default until it is measured. The switch is read where the
 * mixins are applied (AetherisMixinPlugin.COMPILE_DIRTY_ONLY): off, the three mixins are not applied at all and the game's
 * code is as it was; on, the walk is used once all three are applied, and the full walk is given if any one is not.
 */
public final class GameCompileWalk {
	private static final DirtySectionWalk<SectionRenderDispatcher.RenderSection> WALK = new DirtySectionWalk<>(new DirtySectionWalk.Sections<>() {
		@Override
		public int stampedFor(SectionRenderDispatcher.RenderSection section) {
			return ((SectionStamp) section).aetheris$stampedFor();
		}

		@Override
		public int stampedAt(SectionRenderDispatcher.RenderSection section) {
			return ((SectionStamp) section).aetheris$stampedAt();
		}

		@Override
		public void stamp(SectionRenderDispatcher.RenderSection section, int list, int place) {
			((SectionStamp) section).aetheris$stamp(list, place);
		}

		@Override
		public boolean dirty(SectionRenderDispatcher.RenderSection section) {
			return section.isDirty();
		}
	});
	/** Whether all three mixins have been applied; asked again until they have (one asked of a broken game says no). */
	private static volatile boolean hooked;

	private GameCompileWalk() {}

	/**
	 * Whether the walk is in use: the switch on and all three mixins applied. Each is applied as its class is loaded, and
	 * every call here comes from one of them once the game has sections, by which time all three classes are loaded.
	 */
	private static boolean on() {
		if (hooked)
			return true;
		if (AetherisMixinPlugin.applied("CompileSectionsMixin") && AetherisMixinPlugin.applied("SectionOcclusionGraphMixin")
			&& AetherisMixinPlugin.applied("RenderSectionMixin"))
			hooked = true;
		return hooked;
	}

	/** A section was marked dirty. Any thread. */
	public static void dirtied(SectionRenderDispatcher.RenderSection section) {
		if (on())
			WALK.dirtied(section);
	}

	public static void rebuildBegun(List<SectionRenderDispatcher.RenderSection> visible) {
		if (on())
			WALK.rebuildBegun(visible);
	}

	public static void added(List<SectionRenderDispatcher.RenderSection> visible, int before, SectionRenderDispatcher.RenderSection section) {
		if (on())
			WALK.added(visible, before, section);
	}

	public static void rebuildEnded(List<SectionRenderDispatcher.RenderSection> visible) {
		if (on())
			WALK.rebuildEnded(visible);
	}

	public static int appendBegun(List<SectionRenderDispatcher.RenderSection> visible) {
		return visible.size();
	}

	public static void appendEnded(List<SectionRenderDispatcher.RenderSection> visible, int from) {
		if (on())
			WALK.appendEnded(visible, from);
	}

	/** The walk to give {@code compileSections}, or null for its own walk of the whole list. */
	public static ObjectListIterator<SectionRenderDispatcher.RenderSection> walk(List<SectionRenderDispatcher.RenderSection> visible) {
		return on() ? WALK.walk(visible) : null;
	}
}
