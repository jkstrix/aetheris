package com.comedymonkey.aetheris.dlss;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** DLSS's reasons for not being available, its quality modes and flags, and its jitter: all that needs no graphics card. */
class DlssTest {
	@TempDir
	Path game;

	@Test
	void withoutNvidiasFileDlssIsNotAvailableAndNothingIsUnpacked() {
		Dlss.Unavailable unavailable = assertThrows(Dlss.Unavailable.class, () -> Dlss.Libraries.load(game, "test"));
		if (DlssFiles.platformSupported())
			assertTrue(unavailable.getMessage().contains("nvngx_dlss.dll"), unavailable.getMessage());
		else
			assertTrue(unavailable.getMessage().contains("Windows"), unavailable.getMessage());
		assertFalse(game.resolve("aetheris/native").toFile().exists(), "the mod's library is unpacked only once NVIDIA's file is there");
	}

	@Test
	void capabilitiesSayWhyInThePlayersWords() {
		// available, needs a newer driver, its version, the feature's initialisation result
		assertNull(Dlss.capabilityProblem(new int[] {1, 0, -1, -1, 1}));
		assertEquals("DLSS needs a newer NVIDIA graphics driver (version 535.98 or later)", Dlss.capabilityProblem(new int[] {0, 1, 535, 98, 1}));
		assertEquals("DLSS needs a newer NVIDIA graphics driver", Dlss.capabilityProblem(new int[] {1, 1, -1, -1, 1}));
		assertEquals("this graphics card or its driver does not offer DLSS", Dlss.capabilityProblem(new int[] {0, 0, -1, -1, 1}));
		assertEquals("this graphics card or its driver does not offer DLSS", Dlss.capabilityProblem(new int[] {-1, -1, -1, -1, -1}));
		// a refusal for this application, said by NGX or not said at all, as the guide's example has it
		assertEquals("NVIDIA's driver does not allow DLSS for Aetheris", Dlss.capabilityProblem(new int[] {1, 0, -1, -1, 0}));
		assertEquals("NVIDIA's driver does not allow DLSS for Aetheris", Dlss.capabilityProblem(new int[] {1, 0, -1, -1, -1}));
	}

	@Test
	void requirementsNameEveryReasonGiven() {
		assertNull(Dlss.requirementProblem(0));
		assertTrue(Dlss.requirementProblem(4).contains("RTX"));
		String several = Dlss.requirementProblem(2 | 8);
		assertTrue(several.contains("driver") && several.contains("Windows"), several);
		assertTrue(Dlss.requirementProblem(1).contains("could not check"));
		assertTrue(Dlss.requirementProblem(64).contains("64"));
	}

	@Test
	void ngxResultsAreToldApart() {
		assertTrue(NgxBridge.failed(NgxBridge.FAIL_DENIED));
		assertTrue(NgxBridge.failed(NgxBridge.FAIL_OUT_OF_DATE));
		assertFalse(NgxBridge.failed(NgxBridge.SUCCESS));
		// (without the library loaded, NGX's own words are not to be had; the code still is)
		assertTrue(Dlss.startProblem(NgxBridge.FAIL_OUT_OF_DATE, "x").startsWith("DLSS needs a newer NVIDIA graphics driver"));
		assertTrue(Dlss.startProblem(NgxBridge.FAIL_DENIED, "x").contains("does not allow"));
		assertTrue(Dlss.startProblem(0xBAD0000F, "the folder").contains("could not write to the folder"));
		assertTrue(Dlss.startProblem(0xBAD00002, "x").contains("0xBAD00002"));
	}

	@Test
	void flagsAreNgxsBits() {
		assertEquals(0, Dlss.Flag.bits(EnumSet.noneOf(Dlss.Flag.class)));
		assertEquals(1 | 2 | 64, Dlss.Flag.bits(EnumSet.of(Dlss.Flag.HDR, Dlss.Flag.MOTION_LOW_RES, Dlss.Flag.AUTO_EXPOSURE)));
		assertEquals(4 | 8, Dlss.Flag.bits(EnumSet.of(Dlss.Flag.MOTION_JITTERED, Dlss.Flag.DEPTH_INVERTED)));
	}

