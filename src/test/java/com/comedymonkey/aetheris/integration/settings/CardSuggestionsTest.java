package com.comedymonkey.aetheris.integration.settings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.integration.AetherisConfig;

/**
 * The first-launch suggestions (the plan's tables for the most common cards and the rules for the rest): each card
 * finds its row under the names its driver gives it, the screen and the card's memory move a suggestion as the rules say,
 * and only the quality slider and the upscaler are touched.
 */
class CardSuggestionsTest {
	private static final Path RESOURCES = Path.of(System.getProperty("aetheris.mainSources")).resolveSibling("resources");
	private final CardSuggestions table;

	CardSuggestionsTest() throws IOException {
		table = CardSuggestions.parse(Files.readString(RESOURCES.resolve("assets/aetheris/card_suggestions.json")));
	}

	private static Card nvidia(String name, long memoryMb) {
		return new Card(name, true, true, Card.frameGenerationByName(name), memoryMb, false);
	}

	private static Card other(String name, boolean rayTracing, long memoryMb, boolean integrated) {
		return new Card(name, rayTracing, false, false, memoryMb, integrated);
	}

	@Test
	void memoryIsShownAsTheCardIsSold() {
		assertEquals(32, CardSuggestions.gigabytes(nvidia("NVIDIA GeForce RTX 5090", 32211)), "the 5090's heap is about 31.5 GB");
		assertEquals(8, CardSuggestions.gigabytes(nvidia("NVIDIA GeForce RTX 4060", 8188)));
		assertEquals(16, CardSuggestions.gigabytes(nvidia("NVIDIA GeForce RTX 5080", 16384)));
	}

	@Test
	void namesAreMatchedAsTheDriversGiveThem() {
		assertEquals("rtx 4060 laptop", CardSuggestions.model("NVIDIA GeForce RTX 4060 Laptop GPU"));
		assertEquals("rtx 5090", CardSuggestions.model("NVIDIA GeForce RTX 5090 D"), "China's 5090 D takes the 5090's row");
		assertEquals("rtx 5070", CardSuggestions.model("NVIDIA GeForce RTX 5070 SUPER"), "a Super takes its base card's row");
		assertEquals("radeon graphics", CardSuggestions.model("AMD Radeon(TM) Graphics"));
		assertEquals("radeon graphics", CardSuggestions.model("AMD Radeon (TM) Graphics"));
		assertEquals("radeon rx 580", CardSuggestions.model("AMD Radeon RX 580 2048SP"));
		assertEquals("iris xe graphics", CardSuggestions.model("Intel(R) Iris(R) Xe Graphics"));
		assertEquals("uhd graphics 770", CardSuggestions.model("Intel(R) UHD Graphics 770"));
		// Mesa's names, and Linux's Vulkan's (review 2026-12-09, error 2)
		assertEquals("radeon rx 6700 xt", CardSuggestions.model("AMD Radeon RX 6700 XT (radeonsi, navi22, LLVM 15.0.7, DRM 3.49, 6.1.0-13-amd64)"));
		assertEquals("radeon rx 6700 xt", CardSuggestions.model("AMD Radeon RX 6700 XT (RADV NAVI22)"));
		assertEquals("uhd graphics 630", CardSuggestions.model("Mesa Intel(R) UHD Graphics 630 (CFL GT2)"));
	}

	/** A Mesa name finds its card's row (review 2026-12-09, error 2), from the card as OpenGL names it. */
	@Test
	void mesasNamesFindTheirRows() {
		CardSuggestions.Suggestion s = table.suggest(Card.fromOpenGl("AMD Radeon RX 6700 XT (radeonsi, navi22, LLVM 15.0.7, DRM 3.49, 6.1.0-13-amd64)", 12272),
			1440);
		assertTrue(s.listed(), "the 6700 XT's row");
		assertEquals(QualityPresets.MEDIUM, s.preset());
		s = table.suggest(Card.fromOpenGl("Mesa Intel(R) UHD Graphics 630 (CFL GT2)", 0), 1080);
		assertTrue(s.listed(), "the UHD Graphics row");
		assertTrue(s.vanilla(), "older Intel graphics: Rendering mode Vanilla first");
	}

