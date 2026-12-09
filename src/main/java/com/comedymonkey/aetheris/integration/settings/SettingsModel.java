package com.comedymonkey.aetheris.integration.settings;

import static com.comedymonkey.aetheris.integration.AetherisConfig.AUTO_EXPOSURE;
import static com.comedymonkey.aetheris.integration.AetherisConfig.BACKEND;
import static com.comedymonkey.aetheris.integration.AetherisConfig.WATER_FLOW;
import static com.comedymonkey.aetheris.integration.AetherisConfig.WATER_FLOW_HIGHLIGHTS;
import static com.comedymonkey.aetheris.integration.AetherisConfig.WATER_FOAM;
import static com.comedymonkey.aetheris.integration.AetherisConfig.WATER_IMPACTS;
import static com.comedymonkey.aetheris.integration.AetherisConfig.WATER_ENTITY_SPLASHES;
import static com.comedymonkey.aetheris.integration.AetherisConfig.WATER_ITEMS_SIT;
import static com.comedymonkey.aetheris.integration.AetherisConfig.WATER_RIPPLE_SIMULATION;
import static com.comedymonkey.aetheris.integration.AetherisConfig.WATER_FLOW_REFRACTION;
import static com.comedymonkey.aetheris.integration.AetherisConfig.WATER_TURBULENCE;
import static com.comedymonkey.aetheris.integration.AetherisConfig.WATERFALL_SURFACES;
import static com.comedymonkey.aetheris.integration.AetherisConfig.WATERFALL_FOAM;
import static com.comedymonkey.aetheris.integration.AetherisConfig.WATERFALL_MIST;
import static com.comedymonkey.aetheris.integration.AetherisConfig.WATERFALL_SPRAY;
import static com.comedymonkey.aetheris.integration.AetherisConfig.BLOOM;
import static com.comedymonkey.aetheris.integration.AetherisConfig.BUILT_IN_PBR;
import static com.comedymonkey.aetheris.integration.AetherisConfig.CLOUDS;
import static com.comedymonkey.aetheris.integration.AetherisConfig.DENOISER;
import static com.comedymonkey.aetheris.integration.AetherisConfig.DLSS;
import static com.comedymonkey.aetheris.integration.AetherisConfig.ENABLED;
import static com.comedymonkey.aetheris.integration.AetherisConfig.END_ATMOSPHERE;
import static com.comedymonkey.aetheris.integration.AetherisConfig.ENGINE_LIGHTING;
import static com.comedymonkey.aetheris.integration.AetherisConfig.ENTITY_SHADOWS;
import static com.comedymonkey.aetheris.integration.AetherisConfig.EXPOSURE_COMPENSATION;
import static com.comedymonkey.aetheris.integration.AetherisConfig.FAR_DETAIL;
import static com.comedymonkey.aetheris.integration.AetherisConfig.FAR_TERRAIN;
import static com.comedymonkey.aetheris.integration.AetherisConfig.FLYWHEEL_BACKEND;
import static com.comedymonkey.aetheris.integration.AetherisConfig.FLYWHEEL_SHADOWS;
import static com.comedymonkey.aetheris.integration.AetherisConfig.FRAME_GENERATION;
import static com.comedymonkey.aetheris.integration.AetherisConfig.GLASS_MIRRORS;
import static com.comedymonkey.aetheris.integration.AetherisConfig.GPU_DEBUG;
import static com.comedymonkey.aetheris.integration.AetherisConfig.HELD_LIGHTS;
import static com.comedymonkey.aetheris.integration.AetherisConfig.ITEM_LIGHTS;
import static com.comedymonkey.aetheris.integration.AetherisConfig.LAMP_DISTANCE;
import static com.comedymonkey.aetheris.integration.AetherisConfig.LIGHT_SHADOWS;
import static com.comedymonkey.aetheris.integration.AetherisConfig.LIGHT_SOURCES;
import static com.comedymonkey.aetheris.integration.AetherisConfig.LOOK;
import static com.comedymonkey.aetheris.integration.AetherisConfig.MENUS;
import static com.comedymonkey.aetheris.integration.AetherisConfig.HUD;
import static com.comedymonkey.aetheris.integration.AetherisConfig.MOTION_BLUR;
import static com.comedymonkey.aetheris.integration.AetherisConfig.MOTION_BLUR_SHUTTER;
import static com.comedymonkey.aetheris.integration.AetherisConfig.MOVING_STRUCTURES;
import static com.comedymonkey.aetheris.integration.AetherisConfig.NETHER_ATMOSPHERE;
import static com.comedymonkey.aetheris.integration.AetherisConfig.PARALLAX;
import static com.comedymonkey.aetheris.integration.AetherisConfig.PARALLAX_DEPTH;
import static com.comedymonkey.aetheris.integration.AetherisConfig.PARALLAX_SHADOWS;
import static com.comedymonkey.aetheris.integration.AetherisConfig.PORTAL_CROSSING;
import static com.comedymonkey.aetheris.integration.AetherisConfig.PRESENT_THROUGH_VULKAN;
import static com.comedymonkey.aetheris.integration.AetherisConfig.RAY_RECONSTRUCTION;
import static com.comedymonkey.aetheris.integration.AetherisConfig.REFLECTIONS;
import static com.comedymonkey.aetheris.integration.AetherisConfig.RELIGHT_ENTITIES;
import static com.comedymonkey.aetheris.integration.AetherisConfig.RENDER_SCALE;
import static com.comedymonkey.aetheris.integration.AetherisConfig.SHADOWS;
import static com.comedymonkey.aetheris.integration.AetherisConfig.SHADOW_DISTANCE;
import static com.comedymonkey.aetheris.integration.AetherisConfig.SHADOW_RESOLUTION;
import static com.comedymonkey.aetheris.integration.AetherisConfig.SKY;
import static com.comedymonkey.aetheris.integration.AetherisConfig.TARGET_FRAME_RATE;
import static com.comedymonkey.aetheris.integration.AetherisConfig.TEXTURE_LIGHTS;
import static com.comedymonkey.aetheris.integration.AetherisConfig.TEMPORAL_UPSCALER;
import static com.comedymonkey.aetheris.integration.AetherisConfig.TRACED_BOUNCE;
import static com.comedymonkey.aetheris.integration.AetherisConfig.TRACED_BOUNCE_RAYS;
import static com.comedymonkey.aetheris.integration.AetherisConfig.TRACED_FAINT_LAMPS;
import static com.comedymonkey.aetheris.integration.AetherisConfig.TRACED_FAR_TERRAIN;
import static com.comedymonkey.aetheris.integration.AetherisConfig.TRACED_LAMP_RAYS;
import static com.comedymonkey.aetheris.integration.AetherisConfig.TRACED_REFLECTIONS;
import static com.comedymonkey.aetheris.integration.AetherisConfig.TRACED_REFRACTION;
import static com.comedymonkey.aetheris.integration.AetherisConfig.TRACED_SHADOWS;
import static com.comedymonkey.aetheris.integration.AetherisConfig.VOLUMETRIC;
import static com.comedymonkey.aetheris.integration.AetherisConfig.VRAM_BUDGET_MB;
import static com.comedymonkey.aetheris.integration.AetherisConfig.WATER_RIPPLES;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.IntFunction;

