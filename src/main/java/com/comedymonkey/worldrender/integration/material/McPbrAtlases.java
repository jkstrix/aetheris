package com.comedymonkey.worldrender.integration.material;

import java.io.IOException;
import java.io.InputStream;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.comedymonkey.worldrender.material.AtlasImage;
import com.comedymonkey.worldrender.material.PbrAtlases;
import com.comedymonkey.worldrender.mixin.TextureAtlasAccessor;
import com.mojang.blaze3d.platform.NativeImage;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.inventory.InventoryMenu;
import net.neoforged.neoforge.client.event.TextureAtlasStitchedEvent;

/**
 * Builds the engine's normal and specular atlases each time the game builds its block atlas. For every texture in the
 * atlas it looks for the LabPBR companion files beside the texture ({@code name_n.png} and {@code name_s.png}), in
 * whatever resource packs are active, and draws them into the same place the texture has in the block atlas.
 * <p>
 * An animated texture's companions are read from their first frame only.
 */
public final class McPbrAtlases {
	private static final Logger LOGGER = LoggerFactory.getLogger("WorldRender");

	private static volatile PbrAtlases latest = PbrAtlases.none();
	private static long versions;

	private McPbrAtlases() {}

	/** The atlases for the game's current block atlas. */
	public static PbrAtlases latest() {
		return latest;
	}

	public static void onStitched(TextureAtlasStitchedEvent event) {
		TextureAtlas atlas = event.getAtlas();
		if (!atlas.location().equals(InventoryMenu.BLOCK_ATLAS))
			return;
		long start = System.nanoTime();
		TextureAtlasAccessor size = (TextureAtlasAccessor) atlas;
		// one more than the game's count of halvings
		int levels = size.worldrender$mipLevel() + 1;
		AtlasImage normal = new AtlasImage(size.worldrender$width(), size.worldrender$height(), levels, PbrAtlases.DEFAULT_NORMAL);
		AtlasImage specular = new AtlasImage(size.worldrender$width(), size.worldrender$height(), levels, PbrAtlases.DEFAULT_SPECULAR);
		ResourceManager resources = Minecraft.getInstance().getResourceManager();
		int textures = 0;
		for (TextureAtlasSprite sprite : atlas.getTextures().values()) {
			textures++;
			place(resources, sprite, "_n", normal);
			place(resources, sprite, "_s", specular);
		}
		normal.buildLevels();
		specular.buildLevels();
		latest = new PbrAtlases(normal, specular, ++versions, textures, normal.placedCount(), specular.placedCount());
		LOGGER.info("PBR atlases built in {} ms: {}x{}, {} levels; of {} textures {} have a normal map and {} a specular map",
			(System.nanoTime() - start) / 1_000_000, normal.width(), normal.height(), levels, textures, normal.placedCount(), specular.placedCount());
	}

	/** Draws a texture's companion map into the atlas image, if any active pack has one. */
	private static void place(ResourceManager resources, TextureAtlasSprite sprite, String suffix, AtlasImage into) {
		SpriteContents contents = sprite.contents();
		ResourceLocation name = contents.name();
		ResourceLocation file = ResourceLocation.fromNamespaceAndPath(name.getNamespace(), "textures/" + name.getPath() + suffix + ".png");
		Optional<Resource> resource = resources.getResource(file);
		if (resource.isEmpty())
			return;
		try (InputStream in = resource.get().open(); NativeImage image = NativeImage.read(in)) {
			// an animated texture's file is its frames one above another: the first frame is as tall as it is wide in
			// proportion to the texture
			int frameHeight = Math.min(image.getHeight(), Math.max(1, image.getWidth() * contents.height() / contents.width()));
			into.place(sprite.getX(), sprite.getY(), contents.width(), contents.height(), image::getPixelRGBA, image.getWidth(), frameHeight);
		} catch (IOException | RuntimeException e) {
			LOGGER.warn("Could not read {} (from {}); the texture is treated as having no such map: {}", file, resource.get().sourcePackId(),
				e.toString());
		}
	}
}
