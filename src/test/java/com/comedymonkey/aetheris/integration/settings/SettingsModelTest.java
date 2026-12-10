package com.comedymonkey.aetheris.integration.settings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.integration.AetherisConfig;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import net.neoforged.neoforge.common.ModConfigSpec;

/**
 * The video settings screen's rows (work list O7): each choice is read back as it was written, each row is greyed for the
 * right reason, every value of the config is on the screen or said not to be, and each has its words.
 */
class SettingsModelTest {
	private static final Path SOURCES = Path.of(System.getProperty("aetheris.mainSources"));
	private final SettingsModel model = new SettingsModel();

	/** Values of the config deliberately not on the screen, and why. */
	private static final Map<String, String> OFF_THE_SCREEN = Map.of(
		"SHOW_OVERLAY", "the overlay's mode is the Performance overlay row (DebugOverlay keeps it)",
		"JITTER", "for checking only; DLSS and the Aetheris upscaler switch it on themselves",
		"MOTION_VECTORS", "for checking only; the upscalers and frame generation switch them on themselves",
		"QUALITY_PRESET", "written by the quality slider (QualityPresets.apply), not a row",
		"SUGGESTED_FOR", "written by the first-launch suggestion (SuggestionScreen), not a row");

	private static List<Setting> rows(SettingsModel model) {
		return model.all().stream().filter(row -> row.kind != Setting.Kind.QUALITY && row.kind != Setting.Kind.FEATURES).toList();
	}

	@Test
	void everyChoiceReadsBackAsItWasWritten() {
		for (Setting row : rows(model)) {
			int count = row.kind == Setting.Kind.CHOICE ? row.choices(new TableStore()).size() : row.kind == Setting.Kind.TOGGLE ? 2 : 0;
			for (int choice = 0; choice < count; choice++) {
				TableStore store = new TableStore();
				if (row.choiceGate(store, choice) != null)
					continue;
				row.choose(store, choice);
				assertEquals(choice, row.value(store), row.id + " choice " + choice);
			}
			if (row.kind == Setting.Kind.SLIDER)
				for (int value : new int[] {row.min(), row.max()}) {
					TableStore store = new TableStore();
					row.choose(store, value);
					assertEquals(value, row.value(store), row.id + " at " + value);
				}
		}
	}

	@Test
	void theDefaultsAreChoicesNotCustom() {
		TableStore store = new TableStore();
		for (Setting row : rows(model))
			assertNotEquals(Setting.CUSTOM, row.value(store), row.id + " reads as Custom at the defaults");
		assertEquals(2, model.byId("shadows").value(store), "shadows at their default are Medium (96 blocks, 4096)");
		assertEquals(3, model.byId("lamps").value(store), "lamps at 256 blocks are Far");
		assertEquals(2, model.byId("reflections").value(store), "reflections are ray traced");
		assertEquals(3, model.byId("bounce").value(store), "bounced light at every pixel is High");
		assertEquals(3, model.byId("clouds").value(store), "Aetheris's clouds");
		assertEquals(0, model.byId("upscaler").value(store));
	}

	@Test
	void valuesSetByHandReadAsCustom() {
		TableStore store = new TableStore();
		store.set(AetherisConfig.SHADOW_DISTANCE, 100);
		assertEquals(Setting.CUSTOM, model.byId("shadows").value(store));
		store.set(AetherisConfig.SHADOWS, false);
		assertEquals(0, model.byId("shadows").value(store), "off whatever the distance");
		// a single value between the steps shows itself (the old slider left far terrain at 97 chunks)
		store.set(AetherisConfig.FAR_TERRAIN, 97);
		assertEquals(Setting.CUSTOM, model.byId("farTerrain").value(store));
		assertEquals(Text.of("aetheris.settings.customValue", Text.of("aetheris.settings.value.chunks", 97)), model.byId("farTerrain").customText(store));
	}

