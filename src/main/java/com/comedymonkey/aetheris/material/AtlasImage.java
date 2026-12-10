package com.comedymonkey.aetheris.material;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

/**
 * An image laid out exactly like the game's block texture atlas, holding something other than colour for each texture
 * in it: its normal map, or its material map (docs/architecture/04-material-system.md, section 5). Because the layout
 * is the same, the texture coordinates a vertex already has address all of them.
 * <p>
 * It starts filled with a value that means "nothing special here", so a texture with no map of its own behaves as a
 * flat, plain surface. Each texture's map is then drawn into its place, and smaller versions (mip levels) are made
 * texture by texture, so that one texture's values never blend into its neighbour's.
 * <p>
 * Pixels are four bytes, red first. Built off the render thread or on it; not shared between threads while building.
 */
public final class AtlasImage {
	private record Placed(int x, int y, int width, int height) {}

	private final int width, height;
	private final ByteBuffer[] levels;
	private final List<Placed> placed = new ArrayList<>();

	/**
	 * @param levels       how many sizes to keep: the full size and each halving after it, as the game's atlas has
	 * @param defaultPixel the "nothing special" value, as red, green, blue, alpha bytes packed with red lowest
	 */
	public AtlasImage(int width, int height, int levels, int defaultPixel) {
		this.width = width;
		this.height = height;
		this.levels = new ByteBuffer[levels];
		for (int level = 0; level < levels; level++) {
			int w = Math.max(1, width >> level), h = Math.max(1, height >> level);
			ByteBuffer pixels = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.LITTLE_ENDIAN);
			for (int i = 0; i < w * h; i++)
				pixels.putInt(i * 4, defaultPixel);
			this.levels[level] = pixels;
		}
	}

	/** A source of pixels for one texture's map: red, green, blue, alpha packed with red lowest. */
	@FunctionalInterface
	public interface Source {
		int pixel(int x, int y);
	}

	/**
	 * Draws one texture's map into its place in the atlas. The map may be a different size from the texture; it is
	 * stretched or shrunk to fit, taking the nearest pixel.
	 *
	 * @param x            where the texture is in the atlas
	 * @param sourceWidth  the size of the map
	 */
	public void place(int x, int y, int textureWidth, int textureHeight, Source source, int sourceWidth, int sourceHeight) {
		ByteBuffer full = levels[0];
		for (int row = 0; row < textureHeight; row++) {
			int sourceY = Math.min(sourceHeight - 1, row * sourceHeight / textureHeight);
			for (int column = 0; column < textureWidth; column++) {
				int sourceX = Math.min(sourceWidth - 1, column * sourceWidth / textureWidth);
				int pixel = source.pixel(sourceX, sourceY);
				full.putInt(((y + row) * width + x + column) * 4, pixel);
				leastAlpha = Math.min(leastAlpha, pixel >>> 24);
			}
		}
		placed.add(new Placed(x, y, textureWidth, textureHeight));
	}

	/**
	 * One texture's part of the full-size image, as pixels row after row: what was placed there, or the "nothing special"
	 * value where nothing was.
	 */
	public int[] pixels(int x, int y, int textureWidth, int textureHeight) {
		int[] pixels = new int[textureWidth * textureHeight];
		ByteBuffer full = levels[0];
		for (int row = 0; row < textureHeight; row++)
			for (int column = 0; column < textureWidth; column++)
				pixels[row * textureWidth + column] = full.getInt(((y + row) * width + x + column) * 4);
		return pixels;
	}

	private int leastAlpha = 255;

	/**
	 * The least alpha of any pixel placed: 255 when none has been placed or none has less. Pixels not placed keep the
	 * "nothing special" value, whose alpha is 255 in both kinds of map; the smaller levels are averages of the full one.
	 */
	public int leastAlphaPlaced() {
		return leastAlpha;
	}

	/**
	 * Turns a specular map's alpha from LabPBR's (255 for no light given off, less for the strength) into the strength
	 * alone: 255 becomes 0, everywhere and at every level. To be called once every map is placed and before
	 * {@link #buildLevels}, so that the smaller levels are averages of strengths. As LabPBR has it they are not: one pixel
	 * that glows among three that do not averaged to just under 255, which says "glows strongly", and a face seen from far
	 * off or at a steep angle glowed all over (the owner, 2026-12-08: "Emissive textures that are far or at too steep an
	 * angle look funny"). {@link #leastAlphaPlaced} still says what the maps placed said.
	 * <p>
	 * The shaders read it as they did (terrain/gbuffer.frag, terrain/forward.frag: an alpha over 0.999 is none, less is the
	 * strength): the strongest kept is 254, so none of what is kept or averaged from it reads as LabPBR's "none", and a
	 * pixel read alone, close to, is what it was.
	 */
	public void glowAsStrength() {
		for (ByteBuffer pixels : levels)
			for (int at = 3; at < pixels.capacity(); at += 4)
				if (pixels.get(at) == (byte) 255)
					pixels.put(at, (byte) 0);
	}

	/**
	 * Makes the smaller levels: each pixel is the average of the four it covers in the level above, taken within its own
	 * texture only.
	 */
	public void buildLevels() {
		for (int level = 1; level < levels.length; level++) {
			ByteBuffer above = levels[level - 1], here = levels[level];
			int aboveWidth = Math.max(1, width >> (level - 1)), hereWidth = Math.max(1, width >> level);
			for (Placed texture : placed) {
				int x = texture.x >> level, y = texture.y >> level, w = texture.width >> level, h = texture.height >> level;
				for (int row = 0; row < h; row++)
					for (int column = 0; column < w; column++) {
						int from = ((y + row) * 2 * aboveWidth + (x + column) * 2) * 4;
						int a = above.getInt(from), b = above.getInt(from + 4), c = above.getInt(from + aboveWidth * 4),
							d = above.getInt(from + aboveWidth * 4 + 4);
						int mixed = 0;
						for (int shift = 0; shift < 32; shift += 8)
							mixed |= (((a >>> shift & 0xFF) + (b >>> shift & 0xFF) + (c >>> shift & 0xFF) + (d >>> shift & 0xFF) + 2) / 4) << shift;
						here.putInt(((y + row) * hereWidth + x + column) * 4, mixed);
					}
			}
		}
	}

	public int width() {
		return width;
	}

	public int height() {
		return height;
	}

	public int levelCount() {
		return levels.length;
	}

	/** One level's pixels, the full size first. */
	public ByteBuffer level(int level) {
		return levels[level];
	}

	/** How many textures have had a map placed. */
	public int placedCount() {
		return placed.size();
	}

	/**
	 * Which squares of {@code 1 << shift} texels of the full size a map was placed in, or a smaller level of one written to,
	 * a bit for each square, row after row of {@code width >> shift} squares (rounded up); every other square holds the
	 * "nothing special" value at every level up to {@code shift}. A level's pixel of a texture covers the full size's pixels
	 * from its own corner, which is never left of or above the texture's corner by a whole square, to no farther than the
	 * texture's far edge.
	 */
	public long[] placedSquares(int shift) {
		int across = (width + (1 << shift) - 1) >> shift, down = (height + (1 << shift) - 1) >> shift;
		long[] squares = new long[(int) (((long) across * down + 63) / 64)];
		for (Placed texture : placed) {
			if (texture.width <= 0 || texture.height <= 0)
				continue;
			for (int row = texture.y >> shift; row <= Math.min(down - 1, (texture.y + texture.height - 1) >> shift); row++)
				for (int column = texture.x >> shift; column <= Math.min(across - 1, (texture.x + texture.width - 1) >> shift); column++) {
					int square = row * across + column;
					squares[square >> 6] |= 1L << (square & 63);
				}
		}
		return squares;
	}
}
