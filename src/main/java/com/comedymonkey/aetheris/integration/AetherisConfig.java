package com.comedymonkey.aetheris.integration;

import java.util.function.Supplier;

import com.comedymonkey.aetheris.core.EngineSettings;
import com.comedymonkey.aetheris.far.FarTileSource;
import com.comedymonkey.aetheris.terrain.RendererSettings;

import net.neoforged.neoforge.common.ModConfigSpec;

/** The player's settings (client config file, and the mod's settings screen). */
public final class AetherisConfig {
	public static final ModConfigSpec SPEC;

	public static final ModConfigSpec.BooleanValue ENABLED;
	/** Aetheris - Vulkan or Aetheris - OpenGL: whether Vulkan may be used beside OpenGL ({@link #vulkan()}). */
	public static final ModConfigSpec.EnumValue<Backend> BACKEND;
	public static final ModConfigSpec.BooleanValue SHOW_OVERLAY;
	public static final ModConfigSpec.IntValue VRAM_BUDGET_MB;
	public static final ModConfigSpec.BooleanValue GPU_DEBUG;
	public static final ModConfigSpec.BooleanValue PRESENT_THROUGH_VULKAN;
	public static final ModConfigSpec.BooleanValue ENGINE_LIGHTING;
	public static final ModConfigSpec.BooleanValue PARALLAX;
	public static final ModConfigSpec.BooleanValue BUILT_IN_PBR;
	public static final ModConfigSpec.BooleanValue PARALLAX_SHADOWS;
	public static final ModConfigSpec.IntValue PARALLAX_DEPTH;
	public static final ModConfigSpec.BooleanValue SHADOWS;
	public static final ModConfigSpec.BooleanValue SKY;
	public static final ModConfigSpec.BooleanValue CLOUDS;
	public static final ModConfigSpec.IntValue VOLUMETRIC;
	public static final ModConfigSpec.IntValue LOOK;
	// the Nether portal's crossing drawn as the tear (docs/phases/16-the-portal-crossing.md)
	public static final ModConfigSpec.BooleanValue PORTAL_CROSSING;
	// the Nether's atmosphere (work list O4, docs/analysis/2026-12-03-nether-atmosphere-plan.md)
	public static final ModConfigSpec.BooleanValue NETHER_ATMOSPHERE;
	// the End's atmosphere (work list O6, docs/analysis/2026-12-03-end-atmosphere-plan.md)
	public static final ModConfigSpec.BooleanValue END_ATMOSPHERE;
	// automatic exposure (docs/phases/13-automatic-exposure.md)
	public static final ModConfigSpec.BooleanValue AUTO_EXPOSURE;
	public static final ModConfigSpec.IntValue EXPOSURE_COMPENSATION;
	public static final ModConfigSpec.BooleanValue TRACED_SHADOWS;
	public static final ModConfigSpec.BooleanValue TRACED_REFLECTIONS;
	// far terrain in the rays' world (docs/phases/14-far-terrain-in-the-ray-scene.md)
	public static final ModConfigSpec.BooleanValue TRACED_FAR_TERRAIN;
	public static final ModConfigSpec.IntValue TRACED_BOUNCE;
	// light bent by glass (docs/phases/14-light-through-glass.md)
	public static final ModConfigSpec.BooleanValue TRACED_REFRACTION;
	// how many of the frame's rays are sent, traded for the picture (docs/phases/15-cost-of-the-frames-rays.md)
	public static final ModConfigSpec.IntValue TRACED_LAMP_RAYS;
	public static final ModConfigSpec.IntValue TRACED_BOUNCE_RAYS;
	// lamps too faint at a pixel to matter (docs/phases/15-culling-the-lights.md)
	public static final ModConfigSpec.IntValue TRACED_FAINT_LAMPS;
	public static final ModConfigSpec.IntValue BLOOM;
	public static final ModConfigSpec.IntValue FAR_TERRAIN;
	public static final ModConfigSpec.BooleanValue ENTITY_SHADOWS;
	public static final ModConfigSpec.BooleanValue REFLECTIONS;
	public static final ModConfigSpec.BooleanValue LIGHT_SOURCES;
	public static final ModConfigSpec.BooleanValue HELD_LIGHTS;
	// how far lamps light what is round them in their own colour (docs/phases/16-far-lamps.md)
	public static final ModConfigSpec.IntValue LAMP_DISTANCE;
	public static final ModConfigSpec.BooleanValue WATER_RIPPLES;
	/** Living water (integration.terrain.LivingWater): the flow's motion, and what rides on it. */
	public static final ModConfigSpec.BooleanValue WATER_FLOW, WATER_TURBULENCE, WATERFALL_SURFACES, WATER_FLOW_REFRACTION, WATER_FLOW_HIGHLIGHTS, WATER_IMPACTS, WATER_FOAM, WATER_RIPPLE_SIMULATION, WATER_ENTITY_SPLASHES, WATER_ITEMS_SIT, WATERFALL_SPRAY,
		WATERFALL_FOAM, WATERFALL_MIST;
	public static final ModConfigSpec.BooleanValue RELIGHT_ENTITIES;
	public static final ModConfigSpec.IntValue SHADOW_DISTANCE;
	public static final ModConfigSpec.IntValue LIGHT_SHADOWS;
	public static final ModConfigSpec.IntValue SHADOW_RESOLUTION;
	public static final ModConfigSpec.BooleanValue JITTER;
	public static final ModConfigSpec.BooleanValue MOTION_VECTORS;
	public static final ModConfigSpec.IntValue RENDER_SCALE;
	public static final ModConfigSpec.BooleanValue TEMPORAL_UPSCALER;
	public static final ModConfigSpec.BooleanValue DLSS;
	public static final ModConfigSpec.BooleanValue FRAME_GENERATION;
	public static final ModConfigSpec.BooleanValue MOVING_STRUCTURES;
	public static final ModConfigSpec.BooleanValue FLYWHEEL_BACKEND;
	public static final ModConfigSpec.BooleanValue FLYWHEEL_SHADOWS;
	// motion blur (docs/phases/13-motion-blur.md)
	public static final ModConfigSpec.BooleanValue MOTION_BLUR;
	public static final ModConfigSpec.IntValue MOTION_BLUR_SHUTTER;
	// the settings screen's quality slider (integration.settings.QualityPresets): the position last chosen, -1 for none
	public static final ModConfigSpec.IntValue QUALITY_PRESET;
	// how far from the camera far terrain keeps its full detail (FR4; -Daetheris.farDetail still wins, for trying others)
	public static final ModConfigSpec.IntValue FAR_DETAIL;
	// light-giving items on the ground and in frames give light (integration.ItemLights; -Daetheris.itemLights=false still turns it off)
	public static final ModConfigSpec.BooleanValue ITEM_LIGHTS;
	// the glowing parts of a texture (its specular map's emission) give light: to the rest of the texture, and to what is near the block
	// (material.TextureGlow, integration.terrain.TextureLights)
	public static final ModConfigSpec.BooleanValue TEXTURE_LIGHTS;
	// glass, ice and other see-through surfaces given mirrored rays of their own (terrain.GlassMirrors; -Daetheris.glassMirrors=false still turns it off)
	public static final ModConfigSpec.BooleanValue GLASS_MIRRORS;
	// how the traced answers are steadied over time: 0 each on its own pass, 1 on the shared steadying (terrain.SharedSteadying)
	public static final ModConfigSpec.IntValue DENOISER;
	// NVIDIA DLSS Ray Reconstruction in place of DLSS and the engine's own denoisers (integration.RayReconstructing)
	public static final ModConfigSpec.BooleanValue RAY_RECONSTRUCTION;
	// the frame rate the render scale is moved to hold, 0 for none (upscale.FrameRateTarget; work list O8)
	public static final ModConfigSpec.IntValue TARGET_FRAME_RATE;
	// the graphics card the first-launch suggestion was last offered for (integration.settings.SuggestionScreen), empty for none yet
	public static final ModConfigSpec.ConfigValue<String> SUGGESTED_FOR;
	/** The game's menus in Aetheris's look (integration.menus.Menus), or the game's own; not the video settings screen, which is always Aetheris's. */
	public static final ModConfigSpec.BooleanValue MENUS;
	/** Boss bars, advancement ribbons and the game's and other mods' messages (toasts) in Aetheris's look (integration.hud.Hud), or the game's own. */
	public static final ModConfigSpec.BooleanValue HUD;