import com.comedymonkey.aetheris.integration.Backend;
import com.comedymonkey.aetheris.integration.settings.Setting.Pin;

/**
 * Every row of the settings screen, section by section, with what each needs before it can be changed. The one table of
 * the settings' dependencies, which before lived only in the config's comments ("Needs engineLighting."). The video
 * sections come first; the rest are the game's own Options screen and its sub-screens, folded in (modern menus, batch 3:
 * docs/analysis/2026-12-04-modern-menus.md).
 * <p>
 * The design and what was built: docs/analysis/2026-12-04-settings-screen.md (work list item O7).
 */
public final class SettingsModel {
	private static final String GATE = "aetheris.settings.gate.";
	private static final String CHOICE = "aetheris.settings.choice.";
	private static final String VALUE = "aetheris.settings.value.";

	/** The render scales offered, best first (upscale.RenderScale's steps): DLSS starts at Quality. */
	// (DLSS at 100 is DLAA: NVIDIA's anti-aliasing at the window's size, offered as Native (DLAA))
	static final int[] AETHERIS_SCALES = {100, 67, 58, 50}, DLSS_SCALES = {100, 67, 58, 50};
	/** Where DLSS starts when switched on: Quality (native, DLAA, is chosen in the quality row). */
	static final int DLSS_START = 67;
	/** Far terrain's detail distances, in blocks (FR4): near is coarser and cheaper, far finer. */
	static final int[] FAR_DETAILS = {192, 384, 768};
	/** The frame rates a target may be set at, frames a second shown; 0 for none. */
	static final int[] TARGET_RATES = {0, 60, 90, 120, 144, 165, 200, 240};

	private final List<Setting> settings = new ArrayList<>();

	public SettingsModel() {
		rendering();
		display();
		world();
		upscaling();
		lighting();
		rayTracing();
		atmosphere();
		materials();
		water();
		camera();
		advanced();
		sound();
		movement();
		mouse();
		keyBinds();
		chat();
		language();
		text();
		accessibility();
		menus();
		skin();
		online();
		telemetry();
		add(Setting.special(Section.RESOURCE_PACKS, "resourcePacks", Setting.Kind.PACKS));
		credits();
		add(Setting.special(Section.MOD_BUTTONS, "modButtons", Setting.Kind.MOD_BUTTONS));
	}

	public List<Setting> all() {
		return settings;
	}

	public List<Setting> in(Section section) {
		return settings.stream().filter(setting -> setting.in(section)).toList();
	}

	public Setting byId(String id) {
		for (Setting setting : settings)
			if (setting.id.equals(id))
				return setting;
		throw new IllegalArgumentException("no setting " + id);
	}

	private Setting add(Setting setting) {
		settings.add(setting);
		return setting;
	}

	// ---- what rows need: each gives the reason it is not had, or null

	static Text vanilla(SettingStore store) {
		return store.get(ENABLED) ? null : Text.of(GATE + "vanilla");
	}

	static Text lighting(SettingStore store) {
		Text before = vanilla(store);
		return before != null ? before : store.get(ENGINE_LIGHTING) ? null : Text.of(GATE + "lighting");
	}

	static Text shadows(SettingStore store) {
		Text before = lighting(store);
		return before != null ? before : store.get(SHADOWS) ? null : Text.of(GATE + "shadows");
	}

	static Text lamps(SettingStore store) {
		Text before = lighting(store);
		return before != null ? before : store.get(LIGHT_SOURCES) ? null : Text.of(GATE + "lamps");
	}

	/**
	 * Whether the mode is Aetheris - Vulkan in effect: chosen, on a card that traces rays and shares memory with OpenGL
	 * (every card DLSS runs on is one). Otherwise it is Aetheris - OpenGL, in which the rows of what Vulkan does are not
	 * shown at all (docs/research/2026-12-09-two-modes/05-plan.md, stage 1). On the device for OpenGL 4.1 no card is
	 * looked at through Vulkan, so the store's card traces nothing and this is false.
	 */
	public static boolean vulkan(SettingStore store) {
		return store.get(BACKEND) == Backend.VULKAN && store.card().rayTracing();
	}

	/**
	 * Whether Aetheris - Vulkan is offered: on a card that traces rays, or one not yet asked (a game started in Aetheris -
	 * OpenGL has not asked Vulkan, and asks once it is chosen). Never on the device for OpenGL 4.1.
	 */
	static boolean vulkanOffered(SettingStore store) {
		Card card = store.vulkanCard();
		return card == null || card.rayTracing();
	}

	/** Whether DLSS is the upscaler: its setting, in Aetheris - Vulkan (AetherisConfig.dlss). */
	static boolean dlss(SettingStore store) {
		return store.get(DLSS) && vulkan(store);
	}

	/** Whether Aetheris's own upscaler is in use: its setting, or DLSS's in Aetheris - OpenGL, where it stands in for DLSS. */
	static boolean temporalUpscaler(SettingStore store) {
		return store.get(TEMPORAL_UPSCALER) || store.get(DLSS) && !vulkan(store);
	}

	/** What the Ray tracing checkbox itself needs: Aetheris - Vulkan, a card that traces, Aetheris lighting, and shadows. */
	static Text canTrace(SettingStore store) {
		if (store.get(BACKEND) != Backend.VULKAN)
			return Text.of(GATE + "openGl");
		if (!store.card().rayTracing())
			return Text.of(GATE + "card");
		return shadows(store);
	}

	/** What a ray-traced feature needs: ray tracing, and all it needs. */
	static Text traced(SettingStore store) {
		Text before = canTrace(store);
		return before != null ? before : store.get(TRACED_SHADOWS) ? null : Text.of(GATE + "tracing");
	}

	/** Whether rays are traced: the setting is on and everything it needs is there. */
	public static boolean tracing(SettingStore store) {
		return traced(store) == null;
	}

	/** Whether DLSS Ray Reconstruction denoises: its setting on, with DLSS and the rays it denoises. */
	public static boolean rayReconstructing(SettingStore store) {
		return store.get(RAY_RECONSTRUCTION) && dlss(store) && store.card().dlss() && tracing(store);
	}

