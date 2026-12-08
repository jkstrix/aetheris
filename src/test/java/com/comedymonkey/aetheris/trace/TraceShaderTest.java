package com.comedymonkey.aetheris.trace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.util.shaderc.Shaderc.*;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;

import com.comedymonkey.aetheris.gfx.vk.DescriptorBinding;
import com.comedymonkey.aetheris.gfx.vk.SpirvBindings;
import com.comedymonkey.aetheris.gfx.vk.VulkanShaderCompiler;
import com.comedymonkey.aetheris.mesh.TerrainVertex;
import com.comedymonkey.aetheris.shader.GlslPreprocessor;
import com.comedymonkey.aetheris.terrain.ShapeLooks;
import com.comedymonkey.aetheris.testing.TestNatives;

/**
 * The ray tracer's shaders, as far as they can be checked without a graphics card: each is compiled to SPIR-V by the
 * same compiler the game uses (shaderc), and what the Java side writes and the GLSL side reads is checked to agree:
 * bindings, the push constants' layout, the strides of the buffers, the numbers both sides spell out, and the ways
 * numbers are squeezed into one float on one side and taken apart on the other.
 * <p>
 * The tracer's own compute shader is TracedSun.SHADER; the rest are the engine's OpenGL shaders under shaders/trace,
 * which store the rays' starts (depth.comp, mirror.comp), steady and gather the answers (denoise.frag, bounce.frag) and
 * draw still water's depth (water.frag). Whether they do the right thing on a card is for the game: see
 * docs/phases/13-tracer-tests.md.
 */
