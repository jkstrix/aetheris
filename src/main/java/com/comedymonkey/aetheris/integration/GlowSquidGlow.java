package com.comedymonkey.aetheris.integration;

import net.minecraft.client.model.SquidModel;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.renderer.entity.RenderLayerParent;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.GlowSquid;
import net.neoforged.neoforge.client.event.EntityRenderersEvent;

/**
 * A glow squid's bright parts glow by day as well as by night. The game draws the whole squid in block light 15
 * (GlowSquidRenderer.getBlockLightLevel), which in the dark the engine knew for glowing by its being far brighter than
 * the water round it could make it, and by day not at all: it was relit as any creature and given no bloom.
 * <p>
 * A glow layer (GlowLayer) is added to the game's glow squid renderer, with a texture made from the squid's own: the
 * texels bright in green, which in the game's texture are its pale spots and stripes and not its dark body. The squid
 * being drawn bright already, the layer adds nothing to its colour; it marks those texels as glowing (GlowMarks), so the
 * relighting keeps them and bloom spreads them. It goes dark with the squid when it is hurt, and brightens with it over
 * ten ticks (CreatureLights.strength, the game's own sum).
 */
final class GlowSquidGlow extends GlowLayer<GlowSquid, SquidModel<GlowSquid>> {
	private static final ResourceLocation SOURCE = ResourceLocation.withDefaultNamespace("textures/entity/squid/glow_squid.png");
	private static final ResourceLocation GLOW = ResourceLocation.fromNamespaceAndPath("aetheris", "dynamic/glow_squid_glow");
	/** A pixel glows when its green is at least this (of 255): the spots and stripes are, the dark body is not. */
	static final int BRIGHT = 150;

	private GlowSquidGlow(RenderLayerParent<GlowSquid, SquidModel<GlowSquid>> parent) {
		super(parent, GLOW);
	}

	/** Each time the game makes its entity renderers (at start and whenever resources are loaded again). */
	@SuppressWarnings("unchecked")
	static void onAddLayers(EntityRenderersEvent.AddLayers event) {
		EntityRenderer<?> renderer = event.getRenderer(EntityType.GLOW_SQUID);
		// (another mod's renderer in the glow squid's place is left alone)
		if (!(renderer instanceof LivingEntityRenderer<?, ?> living) || !(living.getModel() instanceof SquidModel<?>))
			return;
		if (!glowTexture(SOURCE, GLOW, GlowSquidGlow::glows))
			return;
		LivingEntityRenderer<GlowSquid, SquidModel<GlowSquid>> squid = (LivingEntityRenderer<GlowSquid, SquidModel<GlowSquid>>) living;
		squid.addLayer(new GlowSquidGlow(squid));
	}

	/**
	 * Whether a pixel of the glow squid's texture glows: opaque and bright in green.
	 *
	 * @param pixel the pixel as NativeImage has it: alpha, blue, green, red from the top byte down
	 */
	static boolean glows(int x, int y, int width, int height, int pixel) {
		return pixel >>> 24 >= 128 && (pixel >> 8 & 255) >= BRIGHT;
	}

	@Override
	float strength(GlowSquid squid) {
		return (float) CreatureLights.strength(squid.getDarkTicksRemaining());
	}
}