	@Test
	void choosingWritesOnlyWhatTheChoicePins() {
		TableStore store = new TableStore();
		model.byId("shadows").choose(store, 0);
		assertFalse(store.get(AetherisConfig.SHADOWS));
		assertEquals(96, store.get(AetherisConfig.SHADOW_DISTANCE), "the distance kept for when shadows come back");
		model.byId("shadows").choose(store, 4);
		assertEquals(256, store.get(AetherisConfig.SHADOW_DISTANCE));
		assertEquals(8192, store.get(AetherisConfig.SHADOW_RESOLUTION));
	}

	@Test
	void rowsAreGreyedUntilWhatTheyNeedIsOn() {
		TableStore store = new TableStore();
		// at the defaults on an RTX 5090, only these are greyed, each for what it waits on
		Map<String, Text> greyed = Map.of("targetFrameRate", Text.of("aetheris.settings.gate.upscaler"),
			"lampShadows", Text.of("aetheris.settings.gate.tracedLamps"), "upscalerQuality", Text.of("aetheris.settings.gate.upscaler"),
			"frameGeneration", Text.of("aetheris.settings.gate.dlss"), "exposureAdjustment", Text.of("aetheris.settings.gate.autoExposure"),
			"rayReconstruction", Text.of("aetheris.settings.gate.dlss"));
		for (Setting row : model.all())
			assertEquals(greyed.get(row.id), row.gate(store), row.id);

		store.set(AetherisConfig.ENGINE_LIGHTING, false);
		assertEquals(Text.of("aetheris.settings.gate.lighting"), model.byId("shadows").gate(store));
		assertEquals(Text.of("aetheris.settings.gate.lighting"), model.byId("bloom").gate(store));
		assertEquals(Text.of("aetheris.settings.gate.lighting"), model.byId("rayTracing").gate(store));
		assertNull(model.byId("farTerrain").gate(store), "far terrain is drawn without Aetheris lighting");

		store = new TableStore();
		store.set(AetherisConfig.ENABLED, false);
		for (Setting row : model.all())
			if (row.section.engine && !row.id.equals("clouds"))
				assertNotNull(row.gate(store), row.id + " is the engine's, and so greyed in vanilla");
		// the game's own clouds can still be chosen in vanilla; only Aetheris's are greyed
		assertNull(model.byId("clouds").gate(store));
		assertNotNull(model.byId("clouds").choiceGate(store, 3));
		assertNull(model.byId("renderDistance").gate(store), "the game's own rows stay");

		store = new TableStore();
		store.set(AetherisConfig.SHADOWS, false);
		assertEquals(Text.of("aetheris.settings.gate.shadows"), model.byId("lightShafts").gate(store));
		assertEquals(Text.of("aetheris.settings.gate.shadows"), model.byId("rayTracing").gate(store));

		store = new TableStore();
		store.set(AetherisConfig.TRACED_SHADOWS, false);
		assertEquals(Text.of("aetheris.settings.gate.tracing"), model.byId("bounce").gate(store));
		assertEquals(Text.of("aetheris.settings.gate.tracing"), model.byId("reflections").choiceGate(store, 2), "ray-traced reflections");
		assertNull(model.byId("lampShadows").gate(store), "lamp shadows count again without ray tracing");
		assertEquals(1, model.byId("reflections").value(store), "and reflections read as screen-space");

		store = new TableStore();
		assertEquals(Text.of("aetheris.settings.gate.tracedLamps"), model.byId("lampShadows").gate(store), "ray tracing shadows every lamp");
		store.set(AetherisConfig.FAR_TERRAIN, 0);
		assertEquals(Text.of("aetheris.settings.gate.farTerrain"), model.byId("tracedFarTerrain").gate(store));
		assertEquals(Text.of("aetheris.settings.gate.farTerrain"), model.byId("farDetail").gate(store));
		store.set(AetherisConfig.LOOK, 0);
		assertEquals(Text.of("aetheris.settings.gate.grade"), model.byId("portalCrossing").gate(store));
		assertEquals(Text.of("aetheris.settings.gate.autoExposure"), model.byId("exposureAdjustment").gate(store));
		assertEquals(Text.of("aetheris.settings.gate.upscaler"), model.byId("upscalerQuality").gate(store));
		assertEquals(Text.of("aetheris.settings.gate.dlss"), model.byId("frameGeneration").gate(store));
		assertEquals(Text.of("aetheris.settings.gate.fabulous"), model.byId("graphics").choiceGate(store, 2));
	}

