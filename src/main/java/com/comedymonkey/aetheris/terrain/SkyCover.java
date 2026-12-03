package com.comedymonkey.aetheris.terrain;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import java.util.Map;

import org.joml.Matrix4f;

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
 * The sky shaded only where it can be seen (review SH11). The sky is drawn before any terrain, so that what other mods
 * draw far off lands over it, and was shaded at every pixel of the frame, of which the terrain then covers half to nine
 * tenths. With this on, before the sky is drawn a small pass (sky/sky_cover.frag) marks each tile of 16 by 16 pixels
 * that last frame's terrain covered all round about, by last frame's depth pyramid seen along each tile's line of sight;
 * the sky pass leaves those tiles unshaded (sky/sky.frag, SKY_SKIPS); and once the solid terrain has been lit, the sky is
 * shaded at every pixel of those tiles that the terrain did not cover after all (SKY_FILL), so a wrong guess (the camera
 * moved or turned past the margin, a block was broken, a chunk went) costs work and never leaves a hole. The picture is
 * the same, but for one thing: something another mod draws far off, without depth, in a tile left unshaded that the
 * terrain then does not cover, is shaded over by the sky.
 * <p>
 * What it adds: the marking pass (a texel for each 16 by 16 pixels, up to sixteen reads of the pyramid each), one read of
 * the marks at every pixel of the sky pass, and the filling pass (one read of the marks at every pixel, and of the
 * terrain's depth at the pixels of marked tiles), against the sky's sums at every pixel the terrain covers. The sky's
 * sums are dearest at dusk and at night (stars, northern lights), so the saving is most then; by day in a view with
 * much sky it may be next to none. For measuring: off by default; {@code -Daetheris.skyWhereSeen=true} turns it on. Read
 * once.
 */
final class SkyCover {
	static final boolean ON = Boolean.parseBoolean(System.getProperty("aetheris.skyWhereSeen", "false"));
	/** The frame's pixels each way to one texel of the marks (the depth pyramid's level 3: sky/sky_cover.frag). */
	static final int TILE = 16;

	private final GfxDevice device;
	/** The marking pass, the sky pass that leaves marked tiles, and the filling pass; null while off. */
	private final GpuProgram cover, sky, fill;
	/** The two sky passes built for the float scene (TerrainRenderer.SCENE_FLOAT); null while either is off. */
	private final GpuProgram skyScene, fillScene;
	/** The marks, and the framebuffer they are drawn into; remade when the frame's size changes. */
	private GpuTexture marks;
	private GpuFramebuffer marksTarget;
	/** The depth pyramid built last, and the number of skies drawn when it was (it is built after the frame's sky). */
	private GpuTexture builtPyramid;
	private long builtAt = -1, skies;
	/** The view the pyramid was built from (the main view, without its jitter), while known. */
	private final Matrix4f builtView = new Matrix4f();
	/** Whether this frame's sky left tiles for the filling pass, which has not run yet. */
	private boolean waiting;
	/** Whether a frame's filling pass was ever missed: the sky is then drawn whole from that time on. */
	private boolean missed;
	private final ByteBuffer matrix = ByteBuffer.allocateDirect(64).order(ByteOrder.nativeOrder());
	private final LookTable lookTable;

	/** @param lookTable the table the sky built for the float scene holding light reads (LookTable) */
	SkyCover(GfxDevice device, GlslPreprocessor.SourceLoader shaders, LookTable lookTable) {
		this.device = device;
		this.lookTable = lookTable;
		if (!ON) {
			cover = sky = fill = skyScene = fillScene = null;
			return;
		}
		String fullscreen = GlslPreprocessor.process("lib/fullscreen.vert", shaders, Map.of()).source();
		cover = device.createProgram(ProgramDesc.graphics("sky/sky cover", fullscreen, GlslPreprocessor.process("sky/sky_cover.frag", shaders, Map.of()).source()));
		sky = device.createProgram(ProgramDesc.graphics("sky/sky, where seen", fullscreen, GlslPreprocessor.process("sky/sky.frag", shaders, TerrainRenderer.skyDefines(Map.of("SKY_SKIPS", ""))).source()));
		fill = device.createProgram(ProgramDesc.graphics("sky/sky, filled", fullscreen, GlslPreprocessor.process("sky/sky.frag", shaders, TerrainRenderer.skyDefines(Map.of("SKY_FILL", ""))).source()));
		if (TerrainRenderer.SCENE_FLOAT) {
			skyScene = device.createProgram(ProgramDesc.graphics("sky/sky, where seen, float scene", fullscreen,
				GlslPreprocessor.process("sky/sky.frag", shaders, TerrainRenderer.withScene(TerrainRenderer.skyDefines(Map.of("SKY_SKIPS", "")))).source()));
			fillScene = device.createProgram(ProgramDesc.graphics("sky/sky, filled, float scene", fullscreen,
				GlslPreprocessor.process("sky/sky.frag", shaders, TerrainRenderer.withScene(TerrainRenderer.skyDefines(Map.of("SKY_FILL", "")))).source()));
		} else {
			skyScene = fillScene = null;
		}
	}

	/**
	 * The depth pyramid has been built this frame from the terrain's first pass, seen from this view.
	 *
	 * @param steady the view without its jitter (the pyramid's own differs from it by under a pixel, which the margin takes in)
	 */
	void pyramidBuilt(GpuTexture pyramid, org.joml.Matrix4fc steady) {
		builtPyramid = pyramid;
		builtAt = skies;
		builtView.set(steady);
	}

	/**
	 * Draws the sky (before any terrain): only where last frame's terrain did not cover it round about, when that is
	 * known, and otherwise whole.
	 *
	 * @param whole    the sky pass that shades every pixel
	 * @param pyramid  the depth pyramid as it is now (last frame's), or null
	 * @param uniforms the frame's numbers, already written for this frame's sky; the view in uMotionPrevious is replaced
	 *                 by the pyramid's until the solid pass writes them all again
	 * @param target   what the sky is drawn into: null for the frame the game has bound, or the frame's colour with the
	 *                 float scene beside it (TerrainRenderer.SCENE_FLOAT), {@code whole} then being built for it
	 * @param scene    whether that is the float scene's
	 */
	void drawSky(GpuProgram whole, GpuTexture pyramid, GpuBuffer uniforms, GpuSampler sampler, GpuFramebuffer target, boolean scene) {
		boolean known = builtAt == skies && pyramid != null && pyramid == builtPyramid;
		skies++;
		if (waiting) {
			// (the last frame's sky left tiles that nothing filled: from now on it is drawn whole)
			waiting = false;
			missed = true;
			org.slf4j.LoggerFactory.getLogger("Aetheris").warn("The sky's filling pass did not run after the sky left tiles to it; the sky is shaded whole from now on");
		}
		if (!ON || missed || !known) {
			device.drawFullscreen(whole, target, scene ? lookTable.with(List.of()) : List.of(), uniforms);
			return;
		}
		int width = (pyramid.width() * 2 + TILE) / TILE, height = (pyramid.height() * 2 + TILE) / TILE;
		if (marks == null || marks.width() != width || marks.height() != height) {
			close(false);
			marks = device.createTexture(TextureDesc.of("sky's marks", width, height, TextureFormat.R32F, MemoryCategory.FRAME));
			marksTarget = device.createFramebuffer(new FramebufferDesc("sky's marks", List.of(marks), null));
		}
		builtView.get(matrix);
		device.writeBuffer(uniforms, FrameUniforms.MOTION_PREVIOUS, matrix);
		device.drawFullscreen(cover, marksTarget, List.of(new TextureBinding(TextureUnits.SkyMarks.LAST_PYRAMID, pyramid, sampler)), uniforms);
		List<TextureBinding> marked = List.of(new TextureBinding(TextureUnits.Sky.SKY_COVER, marks, sampler));
		device.drawFullscreen(scene ? skyScene : sky, target, scene ? lookTable.with(marked) : marked, uniforms);
		waiting = true;
	}

	/**
	 * Once the solid terrain has been lit: shades the sky at every pixel of the tiles left that the terrain did not cover.
	 *
	 * @param target as for drawSky, as the lighting pass drew this frame
	 * @param scene  whether that is the float scene's
	 */
	void fill(GpuTexture terrainDepth, GpuBuffer uniforms, GpuSampler sampler, GpuFramebuffer target, boolean scene) {
		if (!waiting)
			return;
		waiting = false;
		List<TextureBinding> read = List.of(new TextureBinding(TextureUnits.Sky.SKY_COVER, marks, sampler), new TextureBinding(TextureUnits.Sky.TERRAIN_DEPTH, terrainDepth, sampler));
		device.drawFullscreen(scene ? fillScene : fill, target, scene ? lookTable.with(read) : read, uniforms);
	}

	void close() {
		close(true);
	}

	private void close(boolean programs) {
		if (marksTarget != null)
			marksTarget.close();
		if (marks != null)
			marks.close();
		marksTarget = null;
		marks = null;
		if (programs && cover != null) {
			cover.close();
			sky.close();
			fill.close();
			if (skyScene != null) {
				skyScene.close();
				fillScene.close();
			}
		}
	}
}
