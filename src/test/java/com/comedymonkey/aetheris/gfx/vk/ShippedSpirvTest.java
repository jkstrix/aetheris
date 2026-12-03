package com.comedymonkey.aetheris.gfx.vk;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;

import com.comedymonkey.aetheris.core.SelfChecks;
import com.comedymonkey.aetheris.core.ShippedShaders;
import com.comedymonkey.aetheris.testing.TestNatives;
import com.comedymonkey.aetheris.trace.LampKeeping;
import com.comedymonkey.aetheris.trace.TracedSun;

/**
 * The SPIR-V the build compiles for the mod's jar (ShippedSpirv, the compileSpirv task), as the unit tests find it
 * among the mod's built resources: there is a file for every shader the game makes without dev switches, each is
 * exactly what the run-time compiler makes of the same text, and a shader that is not shipped is compiled at run time,
 * as a dev run does.
 */
class ShippedSpirvTest {
	private static final int SPIRV_MAGIC = 0x07230203;

	private static void windowsOnly() {
		// (shaderc's natives are on the tests' class path for Windows only, as the game's are)
		org.junit.jupiter.api.Assumptions.assumeTrue(System.getProperty("os.name").toLowerCase(java.util.Locale.ROOT).contains("windows"), "shaderc is here for Windows only");
		TestNatives.ready();
	}

	private static byte[] bytes(ByteBuffer spirv) {
		byte[] bytes = new byte[spirv.remaining()];
		spirv.get(spirv.position(), bytes);
		return bytes;
	}

	@Test
	void everyShippedShaderIsBuiltAndIsWhatTheRunTimeCompilerMakesOfTheSameText() {
		windowsOnly();
		for (ShippedSpirv.Shader shader : ShippedShaders.shipped()) {
			byte[] shipped = ShippedSpirv.read(shader.file());
			assertNotNull(shipped, shader.name() + " was not built into the mod's resources (" + shader.file() + ")");
			ByteBuffer compiled = shader.compile();
			try {
				assertArrayEquals(bytes(compiled), shipped, shader.name() + ": the SPIR-V built differs from what the compiler makes of its text");
			} finally {
				MemoryUtil.memFree(compiled);
			}
		}
	}

	@Test
	void whatTheTracerAndTheChecksAskForIsShipped() {
		Set<String> files = new HashSet<>();
		for (ShippedSpirv.Shader shader : ShippedShaders.shipped())
			assertTrue(files.add(shader.file()), shader.name() + " is listed twice");
		// every part of the frame's rays, with the walk and without, as a game without dev switches compiles them
		for (int part = 0; part < TracedSun.PARTS; part++)
			for (int variant = 0; variant < TracedSun.VARIANTS; variant++)
				assertTrue(files.contains(ShippedSpirv.key(TracedSun.shaderSource(part, variant, false), false) + ".spv"), "part " + part + ", variant " + variant);
		assertTrue(files.contains(ShippedSpirv.key(LampKeeping.KEEPING_SOURCE, false) + ".spv"));
		assertTrue(files.contains(ShippedSpirv.key(SelfChecks.COMPUTE_SOURCE, false) + ".spv"));
		// (the render graph's passes go through VulkanDevice.createProgram, which moves the kinds of binding apart)
		assertTrue(files.contains(ShippedSpirv.key(SelfChecks.CROSS_API_PAINT_SOURCE, true) + ".spv"));
		assertTrue(files.contains(ShippedSpirv.key(SelfChecks.CROSS_API_TURN_SOURCE, true) + ".spv"));
		// the mirror's debug picture is a dev run's, compiled there
		assertTrue(!files.contains(ShippedSpirv.key(TracedSun.shaderSource(0, 0, true), false) + ".spv"));
	}

	@Test
	void theIndexListsTheShippedShadersInOrder() {
		byte[] index = ShippedSpirv.read(ShippedSpirv.INDEX.substring(ShippedSpirv.FOLDER.length()));
		assertNotNull(index, "the index was built");
		List<String> lines = new String(index, StandardCharsets.UTF_8).lines().filter(line -> !line.startsWith("#")).toList();
		List<ShippedSpirv.Shader> shipped = ShippedShaders.shipped();
		assertEquals(shipped.size(), lines.size());
		for (int i = 0; i < lines.size(); i++)
			assertEquals(shipped.get(i).file() + " " + shipped.get(i).name(), lines.get(i));
	}

	@Test
	void aShippedShaderIsFoundByItsTextAndHowItsBindingsAreNumbered() {
		String text = SelfChecks.COMPUTE_SOURCE;
		assertTrue(!ShippedSpirv.key(text, false).equals(ShippedSpirv.key(text, true)), "the same text compiled two ways is two shaders");
		assertTrue(!ShippedSpirv.key(text, false).equals(ShippedSpirv.key(text + " ", false)), "a changed text is another shader");
		assertNull(ShippedSpirv.read(ShippedSpirv.key(text, true) + ".spv"), "the compute check is shipped with its own bindings only");
		assertNotNull(ShippedSpirv.read(ShippedSpirv.key(text, false) + ".spv"));
	}

	@Test
	void aShaderThatIsNotShippedIsCompiledAtRunTimeAsADevRunDoes() {
		windowsOnly();
		ByteBuffer spirv = ShippedSpirv.compute("traced light, with the mirror's debug picture", TracedSun.shaderSource(TracedSun.PART_WHOLE, 0, true));
		try {
			assertEquals(SPIRV_MAGIC, spirv.order(ByteOrder.LITTLE_ENDIAN).getInt(0));
		} finally {
			MemoryUtil.memFree(spirv);
		}
	}
}