	@Test
	void aCardThatCannotTraceOrHaveDlssIsToldSo() {
		TableStore store = new TableStore();
		store.card = TableStore.RADEON;
		assertEquals(Text.of("aetheris.settings.gate.card"), model.byId("rayTracing").gate(store));
		assertEquals(Text.of("aetheris.settings.gate.card"), model.byId("glass").gate(store));
		assertEquals(Text.of("aetheris.settings.gate.cardDlss"), model.byId("upscaler").choiceGate(store, 2));
		assertNull(model.byId("upscaler").choiceGate(store, 1), "Aetheris's own upscaler works on any card");
		assertEquals(Text.of("aetheris.settings.gate.cardFrameGeneration"), model.byId("frameGeneration").gate(store));
		assertFalse(SettingsModel.tracing(store), "no rays, whatever the config says");
		assertEquals(1, model.byId("reflections").value(store), "screen-space reflections");
		assertNull(model.byId("lampShadows").gate(store));
	}

	@Test
	void dlssStartsAtQualityAndOnlyOnceItsFileIsThere() {
		TableStore store = new TableStore();
		Setting upscaler = model.byId("upscaler"), quality = model.byId("upscalerQuality");
		assertEquals(4, quality.choices(store).size(), "Aetheris's upscaler: native, quality, balanced, performance");
		store.filesRefused = true;
		upscaler.choose(store, 2);
		assertFalse(store.get(AetherisConfig.DLSS), "not on while NVIDIA's file is missing");
		store.filesRefused = false;
		upscaler.choose(store, 2);
		assertTrue(store.get(AetherisConfig.DLSS));
		assertEquals(67, store.get(AetherisConfig.RENDER_SCALE), "a native scale becomes DLSS Quality");
		assertEquals(4, quality.choices(store).size(), "DLSS: native (DLAA), quality, balanced, performance");
		assertEquals(Text.of("aetheris.settings.value.scale", Text.of("aetheris.settings.choice.dlaa"), 100), quality.choices(store).get(0));
		assertEquals(1, quality.value(store));
		quality.choose(store, 0);
		assertEquals(100, store.get(AetherisConfig.RENDER_SCALE), "native: DLAA");
		quality.choose(store, 3);
		assertEquals(50, store.get(AetherisConfig.RENDER_SCALE));
		model.byId("frameGeneration").choose(store, 1);
		assertTrue(store.get(AetherisConfig.FRAME_GENERATION));
		assertTrue(store.get(AetherisConfig.PRESENT_THROUGH_VULKAN), "frame generation needs Vulkan presenting");
		upscaler.choose(store, 0);
		assertEquals(100, store.get(AetherisConfig.RENDER_SCALE), "no upscaler, no lowered scale");
		assertFalse(store.get(AetherisConfig.DLSS));
	}

