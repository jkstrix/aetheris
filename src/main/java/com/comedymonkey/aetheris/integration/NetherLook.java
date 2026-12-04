package com.comedymonkey.aetheris.integration;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.level.Level;

/**
 * Whether the Nether's atmosphere is drawn (work list O4; terrain.NetherAtmosphere), for what the client does for it
 * outside the renderer: automatic exposure's dark end, the creatures that give light, and the parts to come. The
 * renderer is told the same through its settings (AetherisConfig.rendererSettings). Render thread and client tick only.
 */
final class NetherLook {
	private NetherLook() {}

	/** Whether the dimension the game is in is the Nether. */
	static boolean inNether(Minecraft mc) {
		return mc.level != null && mc.level.dimension() == Level.NETHER;
	}

	/**
	 * Whether the Nether's look is drawn now: the setting on, the engine's lighting on, in the Nether. (Whether the engine is
	 * drawing at all the caller knows.)
	 */
	static boolean on(Minecraft mc) {
		return AetherisConfig.SPEC.isLoaded() && AetherisConfig.NETHER_ATMOSPHERE.get() && AetherisConfig.ENGINE_LIGHTING.get() && inNether(mc);
	}

	/** How far Night Vision lights the dark, 0 to 1, as the game scales its own effect (it flickers in its last seconds). */
	static float nightVision(Minecraft mc) {
		if (mc.player == null || !mc.player.hasEffect(MobEffects.NIGHT_VISION))
			return 0;
		return GameRenderer.getNightVisionScale(mc.player, mc.getTimer().getGameTimeDeltaPartialTick(false));
	}
}
