package com.comedymonkey.aetheris.integration.terrain;

import java.util.HashMap;
import java.util.Map;

import net.minecraft.core.BlockPos;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.material.FlowingFluid;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.Vec3;

/**
 * The flow of a section's water, for living water (LivingWater, shaders/lib/living_water.glsl): which way and how fast it
 * goes at each corner, how stirred it is there, how much water feeds each fall, where falls land and how hard, and where
 * foam is. Worked out a layer at a time, only for layers that have water, while the section is meshed, from the game's own
 * flow (FluidState.getFlow: the way the water's level falls among its neighbours).
 * <p>
 * A corner is shared by four blocks, and takes the water of all of them together: so the two faces that meet at it agree,
 * and the flow turns smoothly from block to block, as connected water does.
 */
final class WaterFlow {
	/** Around a fall's lip, how far each way its feed is counted, in blocks. */
	private static final int FEED_REACH = 3;
	/** How far from the section a fall's landing is looked for: as far as the hardest landing's rings reach. */
	private static final int IMPACT_REACH = 8;
	/** How far upstream foam is carried from, in blocks; and so how far outside the section its sources are looked for. */
	private static final int FOAM_REACH = 6;
	/** What a step downstream leaves of foam. */
	private static final float FOAM_KEPT = 0.78f;

	private final BlockAndTintGetter region;
	private final BlockPos origin;
	/** A layer's cells: the section's 16 across, and {@link #margin} more on every side. */
	private final int margin, side;
	private final Map<Integer, Layer> layers = new HashMap<>();
	private final BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
	/** How much water feeds each falling column measured so far, and how far it has fallen, by block (fall). */
	private final Map<Long, float[]> falls = new HashMap<>();
	/** Each layer's landings, as x, z (the middle of the block) and strength, three numbers to a landing. */
	private final Map<Integer, float[]> landings = new HashMap<>();
	/** Each layer's foam at every corner of the section (17 by 17). */
	private final Map<Integer, float[]> foams = new HashMap<>();

	/** One layer's cells: the flow east and south, whether there is water, falling water, and a drop under the water. */
	private static final class Layer {
		final float[] east, south;
		final boolean[] water, falling, drop;

		Layer(int cells) {
			east = new float[cells];
			south = new float[cells];
			water = new boolean[cells];
			falling = new boolean[cells];
			drop = new boolean[cells];
		}
	}

	/** @param wide whether foam is wanted, whose sources are looked for well outside the section */
	WaterFlow(BlockAndTintGetter region, BlockPos origin, boolean wide) {
		this.region = region;
		this.origin = origin;
		this.margin = wide ? FOAM_REACH + 2 : 1;
		this.side = 16 + 2 * margin;
	}

	/**
	 * The flow at a corner, as the high byte of a water vertex's material: east then south, each in four bits, -7 to 7 over
	 * 7 with 8 added (so it is never 0, which says there is none: terrain/forward.vert).
	 *
	 * @param x where the vertex is within the section, in blocks
	 */
	int flowAt(float x, float y, float z) {
		float[] flow = flowVector(layer(y), Math.round(x), Math.round(z));
		return quantised(flow[0]) | quantised(flow[1]) << 4;
	}

	/** The flow east and south at a corner (within the section, or up to the margin outside it), its four blocks' together. */
	private float[] flowVector(Layer layer, int cornerX, int cornerZ) {
		float east = 0, south = 0;
		int count = 0;
		for (int dz = -1; dz <= 0; dz++)
			for (int dx = -1; dx <= 0; dx++) {
				int cell = cell(cornerX + dx + margin, cornerZ + dz + margin);
				if (cell < 0 || !layer.water[cell])
					continue;
				east += layer.east[cell];
				south += layer.south[cell];
				count++;
			}
		return count > 0 ? new float[] {east / count, south / count} : new float[2];
	}

	/**
	 * How stirred the water is at a corner, 0 to 15: where the flows of its four blocks disagree (water turning, meeting or
	 * splitting), where water runs into something that is not water, and where it runs down towards a fall.
	 */
	int energyAt(float x, float y, float z) {
		return Math.round(energy(layer(y), Math.round(x), Math.round(z)) * 15);
	}

