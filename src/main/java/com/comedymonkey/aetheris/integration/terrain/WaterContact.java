package com.comedymonkey.aetheris.integration.terrain;

import com.comedymonkey.aetheris.terrain.TerrainRenderer;
import com.comedymonkey.aetheris.terrain.WaterRipples;

import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.particle.Particle;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.client.ParticleStatus;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.AABB;

/**
 * What touches the water round the camera (batch 3 of the water's work, 2026-12-06: the owner's brief's "Ripple
 * propagation" and "Entity water interactions"). Once a game tick:
 * <ul>
 * <li>with Ripple Simulation on, tells the ripples' field (terrain.WaterRipples) where the top of the water is in each block
 * of its window round the camera, a part of the window each tick, and the window's new edge at once as it moves; and pokes
 * it where creatures and things go into the water or move through it, so that rings spread from them and wakes trail them;
 * <li>with Entity Splashes on, throws the game's own splash droplets up where something goes into the water, more and higher
 * for something bigger or faster, which fall back into it (the game's droplets go when they reach the water), a column of
 * them for something big coming in hard, and lays foam there (with Ripple Simulation on, which holds it).
 * </ul>
 * How hard something comes in: by its size (the cube root of its box's volume, which stands for its weight) and how fast it
 * is going down as it reaches the water, or what its fall would have given it where the game knows that (the player).
 * The game's own splash (Entity.doWaterSplashEffect) is left as it is: this is laid over it, and adds nothing for small
 * things, which the game's already suits.
 */
public final class WaterContact {
	/** How far from the camera things touching the water are looked at, in blocks. */
	static final double REACH = 30;
	/** How many of the window's blocks are looked at again each tick (all of them every eight ticks). */
	static final int COLUMNS_A_TICK = 512;
	/** How far above and below the camera the top of the water is looked for, in blocks. */
	static final int ABOVE = 16, BELOW = 24;

	private static final Int2ObjectOpenHashMap<double[]> seen = new Int2ObjectOpenHashMap<>();
	private static final BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
	private static final RandomSource random = RandomSource.create();
	private static ClientLevel level;
	private static long lastTick = Long.MIN_VALUE;
	private static int next;
	private static boolean windowGiven;
	/** How far over the place an item is drawn from its middle is drawn (ItemEntityRenderer, with the ground's model transform). */
	static final double ITEM_MIDDLE = 0.25;
	/** Whether items floating on water are drawn sitting in it (Items Sit in Water: ItemEntityRendererMixin). */
	private static volatile boolean itemsSit;

	private WaterContact() {}

	/** Each frame, before the world is drawn: what has to be done is done once a game tick. */
	public static void frame(Minecraft mc, TerrainRenderer renderer, double cameraX, double cameraY, double cameraZ, boolean ripples, boolean splashes,
		boolean sit) {
		itemsSit = sit;
		WaterRipples field = renderer.waterRipples();
		// (and what moves through the water parts the foam where waterfalls land, while there is any: terrain.WaterFoam)
		com.comedymonkey.aetheris.terrain.WaterFoam foam = renderer.waterFoam();
		boolean any = (ripples || splashes || foam.on()) && mc.level != null;
		field.on(ripples && mc.level != null);
		if (!any) {
			forget();
			return;
		}
		if (mc.level != level) {
			forget();
			level = mc.level;
		}
		long tick = level.getGameTime();
		if (tick == lastTick)
			return;
		lastTick = tick;
		int cameraBlockY = Mth.floor(cameraY);
		if (ripples)
			surfaces(field, Mth.floor(cameraX), cameraBlockY, Mth.floor(cameraZ));
		things(mc, ripples ? field : null, foam, splashes, cameraX, cameraY, cameraZ, tick);
	}

	private static void forget() {
		seen.clear();
		level = null;
		lastTick = Long.MIN_VALUE;
		windowGiven = false;
	}

