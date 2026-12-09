package com.comedymonkey.aetheris.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.far.FarTileSource;
import com.comedymonkey.aetheris.terrain.RendererSettings;

import net.neoforged.neoforge.common.ModConfigSpec;

/**
 * Every value of the player's config reaches the terrain renderer (review INT-14): the renderer reads its settings from the
 * record AetherisConfig.rendererSettings makes, once a frame, and from nowhere else, so a value that changes nothing in
 * that record changes nothing the renderer draws. Each value is changed from its default in turn, the rest left at theirs,
 * and the record must come out different; or the value is one of those below, which go elsewhere, each with where, and
 * changing it must leave the record as it was. A new setting fails here until it is given to the renderer or listed.
 */
class SettingsReachTest {
	/** The values that are not the terrain renderer's, and where each goes instead. */
	private static final Map<String, String> ELSEWHERE = Map.ofEntries(Map.entry("ENABLED", "whether the engine runs at all (core.EngineController)"),
		Map.entry("BACKEND", "whether Vulkan may be used beside OpenGL: the tracer, DLSS, presenting and frame generation each ask it first (AetherisConfig.vulkan)"),
		Map.entry("SHOW_OVERLAY", "the overlay, and whether the stages are timed for it (AetherisClient.settings)"),
		Map.entry("VRAM_BUDGET_MB", "the engine's memory budget (core.EngineSettings)"), Map.entry("GPU_DEBUG", "the device's debug names (core.EngineSettings)"),
		Map.entry("PRESENT_THROUGH_VULKAN", "presenting the picture (integration.VulkanPresenting)"),
		Map.entry("SKY", "whether the client draws the engine's sky, and the glare it eases by it (Moment.glareAdapt)"),
		Map.entry("PORTAL_CROSSING", "the portal's crossing (integration.PortalCrossing)"),
		Map.entry("WATER_FLOW", "living water, written into the water by the mesher (integration.terrain.LivingWater)"),
		Map.entry("WATER_TURBULENCE", "living water (integration.terrain.LivingWater)"), Map.entry("WATERFALL_SURFACES", "living water (integration.terrain.LivingWater)"),
		Map.entry("WATER_FLOW_REFRACTION", "living water (integration.terrain.LivingWater)"), Map.entry("WATER_FLOW_HIGHLIGHTS", "living water (integration.terrain.LivingWater)"),
		Map.entry("WATER_IMPACTS", "living water (integration.terrain.LivingWater)"), Map.entry("WATER_FOAM", "living water (integration.terrain.LivingWater)"),
		Map.entry("WATER_RIPPLE_SIMULATION", "the ripples' field (integration.terrain.WaterContact)"),
		Map.entry("WATER_ENTITY_SPLASHES", "splashes (integration.terrain.WaterContact)"),
		Map.entry("WATER_ITEMS_SIT", "items floating on water (integration.terrain.WaterContact, ItemEntityRendererMixin)"),
		Map.entry("WATERFALL_SPRAY", "spray where waterfalls land (integration.terrain.WaterfallSpray, WaterParticle)"),
		Map.entry("WATERFALL_FOAM", "foam where waterfalls land (integration.terrain.WaterfallSpray, terrain.WaterFoam)"),
		Map.entry("WATERFALL_MIST", "mist where waterfalls land (integration.terrain.WaterfallSpray, WaterParticle)"),
		Map.entry("AUTO_EXPOSURE", "automatic exposure (integration.AutoExposure, which gives the renderer its gain)"),
		Map.entry("EXPOSURE_COMPENSATION", "automatic exposure (integration.AutoExposure)"),
		Map.entry("TRACED_SHADOWS", "whether the client makes the tracer it gives the renderer (TracerSwitch, TerrainRenderer.setSunTracer)"),
		Map.entry("ENTITY_SHADOWS", "which entities are given to the tracer (integration.EntityCapture)"),
		Map.entry("JITTER", "the projection's jitter (AetherisClient)"), Map.entry("RENDER_SCALE", "the size the world is drawn at (integration.RenderSize)"),
		Map.entry("TARGET_FRAME_RATE", "the render scale moved to hold it (integration.Upscaling, upscale.FrameRateTarget)"),
		Map.entry("RAY_RECONSTRUCTION", "DLSS Ray Reconstruction in DLSS's place (integration.Upscaling, integration.DlssUpscaling)"),
		Map.entry("DENOISER", "the shared steadying of the traced answers (terrain.SharedSteadying, set by AetherisClient)"),
		Map.entry("FRAME_GENERATION", "frame generation (integration.FrameGenerating), which asks for the motion vectors through Moment.frameGenerationWanted"),
		Map.entry("MOVING_STRUCTURES", "what is given to MovingStructures (integration.MovingStructureFeed)"),
		Map.entry("FLYWHEEL_BACKEND", "Flywheel's backend (compat.flywheel)"), Map.entry("FLYWHEEL_SHADOWS", "Flywheel's parts in the rays (compat.flywheel)"),
		Map.entry("MOTION_BLUR", "motion blur (integration.MotionBlurring)"), Map.entry("MOTION_BLUR_SHUTTER", "motion blur (integration.MotionBlurring)"),
		Map.entry("BUILT_IN_PBR", "the specular atlas, which leaves the engine's own maps unread while it is off (integration.material.BuiltInPbr)"),
		Map.entry("QUALITY_PRESET", "the settings screen's quality slider, which only remembers it (integration.settings.QualityPresets)"),
		Map.entry("ITEM_LIGHTS", "the lights given for items on the ground and in frames (integration.ItemLights, through CreatureLights)"),
		Map.entry("GLASS_MIRRORS", "glass's mirrored rays (terrain.GlassMirrors, told each frame by AetherisClient)"),
		Map.entry("SUGGESTED_FOR", "the card the first-launch suggestion was offered for (integration.settings.SuggestionScreen)"),
		Map.entry("MENUS", "the menus' look (integration.menus.Menus)"),
		Map.entry("HUD", "the boss bars, toasts and advancement ribbons (integration.hud.Hud)"));