	@Test
	void qualityModesAreTheGuidesRatiosAndNgxsValues() {
		assertEquals(0.5, DlssQuality.PERFORMANCE.scale(), 1e-12);
		assertEquals(1.0, DlssQuality.DLAA.scale(), 1e-12);
		assertEquals(1 / 3.0, DlssQuality.ULTRA_PERFORMANCE.scale(), 1e-12);
		assertEquals(0.58, DlssQuality.BALANCED.scale(), 0.001);
		assertEquals(0.667, DlssQuality.QUALITY.scale(), 0.001);
		assertEquals(1920, DlssQuality.PERFORMANCE.nominalRenderSize(3840));
		assertEquals(2560, DlssQuality.QUALITY.nominalRenderSize(3840));
		assertEquals(1280, DlssQuality.ULTRA_PERFORMANCE.nominalRenderSize(3840));
		assertEquals(1, DlssQuality.ULTRA_PERFORMANCE.nominalRenderSize(1));
		// NVSDK_NGX_PerfQuality_Value: MaxPerf 0, Balanced 1, MaxQuality 2, UltraPerformance 3, DLAA 5
		assertEquals(0, DlssQuality.PERFORMANCE.ngxValue());
		assertEquals(1, DlssQuality.BALANCED.ngxValue());
		assertEquals(2, DlssQuality.QUALITY.ngxValue());
		assertEquals(3, DlssQuality.ULTRA_PERFORMANCE.ngxValue());
		assertEquals(5, DlssQuality.DLAA.ngxValue());
	}

	@Test
	void haltonIsTheRadicalInverse() {
		assertEquals(0.5, DlssJitter.halton(1, 2), 1e-12);
		assertEquals(0.25, DlssJitter.halton(2, 2), 1e-12);
		assertEquals(0.75, DlssJitter.halton(3, 2), 1e-12);
		assertEquals(1 / 3.0, DlssJitter.halton(1, 3), 1e-12);
		assertEquals(2 / 3.0, DlssJitter.halton(2, 3), 1e-12);
		assertEquals(1 / 9.0, DlssJitter.halton(3, 3), 1e-12);
	}

	@Test
	void phaseCountsAreTheGuidesMinimums() {
		// section 3.7.1.1: 8 times the square of the scaling ratio
		assertEquals(8, DlssJitter.phaseCount(3840, 2160, 3840, 2160));
		assertEquals(18, DlssJitter.phaseCount(2560, 1440, 3840, 2160));
		assertEquals(32, DlssJitter.phaseCount(1920, 1080, 3840, 2160));
		assertEquals(72, DlssJitter.phaseCount(1280, 720, 3840, 2160));
		assertThrows(IllegalArgumentException.class, () -> DlssJitter.phaseCount(0, 1080, 3840, 2160));
	}

	@Test
	void jitterStaysInsideAPixelIsDistinctThroughACycleAndRepeats() {
		int phases = 32;
		Set<String> seen = new HashSet<>();
		double sumX = 0, sumY = 0;
		for (int frame = 0; frame < phases; frame++) {
			float[] offset = DlssJitter.offset(frame, phases);
			assertTrue(offset[0] >= -0.5f && offset[0] < 0.5f && offset[1] >= -0.5f && offset[1] < 0.5f, offset[0] + ", " + offset[1]);
			assertTrue(seen.add(offset[0] + "," + offset[1]), "phase " + frame + " repeats an earlier one");
			sumX += offset[0];
			sumY += offset[1];
		}
		// the sequence covers the pixel evenly: its mean is near the centre
		assertEquals(0, sumX / phases, 0.05);
		assertEquals(0, sumY / phases, 0.05);
		float[] first = DlssJitter.offset(0, phases), again = DlssJitter.offset(phases, phases);
		assertEquals(first[0], again[0]);
		assertEquals(first[1], again[1]);
		// frame 0 is not the pixel's corner (index 0 of the sequence is skipped)
		assertFalse(first[0] == -0.5f && first[1] == -0.5f);
	}

