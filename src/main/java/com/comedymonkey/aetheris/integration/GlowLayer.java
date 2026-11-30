package com.comedymonkey.aetheris.integration;

import java.io.IOException;
import java.io.InputStream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.comedymonkey.aetheris.mixin.LightTextureAccessor;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.vertex.PoseStack;

import net.minecraft.client.Minecraft;
import net.minecraft.client.model.EntityModel;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.RenderLayerParent;
import net.minecraft.client.renderer.entity.layers.EyesLayer;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.LivingEntity;

/**
 * What glows on a creature the game lights like the rest of it, drawn again over it so that it glows in any light: a
 * layer of the kind the game gives a spider or an enderman for its eyes, the creature's model drawn again at full
 * brightness and added to the picture, with a texture that is clear but for what glows. That texture is made from the
 * creature's own (whichever resource pack gives it) by a rule of which texels glow ({@link #glowTexture}).
 * <p>
 * What is added is the glowing texels' colour times how far the light of the place falls short of full (the game's light
 * texture there, which the creature is drawn in): so a glowing texel is seen in its own colour whatever the light, as
 * bright as its texture and no brighter. (Added whole, as first made, it was twice its colour by day, near white.) The
 * layer is drawn as glowing eyes are, so it carries the engine's glow mark (GlowMarks) and is kept glowing and given to
 * bloom by the relighting, by day as by night: a creature drawn bright already (a glow squid, which the game draws in
 * block light 15) has nothing added, only the mark.
 * <p>
 * Drawn only while the engine draws and its Entity Lighting is on: switched to vanilla, the creature is the game's.
 */
abstract class GlowLayer<T extends LivingEntity, M extends EntityModel<T>> extends EyesLayer<T, M> {
	private static final Logger LOGGER = LoggerFactory.getLogger("Aetheris");

	/** Which texels of a creature's texture glow. */
	interface Rule {
		/**
		 * @param pixel the texel as NativeImage has it: alpha, blue, green, red from the top byte down
		 */
		boolean glows(int x, int y, int width, int height, int pixel);
	}

	private final RenderType type;

	GlowLayer(RenderLayerParent<T, M> parent, ResourceLocation glow) {
		super(parent);
		type = RenderType.eyes(glow);
	}

	/**
	 * Makes the glow texture from a creature's own, registered under {@code glow}: each texel that glows as it is, opaque;
	 * every other clear (so that neither its colour nor the glow mark falls there). False when the creature's texture cannot
	 * be read (the layer is then not added).
	 */
	static boolean glowTexture(ResourceLocation source, ResourceLocation glow, Rule rule) {
		Minecraft mc = Minecraft.getInstance();
		try (InputStream in = mc.getResourceManager().open(source); NativeImage image = NativeImage.read(in)) {
			NativeImage made = new NativeImage(image.getWidth(), image.getHeight(), true);
			for (int y = 0; y < image.getHeight(); y++)
				for (int x = 0; x < image.getWidth(); x++)
					made.setPixelRGBA(x, y, glowTexel(x, y, image.getWidth(), image.getHeight(), image.getPixelRGBA(x, y), rule));
			mc.getTextureManager().register(glow, new DynamicTexture(made));
			return true;
		} catch (IOException | RuntimeException e) {
			LOGGER.warn("The texture {} could not be read for its glow ({}); it does not glow", source, e.toString());
			return false;
		}
	}

	/** A texel of the glow texture: the creature's texel, made opaque, where it glows; clear black elsewhere. */
	static int glowTexel(int x, int y, int width, int height, int pixel, Rule rule) {
		return rule.glows(x, y, width, height, pixel) ? pixel | 0xFF000000 : 0;
	}

	/**
	 * The colour the layer is drawn with, as the game takes a colour (alpha, red, green, blue a byte each): the glow's
	 * texels are added times how far the light the creature is drawn in falls short of full, and its alpha (which marks it)
	 * is how strongly it glows now.
	 *
	 * @param drawnIn  how bright the game draws the creature where it is, 0 to 1 (the brightest of its light texture's
	 *                 red, green and blue there)
	 * @param strength how strongly it glows now, 0 to 1
	 */
	static int colour(float drawnIn, float strength) {
		float glow = Math.max(0, Math.min(1, strength)), added = Math.max(0, Math.min(1, 1 - drawnIn)) * glow;
		int rgb = Math.round(added * 255), alpha = Math.round(glow * 255);
		return alpha << 24 | rgb << 16 | rgb << 8 | rgb;
	}

	/** How strongly the creature glows now, 0 to 1 (a glow squid hurt goes dark). */
	float strength(T entity) {
		return 1;
	}

	@Override
	public void render(PoseStack pose, MultiBufferSource buffers, int light, T entity, float limbSwing, float limbSwingAmount, float partialTick, float age,
		float headYaw, float headPitch) {
		if (!AetherisClient.drawsTerrain() || !AetherisConfig.RELIGHT_ENTITIES.get())
			return;
		float strength = strength(entity);
		if (strength <= 0)
			return;
		getParentModel().renderToBuffer(pose, buffers.getBuffer(type), LightTexture.FULL_BRIGHT, OverlayTexture.NO_OVERLAY, colour(drawnIn(light), strength));
	}

	/** How bright the game draws what is drawn in this light (packed block and sky light), from its light texture. */
	private static float drawnIn(int light) {
		try {
			NativeImage pixels = ((LightTextureAccessor) Minecraft.getInstance().gameRenderer.lightTexture()).aetheris$lightPixels();
			int pixel = pixels.getPixelRGBA(Math.min(LightTexture.block(light), 15), Math.min(LightTexture.sky(light), 15));
			return Math.max(pixel & 255, Math.max(pixel >> 8 & 255, pixel >> 16 & 255)) / 255f;
		} catch (RuntimeException | LinkageError e) {
			// (the light texture as the game keeps it could not be read: taken as dark, so the glow is added whole)
			return 0;
		}
	}

	@Override
	public RenderType renderType() {
		return type;
	}
}
