package com.comedymonkey.aetheris.terrain;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.comedymonkey.aetheris.gfx.api.FramebufferDesc;
import com.comedymonkey.aetheris.gfx.api.GfxDevice;
import com.comedymonkey.aetheris.gfx.api.GpuBuffer;
import com.comedymonkey.aetheris.gfx.api.GpuFramebuffer;
import com.comedymonkey.aetheris.gfx.api.GpuProgram;
import com.comedymonkey.aetheris.gfx.api.GpuSampler;
import com.comedymonkey.aetheris.gfx.api.GpuTexture;
import com.comedymonkey.aetheris.gfx.api.ProgramDesc;
import com.comedymonkey.aetheris.gfx.api.SamplerDesc;
import com.comedymonkey.aetheris.gfx.api.TextureBinding;
import com.comedymonkey.aetheris.gfx.api.TextureDesc;
import com.comedymonkey.aetheris.gfx.api.TextureFormat;
import com.comedymonkey.aetheris.memory.MemoryCategory;
import com.comedymonkey.aetheris.shader.GlslPreprocessor;

/**
 * The look's grade undone by a table, where the float scene holds light (review SH15's cost; TerrainRenderer.SCENE_LIGHT,
 * lib/screen_fit.glsl, lookUngradeTable). Every pass that writes the float scene undoes the fit to the screen of what it
 * drew, and the grade's part of that was four turns of the grade at every pixel: about half of what SH15 cost the sky. The
 * grade depends on nothing but the colour, the look's amount and how far it is day, which are the same for the whole
 * frame, so the first three of those turns are taken once a frame for 32 x 32 x 32 colours (util/look_table.frag) into a
 * table of 32 x 1024 texels of four 32-bit floats (512 KB), and the passes read it between texels and take the last turn
 * themselves.
 * <p>
 * The table is drawn before the first pass that reads it in a frame, whichever that is (the sky, or the lighting pass
 * where the engine draws no sky), from the frame's numbers as that pass has them; and every draw of a pass built with
 * SCENE_LIGHT binds it at {@link #UNIT} by passing its textures through {@link #with} (a pass that includes the file
 * and does not undo the fit reads nothing at that unit, and binding it there costs nothing). Unit 20 is used by no other
 * pass: terrain.LookTableTest holds every shader, and every draw of these passes, to that. It is above every unit the
 * game binds, and above those a state scope saves and puts back (Gl46Device, 0 to 16), so it is left bound once a pass
 * has drawn, as the lighting pass's units over 16 are.
 * <p>
 * On by default with the float scene holding light; {@code -Daetheris.lookTable=false} undoes the grade by the sums at
 * every pixel as before (LOOK_UNGRADE_EXACT), for measuring. Read once.
 */
final class LookTable {
	/** Whether the grade is to be undone by the table where the float scene holds light; see above. */
	static final boolean ASKED = Boolean.parseBoolean(System.getProperty("aetheris.lookTable", "true"));
	/** The colours along each side of the table (lib/screen_fit.glsl, LOOK_TABLE_SIZE). */
	static final int SIZE = 32;
	/** The texture unit it is bound at (lib/screen_fit.glsl, uLookTable), as TextureUnits has it. */
	static final int UNIT = TextureUnits.LOOK_TABLE;

	private final GfxDevice device;
	private final GpuBuffer uniforms;
	private final GpuTexture texture;
	private final GpuFramebuffer target;
	private final GpuProgram fill;
	private final GpuSampler sampler;
	private final TextureBinding binding;
	/** Whether the table has been drawn this frame. */
	private boolean filled;

	/** The table where the float scene holds light and the table is asked for; one that binds nothing otherwise. */
	static LookTable make(GfxDevice device, GlslPreprocessor.SourceLoader shaders, GpuBuffer uniforms) {
		return TerrainRenderer.SCENE_LIGHT && ASKED ? new LookTable(device, shaders, uniforms) : new LookTable();
	}

	private LookTable() {
		device = null;
		uniforms = null;
		texture = null;
		target = null;
		fill = null;
		sampler = null;
		binding = null;
	}

	/** @param uniforms the frame's numbers (FrameUniforms), which every pass that reads the table draws with */
	private LookTable(GfxDevice device, GlslPreprocessor.SourceLoader shaders, GpuBuffer uniforms) {
		this.device = device;
		this.uniforms = uniforms;
		texture = device.createTexture(TextureDesc.of("look table", SIZE, SIZE * SIZE, TextureFormat.RGBA32F, MemoryCategory.TEXTURE));
		target = device.createFramebuffer(new FramebufferDesc("look table", List.of(texture), null));
		fill = device.createProgram(ProgramDesc.graphics("util/look table", GlslPreprocessor.process("lib/fullscreen.vert", shaders, Map.of()).source(),
			GlslPreprocessor.process("util/look_table.frag", shaders, TerrainRenderer.withSceneLight(Map.of("LOOK_TABLE_FILL", ""))).source()));
		sampler = device.createSampler(new SamplerDesc("look table", true, SamplerDesc.Mips.NONE));
		binding = new TextureBinding(UNIT, texture, sampler);
	}

	/** A frame of the game starts: the table is drawn again before it is next read. */
	void frameStarted() {
		filled = false;
	}

	/**
	 * The textures a pass built with SCENE_LIGHT is drawn with, and the table: added to {@code textures} where that is a list
	 * of the passes' own (an ArrayList, PassBindings.textures), and otherwise to a copy. The table is drawn first if it has
	 * not been this frame. Where there is no table, {@code textures} as it is. A list that already ends with the table is
	 * given it once.
	 */
	List<TextureBinding> with(List<TextureBinding> textures) {
		if (binding == null)
			return textures;
		if (!filled) {
			filled = true;
			device.pushDebugGroup("look table");
			device.drawFullscreen(fill, target, List.of(), uniforms);
			device.popDebugGroup();
		}
		if (!textures.isEmpty() && textures.get(textures.size() - 1) == binding)
			return textures;
		if (textures instanceof ArrayList<TextureBinding> list) {
			list.add(binding);
			return list;
		}
		List<TextureBinding> more = new ArrayList<>(textures.size() + 1);
		more.addAll(textures);
		more.add(binding);
		return more;
	}

	void close() {
		if (binding == null)
			return;
		target.close();
		texture.close();
		fill.close();
		sampler.close();
	}
}