	/** Reads every value at its default but those set here. */
	private static final class Table implements AetherisConfig.Reading {
		final Map<ModConfigSpec.ConfigValue<?>, Object> set = new HashMap<>();

		@Override
		@SuppressWarnings("unchecked")
		public <T> T get(ModConfigSpec.ConfigValue<T> value) {
			return set.containsKey(value) ? (T) set.get(value) : value.getDefault();
		}
	}

	private static final FarTileSource SOURCE = new FarTileSource() {
		@Override
		public CompletableFuture<com.comedymonkey.aetheris.far.FarTile> request(com.comedymonkey.aetheris.far.FarTileKey key) {
			return CompletableFuture.completedFuture(null);
		}

		@Override
		public AutoCloseable onChanged(java.util.function.Consumer<com.comedymonkey.aetheris.far.FarTileKey> listener) {
			return () -> {};
		}
	};

	/** A moment under a sky, twelve chunks of render distance, with a torch in the right hand; far detail left to the setting. */
	private static final AetherisConfig.Moment MOMENT = new AetherisConfig.Moment(false, SOURCE, true, 7, 12, 0, 0.9f, false, 0, false, 11, 4,
		() -> new float[] {14, 1, 0.8f, 0.6f, 5}, false, 0, false);

	private static List<Field> values() throws IllegalAccessException {
		List<Field> values = new ArrayList<>();
		for (Field field : AetherisConfig.class.getDeclaredFields())
			if (Modifier.isStatic(field.getModifiers()) && ModConfigSpec.ConfigValue.class.isAssignableFrom(field.getType()))
				values.add(field);
		return values;
	}

