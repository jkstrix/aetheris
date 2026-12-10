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

/** The sky shaded only where it can be seen (review SH11; SkyCover): its passes, its marks, and its switch. */
class SkyCoverTest {
	@BeforeAll
	static void compilerReady() {
		GlslCompiling.ready();
	}

	@Test
	void theSkyLeavesTilesLastFramesTerrainCoveredAndIsShadedAfterTheTerrainWhereItDidNot() throws IOException {
		compiles("sky/sky_cover.frag", Map.of());
		compiles("sky/sky.frag", Map.of("SKY_SKIPS", ""));
		compiles("sky/sky.frag", Map.of("SKY_FILL", ""));
		String sky = spaced("sky/sky.frag"), cover = spaced("sky/sky_cover.frag");
		// a tile is left only where every texel round about its line of sight, last frame, had terrain
		assertTrue(cover.contains("fragColor = vec4(farthest < 1.0 ? 1.0 : 0.0);"));
		assertTrue(cover.contains("vec4 then = uMotionPrevious * vec4(far.xyz / far.w, 0.0);"));
		assertTrue(cover.contains("if (any(lessThan(low, ivec2(0))) || any(greaterThanEqual(high, size))) return;"));
		// the pyramid's level whose texels are the marks' tiles: its first level is half the frame
		assertTrue(cover.contains("const int COVER_LEVEL = 3;"));
		assertEquals(SkyCover.TILE, 2 << 3);
		assertTrue(sky.contains("if (texelFetch(uSkyCover, ivec2(gl_FragCoord.xy) / 16, 0).r > 0.5) discard;"));
		// and filled at every pixel of a tile left that has no terrain, which is every pixel that would otherwise be a hole
		assertTrue(sky.contains("if (texelFetch(uSkyCover, pixel / 16, 0).r < 0.5 || texelFetch(uTerrainDepth, pixel, 0).r < 1.0) discard;"));
		// the marks cover every pixel of a frame of any size (the pyramid's first level is half the frame, rounded down)
		for (int frame = 1; frame < 5000; frame++) {
			int marks = (Math.max(1, frame / 2) * 2 + SkyCover.TILE) / SkyCover.TILE;
			assertTrue(marks * SkyCover.TILE >= frame, "a frame " + frame + " wide");
		}
		// the renderer: the sky through SkyCover, the pyramid told when built, the filling straight after the lighting pass
		String renderer = Files.readString(Path.of(System.getProperty("aetheris.mainSources")).resolve("com/comedymonkey/aetheris/terrain/TerrainRenderer.java"))
			.replaceAll("\\s+", " ");
		// (into the frame, or into the frame and the float scene together, review SH15, as the lighting pass draws)
		assertTrue(renderer.contains("skyCover.drawSky(scene ? skySceneProgram : skyProgram, targets.pyramid, uniforms, layerSampler, scene ? frameSceneTarget(view) : null, scene);"));
		assertTrue(renderer.contains("skyCover.pyramidBuilt(targets.pyramid, steady(view));"));
		assertTrue(renderer.contains("device.drawFullscreen(end.swap(nether.swap(scene ? straight ? resolveSceneStraightProgram : noHeat ? resolveSceneNoHeatProgram : resolveSceneProgram : straight ? resolveStraightProgram : noHeat ? resolveNoHeatProgram : resolveProgram)), target, scene ? lookTable.with(layers) : layers, uniforms); // (and the sky where it was left for the terrain to cover and the terrain did not: SkyCover) skyCover.fill(targets.depthCopy, uniforms, layerSampler, target, scene);"));
		assertTrue(renderer.contains("device.preserveState(SkyCover.ON ? 1 : 0)"));
		// off by default, for measuring
		assertFalse(SkyCover.ON);
		String java = Files.readString(Path.of(System.getProperty("aetheris.mainSources")).resolve("com/comedymonkey/aetheris/terrain/SkyCover.java"));
		assertTrue(java.contains("Boolean.parseBoolean(System.getProperty(\"aetheris.skyWhereSeen\", \"false\"))"));
	}

	private static String spaced(String path) throws IOException {
		return Files.readString(GlslCompiling.ROOT.resolve(path)).replaceAll("\\s+", " ");
	}
}
