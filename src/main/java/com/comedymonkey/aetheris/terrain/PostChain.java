package com.comedymonkey.aetheris.terrain;

import java.nio.ByteBuffer;
import java.util.List;
import java.util.Map;

import org.joml.Matrix4f;

import com.comedymonkey.aetheris.diag.StageTimings;
import com.comedymonkey.aetheris.gfx.api.FramebufferDesc;
import com.comedymonkey.aetheris.gfx.api.GfxDevice;
import com.comedymonkey.aetheris.gfx.api.GpuBuffer;
import com.comedymonkey.aetheris.gfx.api.GpuFramebuffer;
import com.comedymonkey.aetheris.gfx.api.GpuProgram;
import com.comedymonkey.aetheris.gfx.api.GpuSampler;
import com.comedymonkey.aetheris.gfx.api.GpuTexture;
import com.comedymonkey.aetheris.gfx.api.ProgramDesc;
import com.comedymonkey.aetheris.gfx.api.TextureBinding;
import com.comedymonkey.aetheris.gfx.api.TextureDesc;
import com.comedymonkey.aetheris.gfx.api.TextureFormat;
import com.comedymonkey.aetheris.memory.MemoryCategory;
import com.comedymonkey.aetheris.shader.GlslPreprocessor;

/**
 * What the terrain renderer does to the picture once the world is lit: relights what the game and other mods drew over
 * the terrain ({@link #relightForeign}), and the hand by the same pass; keeps the picture for the next frame's
 * reflections ({@link #keepHistory}) and the picture before the hand, to know the hand by ({@link #beforeHand}); and
 * draws bloom ({@link #drawBloom}). The renderer calls each where the frame has come to it.
 */
final class PostChain {
	/** -Daetheris.relightCopy=true relights by way of a copy, as it used to be done (see relightForeign). */
	private static final boolean FOREIGN_COPY = Boolean.getBoolean("aetheris.relightCopy");
	/**
	 * Whether the relighting pass reads the terrain's light levels round about a pixel from an average made once a frame
	 * (review SH12; foreign/light_around.frag, foreign/light.frag built with LIGHT_AROUND), in place of averaging 25
	 * scattered places of a wide square at every pixel of a creature, two reads a place. The same average, of a square a
	 * little wider and not turned from pixel to pixel: a creature's brightness is the smooth mean the places only
	 * estimated, without their grain, so not to the bit. Work: three small passes every frame while on (a texel for each 32
	 * by 32 pixels: sixteen places each, then 2 x 21 reads of that small picture), some 0.01 ms at 3840x2160 whatever is in
	 * view; and one blended read in place of 50 scattered reads at each relit pixel. A changed look of creatures, for the
	 * owner to see: off by default; {@code -Daetheris.lightAround=true} turns it on. Read once.
	 */
	static final boolean LIGHT_AROUND = Boolean.parseBoolean(System.getProperty("aetheris.lightAround", "false"));
	/** The light around's three passes (LIGHT_AROUND; else null), and its two small pictures and their framebuffers. */
	private final GpuProgram aroundGather, aroundAcross, aroundDown;
	private GpuTexture aroundBlocks, aroundAcrossed;
	private GpuFramebuffer aroundBlocksTarget, aroundAcrossedTarget;
	/** Whether the light around has been made this frame. */
	private boolean aroundMade;

	private final GfxDevice device;
	private final GbufferTargets targets;
	private final PassBindings bindings;
	private final GpuBuffer uniforms;
	private final ChosenLights lights;
	private final FrameRays rays;
	private final SunShadowMaps shadows;
	private final FarLamps farLamps;
	private final StageTimings timings;
	private final GpuSampler layerSampler, lightmapSampler, shadowSampler;
	private final FrameRays.Frame frame;
	// the copy of the picture (util/copy.frag), the relight and the copy before it the old way (foreign/light.frag,
	// foreign/copy.frag), and bloom's passes
	private final GpuProgram foreignLightAroundProgram;
	private final GpuProgram copyProgram, foreignCopyProgram, foreignLightProgram, bloomBrightProgram, bloomCompositeProgram, bloomAcrossProgram,
		bloomDownProgram;
	/**
	 * The relight (with the light around or without, as the frame's own is built) and bloom's last step built for the float
	 * scene (TerrainRenderer.SCENE_FLOAT); null while it is off.
	 */
	private final GpuProgram foreignLightSceneProgram, bloomCompositeSceneProgram;
	/** The float scene's taking back of what was drawn into the frame alone (foreign/take_back.frag); null while it is off. */
	private final GpuProgram takeBackProgram;
	/**
	 * With the float scene holding light (TerrainRenderer.SCENE_LIGHT; null otherwise): bloom's gathering, which gathers its
	 * light (bloom/bright.frag built with SCENE_LIGHT); the copy water looks through, fitted (util/scene_convert.frag),
	 * and with glass blended in finished colour the copy that fits the float scene in place as well, and the pass that
	 * turns it back to light after the blended pass; the copy kept for reflections, with the curve alone undone; and the
	 * taking back once the world is drawn that fits the rest to the screen (foreign/take_back.frag built with SCENE_FINISH).
	 */
	private final GpuProgram bloomBrightSceneProgram, fittedCopyProgram, fittedBothProgram, unfitProgram, historySceneProgram, finishProgram;
	/**
	 * With the float scene holding light (null otherwise), for a frame whose light goes to DLSS Ray Reconstruction
	 * (TerrainRenderer.keepsLight): bloom's last step keeping the glow aside (bloom/glow_aside.frag, so that bloom/composite.frag, which the approved bloom is drawn by, is untouched), and
	 * the finishing of what ray reconstruction made, the glow added and the light fitted (util/fit.frag built with
	 * FINISH_LIGHT; {@link #finishLight}).
	 */
	private final GpuProgram bloomGlowProgram, finishLightProgram;
	/** With them (null otherwise): where the hand is, for the glow kept aside to be kept off it (foreign/hand_shown.frag; {@link #markHand}). */
	private final GpuProgram handShownProgram;
	/** The table the passes built for the float scene holding light undo the look's grade by (LookTable), bound by every draw of them. */
	private final LookTable lookTable;
	/** The Nether's atmosphere (work list O4): the relight's Nether variants, drawn in its place where the look is drawn. */
	private final NetherAtmosphere nether;
	/**
	 * The End's atmosphere (work list O6): the relight's End variants, drawn in its place where the look is drawn, and the
	 * finishing of the float scene with the End's grade.
	 */
	private final EndAtmosphere end;
	/** Whether the picture kept for reflections was kept from the float scene holding light (TerrainRenderer.SCENE_LIGHT): the curve alone undone. */
	private boolean historyInLight;
	// what the game and mods drew over the terrain, copied aside to be relit the old way (FOREIGN_COPY)
	private GpuTexture foreignColor, foreignDepth;
	private GpuFramebuffer foreignTarget;
	/** Whether the picture before the hand (GbufferTargets.handBefore) was kept this frame. */
	private boolean handBeforeKept;
	/** Whether the picture kept for reflections (GbufferTargets.history) holds last frame's, seen from previousViewProjection. */
	private boolean historyValid;
	/** The view the picture kept for reflections was seen from, without its jitter, and where the camera was. */
	private final Matrix4f previousViewProjection = new Matrix4f();
	private double previousX, previousY, previousZ;
	/** While the hand is being relit: the block and sky light where the player stands, 0 to 240. Otherwise -1. */
	private float handBlockLight = -1, handSkyLight;
	/** Whether what the game and other mods drew over the terrain has been relit this frame (not counting the hand). */
	private boolean foreignRelit;
	/** The far shadow map for the relight to read this frame, or null (TerrainRenderer.FAR_SHADOWS_WATER_ENTITIES). */
	private GpuTexture farShadowMap;

