package com.comedymonkey.aetheris.integration;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;

import net.minecraft.client.renderer.RenderStateShard;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.resources.ResourceLocation;

/**
 * The render type armour's glow is drawn with ({@link ArmourGlow}): the game's glowing eyes ("eyes", added to the
 * picture, so {@link GlowMarks} marks it as it marks those), but drawn a little nearer the eye, as the game draws
 * armour itself and its glint: armour lies over the figure by that much, and a glow drawn at the model's own depth
 * would lie behind it and not be seen. (A subclass only to reach the pieces of render state the game keeps to itself.)
 */
final class ArmourGlowType extends RenderStateShard {
	private ArmourGlowType() {
		super("aetheris_armour_glow", () -> {}, () -> {});
	}

	static RenderType of(ResourceLocation texture) {
		return RenderType.create("eyes", DefaultVertexFormat.NEW_ENTITY, VertexFormat.Mode.QUADS, 1536, false, true,
			RenderType.CompositeState.builder().setShaderState(RENDERTYPE_EYES_SHADER).setTextureState(new RenderStateShard.TextureStateShard(texture, false, false))
				.setTransparencyState(ADDITIVE_TRANSPARENCY).setWriteMaskState(COLOR_WRITE).setCullState(NO_CULL).setLayeringState(VIEW_OFFSET_Z_LAYERING)
				.createCompositeState(false));
	}
}
