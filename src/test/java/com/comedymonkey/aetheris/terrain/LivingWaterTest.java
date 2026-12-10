package com.comedymonkey.aetheris.terrain;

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

import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;

import com.comedymonkey.aetheris.integration.terrain.LivingWater;
import com.comedymonkey.aetheris.mesh.QuadWriter;
import com.comedymonkey.aetheris.mesh.TerrainVertex;
import com.comedymonkey.aetheris.shader.GlslPreprocessor;
import com.comedymonkey.aetheris.testing.TestNatives;

/**
 * Living water (integration.terrain.LivingWater, lib/living_water.glsl): the terrain's blended pass is built with it and
 * compiles so, the switches that ride on the flow are off without it, and what the mesher gives a water face reaches its
 * record without disturbing what the record held. (That the water is drawn as it was with every switch off is held by the
 * goldens: NetherAtmosphereTest, EndAtmosphereTest and SceneFloatTest compare the passes' text with its code left out.)
 */
class LivingWaterTest {
	private static final Path SHADERS = Path.of(System.getProperty("aetheris.mainSources")).resolveSibling("resources").resolve("assets/aetheris/shaders");
	private static final GlslPreprocessor.SourceLoader FILES = path -> {
		Path file = SHADERS.resolve(path);
		try {
			return Files.isRegularFile(file) ? Optional.of(Files.readString(file)) : Optional.empty();
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	};

	@Test
	void theBlendedPassCompilesWithLivingWater() {
		TestNatives.ready();
		compiles("terrain/forward.vert", TerrainRenderer.withLivingWater(Map.of()), shaderc_glsl_vertex_shader);
		compiles("terrain/forward.frag", TerrainRenderer.withLivingWater(TerrainRenderer.forwardDefines()), shaderc_glsl_fragment_shader);
		compiles("terrain/forward.frag", TerrainRenderer.forwardSceneDefines(TerrainRenderer.withLivingWater(TerrainRenderer.forwardDefines())), shaderc_glsl_fragment_shader);
		compiles("terrain/forward.frag", EndAtmosphere.defines(TerrainRenderer.withLivingWater(TerrainRenderer.forwardDefines()), EndAtmosphere.lightingParts()),
			shaderc_glsl_fragment_shader);
		// the ripples' step (batch 3: WaterRipples)
		compiles("water/ripples.comp", Map.of(), shaderc_glsl_compute_shader);
		// and both as fragment passes, for where there is no compute (OpenGL 4.1)
		compiles("water/ripples.frag", Map.of(), shaderc_glsl_fragment_shader);
		compiles("water/foam.frag", Map.of(), shaderc_glsl_fragment_shader);
		// the step of the foam where waterfalls land (Waterfall Foam: WaterFoam), whose drawing the blended pass above is built with
		compiles("water/foam.comp", Map.of(), shaderc_glsl_compute_shader);
		// the light in the air, as the renderer builds it, and in the float scene
		compiles("sky/volumetric.frag", TerrainRenderer.airDefines(), shaderc_glsl_fragment_shader);
		compiles("sky/volumetric.frag", TerrainRenderer.withSceneFloat(TerrainRenderer.airDefines()), shaderc_glsl_fragment_shader);
	}

	@Test
	void whatRidesOnTheFlowIsOffWithoutIt() throws Exception {
		try {
			LivingWater.set(true, false, false, false, false, false, false);
			assertTrue(LivingWater.set(false, true, false, true, true, true, true));
			assertFalse(LivingWater.set(false, true, false, true, true, true, true), "nothing changed");
			assertEquals(0, bits(), "without the flow, its turbulence, refraction, highlights, landings and foam are off");
			LivingWater.set(false, false, true, false, false, false, false);
			assertEquals(LivingWater.FALLS, bits(), "waterfalls' faces are a switch of their own");
			LivingWater.set(true, true, true, true, true, true, true);
			assertEquals(LivingWater.FLOW | LivingWater.TURBULENCE | LivingWater.FALLS | LivingWater.REFRACTION | LivingWater.HIGHLIGHTS | LivingWater.IMPACTS
				| LivingWater.FOAM, bits());
			assertEquals(0xFF, bits() | 32, "the record's byte for them is full: the eight bits are the seven switches and falling water's mark");
		} finally {
			LivingWater.set(false, false, false, false, false, false, false);
		}
	}

	@Test
	void aFacesBitsGoIntoItsRecordBesideItsTangentAndOnlyItsOwn() {
		QuadWriter writer = new QuadWriter(8);
		writer.nextQuadBits(0xABCDEF);
		quad(writer);
		quad(writer);
		java.nio.ByteBuffer mesh = writer.take();
		int records = 8 * TerrainVertex.BYTES;
		int first = mesh.getInt(records + 4), second = mesh.getInt(records + TerrainVertex.RECORD_BYTES + 4);
		assertEquals(0xABCDEF, first >>> 8, "the bits, above the tangent's byte");
		assertEquals(first & 0xFF, second & 0xFF, "the tangent as it was");
		assertEquals(0, second >>> 8, "used once: the next face carries none");
	}

	private static void quad(QuadWriter writer) {
		float[][] corners = {{0, 1, 0}, {0, 1, 1}, {1, 1, 1}, {1, 1, 0}};
		float[][] uvs = {{0, 0}, {0, 1}, {1, 1}, {1, 0}};
		for (int i = 0; i < 4; i++)
			writer.vertex(corners[i][0], corners[i][1], corners[i][2], 0, uvs[i][0], uvs[i][1], 255, 255, 255, 255, 0, 240, 1.0f, TerrainVertex.FLAG_FLUID, 0, 1, 0);
	}

	private static int bits() throws Exception {
		java.lang.reflect.Method bits = LivingWater.class.getDeclaredMethod("bits");
		bits.setAccessible(true);
		return (int) bits.invoke(null);
	}

	/** Compiles a file of the engine's GLSL for OpenGL; fails with the compiler's message. */
	private static void compiles(String path, Map<String, String> defines, int kind) {
		String source = GlslPreprocessor.process(path, FILES, defines).source();
		long compiler = shaderc_compiler_initialize();
		long options = shaderc_compile_options_initialize();
		shaderc_compile_options_set_target_env(options, shaderc_target_env_opengl, shaderc_env_version_opengl_4_5);
		shaderc_compile_options_set_auto_map_locations(options, true);
		ByteBuffer sourceBytes = MemoryUtil.memUTF8(source, false), name = MemoryUtil.memUTF8(path), entry = MemoryUtil.memUTF8("main");
		long result = 0;
		try {
			result = shaderc_compile_into_spv(compiler, sourceBytes, kind, name, entry, options);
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