	PostChain(GfxDevice device, GlslPreprocessor.SourceLoader shaders, GbufferTargets targets, PassBindings bindings, FrameUniforms block, ChosenLights lights,
		FrameRays rays, SunShadowMaps shadows, FarLamps farLamps, StageTimings timings, GpuSampler layerSampler, GpuSampler lightmapSampler,
		GpuSampler shadowSampler, FrameRays.Frame frame, LookTable lookTable, NetherAtmosphere nether, EndAtmosphere end) {
		this.device = device;
		this.lookTable = lookTable;
		this.nether = nether;
		this.end = end;
		this.targets = targets;
		this.bindings = bindings;
		this.uniforms = block.buffer;
		this.lights = lights;
		this.rays = rays;
		this.shadows = shadows;
		this.farLamps = farLamps;
		this.timings = timings;
		this.layerSampler = layerSampler;
		this.lightmapSampler = lightmapSampler;
		this.shadowSampler = shadowSampler;
		this.frame = frame;
		this.foreignCopyProgram = FOREIGN_COPY ? program(shaders, "foreign/copy", "lib/fullscreen.vert", "foreign/copy.frag") : null;
		this.foreignLightProgram = device.createProgram(ProgramDesc.graphics("foreign/light",
			GlslPreprocessor.process("lib/fullscreen.vert", shaders, TerrainRenderer.LIGHTING_TRIANGLE).source(),
			GlslPreprocessor.process("foreign/light.frag", shaders,
				TerrainRenderer.withFarShadows(FOREIGN_COPY ? Map.of("FOREIGN_COPY", "") : Map.of(), TextureUnits.Foreign.SHADOW_FAR_MAP)).source()));
		// (each relight built again for the Nether with its atmosphere, the first time the setting is on: NetherAtmosphere)
		String[] netherParts = NetherAtmosphere.lightingParts();
		nether.register(foreignLightProgram, netherParts, () -> device.createProgram(ProgramDesc.graphics("foreign/light, Nether",
			GlslPreprocessor.process("lib/fullscreen.vert", shaders, NetherAtmosphere.defines(TerrainRenderer.LIGHTING_TRIANGLE)).source(),
			GlslPreprocessor.process("foreign/light.frag", shaders, NetherAtmosphere.defines(
				TerrainRenderer.withFarShadows(FOREIGN_COPY ? Map.of("FOREIGN_COPY", "") : Map.of(), TextureUnits.Foreign.SHADOW_FAR_MAP), netherParts)).source())));
		// (and for the End with its atmosphere: EndAtmosphere)
		String[] endParts = EndAtmosphere.resolveParts();
		end.register(foreignLightProgram, endParts, () -> device.createProgram(ProgramDesc.graphics("foreign/light, End",
			GlslPreprocessor.process("lib/fullscreen.vert", shaders, EndAtmosphere.defines(TerrainRenderer.LIGHTING_TRIANGLE)).source(),
			GlslPreprocessor.process("foreign/light.frag", shaders, EndAtmosphere.defines(
				TerrainRenderer.withFarShadows(FOREIGN_COPY ? Map.of("FOREIGN_COPY", "") : Map.of(), TextureUnits.Foreign.SHADOW_FAR_MAP), endParts)).source())));
		if (LIGHT_AROUND) {
			// (the relighting pass itself as it is, built with the light around)
			this.foreignLightAroundProgram = device.createProgram(ProgramDesc.graphics("foreign/light, light around",
				GlslPreprocessor.process("lib/fullscreen.vert", shaders, TerrainRenderer.LIGHTING_TRIANGLE).source(),
				GlslPreprocessor.process("foreign/light.frag", shaders,
					TerrainRenderer.withFarShadows(FOREIGN_COPY ? Map.of("FOREIGN_COPY", "", "LIGHT_AROUND", "") : Map.of("LIGHT_AROUND", ""), TextureUnits.Foreign.SHADOW_FAR_MAP)).source()));
			nether.register(foreignLightAroundProgram, netherParts, () -> device.createProgram(ProgramDesc.graphics("foreign/light, light around, Nether",
				GlslPreprocessor.process("lib/fullscreen.vert", shaders, NetherAtmosphere.defines(TerrainRenderer.LIGHTING_TRIANGLE)).source(),
				GlslPreprocessor.process("foreign/light.frag", shaders, NetherAtmosphere.defines(TerrainRenderer.withFarShadows(
					FOREIGN_COPY ? Map.of("FOREIGN_COPY", "", "LIGHT_AROUND", "") : Map.of("LIGHT_AROUND", ""), TextureUnits.Foreign.SHADOW_FAR_MAP), netherParts)).source())));
			end.register(foreignLightAroundProgram, endParts, () -> device.createProgram(ProgramDesc.graphics("foreign/light, light around, End",
				GlslPreprocessor.process("lib/fullscreen.vert", shaders, EndAtmosphere.defines(TerrainRenderer.LIGHTING_TRIANGLE)).source(),
				GlslPreprocessor.process("foreign/light.frag", shaders, EndAtmosphere.defines(TerrainRenderer.withFarShadows(
					FOREIGN_COPY ? Map.of("FOREIGN_COPY", "", "LIGHT_AROUND", "") : Map.of("LIGHT_AROUND", ""), TextureUnits.Foreign.SHADOW_FAR_MAP), endParts)).source())));
			this.aroundGather = program(shaders, "foreign/light around", "lib/fullscreen.vert", "foreign/light_around.frag");
			this.aroundAcross = device.createProgram(ProgramDesc.graphics("foreign/light around, across", GlslPreprocessor.process("lib/fullscreen.vert", shaders, Map.of()).source(),
				GlslPreprocessor.process("foreign/light_around.frag", shaders, Map.of("ACROSS", "")).source()));
			this.aroundDown = device.createProgram(ProgramDesc.graphics("foreign/light around, down", GlslPreprocessor.process("lib/fullscreen.vert", shaders, Map.of()).source(),
				GlslPreprocessor.process("foreign/light_around.frag", shaders, Map.of("DOWN", "")).source()));
		} else {
			this.foreignLightAroundProgram = null;
			this.aroundGather = this.aroundAcross = this.aroundDown = null;
		}
		this.copyProgram = program(shaders, "util/copy", "lib/fullscreen.vert", "util/copy.frag");
		// (bloom's gathering knows the G-buffer's mark for what glows by a pack's map alone: TerrainRenderer.TEXTURE_GLOW_BLOOM)
		this.bloomBrightProgram = device.createProgram(ProgramDesc.graphics("bloom/bright", GlslPreprocessor.process("lib/fullscreen.vert", shaders, Map.of()).source(),
			GlslPreprocessor.process("bloom/bright.frag", shaders, Map.of(TerrainRenderer.TEXTURE_GLOW_BLOOM, "")).source()));
		this.bloomCompositeProgram = program(shaders, "bloom/composite", "lib/fullscreen.vert", "bloom/composite.frag");
		this.bloomAcrossProgram = device.createProgram(ProgramDesc.graphics("bloom/blur across", GlslPreprocessor.process("lib/fullscreen.vert", shaders, Map.of()).source(),
			GlslPreprocessor.process("bloom/blur.frag", shaders, Map.of("HORIZONTAL", "")).source()));
		this.bloomDownProgram = program(shaders, "bloom/blur down", "lib/fullscreen.vert", "bloom/blur.frag");
		if (TerrainRenderer.SCENE_FLOAT) {
			// (never with FOREIGN_COPY, which keeps the float scene off; with SCENE_LIGHT too where the float scene holds light)
			this.foreignLightSceneProgram = device.createProgram(ProgramDesc.graphics(LIGHT_AROUND ? "foreign/light, light around, float scene" : "foreign/light, float scene",
				GlslPreprocessor.process("lib/fullscreen.vert", shaders, TerrainRenderer.LIGHTING_TRIANGLE).source(),
				GlslPreprocessor.process("foreign/light.frag", shaders,
					TerrainRenderer.withFarShadows(TerrainRenderer.withScene(LIGHT_AROUND ? Map.of("LIGHT_AROUND", "") : Map.of()), TextureUnits.Foreign.SHADOW_FAR_MAP)).source()));
			nether.register(foreignLightSceneProgram, netherParts, () -> device.createProgram(ProgramDesc.graphics(
				LIGHT_AROUND ? "foreign/light, light around, float scene, Nether" : "foreign/light, float scene, Nether",
				GlslPreprocessor.process("lib/fullscreen.vert", shaders, NetherAtmosphere.defines(TerrainRenderer.LIGHTING_TRIANGLE)).source(),
				GlslPreprocessor.process("foreign/light.frag", shaders, NetherAtmosphere.defines(TerrainRenderer.withFarShadows(
					TerrainRenderer.withScene(LIGHT_AROUND ? Map.of("LIGHT_AROUND", "") : Map.of()), TextureUnits.Foreign.SHADOW_FAR_MAP), netherParts)).source())));
			end.register(foreignLightSceneProgram, endParts, () -> device.createProgram(ProgramDesc.graphics(
				LIGHT_AROUND ? "foreign/light, light around, float scene, End" : "foreign/light, float scene, End",
				GlslPreprocessor.process("lib/fullscreen.vert", shaders, EndAtmosphere.defines(TerrainRenderer.LIGHTING_TRIANGLE)).source(),
				GlslPreprocessor.process("foreign/light.frag", shaders, EndAtmosphere.defines(TerrainRenderer.withFarShadows(
					TerrainRenderer.withScene(LIGHT_AROUND ? Map.of("LIGHT_AROUND", "") : Map.of()), TextureUnits.Foreign.SHADOW_FAR_MAP), endParts)).source())));
			this.bloomCompositeSceneProgram = device.createProgram(ProgramDesc.graphics("bloom/composite, float scene", GlslPreprocessor.process("lib/fullscreen.vert", shaders, Map.of()).source(),
				GlslPreprocessor.process("bloom/composite.frag", shaders, TerrainRenderer.withScene(Map.of())).source()));
			this.takeBackProgram = device.createProgram(ProgramDesc.graphics("foreign/take back", GlslPreprocessor.process("lib/fullscreen.vert", shaders, Map.of()).source(),
				GlslPreprocessor.process("foreign/take_back.frag", shaders, TerrainRenderer.withScene(Map.of())).source()));
		} else {
			this.foreignLightSceneProgram = this.bloomCompositeSceneProgram = this.takeBackProgram = null;
		}
		if (TerrainRenderer.SCENE_LIGHT) {
			this.bloomBrightSceneProgram = sceneProgram(shaders, "bloom/bright, float scene", "bloom/bright.frag", Map.of(TerrainRenderer.TEXTURE_GLOW_BLOOM, ""));
			this.fittedCopyProgram = sceneProgram(shaders, "util/scene convert, fitted", "util/scene_convert.frag", Map.of());
			this.fittedBothProgram = TerrainRenderer.SCENE_LIGHT_GLASS ? null
				: sceneProgram(shaders, "util/scene convert, fitted into both", "util/scene_convert.frag", Map.of("SCENE_GLASS_FINISHED", ""));
			this.unfitProgram = TerrainRenderer.SCENE_LIGHT_GLASS ? null : sceneProgram(shaders, "util/scene convert, undone", "util/scene_convert.frag", Map.of("UNFIT", ""));
			this.historySceneProgram = sceneProgram(shaders, "util/scene convert, for reflections", "util/scene_convert.frag", Map.of("HISTORY", ""));
			this.finishProgram = sceneProgram(shaders, "foreign/take back, finishing", "foreign/take_back.frag", Map.of("SCENE_FINISH", ""));
			// (in the Nether with its atmosphere, fitting with its grade as util/fit.frag does: NetherAtmosphere.GRADE)
			String[] gradeNether = NetherAtmosphere.gradeParts();
			nether.register(finishProgram, gradeNether, () -> device.createProgram(ProgramDesc.graphics("foreign/take back, finishing, Nether",
				GlslPreprocessor.process("lib/fullscreen.vert", shaders, NetherAtmosphere.defines(Map.of())).source(),
				GlslPreprocessor.process("foreign/take_back.frag", shaders, NetherAtmosphere.defines(TerrainRenderer.withSceneLight(Map.of("SCENE_FINISH", "")), gradeNether))
					.source())));
			// (and with the End's grade in the End with its atmosphere, which the fit laid on the frame: EndAtmosphere)
			String[] gradeParts = EndAtmosphere.gradeParts();
			end.register(finishProgram, gradeParts, () -> device.createProgram(ProgramDesc.graphics("foreign/take back, finishing, End",
				GlslPreprocessor.process("lib/fullscreen.vert", shaders, EndAtmosphere.defines(Map.of())).source(),
				GlslPreprocessor.process("foreign/take_back.frag", shaders, EndAtmosphere.defines(TerrainRenderer.withSceneLight(Map.of("SCENE_FINISH", "")), gradeParts)).source())));
			this.bloomGlowProgram = program(shaders, "bloom/glow kept aside", "lib/fullscreen.vert", "bloom/glow_aside.frag");
			this.handShownProgram = program(shaders, "foreign/where the hand is", "lib/fullscreen.vert", "foreign/hand_shown.frag");
			this.finishLightProgram = sceneProgram(shaders, "util/fit, finishing what ray reconstruction made", "util/fit.frag", Map.of("FINISH_LIGHT", ""));
			nether.register(finishLightProgram, gradeNether, () -> device.createProgram(ProgramDesc.graphics("util/fit, finishing what ray reconstruction made, Nether",
				GlslPreprocessor.process("lib/fullscreen.vert", shaders, NetherAtmosphere.defines(Map.of())).source(),
				GlslPreprocessor.process("util/fit.frag", shaders, NetherAtmosphere.defines(TerrainRenderer.withSceneLight(Map.of("FINISH_LIGHT", "")), gradeNether)).source())));
			end.register(finishLightProgram, gradeParts, () -> device.createProgram(ProgramDesc.graphics("util/fit, finishing what ray reconstruction made, End",
				GlslPreprocessor.process("lib/fullscreen.vert", shaders, EndAtmosphere.defines(Map.of())).source(),
				GlslPreprocessor.process("util/fit.frag", shaders, EndAtmosphere.defines(TerrainRenderer.withSceneLight(Map.of("FINISH_LIGHT", "")), gradeParts)).source())));
		} else {
			this.bloomBrightSceneProgram = this.fittedCopyProgram = this.fittedBothProgram = this.unfitProgram = this.historySceneProgram = this.finishProgram = null;
			this.bloomGlowProgram = this.finishLightProgram = this.handShownProgram = null;
		}
	}