	/** A value other than the default, within the value's range. */
	private static Object other(ModConfigSpec.ConfigValue<?> value) {
		if (value instanceof ModConfigSpec.BooleanValue flag)
			return !flag.getDefault();
		if (value.getDefault() instanceof Enum<?> constant) {
			Object[] all = constant.getDeclaringClass().getEnumConstants();
			return all[(constant.ordinal() + 1) % all.length];
		}
		if (value.getDefault() instanceof String)
			return "another";
		ModConfigSpec.IntValue number = (ModConfigSpec.IntValue) value;
		int min = number.getSpec().<Integer>getRange().getMin(), max = number.getSpec().<Integer>getRange().getMax();
		return number.getDefault() != min ? min : max;
	}

	@Test
	void everyValueReachesTheRendererOrIsListedAsGoingElsewhere() throws IllegalAccessException {
		RendererSettings defaults = AetherisConfig.rendererSettings(new Table(), MOMENT);
		List<String> unlisted = new ArrayList<>();
		for (Field field : values()) {
			ModConfigSpec.ConfigValue<?> value = (ModConfigSpec.ConfigValue<?>) field.get(null);
			Table changed = new Table();
			changed.set.put(value, other(value));
			RendererSettings made = AetherisConfig.rendererSettings(changed, MOMENT);
			if (ELSEWHERE.containsKey(field.getName()))
				assertEquals(defaults, made, field.getName() + " is listed as going elsewhere, and yet it changes the renderer's settings");
			else if (made.equals(defaults))
				unlisted.add(field.getName());
		}
		assertTrue(unlisted.isEmpty(), "these change nothing the renderer is given, and are not listed as going elsewhere: " + unlisted);
	}

	@Test
	void everyValueListedIsInTheConfig() throws IllegalAccessException {
		List<String> names = values().stream().map(Field::getName).toList();
		for (String listed : ELSEWHERE.keySet())
			assertTrue(names.contains(listed), listed + " is not a value of the config any longer");
	}

	@Test
	void theMomentReachesTheRendererToo() {
		RendererSettings made = AetherisConfig.rendererSettings(new Table(), MOMENT);
		assertEquals(0.9f, made.glareAdapt());
		assertEquals(11, made.eyeBlockLight());
		assertEquals(4, made.eyeSkyLight());
		assertEquals(14, made.heldReach());
		assertEquals(0.8f, made.heldGreen());
		assertEquals(5, made.heldSides());
		assertTrue(made.farOn(), "far terrain out to 96 chunks, beyond twelve of the game's");
		assertEquals(SOURCE, made.farSource());
		assertEquals(7, made.farWorld());
		assertEquals(12, made.farNearChunks());
		assertEquals(192, made.lampDistance(), "lamps no farther than the render distance");
		// no sky, or no source: no far terrain
		assertTrue(!AetherisConfig.rendererSettings(new Table(), new AetherisConfig.Moment(false, SOURCE, false, 7, 12, 384, 1, false, 0, false, 0, 0, () -> null, false, 0, false)).farOn());
		assertTrue(!AetherisConfig.rendererSettings(new Table(), new AetherisConfig.Moment(false, null, true, 7, 12, 384, 1, false, 0, false, 0, 0, () -> null, false, 0, false)).farOn());
		// frame generation asks for the motion vectors
		assertNotEquals(made.motionVectors(),
			AetherisConfig.rendererSettings(new Table(), new AetherisConfig.Moment(true, SOURCE, true, 7, 12, 384, 0.9f, false, 0, false, 11, 4, MOMENT.heldLight(), false, 0, false)).motionVectors());
	}

	@Test
	void theHeldLightIsNotAskedForWhileHeldLightsAreOff() {
		Table off = new Table();
		off.set.put(AetherisConfig.HELD_LIGHTS, false);
		RendererSettings made = AetherisConfig.rendererSettings(off, new AetherisConfig.Moment(false, SOURCE, true, 7, 12, 384, 1, false, 0, false, 0, 0, () -> {
			throw new AssertionError("asked");
		}, false, 0, false));
		assertEquals(0, made.heldReach());
		assertEquals(1, made.heldRed());
		assertEquals(0, made.heldSides());
	}
}
