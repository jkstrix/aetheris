package com.comedymonkey.aetheris.integration;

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
 * on, before the game has rebuilt them) are found once a frame, and the walks are given those, in the same order.
 * The game asks each of them about each layer as it always did, so it draws exactly what it drew before.
 * <p>
 * Asked only while the engine draws the terrain (LevelRendererMixin); otherwise the game walks its own list, as if this
 * were not here. Render thread only.
 */
public final class GameSectionWalk {
	/** Bumped as the game starts drawing the world (LevelRendererMixin); the list is made again once in each. */
	private static long frame;
	private static long madeFor = -1;
	private static ObjectArrayList<SectionRenderDispatcher.RenderSection> madeFrom;
	private static int madeFromSize = -1;
	private static final ObjectArrayList<SectionRenderDispatcher.RenderSection> withGeometry = new ObjectArrayList<>();

	private GameSectionWalk() {}

	/** The game is starting to draw the world. */
	public static void frameBegun() {
		frame++;
	}

	/**
	 * What the game's walk of {@code visible} for one layer is to go through, starting at {@code index} as the game asked
	 * (0, forward; or the list's size, backward, for the translucent layer).
	 */
	public static ObjectListIterator<SectionRenderDispatcher.RenderSection> walk(ObjectArrayList<SectionRenderDispatcher.RenderSection> visible, int index) {
		if (madeFor != frame || madeFrom != visible || madeFromSize != visible.size()) {
			withGeometry.clear();
			for (int i = 0, n = visible.size(); i < n; i++) {
				SectionRenderDispatcher.RenderSection section = visible.get(i);
				if (!section.getCompiled().hasNoRenderableLayers())
					withGeometry.add(section);
			}
			madeFor = frame;
			madeFrom = visible;
			madeFromSize = visible.size();
		}
		// (from the start, or from the end, as the game asked of its own list)
		return withGeometry.listIterator(index == 0 ? 0 : withGeometry.size());
	}

	/** Forgets the list, when the world is replaced or closed. */
	public static void clear() {
		withGeometry.clear();
		madeFrom = null;
		madeFor = -1;
		madeFromSize = -1;
	}
}
