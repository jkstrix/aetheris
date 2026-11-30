package com.comedymonkey.aetheris.integration;

import java.io.IOException;
import java.io.InputStream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.vertex.PoseStack;

import net.minecraft.client.Minecraft;
import net.minecraft.client.model.DrownedModel;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.renderer.entity.RenderLayerParent;
import net.minecraft.client.renderer.entity.layers.EyesLayer;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.monster.Drowned;
import net.neoforged.neoforge.client.event.EntityRenderersEvent;

/**
 * The drowned's eyes and mouth glow in the dark, as the owner asked ("drowneds mouths and eyes don't glow and they
 * should"). In the game they are bright blue-green in the texture and lit like the rest of the creature, so in dark
 * water they go as dark as it does.
 * <p>
 * A layer is added to the game's drowned renderer, of the kind the game gives a spider or an enderman for its eyes: the
 * same model drawn again at full brightness and added to the picture, with a texture that is black but for what glows.
 * That texture is made here from the drowned's own (whichever resource pack gives it): on the head, the pixels that are
 * bright in both green and blue, which in the game's texture are the eyes and the mouth and nothing else.
 * <p>
 * Drawn only while the engine draws and its Entity Lighting is on: switched to vanilla, the drowned is the game's.
 */
final class DrownedGlow extends EyesLayer<Drowned, DrownedModel<Drowned>> {
	private static final Logger LOGGER = LoggerFactory.getLogger("Aetheris");
	private static final ResourceLocation SOURCE = ResourceLocation.withDefaultNamespace("textures/entity/zombie/drowned.png");
	private static final ResourceLocation GLOW = ResourceLocation.fromNamespaceAndPath("aetheris", "dynamic/drowned_glow");
	/** A pixel glows when its green and its blue are both at least this (of 255): the eyes and mouth are, the skin is not. */
	static final int BRIGHT = 160;

	private final RenderType type = RenderType.eyes(GLOW);

	private DrownedGlow(RenderLayerParent<Drowned, DrownedModel<Drowned>> parent) {
		super(parent);
	}

	/** Each time the game makes its entity renderers (at start and whenever resources are loaded again). */
	@SuppressWarnings("unchecked")
	static void onAddLayers(EntityRenderersEvent.AddLayers event) {
		EntityRenderer<?> renderer = event.getRenderer(EntityType.DROWNED);
		// (another mod may have put a renderer of its own kind in the drowned's place: then it is left alone)
		if (!(renderer instanceof LivingEntityRenderer<?, ?> living) || !(living.getModel() instanceof DrownedModel<?>))
			return;
		if (!makeTexture())
			return;
		LivingEntityRenderer<Drowned, DrownedModel<Drowned>> drowned = (LivingEntityRenderer<Drowned, DrownedModel<Drowned>>) living;
		drowned.addLayer(new DrownedGlow(drowned));
	}

	/** Makes the glow texture from the drowned's own; false when that cannot be read (the layer is then not added). */
	private static boolean makeTexture() {
		Minecraft mc = Minecraft.getInstance();
		try (InputStream in = mc.getResourceManager().open(SOURCE); NativeImage image = NativeImage.read(in)) {
			NativeImage glow = new NativeImage(image.getWidth(), image.getHeight(), true);
			for (int y = 0; y < image.getHeight(); y++)
				for (int x = 0; x < image.getWidth(); x++) {
					int pixel = image.getPixelRGBA(x, y);
					glow.setPixelRGBA(x, y, glows(x, y, image.getWidth(), image.getHeight(), pixel) ? pixel | 0xFF000000 : 0xFF000000);
				}
			mc.getTextureManager().register(GLOW, new DynamicTexture(glow));
			return true;
		} catch (IOException | RuntimeException e) {
			LOGGER.warn("The drowned's texture could not be read for its glow ({}); it does not glow", e.toString());
			return false;
		}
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

	@Override
	public void render(PoseStack pose, MultiBufferSource buffers, int light, Drowned drowned, float limbSwing, float limbSwingAmount, float partialTick, float age,
		float headYaw, float headPitch) {
		if (!AetherisClient.drawsTerrain() || !AetherisConfig.RELIGHT_ENTITIES.get())
			return;
		super.render(pose, buffers, light, drowned, limbSwing, limbSwingAmount, partialTick, age, headYaw, headPitch);
	}

	@Override
	public RenderType renderType() {
		return type;
	}
}
