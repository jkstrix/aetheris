package com.comedymonkey.aetheris.terrain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.util.shaderc.Shaderc.*;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;
import com.comedymonkey.aetheris.gfx.api.GfxDevice;
import com.comedymonkey.aetheris.gfx.api.ProgramDesc;
import com.comedymonkey.aetheris.gfx.api.ShaderStage;
import com.comedymonkey.aetheris.memory.MemoryBudget;
import com.comedymonkey.aetheris.shader.Glsl41;
import com.comedymonkey.aetheris.testing.FakeDevice;
import com.comedymonkey.aetheris.testing.GlslCompiling;

/**
 * A Mac lets one shader stage read 16 textures (Aetheris - OpenGL, stage 2). The programs a renderer builds, each as it
 * builds it (its defines given, so only the declarations the compiler takes are counted), in its 4.10 form with the
 * rays' answers left out, must each read no more than that; and that form must compile.
 */
class TextureLimit41Test {
	private static final int LIMIT = 16;
	private static final Pattern SAMPLER = Pattern.compile("uniform[ \t]+[iu]?sampler[A-Za-z0-9]+[ \t]+([A-Za-z0-9_]+)");
	/** The programs still over the limit in their 4.10 form, with how many textures each reads: none. */
	private static final Map<String, Integer> STILL_OVER = Map.of();

	@Test
	void everyProgramTheRendererBuildsReadsNoMoreTexturesThanAMacAllows() throws Exception {
		GlslCompiling.ready();
		List<ProgramDesc> programs = new ArrayList<>();
		FakeDevice fake = new FakeDevice(new MemoryBudget(1L << 31));
		GfxDevice device = (GfxDevice) Proxy.newProxyInstance(GfxDevice.class.getClassLoader(), new Class<?>[] {GfxDevice.class}, (proxy, method, arguments) -> {
			if (method.getName().equals("createProgram"))
				programs.add((ProgramDesc) arguments[0]);
			try {
				return method.invoke(fake, arguments);
			} catch (InvocationTargetException e) {
				throw e.getCause();
			}
		});
		TerrainStreamer streamer = new TerrainStreamer(device, section -> TerrainStreamer.Source.Snapshot.EMPTY);
		TerrainRenderer renderer = new TerrainRenderer(device, streamer, GlslCompiling.FILES);
		renderer.close();
		streamer.close();
		Map<String, Integer> over = new TreeMap<>(), asBuilt = new TreeMap<>();
		List<String> failures = new ArrayList<>();
		int counted = 0;
		TreeSet<String> seen = new TreeSet<>();
		for (ProgramDesc program : programs) {
			String source = program.sources().get(ShaderStage.FRAGMENT);
			if (source == null)
				continue;
			int before = samplers(taken(source, false, failures, program.label()));
			if (before > LIMIT)
				asBuilt.put(program.label(), before);
			Glsl41.Result made;
			try {
				made = Glsl41.convert(source, Glsl41.THE_RAYS_ANSWERS);
			} catch (Glsl41.Unsupported e) {
				// (one that 4.1 has no form of yet is on Glsl41Test's list, and is counted when it has one)
				continue;
			}
			int after = samplers(taken(made.source(), false, failures, program.label() + " as 4.10"));
			taken(made.source(), true, failures, program.label() + " as 4.10");
			counted++;
			seen.add(program.label());
			if (after > LIMIT)
				over.put(program.label(), after);
		}
		assertTrue(failures.isEmpty(), String.join("\n", failures));
		assertTrue(counted >= 15, "only " + counted + " programs were counted");
		assertTrue(seen.containsAll(List.of("terrain/resolve", "terrain/forward", "structure/forward", "foreign/light")), "the lighting passes were counted: " + seen);
		// (what the limit is about: as the 4.6 device builds them, these read more than a Mac allows)
		assertEquals(Map.of("terrain/resolve", 21, "terrain/forward", 19, "structure/forward", 17), asBuilt, "over the limit as built for OpenGL 4.6");
		assertEquals(new TreeMap<>(STILL_OVER), over, "over the limit of " + LIMIT + " textures in their 4.10 form");
	}

	private static int samplers(String text) {
		TreeSet<String> names = new TreeSet<>();
		Matcher found = SAMPLER.matcher(text);
		while (found.find())
			names.add(found.group(1));
		return names.size();
	}

	/** The text as the compiler takes it, its untaken {@code #if}s gone; or, compiling, nothing: a failure is noted either way. */
	private static String taken(String source, boolean compile, List<String> failures, String label) {
		long compiler = shaderc_compiler_initialize();
		long options = shaderc_compile_options_initialize();
		shaderc_compile_options_set_target_env(options, shaderc_target_env_opengl, shaderc_env_version_opengl_4_5);
		shaderc_compile_options_set_auto_map_locations(options, true);
		shaderc_compile_options_set_auto_bind_uniforms(options, true);
		ByteBuffer bytes = MemoryUtil.memUTF8(source, false), name = MemoryUtil.memUTF8(label), entry = MemoryUtil.memUTF8("main");
		long result = compile ? shaderc_compile_into_spv(compiler, bytes, shaderc_glsl_fragment_shader, name, entry, options)
			: shaderc_compile_into_preprocessed_text(compiler, bytes, shaderc_glsl_fragment_shader, name, entry, options);
		try {
			if (shaderc_result_get_compilation_status(result) != shaderc_compilation_status_success) {
				failures.add(label + ":\n" + shaderc_result_get_error_message(result));
				return "";
			}
			return compile ? "" : MemoryUtil.memUTF8(shaderc_result_get_bytes(result));
		} finally {
			shaderc_result_release(result);
			MemoryUtil.memFree(entry);
			MemoryUtil.memFree(name);
			MemoryUtil.memFree(bytes);
			shaderc_compile_options_release(options);
			shaderc_compiler_release(compiler);
		}
	}
}
