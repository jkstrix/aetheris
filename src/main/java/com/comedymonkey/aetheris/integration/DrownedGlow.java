package com.comedymonkey.aetheris.integration;

import net.minecraft.client.model.DrownedModel;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.renderer.entity.RenderLayerParent;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.monster.Drowned;
import net.neoforged.neoforge.client.event.EntityRenderersEvent;

/**
 * The drowned's eyes and mouth glow, as the owner asked ("drowneds mouths and eyes don't glow and they should"). In the
 * game they are bright blue-green in the texture and lit like the rest of the creature, so in dark water they go as dark
 * as it does, and by day they are not told from its skin.
 * <p>
 * A glow layer (GlowLayer) is added to the game's drowned renderer, with a texture made from the drowned's own: on the
 * head, the texels bright in both green and blue, which in the game's texture are the eyes and the mouth and nothing else.
 */
final class DrownedGlow extends GlowLayer<Drowned, DrownedModel<Drowned>> {
	private static final ResourceLocation SOURCE = ResourceLocation.withDefaultNamespace("textures/entity/zombie/drowned.png");
	private static final ResourceLocation GLOW = ResourceLocation.fromNamespaceAndPath("aetheris", "dynamic/drowned_glow");
	/** A pixel glows when its green and its blue are both at least this (of 255): the eyes and mouth are, the skin is not. */
	static final int BRIGHT = 160;

	private DrownedGlow(RenderLayerParent<Drowned, DrownedModel<Drowned>> parent) {
		super(parent, GLOW);
	}

	/** Each time the game makes its entity renderers (at start and whenever resources are loaded again). */
	@SuppressWarnings("unchecked")
	static void onAddLayers(EntityRenderersEvent.AddLayers event) {
		EntityRenderer<?> renderer = event.getRenderer(EntityType.DROWNED);
		// (another mod may have put a renderer of its own kind in the drowned's place: then it is left alone)
		if (!(renderer instanceof LivingEntityRenderer<?, ?> living) || !(living.getModel() instanceof DrownedModel<?>))
			return;
		if (!glowTexture(SOURCE, GLOW, DrownedGlow::glows))
			return;
		LivingEntityRenderer<Drowned, DrownedModel<Drowned>> drowned = (LivingEntityRenderer<Drowned, DrownedModel<Drowned>>) living;
		drowned.addLayer(new DrownedGlow(drowned));
	}

	/**
	 * Whether a pixel of the drowned's texture glows: on the head (the top quarter of the left half, in the layout every
	 * zombie's texture has), opaque, and bright in both green and blue.
	 *
	 * @param pixel the pixel as NativeImage has it: alpha, blue, green, red from the top byte down
	 */
	static boolean glows(int x, int y, int width, int height, int pixel) {
		if (x * 2 >= width || y * 4 >= height)
			return false;
		int alpha = pixel >>> 24, blue = pixel >> 16 & 255, green = pixel >> 8 & 255;
		return alpha >= 128 && green >= BRIGHT && blue >= BRIGHT;
	}
}
