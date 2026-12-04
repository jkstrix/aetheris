package com.comedymonkey.aetheris.integration;

import java.util.ArrayList;
import java.util.List;

import com.comedymonkey.aetheris.terrain.NetherAtmosphere;
import com.comedymonkey.aetheris.terrain.TerrainStreamer;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.util.RandomSource;
import net.minecraft.world.phys.Vec3;

/**
 * The Nether's particles (work list O4, N6; terrain.NetherAtmosphere.PARTICLES): embers rising in the hot air over lava,
 * sparse ash falling everywhere, and heavy smoke at the foot of tall falls and over the hottest parts of lakes. The game's
 * own particle types, client only, a few each tick, within {@link #REACH} blocks of the player, as RiftParticles makes the
 * portal's. The biomes' own particles (spores, ash, white ash) stay as the game makes them.
 * <p>
 * Where the lava is comes from the engine's light sources, among which lava's are marked (one to four blocks of its
 * surface, McTerrainSource), and where the falls stand from NetherFalls; nothing in the world is searched here.
 */
final class NetherParticles {
	/** How far from the player anything is given off. */
	private static final double REACH = 32;
	/** A light's blue carries its marks in steps of this (McTerrainSource.AIM_STEP): lava's are 8 and up to 16. */
	private static final float STEP = 8;
	/** The most of each a tick: embers, ash, smoke. */
	private static final int EMBERS = 3, ASH = 2, SMOKE = 1;

	private static final List<double[]> lava = new ArrayList<>();
	private static int since;

	private NetherParticles() {}

	/** Once a client tick, with the engine drawing, the game not paused, and the Nether's look drawn. */
	static void tick(Minecraft mc, TerrainStreamer terrain) {
		ClientLevel level = mc.level;
		if (!NetherAtmosphere.PARTICLES || level == null || mc.player == null || mc.isPaused() || !NetherLook.on(mc)) {
			lava.clear();
			return;
		}
		Vec3 eye = mc.player.getEyePosition();
		// where the lava is, looked up again twice a second
		if (since++ % 10 == 0) {
			lava.clear();
			terrain.forEachLightNear(eye.x, eye.y, eye.z, REACH, (x, y, z, reach, red, green, blue) -> {
				int marks = (int) Math.floor(blue / STEP);
				if ((marks & 8) != 0 && marks < 16 && lava.size() < 256 && eye.distanceToSqr(x, y, z) < REACH * REACH)
					lava.add(new double[] {x, y, z});
			});
		}
		RandomSource random = level.random;
		BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
		if (!lava.isEmpty()) {
			// embers rising in the hot columns over lava, from a little above its surface
			int embers = Math.min(EMBERS, 1 + lava.size() / 24);
			for (int i = 0; i < embers; i++) {
				double[] from = lava.get(random.nextInt(lava.size()));
				double x = from[0] + random.nextGaussian() * 1.4, y = from[1] + 0.6 + random.nextDouble() * 2.5, z = from[2] + random.nextGaussian() * 1.4;
				if (level.getBlockState(at.set(x, y, z)).isAir())
					level.addParticle(ParticleTypes.SMALL_FLAME, x, y, z, random.nextGaussian() * 0.01, 0.05 + random.nextDouble() * 0.07, random.nextGaussian() * 0.01);
			}
			// heavy smoke over the hottest parts of lakes: where lava is thickest (one in four ticks)
			if (random.nextInt(4) == 0) {
				double[] from = lava.get(random.nextInt(lava.size()));
				double x = from[0] + random.nextGaussian(), y = from[1] + 1.5 + random.nextDouble() * 2, z = from[2] + random.nextGaussian();
				if (level.getBlockState(at.set(x, y, z)).isAir())
					level.addParticle(ParticleTypes.LARGE_SMOKE, x, y, z, random.nextGaussian() * 0.005, 0.02 + random.nextDouble() * 0.03, random.nextGaussian() * 0.005);
			}
		}
		// heavy smoke at the foot of the tall falls near by
		double[] feet = NetherFalls.feet();
		for (int i = 0, smoke = 0; i < NetherFalls.count() && smoke < SMOKE; i++) {
			double x = feet[i * 4], y = feet[i * 4 + 1], z = feet[i * 4 + 2];
			if (eye.distanceToSqr(x, y, z) > REACH * REACH || random.nextInt(3) != 0)
				continue;
			smoke++;
			double sx = x + random.nextGaussian() * 1.5, sy = y + 0.5 + random.nextDouble() * 1.5, sz = z + random.nextGaussian() * 1.5;
			if (level.getBlockState(at.set(sx, sy, sz)).isAir())
				level.addParticle(ParticleTypes.LARGE_SMOKE, sx, sy, sz, random.nextGaussian() * 0.01, 0.03 + random.nextDouble() * 0.04, random.nextGaussian() * 0.01);
		}
		// sparse ash falling everywhere, in the air round the player
		for (int i = 0; i < ASH; i++) {
			double x = eye.x + (random.nextDouble() * 2 - 1) * 20, y = eye.y + (random.nextDouble() * 2 - 1) * 10 + 4, z = eye.z + (random.nextDouble() * 2 - 1) * 20;
			if (level.getBlockState(at.set(x, y, z)).isAir())
				level.addParticle(ParticleTypes.ASH, x, y, z, 0, 0, 0);
		}
	}
}
