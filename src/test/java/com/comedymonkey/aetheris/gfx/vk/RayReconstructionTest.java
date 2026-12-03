package com.comedymonkey.aetheris.gfx.vk;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * DLSS Ray Reconstruction's spike, all that needs no graphics card: its reasons for not running in a player's words, its
 * file checked apart from DLSS's and frame generation's, the arrays handed to the bridge laid out as the bridge reads
 * them, and its guides' rules.
 */
class RayReconstructionTest {
	@TempDir
	Path game;

	@Test
	void capabilitiesSayWhyInThePlayersWords() {
		// available, needs a newer driver, its version, the initialisation result
		assertNull(RayReconstruction.capabilityProblem(new int[] {1, 0, -1, -1, 1}));
		assertNull(RayReconstruction.capabilityProblem(new int[] {1, -1, -1, -1, -1}), "a result NGX does not give is no refusal once it says available");
		assertEquals("DLSS Ray Reconstruction needs a newer NVIDIA graphics driver (version 580.0 or later)",
			RayReconstruction.capabilityProblem(new int[] {0, 1, 580, 0, -1}));
		assertEquals("DLSS Ray Reconstruction needs a newer NVIDIA graphics driver", RayReconstruction.capabilityProblem(new int[] {1, 1, -1, -1, 1}));
		assertEquals("NVIDIA's driver does not allow DLSS Ray Reconstruction for Aetheris",
			RayReconstruction.capabilityProblem(new int[] {0, 0, -1, -1, NgxBridge.FAIL_DENIED}));
		assertTrue(RayReconstruction.capabilityProblem(new int[] {0, 0, -1, -1, 0xBAD0000B}).contains("nvngx_dlssd.dll"));
		assertTrue(RayReconstruction.capabilityProblem(new int[] {-1, -1, -1, -1, -1}).contains("NVIDIA RTX card"));
	}

	@Test
	void requirementsNameRayReconstructionAndTheCardsItNeeds() {
		assertNull(Dlss.requirementProblem(0, DlssFiles.Nvidia.RAY_RECONSTRUCTION));
		String card = Dlss.requirementProblem(4, DlssFiles.Nvidia.RAY_RECONSTRUCTION);
		assertTrue(card.contains("does not support DLSS Ray Reconstruction") && card.contains("NVIDIA RTX card)"), card);
		assertTrue(Dlss.requirementProblem(2, DlssFiles.Nvidia.RAY_RECONSTRUCTION).startsWith("DLSS Ray Reconstruction needs a newer"));
		// DLSS's and frame generation's own words are as they were
		assertEquals(Dlss.requirementProblem(4), Dlss.requirementProblem(4, DlssFiles.Nvidia.SUPER_RESOLUTION));
		assertTrue(Dlss.requirementProblem(4, DlssFiles.Nvidia.FRAME_GENERATION).contains("RTX 40-series card or newer"));
	}