	private float energy(Layer layer, int cornerX, int cornerZ) {
		float east = 0, south = 0, lengths = 0, into = 0;
		int count = 0;
		boolean drop = false;
		int[] cells = new int[4];
		int n = 0;
		for (int dz = -1; dz <= 0; dz++)
			for (int dx = -1; dx <= 0; dx++)
				cells[n++] = cell(cornerX + dx + margin, cornerZ + dz + margin);
		for (int i = 0; i < 4; i++) {
			int cell = cells[i];
			if (cell < 0 || !layer.water[cell])
				continue;
			float e = layer.east[cell], s = layer.south[cell];
			east += e;
			south += s;
			lengths += (float) Math.sqrt(e * e + s * s);
			count++;
			drop |= layer.drop[cell] || layer.falling[cell];
			// running into a neighbour among the four that is not water: how squarely
			for (int j = 0; j < 4; j++) {
				int other = cells[j];
				if (j == i || other < 0 || layer.water[other])
					continue;
				int ix = i & 1, iz = i >> 1, jx = j & 1, jz = j >> 1;
				float wx = jx - ix, wz = jz - iz, length = (float) Math.sqrt(wx * wx + wz * wz);
				into = Math.max(into, (e * wx + s * wz) / length);
			}
		}
		if (count == 0)
			return 0;
		float mean = (float) Math.sqrt(east * east + south * south) / count, typical = lengths / count;
		float disagree = typical > 0.05f ? 1 - mean / typical : 0;
		float energy = disagree * 1.2f + Math.max(0, into) * 0.6f + (drop ? 0.45f * Math.max(typical, 0.4f) : 0);
		return Math.min(1, energy);
	}

	/** Whether the block a face at this point of the section belongs to is falling water. */
	boolean fallingAt(float x, float y, float z) {
		return fallingBlock((int) Math.floor(x), (int) Math.floor(y), (int) Math.floor(z));
	}

	/** Whether a block, within the section or up to the margin outside it, is falling water. */
	boolean fallingBlock(int x, int y, int z) {
		Layer layer = layers.computeIfAbsent(y, this::measure);
		int cell = cell(x + margin, z + margin);
		return cell >= 0 && layer.falling[cell];
	}

	/**
	 * How much water feeds the fall a block of falling water belongs to, 0 to 1: the water lying round the lip it pours
	 * over (the first water above its column that is not falling), each block counted by how full it is. A single source
	 * spilling off a pillar is next to none, a stream a good deal, a river or a lake going over a cliff all of it. (The
	 * owner, 2026-12-06: a fall's sheet's thickness "should be influenced by the amount of water behind them", the water
	 * feeding it.)
	 *
	 * @param x the block, within the section; up to a section's width outside it on every side
	 */
	float feed(int x, int y, int z) {
		return fall(x, y, z)[0];
	}

	/** A falling column's feed (as {@link #feed}) and how far its water has fallen to this block, in blocks. */
	private float[] fall(int x, int y, int z) {
		float[] known = falls.get(key(x, y, z));
		if (known != null)
			return known;
		int worldX = origin.getX() + x, worldZ = origin.getZ() + z, top = origin.getY() + y;
		// up the column while it is falling water: the first water above that is not falling is its lip
		while (top + 1 < region.getMaxBuildHeight()) {
			at.set(worldX, top + 1, worldZ);
			if (!falling(region.getFluidState(at)))
				break;
			top++;
		}
		at.set(worldX, top + 1, worldZ);
		float feed = region.getFluidState(at).is(FluidTags.WATER) ? lipFeed(worldX, top + 1, worldZ) : 0;
		// (every block of the column walked has the same lip, so a tall fall is walked once a section, not once a block)
		int lip = top - origin.getY() + 1;
		for (int k = y; k < lip; k++)
			falls.put(key(x, k, z), new float[] {feed, lip - k});
		return falls.get(key(x, y, z));
	}

	/**
	 * How much water pours over a lip, 0 to 1: the water lying round it, each block counted by how full it is.
	 *
	 * @param worldX the lip, in the world
	 */
	private float lipFeed(int worldX, int y, int worldZ) {
		return lipFeed(region, at, worldX, y, worldZ);
	}

	/** As {@link #lipFeed(int, int, int)}, in any world (WaterfallSpray's, the client's), {@code at} its to move. */
	static float lipFeed(net.minecraft.world.level.BlockGetter region, BlockPos.MutableBlockPos at, int worldX, int y, int worldZ) {
		float full = 0;
		for (int dz = -FEED_REACH; dz <= FEED_REACH; dz++)
			for (int dx = -FEED_REACH; dx <= FEED_REACH; dx++) {
				at.set(worldX + dx, y, worldZ + dz);
				FluidState there = region.getFluidState(at);
				if (there.is(FluidTags.WATER))
					full += there.getAmount() / 8f;
			}
		// (a lone source and the four spills round it come to about four and a half: that is a trickle, and nothing)
		return Math.max(0, Math.min(1, (full - 3) / 24));
	}

