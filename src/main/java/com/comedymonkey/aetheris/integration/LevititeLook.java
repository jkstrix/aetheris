package com.comedymonkey.aetheris.integration;

import com.comedymonkey.aetheris.mixin.RenderStateShardAccessor;

import net.minecraft.client.renderer.RenderType;

/**
 * Aeronautics' own look for levitite while the engine draws the blocks it is made of (research item R-10.3; E5 in
 * docs/phases/13-create-and-sub-levels.md).
 * <p>
 * Aeronautics meshes a levitite block three times: into the solid layer, which is its plain model, and into two layers
 * of its own, {@code aeronautics:levitite} (the block again, its colour stirred by noise and shifted when its ship
 * moves, a hair nearer the eye than the plain model) and {@code aeronautics:levitite_ghosts} (coloured ghosts trailing a
 * moving ship, drawn with the depth test off and faded against the main target's depth). Veil draws the two layers of its
 * own after the block entities and after the weather, through the game's section drawing, which Sable joins to draw a
 * sub-level's; Aeronautics gives their shader its numbers there, for the world and for each sub-level. While the engine
 * draws, the game builds its sections without their blocks (mixin.SectionCompilerMixin), the two layers come out empty
 * with the rest, and levitite is left as its plain model, lit by the engine: on a ship the engine draws, and as much on
 * the ground.
 * <p>
 * With this on, those two layers alone are still built into the game's sections wherever the engine draws the blocks,
 * so that Aeronautics draws them over the engine's picture as it draws them over the game's: its look comes back. The
 * plain model stays the engine's. What it draws arrives as something another mod drew over the terrain (lane A), so
 * near the eye it is relit by the engine's relight of such pixels and further off it is as Aeronautics lit it
 * (foreign/light.frag tells such a pixel by its depth, and this layer is only a hair nearer than the terrain). Off by
 * default, being a change of the picture: {@code -Daetheris.levititeLook=true}. Read once. Without Aeronautics there
 * are no such layers and nothing changes.
 */
public final class LevititeLook {
	/** Whether Aeronautics' two levitite layers are built into the game's sections while the engine draws the blocks. */
	public static final boolean ON = Boolean.parseBoolean(System.getProperty("aetheris.levititeLook", "false"));

	private LevititeLook() {}

	/**
	 * Whether the game's section builder is to build this layer of a block although the engine draws the block: one of
	 * Aeronautics' levitite layers, with this on. Asked on the game's chunk-building threads.
	 */
	public static boolean kept(RenderType layer) {
		return ON && isLevititeLayer(((RenderStateShardAccessor) layer).aetheris$name());
	}

	/** Whether a render type of this name is one of Aeronautics' two levitite layers (Aeronautics 1.3.2's names). */
	static boolean isLevititeLayer(String name) {
		return "aeronautics:levitite".equals(name) || "aeronautics:levitite_ghosts".equals(name);
	}
}
