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