	@Test
	void itsFileIsNvidiasOfThePinnedVersionAndCheckedApart() throws IOException {
		DlssFiles.Nvidia library = DlssFiles.Nvidia.RAY_RECONSTRUCTION;
		assertEquals("nvngx_dlssd.dll", library.fileName());
		assertEquals("DLSS Ray Reconstruction", library.feature());
		assertEquals(NgxBridge.FEATURE_RAY_RECONSTRUCTION, library.ngxFeature());
		assertEquals(13, NgxBridge.FEATURE_RAY_RECONSTRUCTION, "NVSDK_NGX_Feature_RayReconstruction");
		// from the same tag of NVIDIA's repository as the other two, should it ever be offered for download
		assertEquals("https://raw.githubusercontent.com/NVIDIA/DLSS/v310.9.16/lib/Windows_x86_64/rel/nvngx_dlssd.dll", library.url());
		assertTrue(library.sha256().matches("[0-9a-f]{64}") && library.developmentSha256().matches("[0-9a-f]{64}"));
		for (DlssFiles.Nvidia other : List.of(DlssFiles.Nvidia.SUPER_RESOLUTION, DlssFiles.Nvidia.FRAME_GENERATION)) {
			assertFalse(other.sha256().equals(library.sha256()) || other.developmentSha256().equals(library.developmentSha256()));
			assertFalse(other.fileName().equals(library.fileName()));
		}
		assertFalse(library.accepts(library.developmentSha256()), "NVIDIA's development build only with the developer's switch");
		assertTrue(library.accepts(library.sha256()));

		DlssFiles files = new DlssFiles(game);
		assertEquals(DlssFiles.NvidiaState.MISSING, files.state(library));
		String problem = files.problem(library, DlssFiles.NvidiaState.MISSING);
		assertTrue(problem.contains("DLSS Ray Reconstruction library (nvngx_dlssd.dll)"), problem);
		Files.createDirectories(files.nvidiaFolder());
		Files.write(files.file(library), new byte[] {1, 2, 3});
		assertEquals(DlssFiles.NvidiaState.WRONG, files.state(library));
		assertEquals(DlssFiles.NvidiaState.MISSING, files.state(DlssFiles.Nvidia.SUPER_RESOLUTION));
		assertEquals(DlssFiles.NvidiaState.MISSING, files.state(DlssFiles.Nvidia.FRAME_GENERATION));
		if (DlssFiles.platformSupported()) {
			// ray reconstruction alone asks only for its own file, which is the one wrong here
			Dlss.Unavailable refused = assertThrows(Dlss.Unavailable.class, () -> Dlss.Libraries.load(game, "test", Set.of(library)));
			assertTrue(refused.getMessage().contains("nvngx_dlssd.dll") && refused.getMessage().contains("delete it"), refused.getMessage());
			// and DLSS alone does not look at it: its own file is the missing one
			Dlss.Unavailable dlss = assertThrows(Dlss.Unavailable.class, () -> Dlss.Libraries.load(game, "test"));
			assertTrue(dlss.getMessage().contains("nvngx_dlss.dll") && !dlss.getMessage().contains("nvngx_dlssd.dll"), dlss.getMessage());
		}
		assertFalse(Files.exists(files.nativeFolder()), "nothing is unpacked before NVIDIA's files are right");
	}

	private static List<RayReconstruction.Described> tenImages() {
		List<RayReconstruction.Described> images = new ArrayList<>();
		for (int k = 0; k < RayReconstruction.IMAGES; k++)
			images.add(new RayReconstruction.Described(100 + k, 200 + k, 300 + k, 400 + k, 500 + k));
		return images;
	}

	@Test
	void theArraysHandedToTheBridgeAreLaidOutAsItReadsThem() {
		List<RayReconstruction.Described> images = tenImages();
		// the roughness (in the normals' alpha), the hit distance and the specular motion not given
		for (int k = 7; k < 10; k++)
			images.set(k, RayReconstruction.Described.NONE);
		long[] handles = RayReconstruction.handles(images);
		assertEquals(20, handles.length);
		assertEquals(100, handles[0]);
		assertEquals(200, handles[1]);
		assertEquals(106, handles[12], "the normals' image");
		assertEquals(206, handles[13], "the normals' view");
		assertEquals(0, handles[14], "no roughness image");
		assertEquals(0, handles[19]);

		int[] ints = RayReconstruction.ints(images, 2, 960, 540, true);
		assertEquals(34, ints.length);
		assertArrayEquals(new int[] {300, 400, 500}, new int[] {ints[0], ints[1], ints[2]}, "the colour's format, width, height");
		assertArrayEquals(new int[] {303, 403, 503}, new int[] {ints[9], ints[10], ints[11]}, "the output's");
		assertArrayEquals(new int[] {0, 0, 0}, new int[] {ints[21], ints[22], ints[23]}, "no roughness image");
		assertArrayEquals(new int[] {2, 960, 540, 1}, new int[] {ints[30], ints[31], ints[32], ints[33]}, "the depth's aspect, the render size and the reset");
		assertEquals(0, RayReconstruction.ints(images, 2, 960, 540, false)[33]);

		float[] worldToView = new float[16], viewToClip = new float[16];
		for (int i = 0; i < 16; i++) {
			worldToView[i] = i;
			viewToClip[i] = 100 + i;
		}
		float[] floats = RayReconstruction.floats(0.25f, -0.125f, 1, 2, 16.5f, worldToView, viewToClip);
		assertEquals(37, floats.length);
		assertArrayEquals(new float[] {0.25f, -0.125f, 1, 2, 16.5f}, new float[] {floats[0], floats[1], floats[2], floats[3], floats[4]});
		assertEquals(0, floats[5]);
		assertEquals(15, floats[20]);
		assertEquals(100, floats[21]);
		assertEquals(115, floats[36]);

		assertThrows(IllegalArgumentException.class, () -> RayReconstruction.handles(images.subList(0, 9)));
		assertThrows(IllegalArgumentException.class, () -> RayReconstruction.ints(Collections.nCopies(11, RayReconstruction.Described.NONE), 2, 1, 1, false));
		assertThrows(IllegalArgumentException.class, () -> RayReconstruction.floats(0, 0, 1, 1, 0, new float[9], viewToClip));
	}

