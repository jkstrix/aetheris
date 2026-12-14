package com.comedymonkey.aetheris.integration;

import com.comedymonkey.aetheris.terrain.AddedLights;
import com.comedymonkey.aetheris.terrain.TerrainRenderer;

import net.minecraft.client.Minecraft;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.GlowSquid;

/**
 * Creatures that give light: the glow squid. The game draws one at full brightness but gives it no light to shed (its
 * light level is the renderer's own business, GlowSquidRenderer.getBlockLightLevel), so in the game and in the engine
 * alike it glowed in the dark and lit nothing (the owner: "squid glows just doesn't cast light"). Here each one near the
 * camera is a light source of the engine's, as a lamp is: where it is drawn this frame, in its own blue-green, shedding
 * as far as a dim lamp and stopped by terrain, and gone dark for as long as the squid is (it goes dark when hurt).
 * <p>
 * With {@link #MORE} on (review INT-11), others that give light in the same way: a blaze, a magma cube (the bigger the
 * farther), anything on fire, a fireball in flight, an allay; a light-giving block held by anyone but the player (another
 * player's torch on a server, a zombie with a lantern). Each is one light from the same 63 the lighting chooses among, so
 * where there are more than {@link #MOST} the nearest are given.
 * <p>
 * With {@link ItemLights#on} on, light-giving blocks lying on the ground as items and held in item frames, chosen by
 * {@link ItemLights} (at most its MOST more, piles as one, only what can light what is in view). (Items on the ground
 * were {@link #MORE}'s until then.) The renderer is told only when the lights given have changed.
 * <p>
 * Part of the engine's light sources: nothing is gathered while that setting is off.
 */
final class CreatureLights {
	/**
	 * Whether creatures and things other than the glow squid give light (review INT-11). New light where there was none, so
	 * a changed picture, for the owner to see: off by default; {@code -Daetheris.moreCreatureLights=true} turns it on. Each
	 * is one more light for the rays where it is among the nearest 63. Read once. On as well wherever the Nether's atmosphere
	 * is drawn (work list O4, the owner's decision of 2026-12-03): in a darker Nether this is how threats show.
	 */
	static final boolean MORE = Boolean.parseBoolean(System.getProperty("aetheris.moreCreatureLights", "false"));
	/** How far a glow squid's light reaches, in blocks. */
	private static final double REACH = 7;
	/** Its light, linear, as the engine adds it to what a surface receives. */
	private static final double RED = 0.16, GREEN = 0.62, BLUE = 0.56;
	/** The most creatures counted as lights at once: the nearest lights win places in the lighting anyway. */
	private static final int MOST = 24;
	/** No farther than the lighting looks for lights at all. */
	private static final double RANGE = 48;
	/**
	 * How far the light of a blaze, a magma cube of the least size and each size more, a thing on fire and a fireball reach,
	 * in blocks, as a light-giving block's level would (a fire block's is 15, a torch's 14).
	 */
	static final double BLAZE = 11, MAGMA_CUBE = 4, MAGMA_CUBE_SIZE = 2, MAGMA_CUBE_MOST = 12, BURNING = 10, FIREBALL = 10;
	/** An allay's light: how far it reaches, and its pale blue, linear, as the glow squid's is given. */
	static final double ALLAY = 6, ALLAY_RED = 0.30, ALLAY_GREEN = 0.55, ALLAY_BLUE = 0.75;
	/** Fire's colour relative to plain torchlight (integration.terrain.McTerrainSource's FIRE). */
	static final float[] FIRE = {1.1f, 0.8f, 0.55f};
	/** The Ender Dragon's fireball's colour relative to plain torchlight (its purple). */
	private static final float[] DRAGON = {0.85f, 0.45f, 1.2f};

