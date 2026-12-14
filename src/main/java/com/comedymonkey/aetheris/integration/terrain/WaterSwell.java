package com.comedymonkey.aetheris.integration.terrain;

import org.joml.Quaternionf;

import com.comedymonkey.aetheris.integration.AetherisClient;
import com.comedymonkey.aetheris.terrain.RendererSettings;
import com.comedymonkey.aetheris.terrain.TerrainRenderer;

import it.unimi.dsi.fastutil.longs.Long2ByteOpenHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.vehicle.Boat;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;

/**
 * The swell of still water (lib/water.glsl's waterSwell, moved by terrain/forward.vert) worked out on the game's side, so
 * that what floats on the water rides it. The swell moves only the water as it is drawn, and the game knows nothing of it:
 * it floats a boat on flat water, and in open water, where the rollers stand about two thirds of a block high, the crests
 * rose over the boat's sides and its riders sat in the wave (the owner, 2026-12-14: "the boat gets swallowed by the
 * waves"). Now a boat and whoever rides it are drawn raised, lowered and tilted with the water under the boat
 * (mixin.EntityRenderDispatcherMixin), and an item floating on the water sits on the swell (WaterContact.itemOffset).
 * <p>
 * The sums are the shader's, step for step: the six trains of waves, the frame's clock (uTime.x, AetherisClient.clock),
 * the swell's size at a corner from how far the corner is from the shore (ShoreDistance, lib/water.glsl's
 * waterSwellSize), none where ice or a lily pad lies on the water, and only at the corners that lie at still water's
 * height, which the game works out from the water round the corner (LiquidBlockRenderer). The surface between a block's
 * four corners is taken as flat between them, as the water drawn is. Only while the engine draws the swell (its lighting
 * and Water Ripples on); otherwise nothing is moved. Render thread only.
 */
public final class WaterSwell {
	/** Each train: how many waves cross 1024 blocks east and south, how many beats in 180 seconds, how high (lib/water.glsl). */
	static final double[][] TRAINS = {{14, 8, 17, 0.090}, {-20, 16, 21, 0.070}, {36, -16, 26, 0.050}, {-40, -50, 34, 0.030},
		{88, 52, 43, 0.020}, {-96, 128, 53, 0.012}};
	private static final double TURN = Math.PI * 2;
	/** Where still water's surface lies in its block, and how near a corner must be to it to rise and fall (terrain/forward.vert). */
	private static final float STILL = 0.8889f, STILL_NEAR = 0.02f;
	/** How far either side of a boat's middle the water is read for its tilt, in blocks: about half its length. */
	private static final double REACH = 0.7;

	private static boolean on;
	private static float scale, seconds;
	private static Level level;
	private static long tick = Long.MIN_VALUE;
	/** Each water cell's distance from the shore (0 to ShoreDistance.FAR), and whether something lies on it, for this tick. */
	private static final Long2ByteOpenHashMap SHORE = new Long2ByteOpenHashMap();
	private static final byte LIDDED = -1;
	private static final BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();

	private WaterSwell() {}

	/** Each frame, before the world is drawn: whether the swell is drawn, how strongly, and the frame's clock. */
	public static void frame(Minecraft mc, TerrainRenderer renderer) {
		RendererSettings settings = renderer.settings();
		on = mc.level != null && settings != null && settings.engineLighting() && settings.waterRipples() > 0;
		if (!on) {
			level = null;
			SHORE.clear();
			return;
		}
		scale = settings.waterRipples();
		seconds = (float) (AetherisClient.clock(mc, mc.getTimer().getGameTimeDeltaPartialTick(false)) % 3600) / 20f;
		// (what the shore is made of changes only with the world, which is read again each tick)
		if (mc.level != level || mc.level.getGameTime() != tick) {
			level = mc.level;
			tick = mc.level.getGameTime();
			SHORE.clear();
		}
	}