	/** A full-screen pass built for the float scene holding light (TerrainRenderer.withSceneLight). */
	private GpuProgram sceneProgram(GlslPreprocessor.SourceLoader shaders, String name, String fragment, Map<String, String> defines) {
		return device.createProgram(ProgramDesc.graphics(name, GlslPreprocessor.process("lib/fullscreen.vert", shaders, Map.of()).source(),
			GlslPreprocessor.process(fragment, shaders, TerrainRenderer.withSceneLight(defines)).source()));
	}

	private GpuProgram program(GlslPreprocessor.SourceLoader shaders, String name, String vertex, String fragment) {
		return device.createProgram(ProgramDesc.graphics(name, GlslPreprocessor.process(vertex, shaders, Map.of()).source(),
			GlslPreprocessor.process(fragment, shaders, Map.of()).source()));
	}

	/**
	 * Whether what the game and other mods drew over the terrain this frame (entities, block entities and the like, not
	 * the hand) has been relit, with the light sources it was given among the light.
	 */
	boolean foreignRelit() {
		return foreignRelit;
	}

	/** A new frame: nothing has been relit in it yet. */
	void frameBegun() {
		foreignRelit = false;
		aroundMade = false;
	}

	/** The G-buffer's targets were made again: neither the picture before the hand nor the one for reflections is in them. */
	void targetsRemade() {
		handBeforeKept = false;
		historyValid = false;
	}

