package com.comedymonkey.aetheris.integration.material;

import java.io.IOException;
import java.io.InputStream;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.comedymonkey.aetheris.material.AtlasImage;
import com.comedymonkey.aetheris.material.PbrAtlases;
import com.comedymonkey.aetheris.mixin.TextureAtlasAccessor;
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
	private static final Logger LOGGER = LoggerFactory.getLogger("Aetheris");

	private static volatile PbrAtlases latest = PbrAtlases.none();
	private static long versions;

	private McPbrAtlases() {}

	private static volatile boolean stale;
	/** Whether Built-in PBR was on when the atlases were last built. */
	private static boolean builtWithBuiltIn = true;

	/**
	 * The atlases for the game's current block atlas, built now if the game has stitched its atlas since they were last
	 * built. Called on the render thread, and only while the engine draws: with the engine off nothing is read and
	 * nothing is held, however large the resource pack (two images the size of the block atlas are hundreds of megabytes
	 * for a large one).
	 */
	public static PbrAtlases latest() {
		// (Built-in PBR switched since the atlases were built: built again, with or without the engine's own maps)
		boolean builtIn = com.comedymonkey.aetheris.integration.AetherisConfig.builtInPbr();
		if (builtIn != builtWithBuiltIn) {
			builtWithBuiltIn = builtIn;
			stale = true;
		}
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
		int levels = size.aetheris$mipLevel() + 1;
		if ((long) size.aetheris$width() * size.aetheris$height() > 1L << 28)
			throw new IllegalStateException("the block atlas is too large (" + size.aetheris$width() + " by " + size.aetheris$height() + ")");
		AtlasImage normal = new AtlasImage(size.aetheris$width(), size.aetheris$height(), levels, PbrAtlases.DEFAULT_NORMAL);
		AtlasImage specular = new AtlasImage(size.aetheris$width(), size.aetheris$height(), levels, PbrAtlases.DEFAULT_SPECULAR);
		ResourceManager resources = Minecraft.getInstance().getResourceManager();
		int textures = 0;
		java.util.Set<TextureAtlasSprite> mapped = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
		for (TextureAtlasSprite sprite : atlas.getTextures().values()) {
			textures++;
			place(resources, sprite, "_n", normal);
			if (place(resources, sprite, "_s", specular))
				mapped.add(sprite);
		}
		normal.buildLevels();
		specular.buildLevels();
		latest = new PbrAtlases(normal, specular, ++versions, textures, normal.placedCount(), specular.placedCount());
		withSpecular = mapped;
		LOGGER.info("PBR atlases built in {} ms: {}x{}, {} levels; of {} textures {} have a normal map and {} a specular map",
			(System.nanoTime() - start) / 1_000_000, normal.width(), normal.height(), levels, textures, normal.placedCount(), specular.placedCount());
	}

	private static volatile java.util.Set<TextureAtlasSprite> withSpecular = java.util.Set.of();

	/**
	 * Whether a texture has a specular map, whose alpha says pixel by pixel what of it gives off light. Such a texture
	 * has had its say: nothing is guessed about what of it glows (integration.terrain.QuadSink).
	 */
	public static boolean saysWhatGlows(TextureAtlasSprite sprite) {
		return withSpecular.contains(sprite);
	}

	/** Draws a texture's companion map into the atlas image, if any active pack has one; says whether one was drawn. */
	private static boolean place(ResourceManager resources, TextureAtlasSprite sprite, String suffix, AtlasImage into) {
		SpriteContents contents = sprite.contents();
		ResourceLocation name = contents.name();
		ResourceLocation file = ResourceLocation.fromNamespaceAndPath(name.getNamespace(), "textures/" + name.getPath() + suffix + ".png");
		Optional<Resource> resource = resources.getResource(file);
		// (the engine's own maps, at the bottom of the packs, left unread while Built-in PBR is off: BuiltInPbr)
		if (resource.isEmpty() || BuiltInPbr.leftOut(resource.get()))
			return false;
		try (InputStream in = resource.get().open(); NativeImage image = NativeImage.read(in)) {
			// an animated texture's file is its frames one above another: the first frame is as tall as it is wide in
			// proportion to the texture
			int frameHeight = Math.min(image.getHeight(), Math.max(1, image.getWidth() * contents.height() / contents.width()));
			into.place(sprite.getX(), sprite.getY(), contents.width(), contents.height(), image::getPixelRGBA, image.getWidth(), frameHeight);
			return true;
		} catch (IOException | RuntimeException e) {
			LOGGER.warn("Could not read {} (from {}); the texture is treated as having no such map: {}", file, resource.get().sourcePackId(),
				e.toString());
			return false;
		}
	}
}