	@Test
	void rayReconstructionNeedsDlssAndRaysAndItsFileAndThenTheDenoiserWaits() {
		TableStore store = new TableStore();
		Setting reconstruction = model.byId("rayReconstruction"), denoiser = model.byId("denoiser");
		assertNull(denoiser.gate(store), "the denoiser is chosen while rays are traced");
		assertEquals(0, denoiser.value(store), "separate filters by default");
		denoiser.choose(store, 1);
		assertEquals(1, store.get(AetherisConfig.DENOISER));
		model.byId("upscaler").choose(store, 2);
		assertNull(reconstruction.gate(store), "with DLSS and rays");
		store.filesRefused = true;
		reconstruction.choose(store, 1);
		assertFalse(store.get(AetherisConfig.RAY_RECONSTRUCTION), "not on while NVIDIA's file is missing");
		store.filesRefused = false;
		reconstruction.choose(store, 1);
		assertTrue(store.get(AetherisConfig.RAY_RECONSTRUCTION));
		assertTrue(SettingsModel.rayReconstructing(store));
		assertEquals(Text.of("aetheris.settings.gate.rayReconstructing"), denoiser.gate(store), "ray reconstruction denoises instead");
		store.set(AetherisConfig.TRACED_SHADOWS, false);
		assertEquals(Text.of("aetheris.settings.gate.tracing"), reconstruction.gate(store));
		assertFalse(SettingsModel.rayReconstructing(store), "nothing to denoise without rays");
		store.set(AetherisConfig.TRACED_SHADOWS, true);
		model.byId("upscaler").choose(store, 1);
		assertEquals(Text.of("aetheris.settings.gate.dlss"), reconstruction.gate(store));
		assertNull(denoiser.gate(store), "Aetheris's denoiser again without DLSS");
		store.card = TableStore.RADEON;
		assertEquals(Text.of("aetheris.settings.gate.cardDlss"), reconstruction.gate(store));
	}

	@Test
	void rowsForOtherModsAreShownOnlyWithThem() {
		TableStore store = new TableStore();
		assertFalse(model.byId("movingStructures").shown(store));
		assertFalse(model.byId("flywheelShadows").shown(store));
		store.mods.add("create");
		store.mods.add("flywheel");
		assertTrue(model.byId("movingStructures").shown(store));
		assertTrue(model.byId("flywheelShadows").shown(store));
	}

	@Test
	void everyValueOfTheConfigIsOnTheScreenOrSaidNotToBe() throws IllegalAccessException {
		Set<ModConfigSpec.ConfigValue<?>> written = new HashSet<>();
		for (Setting row : model.all())
			written.addAll(row.writes());
		written.add(AetherisConfig.PRESENT_THROUGH_VULKAN); // switched on with frame generation
		List<String> missing = new ArrayList<>();
		for (Field field : AetherisConfig.class.getDeclaredFields())
			if (Modifier.isStatic(field.getModifiers()) && ModConfigSpec.ConfigValue.class.isAssignableFrom(field.getType())
				&& !written.contains(field.get(null)) && !OFF_THE_SCREEN.containsKey(field.getName()))
				missing.add(field.getName());
		assertTrue(missing.isEmpty(), "not on the settings screen: " + missing);
	}

	@Test
	void resetSectionPutsTheDefaultsBack() {
		TableStore store = new TableStore();
		for (Setting row : model.in(Section.LIGHTING))
			if (row.kind == Setting.Kind.CHOICE || row.kind == Setting.Kind.TOGGLE)
				row.choose(store, 0);
		for (Setting row : model.in(Section.LIGHTING))
			row.reset(store);
		TableStore fresh = new TableStore();
		for (Setting row : model.in(Section.LIGHTING))
			assertEquals(row.value(fresh), row.value(store), row.id);
	}