	@Test
	void theMostCommonCardsGetTheirRows() {
		CardSuggestions.Suggestion s = table.suggest(nvidia("NVIDIA GeForce RTX 5070", 12227), 1440);
		assertTrue(s.listed());
		assertEquals(QualityPresets.HIGH, s.preset());
		assertEquals(CardSuggestions.DLSS, s.upscaler());
		assertEquals(67, s.scale());
		assertTrue(s.tryRayTraced(), "Ray traced offered to try");

		s = table.suggest(nvidia("NVIDIA GeForce RTX 5090", 32607), 2160);
		assertEquals(QualityPresets.RAY_TRACED, s.preset());
		assertEquals(67, s.scale(), "DLSS Quality at 4K");
		assertFalse(s.tryRayTraced(), "Ray traced already");

		s = table.suggest(nvidia("NVIDIA GeForce RTX 4060 Laptop GPU", 8188), 1080);
		assertEquals(QualityPresets.MEDIUM, s.preset());
		assertEquals(58, s.scale(), "DLSS Balanced");
		assertEquals(64, s.farTerrain(), "8 GB: far terrain no more than 64 chunks");

		s = table.suggest(new Card("NVIDIA GeForce GTX 1650", false, false, false, 4096, false), 1080);
		assertEquals(QualityPresets.LOW, s.preset());
		assertEquals(CardSuggestions.AETHERIS_TAA, s.upscaler(), "no DLSS on a GTX");
		assertEquals(58, s.scale());
		assertEquals(0, s.farTerrain());

		s = table.suggest(nvidia("NVIDIA GeForce RTX 5060 Ti", 8188), 1080);
		assertFalse(s.tryRayTraced(), "the 8 GB card is not offered Ray traced");
		s = table.suggest(nvidia("NVIDIA GeForce RTX 5060 Ti", 16311), 1080);
		assertTrue(s.tryRayTraced(), "the 16 GB card is");

		s = table.suggest(other("Intel(R) UHD Graphics 770", false, 0, true), 1080);
		assertTrue(s.vanilla(), "older Intel graphics: Rendering mode Vanilla first");
		s = table.suggest(other("AMD Radeon(TM) Graphics", false, 512, true), 1080);
		assertFalse(s.vanilla());
		assertEquals(QualityPresets.VANILLA_LOOK, s.preset());
		assertEquals(50, s.scale(), "Aetheris TAA Performance");
		s = table.suggest(other("AMD Radeon RX 9070 XT", true, 16304, false), 1440);
		assertEquals(QualityPresets.HIGH, s.preset());
		assertEquals(CardSuggestions.AETHERIS_TAA, s.upscaler());
	}

	/** A Mac's chips, as its OpenGL names them: the M5's row is measured, the others scaled from it by their benchmark scores. */
	@Test
	void applesChipsGetTheirRows() {
		for (String chip : new String[] {"M1", "M2", "M3", "M4", "M5", "M6", "M1 Pro", "M2 Pro", "M3 Pro", "M4 Pro", "M5 Pro", "M1 Max", "M2 Max", "M3 Max",
			"M4 Max", "M5 Max", "M1 Ultra", "M2 Ultra", "M3 Ultra", "M5 Ultra"}) {
			CardSuggestions.Suggestion s = table.suggest(Card.fromOpenGl("Apple " + chip, 0), 1964);
			assertTrue(s.listed(), chip);
			assertFalse(s.vanilla(), chip);
			assertEquals(CardSuggestions.AETHERIS_TAA, s.upscaler(), chip + ": no DLSS on a Mac");
			assertFalse(s.tryRayTraced(), chip);
		}
		CardSuggestions.Suggestion s = table.suggest(Card.fromOpenGl("Apple M5", 0), 1964);
		assertEquals(QualityPresets.LOW, s.preset(), "as measured on a MacBook Pro's own screen");
		assertEquals(50, s.scale());
		assertEquals(QualityPresets.VANILLA_LOOK, table.suggest(Card.fromOpenGl("Apple M1", 0), 1664).preset());
		s = table.suggest(Card.fromOpenGl("Apple M5 Max", 0), 2234);
		assertEquals(QualityPresets.ULTRA, s.preset());
		assertEquals(67, s.scale());
		// a chip newer than the table follows the rules, stepped down for a MacBook's screen
		s = table.suggest(Card.fromOpenGl("Apple M7", 0), 1964);
		assertFalse(s.listed());
		assertEquals(QualityPresets.LOW, s.preset());
		assertEquals(50, s.scale());
	}

