package com.comedymonkey.aetheris.terrain;

import java.util.ArrayList;
import java.util.List;

import com.comedymonkey.aetheris.gfx.api.FramebufferDesc;
import com.comedymonkey.aetheris.gfx.api.GfxDevice;
import com.comedymonkey.aetheris.gfx.api.GpuFramebuffer;
import com.comedymonkey.aetheris.gfx.api.GpuTexture;
import com.comedymonkey.aetheris.gfx.api.ImageBinding;
import com.comedymonkey.aetheris.gfx.api.TextureDesc;
import com.comedymonkey.aetheris.gfx.api.TextureFormat;
import com.comedymonkey.aetheris.memory.MemoryCategory;

/**
 * The G-buffer and the other textures of the frame's size that the terrain renderer always has while it draws: made to
 * fit the game's frame, and made again whenever the game's depth texture changes size or is replaced (the window is
 * resized, or a video export resizes it). The textures a feature makes only when it is first wanted (the rays' pictures,
 * the motion vectors, the copy for relighting) are not here; they are made by {@link #layer} at this size, and let go of
 * by their own parts when the G-buffer is.
 * <p>
 * Everything here is read by the renderer's parts as it stands: a part asks {@link #fits} before it reads anything, as
 * the renderer did when all of this was its own.
 */
final class GbufferTargets {
	private final GfxDevice device;
	// the layers that say what each surface is, the depth they share with the game's frame, and the framebuffer of them
	GpuTexture albedo, normal, material, light, depthCopy, sharedDepth;
	GpuFramebuffer gbuffer;
	/** The size and the game's depth texture the targets were made for. */
	int width, height;
	long depthHandle = -1;
	/** The light in the air, drawn at half the frame's size. */
	GpuTexture shafts;
	GpuFramebuffer shaftsTarget;
	/** Bloom: the glow at a quarter of the frame's size (near: spread a little; wide: spread a lot; spare: for the spreading). */
	final GpuTexture[] bloom = new GpuTexture[3];
	final GpuFramebuffer[] bloomTarget = new GpuFramebuffer[3];
	/**
	 * With the float scene holding light (TerrainRenderer.SCENE_LIGHT; null otherwise): bloom's glow as it would be added to
	 * the light, kept aside at bloom's size in a frame whose light goes to DLSS Ray Reconstruction (TerrainRenderer.keepsLight),
	 * to be added to what that makes (bloom/glow_aside.frag; util/fit.frag built with FINISH_LIGHT).
	 */
	GpuTexture glow;
	GpuFramebuffer glowTarget;
	/**
	 * With it (null otherwise): where the hand is, at the render size, in a frame whose light goes to ray reconstruction
	 * (foreign/hand_shown.frag): the glow kept aside is not laid over it (util/fit.frag built with FINISH_LIGHT).
	 */
	GpuTexture handShown;
	GpuFramebuffer handShownTarget;
	/** What is behind the water: the picture as it stands just before the blended terrain is drawn, for water to look through. */
	GpuTexture behindWater;
	GpuFramebuffer behindWaterTarget;
	/**
	 * The picture as it stood just before the game drew the hand (TerrainRenderer.beforeHand): the hand is known by its
	 * pixels being other than this. (It was taken to be whatever had a depth at all, the game clearing the frame's depth
	 * before it draws the hand. With the mods the owner plays with, the frame's depth is neither cleared nor written by the
	 * hand: every pixel of the world passed for the hand, and the whole picture was relit as the hand, every frame.)
	 */
	GpuTexture handBefore;
	GpuFramebuffer handBeforeTarget;
	/**
	 * How much the blended terrain glows, pixel by pixel: the blended pass's second output, drawn beside the frame's own
	 * colour, since blended terrain is not in the G-buffer where solid terrain says how much it glows. For bloom.
	 */
	GpuTexture blendedGlow;
	/** Reflections: the last frame's picture, kept after its blended terrain and the light in the air were drawn. */
	GpuTexture history;
	GpuFramebuffer historyTarget;
	/** The depth pyramid culling tests against: half the frame's size at its largest, halving down to a single texel. */
	GpuTexture pyramid;
	int pyramidLevels;
	List<List<ImageBinding>> pyramidTargets;
	/**
	 * The float scene (review SH15, stage 1; TerrainRenderer.SCENE_FLOAT): the engine's finished picture at the frame's
	 * size in sixteen-bit floats, which the sky, the lighting pass and the relight write beside the game's eight-bit frame
	 * and the blended stage's passes in its place, fitted to that frame once at the end of that stage. Made only while the
	 * switch is on; null otherwise. With it,
	 * its framebuffer alone (for what reads the frame's depth as a texture while it draws: the clouds, the light in the
	 * air, bloom), and with the blended terrain's glow and the game's depth (the blended pass's).
	 */
	GpuTexture scene;
	GpuFramebuffer sceneTarget, sceneBlendedTarget;
	/**
	 * With the float scene holding light and glass blended in finished colour (TerrainRenderer.SCENE_LIGHT, and
	 * SCENE_LIGHT_GLASS off): what is behind the water with the float scene beside it, both written by the copy that fits
	 * the float scene to the screen before the blended pass (util/scene_convert.frag). Null otherwise.
	 */
	GpuFramebuffer behindWaterSceneTarget;
	/** The game's own colour texture, looked up again only when the game has replaced it (or the targets were made again). */
	private GpuTexture frameColor;
	private long frameColorHandle = -1;

