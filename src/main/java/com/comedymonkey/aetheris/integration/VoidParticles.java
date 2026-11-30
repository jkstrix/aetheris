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
 * What drifts over an open End portal while the look is on: slow white stardust rising, and motes of violet and teal
 * going up from it and settling into it (shaders/lib/endvoid.glsl draws the portal itself). The game's own particles,
 * one or two a tick. Where the portals are is read from the engine's light sources, among which an End portal's are
 * marked ({@link McTerrainSource#VOID}).
 */
final class VoidParticles {
	private static final double REACH = 24;
	/** A light's blue carries its marks in steps of this (McTerrainSource.AIM_STEP). */
	private static final float STEP = 8;
	private static final DustParticleOptions VIOLET = new DustParticleOptions(new Vector3f(0.55f, 0.35f, 0.95f), 0.55f);
	private static final DustParticleOptions TEAL = new DustParticleOptions(new Vector3f(0.30f, 0.85f, 0.85f), 0.5f);

	private static final List<double[]> portals = new ArrayList<>();
	private static int since;

	private VoidParticles() {}

	/** Once a client tick, with the engine drawing and the game not paused. */
	static void tick(Minecraft mc, TerrainStreamer terrain) {
		ClientLevel level = mc.level;
		if (level == null || mc.player == null || mc.isPaused() || AetherisConfig.LOOK.get() <= 0)
			return;
		if (since++ % 10 == 0) {
			portals.clear();
			Vec3 eye = mc.player.getEyePosition();
			terrain.forEachLightNear(eye.x, eye.y, eye.z, REACH, (x, y, z, reach, red, green, blue) -> {
				if (((int) Math.floor(blue / STEP) & McTerrainSource.VOID) != 0 && portals.size() < 64 && eye.distanceToSqr(x, y, z) < REACH * REACH)
					portals.add(new double[] {x, y, z});
			});
		}
		if (portals.isEmpty())
			return;
		RandomSource random = level.random;
		// (calm: one in most ticks, two in some)
		int count = random.nextInt(4) == 0 ? 2 : random.nextInt(3) == 0 ? 0 : 1;
		for (int i = 0; i < count; i++) {
			double[] at = portals.get(random.nextInt(portals.size()));
			double x = at[0] + random.nextDouble() - 0.5, y = at[1] + 0.3, z = at[2] + random.nextDouble() - 0.5;
			switch (random.nextInt(5)) {
				// stardust rising slowly
				case 0, 1 -> level.addParticle(ParticleTypes.END_ROD, x, y, z, random.nextGaussian() * 0.004, 0.012 + random.nextDouble() * 0.02, random.nextGaussian() * 0.004);
				case 2 -> level.addParticle(VIOLET, x, y + random.nextDouble() * 0.6, z, 0, 0.4, 0);
				case 3 -> level.addParticle(TEAL, x, y + random.nextDouble() * 0.6, z, 0, 0.4, 0);
				// and a mote from above settling into it
				default -> level.addParticle(ParticleTypes.REVERSE_PORTAL, x, y + 1.5 + random.nextDouble(), z, 0, -0.05, 0);
			}
		}
	}
}
