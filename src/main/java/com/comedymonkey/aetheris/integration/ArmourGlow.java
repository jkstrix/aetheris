package com.comedymonkey.aetheris.integration;

import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.comedymonkey.aetheris.material.GlowSheet;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;

import net.minecraft.client.Minecraft;
import net.minecraft.client.model.Model;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;

/**
 * The glowing parts of a piece of armour, drawn again over it so that they glow in any light, as a creature's are
 * ({@link GlowLayer}) and an item's ({@link ItemGlow}). What glows is what a specular map beside the armour's texture
 * says gives off light (LabPBR: an alpha under 255 is the strength): for {@code textures/models/armor/name_layer_1.png},
 * the file {@code textures/models/armor/name_layer_1_s.png}, in whichever resource pack or mod gives it. Armour with no
 * such file is as the game draws it.
 * <p>
 * From the mixin (mixin.ArmourGlowMixin), as the game has drawn a layer of armour on a figure: the same model is drawn
 * again with a texture that is clear but for the glow, made once for each armour texture and made again when the
 * resource packs change. The glow gives no light to the world. Only while the engine draws and its Entity Lighting is on:
 * switched to vanilla, armour is the game's and nothing of it glows. Render thread only.
 */
public final class ArmourGlow {
	private static final Logger LOGGER = LoggerFactory.getLogger("Aetheris");
	private static final Map<ResourceLocation, Optional<Made>> KNOWN = new HashMap<>();

	private record Made(ResourceLocation texture, RenderType type) {}

	private ArmourGlow() {}

	/** From the mixin: the game has drawn this model as armour, with this texture, in this light. */
	public static void drawn(PoseStack pose, MultiBufferSource buffers, int light, Model model, ResourceLocation texture) {
		if (texture == null || !AetherisClient.drawsTerrain() || !AetherisConfig.RELIGHT_ENTITIES.get())
			return;
		Optional<Made> made = KNOWN.get(texture);
		if (made == null) {
			// (a mod that names a texture anew each time it draws would fill this without end)
			if (KNOWN.size() >= 1024)
				forget();
			made = Optional.ofNullable(make(texture));
			KNOWN.put(texture, made);
		}
		if (made.isEmpty())
			return;
		model.renderToBuffer(pose, buffers.getBuffer(made.get().type), LightTexture.FULL_BRIGHT, OverlayTexture.NO_OVERLAY,
			GlowLayer.colour(GlowLayer.drawnIn(light), 1));
	}

	/** The resource packs have changed: every armour's glow is made again when next wanted. */
	public static void forget() {
		if (RenderSystem.isOnRenderThread())
			for (Optional<Made> made : KNOWN.values())
				made.ifPresent(glow -> Minecraft.getInstance().getTextureManager().release(glow.texture));
		KNOWN.clear();
		GlowLights.forget();
	}

	/**
	 * The light an armour texture gives off as a whole by what its specular map says glows (material.TextureGlow), or null
	 * for none: read from the files each time asked (GlowLights keeps the answer).
	 */
	static com.comedymonkey.aetheris.material.TextureGlow.Light lightOf(ResourceLocation texture) {
		ResourceManager resources = Minecraft.getInstance().getResourceManager();
		Optional<Resource> colour = resources.getResource(texture);
		Optional<Resource> specular = resources.getResource(texture.withPath(ArmourGlow::specularOf));
		if (colour.isEmpty() || specular.isEmpty())
			return null;
		try (InputStream colourIn = colour.get().open(); NativeImage image = NativeImage.read(colourIn); InputStream specularIn = specular.get().open();
			NativeImage says = NativeImage.read(specularIn)) {
			int width = image.getWidth(), height = image.getHeight();
			int[] pixels = new int[width * height], glow = new int[width * height];
			for (int y = 0; y < height; y++)
				for (int x = 0; x < width; x++) {
					pixels[y * width + x] = image.getPixelRGBA(x, y);
					glow[y * width + x] = says.getPixelRGBA(x * says.getWidth() / width, y * says.getHeight() / height);
				}
			return com.comedymonkey.aetheris.material.TextureGlow.light(width, height, pixels, glow);
		} catch (IOException | RuntimeException e) {
			return null;
		}
	}

	/** The file that says what of a texture glows: the texture's own name with {@code _s} before its ending. */
	static String specularOf(String path) {
		int dot = path.lastIndexOf('.');
		return dot < 0 || dot < path.lastIndexOf('/') ? path + "_s" : path.substring(0, dot) + "_s" + path.substring(dot);
	}

	private static Made make(ResourceLocation texture) {
		ResourceManager resources = Minecraft.getInstance().getResourceManager();
		Optional<Resource> colour = resources.getResource(texture);
		Optional<Resource> specular = resources.getResource(texture.withPath(ArmourGlow::specularOf));
		if (colour.isEmpty() || specular.isEmpty())
			return null;
		try (InputStream colourIn = colour.get().open(); NativeImage image = NativeImage.read(colourIn); InputStream specularIn = specular.get().open();
			NativeImage says = NativeImage.read(specularIn)) {
			int width = image.getWidth(), height = image.getHeight();
			NativeImage glow = new NativeImage(width, height, true);
			boolean any = false;
			for (int y = 0; y < height; y++)
				for (int x = 0; x < width; x++) {
					int pixel = GlowSheet.texel(image.getPixelRGBA(x, y), says.getPixelRGBA(x * says.getWidth() / width, y * says.getHeight() / height));
					glow.setPixelRGBA(x, y, pixel);
					any |= pixel != 0;
				}
			if (!any) {
				glow.close();
				return null;
			}
			ResourceLocation name = ResourceLocation.fromNamespaceAndPath("aetheris", "glow/armour/" + texture.getNamespace() + "/" + texture.getPath());
			Minecraft.getInstance().getTextureManager().register(name, new DynamicTexture(glow));
			return new Made(name, ArmourGlowType.of(name));
		} catch (IOException | RuntimeException e) {
			LOGGER.warn("The armour texture {} could not be read for its glow ({}); it does not glow", texture, e.toString());
			return null;
		}
	}
}