	GbufferTargets(GfxDevice device) {
		this.device = device;
	}

	/** Whether there are targets, made for this view's frame: its size and its depth texture. */
	boolean fits(TerrainRenderer.View view) {
		return gbuffer != null && view.targetWidth() == width && view.targetHeight() == height && view.depthHandle() == depthHandle;
	}

	/** Makes the targets for a view's frame. Those there were must have been let go of first ({@link #close}). */
	void make(TerrainRenderer.View view) {
		width = view.targetWidth();
		height = view.targetHeight();
		depthHandle = view.depthHandle();
		albedo = layer("albedo", TextureFormat.RGBA8);
		normal = layer("normal", TextureFormat.RGB10_A2);
		material = layer("material", TextureFormat.RGBA8);
		light = layer("light", TextureFormat.RGBA8);
		// (with the distance ahead beside the depth where the lighting pass is to rebuild places from it: review SH3)
		depthCopy = layer("depth", TerrainRenderer.LINEAR_DISTANCE ? TextureFormat.RG32F : TextureFormat.R32F);
		sharedDepth = device.importTexture("game depth", view.depthHandle());
		gbuffer = device.createFramebuffer(new FramebufferDesc("g-buffer", List.of(albedo, normal, material, light, depthCopy), sharedDepth));
		// (with the float scene the light in the air, what is behind the water and the picture kept for reflections are kept
		// in sixteen-bit floats too, as the picture they are made from or laid over is: TerrainRenderer.SCENE_FLOAT)
		TextureFormat picture = TerrainRenderer.SCENE_FLOAT ? TextureFormat.RGBA16F : TextureFormat.RGBA8;
		shafts = device.createTexture(TextureDesc.of("g-buffer/light in the air", Math.max(1, width / 2), Math.max(1, height / 2), picture,
			MemoryCategory.FRAME));
		shaftsTarget = device.createFramebuffer(new FramebufferDesc("light in the air", List.of(shafts), null));
		for (int i = 0; i < 3; i++) {
			bloom[i] = device.createTexture(TextureDesc.of("g-buffer/bloom " + i, Math.max(1, width / 4), Math.max(1, height / 4), TextureFormat.RGBA16F,
				MemoryCategory.FRAME));
			bloomTarget[i] = device.createFramebuffer(new FramebufferDesc("bloom " + i, List.of(bloom[i]), null));
		}
		if (TerrainRenderer.SCENE_LIGHT) {
			glow = device.createTexture(TextureDesc.of("g-buffer/bloom's glow kept aside", Math.max(1, width / 4), Math.max(1, height / 4), TextureFormat.RGBA16F,
				MemoryCategory.FRAME));
			glowTarget = device.createFramebuffer(new FramebufferDesc("bloom's glow kept aside", List.of(glow), null));
			handShown = layer("where the hand is", TextureFormat.RGBA8);
			handShownTarget = device.createFramebuffer(new FramebufferDesc("where the hand is", List.of(handShown), null));
		}
		behindWater = layer("behind water", picture);
		behindWaterTarget = device.createFramebuffer(new FramebufferDesc("behind water", List.of(behindWater), null));
		handBefore = layer("the picture before the hand", TextureFormat.RGBA8);
		blendedGlow = layer("glow of blended terrain", TextureFormat.RGBA8);
		handBeforeTarget = device.createFramebuffer(new FramebufferDesc("the picture before the hand", List.of(handBefore), null));
		history = layer("history", picture);
		historyTarget = device.createFramebuffer(new FramebufferDesc("history", List.of(history), null));
		if (TerrainRenderer.SCENE_FLOAT) {
			scene = layer("scene", TextureFormat.RGBA16F);
			sceneTarget = device.createFramebuffer(new FramebufferDesc("the float scene", List.of(scene), null));
			sceneBlendedTarget = device.createFramebuffer(new FramebufferDesc("blended terrain and its glow, in the float scene", List.of(scene, blendedGlow), sharedDepth));
			if (TerrainRenderer.SCENE_LIGHT && !TerrainRenderer.SCENE_LIGHT_GLASS)
				behindWaterSceneTarget = device.createFramebuffer(new FramebufferDesc("behind water, and the float scene", List.of(behindWater, scene), null));
		}
		// the depth pyramid: half the frame's size at its largest, halving down to a single texel
		int pyramidWidth = Math.max(1, width / 2), pyramidHeight = Math.max(1, height / 2);
		pyramidLevels = 32 - Integer.numberOfLeadingZeros(Math.max(pyramidWidth, pyramidHeight));
		pyramid = device.createTexture(new TextureDesc("depth pyramid", pyramidWidth, pyramidHeight, TextureFormat.R32F, pyramidLevels, MemoryCategory.FRAME));
		List<List<ImageBinding>> levels = new ArrayList<>();
		for (int level = 0; level < pyramidLevels; level++)
			levels.add(List.of(new ImageBinding(0, pyramid, level)));
		pyramidTargets = levels;
		frameColor = null;
		if (!gbuffer.isComplete())
			throw new IllegalStateException("the G-buffer could not be built on the game's depth buffer: " + gbuffer.status());
	}

