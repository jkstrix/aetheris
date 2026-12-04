package com.comedymonkey.aetheris.integration;

import org.joml.Vector3f;

import com.comedymonkey.aetheris.terrain.EndAtmosphere;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.DustParticleOptions;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.util.RandomSource;
import net.minecraft.world.phys.Vec3;

/**
 * What drifts in the End's air while its atmosphere is drawn (work list O6, E8; terrain.EndAtmosphere.PARTICLES), made of
 * the game's own particle types on the client alone, as integration.VoidParticles makes the End portal's: within about 32
 * blocks of the player, a set number a tick at the most, only in the air (never inside a block), and as many fewer as the
 * player's Particles setting asks (the game's own addParticle sees to that).
 * <ul>
 * <li>ancient dust, fine and slow, everywhere;</li>
 * <li>drifting energy sparks and floating motes, violet, cyan and white;</li>
 * <li>during the dragon fight, sparks drawn up towards the storm.</li>
 * </ul>
 * Nothing here touches the world or reaches the server.
 */
final class EndParticles {
	/** How far from the player they are made, in blocks. */
	private static final double REACH = 32;
	private static final DustParticleOptions DUST = new DustParticleOptions(new Vector3f(0.42f, 0.40f, 0.48f), 0.35f);
	private static final DustParticleOptions VIOLET = new DustParticleOptions(new Vector3f(0.58f, 0.34f, 0.92f), 0.45f);
	private static final DustParticleOptions CYAN = new DustParticleOptions(new Vector3f(0.30f, 0.86f, 0.92f), 0.4f);
	private static final DustParticleOptions WHITE = new DustParticleOptions(new Vector3f(0.92f, 0.94f, 1.0f), 0.3f);

	private EndParticles() {}

	/** Once a client tick, with the engine drawing and the game not paused; {@code fight} how far into the dragon fight it is, 0 to 1. */
	static void tick(Minecraft mc, float fight) {
		ClientLevel level = mc.level;
		if (!EndAtmosphere.PARTICLES || level == null || mc.player == null || mc.isPaused() || !EndLook.on(mc))
			return;
		RandomSource random = level.random;
		Vec3 eye = mc.player.getEyePosition();
		// ancient dust: two a tick, fine and slow, sinking a little
		for (int i = 0; i < 2; i++)
			add(level, DUST, eye, random, random.nextGaussian() * 0.004, -0.002 - random.nextDouble() * 0.004, random.nextGaussian() * 0.004);
		// energy sparks and motes: one in most ticks, violet, cyan or white, drifting
		if (random.nextInt(3) != 0) {
			ParticleOptions spark = switch (random.nextInt(4)) {
				case 0 -> VIOLET;
				case 1 -> CYAN;
				case 2 -> WHITE;
				default -> ParticleTypes.END_ROD;
			};
			double speed = spark == ParticleTypes.END_ROD ? 0.006 : 0.02;
			add(level, spark, eye, random, random.nextGaussian() * speed, random.nextGaussian() * speed * 0.5, random.nextGaussian() * speed);
		}
		// during the fight, sparks drawn up towards the storm: up to two a tick
		if (fight > 0 && random.nextFloat() < fight) {
			int count = 1 + (random.nextFloat() < fight * 0.5f ? 1 : 0);
			for (int i = 0; i < count; i++)
				add(level, random.nextBoolean() ? ParticleTypes.END_ROD : ParticleTypes.ELECTRIC_SPARK, eye, random, random.nextGaussian() * 0.01, 0.12 + random.nextDouble() * 0.18,
					random.nextGaussian() * 0.01);
		}
	}

	/** One particle at a place in the air within the reach round the eye (none where that place is inside a block). */
	private static void add(ClientLevel level, ParticleOptions particle, Vec3 eye, RandomSource random, double dx, double dy, double dz) {
		double x = eye.x + (random.nextDouble() * 2 - 1) * REACH, y = eye.y + (random.nextDouble() * 2 - 1) * REACH * 0.5, z = eye.z + (random.nextDouble() * 2 - 1) * REACH;
		if (!level.getBlockState(BlockPos.containing(x, y, z)).isAir())
			return;
		level.addParticle(particle, x, y, z, dx, dy, dz);
	}
}