	/**
	 * Bloom: what gives off light glows beyond its own outline. Drawn last, over everything, and after the picture has
	 * been kept for the next frame's reflections (which would otherwise bloom a second time).
	 *
	 * @param scene whether the picture is the float scene (TerrainRenderer.SCENE_FLOAT), read and drawn over in place of
	 *              the game's frame; never for the hand, which is drawn over the frame after the float scene is fitted to it
	 */
	void drawBloom(TerrainRenderer.View view, RendererSettings settings, boolean layerShown, boolean scene) {
		drawBloom(view, settings, layerShown, scene, false);
	}

	/**
	 * As {@link #drawBloom(TerrainRenderer.View, RendererSettings, boolean, boolean)}, or, with {@code aside}, where the float
	 * scene holds light, with the glow kept aside (GbufferTargets.glow) and not added to the float scene, for a frame whose
	 * light goes to DLSS Ray Reconstruction (TerrainRenderer.keepsLight; {@link #finishLight} adds it to what that makes).
	 *
	 * @return whether the glow was kept aside: what is kept aside is this frame's (nothing, with bloom off)
	 */
	boolean drawBloom(TerrainRenderer.View view, RendererSettings settings, boolean layerShown, boolean scene, boolean aside) {
		boolean keep = aside && scene && TerrainRenderer.SCENE_LIGHT && targets.fits(view) && targets.glow != null;
		// (no hand yet this frame: markHand marks it once the game has drawn it)
		if (keep)
			device.clearColor(targets.handShownTarget, 0, 0, 0, 0, 0);
		if (settings.bloom() <= 0 || !settings.engineLighting() || layerShown || !targets.fits(view)) {
			// (no glow this frame: nothing is added)
			if (keep)
				device.clearColor(targets.glowTarget, 0, 0, 0, 0, 0);
			return keep;
		}
		device.pushDebugGroup("bloom");
		// (the float scene's alpha carries the relight's marks of what glows, as the frame's does: it was the frame's; where it
		// holds light, TerrainRenderer.SCENE_LIGHT, what glows is gathered as light, and laid back over it as light)
		GpuTexture picture = scene ? targets.scene : targets.frameColor(view);
		boolean light = scene && TerrainRenderer.SCENE_LIGHT;
		device.drawFullscreen(light ? bloomBrightSceneProgram : bloomBrightProgram, targets.bloomTarget[0], List.of(new TextureBinding(TextureUnits.BloomBright.FRAME, picture, layerSampler),
			new TextureBinding(TextureUnits.BloomBright.LIGHT, targets.light, layerSampler), new TextureBinding(TextureUnits.BloomBright.ALBEDO, targets.albedo, layerSampler),
			new TextureBinding(TextureUnits.BloomBright.FRAME_DEPTH, targets.sharedDepth, layerSampler),
			new TextureBinding(TextureUnits.BloomBright.TERRAIN_DEPTH, targets.depthCopy, layerSampler),
			new TextureBinding(TextureUnits.BloomBright.BEFORE_HAND, targets.handBefore, layerSampler),
			new TextureBinding(TextureUnits.BloomBright.BLENDED_GLOW, targets.blendedGlow, layerSampler)), uniforms);
		// spread a little: across into the spare, down into "near"
		device.drawFullscreen(bloomAcrossProgram, targets.bloomTarget[2], List.of(new TextureBinding(TextureUnits.BloomBlur.SOURCE, targets.bloom[0], lightmapSampler)), uniforms);
		device.drawFullscreen(bloomDownProgram, targets.bloomTarget[0], List.of(new TextureBinding(TextureUnits.BloomBlur.SOURCE, targets.bloom[2], lightmapSampler)), uniforms);
		// and a lot: three times more, from "near" into "wide"
		device.drawFullscreen(bloomAcrossProgram, targets.bloomTarget[2], List.of(new TextureBinding(TextureUnits.BloomBlur.SOURCE, targets.bloom[0], lightmapSampler)), uniforms);
		device.drawFullscreen(bloomDownProgram, targets.bloomTarget[1], List.of(new TextureBinding(TextureUnits.BloomBlur.SOURCE, targets.bloom[2], lightmapSampler)), uniforms);
		for (int more = 0; more < 2; more++) {
			device.drawFullscreen(bloomAcrossProgram, targets.bloomTarget[2], List.of(new TextureBinding(TextureUnits.BloomBlur.SOURCE, targets.bloom[1], lightmapSampler)), uniforms);
			device.drawFullscreen(bloomDownProgram, targets.bloomTarget[1], List.of(new TextureBinding(TextureUnits.BloomBlur.SOURCE, targets.bloom[2], lightmapSampler)), uniforms);
		}
		if (keep) {
			// (the glow as it would be added, every pixel of bloom's size written: for what ray reconstruction makes)
			device.drawFullscreen(bloomGlowProgram, targets.glowTarget, List.of(new TextureBinding(TextureUnits.BloomComposite.NEAR, targets.bloom[0], lightmapSampler),
				new TextureBinding(TextureUnits.BloomComposite.WIDE, targets.bloom[1], lightmapSampler)), uniforms);
		} else if (light) {
			// (each pixel of the float scene read and drawn by the pass itself, which adds the glow to its light)
			device.readOwnPixels();
			device.drawFullscreen(bloomCompositeSceneProgram, targets.sceneTarget, lookTable.with(List.of(new TextureBinding(TextureUnits.BloomComposite.NEAR, targets.bloom[0], lightmapSampler),
				new TextureBinding(TextureUnits.BloomComposite.WIDE, targets.bloom[1], lightmapSampler),
				new TextureBinding(TextureUnits.BloomComposite.SCENE, targets.scene, layerSampler))), uniforms);
		} else {
			List<TextureBinding> glow = List.of(new TextureBinding(TextureUnits.BloomComposite.NEAR, targets.bloom[0], lightmapSampler),
				new TextureBinding(TextureUnits.BloomComposite.WIDE, targets.bloom[1], lightmapSampler));
			device.drawFullscreenBlended(scene ? bloomCompositeSceneProgram : bloomCompositeProgram, scene ? targets.sceneTarget : null, scene ? lookTable.with(glow) : glow,
				uniforms);
		}
		device.popDebugGroup();
		return keep;
	}