	@Test
	void everyRowHasItsWords() throws IOException {
		JsonObject words = JsonParser.parseString(Files.readString(SOURCES.resolveSibling("resources").resolve("assets/aetheris/lang/en_us.json"))).getAsJsonObject();
		TableStore store = new TableStore();
		List<String> missing = new ArrayList<>();
		for (Setting row : model.all()) {
			for (String key : List.of(row.nameKey(), row.descriptionKey()))
				if (!words.has(key))
					missing.add(key);
			if (row.group() != null && !words.has("aetheris.settings.group." + row.group()))
				missing.add("aetheris.settings.group." + row.group());
			for (Text choice : row.choices(store))
				addMissing(words, choice, missing);
			if (row.kind == Setting.Kind.SLIDER)
				addMissing(words, row.valueText(row.min()), missing);
		}
		for (Section section : Section.values())
			if (!words.has("aetheris.settings.section." + section.key))
				missing.add("aetheris.settings.section." + section.key);
		for (String name : QualityPresets.NAMES)
			for (String key : List.of("aetheris.settings.quality." + name, "aetheris.settings.quality.short." + name, "aetheris.settings.quality." + name + ".desc"))
				if (!words.has(key))
					missing.add(key);
		for (QualityPresets.Feature feature : QualityPresets.FEATURES)
			if (!words.has("aetheris.settings.cost." + feature.cost()))
				missing.add("aetheris.settings.cost." + feature.cost());
		// every reason a row can be greyed for, as SettingsModel names them
		Matcher gates = Pattern.compile("GATE \\+ \"(\\w+)\"").matcher(Files.readString(SOURCES.resolve("com/comedymonkey/aetheris/integration/settings/SettingsModel.java")));
		while (gates.find())
			if (!words.has("aetheris.settings.gate." + gates.group(1)))
				missing.add("aetheris.settings.gate." + gates.group(1));
		// and the screen's own
		Matcher screen = Pattern.compile("\"(aetheris\\.settings\\.[\\w.]+)\"").matcher(Files.readString(SOURCES.resolve("com/comedymonkey/aetheris/integration/settings/SettingsScreen.java")));
		while (screen.find())
			if (!screen.group(1).endsWith(".") && !words.has(screen.group(1)))
				missing.add(screen.group(1));
		assertTrue(missing.isEmpty(), "missing from en_us.json: " + missing);
	}

	/** The game's own keys (options.*) are the game's; the mod's must be in its language file. */
	private static void addMissing(JsonObject words, Text text, List<String> missing) {
		if (!text.literal() && text.key().startsWith("aetheris.") && !words.has(text.key()))
			missing.add(text.key());
		for (Object arg : text.args())
			if (arg instanceof Text inner)
				addMissing(words, inner, missing);
	}

	/** Aetheris - OpenGL (docs/research/2026-12-09-two-modes/05-plan.md, stage 1): the rows of what Vulkan does are not there. */
	@Test
	void aetherisOpenGlHasNoRowsOfWhatVulkanDoes() {
		TableStore store = new TableStore();
		Setting mode = model.byId("renderingMode");
		assertEquals(0, mode.value(store), "an RTX card starts in Aetheris - Vulkan");
		for (String id : List.of("rayTracing", "bounce", "glass", "glassMirrors", "denoiser", "tracedFarTerrain", "rayBudget", "mobShadows", "frameGeneration",
			"rayReconstruction"))
			assertTrue(model.byId(id).shown(store), id + " is shown in Aetheris - Vulkan");
		mode.choose(store, 1);
		assertEquals(1, mode.value(store));
		assertTrue(store.get(AetherisConfig.ENABLED));
		assertEquals(com.comedymonkey.aetheris.integration.Backend.OPENGL, store.get(AetherisConfig.BACKEND));
		for (String id : List.of("rayTracing", "bounce", "glass", "glassMirrors", "denoiser", "tracedFarTerrain", "rayBudget", "mobShadows", "frameGeneration",
			"rayReconstruction"))
			assertFalse(model.byId(id).shown(store), id + " is not shown in Aetheris - OpenGL");
		assertTrue(model.in(Section.RAY_TRACING).stream().noneMatch(row -> row.shown(store)), "the Ray Tracing section is empty");
		// the choices that were Vulkan's are gone, and what the config still holds of them reads as what is drawn
		assertEquals(2, model.byId("upscaler").choices(store).size());
		assertEquals(2, model.byId("reflections").choices(store).size());
		assertEquals(1, model.byId("reflections").value(store), "screen-space, though tracedReflections is still on in the config");
		assertEquals(0, model.byId("rayTracing").value(store), "not traced, though tracedShadows is still on in the config");
		assertFalse(SettingsModel.tracing(store));
		// the lamps' shadow pictures are the live control without rays
		assertNull(model.byId("lampShadows").gate(store));
		// and back: nothing of Vulkan's settings was written by the visit
		mode.choose(store, 0);
		assertTrue(SettingsModel.tracing(store));
		assertEquals(2, model.byId("reflections").value(store));
	}

