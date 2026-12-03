package com.comedymonkey.aetheris.terrain;

import static com.comedymonkey.aetheris.testing.GlslCompiling.compiles;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.testing.GlslCompiling;

/** The terrain's light levels round about, made once a frame for the relighting pass (review SH12; PostChain.LIGHT_AROUND). */
class LightAroundTest {
	@BeforeAll
	static void compilerReady() {
		GlslCompiling.ready();
	}

	@Test
	void theRelightingPassReadsTheAverageMadeOnceAFrameOnlyWhileTheSwitchIsOn() throws IOException {
		compiles("foreign/light_around.frag", Map.of());
		compiles("foreign/light_around.frag", Map.of("ACROSS", ""));
		compiles("foreign/light_around.frag", Map.of("DOWN", ""));
		compiles("foreign/light.frag", Map.of("LIGHT_AROUND", ""));
		compiles("foreign/light.frag", Map.of("FOREIGN_COPY", "", "LIGHT_AROUND", ""));
		String around = spaced("foreign/light_around.frag"), light = spaced("foreign/light.frag");
		// open sky counted as the relighting pass counts it, in both
		String sky = "texelFetch(uAlbedo, place, 0).a > 0.0 ? texelFetch(uLight, place, 0).xy : vec2(0.0, 240.0 / 255.0);";
		assertTrue(around.contains("sum += " + sky));
		assertTrue(light.contains("sum += " + sky));
		assertTrue(around.contains("int reach = max(int(round(float(size.y) / 7.0)), 1);"));
		assertTrue(light.contains("#ifdef LIGHT_AROUND // (the same average made once a frame and read once here, in place of the 25 places below: review SH12) levels = texture(uLightAround, vScreen).xy * 255.0; #else"));
		// the square spread over is about as wide as the relighting pass's: twice its reach each way, its reach a fourteenth
		// of the frame's height; a texel of the small picture is 32 pixels
		for (int height : new int[] {720, 1080, 1440, 2160}) {
			int texels = (height + 31) / 32;
			int reach = Math.max((int) Math.round(texels / 7.0), 1);
			double pixels = 2.0 * Math.max(height / 14, 8);
			assertEquals(pixels, reach * 32, 32, "at " + height + " rows");
		}
		// read blended (the lightmap's sampler, which blends), and made once a frame before the pass
		String chain = Files.readString(Path.of(System.getProperty("aetheris.mainSources")).resolve("com/comedymonkey/aetheris/terrain/PostChain.java"))
			.replaceAll("\\s+", " ");
		assertTrue(chain.contains("textures.add(bindings.bound(PassBindings.FOR_FOREIGN, TextureUnits.Foreign.LIGHT_AROUND, aroundBlocks, lightmapSampler));"));
		assertTrue(chain.contains("if (LIGHT_AROUND) makeLightAround(); List<TextureBinding> textures = bindings.textures();"));
		assertTrue(chain.contains("aroundMade = false;"));
		// off by default (a changed look of creatures)
		assertFalse(PostChain.LIGHT_AROUND);
		assertTrue(chain.contains("Boolean.parseBoolean(System.getProperty(\"aetheris.lightAround\", \"false\"))"));
	}

	private static String spaced(String path) throws IOException {
		return Files.readString(GlslCompiling.ROOT.resolve(path)).replaceAll("\\s+", " ");
	}
}
