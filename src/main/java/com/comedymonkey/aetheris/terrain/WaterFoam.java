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
 * The foam where waterfalls land (Waterfall Foam, the owner's brief of 2026-12-07: "Prefer drawing foam on the water
 * surface in the shader ... over thousands of individual particles"): a field of two cells to a block, {@link #BLOCKS}
 * blocks across, stepped on the GPU (water/foam.comp) and drawn on the water's own surface in square texels
 * (terrain/forward.frag, lib/waterfall_foam.glsl). As terrain.WaterRipples is, whose way of keeping a field round the
 * camera this follows: foam is made where falls land, more and less as each landing pulses; is pushed out from the landing
 * in a ring, carried on by the game's own flow, and thins away as it goes; stops at the shore and at whatever stands in the
 * water; and parts round whatever moves through it ({@link #poke}).
 * <p>
 * The client says where the window is and, for each of its blocks, the height of the water there that foam may lie on and
 * how much is made there ({@link #set}: integration.terrain.WaterfallSpray). The field is kept round and round, a block at
 * its place in the world modulo {@link #BLOCKS}. Steps are run a thirtieth of a second apart by the game's clock, and only
 * while foam is being made or what was made has yet to thin away.
 * <p>
 * What it costs: the field twice over and what the surface reads, 256 by 256 cells of four 16-bit floats each, 1.5 MB; the
 * window's blocks, 128 kB; and
 * while there is foam, a step over 65,536 cells every thirtieth of a second.
 */
public final class WaterFoam implements AutoCloseable {
	/** The window, in blocks across; its cells, across; and how many to a block. */
	public static final int BLOCKS = 128, CELLS = 256, CELLS_A_BLOCK = 2;
	/** A block of the window with no water foam may lie on. */
	public static final int NO_WATER = -2147483647;
	/** How long a step is, in seconds; the most run in a frame (after a long one, the rest are let go). */
	static final float STEP_SECONDS = 1 / 30f;
	static final int MOST_STEPS = 2;
	/** How long steps go on after the last foam was made: by then it has thinned to nothing that is drawn. */
	static final float SETTLE_SECONDS = 30;
	/**
	 * How much of a cell's foam is shared with its neighbours a step, and what is kept of it each step (half of it gone in
	 * four seconds).
	 */
	static final float SPREAD = 0.25f, KEPT = 0.99424f;
	/**
	 * The push of a landing: how much of a cell's is shared with its neighbours a step and what is kept of it (so it reaches
	 * some two and a half blocks before it is down to a third); how fast foam runs down it, in blocks a second for a fall of
	 * one a cell (a block and a half a second at the foot of the hardest landing, a fifth of a block five blocks out); and how
	 * fast the game's flow at its fullest carries foam, in blocks a second (as living water's patterns are carried:
	 * lib/living_water.glsl, LIVING_SPEED).
	 */
	static final float PUSH_SPREAD = 0.9f, PUSH_KEPT = 0.99f, PUSH_SPEED = 7f, FLOW_SPEED = 1.7f;
	/** The most pokes laid in at one step (water/foam.comp's POKES). */
	public static final int POKES = 16;

	private static final int PARAM_BYTES = 64 + POKES * 32;

	private final GfxDevice device;
	private final GpuProgram stepper;
	/** Whether the step is drawn as a fragment pass (water/foam.frag), where there is no compute (OpenGL 4.1, a Mac). */
	private final boolean drawn;
	/** The window's blocks: a buffer for the compute pass, or a texture holding the same bytes for the drawn one (the other is null). */
	private final GpuBuffer blocks;
	private final GpuTexture blockTexels;
	private final GpuBuffer params;
	/** For the drawn step: each field with what the surface reads, as the two targets of the step that writes that field. */
	private final GpuFramebuffer[] targets = new GpuFramebuffer[2];
	/** The field, made while the foam is on (none held otherwise); {@code none} in its place. */
	private final GpuTexture[] field = new GpuTexture[2];
	private GpuTexture read;
	private final float[] pokes = new float[POKES * 5];
	private int pokeCount;
	private final GpuTexture none;
	private final GpuSampler nearest;
	private final ByteBuffer blockBytes = ByteBuffer.allocateDirect(BLOCKS * BLOCKS * 2 * Integer.BYTES).order(ByteOrder.LITTLE_ENDIAN);
	private final ByteBuffer paramBytes = ByteBuffer.allocateDirect(PARAM_BYTES).order(ByteOrder.nativeOrder());
	private final int[] heights = new int[BLOCKS * BLOCKS], made = new int[BLOCKS * BLOCKS];
	/** Which of the two holds the last step's field. */
	private int turn;
	/** The window's first block, as the client last gave it; and the last step's window's first cell. */
	private int windowX, windowZ, lastCellX, lastCellZ;
	private boolean on, changed, begun, fromRest = true, making;
	/** Time owed to steps not yet run; time since foam was last made; the game's clock at the last frame. */
	private float owed, quiet = SETTLE_SECONDS, lastClock = Float.NaN;

	WaterFoam(GfxDevice device, GlslPreprocessor.SourceLoader shaders) {
		this.device = device;
		this.drawn = device.profile() == CapabilityRequirements.Profile.GL41;
		if (drawn) {
			this.stepper = device.createProgram(ProgramDesc.graphics("water/foam", GlslPreprocessor.process("lib/fullscreen.vert", shaders, Map.of()).source(),
				GlslPreprocessor.process("water/foam.frag", shaders, Map.of()).source()));
			this.blocks = null;
			this.blockTexels = device.createTexture(TextureDesc.of("water/foam blocks", BLOCKS * 2, BLOCKS, TextureFormat.RGBA8, MemoryCategory.VOLUME));
		} else {
			this.stepper = device.createProgram(ProgramDesc.compute("water/foam", GlslPreprocessor.process("water/foam.comp", shaders, Map.of()).source()));
			this.blocks = device.createBuffer(new BufferDesc("water/foam blocks", blockBytes.capacity(), BufferUsage.DYNAMIC, MemoryCategory.VOLUME));
			this.blockTexels = null;
		}
		this.params = device.createBuffer(new BufferDesc("water/foam step", PARAM_BYTES, BufferUsage.DYNAMIC, MemoryCategory.VOLUME));
		// (read while the foam is off: one cell, no water in it; lib/waterfall_foam.glsl wraps cells by what is bound)
		this.none = device.createTexture(TextureDesc.of("water/foam none", 1, 1, TextureFormat.RGBA16F, MemoryCategory.VOLUME));
		ByteBuffer noWater = ByteBuffer.allocateDirect(8).order(ByteOrder.nativeOrder());
		noWater.putShort((short) 0).putShort((short) 0).putShort((short) 0).putShort((short) 0xBC00).flip();
		device.writeTexture(none, 0, noWater);
		this.nearest = device.createSampler(new SamplerDesc("water/foam, by cell", false, SamplerDesc.Mips.NONE));
		Arrays.fill(heights, NO_WATER);
		changed = true;
	}

	/** Turns the foam on or off; off, the water reads none (its surface is told there is no water anywhere). */
	public void on(boolean wanted) {
		if (wanted == on)
			return;
		on = wanted;
		if (on) {
			for (int i = 0; i < 2; i++)
				field[i] = device.createTexture(TextureDesc.of("water/foam field " + i, CELLS, CELLS, TextureFormat.RGBA16F, MemoryCategory.VOLUME));
			read = device.createTexture(TextureDesc.of("water/foam surface", CELLS, CELLS, TextureFormat.RGBA16F, MemoryCategory.VOLUME));
			if (drawn)
				for (int i = 0; i < 2; i++)
					targets[i] = device.createFramebuffer(new FramebufferDesc("water/foam step to field " + i, List.of(field[i], read), null));
			begun = false;
			owed = 0;
			quiet = SETTLE_SECONDS;
		} else {
			Arrays.fill(heights, NO_WATER);
			Arrays.fill(made, 0);
			making = false;
			pokeCount = 0;
			release();
		}
		fromRest = true;
		changed = true;
	}

	public boolean on() {
		return on;
	}

	/**
	 * The window and all of its blocks, each at {@link #index} in the two lists.
	 *
	 * @param firstBlockX the window's first block
	 * @param height for each block, the height (its block y) of the water there that foam may lie on, or {@link #NO_WATER}
	 * @param foam for each block, in its low byte how much foam is made there, 0 to 255, and in the next two the game's flow
	 *        there east and south, each -127 to 127 for -1 to 1 with 128 added
	 */
	public void set(int firstBlockX, int firstBlockZ, int[] height, int[] foam) {
		if (!on)
			return;
		if (firstBlockX != windowX || firstBlockZ != windowZ || !Arrays.equals(height, heights) || !Arrays.equals(foam, made)) {
			windowX = firstBlockX;
			windowZ = firstBlockZ;
			System.arraycopy(height, 0, heights, 0, heights.length);
			System.arraycopy(foam, 0, made, 0, made.length);
			changed = true;
		}
		making = false;
		for (int each : made)
			if ((each & 255) > 0) {
				making = true;
				break;
			}
	}

	/** Where a block of the world is in the lists given to {@link #set}. */
	public static int index(int blockX, int blockZ) {
		return (blockX & (BLOCKS - 1)) + (blockZ & (BLOCKS - 1)) * BLOCKS;
	}

	/**
	 * Something moving through the water: the foam under it taken away and the water pushed aside, so that foam parts round
	 * it. Taken in at the next step; beyond {@link #POKES} before then, the rest are let go. Nothing while no foam is being
	 * made or lies about.
	 *
	 * @param x where, in the world
	 * @param height the top of the water it is in (its block y)
	 * @param radius how wide, in blocks
	 * @param strength how hard, 0 to 1
	 */
	public void poke(double x, double z, int height, float radius, float strength) {
		if (!on || pokeCount == POKES || quiet >= SETTLE_SECONDS)
			return;
		int at = pokeCount++ * 5;
		pokes[at] = (float) (x * CELLS_A_BLOCK);
		pokes[at + 1] = (float) (z * CELLS_A_BLOCK);
		pokes[at + 2] = radius * CELLS_A_BLOCK;
		pokes[at + 3] = strength;
		pokes[at + 4] = height;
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
		if (making)
			quiet = 0;
		// (once, before anything reads it, a step to say there is no water anywhere yet)
		if (begun && quiet >= SETTLE_SECONDS) {
			owed = 0;
			pokeCount = 0;
			return;
		}
		owed += passed;
		int steps = begun ? (int) (owed / STEP_SECONDS) : Math.max(1, (int) (owed / STEP_SECONDS));
		owed -= Math.min(owed, steps * STEP_SECONDS);
		for (int i = 0; i < steps; i++)
			runStep(clock);
		quiet += passed;
	}

	private void runStep(float clock) {
		if (changed) {
			blockBytes.clear();
			for (int i = 0; i < heights.length; i++)
				blockBytes.putInt(heights[i]).putInt(made[i]);
			blockBytes.flip();
			// (the same bytes either way: drawn, each number's four are a texel's four parts, two texels to a block, which
			// water/foam.frag puts together)
			if (drawn)
				device.writeTexture(blockTexels, 0, blockBytes);
			else
				device.writeBuffer(blocks, 0, blockBytes);
			changed = false;
		}
		int cellX = windowX * CELLS_A_BLOCK, cellZ = windowZ * CELLS_A_BLOCK;
		paramBytes.clear();
		paramBytes.putInt(cellX).putInt(cellZ).putInt(lastCellX).putInt(lastCellZ);
		paramBytes.putInt(pokeCount).putInt(fromRest || !begun ? 1 : 0).putInt(0).putInt(0);
		paramBytes.putFloat(SPREAD).putFloat(KEPT).putFloat(clock).putFloat(STEP_SECONDS);
		paramBytes.putFloat(PUSH_SPREAD).putFloat(PUSH_KEPT).putFloat(PUSH_SPEED).putFloat(FLOW_SPEED);
		for (int i = 0; i < POKES; i++) {
			boolean real = i < pokeCount;
			paramBytes.putFloat(real ? pokes[i * 5] - cellX : 0).putFloat(real ? pokes[i * 5 + 1] - cellZ : 0).putFloat(real ? pokes[i * 5 + 2] : 0)
				.putFloat(real ? pokes[i * 5 + 3] : 0);
		}
		for (int i = 0; i < POKES; i++)
			paramBytes.putFloat(i < pokeCount ? pokes[i * 5 + 4] : 0).putFloat(0).putFloat(0).putFloat(0);
		paramBytes.flip();
		device.writeBuffer(params, 0, paramBytes);
		if (drawn)
			device.drawFullscreen(stepper, targets[1 - turn], List.of(new TextureBinding(TextureUnits.WaterFoam.PREVIOUS, field[turn], nearest),
				new TextureBinding(TextureUnits.WaterFoam.BLOCKS, blockTexels, nearest)), params);
		else
			device.dispatchCompute(stepper, List.of(new BufferBinding(0, blocks)), List.of(new TextureBinding(TextureUnits.WaterFoam.PREVIOUS, field[turn], nearest)),
				List.of(new ImageBinding(0, field[1 - turn], 0), new ImageBinding(1, read, 0)), params, CELLS / 8, CELLS / 8, 1);
		turn = 1 - turn;
		pokeCount = 0;
		lastCellX = cellX;
		lastCellZ = cellZ;
		begun = true;
		fromRest = false;
	}

	/** What the water's surface reads (lib/waterfall_foam.glsl's uFoamField), bound at {@code unit}. */
	TextureBinding binding(int unit) {
		return new TextureBinding(unit, read != null && begun ? read : none, nearest);
	}

	@Override
	public void close() {
		stepper.close();
		if (blocks != null)
			blocks.close();
		if (blockTexels != null)
			blockTexels.close();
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