	private static Text farTerrain(SettingStore store) {
		return store.get(FAR_TERRAIN) > 0 ? null : Text.of(GATE + "farTerrain");
	}

	// ---- labels

	private static Text choice(String name) {
		return Text.of(CHOICE + name);
	}

	private static Text off() {
		return choice("off");
	}

	private static Text chunks(int count) {
		return Text.of(VALUE + "chunks", count);
	}

	private static Text percent(int value) {
		return Text.of(VALUE + "percent", value);
	}

	private static int[] range(int from, int to, int step) {
		int[] values = new int[(to - from) / step + 1];
		for (int i = 0; i < values.length; i++)
			values[i] = from + i * step;
		return values;
	}

	// ---- the sections

	private void rendering() {
		Section here = Section.RENDERING;
		// Aetheris - Vulkan, Aetheris - OpenGL, or the game's own drawing. Vulkan is offered only on a card it gives something
		// on (one that traces rays); on any other, Aetheris is Aetheris - OpenGL whatever the config holds.
		add(Setting.choice(here, "renderingMode", store -> List.of(choice("aetherisVulkan"), choice("aetherisOpenGl"), choice("vanilla")),
			store -> !store.get(ENABLED) ? 2 : vulkan(store) ? 0 : 1, (store, choice) -> {
				store.set(ENABLED, choice != 2);
				if (choice != 2)
					store.set(BACKEND, choice == 0 ? Backend.VULKAN : Backend.OPENGL);
				if (choice == 0)
					store.vulkanChosen();
			}).writes(ENABLED, BACKEND)
			.choiceGate((store, choice) -> choice == 2 ? null : store.engineBlocker() != null ? store.engineBlocker()
				: choice == 0 && !vulkanOffered(store) ? Text.of(GATE + "card") : null));
		add(Setting.special(here, "quality", Setting.Kind.QUALITY).gate(SettingsModel::vanilla));
		add(Setting.special(here, "features", Setting.Kind.FEATURES).gate(SettingsModel::vanilla));
		// (work list O8: the render scale moved between the upscaler's steps to hold it, upscale.FrameRateTarget)
		add(Setting.steps(here, "targetFrameRate", TARGET_FRAME_RATE, TARGET_RATES, rate -> rate == 0 ? off() : Text.of(VALUE + "fps", rate))
			.gate(SettingsModel::vanilla)
			.gate(store -> dlss(store) || temporalUpscaler(store) ? null : Text.of(GATE + "upscaler")));
	}

	private void display() {
		Section here = Section.DISPLAY;
		add(Setting.choice(here, "resolution", store -> {
			List<Text> choices = new ArrayList<>();
			choices.add(choice("current"));
			choices.addAll(store.resolutions());
			return choices;
		}, store -> store.get(GameOption.RESOLUTION) + 1, (store, choice) -> store.set(GameOption.RESOLUTION, choice - 1))
			.gate(store -> store.resolutions().isEmpty() ? Text.of(GATE + "noMonitor") : null)
			.resetBy(store -> store.set(GameOption.RESOLUTION, -1)));
		add(Setting.steps(here, "windowMode", GameOption.FULLSCREEN, new int[] {0, 1}, on -> choice(on == 0 ? "windowed" : "fullscreen")));
		add(Setting.toggle(here, "vsync", GameOption.VSYNC));
		add(Setting.steps(here, "frameRateLimit", GameOption.FRAME_RATE_LIMIT, new int[] {30, 60, 90, 120, 160, 200, 240, 260},
			rate -> rate >= 260 ? choice("unlimited") : Text.of(VALUE + "fps", rate)));
		add(Setting.choice(here, "guiScale", store -> {
			List<Text> choices = new ArrayList<>();
			choices.add(choice("auto"));
			for (int scale = 1; scale <= store.largestGuiScale(); scale++)
				choices.add(Text.literal(Integer.toString(scale)));
			return choices;
		}, store -> Math.min(store.get(GameOption.GUI_SCALE), store.largestGuiScale()), (store, choice) -> store.set(GameOption.GUI_SCALE, choice))
			.resetBy(store -> store.set(GameOption.GUI_SCALE, 0)));
		add(Setting.slider(here, "brightness", GameOption.GAMMA, 0, 100, 1, SettingsModel::percent));
		add(Setting.steps(here, "menuBlur", GameOption.MENU_BLUR, new int[] {0, 2, 5, 10},
			blur -> blur == 0 ? off() : choice(blur == 2 ? "low" : blur == 5 ? "normal" : "high")).alsoIn(Section.ACCESSIBILITY));
	}

	private void world() {
		Section here = Section.WORLD;
		add(Setting.slider(here, "renderDistance", GameOption.RENDER_DISTANCE, 2, 32, 1, SettingsModel::chunks).applyOnRelease());
		add(Setting.slider(here, "simulationDistance", GameOption.SIMULATION_DISTANCE, 5, 32, 1, SettingsModel::chunks).applyOnRelease());
		add(Setting.steps(here, "farTerrain", FAR_TERRAIN, new int[] {0, 32, 64, 96, 128}, reach -> reach == 0 ? off() : chunks(reach))
			.gate(SettingsModel::vanilla));
		add(Setting.steps(here, "farDetail", FAR_DETAIL, FAR_DETAILS, blocks -> choice(blocks == FAR_DETAILS[0] ? "near" : blocks == FAR_DETAILS[1] ? "normal" : "far"))
			.gate(SettingsModel::vanilla).gate(SettingsModel::farTerrain));
		add(Setting.slider(here, "entityDistance", GameOption.ENTITY_DISTANCE, 50, 500, 25, SettingsModel::percent));
		add(Setting.steps(here, "particles", GameOption.PARTICLES, new int[] {0, 1, 2},
			level -> Text.of(level == 0 ? "options.particles.all" : level == 1 ? "options.particles.decreased" : "options.particles.minimal")));
		add(Setting.steps(here, "biomeBlend", GameOption.BIOME_BLEND, range(0, 7, 1),
			radius -> radius == 0 ? off() : Text.of(VALUE + "square", radius * 2 + 1, radius * 2 + 1)));
		add(Setting.steps(here, "mipmaps", GameOption.MIPMAPS, range(0, 4, 1), level -> level == 0 ? off() : Text.literal(Integer.toString(level))));
		add(Setting.toggle(here, "roundShadows", GameOption.ENTITY_SHADOWS));
		// (the game's own option, so in a section that stays while Rendering mode is Vanilla)
		add(Setting.toggle(here, "smoothLighting", GameOption.AMBIENT_OCCLUSION));
		add(Setting.toggle(here, "movingStructures", MOVING_STRUCTURES).gate(SettingsModel::vanilla)
			.shownWhen(store -> store.modLoaded("create") || store.modLoaded("sable")));
	}