	/** The window round the camera, its new edge looked at at once, and a share of the rest looked at again. */
	private static void surfaces(WaterRipples field, int cameraX, int cameraY, int cameraZ) {
		int firstX = cameraX - WaterRipples.BLOCKS / 2, firstZ = cameraZ - WaterRipples.BLOCKS / 2;
		int wasX = field.windowX(), wasZ = field.windowZ();
		boolean moved = !windowGiven || firstX != wasX || firstZ != wasZ;
		if (moved) {
			field.window(firstX, firstZ);
			for (int z = firstZ; z < firstZ + WaterRipples.BLOCKS; z++)
				for (int x = firstX; x < firstX + WaterRipples.BLOCKS; x++)
					if (!windowGiven || x < wasX || x >= wasX + WaterRipples.BLOCKS || z < wasZ || z >= wasZ + WaterRipples.BLOCKS)
						field.surface(x, z, top(x, z, cameraY));
			windowGiven = true;
		}
		int all = WaterRipples.BLOCKS * WaterRipples.BLOCKS;
		for (int i = 0; i < COLUMNS_A_TICK; i++, next = (next + 1) % all) {
			int x = firstX + next % WaterRipples.BLOCKS, z = firstZ + next / WaterRipples.BLOCKS;
			field.surface(x, z, top(x, z, cameraY));
		}
	}

