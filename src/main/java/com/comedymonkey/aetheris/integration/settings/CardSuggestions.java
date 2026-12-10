package com.comedymonkey.aetheris.integration.settings;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import com.comedymonkey.aetheris.integration.AetherisConfig;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * The settings suggested for the player's graphics card on first launch, and whenever the card changes: a quality slider
 * position and an upscaler, nothing else (the player's own display options are never touched). The most common cards
 * have a row of their own in assets/aetheris/card_suggestions.json; any other card follows rules on whether it is
 * integrated, whether it can trace rays and its memory. Every suggestion is a starting guess until the cost of each
 * feature is measured on real cards (work list item 1).
 */
public final class CardSuggestions {
	/** The upscaler choices, as the Upscaler row numbers them. */
	public static final int OFF = 0, AETHERIS_TAA = 1, DLSS = 2;
	/** Render scales, best first (Native, Quality, Balanced, Performance). */
	private static final int[] SCALES = {100, 67, 58, 50};
	/** Memory at or under this many megabytes counts as 8 GB or less (cards report a little under their size). */
	static final long SMALL_MB = 9000, TINY_MB = 6000;

	/**
	 * What is suggested.
	 *
	 * @param vanilla          Rendering mode Vanilla, Aetheris off until the player switches it on
	 * @param preset           the quality slider's position (QualityPresets)
	 * @param upscaler         OFF, AETHERIS_TAA or DLSS
	 * @param scale            the render scale, as a percentage
	 * @param farTerrain       the most chunks of far terrain, or -1 for what the preset gives
	 * @param noTracedFarTerrain far terrain left out of the rays, on cards with 8 GB or less
	 * @param tryRayTraced     Ray traced is worth trying too
	 * @param listed           the card has a row of its own, rather than following the rules
	 */
	public record Suggestion(boolean vanilla, int preset, int upscaler, int scale, int farTerrain, boolean noTracedFarTerrain, boolean tryRayTraced,
		boolean listed) {}

	/** A card's row: matched by its model's name, at the screen it is usually played on. */
	record Row(String match, boolean prefix, int screen, int preset, int upscaler, int scale, int farTerrain, boolean tryRayTraced, long tryFromMb,
		boolean vanilla) {}

	private final List<Row> rows;

	private CardSuggestions(List<Row> rows) {
		this.rows = rows;
	}

	/** The table, from card_suggestions.json's text. */
	public static CardSuggestions parse(String json) {
		List<Row> rows = new ArrayList<>();
		for (JsonElement element : JsonParser.parseString(json).getAsJsonObject().getAsJsonArray("cards")) {
			JsonObject card = element.getAsJsonObject();
			rows.add(new Row(card.get("match").getAsString(), card.has("prefix") && card.get("prefix").getAsBoolean(), card.get("screen").getAsInt(),
				QualityPresets.NAMES.indexOf(card.get("preset").getAsString()), List.of("off", "aetherisTaa", "dlss").indexOf(card.get("upscaler").getAsString()),
				SCALES[List.of("native", "quality", "balanced", "performance").indexOf(card.get("scale").getAsString())],
				card.has("farTerrain") ? card.get("farTerrain").getAsInt() : -1, card.has("tryRayTraced") && card.get("tryRayTraced").getAsBoolean(),
				card.has("tryRayTracedFromMb") ? card.get("tryRayTracedFromMb").getAsLong() : 0, card.has("vanilla") && card.get("vanilla").getAsBoolean()));
		}
		for (Row row : rows)
			if (row.preset() < 0 || row.upscaler() < 0)
				throw new IllegalArgumentException("card_suggestions.json: a preset or upscaler not known for " + row.match());
		return new CardSuggestions(rows);
	}

	/**
	 * A card's model as the table names it: lower case, without the maker's names, (R) and (TM), "GPU", "Super" (a Super
	 * card takes its base card's row) or the D of China's RTX 5090 D, and the RX 580's "2048SP". "NVIDIA GeForce RTX 4060
	 * Laptop GPU" is "rtx 4060 laptop"; "AMD Radeon(TM) Graphics" is "radeon graphics". What a driver adds to the name is
	 * left off first (Card.withoutDriver): "Mesa Intel(R) UHD Graphics 630 (CFL GT2)" is "uhd graphics 630".
	 */
	public static String model(String name) {
		String words = Card.withoutDriver(name).toLowerCase(Locale.ROOT).replace("(r)", " ").replace("(tm)", " ").replaceAll("[^a-z0-9 ]", " ");
		List<String> kept = new ArrayList<>();
		String[] all = words.trim().split("\\s+");
		for (int i = 0; i < all.length; i++) {
			String word = all[i];
			boolean afterNumber = i > 0 && all[i - 1].matches("\\d{4}");
			if (word.isEmpty() || List.of("nvidia", "geforce", "amd", "intel", "gpu", "super", "2048sp").contains(word) || word.equals("d") && afterNumber)
				continue;
			kept.add(word);
		}
		return String.join(" ", kept);
	}

	private Row row(String model) {
		for (Row row : rows)
			if (row.match().equals(model))
				return row;
		for (Row row : rows)
			if (row.prefix() && model.startsWith(row.match()))
				return row;
		return null;
	}

	/** The steps of screen size the suggestions know: 1080p, 1440p, 4K. */
	private static int screenStep(int height) {
		return height >= 1800 ? 2 : height >= 1260 ? 1 : 0;
	}

	/** What to suggest for this card, on a screen this many pixels high. */
	public Suggestion suggest(Card card, int screenHeight) {
		if (card.name().isEmpty())
			// no Vulkan at all: the engine's ray tracing and checks cannot run, and the card is not known
			return new Suggestion(true, QualityPresets.VANILLA_LOOK, OFF, 100, -1, false, false, false);
		String model = model(card.name());
		Row row = row(model);
		boolean listed = row != null, laptop = model.contains("laptop");
		int preset, upscaler, scale, far = -1, assumed;
		boolean tryTraced, vanilla = false;
		if (listed) {
			preset = row.preset();
			upscaler = row.upscaler();
			scale = row.scale();
			far = row.farTerrain();
			assumed = row.screen();
			tryTraced = row.tryRayTraced() && card.memoryMb() >= row.tryFromMb();
			vanilla = row.vanilla();
		} else if (card.integrated()) {
			preset = QualityPresets.VANILLA_LOOK;
			upscaler = AETHERIS_TAA;
			scale = 50;
			assumed = 1080;
			tryTraced = false;
		} else if (!card.rayTracing()) {
			boolean tiny = card.memoryMb() > 0 && card.memoryMb() < TINY_MB;
			preset = QualityPresets.LOW;
			upscaler = AETHERIS_TAA;
			scale = tiny ? 58 : 67;
			far = tiny ? 0 : -1;
			assumed = 1080;
			tryTraced = false;
		} else if (topClass(model)) {
			preset = QualityPresets.RAY_TRACED;
			upscaler = DLSS;
			scale = 67;
			assumed = 2160;
			tryTraced = false;
		} else {
			boolean small = card.memoryMb() <= SMALL_MB;
			preset = small ? QualityPresets.MEDIUM : QualityPresets.HIGH;
			upscaler = DLSS;
			scale = 67;
			assumed = small ? 1080 : 1440;
			tryTraced = false;
		}
		// laptops: one upscaler step lower than the same desktop card (their rows already are)
		if (!listed && laptop && upscaler != OFF)
			scale = stepDown(scale);
		// DLSS only where the card has it, else Aetheris's own upscaler at the same step
		if (upscaler == DLSS && !card.dlss())
			upscaler = AETHERIS_TAA;
		// more pixels than the card is usually played at: each step down a step of upscaling, or of the preset without one
		for (int step = screenStep(screenHeight) - screenStep(assumed); step > 0; step--)
			if (upscaler != OFF && scale > 50)
				scale = stepDown(scale);
			else if (preset > QualityPresets.LOW && preset != QualityPresets.RAY_TRACED)
				preset--;
		// the rules every suggestion keeps
		boolean small = card.memoryMb() > 0 && card.memoryMb() <= SMALL_MB;
		if (small) {
			far = far < 0 ? 64 : Math.min(far, 64);
			if (preset == QualityPresets.ULTRA)
				preset = QualityPresets.HIGH;
		}
		if (card.memoryMb() > 0 && card.memoryMb() < TINY_MB && !card.integrated())
			far = 0;
		if (preset == QualityPresets.RAY_TRACED && !card.rayTracing())
			preset = QualityPresets.ULTRA;
		tryTraced &= card.rayTracing() && preset != QualityPresets.RAY_TRACED;
		if (upscaler == OFF)
			scale = 100;
		return new Suggestion(vanilla, preset, upscaler, scale, far, small, tryTraced, listed);
	}

	/** The cards a suggestion may start at Ray traced on: the RTX 4080 and 4090 and the 5080 and 5090, desktop. */
	private static boolean topClass(String model) {
		return model.matches("rtx (4080|4090|5080|5090)");
	}

	private static int stepDown(int scale) {
		for (int i = 0; i + 1 < SCALES.length; i++)
			if (SCALES[i] == scale)
				return SCALES[i + 1];
		return scale;
	}

	/** Puts a suggestion into the settings. The upscaler is chosen last, as choosing DLSS may first ask to download its file. */
	public static void apply(SettingStore store, SettingsModel model, QualityPresets presets, Suggestion suggestion) {
		presets.apply(store, suggestion.preset());
		store.set(AetherisConfig.ENABLED, !suggestion.vanilla());
		if (suggestion.farTerrain() >= 0 && store.get(AetherisConfig.FAR_TERRAIN) > suggestion.farTerrain())
			store.set(AetherisConfig.FAR_TERRAIN, suggestion.farTerrain());
		if (suggestion.noTracedFarTerrain())
			store.set(AetherisConfig.TRACED_FAR_TERRAIN, false);
		store.set(AetherisConfig.RENDER_SCALE, suggestion.scale());
		model.byId("upscaler").choose(store, suggestion.upscaler());
	}

	/** What the suggestion is remembered by: the card's name and memory, asked again only when either changes. */
	public static String key(Card card) {
		return card.name() + " / " + gigabytes(card) + " GB";
	}

	/**
	 * The card's memory in whole gigabytes as it is sold: rounded up, as drivers report a little under the size (an RTX
	 * 5090's largest heap is about 31.5 GB).
	 */
	public static long gigabytes(Card card) {
		return (long) Math.ceil(card.memoryMb() / 1024.0 - 0.05);
	}
}
