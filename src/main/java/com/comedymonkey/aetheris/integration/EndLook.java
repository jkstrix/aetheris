package com.comedymonkey.aetheris.integration;

import net.minecraft.client.Minecraft;
import net.minecraft.world.level.Level;

/**
 * Whether the End's atmosphere is drawn (work list O6; terrain.EndAtmosphere), for what the client does for it outside the
 * renderer: automatic exposure's dark end, and the parts to come. The renderer is told the same through its settings
 * (AetherisConfig.rendererSettings). Render thread and client tick only.
 */
final class EndLook {
	private EndLook() {}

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
}
