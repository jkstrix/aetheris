package com.comedymonkey.aetheris.material;

/**
 * What a texture's glowing parts give: light to the rest of the texture, and light to what is near the block that wears it
 * (the setting Glowing Textures Give Light). The glowing parts are those the texture's specular map says give off light
 * (LabPBR: an alpha under 255 is the strength), and what they give off is what the lighting draws them with: their own
 * colour, by that strength, three times over (lib/lighting.glsl).
 * <p>
 * Two things are worked out, each once for a texture when the atlases are built and never per frame:
 * <ul>
 * <li>{@link #lent}: for every pixel of the texture, the light the glowing pixels near it throw on it, by the texture's own
 * relief: its height map says how far below the face each pixel lies, and its normal map which way each pixel leans. A
 * vein of lava painted low into a rock lights the walls of its crack, most where they lean towards it, and the rock's lip
 * a little.</li>
 * <li>{@link #light}: how much light the texture gives off as a whole, and of what colour: what a block wearing it casts
 * on what is near.</li>
 * </ul>
 * Pixels are four bytes packed red lowest, as {@link AtlasImage}'s are; a texture's rows follow one another.
 */
public final class TextureGlow {
	/** How far below its face a texture's relief can reach, in blocks (LabPBR: terrain/gbuffer.frag has the same). */
	static final float RELIEF_DEPTH = 0.25f;
	/** How many times its own colour a pixel of full strength gives off (lib/lighting.glsl has the same). */
	static final float GIVEN_OFF = 3;
	/**
	 * How far a surface turned side-on to a light still takes of it, and gives of it (0 for none, as a true surface does).
	 * A texture with no relief at all is flat: every pixel side-on to every other, and nothing would be lent. With this
	 * the glow still spills a little onto the pixels beside it.
	 */
	static final float WRAP = 0.25f;
	/** The farthest a glowing pixel lends its light, in pixels, whatever the texture's size. */
	static final int MOST_REACH = 16;
	/** A cutout pixel with less alpha than this is not there: it gives nothing and is lent nothing. */
	private static final int LEAST_ALPHA = 26;

	private static final float[] LINEAR = new float[256];
	static {
		for (int i = 0; i < 256; i++)
			LINEAR[i] = (float) Math.pow(i / 255.0, 2.2);
	}

	private TextureGlow() {}

	/** The strength a specular map's pixel gives off light at, 0 to 1: its alpha, where 255 means none. */
	public static float strength(int specular) {
		int alpha = specular >>> 24;
		return alpha == 255 ? 0 : alpha / 255f;
	}

	/**
	 * The light a texture gives off as a whole.
	 *
	 * @param power how much: the brightest part of the texture's mean colour given off, 0 to 1 (1 for a texture white and
	 *              at full strength all over)
	 * @param red   its colour, linear, the brightest of the three being 1
	 */
	public record Light(float power, float red, float green, float blue) {}

	/**
	 * The light a texture gives off as a whole, or null for one that gives off none.
	 *
	 * @param colour   the texture's pixels
	 * @param specular its specular map's, the same size
	 */
	public static Light light(int width, int height, int[] colour, int[] specular) {
		double red = 0, green = 0, blue = 0;
		for (int i = 0; i < width * height; i++) {
			float strength = strength(specular[i]);
			if (strength <= 0 || colour[i] >>> 24 < LEAST_ALPHA)
				continue;
			red += strength * LINEAR[colour[i] & 255];
			green += strength * LINEAR[colour[i] >>> 8 & 255];
			blue += strength * LINEAR[colour[i] >>> 16 & 255];
		}
		double most = Math.max(red, Math.max(green, blue));
		if (!(most > 0))
			return null;
		return new Light((float) (most / (width * height)), (float) (red / most), (float) (green / most), (float) (blue / most));
	}

	/**
	 * How far a glowing pixel lends its light in a texture this wide, in pixels: a quarter of the texture, at least two
	 * pixels and at most {@link #MOST_REACH}.
	 */
	static int reach(int width) {
		return Math.max(2, Math.min(MOST_REACH, width / 4));
	}