	static {
		ModConfigSpec.Builder builder = new ModConfigSpec.Builder();
		ENABLED = builder
			.comment("Use Aetheris. Off renders the game exactly as vanilla does.")
			.translation("aetheris.configuration.enabled")
			.define("enabled", true);
		BACKEND = builder
			.comment("Which of Aetheris's two modes draws the world. VULKAN: ray tracing, DLSS, frame generation and presenting through Vulkan may be used, where the graphics card has them. OPENGL: Vulkan is not used at all; shadows are the shadow maps and upscaling is Aetheris's own.")
			.translation("aetheris.configuration.backend")
			.defineEnum("backend", Backend.VULKAN);
		SHOW_OVERLAY = builder
			.comment("Show engine state, frame timings and memory use in the top-left corner.")
			.translation("aetheris.configuration.showOverlay")
			.define("showOverlay", false);
		VRAM_BUDGET_MB = builder
			.comment("The amount of video memory, in megabytes, that Aetheris measures its own use against in the overlay and its reports. It is not yet a limit. 0 chooses half of the graphics card's memory.")
			.translation("aetheris.configuration.vramBudgetMb")
			.defineInRange("vramBudgetMb", 0, 0, 65536);
		GPU_DEBUG = builder
			.comment("Name Aetheris's passes and objects for graphics debuggers. Costs a little time. Applies the next time Aetheris is switched on.")
			.translation("aetheris.configuration.gpuDebug")
			.define("gpuDebug", false);
		PRESENT_THROUGH_VULKAN = builder
			.comment("Experimental, Windows only. Show the finished picture through Vulkan, on a window laid over the game's, in place of OpenGL. It is what frame generation needs: NVIDIA's Smooth Motion works only for Direct3D and Vulkan programs. Only while Aetheris is on. If anything about it fails, OpenGL shows the picture again at once, and the reason is in the log and the overlay; switch this off and on to try again.")
			.translation("aetheris.configuration.presentThroughVulkan")
			.define("presentThroughVulkan", false);
		ENGINE_LIGHTING = builder
			.comment("Light solid terrain with Aetheris's sun, materials and relief. Off shades it exactly as vanilla does.")
			.translation("aetheris.options.engineLighting")
			.define("engineLighting", true);
		PARALLAX = builder
			.comment("Give textures that have a height map real-looking depth. Needs engineLighting.")
			.translation("aetheris.options.parallax")
			.define("parallax", true);
		PARALLAX_SHADOWS = builder
			.comment("Let a texture's relief shade itself from the sun.")
			.translation("aetheris.options.parallaxShadows")
			.define("parallaxShadows", true);
		PARALLAX_DEPTH = builder
			.comment("How deep relief looks, as a percentage of the standard quarter of a block.")
			.translation("aetheris.options.parallaxDepth")
			.defineInRange("parallaxDepth", 100, 10, 200);
		BUILT_IN_PBR = builder
			.comment("Use the built-in SPBR maps (by ShulkerSakura, GPL-3.0), which give blocks depth and make metals, gems and polished blocks shine. A resource pack with its own maps wins where it has them. Off: only resource packs' maps are used.")
			.translation("aetheris.options.builtInPbr")
			.define("builtInPbr", true);
		RELIGHT_ENTITIES = builder
			.comment("Relight entities, block entities and whatever other mods draw so they match the terrain: sun, shadows, the same exposure. Needs engineLighting.")
			.translation("aetheris.options.relightEntities")
			.define("relightEntities", true);
		WATER_RIPPLES = builder
			.comment("Water's surface ripples, which moves its highlights and reflections. Needs engineLighting.")
			.translation("aetheris.options.waterRipples")
			.define("waterRipples", true);
		// Living water: on since the owner saw batch 1 of the water's work ("Looks good", 2026-12-06); each switch meshes the
		// world again when it changes
		WATER_FLOW = builder
			.comment("Moving water shows its flow: ripples carried along with it and drawn out down it, faster water livelier, and the light on the bed moving with it. Still water stays as it is. Needs waterRipples.")
			.translation("aetheris.options.waterFlow")
			.define("waterFlow", true);
		WATER_TURBULENCE = builder
			.comment("Small eddies and swirls where the water is stirred: where flows turn, meet or split around something, and where water runs down towards a fall. Needs waterFlow.")
			.translation("aetheris.options.waterTurbulence")
			.define("waterTurbulence", true);
		WATERFALL_SURFACES = builder
			.comment("Waterfalls' faces sheet downwards, faster than any level water, in streaks of rougher and smoother water. Needs waterRipples.")
			.translation("aetheris.options.waterfallSurfaces")
			.define("waterfallSurfaces", true);
		WATER_FLOW_REFRACTION = builder
			.comment("What is seen through moving water is bent by its flow's ripples too, a little more where it runs fast. Needs waterFlow.")
			.translation("aetheris.options.waterFlowRefraction")
			.define("waterFlowRefraction", true);
		WATER_FLOW_HIGHLIGHTS = builder
			.comment("Fast or stirred water's highlights break up into patches as it flows; still water's stay smooth. Needs waterFlow.")
			.translation("aetheris.options.waterFlowHighlights")
			.define("waterFlowHighlights", true);
		// batch 2 of the water's work: on since the owner saw it ("Yes, approved", 2026-12-06)
		WATER_IMPACTS = builder
			.comment("Where a waterfall lands in water: rings spread out from it, and the water churns and is pushed outwards (and, with waterFlowRefraction, what is seen through it shakes). The higher the fall and the more water feeds it, the harder it lands. Needs waterFlow.")
			.translation("aetheris.options.waterImpacts")
			.define("waterImpacts", true);
		WATER_FOAM = builder
			.comment("Light foam where water is stirred hard (where flows turn, meet or split around something) and where waterfalls land, drifting off with the current and breaking up as it goes. Needs waterFlow.")
			.translation("aetheris.options.waterFoam")
			.define("waterFoam", true);
		// batch 3 of the water's work: on since the owner saw it ("Reflections fixed, batch 3 approved", 2026-12-07); neither meshes the world again
		WATER_RIPPLE_SIMULATION = builder
			.comment("Ripples spread out where things touch the water: rings where creatures and things go in, wakes behind what moves through it. They fade as they go and come back off the shore and off whatever stands in the water. Needs waterRipples.")
			.translation("aetheris.options.waterRippleSimulation")
			.define("waterRippleSimulation", true);
		WATER_ENTITY_SPLASHES = builder
			.comment("Where something goes into the water, the game's splash droplets are thrown up and fall back, more and higher the bigger it is and the harder it comes in, a column of them for something big; and, with waterRippleSimulation, foam is left there.")
			.translation("aetheris.options.waterEntitySplashes")
			.define("waterEntitySplashes", true);
		WATER_ITEMS_SIT = builder
			.comment("Items floating on water are drawn sitting in it, half under, where the game draws them hovering over it.")
			.translation("aetheris.options.waterItemsSit")
			.define("waterItemsSit", true);
		// the waterfalls' spray, foam and mist (the owner's brief, 2026-12-07): on since the owner saw them ("Looks good", 2026-12-07); none meshes the world again
		WATERFALL_SPRAY = builder
			.comment("Where a waterfall lands, spray is thrown up and out in chunky square drops the size of the world's own pixels, white and the palest aqua: each flies an arc and is back in the water in under a second. Most stay low along the foot of the fall; a tall, full fall throws more of them and higher, a fall of three to six blocks a few, a step of a block or two the odd fleck. It comes and goes as the fall pulses, and whatever stands under a fall throws more. Never more than 2,000 drops at once, the nearest falls first.")
			.translation("aetheris.options.waterfallSpray")
			.define("waterfallSpray", true);
		WATERFALL_FOAM = builder
			.comment("Where a waterfall lands, white foam lies on the water round it in chunky pixels the size of the world's own, the more the higher the fall and the more water feeds it: a dense churn under a tall fall, a small ring under a middling one, nothing under a step of a block or two. In its place there, not on top of, waterFoam's soft foam. Needs waterFlow.")
			.translation("aetheris.options.waterfallFoam")
			.define("waterfallFoam", true);
		WATERFALL_MIST = builder
			.comment("At the foot of a tall waterfall that is wide or full, fine white specks hop low over the water, thickest at its surface: specks, never a fog, and nothing is hidden behind them. They count among waterfallSpray's 2,000 drops.")
			.translation("aetheris.options.waterfallMist")
			.define("waterfallMist", true);
		LIGHT_SOURCES = builder
			.comment("Light torches, lanterns and other light-giving blocks as lights with a place and a direction. Needs engineLighting.")
			.translation("aetheris.options.lightSources")
			.define("lightSources", true);
		HELD_LIGHTS = builder
			.comment("A torch or other light in the hand lights what is round you. Seen only: it does not change the game's light levels. Needs lightSources.")
			.translation("aetheris.options.heldLights")
			.define("heldLights", true);
		LAMP_DISTANCE = builder
			.comment("How far away, in blocks, lamps still light what is round them in their own colour, with their pool of light, their highlights and the way they are thrown, out to the game's render distance at most. The 63 nearest are lit with ray-traced shadows (or shadow pictures without ray tracing); every other lamp within this distance is lit by the same rule without rays, what stops its light taken from the game's light level, as lamps were before ray tracing. 48, 64, 96, 128, 192 or 256; other values are rounded to the nearest of these. At 48 only the 63 near lamps are lit so, as before this setting, and lamps beyond them are left to the game's light levels, without colour. Needs lightSources.")
			.translation("aetheris.options.lampDistance")
			.defineInRange("lampDistance", 256, 48, 256);
		REFLECTIONS = builder
			.comment("Smooth and metal surfaces and water mirror what the screen shows of the world. Needs engineLighting.")
			.translation("aetheris.options.reflections")
			.define("reflections", true);
		ENTITY_SHADOWS = builder
			.comment("Animals, monsters and players cast shadows of their true shapes from the sun and moon. Needs shadows.")
			.translation("aetheris.options.entityShadows")
			.define("entityShadows", true);
		SKY = builder
			.comment("Aetheris draws the sky: the air's colour worked out from the sun, real sunrises and sunsets, a round sun and moon, a rich night sky with shooting stars, and northern lights on some nights. Off leaves the game's sky. Needs engineLighting.")
			.translation("aetheris.options.sky")
			.define("sky", true);
		TRACED_SHADOWS = builder
			.comment("Shadows by hardware ray tracing, in place of the shadow maps: the sun's and moon's, with soft edges, through leaves, plants and bars as their textures are; and every light source's, each in its own colour. On a graphics card without ray tracing the shadow maps are used, as they are with this off. Needs shadows.")
			.translation("aetheris.options.tracedShadows")
			.define("tracedShadows", true);
		TRACED_REFLECTIONS = builder
			.comment("Still water and smooth blocks mirror what rays find: the world as it is, what is off the screen included. Needs tracedShadows and reflections. Off, they mirror what the screen shows, as without ray tracing.")
			.translation("aetheris.options.tracedReflections")
			.define("tracedReflections", true);
		TRACED_FAR_TERRAIN = builder
			.comment("Far terrain is in the ray tracer's world: distant mountains cast traced shadows of the sun and moon on the ground, water and creatures near by and on far terrain itself, far terrain takes its own light from rays, and traced reflections mirror it. Costs video memory for far terrain's ray tracing structures (some 150 to 200 MB at a far terrain of 96 chunks). Needs tracedShadows and farTerrain. Off, far terrain keeps its own shadow map, exactly as without ray tracing.")
			.translation("aetheris.options.tracedFarTerrain")
			.define("tracedFarTerrain", true);
		TRACED_BOUNCE = builder
			.comment("Sunlight that has bounced once, by ray tracing: a sunlit wall lights the shade beside it in its own colour. As a percentage of what the rays find; 0 switches it off. Needs tracedShadows.")
			.translation("aetheris.options.tracedBounce")
			.defineInRange("tracedBounce", 100, 0, 300);
		TRACED_REFRACTION = builder
			.comment("Light that passes through glass is bent, as light is going into glass and out of it: the coloured patch a window throws lies where the bent light falls, moved over by how thick the glass is and how slantwise the light, a little darker where the light comes in slantwise; and what traced reflections see through glass is moved over likewise. Off, light passes glass straight, coloured by it. Needs tracedShadows.")
			.translation("aetheris.options.tracedRefraction")
			.define("tracedRefraction", true);
		TRACED_LAMP_RAYS = builder
			.comment("How many lamps each pixel's rays ask about each frame, for the lamps' traced shadows. 1: every lamp in reach, every frame, as the picture was approved. 2: half of them, the other half the next frame, and each lamp's answer taken from the pixels beside that asked about it: about half the lamps' rays, at the cost of shadows' edges a little less steady in motion, and a lamp's light through stained glass in its own colour taken from the pixel beside. A lamp switched off or broken still goes at once. Needs tracedShadows.")
			.translation("aetheris.options.tracedLampRays")
			.defineInRange("tracedLampRays", 1, 1, 2);
		TRACED_BOUNCE_RAYS = builder
			.comment("Bounced light's rays: one pixel in this many is sent a bounced ray each frame, chosen afresh each frame, and the bounced light is gathered from those. 1: every pixel, every frame, as the picture was approved. 2 to 4: a half to a quarter of the bounced rays, at the cost of bounced light that settles more slowly and shimmers a little more in motion. Needs tracedBounce.")
			.translation("aetheris.options.tracedBounceRays")
			.defineInRange("tracedBounceRays", 1, 1, 4);
		TRACED_FAINT_LAMPS = builder
			.comment("Lamps too faint at a place to matter, for the lamps' traced shadows. 1: every lamp in reach is asked about at every pixel, every frame, as the picture was approved. 2: a lamp giving a rough surface less than a fiftieth of the light its lamps would give it is asked about at one pixel of each two by two a frame, in turn, and the other three take its answer from that one: about a quarter of the faint lamps' rays, at the cost of a faint lamp's shadow edge a little coarser and slower to settle. Strong lamps are asked about everywhere as before. Not combined with tracedLampRays 2, which thins every lamp already. Needs tracedShadows.")
			.translation("aetheris.options.tracedFaintLamps")
			.defineInRange("tracedFaintLamps", 1, 1, 2);
		BLOOM = builder
			.comment("Bloom: lamps' bulbs, flames and whatever else gives off light glow beyond their own outlines. As a percentage of the standard strength; 0 switches it off. Needs engineLighting.")
			.translation("aetheris.options.bloom")
			.defineInRange("bloom", 100, 0, 200);
		LOOK = builder
			.comment("Fantasy colour, as a percentage: warm sunlight and cool shade, haze that turns blue and then lavender with distance, mist in far valleys, richer greens, warmer earth, turquoise shallows, and a glowing horizon. 0 is the neutral picture. Needs engineLighting.")
			.translation("aetheris.options.look")
			.defineInRange("look", 100, 0, 100);
		PORTAL_CROSSING = builder
			.comment("Going through a Nether portal is drawn as the portal's own tear closing in from the edges of the screen: its skin of liquid shadow swirling round the middle with small whirlpools in it, the world still seen falling inward and turning, coloured lightning across it and flashes of light with each bolt and heartbeat; arriving, the tear burns away from the middle. In place of the game's wobble, its purple overlay and its purple loading screen between the worlds. The game's Hide Lightning Flashes takes away the lightning and the flashes, and its Distortion Effects scales the turning and the falling inward. The Confusion effect keeps the game's own wobble. Off, the game's own effects exactly as before. Needs look.")
			.translation("aetheris.options.portalCrossing")
			.define("portalCrossing", true);
		NETHER_ATMOSPHERE = builder
			.comment("The Nether's own atmosphere: hot, oppressive and unwelcoming, made of light and the air alone. Darkness where lava's light does not reach, netherrack keeping a faint glow of its own; lava lighting what is near it intensely, its light turning from gold to orange and red as it travels. Drawn only in the Nether, and lava itself exactly as before. Off, the Nether is drawn as before. Needs engineLighting.")
			.translation("aetheris.options.netherAtmosphere")
			.define("netherAtmosphere", true);
		END_ATMOSPHERE = builder
			.comment("The End's own atmosphere: a place outside normal space and time, made of light, the air, the sky and particles alone. A weak light from no direction whose colour drifts slowly, black shadows, and a grade of dark violet-greys near and cool colours far; haze that makes distance greater; a dim sky of slow ribbons, not stars; a plasma storm over the main island whose lightning lights the pillars in the dragon fight, with thunder; haze that hides far islands until you come closer; the dragon fight's charged fog; drifting dust and sparks. The game's Hide Lightning Flashes takes away the flashes, and its Distortion Effects scales the bending. Drawn only in the End, and the End portal and gateway exactly as before. Off, the End is drawn as before. Needs engineLighting.")
			.translation("aetheris.options.endAtmosphere")
			.define("endAtmosphere", true);
		AUTO_EXPOSURE = builder
			.comment("Automatic exposure: Aetheris measures how bright the picture is and the exposure follows it over the game's time, as eyes and cameras do. A usual day and a usual night keep the exposure they have with this off; a cave by day opens up slowly, coming out into daylight dazzles for a moment, and lava or a blazing sky are turned down. Off is the exposure exactly as before. Needs engineLighting.")
			.translation("aetheris.options.autoExposure")
			.define("autoExposure", false);
		EXPOSURE_COMPENSATION = builder
			.comment("With automatic exposure on: the picture made brighter or darker than the meter chooses, in tenths of a stop (10 is twice as bright, -10 half). 0 leaves it as the meter chooses. Needs autoExposure.")
			.translation("aetheris.options.exposureCompensation")
			.defineInRange("exposureCompensation", 0, -20, 20);
		VOLUMETRIC = builder
			.comment("Light in the air: shafts of sunlight through trees and under clouds, and a glow of the air towards the sun, as a percentage of the standard strength. 0 switches it off. Needs shadows.")
			.translation("aetheris.options.volumetric")
			.defineInRange("volumetric", 100, 0, 200);
		FAR_TERRAIN = builder
			.comment("Aetheris draws the ground beyond the game's render distance, out to this many chunks, lit and hazed like the rest of the world, from its own record of the world. 0 switches far terrain off.")
			.translation("aetheris.options.farTerrain")
			.defineInRange("farTerrain", 96, 0, 128);
		CLOUDS = builder
			.comment("Aetheris draws the clouds: each drift see-through to its own degree, lit by the sun's colour, and shading the ground under it. Off leaves the game's clouds. The game's own Clouds setting still switches clouds off altogether. Needs engineLighting.")
			.translation("aetheris.options.clouds")
			.define("clouds", true);
		SHADOWS = builder
			.comment("Blocks cast shadows from the sun and moon. Needs engineLighting.")
			.translation("aetheris.options.shadows")
			.define("shadows", true);
		LIGHT_SHADOWS = builder
			.comment("How many of the nearest light sources cast shadows, 0 to 8. Needs lightSources. With ray tracing on (when built) this limit will not apply.")
			.translation("aetheris.options.lightShadows")
			.defineInRange("lightShadows", 4, 0, 8);
		SHADOW_DISTANCE = builder
			.comment("How far from the camera shadows reach, in blocks. Farther spreads the shadow map thinner, so shadows are less sharp.")
			.translation("aetheris.options.shadowDistance")
			.defineInRange("shadowDistance", 96, 32, 256);
		SHADOW_RESOLUTION = builder
			.comment("The shadow map's width and height in texels: 2048, 4096 or 8192. Other values are rounded to the nearest of these.")
			.translation("aetheris.options.shadowResolution")
			.defineInRange("shadowResolution", 4096, 2048, 8192);
		JITTER = builder
			.comment("Shift the world by a different fraction of a pixel every frame, as a temporal upscaler needs; the game, Aetheris and every other mod draw the world with the same shift, and the hand and the interface are not shifted. With nothing yet to put the frames together, the world shimmers by under a pixel: for checking only.")
			.translation("aetheris.options.jitter")
			.define("jitter", false);
		MOTION_VECTORS = builder
			.comment("Work out, for every pixel, where its surface was on the screen last frame, as a temporal upscaler needs. Costs one pass over the frame. The last debug layer (F8) shows them, and makes them while it is shown.")
			.translation("aetheris.options.motionVectors")
			.define("motionVectors", false);
		RENDER_SCALE = builder
			.comment("Draw the world at this percentage of the window's width and height and bring it up to the window's size afterwards; the hand and the interface are drawn at the window's size. 100 draws at the window's size, exactly as without this. The named steps are DLSS's: 100 native (DLAA with DLSS), 67 quality, 58 balanced, 50 performance. Without the Temporal Upscaler the picture is stretched smoothly; with it, it is rebuilt from several frames.")
			.translation("aetheris.options.renderScale")
			.defineInRange("renderScale", 100, 50, 100);
		TEMPORAL_UPSCALER = builder
			.comment("Aetheris's own temporal upscaler: builds each frame from several jittered frames, with the motion vectors. At a render scale of 100 it is temporal anti-aliasing. Switches Jitter and Motion Vectors on while it is on.")
			.translation("aetheris.options.temporalUpscaler")
			.define("temporalUpscaler", false);
		DLSS = builder
			.comment("NVIDIA DLSS in place of Aetheris's own upscaler, on cards that have it. It needs a file of NVIDIA's (nvngx_dlss.dll) in the aetheris/nvidia folder of the game folder; the video settings screen offers to download it. At a render scale of 100 it is DLAA. Switches Jitter and Motion Vectors on while it is on.")
			.translation("aetheris.options.dlss")
			.define("dlss", false);
		FRAME_GENERATION = builder
			.comment("Experimental, Windows only. NVIDIA DLSS Frame Generation: a frame made between each two the game draws, so about twice as many are shown, on NVIDIA RTX 40-series cards and newer. It needs Present through Vulkan, which switching this on in the video settings switches on too (switching this off leaves it on), and a file of NVIDIA's (nvngx_dlssg.dll) in the aetheris/nvidia folder of the game folder; the video settings screen offers to download it. Real frames are held back about half a frame so the made one can be shown between them. If it fails, the real frames are shown alone and the reason is in the log and the overlay; switch this off and on to try again.")
			.translation("aetheris.options.frameGeneration")
			.define("frameGeneration", false);
		MOVING_STRUCTURES = builder
			.comment("Sable's sub-levels (Create Aeronautics' airships and the like) are drawn by Aetheris with the terrain, lit by its sun, shadows and lights, and they and Create's contraptions cast shadows (by ray tracing too, where it is on) and are mirrored. Off leaves sub-levels to Sable's own drawing, which Aetheris relights afterwards as it does other mods' drawing, and moving structures cast no shadows of their own. Does nothing without Sable or Create.")
			.translation("aetheris.options.movingStructures")
			.define("movingStructures", true);
		FLYWHEEL_BACKEND = builder
			.comment("What Flywheel draws (Create's machines, contraptions and other mods' block entity visuals) is drawn into Aetheris's G-buffer by Aetheris's own Flywheel backend, so it is lit as the terrain is, with real shadows on it. Off leaves Flywheel's own backend to draw it, relit afterwards as other mods' drawing is. Only while Aetheris is on, and only when Flywheel's backend setting is DEFAULT. Switching it rebuilds the world's drawing once. Does nothing without Flywheel.")
			.translation("aetheris.options.flywheelBackend")
			.define("flywheelBackend", true);
		FLYWHEEL_SHADOWS = builder
			.comment("What Flywheel draws through Aetheris's backend casts traced shadows: shafts, cogs, belts and the rest, as they turn. Costs reading their shapes back from the graphics card each frame. Needs flywheelBackend and tracedShadows.")
			.translation("aetheris.options.flywheelShadows")
			.define("flywheelShadows", true);
		MOTION_BLUR = builder
			.comment("Motion blur: what moves on the screen as the camera moves is smeared along its way, as a film camera's shutter smears it. It follows the game's time, not the frame rate: each frame is blurred over the step of game time since the last one, so the faster the frames come the shorter the streaks, and a paused game or a video export keeps the blur of the step that led to the picture. The hand and the interface stay sharp. Creatures and other mods' moving parts are blurred by the camera's motion only. Off costs nothing.")
			.translation("aetheris.options.motionBlur")
			.define("motionBlur", false);
		MOTION_BLUR_SHUTTER = builder
			.comment("How long the shutter is open, as a percentage of each frame's step of game time: 50 is a film camera's usual half (a 180-degree shutter), 100 smears over the whole step. Needs motionBlur.")
			.translation("aetheris.options.motionBlurShutter")
			.defineInRange("motionBlurShutter", 50, 0, 100);
		QUALITY_PRESET = builder
			.comment("The video settings screen's quality slider: the position last chosen (0 the vanilla look, 1 low, 2 medium, 3 high, 4 ultra, 5 ray traced), or -1 for none. Only remembered for the screen, which shows Custom once anything has changed since; the settings themselves are the values above.")
			.translation("aetheris.configuration.qualityPreset")
			.defineInRange("qualityPreset", -1, -1, 5);
		FAR_DETAIL = builder
			.comment("How far from the camera, in blocks, far terrain keeps its full detail (columns one block wide); each coarser level beyond reaches twice as far as the one before. Less draws coarser columns nearer and costs less. Needs farTerrain.")
			.translation("aetheris.options.farDetail")
			.defineInRange("farDetail", 384, 16, 2048);
		ITEM_LIGHTS = builder
			.comment("Light-giving items lying on the ground or held in item frames give light, as the blocks they would set down do. Needs lightSources.")
			.translation("aetheris.options.itemLights")
			.define("itemLights", true);
		TEXTURE_LIGHTS = builder
			.comment("The glowing parts of a texture give light: a vein of lava painted into a rock lights the rock round it, by the texture's own relief, and the block lights what is near it as a dim lamp would. What glows is what a resource pack's specular map says does. Seen only: the game's own light levels are as they were. Never signs. Needs engineLighting; the light cast on what is near needs lightSources.")
			.translation("aetheris.options.textureLights")
			.define("textureLights", true);
		GLASS_MIRRORS = builder
			.comment("Glass, ice and other see-through surfaces mirror what rays find, as still water does. Needs tracedReflections.")
			.translation("aetheris.options.glassMirrors")
			.define("glassMirrors", true);
		DENOISER = builder
			.comment("How the ray-traced light is steadied from frame to frame: 0 each kind of light on its own filter (the sun, the lamps, the bounced light), 1 all of them on one shared filter that follows the camera's motion, so less trails behind moving edges. Needs tracedShadows. While rayReconstruction is in use it denoises instead.")
			.translation("aetheris.options.denoiser")
			.defineInRange("denoiser", 0, 0, 1);
		RAY_RECONSTRUCTION = builder
			.comment("NVIDIA DLSS Ray Reconstruction: one network that denoises the ray-traced light and brings the picture up to the window's size, in place of DLSS and Aetheris's own denoisers, on NVIDIA RTX cards. Needs dlss and tracedShadows, and a file of NVIDIA's (nvngx_dlssd.dll) in the aetheris/nvidia folder of the game folder; the video settings screen offers to download it.")
			.translation("aetheris.options.rayReconstruction")
			.define("rayReconstruction", false);
		TARGET_FRAME_RATE = builder
			.comment("A frame rate for Aetheris to hold, in frames shown a second (frame generation's made frames counted), or 0 for none. The render scale is lowered a step at a time when the frames fall short of it and raised again when there is room, between the steps the upscaler offers and never above renderScale, which stays as set; nothing else of the picture changes. Needs dlss or temporalUpscaler.")
			.translation("aetheris.options.targetFrameRate")
			.defineInRange("targetFrameRate", 0, 0, 1000);
		SUGGESTED_FOR = builder
			.comment("The graphics card (its name and memory) that settings were last suggested for. Settings are suggested again, once, when the card is a different one. Empty: not yet.")
			.translation("aetheris.configuration.suggestedFor")
			.define("suggestedFor", "");
		MENUS = builder
			.comment("The game's menus in Aetheris's look: its dialogs and loading screens now, its other menus as they are rebuilt. Off: the game's own menus. The video settings screen is Aetheris's either way. -Daetheris.vanillaMenus=true gives the game's own menus whatever this says.")
			.translation("aetheris.options.aetherisMenus")
			.define("aetherisMenus", true);
		HUD = builder
			.comment("Boss bars, advancement messages (as ribbons across the screen) and the game's and other mods' other messages (toasts) in Aetheris's look. Off: the game's own. -Daetheris.vanillaHud=true gives the game's own whatever this says.")
			.translation("aetheris.options.aetherisHud")
			.define("aetherisHud", true);
		SPEC = builder.build();
	}

