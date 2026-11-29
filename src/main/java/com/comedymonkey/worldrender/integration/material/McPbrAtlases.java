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

	private static volatile boolean stale;

	/**
	 * The atlases for the game's current block atlas, built now if the game has stitched its atlas since they were last
	 * built. Called on the render thread, and only while the engine draws: with the engine off nothing is read and
	 * nothing is held, however large the resource pack (two images the size of the block atlas are hundreds of megabytes
	 * for a large one).
	 */
	public static PbrAtlases latest() {
		if (stale) {
			stale = false;
			try {
				build(Minecraft.getInstance().getModelManager().getAtlas(InventoryMenu.BLOCK_ATLAS));
			} catch (OutOfMemoryError | RuntimeException e) {
				latest = PbrAtlases.none();
				LOGGER.warn("The PBR atlases could not be built; textures are drawn without normal and specular maps: {}", e.toString());
			}
		}
		return latest;
	}

	/** The game has stitched its block atlas: the companion atlases are out of date, and are built when next wanted. */
	public static void onStitched(TextureAtlasStitchedEvent event) {
		if (event.getAtlas().location().equals(InventoryMenu.BLOCK_ATLAS))
			stale = true;
	}

	private static void build(TextureAtlas atlas) {
		long start = System.nanoTime();
		TextureAtlasAccessor size = (TextureAtlasAccessor) atlas;
		// one more than the game's count of halvings
		int levels = size.worldrender$mipLevel() + 1;
		if ((long) size.worldrender$width() * size.worldrender$height() > 1L << 28)
			throw new IllegalStateException("the block atlas is too large (" + size.worldrender$width() + " by " + size.worldrender$height() + ")");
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
