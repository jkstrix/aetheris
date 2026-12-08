package com.comedymonkey.aetheris.material;

import java.util.Arrays;
import java.util.Comparator;

/**
 * The glowing parts of textures, as pixels to draw again over what wears them (an item in the hand or on the ground, a
 * piece of armour) so that they glow in any light: the texture's own pixel where its specular map says it gives off
 * light (LabPBR: an alpha under 255 is the strength), by that strength, and clear everywhere else.
 * <p>
 * The textures of items are parts of the game's block atlas, most of which does not glow; so the glowing ones are laid
 * out together on a sheet of their own, each given a place by {@link #pack}, and what is drawn again is drawn from the
 * sheet.
 * <p>
 * Pixels are four bytes packed red lowest, as {@link AtlasImage}'s are; a texture's rows follow one another.
 */
public final class GlowSheet {
	/** The clear pixels kept between one texture and the next, and round the sheet's edge. */
	static final int BETWEEN = 1;
	/** A pixel with less alpha than this is not there, and does not glow. */
	private static final int LEAST_ALPHA = 26;

	private GlowSheet() {}

	/** Where a texture lies on the sheet, in pixels. */
	public record Place(int x, int y, int width, int height) {}

	/**
	 * A sheet's layout.
	 *
	 * @param places where each texture lies, in the order they were given; null for one that did not fit
	 */
	public record Layout(int width, int height, Place[] places) {}

	/**
	 * A pixel of the glow: the texture's pixel times the strength its specular map gives it, opaque; or clear, where it
	 * does not glow or is not there.
	 */
	public static int texel(int colour, int specular) {
		// (the strongest a specular map can say is 254 of 255: the pixel's colour whole)
		float strength = Math.min(1, TextureGlow.strength(specular) * (255f / 254f));
		if (strength <= 0 || colour >>> 24 < LEAST_ALPHA)
			return 0;
		int red = Math.round((colour & 255) * strength), green = Math.round((colour >>> 8 & 255) * strength), blue = Math.round((colour >>> 16 & 255) * strength);
		return (red | green | blue) == 0 ? 0 : PbrAtlases.pixel(red, green, blue, 255);
	}

	/** A texture's glow, pixel by pixel ({@link #texel}); or null for a texture nothing of which glows. */
	public static int[] glow(int[] colour, int[] specular) {
		int[] glow = new int[colour.length];
		boolean any = false;
		for (int i = 0; i < colour.length; i++)
			any |= (glow[i] = texel(colour[i], specular[i])) != 0;
		return any ? glow : null;
	}

	/**
	 * Lays textures of these sizes out on a sheet no wider or taller than {@code most}: in rows, the tallest first, with
	 * {@link #BETWEEN} clear pixels between them. The sheet is as wide as a power of two that holds them near square. A
	 * texture that does not fit is left out (its place is null).
	 */
	public static Layout pack(int[] widths, int[] heights, int most) {
		int count = widths.length;
		long area = 0;
		int widest = 1;
		for (int i = 0; i < count; i++) {
			area += (long) (widths[i] + BETWEEN) * (heights[i] + BETWEEN);
			widest = Math.max(widest, widths[i] + 2 * BETWEEN);
		}
		int width = 16;
		while (width < most && (width < widest || (long) width * width < area * 5 / 4))
			width *= 2;
		width = Math.min(width, most);
		Integer[] order = new Integer[count];
		for (int i = 0; i < count; i++)
			order[i] = i;
		Arrays.sort(order, Comparator.comparingInt((Integer i) -> -heights[i]).thenComparingInt(i -> i));
		Place[] places = new Place[count];
		int x = BETWEEN, y = BETWEEN, row = 0, height = 0;
		for (int i : order) {
			if (widths[i] <= 0 || heights[i] <= 0 || widths[i] + 2 * BETWEEN > width)
				continue;
			if (x + widths[i] + BETWEEN > width) {
				x = BETWEEN;
				y += row + BETWEEN;
				row = 0;
			}
			if (y + heights[i] + BETWEEN > most)
				continue;
			places[i] = new Place(x, y, widths[i], heights[i]);
			x += widths[i] + BETWEEN;
			row = Math.max(row, heights[i]);
			height = Math.max(height, y + heights[i] + BETWEEN);
		}
		return new Layout(width, Math.max(height, 1), places);
	}
}