	private void upscaling() {
		Section here = Section.UPSCALING;
		add(Setting.choice(here, "upscaler", store -> vulkan(store) ? List.of(off(), choice("aetherisTaa"), choice("dlss")) : List.of(off(), choice("aetherisTaa")),
			store -> dlss(store) ? 2 : temporalUpscaler(store) ? 1 : 0, (store, choice) -> {
				if (choice == 0) {
					store.set(DLSS, false);
					store.set(TEMPORAL_UPSCALER, false);
					store.set(RENDER_SCALE, 100);
				} else if (choice == 1) {
					store.set(DLSS, false);
					store.set(TEMPORAL_UPSCALER, true);
				} else
					// (on only once NVIDIA's file is there; DLSS starts at Quality, so a native scale becomes Quality)
					store.withNvidiaFiles(false, () -> {
						store.set(TEMPORAL_UPSCALER, false);
						store.set(DLSS, true);
						if (store.get(RENDER_SCALE) > DLSS_START)
							store.set(RENDER_SCALE, DLSS_START);
					});
			}).writes(DLSS, TEMPORAL_UPSCALER, RENDER_SCALE)
			.gate(SettingsModel::vanilla)
			.choiceGate((store, choice) -> choice == 2 && !store.card().dlss() ? Text.of(GATE + "cardDlss") : null));
		add(Setting.choice(here, "upscalerQuality", store -> {
			List<Text> choices = new ArrayList<>();
			for (int scale : dlss(store) ? DLSS_SCALES : AETHERIS_SCALES)
				choices.add(Text.of(VALUE + "scale", choice(scaleName(scale, dlss(store))), scale));
			return choices;
		}, store -> {
			int[] scales = dlss(store) ? DLSS_SCALES : AETHERIS_SCALES;
			for (int i = 0; i < scales.length; i++)
				if (scales[i] == store.get(RENDER_SCALE))
					return i;
			return Setting.CUSTOM;
		}, (store, choice) -> store.set(RENDER_SCALE, (dlss(store) ? DLSS_SCALES : AETHERIS_SCALES)[choice])).writes(RENDER_SCALE)
			.gate(SettingsModel::vanilla)
			.gate(store -> dlss(store) || temporalUpscaler(store) ? null : Text.of(GATE + "upscaler")));
		add(Setting.toggle(here, "frameGeneration", store -> store.get(FRAME_GENERATION), (store, on) -> {
			if (on == 0)
				store.set(FRAME_GENERATION, false);
			else
				// (it needs the picture presented through Vulkan, which is switched on with it and left on after)
				store.withNvidiaFiles(true, () -> {
					store.set(PRESENT_THROUGH_VULKAN, true);
					store.set(FRAME_GENERATION, true);
				});
		}).writes(FRAME_GENERATION)
			.gate(SettingsModel::vanilla)
			.gate(store -> store.card().frameGeneration() ? null : Text.of(GATE + "cardFrameGeneration"))
			.gate(store -> store.get(DLSS) ? null : Text.of(GATE + "dlss"))
			.shownWhen(SettingsModel::vulkan));
		// (DLSS Ray Reconstruction: in DLSS's place while the rays are traced; on only once NVIDIA's file of it is there)
		add(Setting.toggle(here, "rayReconstruction", store -> store.get(RAY_RECONSTRUCTION), (store, on) -> {
			if (on == 0)
				store.set(RAY_RECONSTRUCTION, false);
			else
				store.withNvidiaFiles(SettingStore.NvidiaFiles.RAY_RECONSTRUCTION, () -> store.set(RAY_RECONSTRUCTION, true));
		}).writes(RAY_RECONSTRUCTION)
			.gate(SettingsModel::vanilla)
			.gate(store -> store.card().dlss() ? null : Text.of(GATE + "cardDlss"))
			.gate(store -> store.get(DLSS) ? null : Text.of(GATE + "dlss"))
			.gate(store -> tracing(store) ? null : Text.of(GATE + "tracing"))
			.shownWhen(SettingsModel::vulkan));
		add(Setting.pinned(here, "motionBlur", Pin.of(off(), MOTION_BLUR, false), Pin.of(choice("low"), MOTION_BLUR, true, MOTION_BLUR_SHUTTER, 25),
			Pin.of(choice("medium"), MOTION_BLUR, true, MOTION_BLUR_SHUTTER, 50), Pin.of(choice("high"), MOTION_BLUR, true, MOTION_BLUR_SHUTTER, 75))
			.gate(SettingsModel::vanilla));
	}

	/** A render scale's name: native, quality, balanced, performance (as upscale.RenderScale.stepName). */
	static String scaleName(int scale) {
		return scaleName(scale, false);
	}

	/** The name of a step, with DLSS's native step named DLAA. */
	static String scaleName(int scale, boolean dlss) {
		return scale >= 100 ? (dlss ? "dlaa" : "native") : scale >= 67 ? "quality" : scale >= 58 ? "balanced" : "performance";
	}

	private void lighting() {
		Section here = Section.LIGHTING;
		add(Setting.toggle(here, "engineLighting", ENGINE_LIGHTING).gate(SettingsModel::vanilla));
		add(Setting.pinned(here, "shadows", Pin.of(off(), SHADOWS, false),
			Pin.of(choice("low"), SHADOWS, true, SHADOW_DISTANCE, 64, SHADOW_RESOLUTION, 2048),
			Pin.of(choice("medium"), SHADOWS, true, SHADOW_DISTANCE, 96, SHADOW_RESOLUTION, 4096),
			Pin.of(choice("high"), SHADOWS, true, SHADOW_DISTANCE, 128, SHADOW_RESOLUTION, 4096),
			Pin.of(choice("ultra"), SHADOWS, true, SHADOW_DISTANCE, 256, SHADOW_RESOLUTION, 8192))
			.gate(SettingsModel::lighting));
		// (true shapes by rays only: without them creatures have the game's round patch, so the row is Aetheris - Vulkan's)
		add(Setting.toggle(here, "mobShadows", ENTITY_SHADOWS).gate(SettingsModel::shadows).shownWhen(SettingsModel::vulkan));
		add(Setting.pinned(here, "lamps", Pin.of(off(), LIGHT_SOURCES, false), Pin.of(choice("near"), LIGHT_SOURCES, true, LAMP_DISTANCE, 48),
			Pin.of(choice("medium"), LIGHT_SOURCES, true, LAMP_DISTANCE, 96), Pin.of(choice("far"), LIGHT_SOURCES, true, LAMP_DISTANCE, 256))
			.gate(SettingsModel::lighting));
		add(Setting.steps(here, "lampShadows", LIGHT_SHADOWS, new int[] {0, 2, 4, 8}, count -> count == 0 ? off() : Text.literal(Integer.toString(count)))
			.gate(SettingsModel::lamps).gate(store -> tracing(store) ? Text.of(GATE + "tracedLamps") : null));
		add(Setting.toggle(here, "heldLights", HELD_LIGHTS).gate(SettingsModel::lamps));
		add(Setting.choice(here, "reflections", store -> vulkan(store) ? List.of(off(), choice("screenSpace"), choice("rayTraced")) : List.of(off(), choice("screenSpace")),
			store -> !store.get(REFLECTIONS) ? 0 : store.get(TRACED_REFLECTIONS) && tracing(store) ? 2 : 1, (store, choice) -> {
				store.set(REFLECTIONS, choice > 0);
				if (choice > 0)
					store.set(TRACED_REFLECTIONS, choice == 2);
			}).writes(REFLECTIONS, TRACED_REFLECTIONS)
			.gate(SettingsModel::lighting)
			.choiceGate((store, choice) -> choice == 2 ? traced(store) : null));
		add(Setting.toggle(here, "entityLighting", RELIGHT_ENTITIES).gate(SettingsModel::lighting));
	}