	/**
	 * Finishes a picture of the world's light in place (util/fit.frag built with FINISH_LIGHT): bloom's glow, kept aside this
	 * frame ({@link #drawBloom(TerrainRenderer.View, RendererSettings, boolean, boolean, boolean)}), added to it, and the
	 * light fitted to the screen, with the Nether's or the End's grade where it is on, as the float scene's finishing fits
	 * it; no grain. The picture may be at any size: what DLSS Ray Reconstruction made at the window's size, or the float
	 * scene itself at the render size. Each pixel reads itself.
	 *
	 * @param target the framebuffer whose one colour is {@code picture}
	 */
	void finishLight(GpuTexture picture, GpuFramebuffer target) {
		device.pushDebugGroup("the world's light finished: bloom's glow, and the fit");
		device.readOwnPixels();
		List<TextureBinding> textures = new java.util.ArrayList<>(List.of(new TextureBinding(TextureUnits.Fit.SCENE, picture, layerSampler),
			new TextureBinding(TextureUnits.Fit.GLOW, targets.glow, lightmapSampler), new TextureBinding(TextureUnits.Fit.HAND, targets.handShown, lightmapSampler)));
		// (in the Nether with its atmosphere, the G-buffer's light levels too, whose mark keeps its grade off lava; and in the
		// End with its atmosphere, whose marks keep the End's grade off the End portal and gateway and off lava)
		if (nether.on())
			textures.add(new TextureBinding(TextureUnits.Fit.NETHER_LIGHT, targets.light, layerSampler));
		if (end.on())
			textures.add(new TextureBinding(TextureUnits.Fit.END_MARKS, targets.light, layerSampler));
		device.drawFullscreen(end.swap(nether.swap(finishLightProgram)), target, lookTable.with(textures), uniforms);
		device.popDebugGroup();
	}

	/**
	 * Keeps the picture as it stands, to know the hand by: just before the game draws the hand, for the frame's last solid
	 * pass's view ({@code view}, null when there was none).
	 */
	void beforeHand(TerrainRenderer.View view, RendererSettings settings, boolean layerShown) {
		handBeforeKept = false;
		if (view == null || !settings.relightForeign() || !settings.engineLighting() || layerShown || !targets.fits(view))
			return;
		GfxDevice.StateScope scope = device.preserveState();
		try {
			device.drawFullscreen(copyProgram, targets.handBeforeTarget, List.of(new TextureBinding(TextureUnits.Copy.SOURCE, targets.frameColor(view), layerSampler)), uniforms);
			handBeforeKept = true;
		} finally {
			scope.close();
		}
	}

	/**
	 * In a frame whose light goes to ray reconstruction (TerrainRenderer.keepsLight), just after the game has drawn the hand:
	 * where it is, so that the world's glow, kept aside and added after it, is not laid over it ({@link #finishLight}). Where
	 * the light is not kept the glow is added before the hand is drawn, and the hand covers it.
	 */
	void markHand(TerrainRenderer.View view) {
		if (handShownProgram == null || targets.handShown == null || !targets.fits(view))
			return;
		device.drawFullscreen(handShownProgram, targets.handShownTarget, List.of(new TextureBinding(TextureUnits.HandShown.FRAME, targets.frameColor(view), layerSampler),
			new TextureBinding(TextureUnits.HandShown.BEFORE_HAND, targets.handBefore, layerSampler)), uniforms);
	}