class TraceShaderTest {
	private static final Path ROOT = Path.of(System.getProperty("aetheris.mainSources")).resolveSibling("resources").resolve("assets/aetheris/shaders");
	private static final GlslPreprocessor.SourceLoader FILES = path -> {
		Path file = ROOT.resolve(path);
		try {
			return Files.isRegularFile(file) ? Optional.of(Files.readString(file)) : Optional.empty();
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	};

	private static String shader;

	@BeforeAll
	static void compilerReady() throws ReflectiveOperationException {
		// (shaderc's natives are on the tests' class path for Windows only, as the game's are)
		org.junit.jupiter.api.Assumptions.assumeTrue(System.getProperty("os.name").toLowerCase(java.util.Locale.ROOT).contains("windows"), "shaderc is here for Windows only");
		TestNatives.ready();
		Field field = TracedSun.class.getDeclaredField("SHADER");
		field.setAccessible(true);
		shader = (String) field.get(null);
	}

	/** A constant of the tracer's: the frame's (TracedSun) or the ray scene's (RayScene). */
	private static int constant(String name) throws ReflectiveOperationException {
		Field field;
		try {
			field = TracedSun.class.getDeclaredField(name);
		} catch (NoSuchFieldException e) {
			field = RayScene.class.getDeclaredField(name);
		}
		field.setAccessible(true);
		return field.getInt(null);
	}

	/** The tracer's shader as TracedSun compiles it, with the mirror's debug picture on or off: the whole of the frame's rays in one. */
	private static Spirv tracer(boolean debugMirror) {
		return tracer(debugMirror, 0);
	}

	/** The tracer's shader as TracedSun compiles it for one part of the frame's rays (TracedSun.PART_*). */
	private static Spirv tracer(boolean debugMirror, int part) {
		return tracer(debugMirror, part, 0);
	}

	/** The same, for one of the shader's variants (TracedSun.shaderSource: the walk or not). */
	private static Spirv tracer(boolean debugMirror, int part, int variant) {
		ByteBuffer spirv = VulkanShaderCompiler.compileCompute("traced light", shader.replace("%DEBUG_MIRROR%", Boolean.toString(debugMirror)).replace("%PART%", Integer.toString(part))
			.replace("%WALK%", (variant & TracedSun.VARIANT_NO_WALK) != 0 ? "0" : "1"));
		try {
			return new Spirv(spirv);
		} finally {
			MemoryUtil.memFree(spirv);
		}
	}

	private static String file(String path) {
		return GlslPreprocessor.process(path, FILES, Map.of()).source();
	}

	/** The first group of the first match of a pattern, which must be there. */
	private static String find(String source, String regex, String what) {
		Matcher matcher = Pattern.compile(regex).matcher(source);
		assertTrue(matcher.find(), what + " was not found (/" + regex + "/): the shader has changed and this test must learn the new form");
		return matcher.group(1);
	}

	// ---- the tracer's own shader

	@Test
	void theTracersShaderCompilesForVulkanWithTheMirrorsDebugPictureOnAndOff() {
		assertFalse(tracer(false).bindings.isEmpty());
		assertFalse(tracer(true).bindings.isEmpty());
	}

	@Test
	void eachPartOfTheFramesRaysCompilesBindsOnlyWhatTheSetHasAndIsSentInTheOrderItsReadsWant() throws ReflectiveOperationException {
		// (docs/phases/15-cost-of-the-frames-rays.md) the shader compiled for each part: what it binds is in the one set
		assertEquals(0, constant("PART_WHOLE"));
		assertEquals(1, constant("PART_FIRST"));
		assertEquals(2, constant("PART_SECOND"));
		assertTrue(shader.contains("const int PART = %PART%;"));
		for (int part = 0; part < 3; part++)
			for (int variant = 0; variant < TracedSun.VARIANTS; variant++) {
				List<DescriptorBinding> read = tracer(false, part, variant).bindings;
				assertFalse(read.isEmpty());
				assertTrue(TracedSun.BINDINGS.containsAll(read), "part " + part + ", variant " + variant + " binds " + read);
			}
		// what each part sends: the second the mirrored and bounced rays alone; the first everything else; the whole all
		String rays = spaced(shader);
		assertTrue(rays.contains("if (PART == 2) { if (pixel.x < size.x && pixel.y < size.y) mirroredAndBounced(pixel); return; }"));
		// (the first and the whole work out each group's lamps with every thread of the group before any leaves: RT28)
		assertTrue(rays.contains("uvec2 groupList = lampsOfGroup(pixel, size); framePixel(pixel, size, groupList); }"));
		assertTrue(rays.contains("bool pixelBegins(ivec2 pixel, ivec2 size) { if (pixel.x >= size.x || pixel.y >= size.y) return false;"));
		// (in steps, with no thread leaving before the wait where lamps are asked in turn: review LMP6)
		assertTrue(rays.contains("void framePixel(ivec2 pixel, ivec2 size, uvec2 groupList) { bool inTurn = lampsInTurnThisFrame(groupList); "
			+ "bool live = pixelBegins(pixel, size); if (live) pixelLamps(pixel, groupList, inTurn); if (inTurn) {"));
		assertTrue(rays.contains("memoryBarrierShared(); barrier(); if (live) lampsInTurn(); } if (live) pixelEnds(pixel); }"));
		assertTrue(rays.contains("bool mirrors = PART == 0 && (frame.bases.w & 1) != 0 && mirrored(pixel);"));
		assertTrue(rays.contains("if (PART == 0 && (frame.bases.w & 2) != 0 && !mirrors) bouncedOrNot(pixel, place, normal, grain);"));
		assertTrue(rays.contains("if (PART != 2 && (frame.bases.w & MODE_MAPS) != 0)") && rays.contains("if (PART != 2 && (frame.bases.w & MODE_LATE) != 0)"));
		assertTrue(rays.contains("void mirroredAndBounced(ivec2 pixel) { bool mirrors = (frame.bases.w & 1) != 0 && mirrored(pixel); "
			+ "if ((frame.bases.w & 2) == 0 || mirrors) return; vec4 start = imageLoad(rays, pixel); if (start.w < 0.5) { imageStore(mirror, pixel, vec4(0.0)); return; } "
			+ "bouncedOrNot(pixel, start.xyz, normalOf(start), hash(start.xyz * 37.0 + frame.towardsSun.w)); }"), "the bounced ray from the same start and grain as the whole's");
		assertTrue(rays.contains("vec3 normal = normalOf(start); vec3 place = start.xyz; float grain = hash(place * 37.0 + frame.towardsSun.w);"));
		// The second reads the starts the first writes its answers over: it is sent first, and the first waits for it. Only
		// where there are mirrored or bounced rays to send. The sun's maps and the late rays go with the first.
		String java = spaced(readJava("trace/TracedSun.java"));
		int second = java.indexOf("ComputePipeline second = pipeline(PART_SECOND, variant);"), waits = java.indexOf(
			"vkCmdPipelineBarrier(commandBuffer, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, 0, null, null, null);"),
			first = java.indexOf("vkCmdBindPipeline(commandBuffer, VK_PIPELINE_BIND_POINT_COMPUTE, frameRays.handle());");
		assertTrue(second > 0 && second < waits && waits < first, "the second part, then a wait, then the first");
		assertTrue(java.contains("if (several && mirrorLight != null && ((int) mirrorLight[10] & 3) != 0) {"));
		assertTrue(java.contains("ComputePipeline frameRays = pipeline(several ? PART_FIRST : PART_WHOLE, variant);"));
		assertTrue(java.contains("ComputePipeline lateRays = pipeline(inSeveralParts() ? PART_FIRST : PART_WHOLE);"));
	}

	@Test
	void theTracersShaderBindsExactlyWhatItsDescriptorSetIsMadeWith() {
		List<DescriptorBinding> read = new ArrayList<>(tracer(false).bindings), made = new ArrayList<>(TracedSun.BINDINGS);
		read.sort(Comparator.comparingInt(DescriptorBinding::binding));
		made.sort(Comparator.comparingInt(DescriptorBinding::binding));
		assertEquals(made, read);
	}

	@Test
	void thePushConstantsAreWhereTraceWritesThemAndAsLongAsThePipelineSays() throws ReflectiveOperationException {
		Spirv spirv = tracer(false);
		Map<String, Integer> offsets = spirv.memberOffsets(spirv.pushConstantBlock());
		// trace(): the light's direction and the frame at 0, the four whole numbers at 16, then the sun's light, the sky
		// overhead and the horizon, each four floats; then what lava met by a mirrored ray is drawn by (putLava, at LAVA_AT):
		// the camera's block and the look, and its place in the block and the time
		assertEquals(Map.of("towardsSun", 0, "bases", 16, "sunLight", 32, "overhead", 48, "horizon", 64, "lavaCamera", 80, "lavaPlace", 96), offsets);
		assertEquals(80, constant("LAVA_AT"));
		assertEquals(constant("PUSH_BYTES"), 96 + 16, "the push constants' size the pipeline is made with is the block's");
	}

	/**
	 * The parts spinning fast (LMP20, -Daetheris.blurredSpinners): with the switch off, as by default, the ray shader is as
	 * it was, with nothing of them in it (so the one shipped); with it on (TracedSun.withSpinners) it compiles for every
	 * part and variant, the cylinders' address and count follow the push constants' last at SPINNERS_AT (the block 128
	 * bytes long, as the pipeline is then made), and the sun's and the lamps' rays ask the cylinders; the cylinder's
	 * arithmetic is SpinningParts.span's, line for line.
	 */
	@Test
	void thePartsSpinningFastArePutInOnlyWithTheirSwitch() throws ReflectiveOperationException {
		assertFalse(com.comedymonkey.aetheris.terrain.SpinningParts.ON, "off unless -Daetheris.blurredSpinners=true");
		for (int part = 0; part < TracedSun.PARTS; part++)
			for (int variant = 0; variant < TracedSun.VARIANTS; variant++)
				assertFalse(TracedSun.shaderSource(part, variant, false).contains("spinner"), "nothing of them with the switch off");
		assertEquals(112, constant("SPINNERS_AT"));
		for (int part = 0; part < TracedSun.PARTS; part++)
			for (int variant = 0; variant < TracedSun.VARIANTS; variant++) {
				String with = TracedSun.withSpinners(TracedSun.shaderSource(part, variant, false));
				ByteBuffer compiled = VulkanShaderCompiler.compileCompute("traced light, with the parts spinning fast", with);
				try {
					Spirv spirv = new Spirv(compiled);
					assertEquals(112, spirv.memberOffsets(spirv.pushConstantBlock()).get("spinners"), "after the push constants' last");
				} finally {
					MemoryUtil.memFree(compiled);
				}
				assertTrue(with.contains("\tif (spinnerStops(place, towards, 1024.0, dot(towards, vec3(17.0, 31.0, 47.0)))) {"), "the sun's rays ask them");
				assertTrue(with.contains("\tif (!stopped && reach > 0.01 && spinnerStops(from, along, reach, float(i) * 3.7 + turn))"), "and the lamps'");
			}
		String glsl = VulkanShaderFiles.read("traced_light_spinners.glsl");
		for (String line : List.of("float startHeight = dot(off, axis), wayHeight = dot(along, axis);",
			"float a = dot(wayAcross, wayAcross), b = dot(offAcross, wayAcross), c = dot(offAcross, offAcross) - radius * radius;",
			"float d = b * b - a * c;", "span = vec2(-b - root, -b + root) / a;", "float one = (low - startHeight) / wayHeight, other = (high - startHeight) / wayHeight;",
			"span = vec2(max(span.x, min(one, other)), min(span.y, max(one, other)));", "if (span.x <= span.y && span.x > 0.0 && span.x < reach"))
			assertTrue(glsl.contains(line), line);
		// three vec4 a cylinder, as SpinningParts puts them down
		assertEquals(48, com.comedymonkey.aetheris.terrain.SpinningParts.PROXY_BYTES);
		assertTrue(glsl.contains("vec4 axisRadius = parts.spinner[k * 3], pivotCoverage = parts.spinner[k * 3 + 1], reaches = parts.spinner[k * 3 + 2];"));
	}

	/**
	 * Opacity micromaps (LMP7, RT-A6; on where the card builds them, -Daetheris.opacityMicromaps=false for off): without
	 * them the ray shader is as it was, with nothing of them in it; with them (TracedSun.withMicromaps) it compiles for every
	 * part and variant, and only the one query with a stretch where quads with holes are passed asks of every face, and
	 * then counts a face that is not a quad with holes wherever it is met.
	 */
	@Test
	void opacityMicromapsChangeTheRayShaderOnlyWhereTheyAreUsed() {
		assertTrue(OpacityMicromaps.ON, "on unless -Daetheris.opacityMicromaps=false");
		for (int part = 0; part < TracedSun.PARTS; part++)
			for (int variant = 0; variant < TracedSun.VARIANTS; variant++) {
				String without = TracedSun.shaderSource(part, variant, false);
				assertFalse(without.contains("holedCandidate") || without.contains("micromap"), "nothing of them with the switch off");
				String with = TracedSun.withMicromaps(without);
				ByteBuffer compiled = VulkanShaderCompiler.compileCompute("traced light, with opacity micromaps", with);
				MemoryUtil.memFree(compiled);
				assertTrue(with.contains("\t\t| (holesCountFrom > queryFrom ? gl_RayFlagsNoOpaqueEXT : 0u), mask, from, queryFrom,\n"));
				assertTrue(with.contains("\t\t\tif ((rayQueryGetIntersectionTEXT(query, false) >= holesCountFrom || !holedCandidate(query)) && solidThere(query, marks)"));
				// (the rest of the text as it was: the changes are these lines and the new function alone)
				assertEquals(without.lines().count() + 11, with.lines().count());
				// (blockedThrownDown already asks of every face, and tells holed faces apart the same way)
				assertTrue(with.contains("\tbool holed = (entry.w & SHAPE) == 0u && (kind == KIND_HOLED || kind == KIND_TINTS);"));
				assertTrue(with.contains("\treturn (entry.w & SHAPE) == 0u && (kind == KIND_HOLED || kind == KIND_TINTS);"));
			}
	}

	/**
	 * The micromap indices' shader (vk/micromap_indices.comp) compiles with everything filled in; its push constants are
	 * where RayScene.recordMicromapIndices puts them; its variants are OpacityMicromaps.VARIANT; and its rules for the quads the
	 * micromaps cannot answer for are the ray shader's own (marksOf's light of its own, a fluid, gameGlass).
	 */
	@Test
	void theMicromapIndicesShaderIsTheJavasStepForStep() {
		String source = OpacityMicromaps.indexShaderSource();
		assertFalse(source.matches("(?s).*%[A-Z_]+%.*"), "every marked name filled in");
		ByteBuffer compiled = VulkanShaderCompiler.compileCompute("traced light: micromap indices", source);
		try {
			Spirv spirv = new Spirv(compiled);
			assertEquals(Map.of("vertices", 0, "indices", 8, "table", 16, "triangles", 24, "shift", 28, "atlasSize", 32, "tolerance", 40, "probes", 44),
				spirv.memberOffsets(spirv.pushConstantBlock()));
			assertEquals(48, OpacityMicromaps.INDEX_PUSH_BYTES);
		} finally {
			MemoryUtil.memFree(compiled);
		}
		StringBuilder variants = new StringBuilder();
		for (int value : OpacityMicromaps.VARIANT)
			variants.append(value).append(',');
		assertEquals(variants.toString(), find(source, "const int VARIANT\\[64\\] = int\\[64\\]\\(([-0-9,\\s]+)\\);", "the variants").replaceAll("\\s", "") + ",");
		assertTrue(source.contains("if ((flags & 1u) != 0u && block >= 208u && block > sky || (flags & 8u) != 0u || (material & 0xFFF0u) == 16u)"));
		assertTrue(shader.contains("bool own = (flags & 1u) != 0u && block >= 208u && block > sky;"), "the ray shader's light of its own");
		assertTrue(shader.contains("return (flags & 8u) == 0u && (material & 0xFFF0u) == 16u;"), "its game's glass");
		assertTrue(shader.contains("\tif (texel.a > 0.3)\n\t\treturn 1u;"), "what the micromaps class texels by (OpacityMicromaps.SOLID_ALPHA)");
		assertTrue(shader.contains("vec4 texel = texelFetch(atlas, ivec2(place / 65535.0 * vec2(textureSize(atlas, 0))), 0);"), "and where it reads them");
		assertTrue(shader.contains("uvec3 corner = (primitive & 1) == 0 ? uvec3(0u, 1u, 2u) : uvec3(0u, 2u, 3u);"), "a triangle's corners as the indices take them");
		assertTrue(source.contains("uvec3 corner = (triangle & 1u) == 0u ? uvec3(0u, 1u, 2u) : uvec3(0u, 2u, 3u);"));
	}

	@Test
	void theTableAndTheLightsAreReadSixteenBytesAnEntryAsTheyAreWritten() throws ReflectiveOperationException {
		Spirv spirv = tracer(false);
		int tableStride = spirv.arrayStride(spirv.struct("Table"), 0), lightStride = spirv.arrayStride(spirv.struct("Lights"), 0);
		assertEquals(16, tableStride, "a uvec4 an element");
		int perStructure = Integer.parseInt(find(shader, "uint\\(frame\\.bases\\.x \\+ structure\\) \\* (\\d+)u", "the table entries a structure has"));
		assertEquals(constant("TABLE_ENTRY_BYTES"), perStructure * tableStride, "TracedSun's table entry is as many bytes as the shader steps over");
		assertEquals(16, lightStride, "trace() writes each light as four floats");
		assertEquals(4, spirv.arrayStride(spirv.struct("Vertices"), 0), "a vertex is read a word at a time");
		int words = Integer.parseInt(find(shader, "const uint WORDS = (\\d+)u;", "the words in a vertex"));
		assertEquals(TerrainVertex.BYTES, words * 4, "and as many words as mesh.TerrainVertex has bytes");
	}

	@Test
	void theKindsOfGeometryAreNumberedAlikeOnBothSides() throws ReflectiveOperationException {
		assertEquals(constant("KIND_HOLED"), Integer.parseInt(find(shader, "KIND_HOLED = (\\d+)u", "KIND_HOLED")));
		assertEquals(constant("KIND_TINTS"), Integer.parseInt(find(shader, "KIND_TINTS = (\\d+)u", "KIND_TINTS")));
		assertEquals(0, constant("KIND_SOLID"), "solid is what a geometry with no kind written is");
		assertTrue(constant("KIND_TINTS") < 4, "two bits a geometry");
	}

	@Test
	void theVertexFlagsTheShaderSpellsOutAreTheVertexsOwn() throws ReflectiveOperationException, IOException {
		// (the ray shader has no lib/terrain_frame.glsl: it writes the flags it reads as numbers)
		int fluid = TerrainVertex.FLAG_FLUID, cutout = TerrainVertex.FLAG_CUTOUT, lava = TerrainVertex.FLAG_FLUID | TerrainVertex.FLAG_EMITS_WHOLE;
		assertTrue(shader.contains("(flags & " + fluid + "u) == 0u"), "joined glass is not a fluid");
		assertTrue(shader.contains("(flags & " + cutout + "u) != 0u"), "a light's own quads are quads with holes");
		assertTrue(shader.contains("(marks & " + cutout + "u) != 0u"), "clear glass with holes");
		assertTrue(shader.contains("(marks & " + lava + "u) == " + lava + "u"), "a fluid that gives light (lava) stands in no lamp's way");
		// and the engine's own shaders, which have them by name (water.frag reads FLAG_FLUID)
		Matcher flag = Pattern.compile("const uint (FLAG_[A-Z_]+) = (\\d+)u;").matcher(Files.readString(ROOT.resolve("lib/terrain_frame.glsl")));
		int found = 0;
		while (flag.find()) {
			assertEquals(TerrainVertex.class.getField(flag.group(1)).getInt(null), Integer.parseInt(flag.group(2)), flag.group(1));
			found++;
		}
		assertEquals(8, found, "every flag of the vertex's byte");
	}

	@Test
	void sixtyThreeLightsComeBackAsTwentyOneBitsInEachOfThreeNumbersAndTheLightingPassReadsThemSo() throws ReflectiveOperationException, IOException {
		int most = constant("MOST_LIGHTS");
		int perNumber = Integer.parseInt(find(shader, "pixelReaches\\[i / (\\d+)\\]", "the lights a number holds"));
		assertTrue(shader.contains("1u << uint(i % " + perNumber + ")"));
		assertEquals(most, 3 * perNumber, "three numbers (red, green, blue) hold every light asked about");
		assertTrue(1 << perNumber <= 1 << 24, "and each a whole number a 32-bit float holds exactly");
		String lighting = Files.readString(ROOT.resolve("lib/lighting.glsl"));
		assertEquals(most, Integer.parseInt(find(lighting, "if \\(i >= (\\d+)\\)\\s*return 1\\.0;", "the lighting pass's last traced light")));
		assertEquals(perNumber, Integer.parseInt(find(lighting, "int word = i / (\\d+);", "the lighting pass's lights a number")));
		assertEquals(perNumber, Integer.parseInt(find(lighting, "uint bit = uint\\(i % (\\d+)\\);", "the lighting pass's bit")));
		// the bits survive the trip through the float image: every light reaching is the largest number there can be
		float all = (float) ((1 << perNumber) - 1);
		assertEquals((1 << perNumber) - 1, (int) (all + 0.5f), "uvec3(here.rgb + 0.5) gives back every bit");
	}

	@Test
	void theTracerWorksOutATrianglesCornersAsTheIndicesSayThem() {
		// (in the shader, triangle p of a geometry is of quad p / 2, and its corners are these of the quad's four)
		String rule = "\\(primitive & 1\\) == 0 \\? uvec3\\((\\d)u, (\\d)u, (\\d)u\\) : uvec3\\((\\d)u, (\\d)u, (\\d)u\\)";
		Matcher matcher = Pattern.compile(rule).matcher(shader);
		int times = 0;
		while (matcher.find()) {
			int[][] corners = new int[2][3];
			for (int i = 0; i < 6; i++)
				corners[i / 3][i % 3] = Integer.parseInt(matcher.group(i + 1));
			int quads = 3;
			long indices = MemoryUtil.nmemAlloc(quads * 6L * Integer.BYTES);
			try {
				RayScene.quadIndices(indices, quads);
				for (int primitive = 0; primitive < quads * 2; primitive++)
					for (int corner = 0; corner < 3; corner++)
						assertEquals((primitive >> 1) * 4 + corners[primitive & 1][corner], MemoryUtil.memGetInt(indices + (primitive * 3L + corner) * 4),
							"triangle " + primitive + ", corner " + corner);
			} finally {
				MemoryUtil.nmemFree(indices);
			}
			times++;
		}
		assertEquals(2, times, "both places the shader works out corners (a ray's candidate, and what it met) were checked");
	}

	// ---- what goes into one float and comes out again

	@Test
	void aSurfacesDirectionSqueezedByDepthCompIsTakenApartByTheTracerExactly() {
		String depth = file("trace/depth.comp");
		int scale = (int) Float.parseFloat(find(depth, "\\.xy \\* ([0-9.]+) \\+ 0\\.5\\)", "depth.comp's scale"));
		int step = (int) Float.parseFloat(find(depth, "squeezed\\.x \\+ squeezed\\.y \\* ([0-9.]+)\\)", "depth.comp's step"));
		int mask = Integer.parseInt(find(shader, "vec2\\(squeezed & (" + scale + ")u, squeezed >> \\d+ & \\d+u\\) / " + scale + "\\.0", "the tracer's mask for a surface's direction"));
		int shift = Integer.parseInt(find(shader, "vec2\\(squeezed & " + mask + "u, squeezed >> (\\d+) & " + mask + "u\\)", "the tracer's shift"));
		roundTrip(scale, step, mask, shift);
		// and the bit for a rough surface (open item RT28: the tracer's faint lamps, a setting) above the two numbers, under
		// 2 to the 24th: the direction comes back the same with it, and it comes back by itself
		assertTrue(depth.contains("way + (rough ? 1048576.0 : 0.0)"));
		assertTrue(depth.contains("bool rough = material.x >= 0.75 && material.y <= 0.1;"));
		assertTrue(shader.contains("bool rough = (uint(start.w - 1.0 + 0.5) >> 20 & 1u) != 0u;"));
		for (int y = 0; y <= scale; y += 31)
			for (int x = 0; x <= scale; x += 17)
				for (int rough = 0; rough < 2; rough++) {
					float squeezed = 1.0f + x + y * (float) step + rough * 1048576.0f;
					int back = (int) (squeezed - 1.0f + 0.5f);
					assertEquals(x, back & mask);
					assertEquals(y, back >> shift & mask);
					assertEquals(rough, back >> 20 & 1);
				}
	}

	@Test
	void aMirroredRaysDirectionSqueezedByMirrorCompIsTakenApartByTheTracerExactly() {
		String mirror = file("trace/mirror.comp");
		int scale = (int) Float.parseFloat(find(mirror, "\\* 0\\.5 \\+ 0\\.5\\) \\* ([0-9.]+) \\+ 0\\.5\\)", "mirror.comp's scale"));
		int step = (int) Float.parseFloat(find(mirror, "squeezed\\.x \\+ squeezed\\.y \\* ([0-9.]+)\\)", "mirror.comp's step"));
		int mask = Integer.parseInt(find(shader, "vec2\\(squeezed & (" + scale + ")u, squeezed >> \\d+ & \\d+u\\) / " + scale + "\\.0", "the tracer's mask for a mirrored ray"));
		int shift = Integer.parseInt(find(shader, "vec2\\(squeezed & " + mask + "u, squeezed >> (\\d+) & " + mask + "u\\)", "the tracer's shift"));
		roundTrip(scale, step, mask, shift);
	}

	/**
	 * Every pair of numbers 0 to {@code scale}, squeezed as OpenGL does (one more than x plus y times the step, in a
	 * float), comes back as the tracer takes it apart (the float less one, rounded, masked and shifted).
	 */
	private static void roundTrip(int scale, int step, int mask, int shift) {
		assertEquals(1 << shift, step, "the step is the shift");
		assertTrue(step > scale, "x never reaches into y");
		for (int y = 0; y <= scale; y += y < scale - 2 ? 7 : 1)
			for (int x = 0; x <= scale; x++) {
				float squeezed = 1.0f + x + y * (float) step;
				int back = (int) (squeezed - 1.0f + 0.5f);
				assertEquals(x, back & mask, "x of " + x + ", " + y);
				assertEquals(y, back >> shift & mask, "y of " + x + ", " + y);
			}
	}

	@Test
	void theSunsAnswerAndWhatGlassTookFromTheSunAndTheLampsComeBackFromOneFloat() throws IOException {
		// the tracer: how much arrives (quarters, halved) added to the colours taken, as one whole number
		Matcher shifts = Pattern.compile("taken\\.r \\| taken\\.g << (\\d+) \\| taken\\.b << (\\d+) \\| lampTaken\\.r << (\\d+) \\| lampTaken\\.g << (\\d+) \\| lampTaken\\.b << (\\d+)")
			.matcher(shader);
		assertTrue(shifts.find(), "the tracer's packing of the colours taken was not found");
		int[] at = new int[6];
		for (int i = 1; i <= 5; i++)
			at[i] = Integer.parseInt(shifts.group(i));
		int sunMost = Integer.parseInt(find(shader, "\\(1\\.0 - sunTint\\) \\* (\\d+)\\.0 \\+ 0\\.5", "the sun's colour steps"));
		int lampMost = Integer.parseInt(find(shader, "lampTint / lampsCounted : vec3\\(1\\.0\\)\\)\\) \\* (\\d+)\\.0 \\+ 0\\.5", "the lamps' colour steps"));
		// whoever reads the answer, and the divisors each takes the number apart by: the sun's colour is taken out by the
		// pass that steadies it with the shadow (denoise.frag), the lamps' by the lighting pass (resolve.frag)
		String sunReader = Files.readString(ROOT.resolve("trace/denoise.frag")), lampReader = Files.readString(ROOT.resolve("terrain/resolve.frag"));
		int[] divisors = new int[6];
		Matcher divisor = Pattern.compile("floor\\(taken / (\\d+)\\.0\\)").matcher(sunReader);
		for (int i = 1; i <= 2 && divisor.find(); i++)
			divisors[i] = Integer.parseInt(divisor.group(1));
		divisor = Pattern.compile("floor\\(taken / (\\d+)\\.0\\)").matcher(lampReader);
		for (int i = 3; i <= 5 && divisor.find(); i++)
			divisors[i] = Integer.parseInt(divisor.group(1));
		for (int i = 1; i <= 5; i++)
			assertEquals(1 << at[i], divisors[i], "colour " + i + " is read where it was written");
		assertTrue(sunReader.contains("mod(taken, " + (sunMost + 1) + ".0)"), "the sun's red is read as " + (sunMost + 1) + " steps");
		assertTrue(lampReader.contains("mod(floor(taken / " + divisors[3] + ".0), " + (lampMost + 1) + ".0)"), "the lamps' red as " + (lampMost + 1));
		assertTrue(sunReader.contains("fract(answer) * 2.0") && sunReader.contains("floor(answer)"), "the steadying pass reads both parts of the one number");

		// every value at its largest and its smallest, with every amount of sun there can be: nothing is lost in the float
		int[] most = {sunMost, sunMost, sunMost, lampMost, lampMost, lampMost};
		for (int pattern = 0; pattern < 64; pattern++)
			for (int quarters = 0; quarters <= 4; quarters++) {
				int whole = 0;
				for (int i = 0; i < 6; i++)
					whole |= ((pattern >> i & 1) == 1 ? most[i] : 0) << at[i];
				float answer = quarters / 4.0f * 0.5f + whole;
				// denoise.frag: fract(a) * 2; resolve.frag: floor(a), then the colours by the divisors
				float fraction = answer - (float) Math.floor(answer);
				assertEquals(quarters / 4.0f, fraction * 2, "how much sun arrives, with colours " + Integer.toHexString(whole));
				double taken = Math.floor(answer);
				for (int i = 0; i < 6; i++) {
					double read = i == 0 ? taken % (sunMost + 1) : Math.floor(taken / (1 << at[i])) % (i < 3 ? sunMost + 1 : lampMost + 1);
					assertEquals((pattern >> i & 1) == 1 ? most[i] : 0, read, 0, "colour " + i + " of pattern " + pattern + " with " + quarters + " quarters");
				}
			}
	}

	// ---- light bent by glass (open item RT3)

	/** GLSL's refract: the zero vector where the light cannot get through (total internal reflection). */
	private static double[] refract(double[] i, double[] n, double eta) {
		double d = dot(n, i), k = 1 - eta * eta * (1 - d * d);
		if (k < 0)
			return new double[3];
		double s = eta * d + Math.sqrt(k);
		return new double[] {eta * i[0] - s * n[0], eta * i[1] - s * n[1], eta * i[2] - s * n[2]};
	}

	private static double[] reflect(double[] i, double[] n) {
		double d = 2 * dot(n, i);
		return new double[] {i[0] - d * n[0], i[1] - d * n[1], i[2] - d * n[2]};
	}

	private static double dot(double[] a, double[] b) {
		return a[0] * b[0] + a[1] * b[1] + a[2] * b[2];
	}

	private static double[] normalized(double x, double y, double z) {
		double length = Math.sqrt(x * x + y * y + z * z);
		return new double[] {x / length, y / length, z / length};
	}

	/**
	 * The tracer's bendAt, step for step, with its numbers read from the shader: {way, at} changed in place, inside in
	 * {@code inside[0]}; returns what the face lets through.
	 */
	private static final class Bend {
		final double index, offset, straightOn;

		Bend() {
			index = Double.parseDouble(find(shader, "const float GLASS_INDEX = ([0-9.]+);", "the glass's index"));
			offset = Double.parseDouble(find(shader, "at -= facing \\* ([0-9.]+);", "how far past a face a ray is carried"));
			straightOn = Double.parseDouble(find(shader, "return 1\\.0 - \\(([0-9.]+) \\+ [0-9.]+ \\* slant \\* slant \\* slant \\* slant \\* slant\\);", "Schlick's straight-on share"));
		}

		double at(double[] outward, boolean[] inside, double[] way, double[] at) {
			boolean into = dot(way, outward) < 0;
			double[] facing = into ? outward : new double[] {-outward[0], -outward[1], -outward[2]};
			if (into == inside[0]) {
				for (int i = 0; i < 3; i++)
					at[i] -= facing[i] * offset;
				return 1;
			}
			double[] bent = refract(way, facing, inside[0] ? index : 1 / index);
			if (dot(bent, bent) < 1.0e-6) {
				System.arraycopy(reflect(way, facing), 0, way, 0, 3);
				for (int i = 0; i < 3; i++)
					at[i] += facing[i] * offset;
				return 1;
			}
			double air = inside[0] ? -dot(bent, facing) : -dot(way, facing);
			System.arraycopy(normalized(bent[0], bent[1], bent[2]), 0, way, 0, 3);
			inside[0] = into;
			for (int i = 0; i < 3; i++)
				at[i] -= facing[i] * offset;
			double slant = 1 - Math.max(0, Math.min(1, air));
			return 1 - (straightOn + (1 - straightOn) * Math.pow(slant, 5));
		}
	}

	@Test
	void lightThroughASlabOfGlassLeavesGoingTheWayItCameMovedOverByAsMuchAsSnellsLawSays() {
		Bend bend = new Bend();
		assertEquals(0.04, bend.straightOn, 1.0e-9, "Schlick's straight-on share for glass: ((n - 1) / (n + 1))^2 at n = 1.5");
		assertEquals(Math.pow((bend.index - 1) / (bend.index + 1), 2), bend.straightOn, 1.0e-9, "and the index the shader bends by gives it");
		// A slab from y = 0 to y = thick (a block of glass is 1, a pane 2/16), the ray coming down at each angle from
		// straight down to nearly flat; traced from above, as the tracer goes from a place towards the sun (Snell's law
		// is the same either way).
		for (double thick : new double[] {1.0, 2.0 / 16}) {
			for (int degrees = 0; degrees < 89; degrees += 4) {
				double angle = Math.toRadians(degrees);
				double[] way = {Math.sin(angle), -Math.cos(angle), 0}, came = way.clone();
				boolean[] inside = {false};
				// into the top face (pointing up), then out of the bottom (pointing down)
				double[] at = {0, thick, 0};
				double through = bend.at(new double[] {0, 1, 0}, inside, way, at);
				assertTrue(inside[0], "in the glass");
				double down = (at[1]) / -way[1];
				at = new double[] {at[0] + way[0] * down, 0, 0};
				through *= bend.at(new double[] {0, -1, 0}, inside, way, at);
				assertTrue(!inside[0], "out again");
				for (int i = 0; i < 3; i++)
					assertEquals(came[i], way[i], 1.0e-9, "leaves going the way it came, at " + degrees + " degrees");
				// moved over sideways from the straight line by thick sin(i - t) / cos t
				double inGlass = Math.asin(Math.sin(angle) / bend.index);
				double expected = thick * Math.sin(angle - inGlass) / Math.cos(inGlass);
				double straightAt = thick * Math.tan(angle);
				double crossed = straightAt - at[0];
				// (the gap where it reaches the bottom, measured square to the light)
				assertEquals(expected, crossed * Math.cos(angle), 2.5e-3, "moved over by Snell's law at " + degrees + " degrees, " + thick + " thick");
				// what two faces let through: 92% straight on, less as the light comes in more slantwise, never more
				if (degrees == 0)
					assertEquals(0.96 * 0.96, through, 1.0e-9);
				assertTrue(through <= 0.96 * 0.96 + 1.0e-9 && through > 0, "at " + degrees + " degrees: " + through);
			}
		}
	}

	@Test
	void lightIntoABlockOfGlassByOneFaceCannotLeaveByAFaceBesideIt() {
		// (why the tracer may take light that leaves the last glass going another way than it went in as not from the sun:
		// with the index above the square root of two, light that went in by one face of a block meets every face beside
		// it too slantwise to leave, and is turned back, to leave by the face opposite, parallel to the first)
		Bend bend = new Bend();
		assertTrue(bend.index > Math.sqrt(2), "glass's index is above the square root of two");
		for (int a = 0; a < 90; a += 3)
			for (int b = 0; b < 360; b += 10) {
				double tilt = Math.toRadians(a), turn = Math.toRadians(b);
				double[] way = {Math.sin(tilt) * Math.cos(turn), -Math.cos(tilt), Math.sin(tilt) * Math.sin(turn)};
				boolean[] inside = {false};
				double[] at = {0.5, 1, 0.5};
				bend.at(new double[] {0, 1, 0}, inside, way, at);
				// now in the glass: every side face turns it back
				for (double[] side : new double[][] {{1, 0, 0}, {-1, 0, 0}, {0, 0, 1}, {0, 0, -1}}) {
					if (dot(way, side) <= 0)
						continue;
					double[] inner = way.clone();
					boolean[] stillInside = {true};
					bend.at(side, stillInside, inner, at.clone());
					assertTrue(stillInside[0], "turned back by the side " + java.util.Arrays.toString(side) + " at " + a + ", " + b);
					assertTrue(dot(inner, side) < 0, "and going back in");
				}
			}
	}

	@Test
	void aFaceMetFromTheSideItWasNotExpectedIsPassedStraight() {
		// two blocks of different glass back to back: out of one, and the other's face, in the same plane, passed edge on
		Bend bend = new Bend();
		double[] way = normalized(0.4, -1, 0.1), came = way.clone(), at = {0, 0, 0};
		boolean[] inside = {false};
		assertEquals(1, bend.at(new double[] {0, -1, 0}, inside, way, at), 0, "going out of glass it is not in");
		assertFalse(inside[0]);
		for (int i = 0; i < 3; i++)
			assertEquals(came[i], way[i], 0);
		assertTrue(at[1] < 0, "carried past the face");
	}

	@Test
	void bentLightIsAskedForByAModeOfItsOwnAndOnlyRaysThatMetGlassAreTracedAgain() throws ReflectiveOperationException {
		int bent = constant("MODE_BENT");
		assertEquals(bent, Integer.parseInt(find(shader, "MODE_BENT = (\\d+)", "MODE_BENT")));
		assertEquals(1, Integer.bitCount(bent));
		assertEquals(0, bent & (1 | 2 | constant("MODE_LATE") | constant("MODE_MAPS")), "a bit of its own beside mirrored, bounced, late and maps");
		// both the frame's and the late rays' dispatches carry it; the maps', which stained glass does not stop, do not
		String java = readJava("trace/TracedSun.java");
		assertTrue(java.contains("(int) mirrorLight[10] : 0) | (bentLight ? MODE_BENT : 0) | SUN_MODES);"), "the frame's rays");
		assertTrue(java.contains("int lateMode = MODE_LATE | (bentLight ? MODE_BENT : 0) | SUN_MODES;") && java.contains("putInt(28, lateMode"), "the late rays");
		// the straight ray first; the bent way only where it met glass, and only with light to be bent
		assertTrue(shader.contains("if (bent && glassMet && !viaGlass) {"));
		assertTrue(spaced(shader).contains("bool bent = (frame.bases.w & MODE_BENT) != 0; trackGlass = bent; glassAhead = reach + 1.0; "
			+ "bool met = meet(from, way, reach, mask, colour, normal, there, marks, far); trackGlass = false; if (!glassMet || !bent) return met;"),
			"meetThroughGlass is meet without glass or bending");
		// what is mirrored and bounced is seen through glass as it is
		assertTrue(shader.contains("meetThroughGlass(start.xyz, way, 256.0,") && shader.contains("meetThroughGlass(place, way, 48.0,"));
		// light that leaves the glass going another way than it went in is not the sun's
		assertTrue(shader.contains("return dot(way, towards) > 0.9999 ? 1.0 : 0.0;"));
	}

	@Test
	void theSunsDiscIsSampledInASequenceByAModeOfItsOwnAndNotOtherwise() throws ReflectiveOperationException {
		// (review RT-A12) a bit of its own beside the frame's other modes and LampKeeping's MODE_NEAR
		int sequence = constant("MODE_SUN_SEQUENCE");
		assertEquals(sequence, Integer.parseInt(find(shader, "MODE_SUN_SEQUENCE = (\\d+)", "MODE_SUN_SEQUENCE")));
		assertEquals(1, Integer.bitCount(sequence));
		assertEquals(0, sequence & (1 | 2 | constant("MODE_LATE") | constant("MODE_MAPS") | constant("MODE_BENT") | LampKeeping.MODE_NEAR));
		// carried by the frame's and the late rays' dispatches while the switch is on (its default)
		String java = readJava("trace/TracedSun.java");
		assertTrue(java.contains("private static final int SUN_MODES = SUN_DISC_SEQUENCE ? MODE_SUN_SEQUENCE : 0;"));
		assertTrue(java.contains("Boolean.parseBoolean(System.getProperty(\"aetheris.sunDiscSequence\", \"true\"))"));
		// the place's own chance turned by the golden ratio's share of a turn each frame; the fresh chance otherwise
		String arrives = spaced(shader.substring(shader.indexOf("float sunArrives(vec3 place, float grain, uint mask, out vec3 tint) {")));
		assertTrue(arrives.contains("if ((frame.bases.w & MODE_SUN_SEQUENCE) != 0) grain = fract(hash(place * 37.0) + frame.towardsSun.w * 0.618034); float turn = grain * 6.2831853;"));
		// (a pixel's angles over any sixteen frames in a row, standing still, fall in at least twelve different sixteenths of
		// the turn, where sixteen fresh chances fall in ten on average; the frame's number is sent below 256, and the sixteen
		// frames over its return to nought are left out)
		for (int start = 0; start + 16 <= 256; start++) {
			boolean[] seen = new boolean[16];
			int distinct = 0;
			for (int f = start; f < start + 16; f++) {
				double turn = (0.37 + (f & 255) * 0.618034) % 1.0;
				int sixteenth = (int) (turn * 16);
				if (!seen[sixteenth]) {
					seen[sixteenth] = true;
					distinct++;
				}
			}
			assertTrue(distinct >= 12, "frames " + start + " on cover " + distinct + " sixteenths");
		}
	}

	private static String readJava(String path) {
		try {
			return Files.readString(Path.of(System.getProperty("aetheris.mainSources")).resolve("com/comedymonkey/aetheris").resolve(path));
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	/** A constant {@code const uint NAME = <n>u} (among others on the line) in a shader's source. */
	private static int uintConstant(String source, String name) {
		return Integer.parseInt(find(source, "\\b" + name + " = (\\d+)u", name));
	}

	/** Lamp k's bits put into the two numbers as the tracer puts them (the same steps, in Java's 32-bit ints). */
	private static int[] packLamps(int[] entries, int entryBits) {
		int x = 0, y = 0;
		for (int k = 0; k < entries.length; k++) {
			int bit = k * entryBits;
			if (bit < 32)
				x |= entries[k] << bit;
			if (bit + entryBits > 32)
				y |= bit >= 32 ? entries[k] << (bit - 32) : entries[k] >>> (32 - bit);
		}
		return new int[] {x, y};
	}

	/** Lamp k taken out again as lib/lighting.glsl's lampEntry takes it. */
	private static int lampEntry(int x, int y, int k, int entryBits) {
		int bit = k * entryBits;
		int entry = bit < 32 ? x >>> bit : 0;
		if (bit + entryBits > 32)
			entry |= bit >= 32 ? y >>> (bit - 32) : y << (32 - bit);
		return entry & ((1 << entryBits) - 1);
	}

	@Test
	void eachLampsColourThroughGlassIsListedAndTakenApartAsItWasPacked() throws ReflectiveOperationException, IOException {
		// (open item RT18) both sides spell out the same numbers
		String lighting = Files.readString(ROOT.resolve("lib/lighting.glsl")), resolve = Files.readString(ROOT.resolve("terrain/resolve.frag"));
		int listed = uintConstant(shader, "LAMPS_LISTED"), entryBits = uintConstant(shader, "LAMP_ENTRY_BITS"), steps = uintConstant(shader, "LAMP_STEPS"),
			shift = uintConstant(shader, "LAMPS_LISTED_SHIFT");
		for (String name : new String[] {"LAMPS_LISTED", "LAMP_ENTRY_BITS", "LAMP_STEPS", "LAMPS_LISTED_SHIFT"})
			assertEquals(uintConstant(shader, name), uintConstant(lighting, name), name + " is the same on both sides");
		// the lamp's number, then three colours of as many bits as their steps need, fill an entry; the entries fit the image's sixty-four bits
		int stepBits = 32 - Integer.numberOfLeadingZeros(steps);
		assertEquals((1 << stepBits) - 1, steps, "the steps fill their bits");
		assertTrue(1 << 6 >= constant("MOST_LIGHTS"), "six bits name every light traced");
		assertEquals(6 + 3 * stepBits, entryBits);
		assertTrue(listed * entryBits <= 64, "every entry in the two 32-bit numbers");
		Matcher at = Pattern.compile("uint entry = uint\\(i\\) \\| steps\\.r << (\\d+) \\| steps\\.g << (\\d+) \\| steps\\.b << (\\d+);").matcher(shader);
		assertTrue(at.find(), "the tracer's entry");
		int[] colourAt = {Integer.parseInt(at.group(1)), Integer.parseInt(at.group(2)), Integer.parseInt(at.group(3))};
		assertEquals(List.of(6, 6 + stepBits, 6 + 2 * stepBits), List.of(colourAt[0], colourAt[1], colourAt[2]));
		String taken = "entry >> " + colourAt[0] + " & " + steps + "u, entry >> " + colourAt[1] + " & " + steps + "u, entry >> " + colourAt[2] + " & " + steps + "u";
		assertTrue(lighting.contains(taken), "the lighting takes the colours from where the tracer put them");
		assertTrue(shader.contains(taken.replace("entry", "dropped")), "and so does the tracer, for a lamp it does not keep");
		assertTrue(lighting.contains("(entry & 63u) == uint(i)"), "the lamp's number in the low six bits");
		// how many are listed rides in red above its twenty-one lights, and still comes back exactly from the float
		int perNumber = Integer.parseInt(find(shader, "pixelReaches\\[i / (\\d+)\\]", "the lights a number holds"));
		assertEquals(perNumber, shift, "just above red's lights");
		assertTrue(shader.contains("reaches.r |= listedCount << LAMPS_LISTED_SHIFT;"));
		assertTrue(resolve.contains("tracedLampsListed = min(tracedLights.r >> LAMPS_LISTED_SHIFT, LAMPS_LISTED);"));
		int countBits = 32 - Integer.numberOfLeadingZeros(listed);
		assertTrue(shift + countBits <= 24, "a whole number a 32-bit float holds exactly");
		for (int count = 0; count <= listed; count++) {
			int red = (1 << perNumber) - 1 | count << shift;
			int back = (int) ((float) red + 0.5f);
			assertEquals(count, Math.min(back >>> shift, listed), "the count of " + count);
			assertEquals((1 << perNumber) - 1, back & (1 << perNumber) - 1, "and every light's bit beside it");
		}
		// the packing and the taking apart, step for step as the two shaders have them
		assertTrue(shader.contains("words.x |= listed[k] << bit;") && shader.contains("words.y |= bit >= 32u ? listed[k] << (bit - 32u) : listed[k] >> (32u - bit);"));
		assertTrue(lighting.contains("uint entry = bit < 32u ? words.x >> bit : 0u;") && lighting.contains("entry |= bit >= 32u ? words.y >> (bit - 32u) : words.y << (32u - bit);"));
		int mask = (1 << entryBits) - 1;
		int[][] patterns = {{mask, mask, mask}, {0, mask, 0}, {mask, 0, mask}, {0x15555 & mask, 0xAAAAA & mask, 1}, {62 | 31 << 6, 5 | 1 << 16, 0x1F0000 | 17}};
		for (int[] pattern : patterns)
			for (int count = 1; count <= listed; count++) {
				int[] entries = java.util.Arrays.copyOf(pattern, count);
				int[] words = packLamps(entries, entryBits);
				for (int k = 0; k < count; k++)
					assertEquals(entries[k], lampEntry(words[0], words[1], k, entryBits), "lamp " + k + " of " + count + " in " + java.util.Arrays.toString(entries));
			}
		// and the lighting colours each light's own part by its own colour, not every lamp's by one
		assertTrue(lighting.contains("vec3 glass = tracedLightsKnown ? tracedLampColour(i) : vec3(1.0);"));
		assertFalse(lighting.contains("tracedLampTint * tracedLampTint"), "the one colour for all lamps is gone");
	}

	@Test
	void theSunsColourIsSteadiedWithItsShadowAndTheLightingReadsItFromThere() throws IOException {
		// (open item RT4) the lighting pass no longer takes the sun's colour from the raw answer, one hard sample, but from
		// the steadied picture the denoiser writes beside the shadow, at the same pace and held to the same neighbourhood
		String resolve = Files.readString(ROOT.resolve("terrain/resolve.frag")), denoise = Files.readString(ROOT.resolve("trace/denoise.frag"));
		assertTrue(resolve.contains("tracedSunTint = texelFetch(uTracedTintSteady, pixel, 0).rgb;"), "the lighting reads the steadied colour");
		assertFalse(resolve.contains("mod(taken, 16.0)"), "and not the raw answer's");
		assertEquals("0.12", find(denoise, "oSun = mix\\(kept, now, ([0-9.]+)\\);", "the shadow's pace"));
		assertEquals("0.12", find(denoise, "oTint = vec4\\(mix\\(keptTint, tintNow, ([0-9.]+)\\), unsettled\\);", "the colour's pace"), "the colour is gathered at the shadow's pace");
		assertTrue(denoise.contains("keptTint = clamp(keptTint, tintLeast, tintMost);"), "what was kept is held to this frame's neighbourhood: no ghost");
		assertTrue(denoise.contains("layout(location = 1) out vec4 oTint;"), "written beside the shadow, as the renderer's target has it");
		// the tracer sends the two more rays to the disc where the first two disagree on the colour as on the light, so
		// the colour's edge is as wide as the shadow's; and the colour sent back is that of the light that arrives
		assertTrue(shader.contains("if (middle == edge && all(lessThan(abs(middleTint - edgeTint), vec3(0.5 / 15.0)))) {"));
		assertTrue(shader.contains("vec4 weight = vec4(middle, edge, third, fourth) + 0.02;"));
		// the late rays' colour is softened over the same neighbours as their amount
		String late = Files.readString(ROOT.resolve("lib/late_rays.glsl"));
		assertTrue(late.contains("tint = tintSum / tintWeight;"));
	}

	@Test
	void theSunsEdgeRayIsLeftOutOnlyWhereLastFramesAnswersAllAgreedRoundThePixel() throws IOException {
		// (review RT-A5) the steadying marks a pixel settled only where its nine answers agree on wholly lit or wholly dark and
		// on one colour, in the colour's alpha, which the lighting does not read
		String denoise = spaced(Files.readString(ROOT.resolve("trace/denoise.frag")));
		assertTrue(denoise.contains("float unsettled = least == most && (most == 0.0 || most == 1.0) && all(lessThan(tintMost - tintLeast, vec3(0.5 / 15.0))) ? 0.0 : 1.0;"));
		assertTrue(denoise.contains("oSun = 1.0; oTint = vec4(1.0); return;"), "no surface: not settled");
		assertTrue(denoise.contains("oTint = vec4(tintNow, unsettled);") && denoise.contains("oTint = vec4(mix(keptTint, tintNow, 0.12), unsettled);"));
		String resolve = Files.readString(ROOT.resolve("terrain/resolve.frag"));
		assertTrue(resolve.contains("tracedSunTint = texelFetch(uTracedTintSteady, pixel, 0).rgb;"), "the lighting reads the colour alone");
		// the starts are marked where every one of the four by four marks round where the place was last frame says settled,
		// only where last frame is known; with the bit above the rough surface's, under 2 to the 24th
		String depth = spaced(file("trace/depth.comp"));
		assertTrue(depth.contains("if (uCull.w != 1 || uMotionFrame.w < 0.5) return false;"));
		assertTrue(depth.contains("vec4 before = uMotionPrevious * vec4(place + uMotionFrame.xyz, 1.0);"));
		assertTrue(depth.contains("if (corner.x < 0 || corner.y < 0 || corner.x + 3 >= size.x || corner.y + 3 >= size.y) return false;"));
		assertTrue(depth.contains("return max(max(most.x, most.y), max(most.z, most.w)) < 0.5;"));
		assertTrue(depth.contains("way + (rough ? 1048576.0 : 0.0) + (settled ? 2097152.0 : 0.0)"));
		for (int rough = 0; rough < 2; rough++)
			for (int settled = 0; settled < 2; settled++) {
				float squeezed = 1.0f + 1023 + 1023 * 1024.0f + rough * 1048576.0f + settled * 2097152.0f;
				int back = (int) (squeezed - 1.0f + 0.5f);
				assertEquals(1023, back & 1023);
				assertEquals(1023, back >> 10 & 1023);
				assertEquals(rough, back >> 20 & 1);
				assertEquals(settled, back >> 21 & 1);
			}
		// the four readings of two by two cover the four by four from the corner
		assertTrue(depth.contains("textureGather(uSettled, (vec2(corner) + 1.0) * texel, 3)") && depth.contains("textureGather(uSettled, (vec2(corner) + 3.0) * texel, 3)")
			&& depth.contains("textureGather(uSettled, (vec2(corner) + vec2(3.0, 1.0)) * texel, 3)") && depth.contains("textureGather(uSettled, (vec2(corner) + vec2(1.0, 3.0)) * texel, 3)"));
		// the tracer reads the bit for the frame's own rays alone, and then sends the middle ray alone
		String rays = spaced(shader);
		assertTrue(rays.contains("sunSettled = (uint(start.w - 1.0 + 0.5) >> 21 & 1u) != 0u;"));
		assertEquals(1, rays.split("sunSettled = \\(", -1).length - 1, "set in one place, the frame's own pixel");
		int middle = rays.indexOf("float middle = sunRay(place, sun, mask, viaGlass, middleTint);"), settled = rays.indexOf("if (sunSettled) { tint = middleTint; return middle; } float edge = sunRay(");
		assertTrue(middle > 0 && settled > middle && rays.substring(middle, settled).split(";").length == 2, "the middle ray, then nothing but the test");
		// and the renderer gives last frame's steadied colour, telling the pass whether it was made last frame
		String java = spaced(readJava("terrain/FrameRays.java"));
		assertTrue(java.contains("block.sendPass(sunLastFrame ? 1 : 0);"));
		assertTrue(java.contains("new TextureBinding(TextureUnits.TraceDepth.SETTLED, steadyTint[steadyTurn], layerSampler)),"));
		assertTrue(java.contains("boolean sunLastFrame = sunSteadied && SETTLED_SUN_RAYS; sunSteadied = false;"));
		assertTrue(java.contains("Boolean.parseBoolean(System.getProperty(\"aetheris.settledSunRays\", \"true\"))"));
	}

	// ---- the engine's own trace shaders

	@Test
	void theRaysStartsAndTheMirroredRaysAreStoredByComputeShadersThatCompileWithTheBindingsTheRendererGives() {
		// as TerrainRenderer.traceSun dispatches them: the frame's numbers, the depth and normals (and for mirrored rays the
		// material and still water's depth) as textures from 0, and the tracer's image as image 0
		// (and last frame's steadied colour of the sun at 3, whose alpha says where the sun was settled: review RT-A5)
		assertEquals(List.of(texture(0), texture(1), texture(2), texture(3), image(0), uniform(0)), sorted(engineCompute("trace/depth.comp")));
		assertEquals(List.of(texture(0), texture(1), texture(2), texture(3), image(0), uniform(0)), sorted(engineCompute("trace/mirror.comp")));
		// (the bounced light gathered by groups, FrameRays.BOUNCE_TILE: the answers, the depth, what was kept and the normals,
		// into this turn's picture)
		assertEquals(List.of(texture(0), texture(1), texture(2), texture(3), image(0), uniform(0)), sorted(engineCompute("trace/bounce.comp")));
		// (the sun steadied on the shared steadying, FrameRays.STEADY_SUN: the answers, the depth, the shadow and the colour
		// kept, last frame's distance picture; into this turn's shadow and colour, and this frame's distance picture)
		assertEquals(List.of(texture(0), texture(1), texture(2), texture(3), texture(4), image(0), image(1), image(2), uniform(0)),
			sorted(engineCompute("trace/steady_sun.comp")));
	}

	@Test
	void theDenoiseBounceAndWaterShadersCompileWithTheTexturesTheRendererGives() {
		// (the engine draws these with OpenGL, so they are compiled for OpenGL; the bindings are OpenGL's own numbers)
		assertEquals(List.of(0, 1, 2, 3), samplers(fragment("trace/denoise.frag")), "the answer, the depth, and the shadow and the colour kept");
		assertEquals(List.of(0, 1, 2, 3), samplers(fragment("trace/bounce.frag")), "the answers, the depth, what was kept and the normals");
		assertEquals(List.of(), samplers(fragment("trace/water.frag")), "drawn with no textures");
	}

	@Test
	void theLightingPassesThatReadTheTracersAnswersCompile() {
		// (as TerrainRenderer makes them: the lighting pass with the far shadow map, the blended pass, the relight)
		List<Integer> resolve = samplers(fragment("terrain/resolve.frag", Map.of("FAR_SHADOWS", "")));
		assertTrue(resolve.containsAll(List.of(12, 15, 23, 24)), "the answers, the steadied shadow, the lamps' colours and the steadied colour: " + resolve);
		assertFalse(samplers(fragment("terrain/forward.frag")).isEmpty());
		assertFalse(samplers(fragment("foreign/light.frag")).isEmpty());
	}

	@Test
	void theLateRaysStartsAndTheSeeThroughDepthCompileWithTheBindingsTheRendererGives() {
		// as TerrainRenderer.traceLate dispatches it: the frame's depth, the terrain's depth and colour, the see-through
		// depth and the ways its surfaces mirror as textures from 0, the tracer's late image as image 0, and where it says
		// it stored starts as storage buffer 0
		assertEquals(List.of(storage(0), texture(0), texture(1), texture(2), texture(3), texture(4), image(0), uniform(0)), sorted(engineCompute("trace/late.comp")));
		assertEquals(List.of(0, 2, 3), samplers(fragment("trace/seethrough.frag")), "the block atlas, for what forward.frag cuts out, and the normal and specular maps");
	}

	@Test
	void theSunsMapsAreMadeIntoDepthFromOneStorageBufferOfTheMapsSize() {
		List<DescriptorBinding> bindings = fragment("trace/sunmap.frag",
			Map.of("MAP_SIZE", Integer.toString(com.comedymonkey.aetheris.terrain.SunTracer.SUN_MAP_SIZE), "MAP_DEPTH", "512.0"));
		assertEquals(List.of(), samplers(bindings));
		assertEquals(1, bindings.stream().filter(binding -> binding.type() == org.lwjgl.vulkan.VK10.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER && binding.binding() == 0).count(),
			"the traced maps, as storage buffer 0");
	}

	@Test
	void theLateRaysAndTheMapsAreAskedForAndReadAsTheJavaSideHasThem() throws ReflectiveOperationException, IOException {
		// what each dispatch is to do, and what each kind of thing is in, numbered alike on both sides
		assertEquals(constant("MODE_LATE"), Integer.parseInt(find(shader, "MODE_LATE = (\\d+)", "MODE_LATE")));
		assertEquals(constant("MODE_MAPS"), Integer.parseInt(find(shader, "MODE_MAPS = (\\d+)", "MODE_MAPS")));
		int terrain = constant("MASK_TERRAIN"), entities = constant("MASK_ENTITIES"), blockEntities = constant("MASK_BLOCK_ENTITIES"), parts = constant("MASK_PARTS");
		// each kind of thing a bit of its own, all within the eight an instance's mask has
		assertEquals(4, Integer.bitCount(terrain | entities | blockEntities | parts), "four kinds, four bits");
		assertTrue((terrain | entities | blockEntities | parts) < 0x100, "within an instance's mask");
		assertEquals(terrain | entities | blockEntities | parts, Integer.decode(find(shader, "MASK_ALL = (0x[0-9a-fA-F]+)u", "MASK_ALL")));
		assertEquals(terrain | blockEntities | parts, Integer.decode(find(shader, "MASK_NOT_ENTITIES = (0x[0-9a-fA-F]+)u", "MASK_NOT_ENTITIES")));
		// what the game drew over the terrain is shaded by the terrain (moving structures among it) and Flywheel's parts
		assertEquals(terrain | parts, Integer.decode(find(shader, "MASK_DRAWN_OVER = (0x[0-9a-fA-F]+)u", "MASK_DRAWN_OVER")));
		find(shader, "kind == 1u \\? (MASK_DRAWN_OVER) : MASK_ALL", "the late rays from what the game drew");
		assertEquals(terrain, Integer.decode(find(shader, "MASK_TERRAIN = (0x[0-9a-fA-F]+)u", "MASK_TERRAIN")));
		// Flywheel's shapes as the engine reads them back are as many as the tracer's set of them holds
		assertEquals(constant("MOST_SHAPE_QUADS"), com.comedymonkey.aetheris.terrain.ShapeCapture.MOST_QUADS);
		// the maps' views are one mat4 each, two a frame in flight, as trace() writes them; the maps one float a texel
		Spirv spirv = tracer(false);
		assertEquals(64, spirv.arrayStride(spirv.struct("MapViews"), 0));
		assertEquals(4, spirv.arrayStride(spirv.struct("Maps"), 0));
		// the late answer's colours: packed by the tracer as the frame's are, taken apart by lib/late_rays.glsl
		Matcher shifts = Pattern.compile("vec4\\(arrives \\* 0\\.5 \\+ float\\(taken\\.r \\| taken\\.g << (\\d+) \\| taken\\.b << (\\d+)\\)").matcher(shader);
		assertTrue(shifts.find(), "the late rays' packing of the colours was not found");
		String reader = Files.readString(ROOT.resolve("lib/late_rays.glsl"));
		assertTrue(reader.contains("mod(floor(taken / " + (1 << Integer.parseInt(shifts.group(1))) + ".0), 16.0)"), "green read where it was written");
		assertTrue(reader.contains("mod(floor(taken / " + (1 << Integer.parseInt(shifts.group(2))) + ".0), 16.0)"), "blue read where it was written");
	}

	@Test
	void aSmoothSeeThroughSurfacesMirroredLateRayIsCarriedSentAndReadAsBothSidesHaveIt() throws ReflectiveOperationException, IOException {
		// its modes: bits of their own beside the frame's others and LampKeeping's, numbered alike on both sides
		int mirrors = constant("MODE_LATE_MIRRORS"), split = constant("MODE_LATE_SPLIT");
		assertEquals(mirrors, Integer.parseInt(find(shader, "MODE_LATE_MIRRORS = (\\d+)", "MODE_LATE_MIRRORS")));
		assertEquals(split, Integer.parseInt(find(shader, "MODE_LATE_SPLIT = (\\d+)", "MODE_LATE_SPLIT")));
		int others = 1 | 2 | constant("MODE_LATE") | constant("MODE_MAPS") | constant("MODE_BENT") | constant("MODE_SUN_SEQUENCE") | LampKeeping.MODE_NEAR;
		assertEquals(1, Integer.bitCount(mirrors));
		assertEquals(1, Integer.bitCount(split));
		assertEquals(0, (mirrors | split) & others);
		assertEquals(0, mirrors & split);
		// The way is squeezed by trace/seethrough.frag as trace/mirror.comp squeezes it, carried by trace/late.comp above the
		// kind as three times that, and taken apart by the tracer: every way comes back, with its kind, under 2 to the 24th.
		String seeThrough = spaced(Files.readString(ROOT.resolve("trace/seethrough.frag"))), late = spaced(Files.readString(ROOT.resolve("trace/late.comp")));
		assertTrue(seeThrough.contains("vec2 squeezed = floor((packNormal(way) * 0.5 + 0.5) * 2047.0 + 0.5); oMirror = 1.0 + squeezed.x + squeezed.y * 2048.0;"));
		assertTrue(spaced(file("trace/mirror.comp")).contains("vec2 squeezed = floor((packNormal(way) * 0.5 + 0.5) * 2047.0 + 0.5);"));
		assertTrue(late.contains("float carried = 2.0; if ((uCull.w & 2) != 0 && length(start) <= 220.0) carried += 3.0 * texelFetch(uMirrorWays, texel, 0).r; "
			+ "imageStore(uTarget, texel, vec4(start, carried));"));
		assertTrue(late.contains("if ((uCull.w & 1) != 0 && frame < 1.0 && frame < terrain - 3.0e-7) {"), "what others drew, by its own bit");
		String rays = spaced(shader);
		assertTrue(rays.contains("uint code = uint(start.w), kind = code % 3u, mirroredWay = code / 3u;"));
		for (int y = 0; y <= 2047; y += y < 2040 ? 13 : 1)
			for (int x = 0; x <= 2047; x += x < 2040 ? 11 : 1) {
				float way = 1.0f + x + y * 2048.0f;
				float carried = 2.0f + 3.0f * way;
				assertTrue(carried < (1 << 24), "a whole number a float holds exactly");
				int code = (int) carried;
				assertEquals(2, code % 3);
				assertEquals(x + y * 2048, code / 3 - 1);
			}
		// the kinds alone come back as they were
		for (int kind = 0; kind <= 2; kind++) {
			assertEquals(kind, (int) (float) kind % 3);
			assertEquals(0, (int) (float) kind / 3);
		}
		// Sent only by a dispatch with the mode, never by the part that sends the sun's and the lamps' rays; split between two
		// dispatches that each take their own pixels, or by the whole in one where the frame's rays go in one.
		assertTrue(rays.contains("if ((frame.bases.w & MODE_LATE_SPLIT) != 0 && (mirroredWay != 0u) != mirrors) return;"));
		assertTrue(rays.contains("if (PART != 1 && mirrors && mirroredWay != 0u) seen = lateMirrored(start.xyz, mirroredWay - 1u);"));
		String java = spaced(readJava("trace/TracedSun.java"));
		assertTrue(java.contains("putInt(28, lateMode | (mirrors ? (several ? MODE_LATE_SPLIT : MODE_LATE_MIRRORS) : 0));"));
		int first = java.indexOf("ComputePipeline lateRays = pipeline(inSeveralParts() ? PART_FIRST : PART_WHOLE);"), second = java.indexOf("ComputePipeline lateMirrored = pipeline(PART_WHOLE);");
		int fill = java.indexOf("vkCmdFillBuffer(commandBuffer, lateGroupsMemory.handle(), 0, LATE_GROUPS_BYTES, 0);");
		assertTrue(first > 0 && second > first && fill > second, "both read the count of groups before it is put back to nothing");
		assertTrue(java.contains("push.putInt(28, lateMode | MODE_LATE_MIRRORS | MODE_LATE_SPLIT);"));
		// lit as the frame's mirrored rays are, by the light trace() was given for them
		assertTrue(java.contains("push.putFloat(32 + (i / 3) * 16 + (i % 3) * 4, lateLight[i]);") && java.contains("push.putFloat(44, lateLight[9]);"));
		assertTrue(java.contains("lateLightKnown = mirrorLight != null && ((int) mirrorLight[10] & 1) != 0;"));
		// started off the surface on the side it was seen from, as trace/mirror.comp lifts its starts
		assertTrue(spaced(file("trace/mirror.comp")).contains("place + normal * (0.02 + away * 0.002)"));
		assertTrue(rays.contains("mirroredLight(vec4(start + facing * (0.02 + away * 0.002), 1.0), way, back)"));
		// The answer: packed by the tracer, taken apart by lib/late_rays.glsl, near enough at every brightness.
		assertTrue(rays.contains("uvec2 redGreen = uvec2(sqrt(clamp(back.rg / (1.0 + back.rg), 0.0, 1.0)) * 4095.0 + 0.5); "
			+ "return vec2(float(redGreen.x | redGreen.y << 12), 2.0 + back.b);"));
		assertTrue(rays.contains("return vec2(0.0, 1.0);"), "1 where the ray went off into the sky");
		String reader = spaced(Files.readString(ROOT.resolve("lib/late_rays.glsl")));
		assertTrue(reader.contains("if (here.w < 1.5) return false; uint redGreen = uint(here.z); "
			+ "vec2 kept = min(vec2(redGreen & 4095u, redGreen >> 12 & 4095u) / 4095.0, vec2(4094.0 / 4095.0)); "
			+ "kept *= kept; light = vec3(kept / (1.0 - kept), max(here.w - 2.0, 0.0)); return true;"));
		for (double light = 0.0; light < 40.0; light = light < 0.01 ? light + 0.0005 : light * 1.07) {
			float[] packed = lateAnswer((float) light, (float) (light * 0.5), 0.3f);
			assertTrue(packed[0] < (1 << 24));
			float[] back = lateLight(packed);
			assertEquals(light, back[0], Math.max(0.02 * light, 2.0e-4), "red of " + light);
			assertEquals(light * 0.5, back[1], Math.max(0.02 * light * 0.5, 2.0e-4), "green of " + light * 0.5);
			assertEquals(0.3, back[2], 1.0e-6, "blue as it was");
		}
		// the blended pass reads it only at the nearest see-through surface, at its own pixel, and not for water
		String forward = spaced(Files.readString(ROOT.resolve("terrain/forward.frag")));
		assertTrue(forward.contains("nearestSeeThrough = abs(distanceAhead(place, texelFetch(uSeeThrough, pixel, 0).r) - ahead) < 0.002 + 0.0005 * ahead; if (nearestSeeThrough) {"));
		assertTrue(forward.contains("} else if (!fluid && nearestSeeThrough) {"));
		assertTrue(forward.contains("if (lateMirror(uLateRays, ivec2(gl_FragCoord.xy), traced)) { seen = vec4(traced, 1.0); rayFound = true; }"));
		// and the switch: the setting Glass Reflections, on by default, with -Daetheris.glassMirrors=false still holding it off
		assertTrue(com.comedymonkey.aetheris.integration.AetherisConfig.GLASS_MIRRORS.getDefault(), "on by default");
		assertTrue(readJava("terrain/GlassMirrors.java").contains("HELD_OFF = \"false\".equals(System.getProperty(\"aetheris.glassMirrors\"));"));
		assertTrue(spaced(readJava("terrain/FrameRays.java")).contains("boolean mirrors = GlassMirrors.on() && tracedMirror != null && (blended || structuresSeeThrough);"));
	}

	/** The late answer's z and w for a light that was found, in floats, as the tracer's lateMirrored packs them. */
	private static float[] lateAnswer(float red, float green, float blue) {
		int r = (int) ((float) Math.sqrt(Math.min(Math.max(red / (1.0f + red), 0.0f), 1.0f)) * 4095.0f + 0.5f);
		int g = (int) ((float) Math.sqrt(Math.min(Math.max(green / (1.0f + green), 0.0f), 1.0f)) * 4095.0f + 0.5f);
		return new float[] {(float) (r | g << 12), 2.0f + blue};
	}

	/** The light taken out of the late answer's z and w as lib/late_rays.glsl's lateMirror takes it. */
	private static float[] lateLight(float[] packed) {
		int redGreen = (int) packed[0];
		float r = Math.min((redGreen & 4095) / 4095.0f, 4094.0f / 4095.0f), g = Math.min((redGreen >> 12 & 4095) / 4095.0f, 4094.0f / 4095.0f);
		r *= r;
		g *= g;
		return new float[] {r / (1.0f - r), g / (1.0f - g), Math.max(packed[1] - 2.0f, 0.0f)};
	}

	@Test
	void mirroredRaysMeetEverythingWithALookAndBouncedLightTheTerrainAlone() throws ReflectiveOperationException {
		int terrain = constant("MASK_TERRAIN"), entities = constant("MASK_ENTITIES"), blockEntities = constant("MASK_BLOCK_ENTITIES"), parts = constant("MASK_PARTS");
		int mirroredOnly = constant("MASK_MIRRORED_ONLY");
		// entities given only to be seen in mirrors are in a bit of their own, which no ray that asks whether light is
		// stopped asks for
		assertEquals(1, Integer.bitCount(mirroredOnly));
		assertEquals(0, mirroredOnly & (terrain | entities | blockEntities | parts));
		assertTrue(mirroredOnly < 0x100, "within an instance's mask");
		int all = Integer.decode(find(shader, "MASK_ALL = (0x[0-9a-fA-F]+)u", "MASK_ALL"));
		assertEquals(0, all & mirroredOnly, "no shadow ray meets what is only to be mirrored");
		assertEquals(terrain | entities | blockEntities | parts | mirroredOnly, Integer.decode(find(shader, "MASK_MIRRORED = (0x[0-9a-fA-F]+)u", "MASK_MIRRORED")));
		// who asks for what: mirrored rays everything, bounced light the terrain (its colour is in its vertices)
		find(shader, "meetThroughGlass\\(start\\.xyz, way, 256\\.0, (MASK_MIRRORED),", "the mirrored rays' mask");
		// (and seen through glass, both meetings ask with the mask they were given)
		assertEquals(2, shader.split("= meet\\((from, way, reach|at, along, reach - gone), mask,", -1).length - 1, "meetThroughGlass passes its mask on");
		find(shader, "meetThroughGlass\\(place, way, 48\\.0, (MASK_TERRAIN),", "the bounced rays' mask");
		// and a set of shapes is told from a structure by the mark its entry has, the same on both sides
		assertEquals(constant("SHAPE_ENTRY"), (int) Long.parseLong(find(shader, "const uint SHAPE = 0x([0-9a-fA-F]+)u;", "SHAPE"), 16));
	}

	@Test
	void aShapesLookIsTakenApartAsShapeLooksPutsItTogether() {
		Spirv spirv = tracer(false);
		assertEquals(4, spirv.arrayStride(spirv.struct("Looks"), 0), "read a word at a time");
		int perQuad = Integer.parseInt(find(shader, "look = looks\\.look\\[quad \\* (\\d+)u\\];", "the words a quad's look has"));
		assertEquals(ShapeLooks.BYTES, perQuad * 4, "as many words as ShapeLooks has bytes");
		find(shader, "(facing = looks\\.look\\[quad \\* " + perQuad + "u \\+ 1u\\];)", "the facing, the second word");
		// colour: a byte each from the bottom, made linear as the terrain's is
		find(shader, "(colour = pow\\(vec3\\(look & 255u, look >> 8 & 255u, look >> 16 & 255u\\) / 255\\.0, vec3\\(2\\.2\\)\\);)", "the colour");
		// light: block light the low four bits of the top byte, sky light the high four, as three bits for marks' places
		find(shader, "(\\(look >> 24 & 15u\\) >> 1 << 10 \\| \\(look >> 28 & 15u\\) >> 1 << 13)", "the light levels");
		int block = ShapeLooks.colour(0, 0, 0, 13, 0), sky = ShapeLooks.colour(0, 0, 0, 0, 9);
		assertEquals(13, block >>> 24 & 15);
		assertEquals(9, sky >>> 28 & 15);
		// and the terrain's marks hold light levels at the same places, three bits each (marksOf)
		find(shader, "(\\(block >> 5\\) << 10 \\| \\(sky >> 5\\) << 13)", "the terrain's marks' light levels");
		// facing: two numbers of sixteen bits, -1 to 1 over 0 to 65535, through the same unpackNormal as directions from OpenGL
		find(shader, "(unpackNormal\\(vec2\\(facing & 65535u, facing >> 16\\) / 65535\\.0 \\* 2\\.0 - 1\\.0\\))", "the facing");
		find(shader, "(vec3 n = vec3\\(encoded, 1\\.0 - abs\\(encoded\\.x\\) - abs\\(encoded\\.y\\)\\);)", "unpackNormal");
		// (unpackNormal as the shader has it, against the packing's own inverse, for a direction with z above and below 0)
		for (float[] direction : new float[][] {{0.3f, -0.8f, 0.52f}, {-0.6f, 0.2f, -0.77f}}) {
			int word = ShapeLooks.facing(direction[0], direction[1], direction[2]);
			float u = (word & 0xFFFF) / 65535f * 2 - 1, v = (word >>> 16) / 65535f * 2 - 1;
			float x = u, y = v, z = 1 - Math.abs(u) - Math.abs(v);
			if (z < 0) {
				x = (1 - Math.abs(v)) * (u >= 0 ? 1 : -1);
				y = (1 - Math.abs(u)) * (v >= 0 ? 1 : -1);
			}
			float length = (float) Math.sqrt(x * x + y * y + z * z);
			float[] back = ShapeLooks.unpackFacing(word);
			assertEquals(back[0], x / length, 1e-6);
			assertEquals(back[1], y / length, 1e-6);
			assertEquals(back[2], z / length, 1e-6);
		}
		find(shader, "(n\\.xy = \\(1\\.0 - abs\\(n\\.yx\\)\\) \\* vec2\\(n\\.x >= 0\\.0 \\? 1\\.0 : -1\\.0, n\\.y >= 0\\.0 \\? 1\\.0 : -1\\.0\\);)", "unpackNormal's lower half");
	}

	@Test
	void flywheelsVerticesAreWrittenDownAsCapturedShapesReadsThem() throws IOException {
		// assets/aetheris/flywheel/gbuffer_body.glsl is put together by Flywheel's compiler and cannot be compiled here:
		// its writing is checked as text against CapturedShapes' reading
		String vertex = Files.readString(ROOT.resolveSibling("flywheel").resolve("gbuffer_body.glsl"));
		assertTrue(vertex.contains("uvec4 _aetheris_captured[];"), "four words a vertex");
		assertEquals(16, com.comedymonkey.aetheris.terrain.CapturedShapes.VERTEX_BYTES);
		assertTrue(vertex.contains("uvec4(floatBitsToUint(flw_vertexPos.xyz), look)"), "x, y and z as floats' bits, then the look");
		assertTrue(vertex.contains("packUnorm4x8(vec4(colour, 0.0)) | (light.x | light.y << 4u) << 24u"),
			"red, green and blue a byte each from the bottom, block light then sky light in the top byte");
		// which CapturedShapes reads as ShapeLooks packs it (CapturedShapesTest): the same layout
		int packed = ShapeLooks.colour(1, 0, 0, 5, 9);
		assertEquals(5, packed >>> 24 & 15);
		assertEquals(9, packed >>> 28);
	}

	// ---- the lamps: their light in the air and their traced shadows steadied (docs/phases/14)

	@Test
	void theLampsSteadyingTheLightInTheAirAndTheLightingPassCompileWithTheTexturesTheRendererGives() {
		// as TerrainRenderer.steadyLampShadows dispatches it: where to run as storage buffer 0; the answers, the depth, what
		// was kept, the normals, the grid, the lightmap as textures from 0; this turn's steadied picture as image 0 and the
		// air's answers as image 1. For OpenGL, as the driver compiles it, and with the kinds moved apart as for Vulkan.
		assertEquals(List.of(0, 1, 2, 3, 4, 5), samplers(computeModule("trace/lamps.comp").bindings));
		assertEquals(List.of(storage(0), texture(0), texture(1), texture(2), texture(3), texture(4), texture(5), image(0), image(1), uniform(0)),
			sorted(engineCompute("trace/lamps.comp")));
		// as drawVolumetric: the frame's depth; the terrain's depth, normals and light levels and the rays' answers; the
		// sun's two maps; the lamps' shadow pictures
		assertEquals(List.of(0, 1, 2, 3, 4, 6, 7, 8), samplers(fragment("sky/volumetric.frag")));
		// and the lighting pass, which reads what was steadied at 10 (a unit it did not use)
		List<Integer> resolve = samplers(fragment("terrain/resolve.frag", Map.of("FAR_SHADOWS", "")));
		assertTrue(resolve.contains(10), "the lighting pass reads the steadied lamps at 10: " + resolve);
		assertEquals(resolve.stream().distinct().count(), resolve.size(), "no unit twice");
	}

	@Test
	void theFramesLampNumbersAreWhereTheRendererWritesThem() throws ReflectiveOperationException {
		Spirv spirv = computeModule("trace/lamps.comp");
		Map<String, Integer> offsets = spirv.memberOffsets(spirv.struct("TerrainFrame"));
		assertEquals(field(Class.forName("com.comedymonkey.aetheris.terrain.FrameUniforms"), "LAMPS").getInt(null), offsets.get("uLamps"), "uLamps");
		// (the room it took was the unused view's: what comes after it has not moved)
		assertEquals(2736, offsets.get("uReflection"));
		assertEquals(2816, offsets.get("uEntityShadow"));
		assertEquals(2832, offsets.get("uDepthScale"));
		assertEquals(3248, offsets.get("uMotionFrame"));
		// the far lamps' numbers after all of those, where FarLamps.putUniforms writes them (docs/phases/16-far-lamps.md)
		int far = field(Class.forName("com.comedymonkey.aetheris.terrain.FrameUniforms"), "FAR_LAMPS").getInt(null);
		assertEquals(3264, far);
		assertEquals(far, offsets.get("uFarLamps"));
		assertEquals(far + 16, offsets.get("uFarGrid"));
		assertEquals(far + 32, offsets.get("uFarShape"));
		assertEquals(far + 48, offsets.get("uFarGather"));
		assertEquals(far + 64, offsets.get("uLightPair"));
		assertEquals(far + 320, offsets.get("uLightFade"));
	}

	@Test
	void theLightingPassesReadTheFarLampsAtUnitsNoneOfThemUsesForAnythingElse() {
		// (lib/lighting.glsl declares them itself; the renderer binds them through FarLamps.bind at 17 and 18 for each)
		for (String path : new String[] {"terrain/resolve.frag", "terrain/forward.frag", "foreign/light.frag"}) {
			List<Integer> units = samplers(path.equals("terrain/resolve.frag") ? fragment(path, Map.of("FAR_SHADOWS", "")) : fragment(path));
			assertTrue(units.contains(17) && units.contains(18), path + " reads the far lamps' grid at 17 and their lamps at 18: " + units);
			assertEquals(units.stream().distinct().count(), units.size(), path + ": no unit twice");
		}
		// (the light in the air and the steadying of the lamps' rays do not read them)
		assertFalse(samplers(fragment("sky/volumetric.frag")).contains(17));
	}

	@Test
	void theBlendedPassAndTheRelightReadTheFarShadowMapOnlyWithTheSwitchAndAtAUnitOfTheirOwn() throws IOException {
		// (open item FR3) built as TerrainRenderer.withFarShadows builds them with -Daetheris.farShadowsWaterEntities=true:
		// the blended pass at 15, the relight at 13, each a unit it reads nothing else at; and without, no far map at all
		Map<String, int[]> passes = Map.of("terrain/forward.frag", new int[] {15}, "foreign/light.frag", new int[] {13});
		for (Map.Entry<String, int[]> pass : passes.entrySet()) {
			String path = pass.getKey();
			int unit = pass.getValue()[0];
			List<Integer> without = samplers(fragment(path));
			assertFalse(without.contains(unit), path + " reads nothing at " + unit + " without the switch: " + without);
			for (Map<String, String> defines : List.of(Map.of("FAR_SHADOWS", "", "FAR_SHADOW_UNIT", Integer.toString(unit)),
				Map.of("FAR_SHADOWS", "", "FAR_SHADOW_UNIT", Integer.toString(unit), "FAR_SHADOWS_NEAR", "32"))) {
				List<Integer> with = samplers(fragment(path, defines));
				assertTrue(with.contains(unit), path + " reads the far map at " + unit + ": " + with);
				assertEquals(with.stream().distinct().count(), with.size(), path + ": no unit twice");
				assertEquals(without.size() + 1, with.size(), path + ": the far map is the one texture more");
			}
		}
		String renderer = readJava("terrain/TerrainRenderer.java");
		assertTrue(renderer.contains("Boolean.parseBoolean(System.getProperty(\"aetheris.farShadowsWaterEntities\", \"false\"))"), "off by default");
		// (that the renderer gives the passes these units, TextureUnits.Forward and Foreign's SHADOW_FAR_MAP, is held by
		// terrain.TextureUnitsTest, which builds the passes with them)
	}

	@Test
	void theLampsBitsAreReadWhereTheTracerWritesThemBySteadyingAndByTheAir() throws ReflectiveOperationException {
		int most = constant("MOST_LIGHTS");
		int perNumber = Integer.parseInt(find(shader, "pixelReaches\\[i / (\\d+)\\]", "the lights a number holds"));
		for (String path : new String[] {"trace/lamps.comp", "sky/volumetric.frag"}) {
			String source = file(path);
			assertEquals(perNumber, Integer.parseInt(find(source, "int word = i / (\\d+);", path + ": lights a number")));
			assertEquals(perNumber, Integer.parseInt(find(source, "uint bit = uint\\(i % (\\d+)\\);", path + ": the bit")));
			if (path.equals("trace/lamps.comp"))
				assertTrue(source.contains(".rgb + 0.5)"), path + " rounds the answer back to whole numbers");
		}
		// the air's picture holds the bits as two whole numbers, a number's worth of bits run on after the last (review LMP10)
		assertEquals(0x1FFFFF, (1 << perNumber) - 1, "the air's picture packs this many bits a number");
		assertTrue(file("trace/lamps.comp").contains("return uvec4(bits.x | bits.y << 21u, bits.y >> 11u | bits.z << 10u | (reach.a > 0.5 ? 1u << 31u : 0u), 0u, 0u);"));
		assertTrue(file("sky/volumetric.frag").contains(
			"end.answers = uvec3(kept.x & 0x1FFFFFu, (kept.x >> 21u | kept.y << 11u) & 0x1FFFFFu, kept.y >> 10u & 0x1FFFFFu);"));
		assertTrue(file("sky/volumetric.frag").contains("end.answered = (kept.y >> 31u) != 0u;"));
		assertEquals(most, Integer.parseInt(find(file("trace/lamps.comp"), "if \\(i >= (\\d+) \\|\\|", "the steadying's last traced light")));
		assertEquals(most, Integer.parseInt(find(file("sky/volumetric.frag"), "else if \\(i < (\\d+) &&", "the air's last traced light")));
		// The air takes a surface's answer for a lamp only where the tracer asked: from a surface that faces the lamp, by
		// the same rule (with the way from the lamp to the surface, and the light taken to stand off the surface alike).
		Matcher tracer = Pattern.compile("away >= one\\.w \\|\\| dot\\(normal, to - normal \\* ([0-9.]+)\\) > ([0-9.]+) \\* away").matcher(shader);
		assertTrue(tracer.find(), "the tracer's rule for which surfaces it asks about a lamp was not found");
		assertTrue(shader.contains("vec3 to = place - one.xyz;"), "the tracer's way is from the lamp to the surface");
		String air = file("sky/volumetric.frag");
		assertTrue(air.contains("vec3 to = end.place - lamp.at;"), "the air's way is from the lamp to the surface");
		assertTrue(air.contains("dot(end.normal, to - end.normal * " + tracer.group(1) + ") <= " + tracer.group(2) + " * away"),
			"the air asks the surface where the tracer did, and only there");
	}

	@Test
	void theLampsAreTakenApartAndLitAsDirectBlockLightDoes() throws IOException, ReflectiveOperationException {
		String lighting = Files.readString(ROOT.resolve("lib/lighting.glsl")), lamps = Files.readString(ROOT.resolve("lib/lamps.glsl"));
		// the same text in both, for each rule lib/lamps.glsl copies
		for (String rule : List.of(
			// the marks: a carried light, shadow pictures, the steps, an added light's, a block's
			"uLightColor[i].w > 0.5 && uLightColor[i].w < 1.5", "uLightColor[i].w >= 1.5", "floor(hue.b / 8.0)", "rg / 8.0);",
			"> 127.5", "> 63.5", "> 31.5", "> 15.5", "> 7.5",
			// an added light's way and spread, lava's wavering and a block's lens on one side, from lib/lamp_marks.glsl
			// (lib/lighting.glsl's own lights are taken apart on the CPU, terrain.LampRecords, by these rules too, which
			// LampRecordsTest holds; what it still takes apart itself are the far lamps, farLampsLight, by its lamp's place)
			"lampAddedWay(folded);", "lampAddedSpread(cone);", "1.0 - smoothstep(0.0, 1.0, min(off, spread) / spread)", "lampWavers(",
			"lampAimWay(aim)", "smoothstep(-0.3, 0.15, dot(",
			// how strong, the colour, the facing
			"left * left * left / (1.0 + 0.08 * away * away) * (reach / 15.0)",
			"vec3 own = hue / max(dot(hue, vec3(0.299, 0.587, 0.114)), 0.3);",
			"own = max(mix(vec3(dot(own, vec3(0.299, 0.587, 0.114))), own, 2.2), 0.0);",
			"(dot(normal, toLight) * 0.5 + 0.5 + 0.4) / 1.4", "(max(dot(normal, toLight), 0.0) + 0.4) / 1.4"))
		{
			assertTrue(lighting.contains(rule), "lib/lighting.glsl no longer has: " + rule + " (lib/lamps.glsl copies it; change both)");
			assertTrue(lamps.contains(rule), "lib/lamps.glsl does not have: " + rule);
		}
		// what the marks say is written once, in lib/lamp_marks.glsl, which both include (review SH22)
		String marks = Files.readString(ROOT.resolve("lib/lamp_marks.glsl"));
		for (String rule : List.of("vec2 f = folded / 255.0 * 2.0 - 1.0;", "float under = max(-way.z, 0.0);",
			"way.xy += vec2(way.x >= 0.0 ? -under : under, way.y >= 0.0 ? -under : under);", "return cone / 255.0 * 6.2831853;",
			"vec3 at = vec3(uCameraBlock.xyz & 1023) + uCameraFraction.xyz + place;",
			"float own = at.x * 1.7 + at.z * 2.3 + at.y * 0.9, turn = 6.2831853 * uTime.x / 180.0;",
			"return 0.8 + 0.2 * (0.6 * sin(turn * 67.0 + own) + 0.4 * sin(turn * 151.0 + own * 1.9));",
			"return aim < 1.5 ? vec3(1.0, 0.0, 0.0) : aim < 2.5 ? vec3(-1.0, 0.0, 0.0) : aim < 3.5 ? vec3(0.0, 1.0, 0.0)",
			": aim < 4.5 ? vec3(0.0, -1.0, 0.0) : aim < 5.5 ? vec3(0.0, 0.0, 1.0) : vec3(0.0, 0.0, -1.0);", "return mod(floor(blue / 8.0), 64.0) > 31.5;"))
		{
			assertTrue(marks.contains(rule), "lib/lamp_marks.glsl no longer has: " + rule);
			assertFalse(lighting.contains(rule) || lamps.contains(rule), "written out again: " + rule);
		}
		assertTrue(lighting.contains("#include \"lib/lamp_marks.glsl\"") && lamps.contains("#include \"lib/lamp_marks.glsl\""));
		// with rays, a surface close to a light is lit as if the light stood this far off it, in both
		assertTrue(lighting.contains("normalize(to + normal * (tracedLightsKnown ? 0.6 : 0.35))"));
		assertTrue(lamps.contains("normalize(to + normal * 0.6)"));
		// and the marks are AddedLights' own
		Class<?> added = com.comedymonkey.aetheris.terrain.AddedLights.class;
		assertEquals(8.0, field(added, "STEP").getDouble(null));
		assertEquals(128, field(added, "ADDED").getInt(null));
		assertEquals(1, field(added, "SHADOWLESS").getInt(null));
		assertTrue(lamps.contains("lamp.shadowless = mod(marks, 2.0) > 0.5;"));
		assertTrue(lamps.contains("floor(marks / " + field(added, "CONE").getInt(null) + ".0)"));
		assertEquals(255, field(added, "MOST_CONE").getInt(null));
		assertEquals(255, field(added, "WAY_STEPS").getInt(null));
		// (the air tells an added light from a block's by its blue before taking it apart: 128 marks of 8 and up)
		int addedBlue = (int) (field(added, "ADDED").getInt(null) * field(added, "STEP").getDouble(null));
		assertTrue(file("sky/volumetric.frag").contains("uLightColor[i].b >= " + addedBlue + ".0"), "an added light's blue begins at " + addedBlue);
	}

	@Test
	void theAirReadsTheLampsShadowPicturesAsTheLightingPassDoes() throws IOException {
		String lighting = Files.readString(ROOT.resolve("lib/lighting.glsl")), air = Files.readString(ROOT.resolve("sky/volumetric.frag"));
		String pictures = Files.readString(ROOT.resolve("lib/light_pictures.glsl"));
		// where a point is in the pictures is written once, and both take it from there (review SH22)
		for (String rule : List.of("face = from.x > 0.0 ? 0.0 : 1.0;", "face = from.y > 0.0 ? 2.0 : 3.0;", "face = from.z > 0.0 ? 4.0 : 5.0;",
			"vec3 up = way.y != 0.0 ? vec3(0.0, 0.0, 1.0) : vec3(0.0, 1.0, 0.0);", "vec3 right = cross(up, -way);",
			"float compared = max(along - 0.04 - 0.025 * along, uLightInfo.y);", "float near = uLightInfo.y, far = reach + 1.0;",
			"depth = ((far + near) / (far - near) - 2.0 * far * near / ((far - near) * compared)) * 0.5 + 0.5;",
			"return uLightInfo.zw / vec2(6.0, 8.0);"))
		{
			assertTrue(pictures.contains(rule), "lib/light_pictures.glsl no longer has: " + rule);
			assertFalse(lighting.contains(rule) || air.contains(rule), "written out again: " + rule);
		}
		for (String reader : List.of(lighting, air)) {
			assertTrue(reader.contains("#include \"lib/light_pictures.glsl\""));
			assertTrue(reader.contains(", reach, face, across, depth);") && reader.contains("vec2 squares = lightPictureSquare();"));
			assertTrue(reader.contains("(vec2(face, place) * squares + within) / uLightInfo.zw"), "and the picture's square found the same way");
		}
	}

	@Test
	void theLampsReachKeptAsideForTheAirKeepsTheLampsBitsAlone() throws IOException {
		int perNumber = Integer.parseInt(find(shader, "pixelReaches\\[i / (\\d+)\\]", "the lights a number holds"));
		String kept = file("trace/lamps.comp");
		// the lamps' bits and nothing above them: the tracer's red carries how many lamps glass coloured just above
		// (lib/lighting.glsl, LAMPS_LISTED_SHIFT), which the air must not take for lamps
		assertTrue(kept.contains("const uint LAMP_BITS = (1u << " + perNumber + ") - 1u;"), "the lamps' bits of a number");
		assertTrue(kept.contains("countIn(ones, twos, fours, tileAnswers[one] & uvec3(LAMP_BITS));"), "masked off as they are read");
		// every lamp's bit kept, all twenty-one of each number at once (the counts in bits' places: LampsArithmeticTest)
		assertTrue(kept.contains("uvec3 reach = answered == 0 ? uvec3(LAMP_BITS) : answered <= 2 ? ones | twos | fours : twos | fours;"));
		// at its own pixel of the half-size picture, from the first of the four pixels of the frame it covers and the three
		// beyond it, right and up, as the light in the air reads the surface there (readLineEnd's base)
		assertTrue(kept.contains("imageStore(uAir, pixel >> 1, airPacked(airReach(centre)));"));
		assertTrue(kept.contains("(pixel.x & 1) == 0 && (pixel.y & 1) == 0 && all(lessThan(pixel >> 1, imageSize(uAir)))"));
		assertTrue(kept.contains("int one = centre + (k >> 1) * SPAN + (k & 1);"));
		assertTrue(file("sky/volumetric.frag").contains("ivec2 base = clamp(ivec2(gl_FragCoord.xy) * 2, ivec2(0), max(size - 2, ivec2(0)));"));
		// and at half the frame's size, as the light in the air is drawn
		String renderer = readJava("terrain/FrameRays.java");
		assertTrue(renderer.contains("\"g-buffer/lamps' reach for the air\", Math.max(1, targets.width / 2), Math.max(1, targets.height / 2)"));
		String lighting = Files.readString(ROOT.resolve("lib/lighting.glsl"));
		assertEquals(perNumber, Integer.parseInt(find(lighting, "LAMPS_LISTED_SHIFT = (\\d+)u", "where the count of lamps glass coloured begins")),
			"the count of lamps glass coloured begins just above the lamps' bits");
		// and the air reads one kept answer at its own pixel, at the size it is drawn
		assertTrue(file("sky/volumetric.frag").contains("texelFetch(uLampsForAir, ivec2(gl_FragCoord.xy), 0)"));
	}

	// ---- what the lamps' passes cost (docs/phases/15-cost-of-the-lamps-passes.md)

	@Test
	void theLampsPassIsSentInGroupsOfTheSizeTheRendererCountsAndReadsItsNeighboursAsTheTwoPassesDid() throws IOException {
		String pass = file("trace/lamps.comp");
		int tile = com.comedymonkey.aetheris.terrain.LampReach.TILE;
		assertTrue(pass.contains("layout(local_size_x = " + tile + ", local_size_y = " + tile + ") in;"), "groups of LampReach.TILE each way");
		assertEquals(tile, Integer.parseInt(find(pass, "const int TILE = (\\d+), RING = 2, SPAN = TILE \\+ 2 \\* RING;", "the group's size in the shader")));
		// (two rings round the group: the history's bounds from the 5 by 5 round a pixel, LMP18)
		assertTrue(pass.contains("void sameSurfaceBounds(int centre, float ahead, vec2 facing, inout uvec3 allReach, inout uvec3 someReach) {"));
		assertTrue(pass.contains("sameSurfaceBounds(centre, ahead, facing, allReach, someReach);"));
		// the neighbours on the same surface, by the two passes' own rules: the steadying's (distance and normal) and the
		// air's (distance alone), each against the pixel's own distance ahead
		assertTrue(pass.contains("if (abs(tileAhead[there] - ahead) > 0.05 * ahead + 0.3 || dot(turned, turned) > 0.02)"));
		assertTrue(pass.contains("if (tileDepth[one] < 1.0 && abs(tileAhead[one] - ahead) <= 0.05 * ahead + 0.3) {"));
		// the distance ahead of every pixel by its middle, the same as the tracer starts its rays from (trace/depth.comp)
		assertTrue(pass.contains("tileAhead[k] = distanceAhead((vec2(at) + 0.5) / vec2(size), deep);"));
		assertTrue(pass.contains("vec3 position = placeAt((vec2(pixel) + 0.5) / vec2(size), depth);"));
		assertTrue(file("trace/depth.comp").contains("(vec2(texel) + 0.5) / vec2(size)"));
		// off the frame, its last row or column, as the neighbours were read before
		assertTrue(pass.contains("clamp(corner + ivec2(k % SPAN, k / SPAN) - RING, ivec2(0), last)"));
		// the pixel four, those beside it two, the corners one; the counts of those saying yes, in bits' places
		assertTrue(pass.contains("float counted = 4.0;"));
		assertTrue(spaced(pass).contains("if (dx == 0 || dy == 0) { countIn(besideOnes, besideTwos, besideFours, answers); counted += 2.0; } "
			+ "else { countIn(cornerOnes, cornerTwos, cornerFours, answers); counted += 1.0; }"));
	}

	@Test
	void whereNoLampLightsAnyPixelTheLightingPassReadsNoSteadiedShare() throws IOException {
		// uLamps.z: 1 with this frame's picture bound, 2 when the lamps light no pixel of the screen (the pass was not run)
		String resolve = Files.readString(ROOT.resolve("terrain/resolve.frag"));
		assertTrue(spaced(resolve).contains("if (uLamps.z > 0.5) { if (uLamps.z < 1.5) tracedLampsSteady = texelFetch(uTracedLampsSteady, pixel, 0); } else {"),
			"the picture read only when it is bound; with 2 neither it nor the neighbours' answers");
		String renderer = readJava("terrain/FrameRays.java");
		assertTrue(renderer.contains("lampsSteadied ? 1 : lampsNowhere ? 2 : 0"));
		// (and no other pass reads it)
		for (String path : new String[] {"terrain/forward.frag", "foreign/light.frag", "sky/volumetric.frag", "trace/lamps.comp"})
			assertFalse(file(path).contains("uLamps.z"), path);
	}

	@Test
	void aLampsRayIsAskedInAsFewQueriesAsGiveTheSameAnswers() {
		// (docs/phases/15) quads with holes do not count within the lamp's own block: they count from holesCountFrom along
		// the ray, 0 for every ray but a lamp's
		assertTrue(shader.contains("float holesCountFrom = 0.0;"));
		assertTrue(shader.contains("if (rayQueryGetIntersectionTEXT(query, false) >= holesCountFrom && solidThere(query, marks)"));
		// thrown down: one query from the lamp (docs/phases/15-cost-of-the-frames-rays.md), within the own block the terrain
		// alone and no quad with holes counting, beyond it everything
		String rays = spaced(shader);
		// (where the lamp is kept, docs/phases/15-the-lamps-rays.md, its picture and the grids answer first; -1 where the ray
		// is to be sent whole, as before)
		assertTrue(rays.contains("bool stopped = false; tintSeen = vec3(1.0); float turn = frame.towardsSun.w; // (A pixel certainly beyond the lamp's sphere"));
		assertTrue(rays.contains("if (picture == 1) return; // (the light is taken to be a little ball"));
		assertTrue(rays.contains("if (reach > 0.01) { int kept = picture == -1 ? -1 : keptAnswer(i, one.xyz, from, along, reach, place, turn, own, picture == 0); "
			+ "if (kept >= 0) { stopped = kept == 1; } else { "), "kept first");
		assertTrue(rays.contains("bool down = -along.y >= 0.15 + 0.35 * hash(place * 29.0 + float(i) + 11.0 + turn); if (down) { "
			+ "stopped = blockedThrownDown(from, along, reach, clear, own ? MASK_ALL & ~MASK_PARTS : MASK_ALL) || own && ownMoversBeyond(from, along, reach); "),
			"a ray thrown down (for a light with its own moving parts near it, LMP19, Flywheel's parts only beyond OWN_MOVERS_REACH)");
		// any other: everything, all the way, in one query from the lamp, quads with holes counting from the own block's end;
		// and back to 0 for every ray after
		assertTrue(rays.contains("} else { holesCountFrom = clear; stopped = lampBlocked(from, along, reach, MASK_ALL, own); } } holesCountFrom = 0.0; }"),
			"any other ray");
		// (lampBlocked: for a light not marked, LMP19, the one query it always was)
		assertTrue(rays.contains("bool lampBlocked(vec3 from, vec3 along, float reach, uint mask, bool own) { if (!own) return blocked(from, along, reach, true, false, mask);"));
		// set at its start, for a lamp ray not thrown down and back, and the same in making a lamp's picture (makeNear), whose
		// rays are the lamps' loop's by its two rules
		assertEquals(5, shader.split("holesCountFrom = ", -1).length - 1, "set at its start, for a lamp ray not thrown down, and back; and in makeNear");
		assertTrue(rays.contains("holesCountFrom = clear; if (blocked(from, going, reach, true, false, mask)) stops += 1.0 - downChance; holesCountFrom = 0.0;"));
		assertTrue(rays.contains("if (blockedThrownDown(from, going, reach, clear, mask)) stops += downChance;"));
		// (the picture made without the creatures, RT28's fourth round; for a lamp apart, without any shape)
		assertTrue(rays.contains("uint mask = (kept[keptFrameAt()].lamp[frame.bases.z].ready & ENTRY_APART) != 0u ? MASK_TERRAIN : MASK_NOT_ENTITIES;"));
		// and a creature within the sphere asked of by a ray of its own, by the lamps' loop's rules for the own block
		assertTrue(rays.contains("if ((trust & TRUST_MOVERS) != 0u) { bool down = -along.y >= 0.15 + 0.35 * hash(place * 29.0 + float(i) + 11.0 + turn); "
			+ "float begin = down ? min(0.49 / max(abs(along.x), max(abs(along.y), abs(along.z))), near) : 0.0;"));
		// (only where the ray comes near the box round the creatures there: MOVER_BOX)
		assertTrue(rays.contains("float enters = max(max(nearer.x, nearer.y), max(nearer.z, begin)), leaves = min(min(further.x, further.y), min(further.z, near)); "
			+ "if (enters <= leaves) { queryFrom = begin; "
			+ "uint mask = (kept[at].lamp[i].ready & ENTRY_APART) != 0u ? MASK_SHAPES : MASK_ENTITIES; "
			+ "// (a marked light's own moving parts are not asked of within its sphere, which is all within OWN_MOVERS_REACH) "
			+ "bool met = blocked(from, along, near, true, false, own ? mask & ~MASK_PARTS : mask); "
			+ "queryFrom = 0.0; if (met) return 1; } }"));
		// counted by the chance the lamps' loop gives a ray of counting as thrown down (its slope against 0.15 + 0.35 x a grain)
		assertTrue(rays.contains("float downChance = clamp((-going.y - 0.15) / 0.35, 0.0, 1.0);"));
		assertTrue(rays.contains("bool down = -along.y >= 0.15 + 0.35 * hash("), "the same rule as the lamps' loop");
		// a query begins where it is told: 0 but for a kept lamp's ray asked from where it leaves the lamp's sphere
		assertTrue(rays.contains("float queryFrom = 0.0;") && rays.contains("mask, from, queryFrom, towards, reach);"));
		// (from where the walk came into the first block it could not say was empty, a hundredth before: RT28)
		assertTrue(rays.contains("queryFrom = near + max(until * (reach - near) - 0.01, 0.0); bool stopped = lampBlocked(from, along, reach, MASK_ALL, own); "
			+ "queryFrom = 0.0;"));
		assertEquals(7, shader.split("queryFrom = ", -1).length - 1,
			"declared 0, set for the stretch beyond a lamp's sphere, and back; for a creature's ray; and for a marked light's own moving parts beyond OWN_MOVERS_REACH, and back");
		// (the walk compiled out only by the switch that weighs it, RT28's third round: then every ray the picture did not stop
		// is asked from the sphere, the same answers)
		assertTrue(rays.contains("#if LAMP_WALK float until = clearUntil(from + along * near + shift, from + along * reach + shift); if (until >= 1.0) return 0; #else"));
		assertTrue(rays.contains("float until = 0.0; #endif"), "no walk for a faint lamp, which is asked in turn (review LMP6)");
		assertFalse(rays.contains("if (faint) return 1;"), "nor is a faint lamp taken as stopped");
		assertTrue(shader.contains("#define LAMP_WALK %WALK%"));
		assertEquals(TracedSun.VARIANT_NO_WALK, TracedSun.variant() & TracedSun.VARIANT_NO_WALK, "no walk by default, since the fourth round");
		System.setProperty(LampKeeping.WALK, "true");
		try {
			assertEquals(0, TracedSun.variant() & TracedSun.VARIANT_NO_WALK, "the switch puts it back");
		} finally {
			System.clearProperty(LampKeeping.WALK);
		}
		// the own block's extent, and the grain that says which rays count as thrown down, as the owner's lamps have them
		assertTrue(shader.contains("float reach = far - 0.05, clear = min(reach, 0.49 / max(abs(along.x), max(abs(along.y), abs(along.z))));"));
		assertTrue(shader.contains("bool down = -along.y >= 0.15 + 0.35 * hash(place * 29.0 + float(i) + 11.0 + turn);"));
	}

	/**
	 * The lamps kept (docs/phases/15-the-lamps-rays.md): the keeping shader compiles for Vulkan and binds only what the
	 * tracer's set has; what both shaders are told each frame (KeptFrame) is laid out as LampKeeping writes it, and as long;
	 * the keeping shader's jobs and push constants as LampKeeping.putJob and record write them; the mode that makes a
	 * lamp's picture is a bit of its own; and a picture's texel is read as it is written.
	 */
	@Test
	void theLampsKeptAreReadAsLampKeepingWritesThem() throws ReflectiveOperationException, IOException {
		ByteBuffer module = VulkanShaderCompiler.compileCompute("traced light: lamps kept", LampKeeping.KEEPING_SOURCE);
		Spirv keeping;
		try {
			keeping = new Spirv(module);
		} finally {
			MemoryUtil.memFree(module);
		}
		assertTrue(TracedSun.BINDINGS.containsAll(keeping.bindings), "binds " + keeping.bindings);
		assertTrue(keeping.bindings.contains(new DescriptorBinding(11, org.lwjgl.vulkan.VK10.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)));
		Spirv rays = tracer(false, 1);
		Map<String, Integer> frameLayout = new LinkedHashMap<>();
		frameLayout.put("maps", 0);
		frameLayout.put("grids", 16);
		frameLayout.put("window", 32);
		frameLayout.put("offset", 48);
		// (where the rays tell the CPU what they found, written at 64 by record, and the faint lamps' share at 76; the word at
		// 72 says whether there are the light grid's lists, whose address is at 80, review LMP4; 88 is unused since RT30)
		frameLayout.put("feedback", 64);
		frameLayout.put("cells", 80);
		frameLayout.put("lamp", LampKeeping.LAMP_ENTRIES);
		frameLayout.put("lampAt", LampKeeping.LAMP_PLACES);
		frameLayout.put("state", LampKeeping.STATE_WORDS);
		for (Spirv one : List.of(rays, keeping)) {
			assertEquals(frameLayout, one.memberOffsets(one.struct("KeptFrame")));
			assertEquals(LampKeeping.FRAME_BYTES, one.arrayStride(one.struct("KeptFrames"), 0), "a frame's region as long as LampKeeping steps over");
			assertEquals(Map.of("slot", 0, "ready", 4, "why", 8, "volume", 12), one.memberOffsets(one.struct("KeptLamp")));
		}
		assertEquals(LampKeeping.LAMP_ENTRIES, 96);
		assertEquals(LampKeeping.FRAME_BYTES, 96 + LampKeeping.LAMPS * 32 + LampKeeping.STATES * 4);
		assertTrue(LampKeeping.STATES >= LampKeeping.PLACES);
		assertEquals(constant("MOST_LIGHTS") + 1, LampKeeping.LAMPS, "a light of every frame's region told of");
		assertEquals(Map.of("head", 0, "where", 16, "low", 32, "high", 48, "rows", 64), keeping.memberOffsets(keeping.struct("Job")));
		assertEquals(LampKeeping.JOB_BYTES, keeping.arrayStride(keeping.struct("KeptJobs"), 0));
		assertEquals(Map.of("jobs", 0, "first", 8, "frameAt", 12), keeping.memberOffsets(keeping.pushConstantBlock()));
		// the jobs' rows taken to a vertex as the shader takes them, three floats a row and the place last
		assertTrue(LampKeeping.KEEPING_SOURCE.contains("return vec3(dot(one.rows[0], kept), dot(one.rows[1], kept), dot(one.rows[2], kept));"));
		// the shapes near a lamp hashed from their corners measured from the lamp, which does not move (not from the window's
		// first block, which moves as the camera goes from section to section)
		String keepingText = spaced(LampKeeping.KEEPING_SOURCE);
		assertTrue(keepingText.contains("vec3 c = (k == 0 ? c0 : k == 1 ? c1 : k == 2 ? c2 : c3) - lamp; ivec3 q = ivec3(floor(c * 64.0 + 0.5));"));
		assertTrue(keepingText.contains("} else { atomicAdd(hashes.word[i], quadHash(c0, c1, c2, c3, lamp.xyz)); }"));
		// the mode: a bit no other dispatch of the ray shader has
		int near = LampKeeping.MODE_NEAR;
		for (String other : List.of("MODE_LATE", "MODE_MAPS", "MODE_BENT"))
			assertEquals(0, near & constant(other), other);
		assertEquals(0, near & 3, "nor the mirrored and bounced rays' bits");
		assertTrue(shader.contains("const int MODE_NEAR = " + near + ";"));
		// a texel: of rays side by side, the share stopped in the low sixteen bits; of rays meeting NEAR_MEET out, in the high;
		// all set for not to be believed (no share is more than NEAR_WHOLE, 65534)
		String text = spaced(shader);
		assertTrue(text.contains("const uint NEAR_UNKNOWN = 0xFFFFu; const float NEAR_WHOLE = 65534.0;"));
		assertTrue(text.contains("uvec2 shares = uvec2(stopped * NEAR_WHOLE / float(NEAR_SAMPLES) + 0.5);"));
		assertTrue(text.contains("uint word = glass ? 0xFFFFFFFFu : shares.x | shares.y << 16;"));
		// (one of the four texels round the way, drawn by the weights a blend would give them: review LMP11)
		assertTrue(text.contains("vec2 pick = vec2(hash(vec3(jitter, away) * 173.0), hash(vec3(jitter.yx, away) * 191.0)); "
			+ "ivec2 texel = clamp(ivec2(floor(at + pick)), ivec2(0), ivec2(NEAR_SIZE - 1));"));
		assertTrue(text.contains("uint index = base + uint(texel.y * NEAR_SIZE + texel.x); float meet = clamp(NEAR_MEET / away, 0.0, 1.0); if (keptWide) { "
			+ "uint word = maps.word[index]; if ((word & 0xFFFFu) == NEAR_UNKNOWN) return -1.0; return mix(float(word & 0xFFFFu), float(word >> 16), meet) / NEAR_WHOLE; }"));
		// written and read at the same texel: face by face, row by row
		assertTrue(text.contains("uint index = uint(frame.bases.y) * uint(NEAR_TEXELS) + uint((face * NEAR_SIZE + texel.y) * NEAR_SIZE + texel.x); "
			+ "if (kept[at].cells.w != 0u) {"));
		assertTrue(text.contains("maps.word[index] = word;"));
		// (or by default eight bits a share, two texels to a word, review LMP9: written into its half, read from it)
		assertTrue(text.contains("const uint NEAR_UNKNOWN_NARROW = 0xFFu; const float NEAR_WHOLE_NARROW = 254.0;"));
		assertTrue(text.contains("uvec2 shares = uvec2(stopped * NEAR_WHOLE_NARROW / float(NEAR_SAMPLES) + 0.5); uint bits = glass ? 0xFFFFu : shares.x | shares.y << 8; "
			+ "atomicOr(maps.word[index >> 1], bits << ((index & 1u) * 16u));"));
		assertTrue(text.contains("uint bits = maps.word[index >> 1] >> ((index & 1u) * 16u) & 0xFFFFu; if ((bits & 0xFFu) == NEAR_UNKNOWN_NARROW) return -1.0; "
			+ "return mix(float(bits & 0xFFu), float(bits >> 8), meet) / NEAR_WHOLE_NARROW;"));
		assertTrue(text.contains("keptWide = kept[at].cells.w != 0u;"));
		// every share fits under the mark for not to be believed, both ways, and comes back to within half a step
		for (int stopped = 0; stopped <= LampKeeping.NEAR_SAMPLES; stopped++) {
			int narrow = (int) ((float) stopped * 254.0f / LampKeeping.NEAR_SAMPLES + 0.5f), wide = (int) ((float) stopped * 65534.0f / LampKeeping.NEAR_SAMPLES + 0.5f);
			assertTrue(narrow < 0xFF && wide < 0xFFFF);
			assertEquals((double) stopped / LampKeeping.NEAR_SAMPLES, narrow / 254.0, 0.5 / 254.0 + 1e-6);
		}
		// the words put back to nothing before a face is made in eight bits, for its texels to be added into; the buffer as long
		String keepingJava = spaced(readJava("trace/LampKeeping.java"));
		assertTrue(keepingJava.contains("vkCmdFillBuffer(commandBuffer, maps.handle(), ((long) one[1] * NEAR_TEXELS) * TEXEL_BYTES + one[2] * faceBytes, faceBytes, 0);"));
		assertTrue(keepingJava.contains("making.putFloat(0, one[2]).putInt(20, one[1])"), "one[1] the picture (bases.y), one[2] the face (towardsSun.x)");
		assertTrue(keepingJava.contains("(long) SLOTS * NEAR_TEXELS * TEXEL_BYTES"));
		assertEquals(LampKeeping.WIDE_PICTURES ? 4 : 2, LampKeeping.TEXEL_BYTES);
		assertEquals(0, LampKeeping.NEAR_SIZE % 2, "two texels of a word are of one row");
		assertTrue(keepingJava.contains("MemoryUtil.memPutInt(region + 92, WIDE_PICTURES ? 1 : 0);"));
		assertTrue(text.contains("int face = int(frame.towardsSun.x + 0.5), axis = face / 2;"), "a face at a time, its number where LampKeeping puts it");
		assertTrue(text.contains("uint base = slot * uint(NEAR_TEXELS) + uint(face * NEAR_SIZE * NEAR_SIZE);"));
		// the lamps' loop asks first what is kept, and the switch reads every frame
		assertTrue(text.contains("int kept = picture == -1 ? -1 : keptAnswer(i, one.xyz, from, along, reach, place, turn, own, picture == 0);"));
		// (a faint lamp, by the setting, asked in turn: only on a rough surface, and weighed as the lighting pass weighs a
		// lamp's light; review LMP6)
		assertTrue(text.contains("if (inTurn && faintShare > 0.0 && rough) {"));
		assertTrue(text.contains("if (inTurn && turnAsker(i) != index && ((listedHere[i >> 5] >> uint(i & 31) & 1u) == 0u "
			+ "|| faintBelow > 0.0 && lampWeight(one, place, normal) < faintBelow)) {"));
		assertTrue(text.contains("return left * left * left / (1.0 + 0.08 * away * away) * one.w * max(dot(normal, normalize(-to + normal * 0.6)), 0.0);"));
		String lighting = spaced(Files.readString(ROOT.resolve("lib/lighting.glsl")));
		assertTrue(lighting.contains("float strength = left * left * left / (1.0 + 0.08 * away * away) * (reach / 15.0) * wavers;"), "the lighting pass's weight");
		assertTrue(lighting.contains("float towards = max(dot(normal, normalize(to + normal * (tracedLightsKnown ? 0.6 : 0.35))), 0.0);"), "and its facing");
		assertEquals(LampKeeping.FAINT_SHARE, constantFloat("FAINT_LAMPS_SHARE"), "the renderer gives the share LampKeeping counts with");
		String java = spaced(readJava("trace/TracedSun.java"));
		assertTrue(java.contains("new LampKeeping.Frame(slot, frame, LampKeeping.on(),"));
		assertTrue(java.contains("set.writeBuffer(11, keeping.frames());"));
		// (what the rays count of each lamp's reach is copied out to what the CPU reads after the frame's rays, RT28)
		assertTrue(java.contains("vkCmdDispatch(commandBuffer, paddedWidth / 8, paddedHeight / 8, 1); // (what the rays counted of each lamp's reach, for the CPU: LampKeeping) "
			+ "keeping.afterRays(commandBuffer, stack, slot);"));
	}

	@Test
	void howManyLampsAndBouncedRaysAreSentRidesInThePushConstantsSpareNumbersAndAPixelNotAskedSaysSo() throws IOException {
		// (docs/phases/15-cost-of-the-frames-rays.md) the two numbers of the push constants no one read: the sky's colours' fourth
		String java = readJava("trace/TracedSun.java");
		assertTrue(java.contains("push.putFloat(60, lampTurn).putFloat(76, bounceShare);"));
		assertTrue(shader.contains("int lampTurn = int(frame.overhead.w + 0.5);") && shader.contains("float share = frame.horizon.w;"));
		assertFalse(shader.contains("frame.overhead.rgb") || shader.contains("frame.overhead.xyz"), "nothing else reads the first of them");
		// a pixel not sent its bounced ray this frame says so, 3 in alpha, which the gathering passes by and every other
		// reader of the mirror's image takes for no mirrored answer (theirs are those in alpha 1)
		assertTrue(spaced(shader).contains("if (share <= 1.0 || hash(place * 211.0 + frame.towardsSun.w * 3.7 + 5.0) * share < 1.0) bounced(pixel, place, normal, grain); "
			+ "else imageStore(mirror, pixel, vec4(0.0, 0.0, 0.0, 3.0));"));
		String bounce = spaced(Files.readString(ROOT.resolve("trace/bounce.frag")));
		assertTrue(bounce.contains("if (one.a < 1.5 || one.a > 2.5 || there >= 1.0) continue;"));
		assertTrue(bounce.contains("else if (count == 0.0 && unasked > 0.0) now = kept.rgb;"), "where none round about was asked, what was kept stands");
		// (the solid terrain's, its own and those it gathers round about to soften them: terrain/resolve.frag, softMirror)
		String resolve = Files.readString(ROOT.resolve("terrain/resolve.frag"));
		assertTrue(resolve.contains("own.a > 0.5 && own.a < 1.5") && resolve.contains("found.a > 0.5 && found.a < 1.5"));
		assertTrue(Files.readString(ROOT.resolve("terrain/forward.frag")).contains("traced.a > 0.5 && traced.a < 1.5"));
	}

	/**
	 * Faint lamps asked in turn (review LMP6): at one pixel of each two by two a frame, a different one each frame for four
	 * frames, and the other three take its answer from that one where it asked and lies on the same surface, else ask
	 * themselves. Every thread of the group reaches the wait between the two, and none of it happens while each pixel asks
	 * half the lamps.
	 */
	@Test
	void aFaintLampIsAskedAtOnePixelOfEachTwoByTwoInTurnAndTheOthersTakeItsAnswer() throws IOException {
		String rays = spaced(shader);
		assertTrue(shader.contains("layout(local_size_x = 8, local_size_y = 8) in;"), "a group of 8 by 8, from even columns and rows");
		assertTrue(rays.contains("uvec2 corner = gl_LocalInvocationID.xy & ~1u, square = gl_GlobalInvocationID.xy >> 1u; "
			+ "uint shuffled = (square.x * 0x9E3779B1u ^ square.y * 0x85EBCA77u) >> 30u; "
			+ "uint turn = (uint(i) + uint(frame.towardsSun.w + 0.5) + shuffled) & 3u; "
			+ "return (corner.y + (turn >> 1u)) * 8u + corner.x + (turn & 1u);"));
		// the rule as the shader has it: over any four frames running, each pixel of each two by two asks each lamp once, and
		// the one that asks is always of the same two by two
		for (int y = 0; y < 16; y++)
			for (int x = 0; x < 16; x++)
				for (int lamp = 0; lamp < 63; lamp++)
					for (int first = 0; first < 256; first += 61) {
						int asked = 0;
						for (int frame = first; frame < first + 4; frame++) {
							int asker = asker(x, y, lamp, frame & 255);
							int ax = (x & ~7) + (asker & 7), ay = (y & ~7) + (asker >> 3);
							assertEquals(x >> 1, ax >> 1, "the same two by two");
							assertEquals(y >> 1, ay >> 1, "the same two by two");
							asked |= 1 << ((ax & 1) | (ay & 1) << 1);
						}
						assertEquals(15, asked, "each of the four once in four frames");
					}
		// (the frame's number is the frame modulo 256, a multiple of four: the turn runs on across it)
		assertTrue(readJava("trace/TracedSun.java").contains("putFloat(12, frame & 255);"));
		// the answer taken only from a pixel that asked and lies on the same surface; else asked here
		assertTrue(rays.contains("if ((turnAsked[asker][word] & bit) != 0u && abs(there.w - ahead) <= 0.05 * ahead + 0.3 && dot(turnSurface[asker].facing.xyz, normal) > 0.9) { "
			+ "// (reaching, it is not listed for glass, nor counted in the mean colour of the rest) "
			+ "if ((turnReached[asker][word] & bit) != 0u) pixelReaches[i / 21] |= 1u << uint(i % 21); continue; } "
			+ "vec4 one = light[frame.bases.y + i]; askLamp(i, one, length(place - one.xyz));"));
		// what a pixel shares is only what it asked itself, and a pixel with no surface shares nothing
		assertTrue(rays.contains("turnAsked[index] = live ? pixelAsked : uvec2(0u); turnReached[index] = live ? pixelReached : uvec2(0u);"));
		assertTrue(rays.contains("pixelAsked[i >> 5] |= 1u << uint(i & 31);") && rays.contains("if (!stopped) { pixelReached[i >> 5] |= 1u << uint(i & 31);"));
		// the same for every thread of the group, and not while each pixel asks half the lamps
		assertTrue(rays.contains("bool lampsInTurnThisFrame(uvec2 groupList) { int at = keptFrameAt(); return (groupList.x | groupList.y) != 0u && int(frame.overhead.w + 0.5) == 0 "
			+ "&& (uintBitsToFloat(kept[at].feedback.w) > 0.0 || kept[at].feedback.z != 0u); }"));
		// no thread leaves framePixel before the wait
		String pixel = rays.substring(rays.indexOf("void framePixel(ivec2 pixel, ivec2 size, uvec2 groupList) {"), rays.indexOf("bool pixelBegins(ivec2 pixel, ivec2 size) {"));
		assertFalse(pixel.contains("return"), "framePixel returns before nothing");
		// the share the setting gives is the one the tracer is told, at 76 of the frame's region
		assertTrue(readJava("trace/LampKeeping.java").contains("MemoryUtil.memPutFloat(region + 76, faint);"));
	}

	/**
	 * Lamps the light grid's cell under a pixel does not list asked in turn (review LMP4): the tracer finds the cell as the
	 * lighting pass does, and reads the lists ChosenLights makes from the very bytes of the grid's texture, laid out as
	 * TracedSun copies them and LampKeeping says where; the switch puts back every lamp at every pixel.
	 */
	@Test
	void aLampTheCellDoesNotListIsAskedInTurnFromTheListsTheLightingReads() throws IOException {
		String rays = spaced(shader), lighting = spaced(Files.readString(ROOT.resolve("lib/lighting.glsl")));
		// the cell, as the lighting pass finds it, and the grid's size
		assertTrue(lighting.contains("ivec3 cell = ivec3(floor((position - uLightGrid.xyz) * 0.25)); "
			+ "bool inNearGrid = uLightGrid.w > 0.5 && all(greaterThanEqual(cell, ivec3(0))) && all(lessThan(cell, ivec3(32, 16, 32)));"));
		assertTrue(rays.contains("ivec3 cell = ivec3(floor((place - cells.corner.xyz) * 0.25)); "
			+ "if (any(lessThan(cell, ivec3(0))) || any(greaterThanEqual(cell, ivec3(32, 16, 32)))) return uvec2(0xFFFFFFFFu); "
			+ "return cells.lists[(cell.z * 16 + cell.y) * 32 + cell.x];"));
		assertTrue(rays.contains("if (kept[at].feedback.z == 0u) return uvec2(0xFFFFFFFFu); LightCells cells = LightCells(kept[at].cells.xy);"));
		assertTrue(rays.contains("buffer LightCells { vec4 corner; uvec2 lists[]; };"));
		assertEquals(32 * 16 * 32, TracedSun.LIGHT_CELLS);
		assertEquals(16 + TracedSun.LIGHT_CELLS * 8, TracedSun.CELLS_BYTES, "the corner, then two words a cell");
		// ChosenLights: the lists from the grid's bytes, a bit a light, cell by cell in the shader's order; given each frame
		String chosen = spaced(Files.readString(Path.of(System.getProperty("aetheris.mainSources"), "com/comedymonkey/aetheris/terrain/ChosenLights.java")));
		assertTrue(chosen.contains("private static final int CELL = 4, CELLS_X = 32, CELLS_Y = 16, CELLS_Z = 32, CELL_LIGHTS = 8;"));
		assertTrue(chosen.contains("int at = cz * rowBytes + ((cy * CELLS_X + cx) * CELL_TEXELS) * 4; long mask = 0; for (int slot = 0; slot < CELL_LIGHTS; slot++) { "
			+ "int one = cellBytes.get(at + slot) & 0xFF; if (one > 0 && one <= lightCount) mask |= 1L << (one - 1); } "
			+ "int cell = (cz * CELLS_Y + cy) * CELLS_X + cx; cellMasks[cell] = mask;"));
		assertTrue(chosen.contains("cellBytes.put(cz * rowBytes + ((cy * CELLS_X + cx) * CELL_TEXELS) * 4 + weakest, (byte) (light + 1));"), "the bytes the texture is made of");
		assertTrue(chosen.contains("tracer.setLightCells(grid ? cellMasks : null, cellsMade, (float) (gridX - view.cameraX()), (float) (gridY - view.cameraY()), (float) (gridZ - view.cameraZ()));"));
		assertTrue(chosen.contains("u.putFloat(FrameUniforms.LIGHT_GRID, (float) (gridX - view.cameraX()))"), "the same corner as the lighting pass's");
		assertTrue(readJava("terrain/FrameRays.java").contains("lights.tellTracer(sunTracer, view);"));
		// TracedSun: the corner, then the lists; LampKeeping: whether there are any at 72, where at 80
		String traced = spaced(readJava("trace/TracedSun.java")), keeping = spaced(readJava("trace/LampKeeping.java"));
		assertTrue(traced.contains("MemoryUtil.memPutLong(cellsTo + 16 + i * 8L, cellMasks[i]);") && traced.contains("MemoryUtil.memPutFloat(cellsTo + 8, cellsCornerZ);"));
		assertTrue(traced.contains("keeping.tellCells(slot, cellsOn ? cells.deviceAddress() + (long) slot * CELLS_BYTES : 0);"));
		assertTrue(keeping.contains("MemoryUtil.memPutInt(region + 72, address != 0 ? 1 : 0); MemoryUtil.memPutLong(region + 80, address);"));
		// (record leaves those words alone: it writes the long at 64 and the float at 76 of them)
		assertFalse(keeping.contains("region + 72, 0") || keeping.contains("region + 80, 0"));
		// the switch, read once, puts back every lamp at every pixel
		assertTrue(traced.contains("static final boolean UNLISTED_IN_TURN = Boolean.parseBoolean(System.getProperty(\"aetheris.unlistedLampsInTurn\", \"false\"));"));
		assertTrue(traced.contains("boolean cellsOn = UNLISTED_IN_TURN && cellMasks != null;"));
	}

	/**
	 * A kept lamp's picture asked before its ray is formed (review LMP12): only where the pixel is certainly beyond the
	 * sphere, so that keptAnswer's test of the ray's length always passes there; where it stops the ray nothing more is
	 * done, where it does not keptAnswer goes on without reading it again, and where it does not say the ray is sent whole,
	 * as keptAnswer would. What every ray read of the frame's words is read once a pixel.
	 */
	@Test
	void aKeptLampsPictureIsAskedBeforeItsRayIsFormedWhereThatGivesTheSameAnswer() throws IOException {
		String rays = spaced(shader);
		float sure = Float.parseFloat(find(shader, "const float PICTURE_SURE = ([0-9.]+);", "the distance beyond which the pixel is surely beyond the sphere"));
		// the ray: from a place on the ball (each axis within 0.035 of the middle), stopping 0.05 short of the pixel; it must go
		// on past where it leaves the sphere by 0.05 (keptAnswer: if (reach <= near + 0.05) return -1)
		assertTrue(rays.contains("vec3 from = one.xyz + (vec3(hash(place * 91.0 + float(i) + turn), hash(place * 53.0 + float(i) + 7.0 + turn), "
			+ "hash(place * 71.0 + float(i) + 3.0 + turn)) - 0.5) * 0.07;"));
		assertTrue(rays.contains("float reach = far - 0.05,"));
		double ball = Math.sqrt(3) * 0.035, reachOfSphere = LampKeeping.NEAR_REACH;
		// the worst case: the shortest ray, leaving the sphere the farthest from where it starts
		assertTrue(sure - ball - 0.05 > ball + reachOfSphere + 0.05, "beyond " + sure + " every ray goes on past the sphere by more than 0.05");
		java.util.Random random = new java.util.Random(12);
		for (int n = 0; n < 200_000; n++) {
			double[] centre = {random.nextDouble() * 8, random.nextDouble() * 8, random.nextDouble() * 8};
			double[] from = new double[3], place = new double[3];
			double[] way = {random.nextGaussian(), random.nextGaussian(), random.nextGaussian()};
			double length = Math.sqrt(way[0] * way[0] + way[1] * way[1] + way[2] * way[2]), away = sure + random.nextDouble() * 0.3;
			for (int a = 0; a < 3; a++) {
				from[a] = centre[a] + (random.nextDouble() - 0.5) * 0.07;
				place[a] = centre[a] + way[a] / length * away;
			}
			double[] along = new double[3];
			double far = 0;
			for (int a = 0; a < 3; a++)
				far += (place[a] - from[a]) * (place[a] - from[a]);
			far = Math.sqrt(far);
			double alongOff = 0, offOff = 0;
			for (int a = 0; a < 3; a++) {
				along[a] = (place[a] - from[a]) / far;
				alongOff += along[a] * (from[a] - centre[a]);
				offOff += (from[a] - centre[a]) * (from[a] - centre[a]);
			}
			// nearEnd, as the shader has it
			double near = -alongOff + Math.sqrt(Math.max(alongOff * alongOff - offOff + reachOfSphere * reachOfSphere, 0));
			assertTrue(far - 0.05 > near + 0.05 + 0.01, "a ray beyond PICTURE_SURE passes keptAnswer's test, with room for the floats");
		}
		assertTrue(rays.contains("int picture = keptFirst != 0 && away > PICTURE_SURE ? keptPicture(i, one.xyz, place, turn) : -2; if (picture == 1) return;"));
		// keptPicture's reasons for -1 are keptAnswer's, in its order, and both read the picture by pictureSays
		assertTrue(rays.contains("int keptPicture(int i, vec3 centre, vec3 place, float turn) { if (keptOn == 0 || i >= KEPT_LAMPS) return -1; "
			+ "if ((KeptWords(keptHashes).word[uint(TRUST + i)] & TRUST_PICTURE) == 0u) return -1; return pictureSays(i, centre, place, turn); }"));
		assertTrue(rays.contains("if (keptOn == 0 || i >= KEPT_LAMPS) return -1; // (whether the picture is to be believed this frame"));
		assertTrue(rays.contains("if (!pictureRead) { if (reach <= near + 0.05) return -1; int said = pictureSays(i, centre, place, turn); if (said != 0) return said; }"));
		assertTrue(rays.contains("if (stops < 0.0) return -1; return hash(place * 83.0 + float(i) + 5.0 + turn) < stops ? 1 : 0;"));
		// read once a pixel, before the lamps
		assertTrue(rays.contains("keptOn = kept[at].window.w; keptMaps = kept[at].maps.xy; keptHashes = kept[at].grids.zw; "
			+ "keptShift = vec3(kept[at].offset.xyz) + farFrames[at].within.xyz; keptFirst = int(kept[at].cells.z);"));
		assertTrue(rays.contains("keptForPixel(); uint index = gl_LocalInvocationIndex;"));
		// the start read once, where lampsOfGroup read it
		assertTrue(rays.contains("vec4 start = pixelStartRead ? pixelStart : imageLoad(rays, pixel);"));
		// the switch, read once, told at 88 every frame
		String keeping = readJava("trace/LampKeeping.java");
		assertTrue(keeping.contains("static final boolean PICTURE_FIRST = Boolean.parseBoolean(System.getProperty(\"aetheris.lampPictureFirst\", \"true\"));"));
		assertTrue(spaced(keeping).contains("MemoryUtil.memPutFloat(region + 76, faint); MemoryUtil.memPutInt(region + 88, PICTURE_FIRST ? 1 : 0);"));
	}

	/**
	 * A light crowded out of a cell, reaching it without one of its eight places (review LMP15): the CPU writes the lights
	 * that reach a cell and are not listed in its last two texels, where the lighting pass reads them back, and lights them
	 * after the eight by the far rule (handed over wholly), so they give the cell light where they gave none; the lamps'
	 * steadying reads only the first two texels of the wider cell. The switch writes none.
	 */
	@Test
	void aLightCrowdedOutOfACellIsLitThereByTheFarRule() throws IOException {
		String chosen = spaced(Files.readString(Path.of(System.getProperty("aetheris.mainSources"), "com/comedymonkey/aetheris/terrain/ChosenLights.java")));
		String lighting = spaced(Files.readString(ROOT.resolve("lib/lighting.glsl"))), lamps = spaced(Files.readString(ROOT.resolve("trace/lamps.comp")));
		assertTrue(chosen.contains("private static final int CELL_TEXELS = 4;"));
		assertTrue(chosen.contains("int cell = (cz * CELLS_Y + cy) * CELLS_X + cx, weakest = 0; cellReached[cell] |= 1L << light;"), "every light that reaches, placed or not");
		assertTrue(chosen.contains("long crowded = CROWDED_BY_FAR_RULE ? cellReached[cell] & ~mask : 0; for (int b = 0; b < 8; b++) cellBytes.put(at + CELL_LIGHTS + b, (byte) (crowded >>> (b * 8)));"));
		assertTrue(chosen.contains("TextureDesc.of(\"light cells\", CELLS_X * CELLS_Y * CELL_TEXELS, CELLS_Z, TextureFormat.RGBA8, MemoryCategory.FRAME)"));
		assertTrue(chosen.contains("static final boolean CROWDED_BY_FAR_RULE = Boolean.parseBoolean(System.getProperty(\"aetheris.crowdedLampsFarRule\", \"false\"));"));
		// the readers: four texels a cell, the eight in the first two, the crowded in the last two, low byte first
		assertTrue(lighting.contains("ivec2 at = ivec2((cell.y * 32 + cell.x) * 4, cell.z);") && lamps.contains("ivec2 at = ivec2((cell.y * 32 + cell.x) * 4, cell.z);"));
		assertTrue(lighting.contains("if (listedCount == 8) { uvec4 low = uvec4(texelFetch(uLightCells, at + ivec2(2, 0), 0) * 255.0 + 0.5), "
			+ "high = uvec4(texelFetch(uLightCells, at + ivec2(3, 0), 0) * 255.0 + 0.5); "
			+ "crowded = uvec2(low.r | low.g << 8u | low.b << 16u | low.a << 24u, high.r | high.g << 8u | high.b << 16u | high.a << 24u); }"));
		// (read only where the cell is full: a light is crowded out only by eight stronger, and before the carried light is added)
		assertTrue(lighting.indexOf("if (listedCount == 8) {") < lighting.indexOf("// a carried light is last in the list and in no cell"));
		// lit after the eight, wholly by the far rule
		assertTrue(lighting.contains("for (int entry = 0; entry < listedCount || (crowded.x | crowded.y) != 0u; entry++) {"));
		assertTrue(lighting.contains("float handed = shadowless ? 0.0 : farRule ? 1.0 : lampHandOver(i);"));
		assertTrue(lighting.contains("float handed = farRule ? 1.0 : lampHandOver(i); float agrees = tracedLightsKnown ? mix(1.0, guess, handed) : guess;"));
		// (handed wholly, none of its light is the rays' or scaled by the steadied share: it goes to the far rule's part)
		assertTrue(lighting.contains("float given = open * (tracedLightsKnown ? guess : 1.0) * handed;"));
		assertTrue(lighting.contains("direct += strength * reaches * towards * own * glass * (1.0 - handed);"));
		assertTrue(lighting.contains("farDirect += strength * given * towards * handedOwn;"));
		// the packing and the taking apart, step for step
		for (long crowded : new long[] {0L, 1L, 1L << 62, 0x5555_5555_5555_5555L, 0x7FFF_FFFF_FFFF_FFFFL, 0x0123_4567_89AB_CDEFL}) {
			byte[] bytes = new byte[8];
			for (int b = 0; b < 8; b++)
				bytes[b] = (byte) (crowded >>> (b * 8));
			// (each byte through a normalised texel: b / 255 * 255 + 0.5, truncated)
			int[] back = new int[8];
			for (int b = 0; b < 8; b++)
				back[b] = (int) ((bytes[b] & 0xFF) / 255.0f * 255.0f + 0.5f);
			long low = back[0] | back[1] << 8 | back[2] << 16 | (long) back[3] << 24, high = back[4] | back[5] << 8 | back[6] << 16 | (long) back[7] << 24;
			assertEquals(crowded, low | high << 32);
		}
	}

	/** turnAsker, as the shader has it: the place in the group of the pixel that asks a lamp this frame. */
	private static int asker(int x, int y, int lamp, int frame) {
		int cornerX = x & 7 & ~1, cornerY = y & 7 & ~1;
		int shuffled = ((x >> 1) * 0x9E3779B1 ^ (y >> 1) * 0x85EBCA77) >>> 30;
		int turn = (lamp + frame + shuffled) & 3;
		return (cornerY + (turn >> 1)) * 8 + cornerX + (turn & 1);
	}

	/** A source with every run of spaces, tabs and line ends made one space, for finding lines in it however they are laid out. */
	/** A float constant of the renderer's. */
	private static float constantFloat(String name) {
		try {
			Field field = Class.forName("com.comedymonkey.aetheris.terrain.FrameRays").getDeclaredField(name);
			field.setAccessible(true);
			return field.getFloat(null);
		} catch (ReflectiveOperationException e) {
			throw new AssertionError(e);
		}
	}

	private static String spaced(String source) {
		return source.replaceAll("\\s+", " ");
	}

	private static Field field(Class<?> owner, String name) throws NoSuchFieldException {
		Field field = owner.getDeclaredField(name);
		field.setAccessible(true);
		return field;
	}


	/**
	 * The late rays are sent in as many groups as trace/late.comp says (TracedSun.traceLate): the groups it writes are the
	 * image's size over 8, the ray shader's groups are 8 by 8 as the direct dispatch counts them, and the three numbers fit
	 * the tracer's buffer for them.
	 */
	@Test
	void theLateRaysGroupsAreCountedAsTheRayShadersGroupsAre() throws IOException, ReflectiveOperationException {
		String starts = Files.readString(ROOT.resolve("trace/late.comp"));
		assertTrue(starts.contains("atomicMax(uLateGroups[0], uint(whole.x / 8))") && starts.contains("atomicMax(uLateGroups[1], uint(whole.y / 8))"),
			"the image's size in groups of 8 by 8");
		assertTrue(starts.contains("atomicMax(uLateGroups[2], 1u)"), "one deep");
		assertTrue(shader.contains("layout(local_size_x = 8, local_size_y = 8) in;"), "the ray shader's groups are 8 by 8");
		int bytes = constant("LATE_GROUPS_BYTES");
		assertTrue(bytes >= 3 * Integer.BYTES && bytes % 4 == 0, "three numbers, filled with nothing four bytes at a time");
		// every start stored says so
		assertEquals(2, starts.split("startStored\\(whole\\);", -1).length - 1, "both kinds of start, the see-through and what others drew");
	}

	// ---- far terrain in the rays' world (docs/phases/14-far-terrain-in-the-ray-scene.md)

	@Test
	void farTerrainsRaysReadWhatTracedSunWritesAndMeetFarTerrainAlone() throws ReflectiveOperationException {
		Spirv spirv = tracer(false);
		// what writeFarFrame writes, where it writes it, a region a frame
		assertEquals(Map.of("camera", 0, "within", 16, "reach", 32, "cover", 48), spirv.memberOffsets(spirv.struct("FarFrame")));
		assertEquals(constant("FAR_FRAME_BYTES"), spirv.arrayStride(spirv.struct("FarFrames"), 0));
		// (the frame's region found from where its structures begin in the table)
		assertEquals(constant("MOST_INSTANCES"), Integer.parseInt(find(shader, "const int MOST_INSTANCES = (\\d+);", "the shader's instances a frame")));
		assertTrue(shader.contains("return frame.bases.x / MOST_INSTANCES;"));
		// far terrain's bit: its own, and in none of the masks the other rays ask with, so that none of them meets it
		int far = constant("MASK_FAR");
		assertEquals(far, Integer.decode(find(shader, "MASK_FAR = (0x[0-9a-fA-F]+)u", "MASK_FAR")));
		assertEquals(1, Integer.bitCount(far));
		assertTrue(far < 0x100, "within an instance's mask");
		for (String mask : new String[] {"MASK_ALL", "MASK_NOT_ENTITIES", "MASK_DRAWN_OVER", "MASK_TERRAIN", "MASK_MIRRORED"})
			assertEquals(0, Integer.decode(find(shader, mask + " = (0x[0-9a-fA-F]+)u", mask)) & far, mask + " leaves far terrain out");
		assertEquals(0, (constant("MASK_TERRAIN") | constant("MASK_ENTITIES") | constant("MASK_BLOCK_ENTITIES") | constant("MASK_PARTS") | constant("MASK_MIRRORED_ONLY")) & far,
			"a bit no other kind of thing is in");
		// its kind of geometry, and its records' words: far.render.FarRayMesh's eight bytes a quad (review RT-A7)
		assertEquals(constant("KIND_FAR"), Integer.parseInt(find(shader, "KIND_FAR = (\\d+)u", "KIND_FAR")));
		assertEquals(com.comedymonkey.aetheris.far.render.FarRayMesh.RECORD_BYTES, 4 * Integer.parseInt(find(shader, "const uint FAR_RECORD_WORDS = (\\d+)u;", "FAR_RECORD_WORDS")));
		// what a quad says of itself is its corners' fourth numbers, sixteen bits each in its record (corners 0 and 1 in the
		// first word, 2 and 3 in the second); the quad is its first corner's number over four. The face is in corner 2's,
		// from its twelfth bit
		assertTrue(shader.contains("vertices.word[(first >> 2u) * FAR_RECORD_WORDS + 1u] >> 12 & 7u"), "farPassedBy's face");
		assertTrue(shader.contains("uint quad = first >> 2u, low = vertices.word[quad * FAR_RECORD_WORDS] & 0xFFFFu, high = vertices.word[quad * FAR_RECORD_WORDS] >> 16"),
			"farMeet's colour, corners 0 and 1");
		assertTrue(shader.contains("said = vertices.word[quad * FAR_RECORD_WORDS + 1u] & 0xFFFFu") && shader.contains("said >> 12 & 7u"), "farMeet's face");
		// the faces' outward directions, in FarMesher.FACE_*'s order
		Matcher normals = Pattern.compile("vec3\\((-?[0-9.]+), (-?[0-9.]+), (-?[0-9.]+)\\)").matcher(find(shader, "(?s)FAR_NORMALS\\[6\\] = vec3\\[6\\]\\((.*?)\\);", "FAR_NORMALS"));
		int[][] outward = new int[6][];
		outward[com.comedymonkey.aetheris.far.render.FarMesher.FACE_UP] = new int[] {0, 1, 0};
		outward[com.comedymonkey.aetheris.far.render.FarMesher.FACE_DOWN] = new int[] {0, -1, 0};
		outward[com.comedymonkey.aetheris.far.render.FarMesher.FACE_EAST] = new int[] {1, 0, 0};
		outward[com.comedymonkey.aetheris.far.render.FarMesher.FACE_WEST] = new int[] {-1, 0, 0};
		outward[com.comedymonkey.aetheris.far.render.FarMesher.FACE_SOUTH] = new int[] {0, 0, 1};
		outward[com.comedymonkey.aetheris.far.render.FarMesher.FACE_NORTH] = new int[] {0, 0, -1};
		for (int face = 0; face < 6; face++) {
			assertTrue(normals.find(), "six faces");
			for (int axis = 0; axis < 3; axis++)
				assertEquals(outward[face][axis], (int) Float.parseFloat(normals.group(axis + 1)), "face " + face + ", axis " + axis);
		}
		// which faces each of its rays counts: towards the sun and mirrored, only those met from the front (a ray from inside
		// a coarser level's box leaves it); a sun's map's ray, going away from the sun, only those it leaves by
		assertTrue(shader.contains("gl_RayFlagsTerminateOnFirstHitEXT | gl_RayFlagsCullBackFacingTrianglesEXT, MASK_FAR, from, 0.0, towards, reach"), "farBlocked");
		assertTrue(shader.contains("gl_RayFlagsCullBackFacingTrianglesEXT, MASK_FAR, from, 0.0, way, reach"), "farMeet");
		assertTrue(shader.contains("gl_RayFlagsCullFrontFacingTrianglesEXT, MASK_FAR, from, 0.0, way, reach"), "farExit");
		// and the rays that ask it: every sun's ray, the sun on what a mirrored ray met, the mirrored ray, the sun's maps
		assertTrue(shader.contains("return arrives > 0.0 && farBlocked(place, towards) ? 0.0 : arrives;"), "sunRay");
		assertTrue(shader.contains("|| farBlocked(there, sun))"), "sunOn");
		assertTrue(shader.contains("farMeet(start.xyz, way, found ? far : farFrames[farSlot()].reach.z"), "mirrored");
		assertTrue(shader.contains("farExit(start, -frame.towardsSun.xyz, found * depth)"), "sunMaps");
		// Far terrain's three queries go through the top level of its own (RayScene.farWorld; review RT-A4), and every
		// other query through the main one: no query asks for far terrain and anything else.
		Matcher queries = Pattern.compile("rayQueryInitializeEXT\\(query, (\\w+), [^;]*?, (\\w+), from").matcher(spaced(shader));
		int farQueries = 0, others = 0;
		while (queries.find()) {
			boolean asksFar = queries.group(2).equals("MASK_FAR");
			assertEquals(asksFar ? "farWorld" : "world", queries.group(1), "a query for " + queries.group(2));
			if (asksFar)
				farQueries++;
			else
				others++;
		}
		assertEquals(3, farQueries, "farBlocked, farExit and farMeet");
		assertTrue(others > 0);
		assertTrue(TracedSun.BINDINGS.contains(new DescriptorBinding(12, org.lwjgl.vulkan.KHRAccelerationStructure.VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR)));
		assertTrue(spaced(readJava("trace/TracedSun.java")).contains("set.writeAccelerationStructure(12, scene.farWorld());"));
	}

	private static List<DescriptorBinding> sorted(List<DescriptorBinding> bindings) {
		List<DescriptorBinding> sorted = new ArrayList<>(bindings);
		sorted.sort(Comparator.comparingInt(DescriptorBinding::binding));
		return sorted;
	}

	private static DescriptorBinding storage(int n) {
		return new DescriptorBinding(VulkanShaderCompiler.STORAGE_BASE + n, org.lwjgl.vulkan.VK10.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER);
	}

	private static DescriptorBinding uniform(int n) {
		return new DescriptorBinding(VulkanShaderCompiler.UNIFORM_BASE + n, org.lwjgl.vulkan.VK10.VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER);
	}

	private static DescriptorBinding texture(int n) {
		return new DescriptorBinding(VulkanShaderCompiler.TEXTURE_BASE + n, org.lwjgl.vulkan.VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER);
	}

	private static DescriptorBinding image(int n) {
		return new DescriptorBinding(VulkanShaderCompiler.IMAGE_BASE + n, org.lwjgl.vulkan.VK10.VK_DESCRIPTOR_TYPE_STORAGE_IMAGE);
	}

	private static List<DescriptorBinding> engineCompute(String path) {
		ByteBuffer spirv = VulkanShaderCompiler.compileEngineCompute(path, file(path));
		try {
			return new Spirv(spirv).bindings;
		} finally {
			MemoryUtil.memFree(spirv);
		}
	}

	/** The binding numbers of the textures a shader samples, in order. */
	private static List<Integer> samplers(List<DescriptorBinding> bindings) {
		return bindings.stream().filter(binding -> binding.type() == org.lwjgl.vulkan.VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).map(DescriptorBinding::binding).sorted()
			.toList();
	}

	/** A fragment shader of the engine's, compiled for OpenGL by shaderc as the engine's GLSL is written. */
	private static List<DescriptorBinding> fragment(String path) {
		return fragment(path, Map.of());
	}

	/** The same, with these defined, as the renderer gives them. */
	private static List<DescriptorBinding> fragment(String path, Map<String, String> defines) {
		return fragmentModule(path, defines).bindings;
	}

	/** A fragment shader of the engine's, compiled for OpenGL, as a module to look into. */
	private static Spirv fragmentModule(String path, Map<String, String> defines) {
		return openGlModule(path, defines, shaderc_glsl_fragment_shader);
	}

	/** A compute shader of the engine's, compiled for OpenGL as the renderer has the driver compile it, as a module to look into. */
	private static Spirv computeModule(String path) {
		return openGlModule(path, Map.of(), shaderc_glsl_compute_shader);
	}

	private static Spirv openGlModule(String path, Map<String, String> defines, int stage) {
		long compiler = shaderc_compiler_initialize(), options = shaderc_compile_options_initialize(), result = 0;
		// (the source is put in memory of its own, not on LWJGL's scratch stack: the lighting pass with its includes is
		// larger than the 64 KB that stack has)
		ByteBuffer source = MemoryUtil.memUTF8(GlslPreprocessor.process(path, FILES, defines).source(), false), name = MemoryUtil.memUTF8(path),
			entry = MemoryUtil.memUTF8("main");
		try {
			shaderc_compile_options_set_target_env(options, shaderc_target_env_opengl, shaderc_env_version_opengl_4_5);
			// (the stages' inputs and outputs are matched by name in OpenGL; SPIR-V wants them numbered)
			shaderc_compile_options_set_auto_map_locations(options, true);
			result = shaderc_compile_into_spv(compiler, source, stage, name, entry, options);
			assertTrue(result != 0, path + ": the compiler returned nothing");
			assertEquals(shaderc_compilation_status_success, shaderc_result_get_compilation_status(result), path + " did not compile:\n" + shaderc_result_get_error_message(result));
			return new Spirv(shaderc_result_get_bytes(result));
		} finally {
			if (result != 0)
				shaderc_result_release(result);
			shaderc_compile_options_release(options);
			shaderc_compiler_release(compiler);
			MemoryUtil.memFree(source);
			MemoryUtil.memFree(name);
			MemoryUtil.memFree(entry);
		}
	}

	/**
	 * What a test needs of a SPIR-V module beyond its bindings (SpirvBindings): names, the offsets of a block's members,
	 * the strides of arrays, and which block holds the push constants.
	 */
	private static final class Spirv {
		private static final int OP_NAME = 5, OP_MEMBER_NAME = 6, OP_TYPE_RUNTIME_ARRAY = 29, OP_TYPE_STRUCT = 30, OP_TYPE_POINTER = 32, OP_VARIABLE = 59,
			OP_DECORATE = 71, OP_MEMBER_DECORATE = 72;
		private static final int ARRAY_STRIDE = 6, OFFSET = 35, PUSH_CONSTANT = 9;

		final List<DescriptorBinding> bindings;
		private final Map<Integer, String> names = new HashMap<>();
		private final Map<Integer, Map<Integer, String>> memberNames = new HashMap<>();
		private final Map<Integer, Map<Integer, Integer>> memberOffsets = new HashMap<>();
		private final Map<Integer, Integer> strides = new HashMap<>(), pointees = new HashMap<>();
		private final Map<Integer, int[]> structs = new HashMap<>();
		private final List<int[]> variables = new ArrayList<>();

		Spirv(ByteBuffer module) {
			bindings = SpirvBindings.read(module);
			IntBuffer words = module.slice().order(ByteOrder.LITTLE_ENDIAN).asIntBuffer();
			for (int at = 5; at < words.limit();) {
				int length = words.get(at) >>> 16, op = words.get(at) & 0xFFFF;
				switch (op) {
					case OP_NAME -> names.put(words.get(at + 1), string(words, at + 2, at + length));
					case OP_MEMBER_NAME -> memberNames.computeIfAbsent(words.get(at + 1), id -> new HashMap<>()).put(words.get(at + 2), string(words, at + 3, at + length));
					case OP_MEMBER_DECORATE -> {
						if (words.get(at + 3) == OFFSET)
							memberOffsets.computeIfAbsent(words.get(at + 1), id -> new HashMap<>()).put(words.get(at + 2), words.get(at + 4));
					}
					case OP_DECORATE -> {
						if (words.get(at + 2) == ARRAY_STRIDE)
							strides.put(words.get(at + 1), words.get(at + 3));
					}
					case OP_TYPE_STRUCT -> {
						int[] members = new int[length - 2];
						for (int i = 0; i < members.length; i++)
							members[i] = words.get(at + 2 + i);
						structs.put(words.get(at + 1), members);
					}
					case OP_TYPE_POINTER -> pointees.put(words.get(at + 1), words.get(at + 3));
					case OP_VARIABLE -> variables.add(new int[] {words.get(at + 1), words.get(at + 2), words.get(at + 3)});
					case OP_TYPE_RUNTIME_ARRAY -> {
						// (its stride is a decoration, read above)
					}
					default -> {
					}
				}
				at += length;
			}
		}

		private static String string(IntBuffer words, int from, int to) {
			ByteBuffer bytes = ByteBuffer.allocate((to - from) * 4).order(ByteOrder.LITTLE_ENDIAN);
			for (int i = from; i < to; i++)
				bytes.putInt(words.get(i));
			int end = 0;
			while (end < bytes.capacity() && bytes.get(end) != 0)
				end++;
			return new String(bytes.array(), 0, end, StandardCharsets.UTF_8);
		}

		/** The struct type a variable in the push constant storage class points to. */
		int pushConstantBlock() {
			for (int[] variable : variables)
				if (variable[2] == PUSH_CONSTANT)
					return pointees.get(variable[0]);
			throw new AssertionError("the shader has no push constants");
		}

		/**
		 * The struct type of this name: the one laid out in memory where there are two (a struct read whole out of a buffer
		 * into a variable has a copy of its type with no offsets).
		 */
		int struct(String name) {
			Integer any = null;
			for (Map.Entry<Integer, String> entry : names.entrySet())
				if (entry.getValue().equals(name) && structs.containsKey(entry.getKey())) {
					if (memberOffsets.containsKey(entry.getKey()))
						return entry.getKey();
					any = entry.getKey();
				}
			if (any != null)
				return any;
			throw new AssertionError("no block named " + name + " (names: " + names.values() + ")");
		}

		/** Each member of a struct by name, at its offset in bytes. */
		Map<String, Integer> memberOffsets(int struct) {
			Map<String, Integer> offsets = new LinkedHashMap<>();
			Map<Integer, String> named = memberNames.getOrDefault(struct, Map.of());
			memberOffsets.getOrDefault(struct, Map.of()).forEach((member, offset) -> offsets.put(named.getOrDefault(member, "#" + member), offset));
			return offsets;
		}

		/** The stride of the array that is a struct's member. */
		int arrayStride(int struct, int member) {
			Integer stride = strides.get(structs.get(struct)[member]);
			assertNotNull(stride, "member " + member + " of " + names.get(struct) + " is not an array with a stride");
			return stride;
		}
	}
}