	/**
	 * The light a texture's glowing pixels lend each of its pixels, as pixels to draw into an atlas image; or null for a
	 * texture nothing of which glows, or whose glow lends nothing that would show.
	 * <p>
	 * Each pixel is taken as a small patch of surface, as deep below the face as the height map says and leaning as the
	 * normal map says (across and down the texture, as terrain/gbuffer.frag reads it); a glowing one faces out of the
	 * face. What one lends another is what a small patch of light gives a small patch of surface: by how squarely each is
	 * turned to the other, over the square of the distance between them. Nothing stands in the way within a texture. A
	 * pixel that glows itself is lent less by as much as it glows (it is drawn with its own light already), and the light
	 * does not go round from one edge of the texture to the other.
	 * <p>
	 * A pixel's red, green and blue are the square root of a third of the light lent, as light to be scattered by the
	 * pixel's own colour, linear (the gbuffer squares it again); alpha is 255.
	 *
	 * @param colour   the texture's pixels
	 * @param normal   its normal map's, the same size (the default all over for a texture with none)
	 * @param specular its specular map's
	 */
	public static int[] lent(int width, int height, int[] colour, int[] normal, int[] specular) {
		int count = width * height, glowing = 0;
		for (int i = 0; i < count; i++)
			if (strength(specular[i]) > 0 && colour[i] >>> 24 >= LEAST_ALPHA)
				glowing++;
		if (glowing == 0)
			return null;
		int reach = reach(width);
		// (a large texture glowing all over: held to about fifty million sums, by reaching less far)
		while (reach > 2 && (long) glowing * (2 * reach + 1) * (2 * reach + 1) > 50_000_000L)
			reach--;
		float pixel = 1f / width, window = (reach + 1) * (reach + 1);
		float[] depth = new float[count], leanX = new float[count], leanY = new float[count], leanOut = new float[count];
		for (int i = 0; i < count; i++) {
			depth[i] = (1 - (normal[i] >>> 24) / 255f) * RELIEF_DEPTH;
			float x = Math.max(-1, Math.min(1, ((normal[i] & 255) - 128) / 127f)), y = Math.max(-1, Math.min(1, ((normal[i] >>> 8 & 255) - 128) / 127f));
			float length = x * x + y * y;
			if (length > 1) {
				float scale = (float) (1 / Math.sqrt(length));
				x *= scale;
				y *= scale;
				length = 1;
			}
			leanX[i] = x;
			leanY[i] = y;
			leanOut[i] = (float) Math.sqrt(1 - length);
		}
		float[] sum = new float[count * 3];
		for (int fromY = 0; fromY < height; fromY++)
			for (int fromX = 0; fromX < width; fromX++) {
				int from = fromY * width + fromX;
				float strength = strength(specular[from]);
				if (strength <= 0 || colour[from] >>> 24 < LEAST_ALPHA)
					continue;
				float red = strength * LINEAR[colour[from] & 255] * GIVEN_OFF, green = strength * LINEAR[colour[from] >>> 8 & 255] * GIVEN_OFF,
					blue = strength * LINEAR[colour[from] >>> 16 & 255] * GIVEN_OFF;
				if (red + green + blue <= 0)
					continue;
				for (int dy = -reach; dy <= reach; dy++) {
					int toY = fromY + dy;
					if (toY < 0 || toY >= height)
						continue;
					for (int dx = -reach; dx <= reach; dx++) {
						int toX = fromX + dx, away = dx * dx + dy * dy;
						if (toX < 0 || toX >= width || away == 0 || away > reach * reach)
							continue;
						int to = toY * width + toX;
						// from the pixel lit to the glowing one: across, down, and out of the face
						float x = -dx * pixel, y = -dy * pixel, out = depth[to] - depth[from];
						float squared = x * x + y * y + out * out, distance = (float) Math.sqrt(squared);
						float takes = (leanX[to] * x + leanY[to] * y + leanOut[to] * out) / distance, gives = -out / distance;
						takes = Math.max(0, (takes + WRAP) / (1 + WRAP));
						gives = Math.max(0, (gives + WRAP) / (1 + WRAP));
						// (fading to nothing at the reach's end, so the reach has no edge)
						float share = takes * gives * pixel * pixel / ((float) Math.PI * squared) * (1 - away / window);
						sum[to * 3] += red * share;
						sum[to * 3 + 1] += green * share;
						sum[to * 3 + 2] += blue * share;
					}
				}
			}
		int[] pixels = new int[count];
		boolean any = false;
		for (int i = 0; i < count; i++) {
			float keeps = colour[i] >>> 24 < LEAST_ALPHA ? 0 : 1 - strength(specular[i]);
			int red = stored(sum[i * 3] * keeps), green = stored(sum[i * 3 + 1] * keeps), blue = stored(sum[i * 3 + 2] * keeps);
			any |= (red | green | blue) != 0;
			pixels[i] = PbrAtlases.pixel(red, green, blue, 255);
		}
		return any ? pixels : null;
	}

	/** Light lent, as the byte kept for it: the square root of a third of it, of 255. */
	static int stored(float light) {
		return (int) Math.max(0, Math.min(255, Math.round(Math.sqrt(light / GIVEN_OFF) * 255)));
	}

	/** The light a byte kept by {@link #stored} stands for. */
	static float lentBy(int stored) {
		float share = stored / 255f;
		return share * share * GIVEN_OFF;
	}
}
