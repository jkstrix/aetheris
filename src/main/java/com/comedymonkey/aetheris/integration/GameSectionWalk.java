package com.comedymonkey.aetheris.integration;

import java.util.List;

import com.comedymonkey.aetheris.mixin.AetherisMixinPlugin;

import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;

import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.ObjectListIterator;

/**
 * The game's sections that it walks to draw a terrain layer, while the engine draws the terrain: only those it has any
 * geometry for (review of the CPU at 32 chunks, docs/reviews/2026-12-03-cpu-at-32-chunks.md, change B).
 * <p>
 * The game draws each terrain layer by walking its whole list of visible sections and asking each whether it has that
 * layer: solid, the two cutouts, translucent, tripwire, and any layer another mod draws through the same method (Veil
 * does). While the engine draws the terrain the game builds its sections without geometry, so every one of those walks,
 * 27,733 sections at 32 chunks, finds next to nothing, at about 0.2 ms a walk. Here the visible sections that have any
 * geometry at all (Sable's plots while the game draws them, and every section in the moment after the engine is switched
 * on, before the game has rebuilt them) are found, and the walks are given those, in the same order. The game asks each
 * of them about each layer as it always did, so it draws exactly what it drew before.
 * <p>
 * That list is kept from frame to frame (KeptSections; docs/analysis/2026-12-09-extra-fps-same-picture.md, section 3)
 * and found again only when the game's list is made again or added to, or a section's compiled state gains or loses its
 * geometry. VisibleSectionsMixin tells of the first, CompiledSectionMixin of the second. Without both, and for a list
 * that is not the game's own, it is found again once a frame, as before. The same list serves the translucent sort's
 * walk, and the visible sections that list block entities are kept the same way for the block entities' walk.
 * <p>
 * Asked only while the engine draws the terrain (LevelRendererMixin); otherwise the game walks its own list, as if this
 * were not here. Render thread only, but {@link #compiledChanged}.
 */
public final class GameSectionWalk {
	/** Bumped as the game starts drawing the world (LevelRendererMixin). */
	private static long frame;
	/** Bumped each time the game empties its list of visible sections or makes it again (VisibleSectionsMixin). */
	private static long list;
	/** The game's own list, as last told of: another mod's in its place (Veil's) changes untold, so it is never kept. */
	private static List<?> own;
	/** Whether both mixins that keep the list true are applied. */
	private static boolean watched;
	private static final KeptSections<SectionRenderDispatcher.RenderSection> withGeometry = new KeptSections<>(
		section -> !section.getCompiled().hasNoRenderableLayers());
	private static final KeptSections<SectionRenderDispatcher.RenderSection> withBlockEntities = new KeptSections<>(
		section -> !section.getCompiled().getRenderableBlockEntities().isEmpty());

	private GameSectionWalk() {}

	/** The game is starting to draw the world. */
	public static void frameBegun() {
		frame++;
	}

	/** The game has made its list of visible sections, {@code visible}, again for a new view. */
	public static void listMade(List<?> visible) {
		list++;
		own = visible;
	}

	/** The game has emptied its list of visible sections, as everything is rebuilt. */
	public static void listChanged() {
		list++;
	}

	/** A section's compiled state was replaced, {@code was} by {@code now} (CompiledSectionMixin). Any thread. */
	public static void compiledChanged(Object was, Object now) {
		if (!(was instanceof SectionRenderDispatcher.CompiledSection before) || !(now instanceof SectionRenderDispatcher.CompiledSection after)) {
			withGeometry.changed();
			withBlockEntities.changed();
			return;
		}
		if (before.hasNoRenderableLayers() != after.hasNoRenderableLayers())
			withGeometry.changed();
		if (before.getRenderableBlockEntities().isEmpty() != after.getRenderableBlockEntities().isEmpty())
			withBlockEntities.changed();
	}

	/**
	 * What the game's walk of {@code visible} for one layer is to go through, starting at {@code index} as the game asked
	 * (0, forward; or the list's size, backward, for the translucent layer).
	 */
	public static ObjectListIterator<SectionRenderDispatcher.RenderSection> walk(ObjectArrayList<SectionRenderDispatcher.RenderSection> visible, int index) {
		ObjectArrayList<SectionRenderDispatcher.RenderSection> sections = withGeometry.of(visible, frame, list, watched(visible));
		// (from the start, or from the end, as the game asked of its own list)
		return sections.listIterator(index == 0 ? 0 : sections.size());
	}

	/**
	 * What the game's walk of {@code visible} to sort its translucent sections again is to go through, while the camera
	 * moves (TranslucentResortMixin): the same sections with any geometry, in the same order. The game sorts again the
	 * first 15 it meets that it asks to and that have a translucent layer. A section without geometry has none, so it is
	 * the same 15 sorted, in the same order. The game's question of such a section only cancels a sort still waiting from
	 * before it lost its geometry; a rebuild or a reset cancels that already, but for a sort asked while the rebuild was
	 * queued, which then fills an index buffer of a layer the section no longer has and the game does not draw (and the
	 * game's own walk reaches it only if it has not yet sorted 15).
	 */
	public static ObjectListIterator<SectionRenderDispatcher.RenderSection> resortWalk(ObjectArrayList<SectionRenderDispatcher.RenderSection> visible) {
		return withGeometry.of(visible, frame, list, watched(visible)).iterator();
	}

	/**
	 * What the game's walk of {@code visible} to draw block entities is to go through (BlockEntityWalkMixin): the visible
	 * sections whose compiled state lists any, in the same order; or null, for the game's own list, where that cannot be
	 * kept true (another mod's list in the game's place, or the hooks missing). The game draws nothing for a section
	 * whose list is empty, so it draws the same block entities in the same order.
	 */
	public static ObjectListIterator<SectionRenderDispatcher.RenderSection> blockEntityWalk(ObjectArrayList<SectionRenderDispatcher.RenderSection> visible) {
		return watched(visible) ? withBlockEntities.of(visible, frame, list, true).iterator() : null;
	}

	/** Forgets the lists, when the world is replaced or closed. */
	public static void clear() {
		list++;
		own = null;
		withGeometry.forget();
		withBlockEntities.forget();
		GameCompileWalk.clear();
	}

	/** The number of the game's list as it is now: a new one each time it is emptied or made again. */
	static long listNumber() {
		return list;
	}

	/** Whether {@code visible} is the game's own list, as last told of (not another mod's in its place). */
	static boolean isOwn(List<?> visible) {
		return visible == own;
	}

	/** Whether every change to {@code visible} and to its sections is heard of. */
	private static boolean watched(List<?> visible) {
		// (a mixin is applied as its target class is loaded, so only a yes is kept)
		if (!watched)
			watched = AetherisMixinPlugin.applied("VisibleSectionsMixin") && AetherisMixinPlugin.applied("CompiledSectionMixin");
		return watched && visible == own;
	}
}