	/**
	 * How hard water lands, 0 to 1: mostly by how far it has fallen, which is how fast it comes down (a thin fall from
	 * high up still lands hard: the owner, 2026-12-06, of a single source's tall fall, "This long drop should have
	 * turbulence too"), and the more for the more water coming down.
	 *
	 * @param drop how far it has fallen, in blocks
	 * @param feed how much water feeds it (feed)
	 */
	static float landingStrength(float drop, float feed) {
		return (float) Math.min(1, Math.max(0.25, Math.sqrt(drop / 12))) * (0.55f + 0.45f * feed);
	}

	/**
	 * How much energy a fall lands with, 0 to 1, for what it throws up and leaves on the water (Waterfall Foam, and the
	 * spray and mist to come): by how far the water falls and how much feeds it, and nothing at all for a drop of a block or
	 * two. The owner's brief, 2026-12-07: "A 1-2 block step makes almost nothing ... A 3-6 block fall makes a small foam
	 * ring and light spray. A tall, wide fall makes a dense white churn". (Not landingStrength, which is never under a
	 * seventh however short the drop, as the water's own stirring wants it; by it short drops threw as much as middling
	 * ones: the owner, 2026-12-07, "Short drops have way too many particles".)
	 *
	 * @param drop how far it has fallen, in blocks
	 * @param feed how much water feeds it (feed)
	 */
	static float fallEnergy(float drop, float feed) {
		if (drop <= 2)
			return 0;
		return (float) Math.pow(Math.min(1, (drop - 2) / 10), 0.7) * (0.5f + 0.5f * Math.max(0, Math.min(1, feed)));
	}

	/**
	 * Whether a face of level or flowing water (not falling) is a small step's: water ending over lower water a block
	 * down, which the game does not make a fall of (the upper water just stops at a face over the lower). Then how much
	 * water pours over it (lipFeed, halved: a step's sheet is a shallow one), for the face to sheet down as a fall's does;
	 * otherwise -1. (The owner, 2026-12-06, of such a step: "Small falls have no turbulance".)
	 *
	 * @param x the water block the face belongs to, within the section
	 * @param outX which way the face faces, east (1) or west (-1), or 0
	 * @param outZ south (1) or north (-1), or 0
	 */
	float stepFeed(int x, int y, int z, int outX, int outZ) {
		int worldX = origin.getX() + x, worldY = origin.getY() + y, worldZ = origin.getZ() + z;
		at.set(worldX, worldY, worldZ);
		FluidState here = region.getFluidState(at);
		if (!here.is(FluidTags.WATER) || falling(here) || !stepAhead(worldX, worldY, worldZ, outX, outZ))
			return -1;
		return 0.5f * lipFeed(worldX, worldY, worldZ);
	}

	/** Whether the place beside a block of water, this way, is open with water a block below it: a step down. */
	private boolean stepAhead(int worldX, int worldY, int worldZ, int outX, int outZ) {
		at.set(worldX + outX, worldY, worldZ + outZ);
		if (region.getFluidState(at).is(FluidTags.WATER) || !region.getBlockState(at).getCollisionShape(region, at).isEmpty())
			return false;
		at.setY(worldY - 1);
		FluidState below = region.getFluidState(at);
		return below.is(FluidTags.WATER) && !falling(below);
	}

	/**
	 * How close a corner is to where a fall lands in the water of its layer, 0 to 31: 31 at the landing, falling off to 0
	 * as far out as that landing's rings reach, which is the farther the harder it lands (the higher the fall and the more
	 * water feeds it). Of several landings, the one the corner is closest to so.
	 */
	int impactAt(float x, float y, float z) {
		return Math.round(closeness(layerOf(y), Math.round(x), Math.round(z)) * 31);
	}

	/** How close a corner is to its layer's nearest landing, 0 to 1, as {@link #impactAt}; and, in strength, how hard that lands. */
	private float closeness(int layerY, int cornerX, int cornerZ) {
		float[] found = landings.computeIfAbsent(layerY, this::landings);
		float best = 0;
		for (int i = 0; i < found.length; i += 3) {
			float dx = cornerX - found[i], dz = cornerZ - found[i + 1], strength = found[i + 2];
			float reach = 2 + 6 * strength, near = 1 - (float) Math.sqrt(dx * dx + dz * dz) / reach;
			best = Math.max(best, near);
		}
		return best;
	}

