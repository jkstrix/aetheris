package com.comedymonkey.aetheris.gfx.vk;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;

/**
 * The text of the Vulkan side's own shaders, which are files under shaders/vk: the ray tracer's (TracedSun) and the
 * lamps' keeping shader (LampKeeping). They are read from the mod's own jar, not through the game's resources, so that
 * a resource pack cannot change them: the tracer's Java and these shaders are one piece and must come from one build.
 */
final class VulkanShaderFiles {
	/** Where the files are, among the mod's resources. */
	static final String FOLDER = "/assets/aetheris/shaders/vk/";

	private VulkanShaderFiles() {}

	/**
	 * One file's text, with each line ending as a single line feed, as Java's text blocks had it, whatever a checkout
	 * on Windows has made of the file's line endings: the same text, so the same compiled shader, on every machine.
	 *
	 * @throws IllegalStateException when the file is not there
	 */
	static String read(String name) {
		try (InputStream in = VulkanShaderFiles.class.getResourceAsStream(FOLDER + name)) {
			if (in == null)
				throw new IllegalStateException("the shader file " + FOLDER + name + " is not among the mod's resources");
			return new String(in.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n");
		} catch (IOException e) {
			throw new UncheckedIOException("reading the shader file " + FOLDER + name, e);
		}
	}
}
