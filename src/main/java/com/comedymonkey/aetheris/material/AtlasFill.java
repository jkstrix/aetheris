package com.comedymonkey.aetheris.material;

/**
 * Where the normal and specular atlases hold nothing but their fill at every level: a texture with no map of its own
 * reads {@link PbrAtlases#DEFAULT_NORMAL} and {@link PbrAtlases#NO_SPECULAR} wherever it is read. A quad whose texture
 * lies wholly in such a part is marked in its record (mesh.QuadWriter), and the shaders put in the fill for it without
 * reading that atlas (terrain/gbuffer.frag, terrain/forward.frag, trace/seethrough.frag): the same numbers, without the
 * reading.
 * <p>
 * The test is of the part of the atlas the shaders can read for the quad: its record's bounds, held half a texel inside
 * as lib/within_texture.glsl holds every reading, and at every level the atlas has, read texel by texel (the atlas
 * sampler is nearest within a level, clamped at the edge). It asks nothing of which texture the game says the quad
 * wears. The mark carries the build of the atlases it was taken against ({@link PbrAtlases#version}), and the shaders
 * take it only while that is the build bound (lib/terrain_vertex.glsl): a mesh made before a rebuild, which may show a
 * texture that has since been given a map, reads both atlases as it always did until it is meshed again.
 */
public final class AtlasFill {
	/** The bits of a quad's record's second word (mesh.TerrainVertex) that mark its texture as the normal atlas's fill, and as the specular atlas's. */
	public static final int NORMAL = 1 << 8, SPECULAR = 1 << 9;
	/** Where in the same word the build the marks were taken against is kept, and in how many bits. */
	public static final int VERSION_SHIFT = 10, VERSION_BITS = 22;
	/** How far past the edge of the texels the bounds reach a reading may fall, in texels: for the GPU's rounding. */
	private static final double SLACK = 1.0 / 64;

	/** For the atlases there are before the game has any: one pixel of each fill. */
	public static final AtlasFill NONE = new AtlasFill(0, 1, 1, 0, new long[1], new long[1]);

	private final long version;
	private final int width, height, shift;
	private final long[] normal, specular;

	private AtlasFill(long version, int width, int height, int shift, long[] normal, long[] specular) {
		this.version = version;
		this.width = width;
		this.height = height;
		this.shift = shift;
		this.normal = normal;
		this.specular = specular;
	}

	/**
	 * For the two atlases as built, each map placed and the smaller levels made, from the same layout ({@code version}:
	 * theirs). Squares as wide as the smallest level's texel are tested, so that a square holds the fill at every level
	 * (AtlasImage.placedSquares). Atlases whose sides are not powers of two, where a level's texel is not the full size's
	 * square, mark nothing.
	 */
	public static AtlasFill of(long version, AtlasImage normal, AtlasImage specular) {
		int width = normal.width(), height = normal.height(), shift = Math.max(normal.levelCount(), specular.levelCount()) - 1;
		if (Integer.bitCount(width) != 1 || Integer.bitCount(height) != 1 || specular.width() != width || specular.height() != height)
			return new AtlasFill(version, width, height, -1, null, null);
		return new AtlasFill(version, width, height, shift, normal.placedSquares(shift), specular.placedSquares(shift));
	}

	/** The build of the atlases this was taken against. */
	public long version() {
		return version;
	}

	/**
	 * What a quad's record carries in its second word for a quad whose texture is bounded by these atlas coordinates, as
	 * stored (0 to 65535: TerrainVertex.putRecord): {@link #NORMAL} where every texel the shaders can read for it holds the
	 * normal atlas's fill, {@link #SPECULAR} the same for the specular atlas, and with either the build; 0 for neither.
	 */
	public int bits(int uLeast, int vLeast, int uMost, int vMost) {
		if (shift < 0)
			return 0;
		int[] across = texels(uLeast, uMost, width), down = texels(vLeast, vMost, height);
		boolean normalFill = true, specularFill = true;
		int squaresAcross = (width + (1 << shift) - 1) >> shift;
		for (int row = down[0] >> shift; row <= down[1] >> shift; row++)
			for (int column = across[0] >> shift; column <= across[1] >> shift; column++) {
				int square = row * squaresAcross + column;
				normalFill &= (normal[square >> 6] >>> (square & 63) & 1) == 0;
				specularFill &= (specular[square >> 6] >>> (square & 63) & 1) == 0;
			}
		if (!normalFill && !specularFill)
			return 0;
		return (normalFill ? NORMAL : 0) | (specularFill ? SPECULAR : 0) | (int) (version & ((1L << VERSION_BITS) - 1)) << VERSION_SHIFT;
	}

	/**
	 * The first and last texel along one side of the full size that a reading between two stored coordinates can fall
	 * in: lib/within_texture.glsl holds it at least half a texel inside them (or at their middle, nearer than that), and
	 * the clamp at the atlas's edge keeps it within the atlas.
	 */
	private static int[] texels(int least, int most, int size) {
		double low = least / 65535.0 * size, high = most / 65535.0 * size;
		double inset = Math.max(0, Math.min(0.5, (high - low) * 0.5));
		double first = Math.min(low + inset, high - inset) - SLACK, last = Math.max(low + inset, high - inset) + SLACK;
		return new int[] {Math.max(0, Math.min(size - 1, (int) Math.floor(first))), Math.max(0, Math.min(size - 1, (int) Math.floor(last)))};
	}
}
