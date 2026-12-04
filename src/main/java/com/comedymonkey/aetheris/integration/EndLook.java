package com.comedymonkey.aetheris.integration;

import com.comedymonkey.aetheris.terrain.EndAtmosphere;
import com.comedymonkey.aetheris.terrain.EndStorm;
import com.comedymonkey.aetheris.terrain.TerrainRenderer;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;

/**
 * Whether the End's atmosphere is drawn (work list O6; terrain.EndAtmosphere), and what the client works out for it outside
 * the renderer: automatic exposure's dark end, the game drawing its own sky or not, and the moment the renderer is given
 * once a frame (the storm's mood and turn, its bolt). The renderer is told whether it is drawn through its settings
 * (AetherisConfig.rendererSettings). Render thread and client tick only.
 */
final class EndLook {
	/**
	 * How strong the dragon fight's effects are (E7): its charged fog, its vortex, its turbulence, its sparks, and how much
	 * wilder it makes the storm, all as a share of their strength as first built. The owner, 2026-12-04, after seeing them:
	 * dialled down 30%.
	 */
	static final float FIGHT_STRENGTH = 0.7f;
	/**
	 * The storm's moods (decision 1, the owner's of 2026-12-03): brooding once the dragon is dead, furious while it lives (and
	 * again if it is summoned once more), and at its wildest while it is fought (E7).
	 */
	static final float BROODING = 0.15f, ALIVE = 0.7f, FIGHTING = ALIVE + (1 - ALIVE) * FIGHT_STRENGTH;
	/** How long the storm takes to go round once, in seconds, brooding and at its wildest. */
	private static final double TURN_BROODING = 280, TURN_WILDEST = 95;
	/** How quickly the mood follows the dragon, in seconds (it eases, never changing in a frame). */
	private static final double MOOD_EASE = 6;

	private EndLook() {}

	/** How quickly the fight's haze and fog come and go, in seconds. */
	private static final double FIGHT_EASE = 3;
	/** The storm's mood, as eased so far, how far into the fight it is, and how far the storm has turned, in turns. */
	private static float mood = ALIVE, fight, turn;
	/** The game's time last frame, in seconds, to move the storm on by; NaN before the first. */
	private static double lastSeconds = Double.NaN;
	/** Whether the dragon is dead, as last seen (the exit portal open at the island's centre), and in which world. */
	private static boolean dragonDead;
	private static ClientLevel lookedIn;
	private static int ticks;
	/** Whether this frame's flash gives its light as the sun's, and that light: the way towards it, its colour and strength. */
	private static boolean flashing;
	private static final float[] flash = new float[6];
	/** When the last bolt whose thunder was played struck, in seconds of the game's time. */
	private static double lastThundered = Double.NEGATIVE_INFINITY;
	/**
	 * The flash's colour, a cold white-blue, and how strong it is at its brightest against the sun's noon strength
	 * (SkyLight.SUN, 0.95); and how far off it is half as strong, in blocks: over the island it lights everything, from the
	 * outer islands it is a far glow.
	 */
	private static final float[] FLASH_LIGHT = {0.80f, 0.86f, 1.0f};
	private static final float FLASH_SUN = 1.6f, FLASH_REACH = 450;
	/** Below this the flash's light is not given as the sun's: the maps are not drawn for a glow too faint to cast a shadow. */
	private static final float FLASH_LEAST = 0.02f;

	/** Whether the dimension the game is in is the End. */
	static boolean inEnd(Minecraft mc) {
		return mc.level != null && mc.level.dimension() == Level.END;
	}

	/**
	 * Whether the End's look is drawn now: the setting on, the engine's lighting on, in the End. (Whether the engine is drawing
	 * at all the caller knows.)
	 */
	static boolean on(Minecraft mc) {
		return AetherisConfig.SPEC.isLoaded() && AetherisConfig.END_ATMOSPHERE.get() && AetherisConfig.ENGINE_LIGHTING.get() && inEnd(mc);
	}

