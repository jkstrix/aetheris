package com.comedymonkey.aetheris.gfx.vk;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.stream.Stream;

import org.lwjgl.system.MemoryUtil;

import com.comedymonkey.aetheris.core.ShippedShaders;

/**
 * The build's compiler of the shaders the mod ships (build.gradle, the compileSpirv task): compiles each of
 * {@link ShippedShaders#shipped} with shaderc, as the game would at run time, and writes it where the game looks for it,
 * with the index beside it. Run with the mod's classes and resources on the class path, and shaderc's native library
 * for the machine the build runs on.
 * <p>
 * Not part of the mod: it is in a source set of its own, which the build runs and does not pack.
 */
public final class SpirvBuild {
	private SpirvBuild() {}

	/** @param args the folder that becomes part of the mod's resources (ShippedSpirv.FOLDER goes inside it) */
	public static void main(String[] args) throws IOException {
		if (args.length != 1)
			throw new IllegalArgumentException("SpirvBuild takes one argument, the folder to write into");
		Path folder = Path.of(args[0]).resolve(ShippedSpirv.FOLDER);
		// (anything left from an earlier build goes: a shader no longer shipped must not stay in the jar)
		if (Files.isDirectory(folder))
			try (Stream<Path> old = Files.list(folder)) {
				for (Path file : old.toList())
					Files.delete(file);
			}
		Files.createDirectories(folder);
		List<ShippedSpirv.Shader> shipped = ShippedShaders.shipped();
		StringBuilder index = new StringBuilder("# The SPIR-V built with the mod (gfx.vk.ShippedSpirv): each file's name, and the shader it is.\n");
		long bytes = 0;
		for (ShippedSpirv.Shader shader : shipped) {
			Path file = folder.resolve(shader.file());
			if (Files.exists(file))
				throw new IllegalStateException(shader.name() + " is the same text as a shader listed before it: one of them is not needed");
			ByteBuffer spirv = shader.compile();
			try (FileChannel out = FileChannel.open(file, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
				bytes += spirv.remaining();
				while (spirv.hasRemaining())
					out.write(spirv);
			} finally {
				MemoryUtil.memFree(spirv);
			}
			index.append(shader.file()).append(' ').append(shader.name()).append('\n');
		}
		Files.writeString(folder.resolve(ShippedSpirv.INDEX.substring(ShippedSpirv.FOLDER.length())), index, StandardCharsets.UTF_8);
		System.out.println("Aetheris: compiled " + shipped.size() + " Vulkan shaders to SPIR-V, " + bytes / 1024 + " kB, into " + folder);
	}
}