	private static double[] lights = new double[(MOST + ItemLights.MOST) * AddedLights.NUMBERS];
	private static final ItemLights ITEMS = new ItemLights();
	/**
	 * The light each kind of item gives lying on the ground or in a frame, worked out once (itemLight): out of water and
	 * in it (a sea pickle gives light only in water), NONE for none.
	 */
	private static final java.util.IdentityHashMap<net.minecraft.world.item.Item, double[]> DRY = new java.util.IdentityHashMap<>(),
		WET = new java.util.IdentityHashMap<>();
	private static final double[] NONE = new double[0];
	/** The lights of items whose textures glow, as added lights, by the array GlowLights keeps for each. */
	private static final java.util.IdentityHashMap<float[], double[]> GLOWING = new java.util.IdentityHashMap<>();
	/** How many lights were given at the last update, and how many items were looked at for it. */
	private static int lastCount;

	/** For the dev remote's "lights": how many creature and item lights are given, and how many items were looked at. */
	static String describe() {
		return lastCount + " given (" + ITEMS.lookedAt() + " light-giving items in range and view looked at)";
	}

	/** How far each light kept is from the camera, squared, to keep the nearest. */
	private static final double[] apart = new double[MOST];
	private static boolean given;

	private CreatureLights() {}

	/** Each frame, before the world is lit: the creatures near the camera that give light, given to the renderer as light sources. */
	static void update(Minecraft mc, TerrainRenderer renderer, float partialTick, double cameraX, double cameraY, double cameraZ) {
		int count = 0;
		ITEMS.clear();
		// (MORE, or the Nether's atmosphere drawn)
		boolean more = MORE || NetherLook.on(mc);
		if (mc.level != null && AetherisConfig.LIGHT_SOURCES.get()) {
			boolean items = ItemLights.on();
			org.joml.Vector3f look = mc.gameRenderer.getMainCamera().getLookVector();
			double halfView = ItemLights.halfView(mc.options.fov().get() * Math.max(1.0, mc.options.fovEffectScale().get() * 1.15),
				mc.getWindow().getWidth() / (double) Math.max(1, mc.getWindow().getHeight()));
			// (the frame's list, which the entities' capture has usually made already)
			java.util.ArrayList<Entity> all = FrameEntities.of(mc.level);
			for (int e = 0; e < all.size(); e++) {
				Entity entity = all.get(e);
				// (glow squids alone, as they always were: the first so many; with more kinds, the nearest so many)
				if (!more && !items && count == MOST)
					break;
				if (entity.isInvisible())
					continue;
				double reach, red, green, blue;
				if (entity instanceof GlowSquid squid) {
					// (as the game brightens it again after it was hurt: over ten ticks)
					double glow = strength(squid.getDarkTicksRemaining());
					if (glow <= 0)
						continue;
					reach = REACH;
					red = RED * glow;
					green = GREEN * glow;
					blue = BLUE * glow;
				} else if (items && (entity instanceof net.minecraft.world.entity.item.ItemEntity || entity instanceof net.minecraft.world.entity.decoration.ItemFrame)) {
					offerItem(entity, partialTick, cameraX, cameraY, cameraZ, look, halfView);
					continue;
				} else {
					// (and what it wears or holds whose texture glows: GlowLights)
					double[] light = more ? moreLight(mc, entity) : null, worn = wornLight(mc, entity);
					if (worn != null && (light == null || worn[0] > light[0]))
						light = worn;
					if (light == null)
						continue;
					reach = light[0];
					red = light[1];
					green = light[2];
					blue = light[3];
				}
				double x = Mth.lerp(partialTick, entity.xOld, entity.getX()), y = Mth.lerp(partialTick, entity.yOld, entity.getY()) + entity.getBbHeight() * 0.5,
					z = Mth.lerp(partialTick, entity.zOld, entity.getZ());
				double dx = x - cameraX, dy = y - cameraY, dz = z - cameraZ;
				double away = dx * dx + dy * dy + dz * dz;
				if (away > (RANGE + reach) * (RANGE + reach))
					continue;
				if (count == MOST && !more)
					continue;
				count = keep(lights, apart, count, away, x, y, z, reach, red, green, blue);
			}
			if (items)
				count += ITEMS.choose(lights, count);
		}
		// (told only when there is something new to tell: the renderer chooses its lights again each time it is, and a
		// creature or an item keeping still gives the same light frame after frame)
		lastCount = count;
		boolean differs = ITEMS.changed(lights, count * AddedLights.NUMBERS);
		if (!differs && count > 0 == given)
			return;
		given = count > 0;
		renderer.setCreatureLights(count == 0 ? null : java.util.Arrays.copyOf(lights, count * AddedLights.NUMBERS));
	}