	private AetherisConfig() {}

	/**
	 * Whether Vulkan may be used at all: the mode is Aetheris - Vulkan. The one question every user of Vulkan asks before
	 * its own setting (the ray tracer, DLSS, presenting, frame generation, and the look at what the card offers when the
	 * engine switches on); false until the config file has been read.
	 */
	public static boolean vulkan() {
		return !Backend.GL41 && SPEC.isLoaded() && BACKEND.get() == Backend.VULKAN;
	}

	/** Whether DLSS is asked for: its setting, in a mode that may use Vulkan. */
	public static boolean dlss() {
		return vulkan() && DLSS.get();
	}

	/**
	 * Whether Aetheris's own temporal upscaler is asked for: its setting, or DLSS's in a mode that may not use Vulkan,
	 * where it stands in for DLSS at the same render scale.
	 */
	public static boolean temporalUpscaler() {
		return TEMPORAL_UPSCALER.get() || DLSS.get() && !vulkan();
	}

	/** The settings as they are now; vanilla rendering until the config file has been read. */
	public static EngineSettings settings() {
		if (!SPEC.isLoaded())
			return EngineSettings.OFF;
		return new EngineSettings(ENABLED.get(), VRAM_BUDGET_MB.get(), GPU_DEBUG.get());
	}

