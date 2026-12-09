package com.comedymonkey.aetheris.terrain;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;

import com.comedymonkey.aetheris.gfx.api.BufferBinding;
import com.comedymonkey.aetheris.gfx.api.BufferDesc;
import com.comedymonkey.aetheris.gfx.api.BufferUsage;
import com.comedymonkey.aetheris.gfx.api.GfxDevice;
import com.comedymonkey.aetheris.gfx.api.GpuBuffer;
import com.comedymonkey.aetheris.gfx.api.GpuProgram;
import com.comedymonkey.aetheris.gfx.api.GpuSampler;
import com.comedymonkey.aetheris.gfx.api.GpuTexture;
import com.comedymonkey.aetheris.gfx.api.ImageBinding;
import com.comedymonkey.aetheris.gfx.api.ProgramDesc;
import com.comedymonkey.aetheris.gfx.api.SamplerDesc;
import com.comedymonkey.aetheris.gfx.api.TextureBinding;
import com.comedymonkey.aetheris.gfx.api.TextureDesc;
import com.comedymonkey.aetheris.gfx.api.TextureFormat;
import com.comedymonkey.aetheris.memory.MemoryCategory;
import com.comedymonkey.aetheris.shader.GlslPreprocessor;

/**
 * The Nether's heat volume (work list O4, N2; docs/analysis/2026-12-03-nether-atmosphere-plan.md, "The shared piece"): a
 * grid round the camera in cells of two blocks, 128 by 48 by 128 of them (256 by 96 by 256 blocks), holding for each cell
 * of air the lava light that reaches it and how hot it is, which every layer in the air reads (lib/nether.glsl,
 * netherHeat). Built on the GPU (nether/heat.comp) from each cell's seed, which the client finds in the world a section at a
 * time (integration.NetherHeatScan) and gives here ({@link #putSection}): how much lava is in it, whether some falls, and
 * whether it is solid. The heat is then spread outward through the air in steps, a solid cell stopping it.
 * <p>
 * The window follows the camera a section at a time ({@link #window}); the seeds are kept with each section in a slot of
 * its own (its place modulo the window's size), so a move asks only for the sections it brings in. Steps are run only while
 * something has changed: the window, or a section's seeds ({@link #SETTLE} steps after the last change, {@link #STEPS_A_FRAME}
 * a frame). A still scene costs nothing.
 * <p>
 * What it costs: the seeds, 768 KB; the volume twice over (the last step's and this one's), 3 MB each in two 16-bit floats;
 * and while it settles, two steps a frame over 786,432 cells, seven texel reads each.
 */
public final class HeatVolume implements AutoCloseable {
	/** The window, in sections across, up and along. */
	public static final int SECTIONS_X = 16, SECTIONS_Y = 6, SECTIONS_Z = 16;
	/** One section's seeds: a byte for each of its 8 by 8 by 8 cells, at (y * 8 + z) * 8 + x. */
	public static final int SECTION_BYTES = 512;
	/** What a seed's bits say (nether/heat.comp): how many of the cell's blocks are lava, some of it falls, the cell is solid. */
	public static final int LAVA_COUNT = 15, FALLING = 16, SOLID = 32;
	/** The volume laid out flat: 48 levels of 128 by 128, in eight columns and six rows. */
	static final int WIDTH = 1024, HEIGHT = 768;
	/** How many steps settle a change (light reaches some fifteen cells before it is next to nothing), and how many are run a frame. */
	static final int SETTLE = 16, STEPS_A_FRAME = 2;