	/**
	 * The game has remade its frame's textures. They may have the size and even the identifiers of the old ones, so
	 * {@link #fits} cannot tell by comparing: it is told to start again.
	 */
	void remade() {
		depthHandle = -1;
	}

	/** The game's own colour texture, as this view has it. */
	GpuTexture frameColor(TerrainRenderer.View view) {
		if (frameColor == null || frameColorHandle != view.colorHandle()) {
			frameColor = device.importTexture("game colour", view.colorHandle());
			frameColorHandle = view.colorHandle();
		}
		return frameColor;
	}

	/** A texture of the frame's size, as the targets were last made. */
	GpuTexture layer(String name, TextureFormat format) {
		return device.createTexture(TextureDesc.of("g-buffer/" + name, width, height, format, MemoryCategory.FRAME));
	}

	/** Lets go of the targets, if there are any. */
	void close() {
		if (gbuffer == null)
			return;
		gbuffer.close();
		albedo.close();
		normal.close();
		material.close();
		light.close();
		depthCopy.close();
		sharedDepth.close();
		pyramid.close();
		historyTarget.close();
		history.close();
		if (scene != null) {
			if (behindWaterSceneTarget != null) {
				behindWaterSceneTarget.close();
				behindWaterSceneTarget = null;
			}
			sceneBlendedTarget.close();
			sceneTarget.close();
			scene.close();
			scene = null;
		}
		handBeforeTarget.close();
		handBefore.close();
		blendedGlow.close();
		behindWaterTarget.close();
		behindWater.close();
		shaftsTarget.close();
		for (int i = 0; i < 3; i++) {
			bloomTarget[i].close();
			bloom[i].close();
		}
		if (glow != null) {
			glowTarget.close();
			glow.close();
			glow = null;
			glowTarget = null;
			handShownTarget.close();
			handShown.close();
			handShown = null;
			handShownTarget = null;
		}
		shafts.close();
		gbuffer = null;
	}
}