	/** The shadow map's size: the setting, held to one of the three sizes offered. */
	public static int shadowResolution() {
		return shadowResolution(LOADED);
	}

	private static int shadowResolution(Reading read) {
		int asked = read.get(SHADOW_RESOLUTION);
		return asked < 3072 ? 2048 : asked < 6144 ? 4096 : 8192;
	}

	/** The steps of Lamp Distance, in blocks (docs/phases/16-far-lamps.md): 48 is no far lamps at all. */
	public static final java.util.List<Integer> LAMP_DISTANCES = java.util.List.of(48, 64, 96, 128, 192, 256);

	/** Lamp Distance as set, rounded to the nearest of its steps. */
	public static int lampDistance() {
		return lampDistance(LOADED);
	}

	private static int lampDistance(Reading read) {
		int asked = read.get(LAMP_DISTANCE), nearest = LAMP_DISTANCES.get(0);
		for (int step : LAMP_DISTANCES)
			if (Math.abs(step - asked) < Math.abs(nearest - asked))
				nearest = step;
		return nearest;
	}

	/** Whether the engine's own specular maps are read (integration.material.BuiltInPbr); true before the config loads. */
	public static boolean builtInPbr() {
		return !SPEC.isLoaded() || BUILT_IN_PBR.get();
	}