	/** Whether the picture before the hand was kept this frame, for the hand to be relit by; it is then used up. */
	boolean takeHandBefore() {
		if (!handBeforeKept)
			return false;
		handBeforeKept = false;
		return true;
	}

	/** While the hand is being relit: the block and sky light where the player stands, 0 to 15. */
	void handLight(int blockLight, int skyLight) {
		handBlockLight = blockLight * 16;
		handSkyLight = skyLight * 16;
	}

	/** The hand has been relit. */
	void handDone() {
		handBlockLight = -1;
	}

	/**
	 * Copies the picture as it stands into a target of the frame's size.
	 *
	 * @param source the game's frame (GbufferTargets.frameColor), or the float scene where that is the picture
	 */
	void copyFrame(GpuTexture source, GpuFramebuffer target) {
		List<TextureBinding> picture = bindings.textures();
		picture.add(bindings.bound(PassBindings.FOR_FRAME_COPY, TextureUnits.Copy.SOURCE, source, layerSampler));
		device.drawFullscreen(copyProgram, target, picture, uniforms);
	}

	/**
	 * With the float scene holding light (TerrainRenderer.SCENE_LIGHT): copies it, fitted to the screen, into what is behind
	 * the water, for the water to read as it always has (util/scene_convert.frag).
	 *
	 * @param both whether the float scene itself is fitted in place too (glass blended in finished colour,
	 *             TerrainRenderer.SCENE_LIGHT_GLASS off), the blended pass then drawing into it as stage 1's does
	 *             ({@link #unfitScene} turns it back after)
	 */
	void copyFitted(boolean both) {
		List<TextureBinding> picture = bindings.textures();
		picture.add(bindings.bound(PassBindings.FOR_FRAME_COPY, TextureUnits.SceneConvert.SCENE, targets.scene, layerSampler));
		if (both) {
			device.readOwnPixels();
			device.drawFullscreen(fittedBothProgram, targets.behindWaterSceneTarget, lookTable.with(picture), uniforms);
		} else {
			device.drawFullscreen(fittedCopyProgram, targets.behindWaterTarget, lookTable.with(picture), uniforms);
		}
	}

	/** Turns the float scene, fitted in place by {@link #copyFitted} for the blended pass, back to light (util/scene_convert.frag). */
	void unfitScene() {
		device.pushDebugGroup("the float scene back to light");
		List<TextureBinding> picture = bindings.textures();
		picture.add(bindings.bound(PassBindings.FOR_FRAME_COPY, TextureUnits.SceneConvert.SCENE, targets.scene, layerSampler));
		device.readOwnPixels();
		device.drawFullscreen(unfitProgram, targets.sceneTarget, lookTable.with(picture), uniforms);
		device.popDebugGroup();
	}

	/**
	 * Keeps the picture as it stands now, with the solid world relit, the blended terrain drawn and the light in the air
	 * laid over both, for the next frame's reflections to read; and the view it was drawn from, so a point can be found
	 * in it again.
	 *
	 * @param hidden whether a layer of the G-buffer is shown in place of the picture, other than the reflections' own
	 * @param scene  whether the picture is the float scene (TerrainRenderer.SCENE_FLOAT), kept in place of the game's frame;
	 *               where it holds light (SCENE_LIGHT), kept fitted to the screen with the curve alone undone
	 *               (util/scene_convert.frag), which is what the reflections undid of the finished picture themselves, and
	 *               which they then read as it is
	 */
	void keepHistory(TerrainRenderer.View view, RendererSettings settings, boolean hidden, boolean scene) {
		historyValid = false;
		if (!settings.reflections() || !settings.engineLighting() || hidden || !targets.fits(view))
			return;
		timings.begin(TerrainRenderer.HISTORY);
		historyInLight = scene && TerrainRenderer.SCENE_LIGHT;
		if (historyInLight) {
			List<TextureBinding> picture = bindings.textures();
			picture.add(bindings.bound(PassBindings.FOR_FRAME_COPY, TextureUnits.SceneConvert.SCENE, targets.scene, layerSampler));
			device.drawFullscreen(historySceneProgram, targets.historyTarget, lookTable.with(picture), uniforms);
		} else {
			copyFrame(scene ? targets.scene : targets.frameColor(view), targets.historyTarget);
		}
		timings.end(TerrainRenderer.HISTORY);
		// (without its jitter: a point is found again in the kept picture where it was, not where that frame's shift put it)
		previousViewProjection.set(frame.steady(view));
		previousX = view.cameraX();
		previousY = view.cameraY();
		previousZ = view.cameraZ();
		historyValid = true;
	}

	/** The copy's textures, made only when the copy is used; two more the size of the frame. */
	private void ensureForeignCopy() {
		if (foreignTarget != null)
			return;
		foreignColor = targets.layer("foreign colour", TextureFormat.RGBA8);
		foreignDepth = targets.layer("foreign depth", TextureFormat.R32F);
		foreignTarget = device.createFramebuffer(new FramebufferDesc("foreign copy", List.of(foreignColor, foreignDepth), null));
	}

	/** Sets the far shadow map the relight reads this frame, or null for none (only with TerrainRenderer.FAR_SHADOWS_WATER_ENTITIES). */
	void farShadowMap(GpuTexture map) {
		farShadowMap = map;
	}

	/**
	 * Relights what the game and other mods have drawn over the terrain since it was lit: entities, block entities,
	 * anything drawn with a shader of its own. Run where the game is about to draw its blended terrain, which is after
	 * all of those; and for the hand, after it is drawn. Nothing about how they are drawn is changed; their pixels are
	 * found by depth and rewritten.
	 *
	 * @param timed whether this is the frame's relighting, timed and counted (not the hand's)
	 * @param scene null, or where the frame takes the float scene (TerrainRenderer.SCENE_FLOAT; never for the hand) the
	 *              frame's colour with the float scene beside it: what is relit is written into both, and what was drawn
	 *              into the frame alone and is not relit is taken back into the float scene (foreign/light.frag)
	 */
	/**
	 * While the hand is relit: the depth the hands were drawn into, or null for the frame's own. With Veil the game draws
	 * the hands into Veil's first-person framebuffer, with a depth of its own, and the frame's depth still holds the world
	 * behind them: the hand was then shaded by which way the world behind it faces, and the world showed on it as if the
	 * hand could be seen through (the owner, 2026-12-10: "The arm and any items I hold are slightly seethrough").
	 */
	GpuTexture handDepth;

