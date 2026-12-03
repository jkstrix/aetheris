package com.comedymonkey.aetheris.far.render;

import java.nio.ByteBuffer;

/**
 * The ray tracer as far terrain knows it: what far terrain gives the rays' world, patch by patch, and the cover it is
 * told every frame ({@link FarRays}; docs/phases/14-far-terrain-in-the-ray-scene.md). The terrain's tracer
 * (terrain.SunTracer) is one; far terrain is given it by its owner ({@link FarTerrainRenderer#setTracer}) and names
 * nothing of the terrain's (review TD16: the terrain owns far terrain, and far terrain does not use the terrain). A
 * tracer that does not take far terrain does nothing with any of it.
 * <p>
 * All of it is called on the render thread.
 */
public interface FarRayWorld {
	/** How a patch of far terrain is in the rays' world ({@link #farShown}): not at all, all of it, or all but where the game draws. */
	int FAR_HIDDEN = 0, FAR_WHOLE = 1, FAR_PARTLY_COVERED = 2;

	/**
	 * A patch of far terrain, new or with a new mesh, for the sun's, the moon's and mirrored rays to meet
	 * (docs/phases/14-far-terrain-in-the-ray-scene.md): its quads as {@link FarRayMesh} packs them, eight bytes a
	 * vertex. It is in the rays' world once {@link #farShown} has said how; until a new mesh is built the old one is.
	 *
	 * @param patch    a number the caller chooses for it
	 * @param vertices only read during the call
	 * @param level    its level of detail: a column is two to that power blocks wide
	 * @param originX  the world's block its first column begins at, east and south
	 */
	default void farStored(long patch, ByteBuffer vertices, int quadCount, int level, long originX, long originZ) {}

	/**
	 * How a patch of far terrain is in the rays' world from now on: {@link #FAR_HIDDEN} (not at all: the game's terrain is
	 * drawn over all of it, or a finer patch has taken its place), {@link #FAR_WHOLE}, or {@link #FAR_PARTLY_COVERED}: in it,
	 * but passed by in the chunks the game's own terrain is drawn for ({@link #farCover}), as far terrain is drawn.
	 */
	default void farShown(long patch, int how) {}

	/** A patch of far terrain is gone. */
	default void farReleased(long patch) {}

	/**
	 * Which chunks the game's own terrain is drawn for, as far terrain is told ({@link FarTerrainRenderer}: a bit a
	 * chunk, 128 by 128, each chunk at its coordinates' lowest seven bits), with what else rays into far terrain need. Given
	 * every frame far terrain is in the rays' world.
	 *
	 * @param cover       2,048 bytes; only read during the call
	 * @param coverBlocks nearer the camera than this many blocks over the ground, far terrain in a chunk the bits mark is passed by
	 * @param clearBlocks nearer the camera than this, over the ground, there is no far terrain a ray could meet
	 * @param topY        the highest block of far terrain in the rays' world
	 */
	default void farCover(ByteBuffer cover, float coverBlocks, float clearBlocks, float topY) {}
}
