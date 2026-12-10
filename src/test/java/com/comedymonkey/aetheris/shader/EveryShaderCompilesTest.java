package com.comedymonkey.aetheris.shader;

import static com.comedymonkey.aetheris.testing.GlslCompiling.compiles;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.exposure.ExposureMeter;
import com.comedymonkey.aetheris.testing.GlslCompiling;

/**
 * Every shader stage file is compiled by a test (review TD13). Before this, sixteen were named in none: a syntax error
 * in one was found by starting the game and watching the engine switch itself off, and one reached only through a JVM
 * flag ({@code foreign/copy.frag}) could rot unnoticed. Here the passes beside the terrain's are compiled as their
 * classes build them (motion blur, automatic exposure, the upscaler and motion vectors, the plain copies), and a second
 * test holds that every stage file in the shader folder is named in some test, so a new one cannot go uncompiled.
 */
class EveryShaderCompilesTest {
	/** Vulkan's shaders, compiled to SPIR-V by the build itself (gfx.vk.ShippedSpirv), where an error stops the build. */
	private static final String COMPILED_BY_THE_BUILD = "vk/";

	@Test
	void thePassesBesideTheTerrainsCompileAsTheirClassesBuildThem() throws ReflectiveOperationException {
		GlslCompiling.ready();
		// motion blur (blur.MotionBlur)
		compiles("blur/velocity.frag", Map.of());
		compiles("blur/hand.frag", Map.of());
		compiles("blur/tiles.frag", Map.of("ACROSS", ""));
		compiles("blur/tiles.frag", Map.of());
		compiles("blur/neighbours.frag", Map.of());
		compiles("blur/gather.frag", Map.of());
		compiles("blur/gather.frag", Map.of("EVERY_PIXEL", ""));
		// automatic exposure (exposure.ExposureMeter, with its numbers)
		java.lang.reflect.Field centre = ExposureMeter.class.getDeclaredField("CENTRE_WEIGHT");
		centre.setAccessible(true);
		Map<String, String> numbers = Map.of("BINS", Integer.toString(ExposureMeter.BINS), "LOG2_LOW", "(" + ExposureMeter.LOG2_LOW + ")", "LOG2_HIGH",
			"(" + ExposureMeter.LOG2_HIGH + ")", "CENTRE_WEIGHT", Integer.toString(centre.getInt(null)));
		compiles("exposure/histogram.comp", numbers);
		compiles("exposure/take.comp", numbers);
		// (and the meter where there is no compute, OpenGL 4.1: the bins drawn for the CPU to add up)
		compiles("exposure/meter.frag", numbers);
		// the upscaler and frame generation's packing (upscale.Upscaler), and the motion vectors (terrain.TerrainRenderer)
		compiles("upscale/temporal.frag", Map.of());
		compiles("upscale/dlss_pack.frag", Map.of());
		compiles("upscale/rr_guides.frag", Map.of());
		// the rays' separate passes built with RAW, while ray reconstruction denoises in their place (terrain.FrameRays,
		// terrain.RawRays); trace/bounce.comp's RAW lines with them, as its gathering is held to trace/bounce.frag's
		compiles("trace/denoise.frag", Map.of("RAW", ""));
		compiles("trace/bounce.frag", Map.of("RAW", ""));
		compiles("trace/lamps.comp", Map.of("RAW", ""));
		compiles("trace/bounce.comp", Map.of("RAW", ""));
		compiles("upscale/fg_pack.frag", Map.of());
		compiles("upscale/motion.frag", Map.of());
		compiles("upscale/motion_view.frag", Map.of());
		// the plain copies, and the copy of foreign geometry made only with -Daetheris.foreignCopy (terrain.TerrainRenderer)
		compiles("util/blit.frag", Map.of());
		compiles("util/copy.frag", Map.of());
		compiles("foreign/copy.frag", Map.of());
	}

	@Test
	void everyStageFileIsCompiledBySomeTest() throws IOException {
		Path tests = Path.of(System.getProperty("aetheris.mainSources")).getParent().getParent().resolve("test/java");
		StringBuilder testText = new StringBuilder();
		try (Stream<Path> walk = Files.walk(tests)) {
			for (Path file : walk.filter(path -> path.toString().endsWith(".java")).toList())
				testText.append(Files.readString(file));
		}
		List<String> stages = new ArrayList<>();
		try (Stream<Path> walk = Files.walk(GlslCompiling.ROOT)) {
			for (Path file : walk.filter(Files::isRegularFile).toList()) {
				String path = GlslCompiling.ROOT.relativize(file).toString().replace('\\', '/');
				if (path.matches(".*\\.(vert|frag|comp|geom)") && !path.startsWith(COMPILED_BY_THE_BUILD))
					stages.add(path);
			}
		}
		assertTrue(stages.size() > 40, "found the shader files: " + stages.size());
		List<String> untested = stages.stream().filter(path -> !testText.toString().contains("\"" + path + "\"")).sorted().toList();
		assertTrue(untested.isEmpty(), "stage files no test compiles (add each, with the defines its class uses): " + untested);
	}
}