	/**
	 * Whether the engine draws the End's sky in the game's place (terrain.EndAtmosphere, E3): the look drawn, with its sky's
	 * switch on. The game's own End sky, its tiled stars, is then not drawn.
	 */
	static boolean drawsSky(Minecraft mc) {
		return EndAtmosphere.SKY && on(mc);
	}

	/**
	 * The game's time in seconds, as the engine's effects are timed by it: or held still at -Daetheris.devClock ticks, so the
	 * storm and its bolts are held still with everything else for stills that can be compared (tools/bench/check.ps1).
	 */
	private static double seconds(Minecraft mc, float partial) {
		long held = Long.getLong("aetheris.devClock", -1L);
		return (held >= 0 ? held : mc.level.getGameTime() + (double) partial) / 20.0;
	}

	/** Whether the game's clock is held still for stills (-Daetheris.devClock). */
	private static boolean clockHeld() {
		return Long.getLong("aetheris.devClock", -1L) >= 0;
	}

	/**
	 * Once a frame, before the sky is read for it: moves the storm on (its mood easing towards the dragon's state, its turn at
	 * the mood's pace) and finds its bolt now (EndStorm), and gives the renderer the moment. Nothing while the look is not
	 * drawn.
	 */
	static void frame(Minecraft mc, TerrainRenderer renderer, float partial) {
		EndAtmosphere end = renderer.endAtmosphere();
		if (!on(mc)) {
			lastSeconds = Double.NaN;
			flashing = false;
			fight = 0;
			end.setBolt(0, 0, 0, 0, 0);
			end.setFlash(0, 1, 0, 0, false);
			return;
		}
		double now = seconds(mc, partial);
		double step = Double.isNaN(lastSeconds) ? 0 : Math.max(0, Math.min(0.25, now - lastSeconds));
		lastSeconds = now;
		// the dragon fight (E7): on while the dragon's boss bar is shown, eased in and out over seconds
		boolean fighting = EndAtmosphere.FIGHT && fighting(mc);
		float wanted = moodWanted(fighting);
		if (clockHeld()) {
			// (held still: the mood and the fight as they would have settled, and the turn a sum of the clock, so a still is
			// the same each run)
			mood = wanted;
			fight = fighting ? 1 : 0;
			turn = (float) ((now / turnSeconds(mood)) % 1.0);
		} else {
			mood += (wanted - mood) * (float) (1 - Math.exp(-step / MOOD_EASE));
			fight += ((fighting ? 1 : 0) - fight) * (float) (1 - Math.exp(-step / FIGHT_EASE));
			turn = (float) ((turn + step / turnSeconds(mood)) % 1.0);
		}
		// Lightning only during the dragon fight (the owner, 2026-12-04): the storm's bolts, their flashes and their thunder
		// while the dragon's boss bar is shown, and none otherwise; the storm itself goes on turning
		boolean striking = EndAtmosphere.STORM && fighting;
		EndStorm.Lit lit = striking ? EndStorm.lit(now, mood) : null;
		flashing = false;
		if (lit != null) {
			EndStorm.Bolt bolt = lit.bolt();
			end.setBolt(bolt.x(), bolt.y(), bolt.z(), lit.brightness(), bolt.seed());
			// The flash (E5): as strong as the bolt is bright, less the farther it is (from the outer islands a far glow); none
			// with the game's Hide Lightning Flashes on, which leaves the bolts drawn in the storm and takes every flash away.
			net.minecraft.world.phys.Vec3 eye = mc.gameRenderer.getMainCamera().getPosition();
			double x = bolt.x() - eye.x, y = bolt.y() - eye.y, z = bolt.z() - eye.z, away = Math.max(1, Math.sqrt(x * x + y * y + z * z));
			float strength = EndAtmosphere.FLASHES && !mc.options.hideLightningFlash().get()
				? lit.brightness() / (float) (1 + (away / FLASH_REACH) * (away / FLASH_REACH)) : 0;
			// (its light given as the sun's, with the sun's shadows, while those are wanted and shadows are on)
			boolean asSun = strength > FLASH_LEAST && EndAtmosphere.FLASH_SHADOWS && AetherisConfig.SHADOWS.get();
			end.setFlash((float) (x / away), (float) (y / away), (float) (z / away), strength, asSun);
			if (asSun) {
				flashing = true;
				flash[0] = (float) (x / away);
				flash[1] = (float) (y / away);
				flash[2] = (float) (z / away);
				flash[3] = FLASH_LIGHT[0] * FLASH_SUN * strength;
				flash[4] = FLASH_LIGHT[1] * FLASH_SUN * strength;
				flash[5] = FLASH_LIGHT[2] * FLASH_SUN * strength;
			}
		} else {
			end.setBolt(0, 0, 0, 0, 0);
			end.setFlash(0, 1, 0, 0, false);
		}
		// Thunder with the storm (decision 4), for each bolt as it strikes, the storm's switch and its own on: EndThunder
		EndStorm.Bolt newest = striking ? EndStorm.newest(now, mood) : null;
		if (newest != null && newest.start() > lastThundered) {
			// (not for bolts that struck before this frame's step began: coming back to the End, or a clock held still)
			if (EndAtmosphere.THUNDER && !clockHeld() && newest.start() >= now - step - 0.05)
				EndThunder.strike(mc, newest);
			lastThundered = newest.start();
		}
		end.setMoment(mood, fight * FIGHT_STRENGTH, mc.options.screenEffectScale().get().floatValue(), turn);
	}

