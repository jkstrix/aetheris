package com.comedymonkey.aetheris.dlss;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VK12;

import com.comedymonkey.aetheris.present.GeneratedFrames;

/** Frame generation's reasons for not running, in a player's words, and its file checked apart from DLSS's. */
class FrameGenerationTest {
	@TempDir
	Path game;

	@Test
	void capabilitiesSayWhyInThePlayersWords() {
		// available, needs a newer driver, its version, the initialisation result, and the most frames between two
		assertNull(FrameGeneration.capabilityProblem(new int[] {1, 0, -1, -1, 1, 3}));
		assertNull(FrameGeneration.capabilityProblem(new int[] {1, -1, -1, -1, -1, -1}), "a result NGX does not give is no refusal once it says available");
		assertEquals("DLSS Frame Generation needs a newer NVIDIA graphics driver (version 535.98 or later)",
			FrameGeneration.capabilityProblem(new int[] {0, 1, 535, 98, -1, -1}));
		assertEquals("NVIDIA's driver does not allow DLSS Frame Generation for Aetheris",
			FrameGeneration.capabilityProblem(new int[] {0, 0, -1, -1, NgxBridge.FAIL_DENIED, -1}));
		assertTrue(FrameGeneration.capabilityProblem(new int[] {0, 0, -1, -1, 0xBAD0000B, -1}).contains("nvngx_dlssg.dll"));
		assertTrue(FrameGeneration.capabilityProblem(new int[] {-1, -1, -1, -1, -1, -1}).contains("RTX 40-series"));
	}

	@Test
	void requirementsNameFrameGenerationAndTheCardsItNeeds() {
		assertNull(Dlss.requirementProblem(0, DlssFiles.Nvidia.FRAME_GENERATION));
		assertTrue(Dlss.requirementProblem(4, DlssFiles.Nvidia.FRAME_GENERATION).contains("RTX 40-series card or newer"));
		assertTrue(Dlss.requirementProblem(2, DlssFiles.Nvidia.FRAME_GENERATION).startsWith("DLSS Frame Generation needs a newer"));
		// DLSS's own words are as they were
		assertEquals(Dlss.requirementProblem(4), Dlss.requirementProblem(4, DlssFiles.Nvidia.SUPER_RESOLUTION));
		assertTrue(Dlss.requirementProblem(4).contains("NVIDIA RTX card)"));
	}

	@Test
	void eachFeatureNeedsOnlyItsOwnFileAndSaysWhichIsMissing() throws IOException {
		DlssFiles files = new DlssFiles(game);
		assertEquals(DlssFiles.NvidiaState.MISSING, files.state(DlssFiles.Nvidia.FRAME_GENERATION));
		String problem = files.problem(DlssFiles.Nvidia.FRAME_GENERATION, DlssFiles.NvidiaState.MISSING);
		assertTrue(problem.contains("DLSS Frame Generation library (nvngx_dlssg.dll)"), problem);
		// DLSS's file in frame generation's place is a wrong file, not frame generation's
		Files.createDirectories(files.nvidiaFolder());
		Files.write(files.file(DlssFiles.Nvidia.FRAME_GENERATION), new byte[] {1, 2, 3});
		assertEquals(DlssFiles.NvidiaState.WRONG, files.state(DlssFiles.Nvidia.FRAME_GENERATION));
		assertEquals(DlssFiles.NvidiaState.MISSING, files.state(DlssFiles.Nvidia.SUPER_RESOLUTION));
		if (DlssFiles.platformSupported()) {
			// frame generation alone asks only for its own file, which is the one wrong here
			Dlss.Unavailable refused = assertThrows(Dlss.Unavailable.class, () -> Dlss.Libraries.load(game, "test", Set.of(DlssFiles.Nvidia.FRAME_GENERATION)));
			assertTrue(refused.getMessage().contains("nvngx_dlssg.dll") && refused.getMessage().contains("delete it"), refused.getMessage());
		}
		assertTrue(!Files.exists(files.nativeFolder()), "nothing is unpacked before NVIDIA's files are right");
	}

	@Test
	void afterAnEvaluationTheBackbufferIsLeftInTheGeneralLayoutAndTheOtherInputsMovedBack() {
		// (review INT-15: NGX moves the backbuffer to the general layout itself; a barrier from the layout for reading was a
		// finding every frame)
		List<String> inputs = List.of("backbuffer", "depth", "motion", "hudless");
		List<String> outputs = List.of("generated", "real");
		assertEquals(List.of("depth", "motion", "hudless"), FrameGeneration.movedBack(inputs));
		assertEquals(List.of("backbuffer", "generated", "real"), FrameGeneration.leftGeneral(inputs, outputs));
		// every image is in one list or the other, once: each ends in the general layout, as the next frame expects
		Set<String> all = new HashSet<>(FrameGeneration.movedBack(inputs));
		all.addAll(FrameGeneration.leftGeneral(inputs, outputs));
		assertEquals(inputs.size() + outputs.size(), all.size());
		// without the frame before the interface, and without the real frame's copy
		assertEquals(List.of("depth", "motion"), FrameGeneration.movedBack(List.of("backbuffer", "depth", "motion")));
		assertEquals(List.of("backbuffer", "generated"), FrameGeneration.leftGeneral(List.of("backbuffer", "depth", "motion"), List.of("generated")));
	}

	@Test
	void theBufferNgxWritesIntoIsMadeToBeAddressedWhereTheDeviceCan() {
		// (review INT-15: NGX asks its address at every evaluation)
		int addressed = GeneratedFrames.leftOutUsage(true);
		assertEquals(VK12.VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT, addressed & VK12.VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT);
		assertEquals(VK10.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK10.VK_BUFFER_USAGE_TRANSFER_DST_BIT, addressed & ~VK12.VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT);
		assertEquals(VK10.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK10.VK_BUFFER_USAGE_TRANSFER_DST_BIT, GeneratedFrames.leftOutUsage(false));
	}
}