	/**
	 * The top of the water in a block's column that ripples, near the camera's height: water whose top is open to the air
	 * (nothing lying on it, not ice nor a lily pad, whose water stays still: ShoreDistance); {@link WaterRipples#NO_WATER} for
	 * none, or where the camera is down in deeper water than that.
	 */
	static int top(int x, int z, int cameraY) {
		int highest = level.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z) - 1;
		int from = Math.min(highest, cameraY + ABOVE), to = Math.max(cameraY - BELOW, level.getMinBuildHeight());
		for (int y = from; y >= to; y--) {
			at.set(x, y, z);
			if (!level.getFluidState(at).is(FluidTags.WATER))
				continue;
			at.setY(y + 1);
			if (level.getFluidState(at).is(FluidTags.WATER))
				return WaterRipples.NO_WATER;
			BlockState above = level.getBlockState(at);
			return above.isAir() || above.getCollisionShape(level, at).isEmpty() ? y : WaterRipples.NO_WATER;
		}
		return WaterRipples.NO_WATER;
	}

	/** Things touching the water: going into it, and moving through its top. */
	private static void things(Minecraft mc, WaterRipples field, com.comedymonkey.aetheris.terrain.WaterFoam foam, boolean splashes, double cameraX,
		double cameraY, double cameraZ, long tick) {
		for (Entity entity : level.entitiesForRendering()) {
			if (entity.isSpectator() || entity.distanceToSqr(cameraX, cameraY, cameraZ) > REACH * REACH)
				continue;
			AABB box = entity.getBoundingBox();
			double[] before = seen.get(entity.getId());
			if (before == null)
				seen.put(entity.getId(), before = new double[] {box.minY, tick, 0, 0});
			double wasBottom = before[0], wasUp = before[3];
			boolean known = before[1] < tick;
			before[0] = box.minY;
			before[1] = tick;
			before[3] = entity.getY() - entity.yo;
			// the top of the water in its column, within its height
			int blockX = Mth.floor(entity.getX()), blockZ = Mth.floor(entity.getZ());
			int top = Integer.MIN_VALUE;
			double surface = 0;
			for (int y = Mth.floor(box.maxY) + 1; y >= Mth.floor(box.minY) - 1; y--) {
				at.set(blockX, y, blockZ);
				FluidState water = level.getFluidState(at);
				if (!water.is(FluidTags.WATER))
					continue;
				at.setY(y + 1);
				if (level.getFluidState(at).is(FluidTags.WATER))
					break;
				at.setY(y);
				top = y;
				surface = y + water.getHeight(level, at);
				break;
			}
			if (top == Integer.MIN_VALUE || box.minY > surface + 0.05)
				continue;
			double acrossX = entity.getX() - entity.xo, acrossZ = entity.getZ() - entity.zo, up = entity.getY() - entity.yo;
			float width = entity.getBbWidth(), size = (float) Math.cbrt(width * width * entity.getBbHeight());
			// (small things are given a little more than their size says, so a dropped item still shows)
			float shown = Math.max(size, 0.4f);
			// (going in is told by its bottom having been over the water a tick ago and being in it now, however far: a small
			// thing falling fast is under the water the first tick it is in it. The owner, 2026-12-07: "dropped items should
			// also create ripples")
			if (known && wasBottom > surface + 0.02 && up < -0.02) {
				// going in: how fast it was falling, or what its fall gave it where the game knows (the player)
				double down = Math.max(-up, Math.sqrt(0.16 * entity.fallDistance) * 0.9);
				float hard = (float) Math.min(2.5, shown * down / 0.6);
				goingIn(mc, field, splashes, entity.getX(), entity.getZ(), top, surface, width, hard);
				foam.poke(entity.getX(), entity.getZ(), top, width + 0.8f, Math.min(1, hard));
				before[2] = tick;
				continue;
			}
			if (box.maxY < surface - 0.1)
				continue;
			// Moving through the top of the water: a wake behind it, and spray thrown off the front of something big going
			// fast. Bobbing in it, as a creature that floats does: each time it comes down onto the water a ring, and a splash
			// of droplets. The owner, 2026-12-07: "a cow would cause a large wake and lots of splashes and splashes and ripples
			// would happen every time it bobbed up and down".
			double moving = Math.sqrt(acrossX * acrossX + acrossZ * acrossZ);
			if (field != null && moving > 0.01)
				field.poke(entity.getX(), entity.getZ(), top, width * 0.7f + 0.2f, (float) (0.25 * Math.min(moving / 0.1, 2.5) * shown), 0);
			// (foam where waterfalls land parts round it, and closes behind: the owner's brief, 2026-12-07, "Swimming through
			// foam parts it")
			if (moving > 0.02)
				foam.poke(entity.getX(), entity.getZ(), top, width * 0.7f + 0.5f, (float) Math.min(1, moving / 0.12));
			if (splashes && moving > 0.06 && size > 0.5f && tick - before[2] >= 3) {
				before[2] = tick;
				double alongX = acrossX / moving, alongZ = acrossZ / moving;
				spray(mc, entity.getX() + alongX * width * 0.5, entity.getZ() + alongZ * width * 0.5, surface, width, (float) Math.min(moving / 0.15, 2) * size);
			}
			// (an item is drawn held to the water's top, not bobbing (itemOffset): its bobbing is not shown in the water either)
			boolean drawnBobbing = !(entity instanceof net.minecraft.world.entity.item.ItemEntity);
			// (an item floating sends out a small ring now and then, as a thing lying on water does)
			if (!drawnBobbing && field != null && tick - before[2] >= 25 && (tick + entity.getId()) % 25 == 0) {
				before[2] = tick;
				field.poke(entity.getX(), entity.getZ(), top, 0.4f, 0.06f, 0);
			}
			if (drawnBobbing && up < -0.015) {
				float bob = (float) Math.min(1.5, -up / 0.06) * shown;
				if (field != null)
					field.poke(entity.getX(), entity.getZ(), top, width * 0.8f + 0.25f, 0.45f * bob, 0);
			}
			// (the bob's foot: coming down, and slowing hard as the water takes it)
			if (drawnBobbing && wasUp < -0.02 && up > wasUp + 0.012 && tick - before[2] >= 6) {
				before[2] = tick;
				float bob = (float) Math.min(1.5, -wasUp / 0.06) * shown;
				if (field != null)
					field.poke(entity.getX(), entity.getZ(), top, width * 1.6f + 0.4f, 0.2f * bob, splashes ? Math.min(0.6f, 0.35f * bob) : 0);
				if (splashes)
					bobbing(mc, entity.getX(), entity.getZ(), surface, width, bob);
			}
		}
		// (what has not been seen for a few seconds is let go)
		seen.values().removeIf(each -> each[1] < tick - 100);
	}

	/**
	 * Something going into the water: a ring set going (with Ripple Simulation), and with Entity Splashes droplets thrown up
	 * and foam laid. The owner, 2026-12-07, of a cow falling in: "you just dropped a whole cow and it's like you dropped a
	 * pebble".
	 *
	 * @param hard how hard it comes in: about 0.2 for a dropped item, 0.5 for the player stepping in, 1 for a fall of a few
	 *        blocks, 2 for a long fall or something big coming in fast
	 */
	static void goingIn(Minecraft mc, WaterRipples field, boolean splashes, double x, double z, int top, double surface, float width, float hard) {
		// (a sharp dip where it went in, and a wide shallow one round it, so that big things send out long rings as well as
		// short ones)
		float radius = Math.max(0.45f, width * 0.9f + 0.25f);
		float strength = (float) Math.pow(Math.max(hard, 0.2f), 0.8);
		if (field != null) {
			field.poke(x, z, top, radius, 0.6f * strength, 0);
			field.poke(x, z, top, radius * 2.5f, 0.3f * strength, splashes ? Mth.clamp(hard * 0.6f, 0, 0.9f) : 0);
		}
		if (!splashes)
			return;
		float share = share(mc), big = Math.min(width, 1.5f);
		// droplets thrown up and out round its edge, bigger for a bigger splash
		int ring = Math.round(Math.max(6, Math.min(160, 40 * hard * Math.max(1, width * 2))) * share);
		for (int i = 0; i < ring; i++) {
			double turn = random.nextDouble() * Math.PI * 2, out = (0.08 + 0.14 * random.nextDouble()) * (0.6 + 0.5 * hard);
			double from = width * 0.5 + 0.15 * random.nextDouble();
			droplet(mc, x + Math.cos(turn) * from, surface + 0.05, z + Math.sin(turn) * from, Math.cos(turn) * out,
				Math.min(0.6, (0.16 + 0.18 * hard) * (0.7 + 0.5 * random.nextDouble())), Math.sin(turn) * out, 1 + 0.7 * Math.min(hard, 2) * big);
		}
		// something big, or anything coming in hard: a column of them from within where it went in
		if (hard >= 1.2f || hard >= 0.6f && width >= 0.6f) {
			int column = Math.round(Math.min(120, 45 * hard * Math.max(1, width)) * share);
			for (int i = 0; i < column; i++) {
				double turn = random.nextDouble() * Math.PI * 2, from = random.nextDouble() * width * 0.5, out = 0.01 + 0.05 * random.nextDouble();
				droplet(mc, x + Math.cos(turn) * from, surface + 0.05, z + Math.sin(turn) * from, Math.cos(turn) * out,
					0.4 + 0.12 * Math.min(hard, 2.5) + 0.2 * random.nextDouble(), Math.sin(turn) * out, 1.5 + random.nextDouble() * big);
			}
		}
	}

	/** Something bobbing in the water coming down onto it: droplets thrown up and out round it, more and higher for a bigger bob. */
	private static void bobbing(Minecraft mc, double x, double z, double surface, float width, float bob) {
		int count = Math.round((6 + 24 * Math.min(bob, 1.5f) * Math.max(1, width)) * share(mc));
		for (int i = 0; i < count; i++) {
			double turn = random.nextDouble() * Math.PI * 2, out = 0.05 + 0.08 * random.nextDouble(), from = width * 0.5 + 0.1 * random.nextDouble();
			droplet(mc, x + Math.cos(turn) * from, surface + 0.05, z + Math.sin(turn) * from, Math.cos(turn) * out,
				0.12 + 0.16 * random.nextDouble() * Math.min(bob, 1.5f), Math.sin(turn) * out, 1 + 0.6 * Math.min(bob, 1.5f));
		}
	}

	/** Spray thrown off the front of something big moving through the water, out to its sides. */
	private static void spray(Minecraft mc, double x, double z, double surface, float width, float strength) {
		int count = Math.round((4 + 10 * strength) * share(mc));
		for (int i = 0; i < count; i++) {
			double turn = random.nextDouble() * Math.PI * 2, out = 0.06 + 0.08 * random.nextDouble();
			droplet(mc, x + Math.cos(turn) * width * 0.3, surface + 0.05, z + Math.sin(turn) * width * 0.3, Math.cos(turn) * out,
				0.1 + 0.12 * random.nextDouble() * strength, Math.sin(turn) * out, 1 + 0.5 * strength);
		}
	}

	/** How many of the droplets asked for are thrown, by the game's Particles setting: all, a third, or none. */
	static float share(Minecraft mc) {
		ParticleStatus status = mc.options.particles().get();
		return status == ParticleStatus.MINIMAL ? 0 : status == ParticleStatus.DECREASED ? 0.33f : 1;
	}

	/**
	 * How far to move an item floating on water as it is drawn (ItemEntityRendererMixin), so that it sits on the water's top,
	 * half under, and stays there: where the game has it rise and fall twice over, the item itself bobbing as the water
	 * pushes it up and lets it sink, and its drawing lifted by the bob the game gives every item lying about, so that it
	 * hovered over the water and jittered. Held to the top of the water in its block instead, without either bob. NaN for an
	 * item not floating (lying on the ground, sunk, out of the water), which is drawn as the game draws it, and with Items Sit
	 * in Water off. The owner, 2026-12-07: "Items ... should never float above the water"; "if in water replace it with one
	 * that tracks the water top, it doesn't need to bob".
	 */
	public static float itemOffset(net.minecraft.world.entity.item.ItemEntity item, float partial) {
		if (!itemsSit || item.onGround() || item.level() == null)
			return Float.NaN;
		double y = Mth.lerp(partial, item.yOld, item.getY());
		at.set(Mth.floor(Mth.lerp(partial, item.xOld, item.getX())), Mth.floor(y + 0.5), Mth.floor(Mth.lerp(partial, item.zOld, item.getZ())));
		// the top of the water it floats in: the highest water within a block or so of it with no water over it
		for (int i = 0; i < 3; i++, at.move(0, -1, 0)) {
			FluidState water = item.level().getFluidState(at);
			if (!water.is(FluidTags.WATER))
				continue;
			int blockY = at.getY();
			at.setY(blockY + 1);
			boolean under = item.level().getFluidState(at).is(FluidTags.WATER);
			at.setY(blockY);
			if (under)
				return Float.NaN;
			double surface = blockY + water.getHeight(item.level(), at);
			// (only an item at the top of the water: one sunk well below it, or above it falling in, is left alone)
			if (y < surface - 0.6 || y > surface + 0.3)
				return Float.NaN;
			// on still water in open water, the top as the swell has it there (WaterSwell), or the waves rose over it
			double swell = WaterSwell.heightAt(item.level(), Mth.lerp(partial, item.xOld, item.getX()), blockY, Mth.lerp(partial, item.zOld, item.getZ()));
			if (!Double.isNaN(swell))
				surface += swell;
			// the game draws it lifted by its bob, and its middle a quarter of a block over the place it is drawn from (half
			// of its height as it lies about, a flat item's or a block's alike): the bob taken back out, and the place moved
			// so that its middle is a little over the water's top, its lower part in the water
			float bob = Mth.sin((item.getAge() + partial) / 10.0f + item.bobOffs) * 0.1f + 0.1f;
			return (float) (surface - ITEM_MIDDLE + 0.04 - y) - bob;
		}
		return Float.NaN;
	}

	/**
	 * One of the game's splash droplets, thrown this way and drawn this many times its size: it falls back as the game's do,
	 * and goes when it reaches the water.
	 */
	static void droplet(Minecraft mc, double x, double y, double z, double speedX, double speedY, double speedZ, double scale) {
		Particle drop = mc.particleEngine.createParticle(ParticleTypes.SPLASH, x, y, z, 0, 0, 0);
		if (drop == null)
			return;
		drop.setParticleSpeed(speedX, speedY, speedZ);
		drop.setLifetime(40 + random.nextInt(20));
		drop.scale((float) scale);
	}
}
