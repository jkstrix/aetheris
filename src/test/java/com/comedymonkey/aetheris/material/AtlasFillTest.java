package com.comedymonkey.aetheris.material;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Random;

import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.mesh.QuadWriter;
import com.comedymonkey.aetheris.mesh.TerrainVertex;

/**
 * Where the normal and specular atlases hold only their fill (AtlasFill): a quad marked as showing only an atlas's fill
 * reads nothing else from it, at any level, wherever within its bounds a reading falls; the mark names the build; and the
 * shaders put in the very numbers the fill is.
 */
class AtlasFillTest {
	private static int store(double texels, int size) {
		return TerrainVertex.packUnit((float) (texels / size)) & 0xFFFF;
	}

	/** Two maps placed side by side in a 64 by 64 atlas of three levels, with the fill all round them. */
	private static AtlasFill sample(long version) {
		AtlasImage normal = new AtlasImage(64, 64, 3, PbrAtlases.DEFAULT_NORMAL), specular = new AtlasImage(64, 64, 3, PbrAtlases.DEFAULT_SPECULAR);
		normal.place(16, 0, 16, 16, (x, y) -> PbrAtlases.pixel(200, 60, 255, 255), 16, 16);
		specular.place(32, 0, 16, 16, (x, y) -> PbrAtlases.pixel(240, 230, 0, 255), 16, 16);
		normal.buildLevels();
		specular.glowAsStrength();
		specular.buildLevels();
		return AtlasFill.of(version, normal, specular);
	}

	@Test
	void aTextureWithNoMapIsMarkedForBothAndOneWithAMapIsNot() {
		AtlasFill fill = sample(5);
		int build = 5 << AtlasFill.VERSION_SHIFT;
		assertEquals(AtlasFill.NORMAL | AtlasFill.SPECULAR | build, fill.bits(store(0, 64), store(0, 64), store(16, 64), store(16, 64)), "no map at all");
		assertEquals(AtlasFill.SPECULAR | build, fill.bits(store(16, 64), store(0, 64), store(32, 64), store(16, 64)), "a normal map");
		assertEquals(AtlasFill.NORMAL | build, fill.bits(store(32, 64), store(0, 64), store(48, 64), store(16, 64)), "a specular map");
		assertEquals(AtlasFill.NORMAL | AtlasFill.SPECULAR | build, fill.bits(store(48, 64), store(0, 64), store(64, 64), store(16, 64)), "to the atlas's edge");
		assertEquals(AtlasFill.NORMAL | AtlasFill.SPECULAR | build, fill.bits(store(12, 64), store(4, 64), store(16, 64), store(8, 64)),
			"a part of a texture beside a map, up to its edge");
		assertEquals(AtlasFill.SPECULAR | build, fill.bits(store(15, 64), store(0, 64), store(17, 64), store(16, 64)), "across into the map");
	}

	@Test
	void theMarkNamesTheBuildInItsOwnBits() {
		long version = (3L << AtlasFill.VERSION_BITS) + 77;
		int bits = sample(version).bits(0, 0, store(16, 64), store(16, 64));
		assertEquals(77, bits >>> AtlasFill.VERSION_SHIFT, "the build, in the bits it has");
		assertEquals(AtlasFill.NORMAL | AtlasFill.SPECULAR, bits & 0x3FF, "and the two marks below it, the tangent's byte left alone");
	}

	@Test
	void atlasesBeforeAnyAreAllFillAndAnUnevenOneMarksNothing() {
		assertEquals(AtlasFill.NORMAL | AtlasFill.SPECULAR, AtlasFill.NONE.bits(0, 0, 65535, 65535));
		AtlasImage uneven = new AtlasImage(48, 64, 2, PbrAtlases.DEFAULT_NORMAL);
		assertEquals(0, AtlasFill.of(9, uneven, new AtlasImage(48, 64, 2, PbrAtlases.DEFAULT_SPECULAR)).bits(0, 0, store(16, 48), store(16, 64)));
	}

	/**
	 * Textures laid out as the game's stitcher lays them (each at a multiple of the smallest level's texel), some with maps:
	 * for quads anywhere, of any size, a mark is given only where every texel a reading can fall in, at every level, holds
	 * the fill. The readings are those lib/within_texture.glsl allows, held half a texel inside the bounds, and the atlas is
	 * read texel by texel at a level, clamped at its edge.
	 */
	@Test
	void aMarkedQuadReadsOnlyTheFillAtEveryLevel() {
		Random random = new Random(7);
		int size = 128, levels = 4;
		for (int trial = 0; trial < 40; trial++) {
			AtlasImage normal = new AtlasImage(size, size, levels, PbrAtlases.DEFAULT_NORMAL), specular = new AtlasImage(size, size, levels, PbrAtlases.DEFAULT_SPECULAR);
			for (int y = 0; y < size; y += 16)
				for (int x = 0; x < size; x += 16) {
					// a texture of 16 by 16, or of 8 by 8 in one corner of its place
					int width = random.nextInt(4) == 0 ? 8 : 16, height = width;
					int colour = random.nextInt(250);
					if (random.nextInt(3) == 0)
						normal.place(x, y, width, height, (a, b) -> PbrAtlases.pixel(colour, colour, 255, 200), width, height);
					if (random.nextInt(3) == 0)
						specular.place(x, y, width, height, (a, b) -> PbrAtlases.pixel(colour, 230, 0, 100), width, height);
				}
			normal.buildLevels();
			specular.glowAsStrength();
			specular.buildLevels();
			AtlasFill fill = AtlasFill.of(trial, normal, specular);
			int fillNormal = PbrAtlases.DEFAULT_NORMAL, fillSpecular = PbrAtlases.NO_SPECULAR;
			for (int quad = 0; quad < 400; quad++) {
				double x0 = random.nextInt(size * 4) / 4.0, y0 = random.nextInt(size * 4) / 4.0;
				double x1 = Math.min(size, x0 + random.nextInt(24) / 4.0 * (random.nextBoolean() ? 1 : 4)), y1 = Math.min(size, y0 + random.nextInt(24) / 4.0);
				int u0 = store(x0, size), v0 = store(y0, size), u1 = store(x1, size), v1 = store(y1, size);
				int bits = fill.bits(u0, v0, u1, v1);
				for (int level = 0; level < levels; level++) {
					int[] across = read(u0, u1, size, level), down = read(v0, v1, size, level);
					for (int row = down[0]; row <= down[1]; row++)
						for (int column = across[0]; column <= across[1]; column++) {
							int at = (row * (size >> level) + column) * 4;
							if ((bits & AtlasFill.NORMAL) != 0)
								assertEquals(fillNormal, normal.level(level).getInt(at), "normal, level " + level);
							if ((bits & AtlasFill.SPECULAR) != 0)
								assertEquals(fillSpecular, specular.level(level).getInt(at), "specular, level " + level);
						}
				}
			}
		}
	}