	/** An Intel Mac's cards, with the " OpenGL Engine" its older drivers add. */
	@Test
	void anIntelMacsCardsGetTheirRows() {
		assertEquals("radeon pro 560x", CardSuggestions.model("AMD Radeon Pro 560X OpenGL Engine"));
		assertEquals("iris pro", CardSuggestions.model("Intel Iris Pro OpenGL Engine"));
		assertEquals("iris plus graphics 655", CardSuggestions.model("Intel(R) Iris(TM) Plus Graphics 655"));
		for (String name : new String[] {"Intel(R) UHD Graphics 630", "Intel(R) Iris(TM) Plus Graphics 655", "Intel(R) Iris(TM) Plus Graphics",
			"Intel Iris Pro OpenGL Engine", "Intel Iris OpenGL Engine", "Intel(R) Iris(TM) Graphics 6100", "Intel HD Graphics 4000 OpenGL Engine",
			"AMD Radeon Pro 455 OpenGL Engine", "NVIDIA GeForce GT 750M OpenGL Engine"})
			assertTrue(table.suggest(Card.fromOpenGl(name, 0), 1800).vanilla(), name);
		for (String name : new String[] {"AMD Radeon Pro 560X OpenGL Engine", "AMD Radeon Pro 5300M OpenGL Engine", "AMD Radeon Pro 5500M OpenGL Engine",
			"AMD Radeon Pro Vega 20 OpenGL Engine", "AMD Radeon Pro 580X OpenGL Engine", "AMD Radeon R9 M370X OpenGL Engine"}) {
			CardSuggestions.Suggestion s = table.suggest(Card.fromOpenGl(name, 4096), 1800);
			assertTrue(s.listed() && !s.vanilla(), name);
			assertEquals(QualityPresets.VANILLA_LOOK, s.preset(), name);
			assertEquals(50, s.scale(), name);
		}
		assertEquals(58, table.suggest(Card.fromOpenGl("AMD Radeon Pro 5600M OpenGL Engine", 8192), 1920).scale(), "its own row before the 5's");
		assertEquals(QualityPresets.LOW, table.suggest(Card.fromOpenGl("AMD Radeon Pro 5700 XT OpenGL Engine", 16384), 2880).preset());
		assertEquals(QualityPresets.LOW, table.suggest(Card.fromOpenGl("AMD Radeon Pro Vega 56 OpenGL Engine", 8192), 2880).preset());
		assertFalse(table.suggest(other("AMD Radeon Pro W6800", true, 32000, false), 1440).listed(), "a workstation's card is not a Mac's");
	}

	/** Intel's Arc cards, and the Arc chips in its newer processors. */
	@Test
	void intelsArcCardsAndChipsGetTheirRows() {
		CardSuggestions.Suggestion s = table.suggest(other("Intel(R) Arc(TM) B580 Graphics", true, 12216, false), 1080);
		assertTrue(s.listed());
		assertEquals(QualityPresets.MEDIUM, s.preset());
		assertEquals(CardSuggestions.AETHERIS_TAA, s.upscaler());
		assertEquals(67, s.scale());
		s = table.suggest(other("Intel(R) Arc(TM) A770 Graphics", true, 16256, false), 1440);
		assertEquals(QualityPresets.MEDIUM, s.preset());
		assertEquals(58, s.scale(), "a step down at 1440p");
		s = table.suggest(other("Intel(R) Arc(TM) A380 Graphics", true, 6064, false), 1080);
		assertEquals(QualityPresets.LOW, s.preset());
		assertEquals(0, s.farTerrain());
		for (String name : new String[] {"Intel(R) Arc(TM) Graphics", "Intel(R) Arc(TM) 140V GPU (16GB)", "Intel(R) Arc(TM) 140T GPU (16GB)",
			"Intel(R) Arc(TM) B390 GPU"}) {
			s = table.suggest(other(name, true, 0, true), 1080);
			assertTrue(s.listed(), name);
			assertEquals(QualityPresets.LOW, s.preset(), name);
		}
		assertEquals("arc 140v", CardSuggestions.model("Intel(R) Arc(TM) 140V GPU (16GB)"));
		s = table.suggest(other("Intel(R) Arc(TM) 130V GPU (8GB)", true, 0, true), 1080);
		assertFalse(s.listed());
		assertEquals(QualityPresets.VANILLA_LOOK, s.preset(), "the smaller chips follow the rule for integrated graphics");
	}