	private void rayTracing() {
		Section here = Section.RAY_TRACING;
		// (off in Aetheris - OpenGL whatever the config holds, so the quality presets read it as it is drawn)
		add(Setting.toggle(here, "rayTracing", store -> store.get(TRACED_SHADOWS) && store.get(BACKEND) == Backend.VULKAN,
			(store, on) -> store.set(TRACED_SHADOWS, on != 0)).writes(TRACED_SHADOWS)
			.gate(SettingsModel::canTrace).shownWhen(SettingsModel::vulkan));
		add(Setting.pinned(here, "bounce", Pin.of(off(), TRACED_BOUNCE, 0), Pin.of(choice("low"), TRACED_BOUNCE, 100, TRACED_BOUNCE_RAYS, 4),
			Pin.of(choice("medium"), TRACED_BOUNCE, 100, TRACED_BOUNCE_RAYS, 2), Pin.of(choice("high"), TRACED_BOUNCE, 100, TRACED_BOUNCE_RAYS, 1))
			.gate(SettingsModel::traced).shownWhen(SettingsModel::vulkan));
		add(Setting.toggle(here, "glass", TRACED_REFRACTION).gate(SettingsModel::traced).shownWhen(SettingsModel::vulkan));
		add(Setting.toggle(here, "glassMirrors", GLASS_MIRRORS).gate(SettingsModel::traced)
			.gate(store -> store.get(REFLECTIONS) && store.get(TRACED_REFLECTIONS) ? null : Text.of(GATE + "tracedReflections"))
			.shownWhen(SettingsModel::vulkan));
		// (how the traced light is steadied; Ray Reconstruction, while it is in use, denoises in their place)
		add(Setting.steps(here, "denoiser", DENOISER, new int[] {0, 1}, mode -> choice(mode == 0 ? "separate" : "shared")).gate(SettingsModel::traced)
			.gate(store -> rayReconstructing(store) ? Text.of(GATE + "rayReconstructing") : null).shownWhen(SettingsModel::vulkan));
		add(Setting.toggle(here, "tracedFarTerrain", TRACED_FAR_TERRAIN).gate(SettingsModel::traced).gate(SettingsModel::farTerrain)
			.shownWhen(SettingsModel::vulkan));
		add(Setting.pinned(here, "rayBudget", Pin.of(choice("full"), TRACED_LAMP_RAYS, 1, TRACED_FAINT_LAMPS, 1),
			Pin.of(choice("balanced"), TRACED_LAMP_RAYS, 1, TRACED_FAINT_LAMPS, 2), Pin.of(choice("fast"), TRACED_LAMP_RAYS, 2, TRACED_FAINT_LAMPS, 1))
			.gate(SettingsModel::traced).shownWhen(SettingsModel::vulkan));
		add(Setting.toggle(here, "flywheelShadows", FLYWHEEL_SHADOWS).gate(SettingsModel::traced)
			.gate(store -> store.get(FLYWHEEL_BACKEND) ? null : Text.of(GATE + "flywheel"))
			.shownWhen(SettingsModel::vulkan).shownWhen(store -> store.modLoaded("flywheel")));
	}

	private void atmosphere() {
		Section here = Section.ATMOSPHERE;
		add(Setting.pinned(here, "sky", Pin.of(choice("vanilla"), SKY, false), Pin.of(choice("aetheris"), SKY, true)).gate(SettingsModel::lighting));
		// one setting for the game's clouds and Aetheris's (the owner: "there are now two cloud settings"); Aetheris's are
		// drawn only while the game's are not off, so choosing them switches the game's on as well
		add(Setting.choice(here, "clouds", store -> List.of(off(), choice("fast"), choice("fancy"), choice("aetheris")),
			store -> store.get(GameOption.CLOUDS) == 0 ? 0 : store.get(CLOUDS) ? 3 : store.get(GameOption.CLOUDS), (store, choice) -> {
				store.set(GameOption.CLOUDS, Math.min(choice, 2));
				if (choice != 0)
					store.set(CLOUDS, choice == 3);
			}).writes(CLOUDS)
			.choiceGate((store, choice) -> choice == 3 ? lighting(store) : null)
			.resetBy(store -> {
				store.set(GameOption.CLOUDS, GameOption.CLOUDS.defaultValue);
				store.set(CLOUDS, CLOUDS.getDefault());
			}));
		int[] strengths = {0, 50, 100, 150};
		add(Setting.steps(here, "lightShafts", VOLUMETRIC, strengths, SettingsModel::strength).gate(SettingsModel::shadows));
		add(Setting.steps(here, "bloom", BLOOM, strengths, SettingsModel::strength).gate(SettingsModel::lighting));
		add(Setting.steps(here, "colourGrade", LOOK, new int[] {0, 50, 100}, SettingsModel::strength).gate(SettingsModel::lighting));
		add(Setting.toggle(here, "portalCrossing", PORTAL_CROSSING).gate(SettingsModel::lighting)
			.gate(store -> store.get(LOOK) > 0 ? null : Text.of(GATE + "grade")));
		add(Setting.pinned(here, "exposure", Pin.of(choice("fixed"), AUTO_EXPOSURE, false), Pin.of(choice("automatic"), AUTO_EXPOSURE, true))
			.gate(SettingsModel::lighting));
		add(Setting.steps(here, "exposureAdjustment", EXPOSURE_COMPENSATION, range(-20, 20, 5),
			tenths -> Text.of(VALUE + "stops", String.format(Locale.ROOT, "%+.1f", tenths / 10.0)))
			.gate(SettingsModel::lighting).gate(store -> store.get(AUTO_EXPOSURE) ? null : Text.of(GATE + "autoExposure")));
		add(Setting.toggle(here, "netherAtmosphere", NETHER_ATMOSPHERE).gate(SettingsModel::lighting).group("dimensions"));
		add(Setting.toggle(here, "endAtmosphere", END_ATMOSPHERE).gate(SettingsModel::lighting).group("dimensions"));
	}

