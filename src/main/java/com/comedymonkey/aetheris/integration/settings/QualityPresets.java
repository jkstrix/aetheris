package com.comedymonkey.aetheris.integration.settings;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.comedymonkey.aetheris.integration.AetherisConfig;

/**
 * The quality slider: six positions from the vanilla look to ray traced, each a choice for each of the rows below, and
 * the checklist of features under it. A preset only adds or takes away work: none pushes a look past what the owner
 * approved, and Ray traced is exactly today's defaults, so a player who turns everything on draws the same frame as
 * before the screen. Lava's look is in none of them.
 * <p>
 * The positions are first choices, to be settled with the owner from the measured cost of each feature (work list O7:
 * "when we have finished everything and gone through the optimisation pass we can measure everything and decide what
 * the slider does").
 */
public final class QualityPresets {
	public static final int VANILLA_LOOK = 0, LOW = 1, MEDIUM = 2, HIGH = 3, ULTRA = 4, RAY_TRACED = 5;
	public static final List<String> NAMES = List.of("vanillaLook", "low", "medium", "high", "ultra", "rayTraced");
	/** What the slider reads as when the settings match no preset. */
	public static final int CUSTOM = -1;

	/** The rows the presets set, in the order they are set (ray tracing before what reads it). */
	static final List<String> ROWS = List.of("engineLighting", "sky", "shadows", "rayTracing", "lamps", "reflections", "lightShafts", "bloom",
		"colourGrade", "clouds", "relief", "farTerrain", "netherAtmosphere", "textureLights", "bounce", "glass", "glassMirrors", "tracedFarTerrain", "rayBudget");

	/**
	 * Each preset's choice for each row, by the rows' order above; -1 leaves a row as it is (ray tracing's own rows,
	 * which do nothing while it is off).
	 */
	private static final int[][] TABLE = {
		// light sky shad  rt lamp refl shaf bloo grad clou reli far  neth glow boun glas mirr tfar budg
		// (glow: Glowing Textures Give Light, on by default since the owner approved it, 2026-12-08, and asked for it to go by
		// performance: off at the two lightest positions, on from medium up)
		{0, 0, 0, 0, 0, 0, 0, 0, 0, 2, 0, 0, 0, 0, -1, -1, -1, -1, -1}, // vanilla look
		{1, 1, 1, 0, 1, 0, 0, 1, 2, 2, 0, 0, 0, 0, -1, -1, -1, -1, -1}, // low
		{1, 1, 2, 0, 2, 1, 1, 2, 2, 3, 2, 2, 1, 1, -1, -1, -1, -1, -1}, // medium
		{1, 1, 3, 0, 3, 1, 2, 2, 2, 3, 2, 3, 1, 1, -1, -1, -1, -1, -1}, // high
		{1, 1, 4, 0, 3, 1, 2, 2, 2, 3, 3, 4, 1, 1, -1, -1, -1, -1, -1}, // ultra
		// today's defaults: the shadow map at its default (the rays draw the near shadows), far terrain at 96
		{1, 1, 2, 1, 3, 2, 2, 2, 2, 3, 2, 3, 1, 1, 3, 1, 1, 1, 0}, // ray traced
	};

	/**
	 * A feature of the checklist under the slider: the row it switches, the row's choice that is off, the choice it is
	 * switched on at when the last preset chosen leaves it off, and what it costs (low, medium or high: first guesses
	 * until the cost table is measured).
	 */
	public record Feature(String row, int off, int on, String cost) {}

	public static final List<Feature> FEATURES = List.of(new Feature("engineLighting", 0, 1, "medium"), new Feature("shadows", 0, 2, "high"),
		new Feature("lamps", 0, 3, "medium"), new Feature("reflections", 0, 1, "medium"), new Feature("lightShafts", 0, 2, "medium"),
		new Feature("bloom", 0, 2, "low"), new Feature("colourGrade", 0, 2, "low"), new Feature("clouds", 2, 3, "low"),
		new Feature("relief", 0, 2, "medium"), new Feature("farTerrain", 0, 3, "medium"), new Feature("netherAtmosphere", 0, 1, "low"),
		new Feature("endAtmosphere", 0, 1, "low"), new Feature("rayTracing", 0, 1, "high"), new Feature("bounce", 0, 3, "high"),
		new Feature("glass", 0, 1, "low"));