	private final GfxDevice device;
	/** Whether the step is drawn as a fragment pass (nether/heat.frag), where there is no compute (OpenGL 4.1, a Mac). */
	private final boolean drawn;
	/**
	 * The seeds: a buffer for the compute pass, or for the drawn one a texture holding the same bytes, four to a texel, each
	 * section's 512 in a row of its own, the row its slot (the other is null).
	 */
	private final GpuBuffer seeds;
	private final GpuTexture seedTexels;
	private final GpuBuffer params;
	/** For the drawn step: each of the two volumes as the target of the step that writes it. */
	private final com.comedymonkey.aetheris.gfx.api.GpuFramebuffer[] targets = new com.comedymonkey.aetheris.gfx.api.GpuFramebuffer[2];
	private final GpuTexture[] volume = new GpuTexture[2];
	private final GpuProgram spread;
	private final GpuSampler nearest, linear;
	private final ByteBuffer paramBytes = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder());
	/** Which of the two holds the last step's result. */
	private int turn;
	/** The window asked for, and the window the last result is of, in the world's sections. */
	private int wantX, wantY, wantZ, resultX, resultY, resultZ;
	private boolean wanted, hasResult;
	/** Steps still to run before what has changed has settled. */
	private int toSettle;

	HeatVolume(GfxDevice device, GlslPreprocessor.SourceLoader shaders) {
		this.device = device;
		this.drawn = device.profile() == com.comedymonkey.aetheris.gfx.api.CapabilityRequirements.Profile.GL41;
		int slots = SECTIONS_X * SECTIONS_Y * SECTIONS_Z, bytes = slots * SECTION_BYTES;
		// (nothing anywhere until the sections are found: a slot no section was given holds no lava and no rock)
		if (drawn) {
			this.spread = device.createProgram(ProgramDesc.graphics("nether/heat", GlslPreprocessor.process("lib/fullscreen.vert", shaders, java.util.Map.of()).source(),
				GlslPreprocessor.process("nether/heat.frag", shaders, java.util.Map.of()).source()));
			this.seeds = null;
			this.seedTexels = device.createTexture(TextureDesc.of("nether/heat seeds", SECTION_BYTES / 4, slots, TextureFormat.RGBA8, MemoryCategory.VOLUME));
			device.writeTexture(seedTexels, 0, ByteBuffer.allocateDirect(bytes));
		} else {
			this.spread = device.createProgram(ProgramDesc.compute("nether/heat", GlslPreprocessor.process("nether/heat.comp", shaders, java.util.Map.of()).source()));
			this.seeds = device.createBuffer(new BufferDesc("nether/heat seeds", bytes, BufferUsage.DYNAMIC, MemoryCategory.VOLUME));
			this.seedTexels = null;
			device.writeBuffer(seeds, 0, ByteBuffer.allocateDirect(bytes));
		}
		this.params = device.createBuffer(new BufferDesc("nether/heat spread", 32, BufferUsage.DYNAMIC, MemoryCategory.VOLUME));
		for (int i = 0; i < 2; i++)
			volume[i] = device.createTexture(TextureDesc.of("nether/heat volume " + i, WIDTH, HEIGHT, TextureFormat.RG16F, MemoryCategory.VOLUME));
		if (drawn)
			for (int i = 0; i < 2; i++)
				targets[i] = device.createFramebuffer(new com.comedymonkey.aetheris.gfx.api.FramebufferDesc("nether/heat step to volume " + i, List.of(volume[i]), null));
		this.nearest = device.createSampler(new SamplerDesc("nether/heat, by cell", false, SamplerDesc.Mips.NONE));
		this.linear = device.createSampler(new SamplerDesc("nether/heat, between cells", true, SamplerDesc.Mips.NONE));
	}

	/** The slot a section's seeds are kept in: its place modulo the window's size, as nether/heat.comp finds it. */
	public static int slot(int sectionX, int sectionY, int sectionZ) {
		return (Math.floorMod(sectionY, SECTIONS_Y) * SECTIONS_Z + Math.floorMod(sectionZ, SECTIONS_Z)) * SECTIONS_X + Math.floorMod(sectionX, SECTIONS_X);
	}

	/** Moves the window to begin at this section (its lowest corner, in the world's sections). */
	public void window(int sectionX, int sectionY, int sectionZ) {
		if (wanted && sectionX == wantX && sectionY == wantY && sectionZ == wantZ)
			return;
		wanted = true;
		wantX = sectionX;
		wantY = sectionY;
		wantZ = sectionZ;
		toSettle = SETTLE;
	}

	/** A section's seeds, {@link #SECTION_BYTES} of them from {@code cells}' position, into its slot. */
	public void putSection(int sectionX, int sectionY, int sectionZ, ByteBuffer cells) {
		if (drawn)
			device.writeTextureRows(seedTexels, slot(sectionX, sectionY, sectionZ), 1, cells);
		else
			device.writeBuffer(seeds, (long) slot(sectionX, sectionY, sectionZ) * SECTION_BYTES, cells);
		toSettle = SETTLE;
	}

	/** Runs this frame's steps, while something changed has yet to settle. */
	void spread() {
		if (!wanted)
			return;
		for (int step = 0; step < STEPS_A_FRAME && toSettle > 0; step++, toSettle--) {
			paramBytes.clear();
			paramBytes.putInt(wantX).putInt(wantY).putInt(wantZ).putInt(0);
			paramBytes.putInt((wantX - resultX) * 8).putInt((wantY - resultY) * 8).putInt((wantZ - resultZ) * 8).putInt(hasResult ? 0 : 1);
			paramBytes.flip();
			device.writeBuffer(params, 0, paramBytes);
			if (drawn)
				device.drawFullscreen(spread, targets[1 - turn], List.of(new TextureBinding(TextureUnits.NetherHeat.PREVIOUS, volume[turn], nearest),
					new TextureBinding(TextureUnits.NetherHeat.SEEDS, seedTexels, nearest)), params);
			else
				device.dispatchCompute(spread, List.of(new BufferBinding(0, seeds)), List.of(new TextureBinding(TextureUnits.NetherHeat.PREVIOUS, volume[turn], nearest)),
					List.of(new ImageBinding(0, volume[1 - turn], 0)), params, 128 / 8, 48 / 4, 128 / 8);
			turn = 1 - turn;
			resultX = wantX;
			resultY = wantY;
			resultZ = wantZ;
			hasResult = true;
		}
	}

	/** Whether there is a result to read. */
	boolean ready() {
		return hasResult;
	}

	/** The last result, bound for a pass to read at {@code unit} between cells (lib/nether.glsl's uNetherHeat); null while there is none. */
	TextureBinding binding(int unit) {
		return hasResult ? new TextureBinding(unit, volume[turn], linear) : null;
	}

	/** Where the last result's window begins, in blocks from the camera's block (uNetherVolume.xyz). */
	float originX(int cameraBlockX) {
		return resultX * 16 - cameraBlockX;
	}

	float originY(int cameraBlockY) {
		return resultY * 16 - cameraBlockY;
	}

	float originZ(int cameraBlockZ) {
		return resultZ * 16 - cameraBlockZ;
	}

	@Override
	public void close() {
		spread.close();
		if (seeds != null)
			seeds.close();
		if (seedTexels != null)
			seedTexels.close();
		for (com.comedymonkey.aetheris.gfx.api.GpuFramebuffer each : targets)
			if (each != null)
				each.close();
		params.close();
		for (GpuTexture each : volume)
			each.close();
		nearest.close();
		linear.close();
	}
}