	/**
	 * Whether the dragon is being fought: its boss bar is shown, the one that asks for the world's fog (the ender dragon's,
	 * EndDragonFight; in the End no other boss asks for it).
	 */
	private static boolean fighting(Minecraft mc) {
		return mc.gui != null && mc.gui.getBossOverlay().shouldCreateWorldFog();
	}

	/**
	 * In a frame in which a flash of the storm gives its light as the sun's (E5), puts it in the place of the sky's light,
	 * which in the End has none: the way towards it, then its colour and strength (SkyLight.of's order). Otherwise leaves
	 * {@code light} as it is.
	 */
	static void flashInto(float[] light) {
		if (flashing && inEnd(Minecraft.getInstance()))
			System.arraycopy(flash, 0, light, 0, 6);
	}

	/**
	 * The mood the storm is easing towards: brooding once the dragon is dead, furious while it lives, at its wildest while it is
	 * fought (a fight against a dragon summoned again brings it back to full fury before the exit portal is seen closed).
	 */
	private static float moodWanted(boolean fighting) {
		return fighting ? FIGHTING : dragonDead ? BROODING : ALIVE;
	}

	/** How long the storm takes to go round once at a mood, in seconds. */
	private static double turnSeconds(float mood) {
		return TURN_BROODING + (TURN_WILDEST - TURN_BROODING) * Math.max(0, Math.min(1, mood));
	}

	/**
	 * Once a client tick: what drifts in the air (EndParticles); and whether the dragon is dead, looked for every two seconds while the island's centre is loaded, by the
	 * exit portal there: open (its portal blocks in place) once the dragon is dead, closed while it lives and from the moment
	 * it is summoned again. Elsewhere the last seen is kept; in a world newly entered the dragon is taken to be alive until
	 * seen otherwise.
	 */
	static void tick(Minecraft mc) {
		// (what drifts in the air, E8)
		EndParticles.tick(mc, fight * FIGHT_STRENGTH);
		if (mc.level != lookedIn) {
			lookedIn = mc.level;
			dragonDead = false;
			ticks = 0;
		}
		if (!on(mc) || ticks++ % 40 != 0 || !mc.level.hasChunk(0, 0))
			return;
		// (the exit portal stands on the island's surface at its centre; its portal blocks are within two and a half blocks of
		// the middle, round the bedrock pillar: (1, 1) is one of them)
		BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos(1, 0, 1);
		boolean open = false;
		for (int y = mc.level.getMinBuildHeight(); y < Math.min(mc.level.getMaxBuildHeight(), mc.level.getMinBuildHeight() + 192) && !open; y++)
			open = mc.level.getBlockState(at.setY(y)).is(Blocks.END_PORTAL);
		dragonDead = open;
	}
}
