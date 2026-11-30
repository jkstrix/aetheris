package com.comedymonkey.aetheris.integration;

import java.util.ArrayList;
import java.util.List;

import org.joml.Vector3f;

import com.comedymonkey.aetheris.integration.terrain.McTerrainSource;
import com.comedymonkey.aetheris.terrain.TerrainStreamer;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.particles.DustParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.util.RandomSource;
import net.minecraft.world.phys.Vec3;

/**
 * What comes off a Nether portal while the look is on: red motes going up, dark smoke, ash, and specks of red drawn in
 * towards it (shaders/lib/rift.glsl draws the portal itself). The game's own particles, a few each tick, made here
 * because the game makes only its violet ones.
 * <p>
 * Where the portals are is read from the engine's light sources, among which a portal's are marked
 * ({@link McTerrainSource#RIFT}); nothing in the world is searched.
 */
final class RiftParticles {
	/** How far from the player a portal still gives off anything. */
	private static final double REACH = 28;
	/** A light's blue carries its marks in steps of this (McTerrainSource.AIM_STEP). */
	private static final float STEP = 8;
	private static final DustParticleOptions BLOOD = new DustParticleOptions(new Vector3f(0.62f, 0.03f, 0.05f), 0.9f);
	private static final DustParticleOptions EMBER = new DustParticleOptions(new Vector3f(1.0f, 0.36f, 0.08f), 0.6f);

	private static final List<double[]> portals = new ArrayList<>();
	private static int since;

	private RiftParticles() {}

	/** Once a client tick, with the engine drawing and the game not paused. */
	static void tick(Minecraft mc, TerrainStreamer terrain) {
		ClientLevel level = mc.level;
		if (level == null || mc.player == null || mc.isPaused() || AetherisConfig.LOOK.get() <= 0)
			return;
		// where the portals are, looked up again twice a second
		if (since++ % 10 == 0) {
			portals.clear();
			Vec3 eye = mc.player.getEyePosition();
			terrain.forEachLightNear(eye.x, eye.y, eye.z, REACH, (x, y, z, reach, red, green, blue) -> {
				if (((int) Math.floor(blue / STEP) & McTerrainSource.RIFT) != 0 && portals.size() < 64 && eye.distanceToSqr(x, y, z) < REACH * REACH)
					portals.add(new double[] {x, y, z});
			});
		}
		if (portals.isEmpty())
			return;
		RandomSource random = level.random;
		// about three a tick for a small portal, more for a large one, never many
		int count = Math.min(6, 1 + portals.size() / 2);
		for (int i = 0; i < count; i++) {
			double[] at = portals.get(random.nextInt(portals.size()));
			// (a marked block is every other one up the portal: anywhere in it or the one above)
			double x = at[0] + random.nextDouble() - 0.5, y = at[1] + random.nextDouble() * 2 - 0.5, z = at[2] + random.nextDouble() - 0.5;
			// one in four is not given off but drawn in: smoke from a few blocks away, moving to the portal
			if (random.nextInt(4) == 0) {
				double fromX = random.nextGaussian() * 2.2, fromY = random.nextDouble() * 2.5 - 0.5, fromZ = random.nextGaussian() * 2.2;
				level.addParticle(ParticleTypes.SMOKE, x + fromX, y + fromY, z + fromZ, -fromX * 0.045, -fromY * 0.045 - 0.02, -fromZ * 0.045);
				continue;
			}
			switch (random.nextInt(6)) {
				// motes of red going up out of it
				case 0, 1 -> level.addParticle(BLOOD, x, y, z, 0, 0.9 + random.nextDouble(), 0);
				case 2 -> level.addParticle(ParticleTypes.CRIMSON_SPORE, x + random.nextGaussian() * 1.5, y, z + random.nextGaussian() * 1.5, 0, 0.02, 0);
				// what it breathes out
				case 3 -> level.addParticle(ParticleTypes.SMOKE, x, y, z, random.nextGaussian() * 0.01, 0.03 + random.nextDouble() * 0.03, random.nextGaussian() * 0.01);
				case 4 -> level.addParticle(ParticleTypes.ASH, x + random.nextGaussian() * 2, y + random.nextDouble() * 2, z + random.nextGaussian() * 2, 0, 0, 0);
				// sparks thrown out of it
				default -> level.addParticle(EMBER, x, y, z, random.nextGaussian() * 2, random.nextDouble() * 2, random.nextGaussian() * 2);
			}
		}
	}
}
