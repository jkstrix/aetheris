package com.comedymonkey.aetheris.core;

import com.comedymonkey.aetheris.gfx.api.GfxDevice;
import com.comedymonkey.aetheris.memory.MemoryBudget;

/**
 * What the engine needs from the game it runs inside. The engine's core knows the game only through this, so it can be
 * built and tested without it.
 */
public interface HostEnvironment {
	boolean isModLoaded(String modId);

	/** A device on the game's graphics context. Called on the render thread. */
	GfxDevice createDevice(MemoryBudget budget, EngineSettings settings);

	/** The game's own render target, as it is now. Called on the render thread. */
	MainTarget mainTarget();

	/**
	 * What a second graphics API on this machine offers for hardware ray tracing, as lines of text for the log and the
	 * overlay. Called once each time the engine switches on.
	 */
	java.util.List<String> describeTracingDevice(GfxDevice device);

	/** The world's terrain, for the engine to mesh. */
	com.comedymonkey.aetheris.terrain.TerrainStreamer.Source terrainSource();

	/** The engine's shader files, by path under its shader folder. */
	com.comedymonkey.aetheris.shader.GlslPreprocessor.SourceLoader shaderSource();

	/**
	 * Reasons the engine must not switch on that only the host can know (a hook into the game that did not take), in
	 * words a player can read; empty when there are none. Asked each time the engine is about to switch on.
	 */
	default java.util.List<String> startProblems() {
		return java.util.List.of();
	}

	/** The engine switched on or off: the game must rebuild what it draws. */
	void onModeChanged(EngineMode mode);

	/**
	 * The game's render target.
	 *
	 * @param depthTextureHandle the depth texture's identifier in the graphics API
	 */
	record MainTarget(int width, int height, long depthTextureHandle) {}
}
