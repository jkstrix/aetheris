package com.comedymonkey.worldrender.integration.terrain;

import java.util.HashMap;
import java.util.Map;

import net.minecraft.client.renderer.chunk.RenderChunkRegion;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.FluidTags;

/**
 * How far each corner of a section's water is from the shore, so that waves can be high in open water and die away
 * as they come in. Worked out a layer at a time, only for layers that have water, while the section is meshed.
 * <p>
 * The distance is counted in blocks along the grid from the nearest place at the same height that is not water, up to
 * {@link #FAR}. A corner is shared by four blocks, and takes the least of theirs, so the two quads that meet at a
 * corner always agree and the water's surface stays joined when it is moved.
 */
final class ShoreDistance {
	/** Distances are not counted beyond this many blocks: farther than that is simply open water. */
	static final int FAR = 8;
	/** A layer's cells: the section's 16 across, and a margin of FAR and one more on every side. */
	private static final int MARGIN = FAR + 1, SIDE = 16 + 2 * MARGIN;

	private final RenderChunkRegion region;
	private final BlockPos origin;
	private final Map<Integer, byte[]> layers = new HashMap<>();
	/** For each layer measured, which of its cells are water with something lying on it (ice, a lily pad). */
	private final Map<Integer, boolean[]> covered = new HashMap<>();
	/** What {@link #at} answers for a corner of water that has something lying on it: such water does not move at all. */
	static final int COVERED = 1;
	private final BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();

	ShoreDistance(RenderChunkRegion region, BlockPos origin) {
		this.region = region;
		this.origin = origin;
	}

	/**
	 * The engine's vertex "material" number for a water vertex: its corner's distance from the shore, 0 at the shore to
	 * 255 at {@link #FAR} blocks and beyond (terrain/forward.vert reads it back).
	 *
	 * @param x where the vertex is within the section, in blocks
	 */
	int at(float x, float y, float z) {
		// the layer of the block the vertex belongs to: a surface vertex is most of the way up its block
		int layer = (int) Math.floor(y - 0.01f);
		byte[] distances = layers.computeIfAbsent(layer, this::measure);
		int cornerX = Math.round(x) + MARGIN, cornerZ = Math.round(z) + MARGIN;
		boolean[] lids = covered.get(layer);
		int least = FAR;
		for (int dz = -1; dz <= 0; dz++)
			for (int dx = -1; dx <= 0; dx++) {
				// a corner one of whose four blocks is covered does not move: the covered quad and the open one beside it
				// share it, and must agree
				if (lids[(cornerZ + dz) * SIDE + cornerX + dx])
					return COVERED;
				least = Math.min(least, distances[(cornerZ + dz) * SIDE + cornerX + dx]);
			}
		return Math.min(255, least * 255 / FAR);
	}

	/** One layer: every cell's distance from the nearest cell that is not water, spreading out from those a block at a time. */
	private byte[] measure(int layer) {
		byte[] distances = new byte[SIDE * SIDE];
		boolean[] lids = new boolean[SIDE * SIDE];
		covered.put(layer, lids);
		int y = origin.getY() + layer;
		for (int cz = 0; cz < SIDE; cz++)
			for (int cx = 0; cx < SIDE; cx++) {
				at.set(origin.getX() + cx - MARGIN, y, origin.getZ() + cz - MARGIN);
				boolean water = region.getFluidState(at).is(FluidTags.WATER);
				distances[cz * SIDE + cx] = (byte) (water ? FAR : 0);
				// Water with ice on it has no waves. (It had: the owner's picture from under the ice showed the water's
				// surface hanging below the ice in a rippling sheet. "Waves should never go below the bottom of the ice layer.")
				if (water) {
					at.setY(y + 1);
					lids[cz * SIDE + cx] = !region.getBlockState(at).isAir() && !region.getFluidState(at).is(FluidTags.WATER);
				}
			}
		for (int pass = 1; pass < FAR; pass++)
			for (int cz = 0; cz < SIDE; cz++)
				for (int cx = 0; cx < SIDE; cx++) {
					int index = cz * SIDE + cx;
					if (distances[index] <= pass)
						continue;
					boolean nextToNearer = cx > 0 && distances[index - 1] == pass - 1 || cx < SIDE - 1 && distances[index + 1] == pass - 1
						|| cz > 0 && distances[index - SIDE] == pass - 1 || cz < SIDE - 1 && distances[index + SIDE] == pass - 1;
					if (nextToNearer)
						distances[index] = (byte) pass;
				}
		return distances;
	}
}
