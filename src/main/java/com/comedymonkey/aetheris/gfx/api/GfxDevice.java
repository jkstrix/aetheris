package com.comedymonkey.aetheris.gfx.api;

import java.nio.ByteBuffer;
import java.util.List;
import java.util.OptionalLong;

/**
 * The graphics device that draws the frame, as the engine sees it. Nothing above this interface knows which graphics
 * API is underneath. What it shares with a device that only computes is in {@link ComputeDevice}.
 * <p>
 * Every method must be called on the render thread. Every resource it creates is charged to the memory budget the
 * device was built with, and credited when the resource is closed.
 */
public interface GfxDevice extends ComputeDevice {
	Capabilities capabilities();

	/** Which of the engine's devices this is: what it must find in the card, and which self-checks it is given. */
	default CapabilityRequirements.Profile profile() {
		return CapabilityRequirements.Profile.GL46;
	}

	/**
	 * A texture that already exists and belongs to someone else (Minecraft's depth buffer, another mod's target), to
	 * attach or sample. The device reads its size and format; it never changes or deletes it.
	 *
	 * @param nativeHandle the texture's identifier in the underlying graphics API
	 */
	GpuTexture importTexture(String label, long nativeHandle);

	GpuFramebuffer createFramebuffer(FramebufferDesc desc);

	GpuTimer createTimer(String label);

	/** A row of {@code size} places for readings of the GPU's clock, for timing the whole frame point by point (diag.FrameLedger). */
	GpuTimestamps createTimestamps(String label, int size);

	/** A fence after everything submitted so far. */
	GpuFence createFence();

	/**
	 * Fills {@code into} with one level of a texture as red, green, blue and alpha bytes, row by row from the texture's
	 * first row. Waits for the GPU; not for use every frame.
	 */
	void readTexture(GpuTexture texture, int level, ByteBuffer into);

	/**
	 * Copies one level of a texture, as {@link #readTexture} gives it (red, green, blue and alpha bytes, row by row from
	 * the texture's first row), into a {@link BufferUsage#CPU_READ_PERSISTENT} buffer at {@code offset}, without waiting
	 * for the GPU: the bytes may be read through the buffer's mapping once a fence made after this has signalled.
	 */
	void copyTextureToBuffer(GpuTexture texture, int level, GpuBuffer to, long offset);

	/** Fills {@code into}'s remaining bytes from a buffer at {@code offset}. Waits for the GPU; not for use in a frame. */
	void readBuffer(GpuBuffer buffer, long offset, ByteBuffer into);

	void copyBuffer(GpuBuffer from, long fromOffset, GpuBuffer to, long toOffset, long sizeBytes);

	/** Tells the GPU that this part of a persistently mapped buffer was written. */
	void flushMapped(GpuBuffer buffer, long offset, long sizeBytes);

	/**
	 * Runs a compute program over {@code groupsX} by {@code groupsY} by {@code groupsZ} work groups with these storage
	 * buffers bound, and makes its writes visible to what follows.
	 */
	void dispatchCompute(GpuProgram program, List<BufferBinding> buffers, int groupsX, int groupsY, int groupsZ);

	GpuVertexLayout createVertexLayout(VertexLayoutDesc desc);

	/**
	 * Starts a run of draws and compute dispatches that share one save and restore of the graphics state they touch:
	 * the state is read once here and put back once when the returned scope is closed, where each call made outside a
	 * scope reads and restores it for itself. A pass with many calls should run inside one. Within a scope, a call
	 * that draws into "whatever target the frame currently has bound" draws into the target that was bound when the
	 * scope began.
	 */
	StateScope preserveState();

	/**
	 * Says that the next draw may read, from a texture it is also drawing into, the very pixel it is about to write
	 * (and may read a depth texture it tests against but does not write). Without this the graphics API leaves such a
	 * reading undefined; with it, one reading of one's own pixel is well defined, and a copy made only to be read can be
	 * done without.
	 */
	default void readOwnPixels() {}

	/**
	 * Sets the constant colour blending may use (OpenGL's blend colour), in the state the game draws with as much as the
	 * engine's: for another renderer's drawing that marks what it draws by a constant (integration.GlowMarks). Nothing the
	 * engine or the game draws otherwise blends with it.
	 */
	default void blendConstant(float red, float green, float blue, float alpha) {}

	/**
	 * The same, for a pass that binds textures only to the first {@code unitCount} texture units (0 for a pass that binds
	 * none): only those units' bindings are saved and put back, which is most of what saving costs. A call inside the
	 * scope that binds to a higher unit leaves that unit changed.
	 */
	default StateScope preserveState(int unitCount) {
		return preserveState();
	}

