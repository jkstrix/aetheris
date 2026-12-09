package com.comedymonkey.aetheris.integration.material;

import java.io.IOException;
import java.io.InputStream;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.comedymonkey.aetheris.material.AtlasImage;
import com.comedymonkey.aetheris.material.PbrAtlases;
import com.comedymonkey.aetheris.material.TextureGlow;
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
	/** Where those atlases hold only their fill, taken against them (material.AtlasFill). */
	private static volatile com.comedymonkey.aetheris.material.AtlasFill fill = com.comedymonkey.aetheris.material.AtlasFill.NONE;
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
		// (and Glowing Textures Give Light: the light lent within each texture is worked out only while it is on)
		if (com.comedymonkey.aetheris.integration.AetherisConfig.textureLights() != builtWithLent)
			stale = true;
		if (stale) {
			stale = false;
			try {
				build(Minecraft.getInstance().getModelManager().getAtlas(InventoryMenu.BLOCK_ATLAS));
			} catch (OutOfMemoryError | RuntimeException e) {
				latest = PbrAtlases.none();
				fill = com.comedymonkey.aetheris.material.AtlasFill.NONE;
				LOGGER.warn("The PBR atlases could not be built; textures are drawn without normal and specular maps: {}", e.toString());
			}
		}
		return latest;
	}

	/**
	 * Where the atlases {@link #latest} last gave hold only their fill, for marking quads as they are meshed (QuadSink).
	 * Read from the meshing threads; it names the build it was taken against, and a mark is used only while that build is
	 * the one drawn with, so a mesh made against an older build is drawn as it always was.
	 */
	public static com.comedymonkey.aetheris.material.AtlasFill fill() {
		return fill;
	}

	/** The game has stitched its block atlas: the companion atlases are out of date, and are built when next wanted. */
	public static void onStitched(TextureAtlasStitchedEvent event) {
		if (!event.getAtlas().location().equals(InventoryMenu.BLOCK_ATLAS))
			return;
		stale = true;
		// With Glowing Textures Give Light on, built now and not when next wanted: the terrain's sections are meshed again
		// after the atlas is stitched, and the lights their blocks cast are recorded as they are (integration.terrain
		// .TextureLights). Built later, every section would be meshed a second time to record them.
		try {
			if (com.comedymonkey.aetheris.integration.AetherisConfig.textureLights() && com.comedymonkey.aetheris.integration.AetherisConfig.ENABLED.get()) {
				stale = false;
				builtWithBuiltIn = com.comedymonkey.aetheris.integration.AetherisConfig.builtInPbr();
				build(event.getAtlas());
			}
		} catch (OutOfMemoryError | RuntimeException e) {
			// (built when next wanted instead, where a failure is reported)
			stale = true;
		}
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
		// What each texture's glowing parts give (material.TextureGlow): the light the texture gives off as a whole, kept
		// for every texture with a specular map that says some of it glows; and, with Glowing Textures Give Light on, the
		// light lent within the texture, drawn into an image of its own (which is the size of the atlas only when some
		// texture lends any).
		boolean lends = com.comedymonkey.aetheris.integration.AetherisConfig.textureLights();
		java.util.Map<TextureAtlasSprite, TextureGlow.Light> giving = new java.util.IdentityHashMap<>();
		AtlasImage lent = null;
		long signature = 17;
		// (and the glowing parts themselves, to draw again over an item that wears the texture: material.GlowSheet)
		java.util.List<TextureAtlasSprite> glowing = new java.util.ArrayList<>();
		java.util.List<int[]> glowingPixels = new java.util.ArrayList<>();
		for (TextureAtlasSprite sprite : atlas.getTextures().values()) {
			textures++;
			place(resources, sprite, "_n", normal);
			if (!place(resources, sprite, "_s", specular))
				continue;
			mapped.add(sprite);
			try {
				SpriteContents contents = sprite.contents();
				int width = contents.width(), height = contents.height();
				int[] glow = specular.pixels(sprite.getX(), sprite.getY(), width, height);
				boolean any = false;
				for (int pixel : glow)
					any |= TextureGlow.strength(pixel) > 0;
				if (!any)
					continue;
				int[] colour = new int[width * height];
				for (int y = 0; y < height; y++)
					for (int x = 0; x < width; x++)
						colour[y * width + x] = sprite.getPixelRGBA(0, x, y);
				TextureGlow.Light light = TextureGlow.light(width, height, colour, glow);
				if (light == null)
					continue;
				giving.put(sprite, light);
				int[] again = com.comedymonkey.aetheris.material.GlowSheet.glow(colour, glow);
				if (again != null) {
					glowing.add(sprite);
					glowingPixels.add(again);
				}
				signature = signature * 31 + contents.name().hashCode();
				signature = signature * 31 + Float.floatToIntBits(light.power());
				signature = signature * 31 + Float.floatToIntBits(light.red() + 2 * light.green() + 4 * light.blue());
				if (!lends)
					continue;
				int[] pixels = TextureGlow.lent(width, height, colour, normal.pixels(sprite.getX(), sprite.getY(), width, height), glow);
				if (pixels == null)
					continue;
				if (lent == null)
					lent = new AtlasImage(size.aetheris$width(), size.aetheris$height(), levels, PbrAtlases.NOTHING_LENT);
				lent.place(sprite.getX(), sprite.getY(), width, height, (x, y) -> pixels[y * width + x], width, height);
			} catch (RuntimeException e) {
				LOGGER.warn("Could not work out the light {} gives; it is taken as giving none: {}", sprite.contents().name(), e.toString());
			}
		}
		normal.buildLevels();
		// (what glows as a strength, none being 0, before the smaller levels are averaged from it)
		specular.glowAsStrength();
		specular.buildLevels();
		if (lent != null)
			lent.buildLevels();
		else
			lent = new AtlasImage(1, 1, 1, PbrAtlases.NOTHING_LENT);
		latest = new PbrAtlases(normal, specular, ++versions, textures, normal.placedCount(), specular.placedCount(), lent);
		fill = com.comedymonkey.aetheris.material.AtlasFill.of(versions, normal, specular);
		withSpecular = mapped;
		builtWithLent = lends;
		lights = new Lights(giving, signature);
		glows = glows(glowing, glowingPixels);
		if (!giving.isEmpty())
			LOGGER.info("{} textures have parts that glow{}", giving.size(), lends ? "; " + lent.placedCount() + " of them lend light to the rest of the texture" : "");
		LOGGER.info("PBR atlases built in {} ms: {}x{}, {} levels; of {} textures {} have a normal map and {} a specular map",
			(System.nanoTime() - start) / 1_000_000, normal.width(), normal.height(), levels, textures, normal.placedCount(), specular.placedCount());
	}

	private static volatile java.util.Set<TextureAtlasSprite> withSpecular = java.util.Set.of();
	/** Whether Glowing Textures Give Light was on when the atlases were last built. */
	private static volatile boolean builtWithLent;

	/** The light each texture with glowing parts gives off as a whole, and a number that changes when any of it does. */
	private record Lights(java.util.Map<TextureAtlasSprite, TextureGlow.Light> giving, long signature) {}

	private static volatile Lights lights = new Lights(java.util.Map.of(), 0);

	/**
	 * The glowing parts of the atlas's textures, laid out together on a sheet (material.GlowSheet).
	 *
	 * @param pixels the sheet's, its rows one after another, four bytes packed red lowest; null for a sheet of nothing
	 * @param places where each texture with glowing parts lies on it
	 */
	public record Glows(int width, int height, int[] pixels, java.util.Map<TextureAtlasSprite, com.comedymonkey.aetheris.material.GlowSheet.Place> places) {}

	private static final Glows NO_GLOWS = new Glows(1, 1, null, java.util.Map.of());
	private static volatile Glows glows = NO_GLOWS;

	/** The glowing parts of the atlas's textures, as the atlases were last built: a new object each time they are. */
	public static Glows glows() {
		return glows;
	}

	private static Glows glows(java.util.List<TextureAtlasSprite> sprites, java.util.List<int[]> pixels) {
		if (sprites.isEmpty())
			return NO_GLOWS;
		int[] widths = new int[sprites.size()], heights = new int[sprites.size()];
		for (int i = 0; i < widths.length; i++) {
			widths[i] = sprites.get(i).contents().width();
			heights[i] = sprites.get(i).contents().height();
		}
		com.comedymonkey.aetheris.material.GlowSheet.Layout layout = com.comedymonkey.aetheris.material.GlowSheet.pack(widths, heights, 4096);
		int[] sheet = new int[layout.width() * layout.height()];
		java.util.Map<TextureAtlasSprite, com.comedymonkey.aetheris.material.GlowSheet.Place> places = new java.util.IdentityHashMap<>();
		for (int i = 0; i < widths.length; i++) {
			com.comedymonkey.aetheris.material.GlowSheet.Place place = layout.places()[i];
			if (place == null)
				continue;
			for (int y = 0; y < place.height(); y++)
				System.arraycopy(pixels.get(i), y * place.width(), sheet, (place.y() + y) * layout.width() + place.x(), place.width());
			places.put(sprites.get(i), place);
		}
		return new Glows(layout.width(), layout.height(), sheet, places);
	}

	/**
	 * The light a texture gives off as a whole, by what its specular map says glows (material.TextureGlow); null for a
	 * texture that gives none, or that has no such map. As the atlases were last built. Read from the meshing threads.
	 */
	public static TextureGlow.Light lightOf(TextureAtlasSprite sprite) {
		return lights.giving.get(sprite);
	}

	/** A number that is different whenever {@link #lightOf} would answer differently for some texture. */
	public static long lightsSignature() {
		return lights.signature;
	}

	/** Whether any texture gives light. */
	public static boolean anyLight() {
		return !lights.giving.isEmpty();
	}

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
