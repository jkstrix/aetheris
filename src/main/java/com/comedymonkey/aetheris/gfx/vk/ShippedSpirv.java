package com.comedymonkey.aetheris.gfx.vk;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

import org.lwjgl.system.MemoryUtil;

import com.comedymonkey.aetheris.core.SelfChecks;

/**
 * The SPIR-V of the engine's Vulkan shaders, compiled by the build and shipped in the mod's jar
 * (docs/engineering-work-list.md, item 4; open item B1). Shaderc, which compiles GLSL to SPIR-V, is on the dev run's class
 * path only: its native library is not in the jar. So every shader a player's game needs is compiled when the mod is
 * built ({@link #shipped}, by the build's compileSpirv task), with the same compiler and options the game would use
 * ({@link VulkanShaderCompiler}), and the game finds it here.
 * <p>
 * Each is found by its source: the file's name is the SHA-256 of the text compiled and of how its bindings are
 * numbered. A shader asked for is therefore the shipped one only if its text is exactly what the build compiled, and
 * SPIR-V can never be taken for the wrong text. One that is not shipped (a dev variant, such as the mirror's debug
 * picture, or a shader file edited in a dev run without building again) is compiled here, which only a dev run can do.
 */
public final class ShippedSpirv {
	/**
	 * Where the build puts it among the mod's resources: a folder whose name is not a Java package's, so that the mod's
	 * module does not keep it to itself (as the DLSS bridge's folder is not, DlssFiles).
	 */
	public static final String FOLDER = "aetheris-spirv/";
	/** The list of what is there, a line a shader: its file's name and the shader's name. For people and the tests. */
	public static final String INDEX = FOLDER + "shipped.txt";

	/**
	 * A shader the mod ships compiled.
	 *
	 * @param name           what it is, for the index and for error messages
	 * @param source         the complete GLSL compiled
	 * @param engineBindings whether its bindings are numbered as the engine's compute shaders number them, each kind from
	 *                       0, and are moved apart (VulkanShaderCompiler.compileEngineCompute), or are as it numbers them
	 */
	public record Shader(String name, String source, boolean engineBindings) {
		/** The name of its SPIR-V's file, without the folder. */
		public String file() {
			return key(source, engineBindings) + ".spv";
		}

		/** Compiles it here, as the build does (only where shaderc is on the class path). */
		public ByteBuffer compile() {
			return engineBindings ? VulkanShaderCompiler.compileEngineCompute(name, source) : VulkanShaderCompiler.compileCompute(name, source);
		}
	}

	private ShippedSpirv() {}

	/**
	 * Every shader the mod ships compiled: what the build compiles and the tests hold to the compiler. These are all the
	 * Vulkan shaders a game run without dev switches makes: the ray shader for each part of the frame's rays, with and
	 * without the lamps' walk (the walk is the late rays' and the Faint Lamp Rays setting's), the lamps' keeping shader,
	 * and the shaders of the start-up check of Vulkan and OpenGL working together (integration.CrossApiCheck). The
	 * measuring tool's (TraceSpike) and the mirror's debug picture are a dev run's only, and are compiled there.
	 */
	public static List<Shader> shipped() {
		List<Shader> all = new ArrayList<>();
		for (int part = 0; part < TracedSun.PARTS; part++)
			for (int variant = 0; variant < TracedSun.VARIANTS; variant++)
				all.add(new Shader("traced light, part " + part + ((variant & TracedSun.VARIANT_NO_WALK) != 0 ? ", without the walk" : ", with the walk"),
					TracedSun.shaderSource(part, variant, false), false));
		all.add(new Shader("traced light: lamps kept", LampKeeping.KEEPING_SOURCE, false));
		all.add(new Shader("selfcheck/compute", SelfChecks.COMPUTE_SOURCE, false));
		all.add(new Shader("cross-API check: paint", SelfChecks.CROSS_API_PAINT_SOURCE, true));
		all.add(new Shader("cross-API check: turn", SelfChecks.CROSS_API_TURN_SOURCE, true));
		return all;
	}

	/**
	 * A compute shader written for Vulkan, its bindings numbered as it numbers them: the shipped SPIR-V when there is
	 * some for this text, or else compiled here (VulkanShaderCompiler.compileCompute).
	 *
	 * @param name   the shader's name, for error messages
	 * @param source complete GLSL, already preprocessed
	 * @return the SPIR-V, in memory the caller frees with {@link MemoryUtil#memFree}
	 * @throws IllegalStateException when it is not shipped and cannot be compiled here, saying why
	 */
	public static ByteBuffer compute(String name, String source) {
		return find(name, source, false);
	}

	/**
	 * A compute shader written as the engine's are for either graphics API, each kind of binding numbered from 0 and
	 * moved apart here: shipped, or else compiled here (VulkanShaderCompiler.compileEngineCompute).
	 *
	 * @param name   the shader's name, for error messages
	 * @param source complete GLSL, already preprocessed
	 * @return the SPIR-V, in memory the caller frees with {@link MemoryUtil#memFree}
	 * @throws IllegalStateException when it is not shipped and cannot be compiled here, saying why
	 */
	public static ByteBuffer engineCompute(String name, String source) {
		return find(name, source, true);
	}

	private static ByteBuffer find(String name, String source, boolean engineBindings) {
		Shader shader = new Shader(name, source, engineBindings);
		byte[] shipped = read(shader.file());
		if (shipped != null) {
			ByteBuffer spirv = MemoryUtil.memAlloc(shipped.length);
			spirv.put(shipped).flip();
			return spirv;
		}
		try {
			return shader.compile();
		} catch (LinkageError e) {
			// (no shaderc: a built jar, which has the SPIR-V of every shader it needs, and this is not one of them)
			throw new IllegalStateException(name + " has no SPIR-V built with the mod, and the shader compiler that would make it is in a dev run only ("
				+ e + ")", e);
		}
	}

	/** A shipped file's bytes, or null when it is not there. */
	static byte[] read(String file) {
		try (InputStream in = ShippedSpirv.class.getResourceAsStream("/" + FOLDER + file)) {
			return in == null ? null : in.readAllBytes();
		} catch (IOException e) {
			throw new UncheckedIOException("reading the shipped shader " + FOLDER + file, e);
		}
	}

	/** The SHA-256 of a shader's text and of how its bindings are numbered, in hexadecimal: its file's name. */
	static String key(String source, boolean engineBindings) {
		try {
			MessageDigest digest = MessageDigest.getInstance("SHA-256");
			digest.update((engineBindings ? "engine bindings\n" : "own bindings\n").getBytes(StandardCharsets.UTF_8));
			return HexFormat.of().formatHex(digest.digest(source.getBytes(StandardCharsets.UTF_8)));
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException("every Java has SHA-256", e);
		}
	}
}