	/** A strength's name: off, subtle (50%), normal (100%, the approved look), high (150%). */
	private static Text strength(int percent) {
		return percent == 0 ? off() : choice(percent < 100 ? "subtle" : percent == 100 ? "normal" : "high");
	}

	private void materials() {
		Section here = Section.MATERIALS;
		add(Setting.toggle(here, "builtInPbr", BUILT_IN_PBR).gate(SettingsModel::lighting));
		add(Setting.pinned(here, "relief", Pin.of(off(), PARALLAX, false), Pin.of(choice("shallow"), PARALLAX, true, PARALLAX_DEPTH, 50),
			Pin.of(choice("normal"), PARALLAX, true, PARALLAX_DEPTH, 100), Pin.of(choice("deep"), PARALLAX, true, PARALLAX_DEPTH, 150))
			.gate(SettingsModel::lighting));
		add(Setting.toggle(here, "reliefShadows", PARALLAX_SHADOWS).gate(SettingsModel::lighting)
			.gate(store -> store.get(PARALLAX) ? null : Text.of(GATE + "relief")));
		add(Setting.toggle(here, "itemLights", ITEM_LIGHTS).gate(SettingsModel::lamps));
		add(Setting.toggle(here, "textureLights", TEXTURE_LIGHTS).gate(SettingsModel::lighting));
	}

	/** Water: its waves, and living water's switches (integration.terrain.LivingWater), each of which needs the waves. */
	private void water() {
		Section here = Section.WATER;
		add(Setting.toggle(here, "waterWaves", WATER_RIPPLES).gate(SettingsModel::lighting));
		add(Setting.toggle(here, "waterFlow", WATER_FLOW).gate(SettingsModel::waves));
		add(Setting.toggle(here, "waterTurbulence", WATER_TURBULENCE).gate(SettingsModel::flow));
		add(Setting.toggle(here, "waterfallSurfaces", WATERFALL_SURFACES).gate(SettingsModel::waves));
		add(Setting.toggle(here, "waterFlowRefraction", WATER_FLOW_REFRACTION).gate(SettingsModel::flow));
		add(Setting.toggle(here, "waterFlowHighlights", WATER_FLOW_HIGHLIGHTS).gate(SettingsModel::flow));
		add(Setting.toggle(here, "waterImpacts", WATER_IMPACTS).gate(SettingsModel::flow));
		add(Setting.toggle(here, "waterFoam", WATER_FOAM).gate(SettingsModel::flow));
		add(Setting.toggle(here, "waterRippleSimulation", WATER_RIPPLE_SIMULATION).gate(SettingsModel::waves));
		add(Setting.toggle(here, "waterEntitySplashes", WATER_ENTITY_SPLASHES).gate(SettingsModel::vanilla));
		add(Setting.toggle(here, "waterItemsSit", WATER_ITEMS_SIT).gate(SettingsModel::vanilla));
		// the waterfalls': foam drawn on the flowing water, spray and mist thrown up as the game's own pieces are
		add(Setting.toggle(here, "waterfallFoam", WATERFALL_FOAM).gate(SettingsModel::flow));
		add(Setting.toggle(here, "waterfallSpray", WATERFALL_SPRAY).gate(SettingsModel::vanilla));
		add(Setting.toggle(here, "waterfallMist", WATERFALL_MIST).gate(SettingsModel::vanilla));
	}

	static Text waves(SettingStore store) {
		Text before = lighting(store);
		return before != null ? before : store.get(WATER_RIPPLES) ? null : Text.of(GATE + "waves");
	}

	static Text flow(SettingStore store) {
		Text before = waves(store);
		return before != null ? before : store.get(WATER_FLOW) ? null : Text.of(GATE + "flow");
	}

	private void camera() {
		Section here = Section.CAMERA;
		// (the field of view was on the game's Options screen itself)
		add(Setting.slider(here, "fov", GameOption.FOV, 30, 110, 1, degrees -> Text.of(VALUE + "degrees", degrees)));
		add(Setting.toggle(here, "viewBobbing", GameOption.VIEW_BOBBING).alsoIn(Section.ACCESSIBILITY));
		add(Setting.slider(here, "fovEffects", GameOption.FOV_EFFECTS, 0, 100, 5, SettingsModel::percent).alsoIn(Section.ACCESSIBILITY));
		add(Setting.slider(here, "distortion", GameOption.SCREEN_EFFECTS, 0, 100, 5, SettingsModel::percent).alsoIn(Section.ACCESSIBILITY));
		add(Setting.toggle(here, "lightningFlashes", store -> store.get(GameOption.HIDE_LIGHTNING_FLASHES) == 0,
			(store, on) -> store.set(GameOption.HIDE_LIGHTNING_FLASHES, on == 0 ? 1 : 0))
			.resetBy(store -> store.set(GameOption.HIDE_LIGHTNING_FLASHES, 0)).alsoIn(Section.ACCESSIBILITY));
		add(Setting.steps(here, "attackIndicator", GameOption.ATTACK_INDICATOR, new int[] {0, 1, 2},
			kind -> kind == 0 ? off() : Text.of(kind == 1 ? "options.attack.crosshair" : "options.attack.hotbar")));
		add(Setting.slider(here, "glintSpeed", GameOption.GLINT_SPEED, 0, 100, 5, SettingsModel::percent).alsoIn(Section.ACCESSIBILITY));
		add(Setting.slider(here, "glintStrength", GameOption.GLINT_STRENGTH, 0, 100, 5, SettingsModel::percent).alsoIn(Section.ACCESSIBILITY));
		add(Setting.toggle(here, "autosaveIndicator", GameOption.AUTOSAVE_INDICATOR));
	}