	/** lib/water.glsl's waterSwell at a place in the world, at the swell's unit size. */
	static double swell(double x, double z) {
		// (the trains' lengths divide 1024 blocks: the place wrapped to keep it precise far from the world's origin)
		double px = x - 1024 * Math.floor(x / 1024), pz = z - 1024 * Math.floor(z / 1024);
		double height = 0;
		for (double[] train : TRAINS) {
			double phase = train[0] * (TURN / 1024) * px + train[1] * (TURN / 1024) * pz + train[2] * (TURN / 180) * seconds;
			height += train[3] * Math.sin(phase);
		}
		return height;
	}

	/**
	 * How far the drawn surface of the water at a place is above still water's, in blocks: the swell of the top of the water
	 * in the block at that place in the layer {@code y}; NaN where that block has no top of water to be moved (not water,
	 * or water under water) or the swell is not drawn.
	 */
	public static double heightAt(Level world, double x, int y, double z) {
		// (and only while the engine draws: switched to vanilla, nothing is moved, whatever was last worked out)
		if (!on || world != level || !AetherisClient.drawsTerrain())
			return Double.NaN;
		int bx = Mth.floor(x), bz = Mth.floor(z);
		if (!water(world, bx, y, bz) || water(world, bx, y + 1, bz))
			return Double.NaN;
		double fx = x - bx, fz = z - bz;
		double westNorth = corner(world, bx, y, bz, -1, -1), eastNorth = corner(world, bx, y, bz, 1, -1), westSouth = corner(world, bx, y, bz, -1, 1),
			eastSouth = corner(world, bx, y, bz, 1, 1);
		return Mth.lerp(fz, Mth.lerp(fx, westNorth, eastNorth), Mth.lerp(fx, westSouth, eastSouth));
	}

	/**
	 * How far a corner of a block's top of water is moved: {@code eastward} and {@code southward} -1 or 1 say which corner.
	 * Nought for a corner that does not lie at still water's height, or one that something lying on the water holds still.
	 */
	private static double corner(Level world, int bx, int y, int bz, int eastward, int southward) {
		// the corner's height as the game draws it (LiquidBlockRenderer.calculateAverageHeight, from this block's side), less
		// the thousandth the game takes off its tops
		float own = cellHeight(world, bx, y, bz), across = cellHeight(world, bx, y, bz + southward), along = cellHeight(world, bx + eastward, y, bz);
		float height = averageHeight(world, own, across, along, bx + eastward, y, bz + southward) - 0.001f;
		if (Math.abs(height - STILL) >= STILL_NEAR)
			return 0;
		int cornerX = bx + (eastward > 0 ? 1 : 0), cornerZ = bz + (southward > 0 ? 1 : 0);
		// how far it is from the shore, as the mesher wrote it on the vertex (ShoreDistance.at), and how open that makes it
		int least = ShoreDistance.FAR;
		for (int dz = -1; dz <= 0; dz++)
			for (int dx = -1; dx <= 0; dx++) {
				byte shore = shore(world, cornerX + dx, y, cornerZ + dz);
				if (shore == LIDDED)
					return 0;
				least = Math.min(least, shore);
			}
		int material = Math.min(255, least * 255 / ShoreDistance.FAR);
		float open = Mth.clamp((material / 255.0f * 8.0f - 1.0f) / 6.0f, 0.0f, 1.0f);
		return swell(cornerX, cornerZ) * (0.35 + 2.2 * open) * scale;
	}

	/** LiquidBlockRenderer.getHeight for water: 1 under water, its own height, 0 for what is not solid, -1 for what is. */
	private static float cellHeight(Level world, int x, int y, int z) {
		at.set(x, y, z);
		FluidState fluid = world.getFluidState(at);
		if (fluid.is(FluidTags.WATER)) {
			at.setY(y + 1);
			return world.getFluidState(at).is(FluidTags.WATER) ? 1.0f : fluid.getOwnHeight();
		}
		BlockState state = world.getBlockState(at);
		return state.isSolid() ? -1.0f : 0.0f;
	}

