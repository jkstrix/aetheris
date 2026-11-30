package com.comedymonkey.aetheris.integration;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * The Portal Crossing (docs/phases/16-the-portal-crossing.md) is a setting of its own beside the look it is drawn with:
 * on by default, its words in the language file, on the video settings screen; its hooks into the game are in the mixin
 * config, none of them required (if one does not apply, the game's own effect stays), and the pass sits after motion blur
 * and before frame generation is given the frame.
 */
class PortalCrossingSettingsTest {
	private static final Path SOURCES = Path.of(System.getProperty("aetheris.mainSources"));

	@Test
	void onByDefault() {
		assertTrue(AetherisConfig.PORTAL_CROSSING.getDefault(), "on, as the look it belongs to is");
	}

	@Test
	void itsWordsAreThereAndItIsOnTheScreen() throws IOException {
		JsonObject words = JsonParser.parseString(Files.readString(SOURCES.resolveSibling("resources").resolve("assets/aetheris/lang/en_us.json"))).getAsJsonObject();
		String key = AetherisConfig.PORTAL_CROSSING.getSpec().getTranslationKey();
		assertTrue(words.has(key), key);
		assertTrue(words.has(key + ".tooltip"), key + ".tooltip");
		String screen = Files.readString(SOURCES.resolve("com/comedymonkey/aetheris/integration/AetherisVideoScreen.java"));
		assertTrue(screen.contains("toggle(\"portalCrossing\""), "on the video settings screen");
	}

	@Test
	void itsHooksAreThereAndNoneIsRequired() throws IOException {
		JsonArray mixins = JsonParser.parseString(Files.readString(SOURCES.resolveSibling("resources").resolve("aetheris.mixins.json"))).getAsJsonObject()
			.getAsJsonArray("client");
		assertTrue(mixins.contains(new com.google.gson.JsonPrimitive("GuiMixin")), "the purple overlay's hook");
		assertTrue(mixins.contains(new com.google.gson.JsonPrimitive("ReceivingLevelScreenMixin")), "the loading screen's hook");
		Path mixin = SOURCES.resolve("com/comedymonkey/aetheris/mixin");
		String renderer = Files.readString(mixin.resolve("GameRendererMixin.java"));
		assertTrue(renderer.contains("@ModifyExpressionValue(method = \"renderLevel\", at = @At(value = \"INVOKE\", target = \"Lnet/minecraft/util/Mth;lerp(FFF)F\"), require = 0)"),
			"the wobble's hook, not required");
		assertTrue(Files.readString(mixin.resolve("GuiMixin.java")).contains("@Inject(method = \"renderPortalOverlay\", at = @At(\"HEAD\"), cancellable = true, require = 0)"));
		assertTrue(Files.readString(mixin.resolve("ReceivingLevelScreenMixin.java"))
			.contains("@Inject(method = \"renderBackground\", at = @At(\"HEAD\"), cancellable = true, require = 0)"));
		// (and the engine does not depend on them: they are among the mixins it switches on without)
		assertTrue(com.comedymonkey.aetheris.mixin.AetherisMixinPlugin.NOT_DEPENDED_ON.containsKey("GuiMixin"));
		assertTrue(com.comedymonkey.aetheris.mixin.AetherisMixinPlugin.NOT_DEPENDED_ON.containsKey("ReceivingLevelScreenMixin"));
	}

	@Test
	void thePassIsAfterMotionBlurAndBeforeFrameGeneration() throws IOException {
		String client = Files.readString(SOURCES.resolve("com/comedymonkey/aetheris/integration/AetherisClient.java"));
		int blur = client.indexOf("MotionBlurring.worldFinished("), crossing = client.indexOf("PortalCrossing.worldFinished("),
			generation = client.indexOf("FrameGenerating.worldFinished(");
		assertTrue(blur > 0 && crossing > blur && generation > crossing, "motion blur, then the crossing, then frame generation");
	}
}