	/** Whether glowing textures give light (TEXTURE_LIGHTS, with the engine's lighting on); not before the config is loaded. */
	public static boolean textureLights() {
		return SPEC.isLoaded() && TEXTURE_LIGHTS.get() && ENGINE_LIGHTING.get();
	}

	public static boolean showOverlay() {
		return SPEC.isLoaded() && SHOW_OVERLAY.get();
	}

	/** How the settings' values are read: from the config as it is loaded in the game ({@link #LOADED}), from a table in the tests. */
	public interface Reading {
		<T> T get(ModConfigSpec.ConfigValue<T> value);
	}

	/** The config as it is loaded. */
	public static final Reading LOADED = new Reading() {
		@Override
		public <T> T get(ModConfigSpec.ConfigValue<T> value) {
			return value.get();
		}
	};

	/**
	 * What the terrain renderer is told each frame besides the settings, worked out from the game where the frame is drawn
	 * (AetherisClient.settings).
	 *
	 * @param frameGenerationWanted whether frame generation is wanted, which is given the motion vectors
	 * @param farSource             where far terrain's tiles come from, or null for none
	 * @param skyLight              whether this dimension has a sky (far terrain is drawn only under one)
	 * @param farWorld              a number that is different for a different world or dimension
	 * @param renderDistance        the game's render distance, in chunks
	 * @param farDetail             how far from the camera far terrain's columns are one block wide, when something other
	 *                              than the setting chooses it ({@code -Daetheris.farDetail}); 0 to take the setting
	 * @param glareAdapt            how far the eye has closed against glare, 1 for not at all
	 * @param underwater            whether the camera is under water; how deep, and whether the water has something lying on it
	 * @param eyeBlockLight         the game's block and sky light where the eye is, 0 to 15
	 * @param heldLight             the light carried in the hand: its reach, red, green and blue, and the sides it is held on
	 *                              (RendererSettings.heldSides), or null for none; asked only while held lights are on
	 * @param nether                whether the dimension being drawn is the Nether
	 * @param nightVision           how far Night Vision lights the dark, 0 to 1, as the game scales its own effect
	 * @param end                   whether the dimension being drawn is the End
	 */
	public record Moment(boolean frameGenerationWanted, FarTileSource farSource, boolean skyLight, int farWorld, int renderDistance, int farDetail,
		float glareAdapt, boolean underwater, float underwaterDepth, boolean underwaterCovered, int eyeBlockLight, int eyeSkyLight, Supplier<float[]> heldLight,
		boolean nether, float nightVision, boolean end) {}

