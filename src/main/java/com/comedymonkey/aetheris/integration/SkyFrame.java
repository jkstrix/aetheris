package com.comedymonkey.aetheris.integration;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.phys.Vec3;

/**
 * The sky's light and colours for one frame in one world. They are the same for every pass of a frame (the sky, the
 * solid pass, the blended pass), and the game's own sky colour alone reads the biomes at a couple of hundred points, so
 * they are worked out once a frame (AetherisClient.view).
 * <p>
 * Held as one object, not seven static fields (review TD18): what was read for a frame and a world is replaced whole
 * when either changes, and the world change drops it with one assignment (review INT-10: the world it was read in is
 * not kept reachable).
 *
 * @param frame    the engine's frame it was read for
 * @param level    the world it was read in
 * @param light    the sky's light (SkyLight.of), with the sunlight lessened as an eclipse covers the sun
 * @param sun      the way to the sun (SkyLight.sun)
 * @param eclipse  how far an eclipse of the sun has gone (SkyLight.eclipse)
 * @param colour   the game's sky colour where the camera is
 * @param daylight AetherisClient.daylight
 */
record SkyFrame(long frame, ClientLevel level, float[] light, float[] sun, float eclipse, Vec3 colour, float daylight) {
	/** Whether this was read for {@code frame} in {@code level}. */
	boolean isOf(long frame, ClientLevel level) {
		return this.frame == frame && this.level == level;
	}

	/** Reads the sky for {@code frame} in the game's world, which there must be. */
	static SkyFrame read(Minecraft mc, long frame, float partial) {
		float[] light = SkyLight.of(mc.level, partial);
		// in an eclipse of the sun the sunlight goes as the sun is covered
		float eclipse = SkyLight.eclipse(mc.level);
		float left = 1 - 0.95f * SkyLight.sunCovered(eclipse);
		light[3] *= left;
		light[4] *= left;
		light[5] *= left;
		// in the End with its atmosphere, a flash of the storm is the light for a moment, from its bolt, with the sun's shadows
		// (work list O6, E5; EndLook.frame found it this frame)
		EndLook.flashInto(light);
		Vec3 colour = mc.level.getSkyColor(mc.gameRenderer.getMainCamera().getPosition(), partial);
		float[] sun = SkyLight.sun(mc.level, partial);
		return new SkyFrame(frame, mc.level, light, sun, eclipse, colour, AetherisClient.daylight(mc, partial));
	}
}
