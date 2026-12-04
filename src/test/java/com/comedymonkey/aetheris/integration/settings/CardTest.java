package com.comedymonkey.aetheris.integration.settings;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** Which cards are offered DLSS and frame generation, known by name as NVIDIA's own lists give them. */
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
}
