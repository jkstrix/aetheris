package com.comedymonkey.aetheris.material;

/**
 * The two images that carry the block atlas's physically based properties, in the LabPBR 1.3 layout that resource packs
 * use (docs/architecture/04-material-system.md, section 5):
 * <ul>
 * <li><b>normal</b>: red and green are the surface normal across and down the texture, centred on 128; blue is ambient
 * occlusion (255 for none); alpha is height (255 for the surface).</li>
 * <li><b>specular</b>: red is smoothness; green is how reflective the surface is head-on, with 230 and above naming a
 * metal; blue is porosity up to 64 and subsurface scattering above; alpha is light given off, with 255 meaning none while
 * the maps are placed, and 0 meaning none in the image as it is handed over and drawn from
 * ({@link AtlasImage#glowAsStrength}: the strength alone, so that the smaller levels' averages are right).</li>
 * </ul>
 *
 * @param version   goes up each time the game rebuilds its atlas, so the engine knows to take the images again
 * @param normals   how many of the atlas's textures have a normal map
 * @param speculars how many have a specular map
 * @param lent      the light each texture's glowing parts lend the rest of it ({@link TextureGlow#lent}), in the same
 *                  layout; one black pixel while the setting Glowing Textures Give Light is off, or nothing glows
 */
public record PbrAtlases(AtlasImage normal, AtlasImage specular, long version, int textures, int normals, int speculars, AtlasImage lent) {
	/** Lent no light: one pixel of none. */
	public static final int NOTHING_LENT = pixel(0, 0, 0, 255);

	/** With no light lent. */
	public PbrAtlases(AtlasImage normal, AtlasImage specular, long version, int textures, int normals, int speculars) {
		this(normal, specular, version, textures, normals, speculars, new AtlasImage(1, 1, 1, pixel(0, 0, 0, 255)));
	}

	/** Whether any texture's glow lends light to the rest of it. */
	public boolean anyLent() {
		return lent.placedCount() > 0;
	}

	/** Flat, unoccluded, at the surface. */
	public static final int DEFAULT_NORMAL = pixel(128, 128, 255, 255);
	/** Fully rough, 4% reflective (as most non-metals are), not porous, giving off no light: as a map has it (LabPBR). */
	public static final int DEFAULT_SPECULAR = pixel(0, 10, 0, 255);
	/** The same as the image drawn from has it, where the alpha is the strength of the light given off. */
	public static final int NO_SPECULAR = pixel(0, 10, 0, 0);

	/** Four bytes as one pixel, red lowest. */
	public static int pixel(int red, int green, int blue, int alpha) {
		return red | green << 8 | blue << 16 | alpha << 24;
	}

	/**
	 * Whether any texture's specular map gives off light anywhere (an alpha under 255). Without one, nothing the G-buffer
	 * is given from the specular atlas glows at all.
	 */
	public boolean anyGlow() {
		return specular.leastAlphaPlaced() < 255;
	}

	/** Images for when the game has no atlas yet: one pixel each of "nothing special". */
	public static PbrAtlases none() {
		return new PbrAtlases(new AtlasImage(1, 1, 1, DEFAULT_NORMAL), new AtlasImage(1, 1, 1, NO_SPECULAR), 0, 0, 0, 0);
	}
}