	@Test
	void cardsNotInTheTableFollowTheRules() {
		CardSuggestions.Suggestion s = table.suggest(other("Some Integrated Chip", false, 1024, true), 1080);
		assertFalse(s.listed());
		assertEquals(QualityPresets.VANILLA_LOOK, s.preset());
		s = table.suggest(other("Radeon RX 5500", false, 4080, false), 1080);
		assertEquals(QualityPresets.LOW, s.preset());
		assertEquals(0, s.farTerrain(), "under 6 GB: far terrain off");
		assertEquals(58, s.scale());
		s = table.suggest(other("Radeon RX 5700 XT", false, 8176, false), 1080);
		assertEquals(QualityPresets.LOW, s.preset());
		assertEquals(67, s.scale());
		s = table.suggest(nvidia("NVIDIA GeForce RTX 3070", 8192), 1080);
		assertEquals(QualityPresets.MEDIUM, s.preset());
		assertEquals(CardSuggestions.DLSS, s.upscaler());
		s = table.suggest(nvidia("NVIDIA GeForce RTX 3080 Ti", 12288), 1440);
		assertEquals(QualityPresets.HIGH, s.preset());
		s = table.suggest(nvidia("NVIDIA GeForce RTX 4090", 24564), 2160);
		assertEquals(QualityPresets.RAY_TRACED, s.preset(), "the top class of card");
		s = table.suggest(nvidia("NVIDIA GeForce RTX 3070 Laptop GPU", 8192), 1080);
		assertEquals(58, s.scale(), "a laptop: one upscaler step lower");
		s = table.suggest(Card.NONE, 1080);
		assertTrue(s.vanilla(), "no Vulkan at all");
	}

	@Test
	void moreScreenThanTheCardIsUsuallyPlayedAtStepsDown() {
		assertEquals(58, table.suggest(nvidia("NVIDIA GeForce RTX 5070", 12227), 2160).scale(), "1440p's card at 4K: Balanced");
		assertEquals(50, table.suggest(nvidia("NVIDIA GeForce RTX 4060", 8188), 2160).scale(), "1080p's card at 4K: Performance");
		assertEquals(67, table.suggest(nvidia("NVIDIA GeForce RTX 5070", 12227), 1080).scale(), "a smaller screen changes nothing");
	}

	@Test
	void ultraShadowsAreNeverSuggestedWithEightGigabytesOrLess() {
		for (int screen : new int[] {1080, 1440, 2160})
			for (Card card : new Card[] {nvidia("NVIDIA GeForce RTX 4060 Ti", 8188), nvidia("NVIDIA GeForce RTX 3070", 8192),
				other("Radeon RX 9060 XT", true, 8176, false)}) {
				CardSuggestions.Suggestion s = table.suggest(card, screen);
				assertTrue(s.preset() <= QualityPresets.HIGH, card.name());
				assertTrue(s.farTerrain() >= 0 && s.farTerrain() <= 64, card.name());
				assertTrue(s.noTracedFarTerrain());
			}
	}

	@Test
	void aSuggestionSetsTheSliderAndTheUpscalerAndNothingOfTheDisplay() {
		TableStore store = new TableStore();
		SettingsModel model = new SettingsModel();
		CardSuggestions.apply(store, model, new QualityPresets(model), table.suggest(nvidia("NVIDIA GeForce RTX 5070", 12227), 1440));
		assertEquals(QualityPresets.HIGH, new QualityPresets(model).current(store));
		assertTrue(store.get(AetherisConfig.DLSS));
		assertEquals(67, store.get(AetherisConfig.RENDER_SCALE));
		assertFalse(store.get(AetherisConfig.FRAME_GENERATION), "frame generation is never switched on by a suggestion");
		assertTrue(store.game.isEmpty() || store.game.keySet().stream().allMatch(option -> option == GameOption.CLOUDS),
			"none of the game's display options touched (the clouds row is the presets')");
	}
}
