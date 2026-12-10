package com.comedymonkey.aetheris.integration.settings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.gfx.vk.VulkanProbe;

/**
 * Which cards are offered DLSS and frame generation, known by name as NVIDIA's own lists give them; and the card as
 * OpenGL names it, where Vulkan is not asked.
 */
class CardTest {
	@Test
	void frameGenerationIsForTheRtx40SeriesAndNewer() {
		for (String name : new String[] {"NVIDIA GeForce RTX 5090", "NVIDIA GeForce RTX 4060 Laptop GPU", "NVIDIA GeForce RTX 5070 Ti",
			"NVIDIA RTX PRO 6000 Blackwell Workstation Edition", "NVIDIA RTX 6000 Ada Generation", "NVIDIA GeForce RTX 4090 D", "NVIDIA GeForce RTX 5050"})
			assertTrue(Card.frameGenerationByName(name), name);
		for (String name : new String[] {"NVIDIA GeForce RTX 3080", "NVIDIA GeForce RTX 2060 SUPER", "NVIDIA RTX A6000", "NVIDIA GeForce GTX 1650",
			"AMD Radeon RX 9070 XT", "Intel(R) Arc(TM) A770 Graphics"})
			assertFalse(Card.frameGenerationByName(name), name);
	}

	@Test
	void dlssIsForNvidiasRtxCards() {
		assertTrue(Card.dlssByName(Card.NVIDIA, "NVIDIA GeForce RTX 3060"));
		assertFalse(Card.dlssByName(Card.NVIDIA, "NVIDIA GeForce GTX 1650"));
		assertFalse(Card.dlssByName(0x1002, "AMD Radeon RX 6700 XT"));
	}

	@Test
	void theCardAsOpenGlNamesItHasItsNameAndMemoryAndNothingOfVulkans() {
		Card card = Card.fromOpenGl("NVIDIA GeForce RTX 4090/PCIe/SSE2", 24564);
		assertEquals("NVIDIA GeForce RTX 4090", card.name());
		assertEquals(24564, card.memoryMb());
		assertFalse(card.rayTracing() || card.dlss() || card.frameGeneration() || card.integrated(), card.toString());
		assertEquals(0, Card.fromOpenGl("Apple M5", 0).memoryMb());
		assertEquals("Apple M5", Card.fromOpenGl("Apple M5", 0).name());
		assertEquals("AMD Radeon Pro 5500M", Card.fromOpenGl("AMD Radeon Pro 5500M OpenGL Engine", 4096).name(), "an Intel Mac's driver's ending is left off");
		assertEquals(Card.NONE, Card.fromOpenGl("", 0));
	}

	@Test
	void aChipThatIsPartOfTheProcessorIsKnownByItsOpenGlName() {
		for (String name : new String[] {"Intel(R) UHD Graphics 770", "Intel(R) Iris(R) Xe Graphics", "Intel(R) Arc(TM) Graphics", "Intel(R) Arc(TM) B390 GPU",
			"Intel(R) Arc(TM) 140V GPU (16GB)", "Intel Iris Pro OpenGL Engine", "AMD Radeon(TM) Graphics",
			"AMD Radeon Graphics", "AMD Radeon(TM) Vega 8 Graphics"})
			assertTrue(Card.fromOpenGl(name, 0).integrated(), name);
		for (String name : new String[] {"Intel(R) Arc(TM) A770 Graphics", "Intel(R) Arc(TM) B580 Graphics", "Intel(R) Arc(TM) Pro B50 Graphics",
			"AMD Radeon Pro 560X OpenGL Engine", "AMD Radeon RX 7900 XT", "AMD Radeon Pro Vega 48",
			"NVIDIA GeForce GTX 1650/PCIe/SSE2", "Apple M5"})
			assertFalse(Card.fromOpenGl(name, 0).integrated(), name);
	}

	/** Review 2026-12-09, error 2: Mesa's name in front and the driver in brackets at the end are left off; NVIDIA's slash still is. */
	@Test
	void mesasNameAndTheDriverAreLeftOffTheCardsName() {
		Card amd = Card.fromOpenGl("AMD Radeon RX 6700 XT (radeonsi, navi22, LLVM 15.0.7, DRM 3.49, 6.1.0-13-amd64)", 12272);
		assertEquals("AMD Radeon RX 6700 XT", amd.name());
		assertFalse(amd.integrated());
		Card intel = Card.fromOpenGl("Mesa Intel(R) UHD Graphics 630 (CFL GT2)", 0);
		assertEquals("Intel(R) UHD Graphics 630", intel.name());
		assertTrue(intel.integrated());
		assertEquals("AMD Radeon Graphics", Card.fromOpenGl("AMD Radeon Graphics (radeonsi, renoir, LLVM 15.0.7, DRM 3.54, 6.5.0-41-generic)", 0).name());
		assertEquals("NVIDIA GeForce RTX 4090", Card.fromOpenGl("NVIDIA GeForce RTX 4090/PCIe/SSE2", 24564).name());
		assertEquals("AMD Radeon RX 6700 XT", Card.withoutDriver("AMD Radeon RX 6700 XT (RADV NAVI22)"), "Linux's Vulkan names it so");
		assertEquals("AMD Radeon(TM) Graphics", Card.withoutDriver("AMD Radeon(TM) Graphics"));
		assertEquals("Some Card (TM)", Card.withoutDriver("Some Card (TM)"), "a (TM) at the end is the name's");
		assertEquals("Intel(R) Iris(R) Xe Graphics", Card.withoutDriver("Intel(R) Iris(R) Xe Graphics"));
	}

	/** Review 2026-12-09, error 1: the settings' card is Vulkan's only in Aetheris - Vulkan, and only once Vulkan has been asked. */
	@Test
	void theCardIsVulkansOnlyInAetherisVulkanOnceAsked() {
		VulkanProbe.Report rtx = new VulkanProbe.Report(true, "", "NVIDIA GeForce RTX 4090", "1.4.303", true, true, true, true, 300, "key", Card.NVIDIA,
			false, 24564);
		Card openGl = Card.fromOpenGl("NVIDIA GeForce RTX 4090/PCIe/SSE2", 24564);
		Card vulkan = ConfigStore.card(true, rtx, () -> openGl);
		assertEquals("NVIDIA GeForce RTX 4090", vulkan.name());
		assertTrue(vulkan.rayTracing(), "Aetheris - Vulkan, asked: the card traces rays");
		// Aetheris - OpenGL (and the device for OpenGL 4.1, where AetherisConfig.vulkan is false), though Vulkan was asked before
		assertEquals(openGl, ConfigStore.card(false, rtx, () -> openGl));
		// Aetheris - Vulkan, not asked yet: no probe is run for the settings
		assertEquals(openGl, ConfigStore.card(true, null, () -> openGl));
		// Aetheris - Vulkan on a machine without it
		VulkanProbe.Report none = new VulkanProbe.Report(false, "no loader", "", "", false, false, false, false, 0, "", 0, false, 0);
		assertEquals(openGl, ConfigStore.card(true, none, () -> openGl));
	}
}
