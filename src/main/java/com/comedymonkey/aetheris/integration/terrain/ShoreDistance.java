package com.comedymonkey.aetheris.integration.terrain;

import java.util.HashMap;
import java.util.Map;

import net.minecraft.core.BlockPos;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.BlockAndTintGetter;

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

	private final BlockAndTintGetter region;
	private final BlockPos origin;
	private final Map<Integer, byte[]> layers = new HashMap<>();
	/** For each layer measured, which of its cells are water with something lying on it (ice, a lily pad). */
	private final Map<Integer, boolean[]> covered = new HashMap<>();
	/** What {@link #at} answers for a corner of water that has something lying on it: such water does not move at all. */
	static final int COVERED = 1;
	private final BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();

	/**
	 * Living water's switches as they were when the section began (LivingWater), and its flow, worked out once asked for.
	 * None for a moving structure's water, whose shaders are built without living water (terrain.MovingStructures) and
	 * would read what it writes as something else.
	 */
	private final int living;
	private WaterFlow flow;

	ShoreDistance(BlockAndTintGetter region, BlockPos origin, boolean world) {
		this.region = region;
		this.origin = origin;
		this.living = world ? LivingWater.bits() : 0;
	}

	private WaterFlow flow() {
		if (flow == null)
			flow = new WaterFlow(region, origin, (living & LivingWater.FOAM) != 0);
		return flow;
	}

	/**
	 * Living water's flow at a water vertex, for the high byte of its material (WaterFlow.flowAt); 0 while the flow's
	 * motion is off, when nothing of it is written.
	 */
	int flowAt(float x, float y, float z) {
		return (living & LivingWater.FLOW) == 0 ? 0 : flow().flowAt(x, y, z);
	}

	/**
	 * What a water vertex carries in its ambient occlusion's byte (which water has none of: 255 there as it always was
	 * while waterfalls' landings and foam are off): how close the corner is to where a fall lands, in the low five bits
	 * (WaterFlow.impactAt), and how much foam is there, in the high three (WaterFlow.foamAt). terrain/forward.vert reads it
	 * so wherever the face's record says either is on.
	 */
	int livingOcclusion(float x, float y, float z) {
		if ((living & (LivingWater.IMPACTS | LivingWater.FOAM)) == 0)
			return 255;
		int impact = (living & LivingWater.IMPACTS) != 0 ? flow().impactAt(x, y, z) : 0;
		int foam = (living & LivingWater.FOAM) != 0 ? flow().foamAt(x, y, z) : 0;
		return impact | foam << 5;
	}

	/**
	 * What a water face's record carries for living water (shifted into its second word's bits 8 to 31: QuadWriter): the
	 * switches, whether it is falling water's, and with turbulence on how stirred each corner is, four bits each. 0 with
	 * every switch off.
	 *
	 * @param corners the face's four corners, x y z first, within the section
	 */
	int faceBits(float[][] corners, float normalX, float normalY, float normalZ) {
		if (living == 0)
			return 0;
		int bits = living;
		if ((living & LivingWater.FALLS) != 0) {
			// (the block the face belongs to: a little in from its middle, against the way it faces)
			float x = 0, y = 0, z = 0;
			for (float[] corner : corners) {
				x += corner[0] / 4;
				y += corner[1] / 4;
				z += corner[2] / 4;
			}
			// (the game draws a water block's sides twice, the second time turned to face into the block: so the falling
			// block is on whichever side of the face it is; the other is never water, or the side would not be drawn)
			float inward = flow().fallingAt(x - normalX * 0.1f, y - normalY * 0.1f, z - normalZ * 0.1f) ? -0.1f
				: flow().fallingAt(x + normalX * 0.1f, y + normalY * 0.1f, z + normalZ * 0.1f) ? 0.1f : 0;
			if (inward != 0) {
				bits |= LivingWater.FALLING;
				// A fall's side: in place of how stirred each corner is (which only level water uses), how much water feeds
				// the fall there, so its sheet is as thick as that (lib/living_water.glsl). Each corner takes its own column's
				// and the column beside it along the face's, where that is falling too: so a wide fall's sheet is one sheet.
				if (Math.abs(normalY) < 0.5f)
					return bits | sheetFeed(corners, x + normalX * inward, y, z + normalZ * inward, Math.abs(normalX) > 0.5f) << 8;
			} else if (Math.abs(normalY) < 0.5f) {
				// A small step's face (WaterFlow.stepFeed): it sheets down as a fall's does, as thick as what pours over it.
				// (Its water is on whichever side of the face it is, as a fall's is.)
				int outX = Math.round(normalX), outZ = Math.round(normalZ);
				int blockY = (int) Math.floor(y);
				float feed = flow().stepFeed((int) Math.floor(x - normalX * 0.1f), blockY, (int) Math.floor(z - normalZ * 0.1f), outX, outZ);
				if (feed < 0)
					feed = flow().stepFeed((int) Math.floor(x + normalX * 0.1f), blockY, (int) Math.floor(z + normalZ * 0.1f), -outX, -outZ);
				if (feed >= 0) {
					int nibble = Math.round(feed * 15);
					return bits | LivingWater.FALLING | (nibble | nibble << 4 | nibble << 8 | nibble << 12) << 8;
				}
			}
		}
		if ((living & LivingWater.TURBULENCE) != 0)
			for (int i = 0; i < 4; i++)
				bits |= flow().energyAt(corners[i][0], corners[i][1], corners[i][2]) << (8 + 4 * i);
		return bits;
	}

	/**
	 * A fall's side's feed at each of its corners, four bits each (WaterFlow.feed), the corners in the face's order.
	 *
	 * @param x a point within the block the face belongs to, within the section
	 * @param facingX whether the face faces east or west (so runs north to south), else south or north
	 */
	private int sheetFeed(float[][] corners, float x, float y, float z, boolean facingX) {
		int blockX = (int) Math.floor(x), blockY = (int) Math.floor(y), blockZ = (int) Math.floor(z);
		float own = flow().feed(blockX, blockY, blockZ);
		int bits = 0;
		for (int i = 0; i < 4; i++) {
			// the column beside this one on the corner's side, along the face
			int side = (facingX ? corners[i][2] > blockZ + 0.5f : corners[i][0] > blockX + 0.5f) ? 1 : -1;
			int besideX = facingX ? blockX : blockX + side, besideZ = facingX ? blockZ + side : blockZ;
			float feed = flow().fallingBlock(besideX, blockY, besideZ) ? (own + flow().feed(besideX, blockY, besideZ)) / 2 : own;
			bits |= Math.round(feed * 15) << 4 * i;
		}
		return bits;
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