	void relightForeign(TerrainRenderer.View view, RendererSettings settings, boolean layerShown, boolean timed, GpuFramebuffer scene) {
		if (!settings.relightForeign() || !settings.engineLighting() || layerShown || !targets.fits(view))
			return;
		GpuTexture frameColor = targets.frameColor(view);
		if (timed)
			timings.begin(TerrainRenderer.FOREIGN);
		device.pushDebugGroup("relight foreign geometry");
		if (LIGHT_AROUND)
			makeLightAround();
		List<TextureBinding> textures = bindings.textures();
		if (FOREIGN_COPY) {
			// the old way, kept for a driver that will not let a pass read the pixel it writes: copy the pixels aside first
			ensureForeignCopy();
			device.clearColor(foreignTarget, 0, 0, 0, 0, 0);
			device.clearColor(foreignTarget, 1, 1, 0, 0, 0);
			device.drawFullscreen(foreignCopyProgram, foreignTarget, List.of(new TextureBinding(TextureUnits.ForeignCopy.FRAME, frameColor, layerSampler),
				new TextureBinding(TextureUnits.ForeignCopy.FRAME_DEPTH, targets.sharedDepth, layerSampler),
				new TextureBinding(TextureUnits.ForeignCopy.ALBEDO, targets.albedo, layerSampler),
				new TextureBinding(TextureUnits.ForeignCopy.TERRAIN_DEPTH, targets.depthCopy, layerSampler)),
				uniforms);
			textures.add(bindings.bound(PassBindings.FOR_FOREIGN, TextureUnits.Foreign.FOREIGN, foreignColor, layerSampler));
			textures.add(bindings.bound(PassBindings.FOR_FOREIGN, TextureUnits.Foreign.FOREIGN_DEPTH, foreignDepth, layerSampler));
			textures.add(bindings.bound(PassBindings.FOR_FOREIGN, TextureUnits.Foreign.ALBEDO, targets.albedo, layerSampler));
			textures.add(bindings.bound(PassBindings.FOR_FOREIGN, TextureUnits.Foreign.LIGHT, targets.light, layerSampler));
			textures.add(bindings.bound(PassBindings.FOR_FOREIGN, TextureUnits.Foreign.LIGHTMAP, frame.texture(view.lightmapHandle(), false), lightmapSampler));
		} else {
			// One pass, over the frame itself: each pixel reads its own colour and depth from the frame and, if someone
			// other than the engine drew it, writes it back relit. (There used to be a pass before this one that copied
			// those pixels into two more frame-sized textures, only so that this one could read them.)
			device.readOwnPixels();
			textures.add(bindings.bound(PassBindings.FOR_FOREIGN, TextureUnits.Foreign.FOREIGN, frameColor, layerSampler));
			// (for the hand, the depth the hands were drawn into, where it is not the frame's own: handDepth)
			GpuTexture drawnDepth = handDepth != null && handDepth.width() == targets.sharedDepth.width() && handDepth.height() == targets.sharedDepth.height()
				? handDepth : targets.sharedDepth;
			textures.add(bindings.bound(PassBindings.FOR_FOREIGN, TextureUnits.Foreign.FOREIGN_DEPTH, drawnDepth, layerSampler));
			textures.add(bindings.bound(PassBindings.FOR_FOREIGN, TextureUnits.Foreign.ALBEDO, targets.albedo, layerSampler));
			textures.add(bindings.bound(PassBindings.FOR_FOREIGN, TextureUnits.Foreign.LIGHT, targets.light, layerSampler));
			textures.add(bindings.bound(PassBindings.FOR_FOREIGN, TextureUnits.Foreign.TERRAIN_DEPTH, targets.depthCopy, layerSampler));
			textures.add(bindings.bound(PassBindings.FOR_FOREIGN, TextureUnits.Foreign.BEFORE_HAND, targets.handBefore, layerSampler));
			textures.add(bindings.bound(PassBindings.FOR_FOREIGN, TextureUnits.Foreign.LIGHTMAP, frame.texture(view.lightmapHandle(), false), lightmapSampler));
		}
		if (shadows.active()) {
			// (with rays, the sun's maps traced by rays, for the hand and what has no late ray of its own)
			textures.add(bindings.bound(PassBindings.FOR_FOREIGN, TextureUnits.Foreign.SHADOW_NEAR, rays.sunMap(0), shadowSampler));
			textures.add(bindings.bound(PassBindings.FOR_FOREIGN, TextureUnits.Foreign.SHADOW_WIDE, rays.sunMap(1), shadowSampler));
		}
		if (lights.lightShadows != null)
			textures.add(bindings.bound(PassBindings.FOR_FOREIGN, TextureUnits.Foreign.LIGHT_SHADOWS, lights.lightShadows, shadowSampler));
		if (lights.lightCells != null)
			textures.add(bindings.bound(PassBindings.FOR_FOREIGN, TextureUnits.Foreign.LIGHT_CELLS, lights.lightCells, layerSampler));
		farLamps.bind(textures, layerSampler);
		if (rays.lateRays() != null)
			textures.add(bindings.bound(PassBindings.FOR_FOREIGN, TextureUnits.Foreign.LATE_RAYS, rays.lateRays(), layerSampler));
		if (farShadowMap != null)
			textures.add(bindings.bound(PassBindings.FOR_FOREIGN, TextureUnits.Foreign.SHADOW_FAR_MAP, farShadowMap, shadowSampler));
		if (LIGHT_AROUND)
			textures.add(bindings.bound(PassBindings.FOR_FOREIGN, TextureUnits.Foreign.LIGHT_AROUND, aroundBlocks, lightmapSampler));
		if (scene != null) {
			// (the float scene, read at each pixel as the frame is, and drawn into beside it)
			textures.add(bindings.bound(PassBindings.FOR_FOREIGN, TextureUnits.Foreign.SCENE, targets.scene, layerSampler));
			device.drawFullscreen(end.swap(nether.swap(foreignLightSceneProgram)), scene, lookTable.with(textures), uniforms);
		} else {
			device.drawFullscreen(end.swap(nether.swap(LIGHT_AROUND ? foreignLightAroundProgram : foreignLightProgram)), null, textures, uniforms);
		}
		device.popDebugGroup();
		if (timed) {
			timings.end(TerrainRenderer.FOREIGN);
			foreignRelit = true;
		}
	}

	/**
	 * Takes back into the float scene (TerrainRenderer.SCENE_FLOAT) what was drawn into the frame alone since the two were
	 * last the same, where nothing is relit (foreign/take_back.frag): after the engine's glowing text, and in place of the
	 * relight while that is switched off. Each pixel of the float scene reads itself.
	 */
	void takeBack(TerrainRenderer.View view) {
		device.pushDebugGroup("the float scene takes back the frame");
		device.readOwnPixels();
		device.drawFullscreen(takeBackProgram, targets.sceneTarget, lookTable.with(List.of(new TextureBinding(TextureUnits.TakeBack.FRAME, targets.frameColor(view), layerSampler),
			new TextureBinding(TextureUnits.TakeBack.SCENE, targets.scene, layerSampler))), uniforms);
		device.popDebugGroup();
	}

