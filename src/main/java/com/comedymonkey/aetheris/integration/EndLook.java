package com.comedymonkey.aetheris.integration;

import com.comedymonkey.aetheris.terrain.EndAtmosphere;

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

	/**
	 * Whether the engine draws the End's sky in the game's place (terrain.EndAtmosphere, E3): the look drawn, with its sky's
	 * switch on. The game's own End sky, its tiled stars, is then not drawn.
	 */
	static boolean drawsSky(Minecraft mc) {
		return EndAtmosphere.SKY && on(mc);
	}
}