	/**
	 * Offers the light of a light-giving block lying on the ground as an item, or held in an item frame, to the items'
	 * choosing, if it can light anything in view. From the middle of the item as it is drawn this frame (the bobbing of an
	 * item at rest left out, so that its light keeps still), or from just in front of the frame.
	 */
	private static void offerItem(Entity entity, float partialTick, double cameraX, double cameraY, double cameraZ, org.joml.Vector3f look, double halfView) {
		net.minecraft.world.item.ItemStack stack;
		double x = Mth.lerp(partialTick, entity.xOld, entity.getX()), y = Mth.lerp(partialTick, entity.yOld, entity.getY()), z = Mth.lerp(partialTick, entity.zOld, entity.getZ());
		if (entity instanceof net.minecraft.world.entity.item.ItemEntity item) {
			stack = item.getItem();
			y += ITEM_HEIGHT;
		} else {
			net.minecraft.world.entity.decoration.ItemFrame frame = (net.minecraft.world.entity.decoration.ItemFrame) entity;
			stack = frame.getItem();
			net.minecraft.core.Direction facing = frame.getDirection();
			x += facing.getStepX() * FRAME_OUT;
			y += facing.getStepY() * FRAME_OUT;
			z += facing.getStepZ() * FRAME_OUT;
		}
		double[] light = itemLight(stack, entity.isInWater());
		if (light == NONE)
			return;
		double dx = x - cameraX, dy = y - cameraY, dz = z - cameraZ;
		double distance = Math.sqrt(dx * dx + dy * dy + dz * dz);
		if (distance > RANGE + light[0] || !ItemLights.inView(dx, dy, dz, light[0], look.x(), look.y(), look.z(), halfView))
			return;
		ITEMS.offer(x, y, z, distance - light[0], light[0], light[1], light[2], light[3]);
	}

	/** How far over an item's place its light is: about the middle of the item as the game draws it lying there, in blocks. */
	static final double ITEM_HEIGHT = 0.4;
	/**
	 * How much brighter an item's light is made than asAdded's, so that a torch lying on the floor lights it about as the
	 * same torch set down does. An added light falls off as Veil's do (lib/lighting.glsl), and the terrain's own lights
	 * are made stronger (1.7 times, and their hue made strong); taken as asAdded gives it, a dropped torch's pool was
	 * about half as bright as a placed torch's beside it (measured in the validation's room, 2026-12-03).
	 */
	static final double ITEM_BRIGHTNESS = 2.0;
	/** How far out from an item frame's place, the way it faces, its item's light is. */
	static final double FRAME_OUT = 0.15;