	private void advanced() {
		Section here = Section.ADVANCED;
		add(Setting.choice(here, "overlay", store -> List.of(choice("hidden"), choice("frameTimeGraph"), choice("fullReport")), SettingStore::overlay,
			SettingStore::setOverlay).resetBy(store -> store.setOverlay(0)));
		add(Setting.steps(here, "vramBudget", VRAM_BUDGET_MB, new int[] {0, 4096, 6144, 8192, 12288, 16384, 24576},
			mb -> mb == 0 ? choice("auto") : Text.of(VALUE + "gigabytes", mb / 1024)));
		add(Setting.steps(here, "graphics", GameOption.GRAPHICS, new int[] {0, 1, 2},
			mode -> Text.of(mode == 0 ? "options.graphics.fast" : mode == 1 ? "options.graphics.fancy" : "options.graphics.fabulous"))
			.choiceGate((store, choice) -> choice == 2 && store.get(ENABLED) ? Text.of(GATE + "fabulous") : null));
		add(Setting.steps(here, "chunkUpdates", GameOption.CHUNK_UPDATES, new int[] {0, 1, 2},
			mode -> Text.of(mode == 0 ? "options.prioritizeChunkUpdates.none" : mode == 1 ? "options.prioritizeChunkUpdates.byPlayer" : "options.prioritizeChunkUpdates.nearby")));
		add(Setting.toggle(here, "flywheelBackend", FLYWHEEL_BACKEND).gate(SettingsModel::vanilla).shownWhen(store -> store.modLoaded("flywheel")));
		add(Setting.toggle(here, "gpuDebug", GPU_DEBUG));
	}

	// ---- the game's other options: its Options screen and sub-screens, folded in (modern menus, batch 3)

	private static Text seconds(int tenths) {
		return tenths == 0 ? choice("none") : Text.of(VALUE + "seconds", String.format(Locale.ROOT, "%.1f", tenths / 10.0));
	}

	private static Text times(int tenths) {
		return Text.of(VALUE + "times", String.format(Locale.ROOT, "%.1f", tenths / 10.0));
	}

	private void sound() {
		Section here = Section.SOUND;
		String[] volumes = {"master", "music", "records", "weather", "blocks", "hostile", "neutral", "players", "ambient", "voice"};
		GameOption[] options = {GameOption.VOLUME_MASTER, GameOption.VOLUME_MUSIC, GameOption.VOLUME_RECORDS, GameOption.VOLUME_WEATHER,
			GameOption.VOLUME_BLOCKS, GameOption.VOLUME_HOSTILE, GameOption.VOLUME_NEUTRAL, GameOption.VOLUME_PLAYERS, GameOption.VOLUME_AMBIENT,
			GameOption.VOLUME_VOICE};
		for (int i = 0; i < volumes.length; i++) {
			Setting volume = Setting.slider(here, "volume." + volumes[i], options[i], 0, 100, 1, SettingsModel::percent);
			add(i == 0 ? volume : volume.group("volumes"));
		}
		add(Setting.choice(here, "soundDevice", SettingStore::soundDevices, SettingStore::soundDevice, SettingStore::setSoundDevice)
			.resetBy(store -> store.setSoundDevice(0)).group("devices"));
		add(Setting.toggle(here, "subtitles", GameOption.SUBTITLES).group("devices").alsoIn(Section.ACCESSIBILITY));
		add(Setting.toggle(here, "directionalAudio", GameOption.DIRECTIONAL_AUDIO).group("devices"));
	}

	private void movement() {
		Section here = Section.MOVEMENT;
		IntFunction<Text> holdOrToggle = toggled -> Text.of(toggled == 0 ? "options.key.hold" : "options.key.toggle");
		add(Setting.steps(here, "toggleCrouch", GameOption.TOGGLE_CROUCH, new int[] {0, 1}, holdOrToggle).alsoIn(Section.ACCESSIBILITY));
		add(Setting.steps(here, "toggleSprint", GameOption.TOGGLE_SPRINT, new int[] {0, 1}, holdOrToggle).alsoIn(Section.ACCESSIBILITY));
		add(Setting.toggle(here, "autoJump", GameOption.AUTO_JUMP).alsoIn(Section.ACCESSIBILITY));
		add(Setting.toggle(here, "operatorItemsTab", GameOption.OPERATOR_ITEMS_TAB));
	}

	private void mouse() {
		Section here = Section.MOUSE;
		// (the game shows its 0 to 1 doubled: the middle, its default, is 100%)
		add(Setting.slider(here, "sensitivity", GameOption.SENSITIVITY, 0, 100, 1, half -> percent(half * 2)));
		add(Setting.toggle(here, "invertMouse", GameOption.INVERT_MOUSE));
		add(Setting.slider(here, "scrollSensitivity", GameOption.SCROLL_SENSITIVITY, -200, 100, 5,
			step -> Text.literal(String.format(Locale.ROOT, "%.2f", Math.pow(10, step / 100.0)))));
		add(Setting.toggle(here, "discreteScrolling", GameOption.DISCRETE_SCROLLING));
		add(Setting.toggle(here, "touchscreen", GameOption.TOUCHSCREEN));
		add(Setting.toggle(here, "rawMouseInput", GameOption.RAW_MOUSE_INPUT).shownWhen(SettingStore::rawMouseInputSupported));
	}

	private void keyBinds() {
		add(Setting.special(Section.KEY_BINDS, "keyBinds", Setting.Kind.KEYS));
	}

	private void chat() {
		Section here = Section.CHAT;
		add(Setting.steps(here, "chatVisibility", GameOption.CHAT_VISIBILITY, new int[] {0, 1, 2},
			shown -> Text.of(shown == 0 ? "options.chat.visibility.full" : shown == 1 ? "options.chat.visibility.system" : "options.chat.visibility.hidden")));
		add(Setting.toggle(here, "chatColours", GameOption.CHAT_COLOURS));
		add(Setting.toggle(here, "chatLinks", GameOption.CHAT_LINKS));
		add(Setting.toggle(here, "chatLinksPrompt", GameOption.CHAT_LINKS_PROMPT).gate(store -> store.get(GameOption.CHAT_LINKS) != 0 ? null : Text.of(GATE + "chatLinks")));
		add(Setting.toggle(here, "commandSuggestions", GameOption.COMMAND_SUGGESTIONS));
		add(Setting.toggle(here, "hideMatchedNames", GameOption.HIDE_MATCHED_NAMES));
		add(Setting.toggle(here, "reducedDebugInfo", GameOption.REDUCED_DEBUG_INFO));
		add(Setting.slider(here, "chatOpacity", GameOption.CHAT_OPACITY, 0, 100, 1, SettingsModel::percent).group("chatLook").alsoIn(Section.ACCESSIBILITY));
		add(Setting.slider(here, "textBackgroundOpacity", GameOption.TEXT_BACKGROUND_OPACITY, 0, 100, 1, SettingsModel::percent).group("chatLook")
			.alsoIn(Section.ACCESSIBILITY));
		add(Setting.slider(here, "chatScale", GameOption.CHAT_SCALE, 0, 100, 1, SettingsModel::percent).group("chatLook"));
		add(Setting.slider(here, "chatLineSpacing", GameOption.CHAT_LINE_SPACING, 0, 100, 1, SettingsModel::percent).group("chatLook")
			.alsoIn(Section.ACCESSIBILITY));
		add(Setting.slider(here, "chatDelay", GameOption.CHAT_DELAY, 0, 60, 1, SettingsModel::seconds).group("chatLook").alsoIn(Section.ACCESSIBILITY));
		// (in pixels, as the game shows them: ChatComponent.getWidth and getHeight)
		add(Setting.slider(here, "chatWidth", GameOption.CHAT_WIDTH, 0, 100, 1, share -> Text.of(VALUE + "pixels", (int) Math.floor(share / 100.0 * 280 + 40)))
			.group("chatSize"));
		add(Setting.slider(here, "chatHeightFocused", GameOption.CHAT_HEIGHT_FOCUSED, 0, 100, 1,
			share -> Text.of(VALUE + "pixels", (int) Math.floor(share / 100.0 * 160 + 20))).group("chatSize"));
		add(Setting.slider(here, "chatHeightUnfocused", GameOption.CHAT_HEIGHT_UNFOCUSED, 0, 100, 1,
			share -> Text.of(VALUE + "pixels", (int) Math.floor(share / 100.0 * 160 + 20))).group("chatSize"));
	}