	/** A run of calls sharing one save and restore of graphics state; see {@link #preserveState}. */
	interface StateScope extends AutoCloseable {
		@Override
		void close();
	}

	/**
	 * Fills one mip level of an RGBA8 texture from memory: four bytes a pixel, red first, rows from the top, with no
	 * padding between rows. An RGBA32F texture is filled likewise with four floats a pixel, in the machine's own byte
	 * order (terrain.FarLamps' grid and lamps).
	 */
	void writeTexture(GpuTexture texture, int level, ByteBuffer pixels);

	/**
	 * Fills rows {@code y} to {@code y + rows} of an RGBA8 or RGBA32F texture's first level, as {@link #writeTexture}
	 * fills a whole level: {@code pixels} holds those rows alone, from its position. So that a large texture can be sent a
	 * piece at a time, a few frames running, rather than all in one frame (terrain.FarLamps' grid).
	 */
	void writeTextureRows(GpuTexture texture, int y, int rows, ByteBuffer pixels);

	/** Fills one colour texture of a framebuffer with a value. */
	void clearColor(GpuFramebuffer target, int index, float red, float green, float blue, float alpha);

	/**
	 * A framebuffer's identifier in the graphics API, for handing it to code outside the engine that draws with that API
	 * directly (the game's own renderers, drawing entities into a shadow map).
	 */
	long nativeHandle(GpuFramebuffer target);

	/**
	 * Lets code outside the engine draw with the graphics API itself into one of the engine's framebuffers (Flywheel,
	 * drawing its instances into the G-buffer through the engine's Flywheel backend). For the length of {@code draw} the
	 * target is bound, with its region as the viewport, these textures and storage buffers are bound at their units and
	 * indices, and every other piece of state is as the game believes it to be: inside a state scope
	 * ({@link #preserveState}), the state the scope began with is put back first, since the foreign code keeps its own
	 * record of the game's state and draws by it. Afterwards the textures and buffers are unbound, the frame's own target
	 * is bound again, and a scope that was open goes on as if just opened, putting back at its end the state as the
	 * foreign code left it.
	 * <p>
	 * A device with nothing to bind (a test's) only runs it.
	 */
	default void drawForeign(GpuFramebuffer target, List<TextureBinding> textures, List<BufferBinding> storage, Runnable draw) {
		draw.run();
	}

	/** Fills a framebuffer's depth texture with a value: all of it, or the part set by {@link #setRegion}. */
	void clearDepth(GpuFramebuffer target, float depth);

	/**
	 * Limits drawing into a framebuffer, and clearing its depth, to a rectangle of it, until set again. Used to keep
	 * many small pictures in one texture. A framebuffer starts with the whole of itself as its region.
	 *
	 * @param x from the left, in pixels
	 * @param y from the bottom
	 */
	void setRegion(GpuFramebuffer target, int x, int y, int width, int height);

	/**
	 * Runs a fragment shader over every pixel of a target, with no depth test and no blending, and leaves every piece of
	 * graphics state it touched as it found it. The program's vertex shader must be the engine's full-screen one.
	 *
	 * @param target   where to draw; null for whatever target the frame currently has bound
	 * @param uniforms a buffer made visible to the shaders as uniform block 0, or null
	 */
	void drawFullscreen(GpuProgram program, GpuFramebuffer target, List<TextureBinding> textures, GpuBuffer uniforms);

	/** As {@link #drawFullscreen}, but what the program writes is mixed over what is there by its alpha, not put in its place. */
	void drawFullscreenBlended(GpuProgram program, GpuFramebuffer target, List<TextureBinding> textures, GpuBuffer uniforms);

	/**
	 * As {@link #drawFullscreenBlended} (blend) or {@link #drawFullscreen}, with the fragment shader run only at the pixels
	 * inside a rectangle of the target (the scissor test), for a pass that would write nothing outside it. The triangle is
	 * the same, so every pixel inside is drawn as without the rectangle. The target's region must be the whole of it. A
	 * device that cannot limit a draw draws every pixel.
	 *
	 * @param x from the left, in pixels of the target
	 * @param y from the bottom
	 */
	default void drawFullscreenWithin(GpuProgram program, GpuFramebuffer target, List<TextureBinding> textures, GpuBuffer uniforms, boolean blend, int x, int y,
		int width, int height) {
		if (blend)
			drawFullscreenBlended(program, target, textures, uniforms);
		else
			drawFullscreen(program, target, textures, uniforms);
	}

