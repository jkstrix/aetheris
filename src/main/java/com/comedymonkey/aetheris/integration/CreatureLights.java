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
 * Part of the engine's light sources: nothing is gathered while that setting is off.
 */
final class CreatureLights {
	/** How far a glow squid's light reaches, in blocks. */
	private static final double REACH = 7;
	/** Its light, linear, as the engine adds it to what a surface receives. */
	private static final double RED = 0.16, GREEN = 0.62, BLUE = 0.56;
	/** The most creatures counted as lights at once: the nearest lights win places in the lighting anyway. */
	private static final int MOST = 24;
	/** No farther than the lighting looks for lights at all. */
	private static final double RANGE = 48;

	private static double[] lights = new double[MOST * AddedLights.NUMBERS];
	private static boolean given;

	private CreatureLights() {}

	/** Each frame, before the world is lit: the glow squids near the camera, given to the renderer as light sources. */
	static void update(Minecraft mc, TerrainRenderer renderer, float partialTick, double cameraX, double cameraY, double cameraZ) {
		int count = 0;
		if (mc.level != null && AetherisConfig.LIGHT_SOURCES.get()) {
			// (the frame's list, which the entities' capture has usually made already)
			java.util.ArrayList<Entity> all = FrameEntities.of(mc.level);
			for (int e = 0; e < all.size(); e++) {
				Entity entity = all.get(e);
				if (count == MOST)
					break;
				if (!(entity instanceof GlowSquid squid) || squid.isInvisible())
					continue;
				double x = Mth.lerp(partialTick, squid.xOld, squid.getX()), y = Mth.lerp(partialTick, squid.yOld, squid.getY()) + squid.getBbHeight() * 0.5,
					z = Mth.lerp(partialTick, squid.zOld, squid.getZ());
				double dx = x - cameraX, dy = y - cameraY, dz = z - cameraZ;
				if (dx * dx + dy * dy + dz * dz > (RANGE + REACH) * (RANGE + REACH))
					continue;
				// (as the game brightens it again after it was hurt: over ten ticks)
				double glow = strength(squid.getDarkTicksRemaining());
				if (glow > 0 && AddedLights.point(lights, count * AddedLights.NUMBERS, x, y, z, REACH, RED * glow, GREEN * glow, BLUE * glow, true, false))
					count++;
			}
		}
		// (told only when there is something to tell: the renderer chooses its lights again each time it is)
		if (count == 0 && !given)
			return;
		given = count > 0;
		renderer.setCreatureLights(count == 0 ? null : java.util.Arrays.copyOf(lights, count * AddedLights.NUMBERS));
	}

	/** How much of its light a glow squid gives, 0 to 1, with this many ticks of darkness left (the game's own sum). */
	static double strength(int darkTicksRemaining) {
		return Mth.clamp(1.0 - darkTicksRemaining / 10.0, 0.0, 1.0);
	}
}