	/**
	 * Once the world is drawn, where the float scene holds light (TerrainRenderer.SCENE_LIGHT; TerrainRenderer.finishedScene):
	 * takes back into it what was drawn into the frame alone since it was fitted, and fits the rest of it to the screen,
	 * every pixel (foreign/take_back.frag built with SCENE_FINISH). Each pixel of the float scene reads itself.
	 */
	void finishScene(TerrainRenderer.View view) {
		device.pushDebugGroup("the float scene takes back the frame, and is fitted");
		device.readOwnPixels();
		List<TextureBinding> both = new java.util.ArrayList<>(List.of(new TextureBinding(TextureUnits.TakeBack.FRAME, targets.frameColor(view), layerSampler),
			new TextureBinding(TextureUnits.TakeBack.SCENE, targets.scene, layerSampler)));
		// (in the Nether with its atmosphere, the G-buffer's light levels too, whose mark keeps its grade off lava)
		if (nether.on())
			both.add(new TextureBinding(TextureUnits.TakeBack.NETHER_LIGHT, targets.light, layerSampler));
		// (and in the End with its atmosphere, whose marks keep the End's grade off the End portal and gateway and off lava, as
		// the fit had them: EndAtmosphere)
		if (end.on())
			both.add(new TextureBinding(TextureUnits.TakeBack.END_MARKS, targets.light, layerSampler));
		device.drawFullscreen(end.swap(nether.swap(finishProgram)), targets.sceneTarget, lookTable.with(both), uniforms);
		device.popDebugGroup();
	}

	/**
	 * Puts the hand's light while it is relit (uPyramid.w, and the block and sky light in the fourth numbers of
	 * uSunDirection and uSunColor, over what the sun put there) and the picture kept for reflections (uPreviousViewProjection,
	 * uReflection) in the frame's block. Called once the sun's numbers are in it.
	 *
	 * @param readsLight whether the passes this is for read the picture kept for reflections as the float scene holding light
	 *                   keeps it (TerrainRenderer.SCENE_LIGHT): it is read only where it was kept that way, and a picture kept
	 *                   the other way (by a frame that did not take the float scene, or did) is not read
	 */
	void putUniforms(ByteBuffer u, TerrainRenderer.View view, RendererSettings settings, boolean readsLight) {
		u.putFloat(FrameUniforms.PYRAMID + 12, handBlockLight >= 0 ? 1 + 2 * (settings.heldReach() > 0 ? settings.heldSides() : 0) + Math.min(settings.heldReach(), 15) / 16 : 0);
		if (handBlockLight >= 0)
			u.putFloat(FrameUniforms.SUN_DIRECTION + 12, handBlockLight).putFloat(FrameUniforms.SUN_COLOR + 12, handSkyLight);
		previousViewProjection.get(FrameUniforms.PREVIOUS_VIEW_PROJECTION, u);
		u.putFloat(FrameUniforms.REFLECTION, (float) (view.cameraX() - previousX)).putFloat(FrameUniforms.REFLECTION + 4, (float) (view.cameraY() - previousY))
			.putFloat(FrameUniforms.REFLECTION + 8, (float) (view.cameraZ() - previousZ))
			.putFloat(FrameUniforms.REFLECTION + 12, historyValid && historyInLight == readsLight && settings.reflections() && settings.engineLighting() ? 1 : 0);
	}

	/** Lets go of the copy's textures (with the G-buffer). */
	void closeTargets() {
		if (foreignTarget != null) {
			foreignTarget.close();
			foreignColor.close();
			foreignDepth.close();
			foreignTarget = null;
		}
	}

	/**
	 * Makes the terrain's light levels round about each part of the screen for the relighting pass (LIGHT_AROUND), once a
	 * frame: the blocks' means, spread across, and spread down back into the first picture, which the pass reads.
	 */
	private void makeLightAround() {
		if (aroundMade)
			return;
		aroundMade = true;
		int width = (targets.light.width() + 31) / 32, height = (targets.light.height() + 31) / 32;
		if (aroundBlocks == null || aroundBlocks.width() != width || aroundBlocks.height() != height) {
			closeLightAround();
			aroundBlocks = device.createTexture(TextureDesc.of("light around", width, height, TextureFormat.RG16F, MemoryCategory.FRAME));
			aroundAcrossed = device.createTexture(TextureDesc.of("light around, across", width, height, TextureFormat.RG16F, MemoryCategory.FRAME));
			aroundBlocksTarget = device.createFramebuffer(new FramebufferDesc("light around", List.of(aroundBlocks), null));
			aroundAcrossedTarget = device.createFramebuffer(new FramebufferDesc("light around, across", List.of(aroundAcrossed), null));
		}
		device.drawFullscreen(aroundGather, aroundBlocksTarget, List.of(new TextureBinding(TextureUnits.LightAround.ALBEDO, targets.albedo, layerSampler),
			new TextureBinding(TextureUnits.LightAround.LIGHT, targets.light, layerSampler)),
			uniforms);
		device.drawFullscreen(aroundAcross, aroundAcrossedTarget, List.of(new TextureBinding(TextureUnits.LightAroundSpread.BLOCKS, aroundBlocks, layerSampler)), uniforms);
		device.drawFullscreen(aroundDown, aroundBlocksTarget, List.of(new TextureBinding(TextureUnits.LightAroundSpread.BLOCKS, aroundAcrossed, layerSampler)), uniforms);
	}

	private void closeLightAround() {
		if (aroundBlocks == null)
			return;
		aroundBlocksTarget.close();
		aroundAcrossedTarget.close();
		aroundBlocks.close();
		aroundAcrossed.close();
		aroundBlocks = null;
	}

	void close() {
		if (LIGHT_AROUND) {
			closeLightAround();
			foreignLightAroundProgram.close();
			aroundGather.close();
			aroundAcross.close();
			aroundDown.close();
		}
		if (foreignCopyProgram != null)
			foreignCopyProgram.close();
		copyProgram.close();
		bloomBrightProgram.close();
		bloomCompositeProgram.close();
		bloomAcrossProgram.close();
		bloomDownProgram.close();
		foreignLightProgram.close();
		if (foreignLightSceneProgram != null) {
			foreignLightSceneProgram.close();
			bloomCompositeSceneProgram.close();
			takeBackProgram.close();
		}
		for (GpuProgram each : new GpuProgram[] {bloomBrightSceneProgram, fittedCopyProgram, fittedBothProgram, unfitProgram, historySceneProgram, finishProgram,
			bloomGlowProgram, finishLightProgram, handShownProgram})
			if (each != null)
				each.close();
	}
}