	private void language() {
		add(Setting.special(Section.LANGUAGE, "languages", Setting.Kind.LANGUAGES));
	}

	private void text() {
		Section here = Section.TEXT;
		add(Setting.toggle(here, "forceUnicodeFont", GameOption.FORCE_UNICODE_FONT));
		add(Setting.toggle(here, "japaneseGlyphs", GameOption.JAPANESE_GLYPHS));
	}

	private void accessibility() {
		Section here = Section.ACCESSIBILITY;
		add(Setting.steps(here, "narrator", GameOption.NARRATOR, new int[] {0, 1, 2, 3},
			mode -> mode == 0 ? off() : Text.of(mode == 1 ? "options.narrator.all" : mode == 2 ? "options.narrator.chat" : "options.narrator.system"))
			.gate(store -> store.narratorAvailable() ? null : Text.of(GATE + "narrator")));
		add(Setting.toggle(here, "narratorHotkey", GameOption.NARRATOR_HOTKEY));
		add(Setting.toggle(here, "highContrast", GameOption.HIGH_CONTRAST).gate(store -> store.highContrastAvailable() ? null : Text.of(GATE + "highContrast")));
		add(Setting.steps(here, "textBackground", GameOption.TEXT_BACKGROUND_CHAT_ONLY, new int[] {1, 0},
			chatOnly -> Text.of(chatOnly == 1 ? "options.accessibility.text_background.chat" : "options.accessibility.text_background.everywhere")));
		add(Setting.slider(here, "notificationTime", GameOption.NOTIFICATION_TIME, 5, 100, 5, SettingsModel::times));
		add(Setting.slider(here, "darknessPulsing", GameOption.DARKNESS_PULSING, 0, 100, 5, SettingsModel::percent));
		add(Setting.slider(here, "damageTilt", GameOption.DAMAGE_TILT, 0, 100, 5, SettingsModel::percent));
		add(Setting.toggle(here, "monochromeLogo", GameOption.MONOCHROME_LOGO));
		add(Setting.slider(here, "panoramaSpeed", GameOption.PANORAMA_SPEED, 0, 100, 5, SettingsModel::percent));
		add(Setting.toggle(here, "hideSplashTexts", GameOption.HIDE_SPLASH_TEXTS));
		add(Setting.action(here, "accessibilityGuide", store -> store.open(SettingStore.Place.ACCESSIBILITY_GUIDE)));
	}

	private void menus() {
		add(Setting.pinned(Section.MENUS, "menus", Pin.of(choice("aetheris"), MENUS, true), Pin.of(choice("gamesOwn"), MENUS, false)));
		add(Setting.pinned(Section.MENUS, "hudMessages", Pin.of(choice("aetheris"), HUD, true), Pin.of(choice("gamesOwn"), HUD, false)));
	}

	private void skin() {
		Section here = Section.SKIN;
		add(Setting.toggle(here, "skinCape", GameOption.SKIN_CAPE));
		add(Setting.toggle(here, "skinJacket", GameOption.SKIN_JACKET));
		add(Setting.toggle(here, "skinLeftSleeve", GameOption.SKIN_LEFT_SLEEVE));
		add(Setting.toggle(here, "skinRightSleeve", GameOption.SKIN_RIGHT_SLEEVE));
		add(Setting.toggle(here, "skinLeftPants", GameOption.SKIN_LEFT_PANTS));
		add(Setting.toggle(here, "skinRightPants", GameOption.SKIN_RIGHT_PANTS));
		add(Setting.toggle(here, "skinHat", GameOption.SKIN_HAT));
		add(Setting.steps(here, "mainHand", GameOption.MAIN_HAND, new int[] {0, 1},
			hand -> Text.of(hand == 0 ? "options.mainHand.left" : "options.mainHand.right")));
	}

	private void online() {
		Section here = Section.ONLINE;
		add(Setting.toggle(here, "realmsNotifications", GameOption.REALMS_NOTIFICATIONS));
		add(Setting.toggle(here, "allowServerListing", GameOption.ALLOW_SERVER_LISTING));
	}

	private void telemetry() {
		Section here = Section.TELEMETRY;
		add(Setting.toggle(here, "telemetryExtra", GameOption.TELEMETRY_EXTRA)
			.gate(store -> store.telemetryAllowed() ? null : Text.of(GATE + "telemetryOff"))
			.gate(store -> store.extraTelemetryAvailable() ? null : Text.of(GATE + "telemetryExtra")));
		add(Setting.action(here, "telemetryData", store -> store.open(SettingStore.Place.TELEMETRY_DATA)));
		add(Setting.action(here, "privacyStatement", store -> store.open(SettingStore.Place.PRIVACY_STATEMENT)));
		add(Setting.action(here, "giveFeedback", store -> store.open(SettingStore.Place.FEEDBACK)));
	}

	private void credits() {
		Section here = Section.CREDITS;
		add(Setting.action(here, "credits", store -> store.open(SettingStore.Place.CREDITS)));
		add(Setting.action(here, "attribution", store -> store.open(SettingStore.Place.ATTRIBUTION)));
		add(Setting.action(here, "licenses", store -> store.open(SettingStore.Place.LICENSES)));
	}
}