	@Test
	void dlssLeftOnIsAetherissOwnUpscalerInAetherisOpenGl() {
		TableStore store = new TableStore();
		model.byId("upscaler").choose(store, 2);
		assertEquals(2, model.byId("upscaler").value(store));
		model.byId("renderingMode").choose(store, 1);
		assertEquals(1, model.byId("upscaler").value(store), "Aetheris's own upscaler stands in for DLSS");
		assertNull(model.byId("upscalerQuality").gate(store));
		assertNull(model.byId("targetFrameRate").gate(store));
	}

	@Test
	void aCardThatCannotTraceIsOfferedAetherisOpenGlAlone() {
		TableStore store = new TableStore();
		store.card = TableStore.RADEON;
		Setting mode = model.byId("renderingMode");
		assertEquals(1, mode.value(store), "Aetheris - OpenGL, whatever the config holds");
		assertEquals(Text.of("aetheris.settings.gate.card"), mode.choiceGate(store, 0));
		assertNull(mode.choiceGate(store, 1));
		assertNull(mode.choiceGate(store, 2));
		assertFalse(model.byId("rayTracing").shown(store));
		mode.choose(store, 2);
		assertEquals(2, mode.value(store));
		assertFalse(store.get(AetherisConfig.ENABLED));
	}

	/**
	 * A game started in Aetheris - OpenGL has not asked Vulkan (review 2026-12-09, error 1): its card has nothing of Vulkan's,
	 * Aetheris - Vulkan is still offered, and Vulkan is asked once it is chosen.
	 */
	@Test
	void aGameStartedInAetherisOpenGlOffersVulkanAndAsksOnceItIsChosen() {
		TableStore store = new TableStore();
		store.probed = false;
		store.set(AetherisConfig.BACKEND, com.comedymonkey.aetheris.integration.Backend.OPENGL);
		Setting mode = model.byId("renderingMode");
		assertEquals(1, mode.value(store));
		assertFalse(store.card().rayTracing() || store.card().dlss() || store.card().frameGeneration(), "nothing of Vulkan's in Aetheris - OpenGL");
		assertEquals(2, model.byId("upscaler").choices(store).size(), "no DLSS");
		assertFalse(model.byId("frameGeneration").shown(store));
		assertNull(mode.choiceGate(store, 0), "Aetheris - Vulkan is offered, the card not yet asked");
		mode.choose(store, 0);
		assertTrue(store.probed, "asked once chosen");
		assertEquals(0, mode.value(store));
		assertTrue(model.byId("frameGeneration").shown(store));
	}

	/** The device for OpenGL 4.1 never asks Vulkan, and is not offered Aetheris - Vulkan. */
	@Test
	void theDeviceForOpenGl41IsNotOfferedAetherisVulkan() {
		TableStore store = new TableStore() {
			@Override
			public Card vulkanCard() {
				return Card.NONE;
			}
		};
		store.probed = false;
		store.set(AetherisConfig.BACKEND, com.comedymonkey.aetheris.integration.Backend.OPENGL);
		assertEquals(Text.of("aetheris.settings.gate.card"), model.byId("renderingMode").choiceGate(store, 0));
		assertEquals(1, model.byId("renderingMode").value(store));
	}

	@Test
	void whatStopsTheEngineGreysBothAetherisChoices() {
		Text reason = Text.of("aetheris.toast.blocked", "Apple M5 (OpenGL 4.1) lacks compute shaders");
		TableStore store = new TableStore() {
			@Override
			public Text engineBlocker() {
				return reason;
			}
		};
		Setting mode = model.byId("renderingMode");
		assertEquals(reason, mode.choiceGate(store, 0));
		assertEquals(reason, mode.choiceGate(store, 1));
		assertNull(mode.choiceGate(store, 2));
	}
}