	/** How hard the landing a corner is closest to lands, 0 to 1 (0 with none in reach). */
	private float landingStrength(int layerY, int cornerX, int cornerZ) {
		float[] found = landings.computeIfAbsent(layerY, this::landings);
		float best = 0, strength = 0;
		for (int i = 0; i < found.length; i += 3) {
			float dx = cornerX - found[i], dz = cornerZ - found[i + 1];
			float near = 1 - (float) Math.sqrt(dx * dx + dz * dz) / (2 + 6 * found[i + 2]);
			if (near > best) {
				best = near;
				strength = found[i + 2];
			}
		}
		return strength;
	}

	/**
	 * Where falls land in a layer's water, near the section: falling water coming down onto water that is not falling (a
	 * pool, a stream), or onto ground, where it spreads out in this layer; and small steps' feet, where water a block up
	 * ends over this water (the game makes no fall of those). How hard: landingStrength.
	 */
	private float[] landings(int layerY) {
		float[] found = new float[48];
		int count = 0;
		int y = origin.getY() + layerY;
		for (int z = -IMPACT_REACH; z < 16 + IMPACT_REACH; z++)
			for (int x = -IMPACT_REACH; x < 16 + IMPACT_REACH; x++) {
				at.set(origin.getX() + x, y, origin.getZ() + z);
				FluidState here = region.getFluidState(at);
				if (!here.is(FluidTags.WATER))
					continue;
				int columnY;
				if (falling(here)) {
					// falling water on ground: it lands here, and spreads out in this layer
					at.setY(y - 1);
					if (region.getFluidState(at).is(FluidTags.WATER))
						continue;
					columnY = layerY;
				} else {
					at.setY(y + 1);
					FluidState above = region.getFluidState(at);
					if (!falling(above)) {
						// A small step pouring onto this water from beside it: the water a block up, on the ledge beside, that
						// ends over this. It lands at the step's foot, softly (a block's drop).
						if (above.is(FluidTags.WATER))
							continue;
						int worldX = origin.getX() + x, worldZ = origin.getZ() + z;
						for (int side = 0; side < 4; side++) {
							int dx = side == 0 ? 1 : side == 1 ? -1 : 0, dz = side == 2 ? 1 : side == 3 ? -1 : 0;
							at.set(worldX + dx, y + 1, worldZ + dz);
							FluidState upper = region.getFluidState(at);
							if (!upper.is(FluidTags.WATER) || falling(upper))
								continue;
							at.setY(y);
							if (region.getFluidState(at).is(FluidTags.WATER))
								continue;
							float strength = landingStrength(1, lipFeed(worldX + dx, y + 1, worldZ + dz));
							if (count + 3 > found.length)
								found = java.util.Arrays.copyOf(found, found.length * 2);
							found[count++] = x + 0.5f + 0.5f * dx;
							found[count++] = z + 0.5f + 0.5f * dz;
							found[count++] = strength;
						}
						continue;
					}
					// water with a fall coming down onto it
					columnY = layerY + 1;
				}
				float[] fall = fall(x, columnY, z);
				float strength = landingStrength(fall[1], fall[0]);
				if (count + 3 > found.length)
					found = java.util.Arrays.copyOf(found, found.length * 2);
				found[count++] = x + 0.5f;
				found[count++] = z + 0.5f;
				found[count++] = strength;
			}
		return java.util.Arrays.copyOf(found, count);
	}

	/**
	 * How much foam there is at a corner, 0 to 7: made where the water is stirred hard (where flows turn, meet, split on
	 * something or run down towards a fall) and where falls land, and carried down the flow from there, less of it at each
	 * block, so it trails away downstream of what made it. (The pattern the shader draws it in moves with the water: lib/
	 * living_water.glsl, livingFoam.)
	 */
	int foamAt(float x, float y, float z) {
		int cornerX = Math.round(x), cornerZ = Math.round(z);
		if (cornerX < 0 || cornerZ < 0 || cornerX > 16 || cornerZ > 16)
			return 0;
		float[] foam = foams.computeIfAbsent(layerOf(y), this::foam);
		return Math.round(foam[cornerZ * 17 + cornerX] * 7);
	}

