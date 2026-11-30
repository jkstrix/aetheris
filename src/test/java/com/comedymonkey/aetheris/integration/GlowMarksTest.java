package com.comedymonkey.aetheris.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.util.shaderc.Shaderc.*;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;

import com.comedymonkey.aetheris.shader.GlslPreprocessor;
import com.comedymonkey.aetheris.testing.TestNatives;

/**
 * What glows on a creature, by day as by night (open item RT13): which render types are marked as they are drawn
 * (GlowMarks), the mark they leave and how the relighting reads it (foreign/light.frag), and the engine's own glow layers
 * (GlowLayer: the drowned's, the glow squid's), their textures and the colour they are drawn with.
 */
class GlowMarksTest {
	private static final Path SHADERS = Path.of(System.getProperty("aetheris.mainSources")).resolveSibling("resources").resolve("assets/aetheris/shaders");
	private static final GlslPreprocessor.SourceLoader FILES = path -> {
		Path file = SHADERS.resolve(path);
		try {
			return Files.isRegularFile(file) ? Optional.of(Files.readString(file)) : Optional.empty();
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	};

	/** A pixel as NativeImage has it: alpha, blue, green, red from the top byte down. */
	private static int pixel(int red, int green, int blue, int alpha) {
		return alpha << 24 | blue << 16 | green << 8 | red;
	}

	@Test
	void onlyTheGamesGlowingKindsAreMarkedAndOnlyWithTheBlendingTheGameGivesThem() {
		assertEquals(GlowMarks.Blend.ADDED, GlowMarks.blend("eyes", "additive_transparency"), "a spider's, an enderman's, a phantom's eyes; the engine's glow layers");
		assertEquals(GlowMarks.Blend.OVER, GlowMarks.blend("entity_translucent_emissive", "translucent_transparency"), "a breeze's eyes, a warden's glowing parts");
		assertEquals(GlowMarks.Blend.NONE, GlowMarks.blend("eyes", "translucent_transparency"), "a mod's own eyes blending otherwise");
		assertEquals(GlowMarks.Blend.NONE, GlowMarks.blend("eyes", null), "how it blends not known");
		for (String other : new String[] {"entity_translucent", "entity_cutout_no_cull", "energy_swirl", "lightning", "beacon_beam", "text"})
			assertEquals(GlowMarks.Blend.NONE, GlowMarks.blend(other, "additive_transparency"), other);
	}

	/** The relighting's two marks, as foreign/light.frag reads them, against what blending leaves. */
	@Test
	void theMarkIsReadWhereverBlendingLeavesItAndApartFromFullBrightness() throws IOException {
		String light = Files.readString(SHADERS.resolve("foreign/light.frag"));
		Matcher eyes = Pattern.compile("marked \\* 255\\.0 > ([0-9.]+) && marked \\* 255\\.0 <= ([0-9.]+)\\)").matcher(light);
		assertTrue(eyes.find(), "light.frag's reading of the glow mark was not found");
		double eyesLow = Double.parseDouble(eyes.group(1)), eyesHigh = Double.parseDouble(eyes.group(2));
		Matcher bright = Pattern.compile("marked \\* 255\\.0 > ([0-9.]+) && marked \\* 255\\.0 < ([0-9.]+) \\?").matcher(light);
		assertTrue(bright.find(), "light.frag's reading of the full-brightness mark was not found");
		double brightLow = Double.parseDouble(bright.group(1)), brightHigh = Double.parseDouble(bright.group(2));
		assertTrue(eyesLow < GlowMarks.MARK && GlowMarks.MARK <= eyesHigh, "the mark is read as the glow mark");
		assertEquals(brightLow, eyesHigh, 0, "the two ranges meet, with nothing between");
		assertTrue(AetherisClient.FULL_BRIGHT_MARK > brightLow && AetherisClient.FULL_BRIGHT_MARK < brightHigh, "the game's full brightness is not taken for eyes");
		assertTrue(251 > brightLow && 251 < brightHigh, "nor Flywheel's");
		// Blending leaves the texel's alpha times the mark, and the frame's own alpha times what is clear of it: over a
		// creature drawn in any light (255) or at full brightness (239), a texel more than a fifth there is read as glowing,
		// by one mark or the other, and one all but clear leaves the creature as it was.
		for (int under : new int[] {255, AetherisClient.FULL_BRIGHT_MARK})
			for (int texel = 0; texel <= 255; texel++) {
				double there = texel / 255.0, left = Math.round(there * GlowMarks.MARK + (1 - there) * under);
				boolean read = left > eyesLow && left <= eyesHigh || left > brightLow && left < brightHigh;
				if (there >= 0.2)
					assertTrue(read, "a texel " + texel + " of 255 there, over " + under + ": left " + left);
				if (under == 255 && texel == 0)
					assertFalse(read, "nothing there: not marked");
			}
	}

	@Test
	void theRelightingCompilesWithTheMarkReadAndWithItsCopyingFallBack() {
		org.junit.jupiter.api.Assumptions.assumeTrue(System.getProperty("os.name").toLowerCase(java.util.Locale.ROOT).contains("windows"), "shaderc is here for Windows only");
		TestNatives.ready();
		compiles("foreign/light.frag", Map.of());
		compiles("foreign/light.frag", Map.of("FOREIGN_COPY", ""));
	}

	@Test
	void aGlowLayerAddsOnlyWhatTheLightFallsShortOfAndMarksAsStronglyAsItGlows() {
		// by night, in the dark: nearly all of the glow's colour added, fully marked
		int night = GlowLayer.colour(0.1f, 1);
		assertEquals(255, night >>> 24);
		assertEquals(Math.round(0.9f * 255), night & 255);
		assertEquals(night & 255, night >> 8 & 255, "grey: the texels' own colour");
		assertEquals(night & 255, night >> 16 & 255);
		// by day: nothing added (the texel is drawn in its full colour already), but marked
		int day = GlowLayer.colour(1, 1);
		assertEquals(255, day >>> 24);
		assertEquals(0, day & 0xFFFFFF, "nothing added by day: the colour is not doubled");
		// a glow squid brightening after being hurt: half its glow, half marked
		int half = GlowLayer.colour(0.2f, 0.5f);
		assertEquals(128, half >>> 24);
		assertEquals(Math.round(0.4f * 255), half & 255);
		// (out of range is kept to it)
		assertEquals(0, GlowLayer.colour(1.5f, 2) & 0xFFFFFF);
		assertEquals(255, GlowLayer.colour(1.5f, 2) >>> 24);
		assertEquals(0, GlowLayer.colour(0, -1));
	}

	@Test
	void aGlowTextureIsTheCreaturesGlowingTexelsOpaqueAndClearElsewhere() {
		int eye = pixel(0x8F, 0xF1, 0xD7, 0xC0), skin = pixel(0x31, 0x70, 0x88, 255);
		assertEquals(eye | 0xFF000000, GlowLayer.glowTexel(9, 12, 64, 64, eye, DrownedGlow::glows), "the drowned's eye, made opaque");
		assertEquals(0, GlowLayer.glowTexel(8, 12, 64, 64, skin, DrownedGlow::glows), "its skin clear: no colour added there, and no mark");
	}

	@Test
	void aGlowSquidsSpotsAndStripesGlowAndItsDarkBodyDoesNot() {
		// the colours of the game's own texture: the spots and stripes, and the body's teals
		for (int[] spot : new int[][] {{0x32, 0xA1, 0xA1}, {0x3A, 0xB5, 0xB2}, {0x54, 0xDD, 0x99}, {0xA5, 0xFF, 0xCC}, {0x80, 0xFF, 0xC0}, {0xEC, 0xFC, 0xF4}})
			assertTrue(GlowSquidGlow.glows(0, 0, 64, 32, pixel(spot[0], spot[1], spot[2], 255)), Integer.toHexString(spot[1]));
		for (int[] body : new int[][] {{0x09, 0x56, 0x56}, {0x12, 0x6D, 0x6E}, {0x22, 0x7F, 0x80}, {0x28, 0x8C, 0x8D}, {0x00, 0x48, 0x48}})
			assertFalse(GlowSquidGlow.glows(0, 0, 64, 32, pixel(body[0], body[1], body[2], 255)), Integer.toHexString(body[1]));
		assertFalse(GlowSquidGlow.glows(0, 0, 64, 32, pixel(0xFF, 0xFF, 0xFF, 0)), "a clear texel");
	}

	/** Compiles a file of the engine's GLSL as an OpenGL fragment shader; fails with the compiler's message. */
	private static void compiles(String path, Map<String, String> defines) {
		String source = GlslPreprocessor.process(path, FILES, defines).source();
		long compiler = shaderc_compiler_initialize();
		long options = shaderc_compile_options_initialize();
		shaderc_compile_options_set_target_env(options, shaderc_target_env_opengl, shaderc_env_version_opengl_4_5);
		shaderc_compile_options_set_auto_map_locations(options, true);
		ByteBuffer sourceBytes = MemoryUtil.memUTF8(source, false), name = MemoryUtil.memUTF8(path), entry = MemoryUtil.memUTF8("main");
		long result = 0;
		try {
			result = shaderc_compile_into_spv(compiler, sourceBytes, shaderc_glsl_fragment_shader, name, entry, options);
			assertTrue(result != 0, path + ": the compiler returned nothing");
			long made = result;
			assertEquals(shaderc_compilation_status_success, shaderc_result_get_compilation_status(made),
				() -> path + " " + defines + " did not compile for OpenGL:\n" + shaderc_result_get_error_message(made));
		} finally {
			if (result != 0)
				shaderc_result_release(result);
			MemoryUtil.memFree(entry);
			MemoryUtil.memFree(name);
			MemoryUtil.memFree(sourceBytes);
			shaderc_compile_options_release(options);
			shaderc_compiler_release(compiler);
		}
	}
}