	/**
	 * As {@link #drawFullscreen}, but the target's depth is written: with whatever depth the program gives each pixel,
	 * whatever was there before (a depth texture filled from numbers a shader reads, which no other call can write). The
	 * program may read storage buffers.
	 */
	void drawFullscreenDepth(GpuProgram program, GpuFramebuffer target, List<TextureBinding> textures, List<BufferBinding> buffers, GpuBuffer uniforms);

	/**
	 * Draws indexed triangles, one draw per command in {@code commands}, and leaves every piece of graphics state it
	 * touched as it found it.
	 * <p>
	 * Each command is five 32-bit values: index count, instance count, first index, base vertex, base instance. Indices
	 * are 32-bit.
	 *
	 * @param target        where to draw; null for whatever target the frame currently has bound
	 * @param uniforms      a buffer made visible to the shaders as uniform block 0, or null
	 * @param commandOffset bytes into {@code commands} of the first command
	 */
	void drawIndexedIndirect(GpuFramebuffer target, GpuProgram program, GpuVertexLayout layout, GpuBuffer vertices, GpuBuffer indices, GpuBuffer commands,
		long commandOffset, int commandCount, List<TextureBinding> textures, List<BufferBinding> storage, GpuBuffer uniforms, DrawState state);

	/**
	 * As {@link #drawIndexedIndirect}, but how many commands to draw is a 32-bit number the GPU reads from {@code counts}
	 * at {@code countOffset} when it gets there, so a compute shader can decide it and the CPU never has to know.
	 *
	 * @param maxCount the most commands there can be
	 */
	void drawIndexedIndirectCount(GpuFramebuffer target, GpuProgram program, GpuVertexLayout layout, GpuBuffer vertices, GpuBuffer indices,
		GpuBuffer commands, long commandOffset, GpuBuffer counts, long countOffset, int maxCount, List<TextureBinding> textures,
		List<BufferBinding> storage, GpuBuffer uniforms, DrawState state);

	/**
	 * One run of {@link #drawIndexedIndirectRuns}: commands drawn from their own vertex buffer, with one storage buffer of
	 * their own beside the shared ones (the records of the quads in that mesh buffer).
	 *
	 * @param commandOffset bytes into the commands of the run's first command
	 * @param commandCount  how many commands the run has; with counts, the most there can be
	 * @param countOffset   with counts, bytes into them of the run's count; otherwise unused
	 * @param more          a second storage buffer of the run's own, or null for none (on OpenGL 4.1, the slots of the
	 *                      sections whose quads are in that mesh buffer: terrain.TerrainStreamer.meshSlots)
	 */
	record IndirectRun(GpuBuffer vertices, BufferBinding storage, long commandOffset, int commandCount, long countOffset, BufferBinding more) {
		public IndirectRun(GpuBuffer vertices, BufferBinding storage, long commandOffset, int commandCount, long countOffset) {
			this(vertices, storage, commandOffset, commandCount, countOffset, null);
		}
	}

	/**
	 * Several indirect draws one after another that differ only in their vertex buffer, one storage buffer and where their
	 * commands are: the same as {@link #drawIndexedIndirect} (or, with {@code counts}, {@link #drawIndexedIndirectCount})
	 * for each run in order, but with what they share bound once for all of them rather than once for each, which is
	 * most of what a draw costs the CPU (review of the CPU at 32 chunks, docs/reviews/2026-12-03-cpu-at-32-chunks.md).
	 *
	 * @param counts where the GPU reads each run's count, or null to draw each run's commands as given
	 */
	default void drawIndexedIndirectRuns(GpuFramebuffer target, GpuProgram program, GpuVertexLayout layout, GpuBuffer indices, GpuBuffer commands,
		GpuBuffer counts, List<TextureBinding> textures, List<BufferBinding> storage, GpuBuffer uniforms, DrawState state, List<IndirectRun> runs) {
		for (IndirectRun run : runs) {
			List<BufferBinding> all = new java.util.ArrayList<>(storage);
			all.add(run.storage());
			if (run.more() != null)
				all.add(run.more());
			if (counts == null)
				drawIndexedIndirect(target, program, layout, run.vertices(), indices, commands, run.commandOffset(), run.commandCount(), textures, all,
					uniforms, state);
			else
				drawIndexedIndirectCount(target, program, layout, run.vertices(), indices, commands, run.commandOffset(), counts, run.countOffset(),
					run.commandCount(), textures, all, uniforms, state);
		}
	}

	/** Starts a named section in graphics debuggers; does nothing unless debug labels are on. */
	void pushDebugGroup(String name);

	void popDebugGroup();

	/** Video memory the driver says is free right now, when it says. */
	OptionalLong availableVideoMemoryBytes();

	/** Releases the device's own objects. Resources created from it must be closed first. */
	@Override
	void close();
}