	private float[] foam(int layerY) {
		Layer layer = layers.computeIfAbsent(layerY, this::measure);
		// what makes foam at each corner from FOAM_REACH outside the section to as far beyond it
		int grid = 17 + 2 * FOAM_REACH;
		float[] made = new float[grid * grid];
		for (int gz = 0; gz < grid; gz++)
			for (int gx = 0; gx < grid; gx++) {
				int cornerX = gx - FOAM_REACH, cornerZ = gz - FOAM_REACH;
				float stirred = energy(layer, cornerX, cornerZ);
				float fromStirring = 0.75f * smoothstep(0.45f, 1.0f, stirred);
				float near = closeness(layerY, cornerX, cornerZ);
				float fromLanding = near > 0 ? landingStrength(layerY, cornerX, cornerZ) * smoothstep(0.0f, 0.8f, near) : 0;
				made[gz * grid + gx] = Math.max(fromStirring, fromLanding);
			}
		// each of the section's corners: what is made there, and what is carried down to it from upstream
		float[] foam = new float[17 * 17];
		for (int cornerZ = 0; cornerZ <= 16; cornerZ++)
			for (int cornerX = 0; cornerX <= 16; cornerX++) {
				float most = made[(cornerZ + FOAM_REACH) * grid + cornerX + FOAM_REACH], kept = 1;
				float px = cornerX, pz = cornerZ;
				for (int step = 1; step <= FOAM_REACH; step++) {
					float[] flow = flowVector(layer, Math.round(px), Math.round(pz));
					float speed = (float) Math.sqrt(flow[0] * flow[0] + flow[1] * flow[1]);
					if (speed < 0.1f)
						break;
					px -= flow[0] / speed;
					pz -= flow[1] / speed;
					int gx = Math.round(px) + FOAM_REACH, gz = Math.round(pz) + FOAM_REACH;
					if (gx < 0 || gz < 0 || gx >= grid || gz >= grid)
						break;
					kept *= FOAM_KEPT;
					most = Math.max(most, made[gz * grid + gx] * kept);
				}
				foam[cornerZ * 17 + cornerX] = most;
			}
		return foam;
	}

	private static float smoothstep(float edge0, float edge1, float x) {
		float t = Math.max(0, Math.min(1, (x - edge0) / (edge1 - edge0)));
		return t * t * (3 - 2 * t);
	}

	static boolean falling(FluidState fluid) {
		return fluid.is(FluidTags.WATER) && fluid.hasProperty(FlowingFluid.FALLING) && fluid.getValue(FlowingFluid.FALLING);
	}

	private static long key(int x, int y, int z) {
		return (long) (x + 64) << 42 | (long) (y + 4096) << 21 | (z + 64);
	}

	/** The layer of the block a vertex belongs to: a surface vertex is most of the way up its block (ShoreDistance's). */
	private static int layerOf(float y) {
		return (int) Math.floor(y - 0.01f);
	}

	private Layer layer(float y) {
		return layers.computeIfAbsent(layerOf(y), this::measure);
	}

	private int cell(int cx, int cz) {
		return cx < 0 || cz < 0 || cx >= side || cz >= side ? -1 : cz * side + cx;
	}

	private static int quantised(float value) {
		return Math.max(-7, Math.min(7, Math.round(value * 7))) + 8;
	}

	private Layer measure(int layerY) {
		Layer layer = new Layer(side * side);
		int y = origin.getY() + layerY;
		for (int cz = 0; cz < side; cz++)
			for (int cx = 0; cx < side; cx++) {
				at.set(origin.getX() + cx - margin, y, origin.getZ() + cz - margin);
				FluidState fluid = region.getFluidState(at);
				if (!fluid.is(FluidTags.WATER))
					continue;
				int index = cz * side + cx;
				layer.water[index] = true;
				layer.falling[index] = falling(fluid);
				Vec3 flow = fluid.getFlow(region, at);
				layer.east[index] = (float) flow.x;
				layer.south[index] = (float) flow.z;
				// flowing water with nothing under it, or falling water, runs down here
				if (!fluid.isSource()) {
					at.setY(y - 1);
					FluidState below = region.getFluidState(at);
					layer.drop[index] = region.getBlockState(at).isAir() || falling(below);
				}
				// and so does water at the top of a small step, beside a place open over lower water
				if (!layer.drop[index] && !layer.falling[index]) {
					int worldX = origin.getX() + cx - margin, worldZ = origin.getZ() + cz - margin;
					layer.drop[index] = stepAhead(worldX, y, worldZ, 1, 0) || stepAhead(worldX, y, worldZ, -1, 0) || stepAhead(worldX, y, worldZ, 0, 1)
						|| stepAhead(worldX, y, worldZ, 0, -1);
				}
			}
		return layer;
	}
}