	/** LiquidBlockRenderer.calculateAverageHeight, the block across the corner at x, y, z. */
	private static float averageHeight(Level world, float own, float one, float two, int x, int y, int z) {
		if (two >= 1.0f || one >= 1.0f)
			return 1.0f;
		float[] sum = new float[2];
		if (two > 0.0f || one > 0.0f) {
			float corner = cellHeight(world, x, y, z);
			if (corner >= 1.0f)
				return 1.0f;
			weigh(sum, corner);
		}
		weigh(sum, own);
		weigh(sum, two);
		weigh(sum, one);
		return sum[0] / sum[1];
	}

	/** LiquidBlockRenderer.addWeightedHeight. */
	private static void weigh(float[] sum, float height) {
		if (height >= 0.8f) {
			sum[0] += height * 10.0f;
			sum[1] += 10.0f;
		} else if (height >= 0.0f) {
			sum[0] += height;
			sum[1]++;
		}
	}

	/**
	 * A cell's distance from the shore in its layer, counted along the grid to the nearest place that is not water, up to
	 * ShoreDistance.FAR (ShoreDistance.measure); LIDDED for water with something lying on it (ice, a lily pad).
	 */
	private static byte shore(Level world, int x, int y, int z) {
		long key = BlockPos.asLong(x, y, z);
		if (SHORE.containsKey(key))
			return SHORE.get(key);
		byte found;
		if (!water(world, x, y, z)) {
			found = 0;
		} else {
			at.set(x, y + 1, z);
			if (!world.getBlockState(at).isAir() && !world.getFluidState(at).is(FluidTags.WATER)) {
				found = LIDDED;
			} else {
				found = ShoreDistance.FAR;
				search: for (int r = 1; r < ShoreDistance.FAR; r++)
					for (int dx = -r; dx <= r; dx++) {
						int dz = r - Math.abs(dx);
						if (!water(world, x + dx, y, z + dz) || dz != 0 && !water(world, x + dx, y, z - dz)) {
							found = (byte) r;
							break search;
						}
					}
			}
		}
		SHORE.put(key, found);
		return found;
	}

	private static boolean water(Level world, int x, int y, int z) {
		at.set(x, y, z);
		return world.getFluidState(at).is(FluidTags.WATER);
	}

	/**
	 * How a boat, or anything riding one, is to be moved as it is drawn this frame, from the place it is drawn at: raised or
	 * lowered with the water under the boat and tilted as the water there slopes, about the boat's middle. False, and
	 * nothing written, for what is not in a boat on still water.
	 *
	 * @param turn written: the tilt
	 * @param move written: where the boat's middle is from the place the thing is drawn at (x, y, z), and how far it is
	 *             raised (the fourth)
	 */
	public static boolean ride(Entity entity, float partial, Quaternionf turn, double[] move) {
		if (!on || !(entity.getRootVehicle() instanceof Boat boat) || boat.level() != level)
			return false;
		double x = Mth.lerp(partial, boat.xOld, boat.getX()), y = Mth.lerp(partial, boat.yOld, boat.getY()), z = Mth.lerp(partial, boat.zOld, boat.getZ());
		// the layer of the water the boat floats on: its top within half a block of the boat's bottom
		int layer = Mth.floor(y - STILL + 0.5);
		double middle = heightAt(level, x, layer, z);
		if (Double.isNaN(middle))
			return false;
		double east = heightAt(level, x + REACH, layer, z), west = heightAt(level, x - REACH, layer, z), south = heightAt(level, x, layer, z + REACH),
			north = heightAt(level, x, layer, z - REACH);
		// (past the edge of the still water the slope is read from the middle)
		double slopeX = ((Double.isNaN(east) ? middle : east) - (Double.isNaN(west) ? middle : west)) / (2 * REACH);
		double slopeZ = ((Double.isNaN(south) ? middle : south) - (Double.isNaN(north) ? middle : north)) / (2 * REACH);
		turn.rotationTo(0, 1, 0, (float) -slopeX, 1, (float) -slopeZ);
		move[0] = x - Mth.lerp(partial, entity.xOld, entity.getX());
		move[1] = y - Mth.lerp(partial, entity.yOld, entity.getY());
		move[2] = z - Mth.lerp(partial, entity.zOld, entity.getZ());
		move[3] = middle;
		return true;
	}
}