	@Test
	void theBridgeReadsWhatJavaHandsItAndItsVersionMovedWithTheNewCalls() throws IOException {
		Path main = Path.of(System.getProperty("aetheris.mainSources"));
		String bridge = Files.readString(main.getParent().getParent().getParent().resolve("native/aetheris_dlss.cpp"));
		assertEquals(4, NgxBridge.ABI_VERSION);
		assertTrue(bridge.contains("constexpr jint ABI_VERSION = " + NgxBridge.ABI_VERSION + ";"));
		assertTrue(bridge.contains("env->GetLongArrayRegion(handles, 0, " + RayReconstruction.HANDLES + ", h);"));
		assertTrue(bridge.contains("env->GetIntArrayRegion(ints, 0, " + RayReconstruction.INTS + ", i);"));
		assertTrue(bridge.contains("env->GetFloatArrayRegion(floats, 0, " + RayReconstruction.FLOATS + ", f);"));
		// DLSS's and frame generation's evaluations read what they read before
		assertTrue(bridge.contains("env->GetLongArrayRegion(handles, 0, 12, h);") && bridge.contains("env->GetIntArrayRegion(ints, 0, 20, i);")
			&& bridge.contains("env->GetFloatArrayRegion(floats, 0, 4, f);"));
		assertTrue(bridge.contains("env->GetLongArrayRegion(handles, 0, 13, h);") && bridge.contains("env->GetIntArrayRegion(ints, 0, 23, i);")
			&& bridge.contains("env->GetFloatArrayRegion(floats, 0, 84, f);"));
		// ray reconstruction keeps a parameter map of its own, and DLSS's creation is as it was, on the context's map
		assertTrue(bridge.contains("NGX_VULKAN_CREATE_DLSSD_EXT1(context->device, reinterpret_cast<VkCommandBuffer>(commandBuffer), 1, 1, &feature, parameters, &create);"));
		assertTrue(bridge.replaceAll("\\s+", " ").contains(
			"NGX_VULKAN_CREATE_DLSS_EXT1(context->device, reinterpret_cast<VkCommandBuffer>(commandBuffer), 1, 1, &feature, context->parameters, &create);"));
		// every native method Java declares for it is one the bridge defines
		String java = Files.readString(main.resolve("com/comedymonkey/aetheris/gfx/vk/NgxBridge.java"));
		for (String method : List.of("reconstructionCapabilities", "reconstructionOptimalSettings", "reconstructionStats", "reconstructionCreate", "reconstructionEvaluate",
			"reconstructionRelease")) {
			assertTrue(java.contains("static native ") && java.contains(" " + method + "("), method);
			assertTrue(bridge.contains("Java_com_comedymonkey_aetheris_gfx_vk_NgxBridge_" + method + "("), method);
		}
	}

	@Test
	void theThreeGuidesAreNeededAndRoughnessIsGivenOneWayOnly() {
		Dlss.View some = new Dlss.View(null, null);
		RayReconstruction.Guides packed = new RayReconstruction.Guides(some, some, some, null, null, null);
		RayReconstruction.Guides apart = new RayReconstruction.Guides(some, some, some, some, null, null);
		assertNull(RayReconstruction.guideProblem(packed, true));
		assertNull(RayReconstruction.guideProblem(apart, false));
		assertNull(RayReconstruction.guideProblem(new RayReconstruction.Guides(some, some, some, null, some, some), true), "the hit distance and specular motion are optional");
		assertTrue(RayReconstruction.guideProblem(packed, false).contains("none was given"));
		assertTrue(RayReconstruction.guideProblem(apart, true).contains("as well"));
		assertTrue(RayReconstruction.guideProblem(new RayReconstruction.Guides(null, some, some, null, null, null), true).contains("diffuse albedo"));
		assertTrue(RayReconstruction.guideProblem(new RayReconstruction.Guides(some, null, some, null, null, null), true).contains("specular albedo"));
		assertTrue(RayReconstruction.guideProblem(new RayReconstruction.Guides(some, some, null, null, null, null), true).contains("normals"));
	}
}