	private final SettingsModel model;

	public QualityPresets(SettingsModel model) {
		this.model = model;
	}

	/** Each row's choice in this preset; rows the preset leaves alone are not in it. */
	public Map<String, Integer> preset(int position) {
		Map<String, Integer> choices = new LinkedHashMap<>();
		for (int i = 0; i < ROWS.size(); i++)
			if (TABLE[position][i] >= 0)
				choices.put(ROWS.get(i), TABLE[position][i]);
		return choices;
	}

	/** Why a position is greyed, or null: Ray traced on a card that cannot trace. */
	public Text gate(SettingStore store, int position) {
		return position == RAY_TRACED ? SettingsModel.canTrace(store) : null;
	}

	/** Sets every row of the preset, and remembers it as the one chosen. */
	public void apply(SettingStore store, int position) {
		for (Map.Entry<String, Integer> choice : preset(position).entrySet())
			model.byId(choice.getKey()).choose(store, choice.getValue());
		store.set(AetherisConfig.QUALITY_PRESET, position);
	}

	/** Whether every row the preset sets holds its choice now. */
	public boolean matches(SettingStore store, int position) {
		for (Map.Entry<String, Integer> choice : preset(position).entrySet())
			if (model.byId(choice.getKey()).value(store) != choice.getValue())
				return false;
		return true;
	}

	/** The position the slider shows: the preset last chosen while nothing has changed since, else one that matches, else Custom. */
	public int current(SettingStore store) {
		int chosen = store.get(AetherisConfig.QUALITY_PRESET);
		if (chosen >= 0 && chosen < NAMES.size() && matches(store, chosen))
			return chosen;
		for (int position = NAMES.size() - 1; position >= 0; position--)
			if (matches(store, position))
				return position;
		return CUSTOM;
	}

	/** The slider's badge: the preset's name, or Custom with the preset it started from. */
	public Text badge(SettingStore store) {
		int now = current(store);
		if (now != CUSTOM)
			return Text.of("aetheris.settings.quality." + NAMES.get(now));
		int chosen = store.get(AetherisConfig.QUALITY_PRESET);
		return chosen >= 0 && chosen < NAMES.size() ? Text.of("aetheris.settings.quality.customFrom", Text.of("aetheris.settings.quality." + NAMES.get(chosen)))
			: Text.of("aetheris.settings.quality.custom");
	}

	/** Whether a feature is ticked: its row above its off choice (the clouds' off is the game's fancy clouds), or Custom. */
	public boolean on(SettingStore store, Feature feature) {
		int value = model.byId(feature.row()).value(store);
		return value > feature.off() || value == Setting.CUSTOM;
	}

	/**
	 * Ticks or unticks a feature. Ticked, it is set at the level the last preset chosen gives it, or its usual level when
	 * that preset leaves it off; its own section sets it finer.
	 */
	public void tick(SettingStore store, Feature feature, boolean on) {
		Setting row = model.byId(feature.row());
		if (!on) {
			row.choose(store, feature.off());
			return;
		}
		int chosen = store.get(AetherisConfig.QUALITY_PRESET);
		Integer level = chosen >= 0 && chosen < NAMES.size() ? preset(chosen).get(feature.row()) : null;
		row.choose(store, level != null && level != feature.off() ? level : feature.on());
	}

	/** Why a feature's box is greyed, or null. */
	public Text gate(SettingStore store, Feature feature) {
		Setting row = model.byId(feature.row());
		Text reason = row.gate(store);
		return reason != null ? reason : row.kind == Setting.Kind.CHOICE ? row.choiceGate(store, feature.on()) : null;
	}
}
