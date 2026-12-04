package com.comedymonkey.aetheris.integration.settings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.integration.AetherisConfig;

/**
 * The quality slider: each position read back once chosen, one change made shows Custom from it, Ray traced is exactly
 * today's defaults (so the player who turns everything on draws what was approved, at the same cost), and the
 * checklist's boxes switch their features.
 */
class QualityPresetsTest {
	private final SettingsModel model = new SettingsModel();
	private final QualityPresets presets = new QualityPresets(model);

	@Test
	void todaysDefaultsAreRayTraced() {
		TableStore store = new TableStore();
		assertEquals(QualityPresets.RAY_TRACED, presets.current(store), "the defaults are the Ray traced preset");
		assertEquals(Text.of("aetheris.settings.quality.rayTraced"), presets.badge(store));
	}

	@Test
	void applyingRayTracedChangesNothingFromTheDefaults() {
		TableStore store = new TableStore();
		presets.apply(store, QualityPresets.RAY_TRACED);
		TableStore fresh = new TableStore();
		for (var value : store.config.keySet())
			if (value != AetherisConfig.QUALITY_PRESET)
				assertEquals(fresh.get(value), store.get(value), value.getPath().toString());
	}

	@Test
	void eachPresetReadsBackOnceChosen() {
		for (int position = 0; position < QualityPresets.NAMES.size(); position++) {
			TableStore store = new TableStore();
			presets.apply(store, position);
			assertEquals(position, presets.current(store), QualityPresets.NAMES.get(position));
			assertEquals(Text.of("aetheris.settings.quality." + QualityPresets.NAMES.get(position)), presets.badge(store));
		}
	}

	@Test
	void eachPresetCostsNoMoreThanTheOneAbove() {
		// a preset only adds or takes away work: no row's choice is higher than the next preset's, the rows' choices
		// running from off upwards (ray tracing's own rows aside, which only the top preset sets)
		for (int position = 0; position + 1 < QualityPresets.NAMES.size() - 1; position++)
			for (var choice : presets.preset(position).entrySet()) {
				Integer above = presets.preset(position + 1).get(choice.getKey());
				if (above != null)
					assertTrue(choice.getValue() <= above, choice.getKey() + " is higher in " + QualityPresets.NAMES.get(position));
			}
	}

	@Test
	void oneChangeMakesItCustomFromThePresetChosen() {
		TableStore store = new TableStore();
		presets.apply(store, QualityPresets.HIGH);
		model.byId("bloom").choose(store, 3);
		assertEquals(QualityPresets.CUSTOM, presets.current(store));
		assertEquals(Text.of("aetheris.settings.quality.customFrom", Text.of("aetheris.settings.quality.high")), presets.badge(store));
		model.byId("bloom").choose(store, 2);
		assertEquals(QualityPresets.HIGH, presets.current(store), "and back again");
	}

	@Test
	void rayTracedIsGreyedOnACardThatCannotTrace() {
		TableStore store = new TableStore();
		assertNull(presets.gate(store, QualityPresets.RAY_TRACED));
		store.card = TableStore.RADEON;
		assertNotNull(presets.gate(store, QualityPresets.RAY_TRACED));
		assertNull(presets.gate(store, QualityPresets.ULTRA));
	}

	@Test
	void theVanillaLookSwitchesEveryEffectOffButKeepsAetherisRunning() {
		TableStore store = new TableStore();
		presets.apply(store, QualityPresets.VANILLA_LOOK);
		assertTrue(store.get(AetherisConfig.ENABLED), "Aetheris still draws, so upscaling still works");
		assertFalse(store.get(AetherisConfig.ENGINE_LIGHTING));
		assertFalse(store.get(AetherisConfig.SKY));
		assertFalse(store.get(AetherisConfig.CLOUDS));
		assertEquals(0, store.get(AetherisConfig.FAR_TERRAIN));
		assertFalse(store.get(AetherisConfig.TRACED_SHADOWS));
		for (QualityPresets.Feature feature : QualityPresets.FEATURES)
			if (!feature.row().equals("endAtmosphere") && presets.gate(store, feature) == null)
				assertFalse(presets.on(store, feature), feature.row() + " is still on");
	}

	@Test
	void theChecklistSwitchesFeaturesAtThePresetsLevel() {
		TableStore store = new TableStore();
		presets.apply(store, QualityPresets.ULTRA);
		QualityPresets.Feature shadows = QualityPresets.FEATURES.stream().filter(feature -> feature.row().equals("shadows")).findFirst().orElseThrow();
		presets.tick(store, shadows, false);
		assertFalse(store.get(AetherisConfig.SHADOWS));
		assertFalse(presets.on(store, shadows));
		presets.tick(store, shadows, true);
		assertEquals(4, model.byId("shadows").value(store), "back at Ultra's shadows");
		assertEquals(QualityPresets.ULTRA, presets.current(store));

		QualityPresets.Feature clouds = QualityPresets.FEATURES.stream().filter(feature -> feature.row().equals("clouds")).findFirst().orElseThrow();
		presets.tick(store, clouds, false);
		assertEquals(2, model.byId("clouds").value(store), "the game's fancy clouds in place of Aetheris's");
		assertFalse(presets.on(store, clouds));
	}

	@Test
	void theEndsAtmosphereIsInNoPresetUntilTheOwnerHasLooked() {
		for (int position = 0; position < QualityPresets.NAMES.size(); position++)
			assertFalse(presets.preset(position).containsKey("endAtmosphere"), QualityPresets.NAMES.get(position));
	}
}
