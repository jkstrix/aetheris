package com.comedymonkey.aetheris.integration;

import com.comedymonkey.aetheris.terrain.EndStorm;

import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.RandomSource;
import net.minecraft.world.phys.Vec3;

/**
 * Thunder with the End's storm (work list O6, the owner's decision 4 of 2026-12-03; terrain.EndAtmosphere.THUNDER): each
 * bolt's thunder, timed to its flash as sound would come from it. The game's own thunder (the lightning bolt's), played on
 * this client alone through its sound manager, as late as sound takes to come from the bolt at 343 blocks a second, at the
 * player's Weather volume. Nothing is sent to the server or heard by anyone else, and nothing in the world is touched: the
 * storm's bolts strike nothing.
 */
final class EndThunder {
	/** How fast sound travels, in blocks a second: the speed of sound in air, a block being a metre. */
	static final double SOUND = 343;
	/**
	 * How far from the bolt the thunder is at its loudest, and how loud far off: within this many blocks it is at full, beyond
	 * it softer as the distance grows, never below a fifth.
	 */
	private static final double LOUDEST_WITHIN = 260;
	/**
	 * How far from the player the sound is set, along the way to the bolt: far enough that the player's moving in the
	 * seconds before it is heard does not turn it round, and heard at the volume given whatever the distance (no fall-off).
	 */
	private static final double PLACED = 64;

	private EndThunder() {}

	/** How many ticks of the game the thunder of a bolt this far off comes after its flash. */
	static int delayTicks(double away) {
		return (int) Math.round(away / SOUND * 20);
	}

	/** How loud the thunder of a bolt this far off is, 0 to 1, for a bolt at its brightest ({@code peak} 1). */
	static float volume(double away, float peak) {
		double far = Math.min(1, LOUDEST_WITHIN / Math.max(away, 1));
		return (float) (peak * Math.max(0.2, far));
	}

	/** How high the thunder of a bolt this far off is pitched: lower far off, where it rolls, with each bolt's own variation. */
	static float pitch(double away, float seed) {
		double far = Math.max(0, Math.min(1, (away - 250) / 900));
		return (float) (0.95 - 0.25 * far + 0.12 * (seed - 0.5));
	}

	/** Plays a bolt's thunder, as late as its sound takes to come from where it struck. */
	static void strike(Minecraft mc, EndStorm.Bolt bolt) {
		if (mc.level == null || mc.getSoundManager() == null)
			return;
		Vec3 eye = mc.gameRenderer.getMainCamera().getPosition();
		double x = bolt.x() - eye.x, y = bolt.y() - eye.y, z = bolt.z() - eye.z, away = Math.max(1, Math.sqrt(x * x + y * y + z * z));
		// (set along the way to the bolt, with no fall-off by distance: the volume here is the whole of how loud it is)
		SimpleSoundInstance sound = new SimpleSoundInstance(SoundEvents.LIGHTNING_BOLT_THUNDER.getLocation(), SoundSource.WEATHER, volume(away, bolt.peak()),
			pitch(away, bolt.seed()), RandomSource.create((long) (bolt.start() * 1000)), false, 0, SoundInstance.Attenuation.NONE,
			eye.x + x / away * PLACED, eye.y + y / away * PLACED, eye.z + z / away * PLACED, false);
		mc.getSoundManager().playDelayed(sound, delayTicks(away));
	}
}