	@Test
	void everyNativeMethodIsOneTheBridgeDefinesUnderTheClassesOwnName() throws java.io.IOException {
		// (review TD16: the bridge's functions are named by the Java class's binary name, so moving NgxBridge to another
		// package moves them too; a method the library does not define under that name fails only when it is called)
		Path main = Path.of(System.getProperty("aetheris.mainSources"));
		String bridge = java.nio.file.Files.readString(main.getParent().getParent().getParent().resolve("native/aetheris_dlss.cpp"));
		String prefix = "Java_" + NgxBridge.class.getName().replace('_', '\u0001').replace('.', '_').replace("\u0001", "_1") + "_";
		int natives = 0;
		for (java.lang.reflect.Method method : NgxBridge.class.getDeclaredMethods())
			if (java.lang.reflect.Modifier.isNative(method.getModifiers())) {
				natives++;
				assertTrue(bridge.contains(" " + prefix + method.getName() + "("), method.getName() + " is not defined by the bridge as " + prefix + method.getName());
			}
		assertEquals(natives, bridge.split("JNIEXPORT ", -1).length - 1, "the bridge defines exactly the native methods NgxBridge declares");
	}

	@Test
	void theMaskOfPixelsToLeanOnThisFrameIsHandedOverAsTheBridgeReadsItAndMarksWhatTheMotionPassDoesNotTrust() throws java.io.IOException {
		// (review VK9) the bridge's version moved with its arrays, and Java builds them as long as the bridge reads them
		Path main = Path.of(System.getProperty("aetheris.mainSources"));
		String bridge = java.nio.file.Files.readString(main.getParent().getParent().getParent().resolve("native/aetheris_dlss.cpp"));
		String dlss = java.nio.file.Files.readString(main.resolve("com/comedymonkey/aetheris/dlss/Dlss.java")).replaceAll("\\s+", " ");
		assertTrue(bridge.contains("constexpr jint ABI_VERSION = " + NgxBridge.ABI_VERSION + ";"));
		assertTrue(bridge.contains("env->GetLongArrayRegion(handles, 0, 12, h);") && bridge.contains("env->GetIntArrayRegion(ints, 0, 20, i);"));
		assertEquals(12, elements(dlss, "long[] handles = {"));
		assertEquals(20, elements(dlss, "int[] ints = {"));
		assertTrue(bridge.contains("eval.pInBiasCurrentColorMask = h[10] != 0 ? &bias : nullptr;"));
		assertTrue(dlss.contains("evaluate(colour, depth, motion, output, exposure, null, jitterX, jitterY, motionScaleX, motionScaleY, reset);"), "without a mask, as before");
		// the mask is the motion pass's mark of pixels whose vector is the camera's only, which the engine's upscaler trusts less
		Path shaders = main.resolveSibling("resources").resolve("assets/aetheris/shaders");
		String pack = java.nio.file.Files.readString(shaders.resolve("upscale/dlss_pack.frag"));
		assertTrue(pack.contains("layout(location = 3) out float oBias;") && pack.contains("oBias = motion.b > 0.5 ? 0.0 : 1.0;"));
		assertTrue(java.nio.file.Files.readString(shaders.resolve("upscale/motion.frag")).contains("fragColor = vec4(known ? then - now : vec2(0.0), own ? 1.0 : 0.0, known ? 1.0 : 0.0);"));
		assertTrue(java.nio.file.Files.readString(shaders.resolve("upscale/temporal.frag")).contains("bool own = texelFetch(uMotion, clamp(centre, ivec2(0), last), 0).b > 0.5;"));
		// off by default: no fourth picture, and DLSS is given none
		String upscaling = java.nio.file.Files.readString(main.resolve("com/comedymonkey/aetheris/integration/DlssUpscaling.java")).replaceAll("\\s+", " ");
		assertTrue(upscaling.contains("Boolean.parseBoolean(System.getProperty(\"aetheris.dlssBiasMask\", \"true\"))"));
		assertTrue(upscaling.contains("bias = BIAS_MASK ? link.createSharedTexture("));
		assertTrue(upscaling.contains("bias != null ? Dlss.View.of(bias.onSecond()) : null,"));
	}

	/** How many elements the array whose text starts with {@code opening} has: its commas outside brackets, and one. */
	private static int elements(String source, String opening) {
		int at = source.indexOf(opening);
		assertTrue(at >= 0, opening);
		int depth = 0, count = 1;
		for (int i = at + opening.length(); i < source.length(); i++) {
			char c = source.charAt(i);
			if (c == '(' || c == '[' || c == '{')
				depth++;
			else if (c == ')' || c == ']')
				depth--;
			else if (c == '}') {
				if (depth == 0)
					return count;
				depth--;
			} else if (c == ',' && depth == 0)
				count++;
		}
		throw new AssertionError("the array " + opening + " does not end");
	}
}