	/**
	 * The light an item gives on the ground or in a frame, as an added light (asAdded: how far it reaches, red, green,
	 * blue), or NONE: that of the block it would set down, as that block is when set down and nothing more is done to
	 * it. So a torch, a lantern, a sea lantern, glowstone, a jack o'lantern and the like give their light; a redstone
	 * lamp, a candle, a furnace and a respawn anchor, which are not lit when set down, give none, as in the game. Glow
	 * lichen is taken as it is set down, on a face (as a block with no face it gives none); a block that can stand in
	 * water (a sea pickle) as it is in the water or out of it. Worked out once for each kind of item.
	 */
	static double[] itemLight(net.minecraft.world.item.ItemStack stack, boolean wet) {
		if (stack.isEmpty())
			return NONE;
		// (an item that is no block: the light of its texture's glowing parts, if it has any: GlowLights)
		if (!(stack.getItem() instanceof net.minecraft.world.item.BlockItem)) {
			float[] glow = GlowLights.of(stack);
			return glow == null ? NONE : GLOWING.computeIfAbsent(glow, lamp -> {
				if (GLOWING.size() >= 512)
					GLOWING.clear();
				double[] light = asAdded(lamp[0], new float[] {lamp[1], lamp[2], lamp[3]});
				for (int i = 1; i < 4; i++)
					light[i] = Math.min(light[i] * ITEM_BRIGHTNESS, AddedLights.MOST_COLOUR);
				return light;
			});
		}
		return (wet ? WET : DRY).computeIfAbsent(stack.getItem(), item -> {
			if (!(item instanceof net.minecraft.world.item.BlockItem blockItem))
				return NONE;
			net.minecraft.world.level.block.state.BlockState state = blockItem.getBlock().defaultBlockState();
			if (state.hasProperty(net.minecraft.world.level.block.state.properties.BlockStateProperties.WATERLOGGED))
				state = state.setValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.WATERLOGGED, wet);
			if (emission(state) == 0 && state.getBlock() instanceof net.minecraft.world.level.block.MultifaceBlock) {
				var floor = net.minecraft.world.level.block.MultifaceBlock.getFaceProperty(net.minecraft.core.Direction.DOWN);
				if (state.hasProperty(floor))
					state = state.setValue(floor, true);
			}
			int level = emission(state);
			if (level == 0)
				return NONE;
			double[] light = asAdded(level, com.comedymonkey.aetheris.integration.terrain.McTerrainSource.lightColour(state));
			for (int i = 1; i < 4; i++)
				light[i] = Math.min(light[i] * ITEM_BRIGHTNESS, AddedLights.MOST_COLOUR);
			return light;
		});
	}

	/**
	 * Keeps a light among those to be given: in the next place while there are fewer than the places, and after that in
	 * the place of the farthest kept, if it is nearer than that one.
	 *
	 * @param into  the lights kept, seven numbers each (AddedLights)
	 * @param apart how far each kept light is from the camera, squared; as many places as there are
	 * @param count how many are kept so far
	 * @param away  how far this one is from the camera, squared
	 * @return how many are kept now
	 */
	static int keep(double[] into, double[] apart, int count, double away, double x, double y, double z, double reach, double red, double green, double blue) {
		int place = count;
		if (count == apart.length) {
			place = 0;
			for (int i = 1; i < count; i++)
				if (apart[i] > apart[place])
					place = i;
			if (!(away < apart[place]))
				return count;
		}
		if (!AddedLights.point(into, place * AddedLights.NUMBERS, x, y, z, reach, red, green, blue, true, false))
			return count;
		apart[place] = away;
		return place == count ? count + 1 : count;
	}

	/**
	 * The light something other than a glow squid gives (with {@link #MORE} on): how far it reaches, and its red, green and
	 * blue, linear; or null for none. The brightest of what it is, whether it is on fire, and what it holds.
	 */
	private static double[] moreLight(Minecraft mc, Entity entity) {
		if (entity instanceof net.minecraft.world.entity.animal.allay.Allay)
			return new double[] {ALLAY, ALLAY_RED, ALLAY_GREEN, ALLAY_BLUE};
		double level = 0;
		float[] colour = FIRE;
		if (entity instanceof net.minecraft.world.entity.monster.Blaze)
			level = BLAZE;
		else if (entity instanceof net.minecraft.world.entity.monster.MagmaCube cube)
			level = magmaCube(cube.getSize());
		else if (entity instanceof net.minecraft.world.entity.projectile.Fireball)
			level = FIREBALL;
		else if (entity instanceof net.minecraft.world.entity.projectile.DragonFireball) {
			level = FIREBALL;
			colour = DRAGON;
		}
		if (entity.displayFireAnimation() && BURNING > level) {
			level = BURNING;
			colour = FIRE;
		}
		// a light-giving block held (the player's own is the carried light: AetherisClient.heldLight; one lying on the
		// ground is ItemLights')
		net.minecraft.world.item.ItemStack[] stacks = entity instanceof net.minecraft.world.entity.LivingEntity living && entity != mc.player
			? new net.minecraft.world.item.ItemStack[] {living.getMainHandItem(), living.getOffhandItem()}
			: null;
		if (stacks != null)
			for (net.minecraft.world.item.ItemStack stack : stacks) {
				net.minecraft.world.level.block.state.BlockState state = lightGiving(stack);
				if (state != null && emission(state) > level) {
					level = emission(state);
					colour = com.comedymonkey.aetheris.integration.terrain.McTerrainSource.lightColour(state);
				}
			}
		return level > 0 ? asAdded(level, colour) : null;
	}

	/**
	 * The light of what a creature wears and holds whose textures glow (GlowLights): the brightest of its armour and, but
	 * for the player (whose own is the carried light: AetherisClient.heldLight), what is in its hands; or what another mod
	 * says it wears (OtherModLights), if that reaches farther. As an added light, or null for none.
	 */
	private static double[] wornLight(Minecraft mc, Entity entity) {
		if (!(entity instanceof net.minecraft.world.entity.LivingEntity living) || entity == mc.player)
			return null;
		float[] best = null;
		for (net.minecraft.world.item.ItemStack stack : living.getAllSlots()) {
			float[] glow = GlowLights.of(stack);
			if (glow != null && (best == null || glow[0] > best[0]))
				best = glow;
		}
		float[] other = OtherModLights.of(living);
		if (other != null && (best == null || other[0] > best[0]))
			best = other;
		return best == null ? null : asAdded(best[0], new float[] {best[1], best[2], best[3]});
	}

	/** How far a magma cube of this size gives light, in blocks: the bigger the farther (sizes 1, 2 and 4 in the game). */
	static double magmaCube(int size) {
		return Math.min(MAGMA_CUBE + MAGMA_CUBE_SIZE * size, MAGMA_CUBE_MOST);
	}

	/**
	 * A light of a block's level and colour (relative to plain torchlight), as an added light: as far as the level, and as
	 * bright close by as the engine makes a light of that level carried in the hand (lib/lighting.glsl, directBlockLight:
	 * the warmth of torchlight made linear, times the colour, times the level's share of 15).
	 *
	 * @return how far it reaches, and its red, green and blue, linear
	 */
	static double[] asAdded(double level, float[] colour) {
		double share = level / 15.0;
		return new double[] {level, colour[0] * share, Math.pow(0.85, 2.2) * colour[1] * share, Math.pow(0.65, 2.2) * colour[2] * share};
	}

	/** The block a stack would set down, if that block gives light; else null. */
	private static net.minecraft.world.level.block.state.BlockState lightGiving(net.minecraft.world.item.ItemStack stack) {
		if (stack.isEmpty() || !(stack.getItem() instanceof net.minecraft.world.item.BlockItem item))
			return null;
		net.minecraft.world.level.block.state.BlockState state = item.getBlock().defaultBlockState();
		return emission(state) > 0 ? state : null;
	}

	private static int emission(net.minecraft.world.level.block.state.BlockState state) {
		return state.getLightEmission(net.minecraft.world.level.EmptyBlockGetter.INSTANCE, net.minecraft.core.BlockPos.ZERO);
	}

	/** How much of its light a glow squid gives, 0 to 1, with this many ticks of darkness left (the game's own sum). */
	static double strength(int darkTicksRemaining) {
		return Mth.clamp(1.0 - darkTicksRemaining / 10.0, 0.0, 1.0);
	}
}
