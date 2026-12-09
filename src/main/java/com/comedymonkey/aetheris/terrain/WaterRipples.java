package com.comedymonkey.aetheris.terrain;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import com.comedymonkey.aetheris.gfx.api.BufferBinding;
import com.comedymonkey.aetheris.gfx.api.BufferDesc;
import com.comedymonkey.aetheris.gfx.api.BufferUsage;
import com.comedymonkey.aetheris.gfx.api.CapabilityRequirements;
import com.comedymonkey.aetheris.gfx.api.FramebufferDesc;
import com.comedymonkey.aetheris.gfx.api.GfxDevice;
import com.comedymonkey.aetheris.gfx.api.GpuBuffer;
import com.comedymonkey.aetheris.gfx.api.GpuFramebuffer;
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
 * Ripples on the water round the camera (batch 3 of the water's work, 2026-12-06: the owner's brief's "Ripple
 * propagation"): a field of four cells to a block, {@link #BLOCKS} blocks across, stepped on the GPU (water/ripples.comp)
 * and laid over the water's surface as it was (terrain/forward.frag, lib/living_water.glsl's livingRipple). Ripples spread
 * from where things touch the water ({@link #poke}), lose their strength as they go, and are turned back by the shore and
 * by whatever stands in the water.
 * <p>
 * The client says where the window is and, for each of its blocks, the height of the top of the water there that ripples
 * ({@link #surface}: integration.terrain.WaterContact). The field is kept round and round, so a move of the window costs
 * only its new edge. Steps are run a sixtieth of a second apart by the game's clock, and only while something has been
 * poked or changed in the last {@link #SETTLE_SECONDS}: still water costs nothing but the one read of its height.
 * <p>
 * What it costs: the field twice over and what the surface reads, 256 by 256 cells of four 16-bit floats each, 1.5 MB in
 * all; the window's heights, 16 kB; and while ripples run, up to {@link #MOST_STEPS} steps a frame over 65,536 cells.
 * <p>
 * Where there is no compute (OpenGL 4.1, a Mac) the same step is drawn as a fragment pass (water/ripples.frag): the field
 * and what the surface reads are its two targets, and the window's heights are read from a texture, not a buffer.
 */
public final class WaterRipples implements AutoCloseable {
	/** The window, in blocks across; its cells, across; and how many to a block. */
	public static final int BLOCKS = 64, CELLS = 256, CELLS_A_BLOCK = 4;
	/** A block of the window with no water that ripples. */
	public static final int NO_WATER = -2147483647;
	/** The most pokes laid in at one step (water/ripples.comp's POKES). */
	public static final int POKES = 32;
	/** How long a step is, in seconds; the most run in a frame (after a long one, the rest are let go). */
	static final float STEP_SECONDS = 1 / 60f;
	static final int MOST_STEPS = 4;
	/** How long steps go on after the last poke or change: by then what was set going has died away. */
	static final float SETTLE_SECONDS = 8;
	/**
	 * How hard a cell is pulled towards its neighbours a step ((speed * step / cell)^2: ripples spread at some three and a
	 * half blocks a second), what is kept of the motion each step (half of it gone in a little under a second), and of the
	 * foam (half of it gone in some three seconds).
	 */
	static final float PULL = 0.055f, KEPT = 0.988f, FOAM_KEPT = 0.996f;

	private static final int PARAM_BYTES = 48 + POKES * 32;

	private final GfxDevice device;
	private final GpuProgram stepper;
	/** Whether the step is drawn as a fragment pass (no compute: OpenGL 4.1). */
	private final boolean drawn;
	/** The window's heights: a buffer for the compute pass, or a texture holding the same bytes for the drawn one (the other is null). */
	private final GpuBuffer surfaces;
	private final GpuTexture surfaceHeights;
	private final GpuBuffer params;
	/** For the drawn step: each field with what the surface reads, as the two targets of the step that writes that field. */
	private final GpuFramebuffer[] targets = new GpuFramebuffer[2];
	/** The field and what the surface reads, made while the ripples are on (none held otherwise); {@code none} in their place. */
	private final GpuTexture[] field = new GpuTexture[2];
	private GpuTexture read;
	private final GpuTexture none;
	private final GpuSampler nearest;
	private final ByteBuffer surfaceBytes = ByteBuffer.allocateDirect(BLOCKS * BLOCKS * Integer.BYTES).order(ByteOrder.LITTLE_ENDIAN);
	private final ByteBuffer paramBytes = ByteBuffer.allocateDirect(PARAM_BYTES).order(ByteOrder.nativeOrder());
	private final int[] heights = new int[BLOCKS * BLOCKS];
	private final float[] pokes = new float[POKES * 6];
	private int pokeCount;
	/** Which of the two holds the last step's field. */
	private int turn;
	/** The window's first block, as the client last gave it; and the last step's window's first cell. */
	private int windowX, windowZ, lastCellX, lastCellZ;
	private boolean on, heightsChanged, begun, fromRest = true;
	/** Time owed to steps not yet run; time since the last poke or change; the game's clock at the last frame. */
	private float owed, quiet = SETTLE_SECONDS, lastClock = Float.NaN;

	WaterRipples(GfxDevice device, GlslPreprocessor.SourceLoader shaders) {
		this.device = device;
		this.drawn = device.profile() == CapabilityRequirements.Profile.GL41;
		if (drawn) {
			this.stepper = device.createProgram(ProgramDesc.graphics("water/ripples", GlslPreprocessor.process("lib/fullscreen.vert", shaders, Map.of()).source(),
				GlslPreprocessor.process("water/ripples.frag", shaders, Map.of()).source()));
			this.surfaces = null;
			this.surfaceHeights = device.createTexture(TextureDesc.of("water/ripples surfaces", BLOCKS, BLOCKS, TextureFormat.RGBA8, MemoryCategory.VOLUME));
		} else {
			this.stepper = device.createProgram(ProgramDesc.compute("water/ripples", GlslPreprocessor.process("water/ripples.comp", shaders, Map.of()).source()));
			this.surfaces = device.createBuffer(new BufferDesc("water/ripples surfaces", surfaceBytes.capacity(), BufferUsage.DYNAMIC, MemoryCategory.VOLUME));
			this.surfaceHeights = null;
		}
		this.params = device.createBuffer(new BufferDesc("water/ripples step", PARAM_BYTES, BufferUsage.DYNAMIC, MemoryCategory.VOLUME));
		// (read while the ripples are off: one cell, no water in it; lib/living_water.glsl wraps cells by what is bound)
		this.none = device.createTexture(TextureDesc.of("water/ripples none", 1, 1, TextureFormat.RGBA16F, MemoryCategory.VOLUME));
		ByteBuffer noWater = ByteBuffer.allocateDirect(8).order(ByteOrder.nativeOrder());
		noWater.putShort((short) 0).putShort((short) 0).putShort((short) 0).putShort((short) 0xBC00).flip();
		device.writeTexture(none, 0, noWater);
		this.nearest = device.createSampler(new SamplerDesc("water/ripples, by cell", false, SamplerDesc.Mips.NONE));
		Arrays.fill(heights, NO_WATER);
		heightsChanged = true;
	}

	/** Turns the ripples on or off; off, the water reads no ripples (its surface is told there is no water anywhere). */
	public void on(boolean wanted) {
		if (wanted == on)
			return;
		on = wanted;
		if (on) {
			for (int i = 0; i < 2; i++)
				field[i] = device.createTexture(TextureDesc.of("water/ripples field " + i, CELLS, CELLS, TextureFormat.RGBA16F, MemoryCategory.VOLUME));
			read = device.createTexture(TextureDesc.of("water/ripples surface", CELLS, CELLS, TextureFormat.RGBA16F, MemoryCategory.VOLUME));
			if (drawn)
				for (int i = 0; i < 2; i++)
					targets[i] = device.createFramebuffer(new FramebufferDesc("water/ripples step to field " + i, List.of(field[i], read), null));
			begun = false;
			owed = 0;
			quiet = SETTLE_SECONDS;
		} else {
			Arrays.fill(heights, NO_WATER);
			pokeCount = 0;
			release();
		}
		fromRest = true;
		heightsChanged = true;
	}

	public boolean on() {
		return on;
	}

	/** Moves the window to begin at this block. Its blocks that are new to it are to be given their heights (none, until then). */
	public void window(int firstBlockX, int firstBlockZ) {
		if (firstBlockX == windowX && firstBlockZ == windowZ)
			return;
		for (int z = 0; z < BLOCKS; z++)
			for (int x = 0; x < BLOCKS; x++) {
				int blockX = firstBlockX + x, blockZ = firstBlockZ + z;
				boolean kept = blockX >= windowX && blockX < windowX + BLOCKS && blockZ >= windowZ && blockZ < windowZ + BLOCKS;
				if (!kept)
					heights[index(blockX, blockZ)] = NO_WATER;
			}
		windowX = firstBlockX;
		windowZ = firstBlockZ;
		heightsChanged = true;
	}

	public int windowX() {
		return windowX;
	}

	public int windowZ() {
		return windowZ;
	}

	/** Whether a block is in the window. */
	public boolean inWindow(int blockX, int blockZ) {
		return blockX >= windowX && blockX < windowX + BLOCKS && blockZ >= windowZ && blockZ < windowZ + BLOCKS;
	}

	/** The height of the top of the water at a block of the window that ripples (its block y), or {@link #NO_WATER}. */
	public void surface(int blockX, int blockZ, int height) {
		if (!on || !inWindow(blockX, blockZ))
			return;
		int at = index(blockX, blockZ);
		if (heights[at] != height) {
			heights[at] = height;
			heightsChanged = true;
		}
	}

	/** What {@link #surface} last gave for a block of the window; {@link #NO_WATER} outside it. */
	public int surfaceAt(int blockX, int blockZ) {
		return inWindow(blockX, blockZ) ? heights[index(blockX, blockZ)] : NO_WATER;
	}

	/**
	 * Something touching the water: the surface pushed down in a round dip, and foam laid there. Taken in at the next step;
	 * beyond {@link #POKES} before then, the weakest are let go.
	 *
	 * @param x where, in the world
	 * @param height the top of the water it touches (its block y)
	 * @param radius how wide the dip is, in blocks
	 * @param depth how far down it pushes the surface, in blocks
	 * @param foam how much foam it lays, 0 to 1
	 */
	public void poke(double x, double z, int height, float radius, float depth, float foam) {
		if (!on)
			return;
		int at = pokeCount;
		if (pokeCount == POKES) {
			// (the weakest is let go, if this one is stronger)
			at = 0;
			for (int i = 1; i < POKES; i++)
				if (pokes[i * 6 + 3] < pokes[at * 6 + 3])
					at = i;
			if (pokes[at * 6 + 3] >= depth)
				return;
		} else
			pokeCount++;
		pokes[at * 6] = (float) (x * CELLS_A_BLOCK);
		pokes[at * 6 + 1] = (float) (z * CELLS_A_BLOCK);
		pokes[at * 6 + 2] = radius * CELLS_A_BLOCK;
		pokes[at * 6 + 3] = depth;
		pokes[at * 6 + 4] = foam;
		pokes[at * 6 + 5] = height;
		quiet = 0;
	}

	/** This frame's steps, by the game's clock (seconds, starting again every 180). */
	void step(float clock) {
		if (read == null) {
			lastClock = Float.NaN;
			return;
		}
		float passed = Float.isNaN(lastClock) ? 0 : clock - lastClock;
		if (passed < 0)
			passed += 180;
		lastClock = clock;
		passed = Math.min(passed, MOST_STEPS * STEP_SECONDS);
		if (heightsChanged)
			quiet = 0;
		// (once, before anything reads it, a step to say there is no water anywhere yet)
		if (begun && quiet >= SETTLE_SECONDS) {
			owed = 0;
			return;
		}
		owed += passed;
		int steps = begun ? (int) (owed / STEP_SECONDS) : Math.max(1, (int) (owed / STEP_SECONDS));
		owed -= Math.min(owed, steps * STEP_SECONDS);
		for (int i = 0; i < steps; i++)
			runStep();
		quiet += passed;
	}

	private void runStep() {
		if (heightsChanged) {
			surfaceBytes.clear();
			surfaceBytes.asIntBuffer().put(heights);
			// (the same bytes either way: drawn, each height's four are a texel's four parts, which water/ripples.frag puts together)
			if (drawn)
				device.writeTexture(surfaceHeights, 0, surfaceBytes);
			else
				device.writeBuffer(surfaces, 0, surfaceBytes);
			heightsChanged = false;
		}
		int cellX = windowX * CELLS_A_BLOCK, cellZ = windowZ * CELLS_A_BLOCK;
		paramBytes.clear();
		paramBytes.putInt(cellX).putInt(cellZ).putInt(lastCellX).putInt(lastCellZ);
		paramBytes.putInt(pokeCount).putInt(fromRest || !begun ? 1 : 0).putInt(0).putInt(0);
		paramBytes.putFloat(PULL).putFloat(KEPT).putFloat(FOAM_KEPT).putFloat(0);
		for (int i = 0; i < POKES; i++) {
			boolean real = i < pokeCount;
			paramBytes.putFloat(real ? pokes[i * 6] - cellX : 0).putFloat(real ? pokes[i * 6 + 1] - cellZ : 0).putFloat(real ? pokes[i * 6 + 2] : 0)
				.putFloat(real ? pokes[i * 6 + 3] : 0);
		}
		for (int i = 0; i < POKES; i++) {
			boolean real = i < pokeCount;
			paramBytes.putFloat(real ? pokes[i * 6 + 4] : 0).putFloat(real ? pokes[i * 6 + 5] : 0).putFloat(0).putFloat(0);
		}
		paramBytes.flip();
		device.writeBuffer(params, 0, paramBytes);
		if (drawn)
			device.drawFullscreen(stepper, targets[1 - turn], List.of(new TextureBinding(TextureUnits.WaterRipples.PREVIOUS, field[turn], nearest),
				new TextureBinding(TextureUnits.WaterRipples.SURFACES, surfaceHeights, nearest)), params);
		else
			device.dispatchCompute(stepper, List.of(new BufferBinding(0, surfaces)), List.of(new TextureBinding(TextureUnits.WaterRipples.PREVIOUS, field[turn], nearest)),
				List.of(new ImageBinding(0, field[1 - turn], 0), new ImageBinding(1, read, 0)), params, CELLS / 8, CELLS / 8, 1);
		turn = 1 - turn;
		lastCellX = cellX;
		lastCellZ = cellZ;
		pokeCount = 0;
		begun = true;
		fromRest = false;
	}

	/** What the water's surface reads (lib/living_water.glsl's uRippleSurface), bound at {@code unit}. */
	TextureBinding binding(int unit) {
		return new TextureBinding(unit, read != null ? read : none, nearest);
	}

	private static int index(int blockX, int blockZ) {
		return (blockX & (BLOCKS - 1)) + (blockZ & (BLOCKS - 1)) * BLOCKS;
	}

	@Override
	public void close() {
		stepper.close();
		if (surfaces != null)
			surfaces.close();
		if (surfaceHeights != null)
			surfaceHeights.close();
		params.close();
		release();
		none.close();
		nearest.close();
	}

	private void release() {
		for (int i = 0; i < 2; i++)
			if (targets[i] != null) {
				targets[i].close();
				targets[i] = null;
			}
		for (int i = 0; i < 2; i++)
			if (field[i] != null) {
				field[i].close();
				field[i] = null;
			}
		if (read != null) {
			read.close();
			read = null;
		}
	}
}