	/** The first and last texel of a level a reading between two stored coordinates can fall in, as the shaders read. */
	private static int[] read(int least, int most, int size, int level) {
		float low = least / 65535.0f, high = most / 65535.0f;
		float inset = Math.min(0.5f / size, (high - low) * 0.5f);
		float from = low + inset, to = high - inset;
		int levelSize = size >> level, first = Integer.MAX_VALUE, last = Integer.MIN_VALUE;
		for (int step = 0; step <= 64; step++) {
			float u = from + (to - from) * step / 64;
			int texel = Math.max(0, Math.min(levelSize - 1, (int) Math.floor(u * levelSize)));
			first = Math.min(first, texel);
			last = Math.max(last, texel);
		}
		return new int[] {first, last};
	}

	/** The quads of everything but water are marked as they are written; water's record keeps living water's bits alone. */
	@Test
	void theWriterMarksAllButWater() {
		QuadWriter writer = new QuadWriter(4);
		writer.marks(sample(3)::bits);
		float[][] floor = {{0, 1, 0}, {0, 1, 1}, {1, 1, 1}, {1, 1, 0}};
		for (int flags : new int[] {0, TerrainVertex.FLAG_FLUID})
			for (int corner = 0; corner < 4; corner++)
				writer.vertex(floor[corner][0], floor[corner][1], floor[corner][2], 0, floor[corner][0] / 4, floor[corner][2] / 4, 255, 255, 255, 255, 240, 240,
					1, flags, 0, 1, 0);
		writer.nextQuadBits(0x5A);
		for (int corner = 0; corner < 4; corner++)
			writer.vertex(floor[corner][0], floor[corner][1], floor[corner][2], 0, floor[corner][0] / 4, floor[corner][2] / 4, 255, 255, 255, 255, 240, 240,
				1, TerrainVertex.FLAG_FLUID, 0, 1, 0);
		ByteBuffer mesh = writer.take();
		assertEquals(AtlasFill.NORMAL | AtlasFill.SPECULAR | 3 << AtlasFill.VERSION_SHIFT, mesh.getInt(TerrainVertex.recordAt(3, 0) + 4) & ~0xFF,
			"a block's quad over the fill");
		assertEquals(0, mesh.getInt(TerrainVertex.recordAt(3, 1) + 4) & ~0xFF, "water is not marked");
		assertEquals(0x5A << 8, mesh.getInt(TerrainVertex.recordAt(3, 2) + 4) & ~0xFF, "and water's own bits are as given");
	}

	/** The numbers the shaders put in for the fill are the fill's, as the atlases hold it at every level. */
	@Test
	void theShadersPutInTheFillsOwnNumbers() throws IOException {
		Path shaders = Path.of(System.getProperty("aetheris.mainSources")).resolveSibling("resources").resolve("assets/aetheris/shaders");
		String normal = "vec4(" + channel(PbrAtlases.DEFAULT_NORMAL, 0) + ", " + channel(PbrAtlases.DEFAULT_NORMAL, 8) + ", "
			+ channel(PbrAtlases.DEFAULT_NORMAL, 16) + ", " + channel(PbrAtlases.DEFAULT_NORMAL, 24) + ")";
		String specular = "vec4(" + channel(PbrAtlases.NO_SPECULAR, 0) + ", " + channel(PbrAtlases.NO_SPECULAR, 8) + ", "
			+ channel(PbrAtlases.NO_SPECULAR, 16) + ", " + channel(PbrAtlases.NO_SPECULAR, 24) + ")";
		for (String file : new String[] {"terrain/gbuffer.frag", "terrain/forward.frag", "trace/seethrough.frag"}) {
			String text = Files.readString(shaders.resolve(file));
			assertTrue(text.contains(normal), file + " puts in " + normal);
			if (!file.startsWith("trace"))
				assertTrue(text.contains(specular), file + " puts in " + specular);
		}
	}

	/** One byte of a pixel as the shaders write it: over 255, or 0.0 and 1.0 as themselves. */
	private static String channel(int pixel, int shift) {
		int value = pixel >>> shift & 0xFF;
		return value == 0 ? "0.0" : value == 255 ? "1.0" : value + ".0 / 255.0";
	}
}