	/**
	 * The terrain renderer's settings for this frame: the one place where each setting the renderer takes is read from the
	 * config, and put together with what the game says about the moment. (Each used to be a setter of the renderer's,
	 * called every frame from AetherisClient.settings: review INT-14.) SettingsReachTest holds every value of this config
	 * either to reaching the record from here or to a reason why it does not.
	 */
	public static RendererSettings rendererSettings(Reading read, Moment moment) {
		// far terrain: out to what the player asks for, and only under a sky; or in the End with its atmosphere, for its haze
		// over distant islands to hide (work list O6, decision 2: terrain.EndAtmosphere.FAR_HAZE; the server keeps it there,
		// far.server.FarServerLimits.KEEP_IN_THE_END)
		int near = moment.renderDistance();
		int reach = read.get(FAR_TERRAIN);
		boolean endFar = moment.end() && read.get(END_ATMOSPHERE) && read.get(ENGINE_LIGHTING) && com.comedymonkey.aetheris.terrain.EndAtmosphere.FAR_HAZE;
		boolean far = reach > near && (moment.skyLight() || endFar) && moment.farSource() != null;
		float[] held = read.get(HELD_LIGHTS) ? moment.heldLight().get() : null;
		return new RendererSettings(read.get(ENGINE_LIGHTING), read.get(SHADOWS), read.get(SHADOW_DISTANCE), shadowResolution(read), read.get(RELIGHT_ENTITIES),
			read.get(WATER_RIPPLES) ? 1 : 0, read.get(REFLECTIONS),
			// (the temporal upscaler is built on the motion vectors, so they are made while it is on; and frame generation is
			// given them, so they are made while it is wanted too)
			read.get(MOTION_VECTORS) || read.get(TEMPORAL_UPSCALER) || read.get(DLSS) || moment.frameGenerationWanted(), read.get(CLOUDS),
			moment.farSource(), far, moment.farWorld(), near, reach, moment.farDetail() > 0 ? moment.farDetail() : read.get(FAR_DETAIL), moment.glareAdapt(), read.get(VOLUMETRIC) / 100f, read.get(LOOK) / 100f,
			read.get(BLOOM) / 100f, read.get(TRACED_REFLECTIONS), read.get(TRACED_FAR_TERRAIN), read.get(TRACED_BOUNCE) / 100f, read.get(TRACED_REFRACTION),
			read.get(TRACED_LAMP_RAYS), read.get(TRACED_BOUNCE_RAYS), read.get(TRACED_FAINT_LAMPS), moment.underwater(), moment.underwaterDepth(),
			moment.underwaterCovered(), moment.eyeBlockLight(), moment.eyeSkyLight(), read.get(LIGHT_SOURCES),
			// (no farther than the game's render distance: beyond it there are no sections, and so no lamps, to light with)
			Math.min(lampDistance(read), near * 16), read.get(LIGHT_SHADOWS), held == null ? 0 : held[0], held == null ? 1 : held[1],
			held == null ? 1 : held[2], held == null ? 1 : held[3], held == null ? 0 : (int) held[4],
			read.get(PARALLAX) ? read.get(PARALLAX_DEPTH) / 100f : 0, read.get(PARALLAX_SHADOWS), read.get(NETHER_ATMOSPHERE), moment.nether(), moment.nightVision(),
			read.get(END_ATMOSPHERE), moment.end(), read.get(TEXTURE_LIGHTS));
	}
}
