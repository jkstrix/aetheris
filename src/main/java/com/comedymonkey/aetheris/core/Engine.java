package com.comedymonkey.aetheris.core;

import java.util.OptionalLong;

import com.comedymonkey.aetheris.diag.FrameTimeHistogram;
import com.comedymonkey.aetheris.diag.Profiler;
import com.comedymonkey.aetheris.gfx.api.GfxDevice;
import com.comedymonkey.aetheris.gfx.api.GpuTimer;
import com.comedymonkey.aetheris.memory.MemoryBudget;
import com.comedymonkey.aetheris.terrain.TerrainRenderer;
import com.comedymonkey.aetheris.terrain.TerrainStreamer;

/**
 * The running engine: everything that exists only while the engine is on. Made by {@link EngineController} when the
 * engine switches on and closed when it switches off, after which nothing of it is left on the GPU.
 * <p>
 * At this stage of the project (phase 1, milestone 1C) the engine keeps its own meshes of the world's terrain current
 * on the GPU and draws them in place of the game's own terrain: solid terrain through its G-buffer, blended terrain
 * straight into the frame, both shaded as the game shades them. Everything else in the frame is still the game's.
 */
public final class Engine implements AutoCloseable {
	/** Frame times are kept for about this many frames. */
	private static final int HISTOGRAM_WINDOW = 600;

	private final GfxDevice device;
	private final MemoryBudget budget;
	private final Profiler profiler = new Profiler();
	private final FrameTimeHistogram frameTimes = new FrameTimeHistogram(HISTOGRAM_WINDOW);
	private final int levelScope = profiler.scope("level (game)");
	private final GpuTimer levelTimer;
	private final java.util.List<String> tracingDevice;
	private final TerrainStreamer terrain;
	private final TerrainRenderer terrainRenderer;
	/** Brings the world up to the window's size when it is drawn smaller, and the temporal upscaler (stages U3 and U4). */
	private final com.comedymonkey.aetheris.upscale.Upscaler upscaler;
	/** Motion blur (docs/phases/13-motion-blur.md); holds nothing on the device until it is first asked for. */
	private final com.comedymonkey.aetheris.blur.MotionBlur motionBlur;
	/** Measures how bright the picture is, for automatic exposure; makes nothing until it is first used (docs/phases/13-automatic-exposure.md). */
	private final com.comedymonkey.aetheris.exposure.ExposureMeter exposureMeter;
	/** The Nether portal's crossing drawn as the tear (docs/phases/16-the-portal-crossing.md); holds nothing until it is first drawn. */
	private final com.comedymonkey.aetheris.crossing.CrossingPass crossing;
	private final int terrainDrawScope = profiler.scope("terrain drawing");
	private final int terrainScope = profiler.scope("terrain streaming");

	private static final org.slf4j.Logger LOGGER = org.slf4j.LoggerFactory.getLogger("Aetheris");
	private boolean terrainReported;
	private long terrainQuietSince;
	private long lastFrameStart;
	private boolean inLevel;
	private double levelGpuMillis;
	private long frames;

	Engine(GfxDevice device, MemoryBudget budget, java.util.List<String> tracingDevice, TerrainStreamer.Source terrainSource,
		com.comedymonkey.aetheris.shader.GlslPreprocessor.SourceLoader shaders) {
		this.device = device;
		this.budget = budget;
		this.tracingDevice = java.util.List.copyOf(tracingDevice);
		// Whatever is made here before a later step fails (a shader the driver rejects, say) is closed again: the caller
		// closes only the device, and without this every failed start left the streamer's threads and buffers behind.
		TerrainStreamer streamer = new TerrainStreamer(device, terrainSource);
		TerrainRenderer renderer = null;
		com.comedymonkey.aetheris.upscale.Upscaler upscaling = null;
		try {
			renderer = new TerrainRenderer(device, streamer, shaders);
			upscaling = new com.comedymonkey.aetheris.upscale.Upscaler(device, shaders);
			this.levelTimer = device.createTimer("level (game)");
		} catch (RuntimeException | Error e) {
			if (upscaling != null)
				upscaling.close();
			if (renderer != null)
				renderer.close();
			streamer.close();
			throw e;
		}
		this.terrain = streamer;
		this.terrainRenderer = renderer;
		this.upscaler = upscaling;
		this.motionBlur = new com.comedymonkey.aetheris.blur.MotionBlur(device, shaders);
		this.exposureMeter = new com.comedymonkey.aetheris.exposure.ExposureMeter(device, shaders);
		this.crossing = new com.comedymonkey.aetheris.crossing.CrossingPass(device, shaders);
	}

	/** A frame starts. */
	void beginFrame(long nowNanos) {
		if (lastFrameStart != 0)
			frameTimes.record(nowNanos - lastFrameStart);
		lastFrameStart = nowNanos;
		frames++;
		terrainRenderer.frameStarted();
		upscaler.timings().endFrame();
		motionBlur.frameStarted();
		crossing.frameStarted();
		exposureMeter.endFrame();
		OptionalLong gpu;
		while ((gpu = levelTimer.poll()).isPresent())
			levelGpuMillis += (gpu.getAsLong() / 1.0e6 - levelGpuMillis) * 0.1;
		profiler.begin(terrainScope);
		com.comedymonkey.aetheris.diag.WholeFrame.enter(com.comedymonkey.aetheris.diag.WholeFrame.STREAMING);
		terrain.frame();
		com.comedymonkey.aetheris.diag.WholeFrame.leave(com.comedymonkey.aetheris.diag.WholeFrame.STREAMING);
		profiler.end(terrainScope);
		reportTerrainOnceSettled(nowNanos);
	}

	/**
	 * Logs, once each time the engine switches on, what the first burst of meshing came to: the figures worth having in a
	 * log when someone reports a problem. "Settled" is a second with meshes built and none in progress.
	 */
	private void reportTerrainOnceSettled(long nowNanos) {
		if (terrainReported)
			return;
		TerrainStreamer.Stats stats = terrain.stats();
		if (stats.meshesBuilt() == 0 || stats.building() > 0) {
			terrainQuietSince = nowNanos;
			return;
		}
		if (nowNanos - terrainQuietSince < 1_000_000_000L)
			return;
		terrainReported = true;
		LOGGER.info("Terrain meshed: {} sections with geometry of {} known ({} still waiting for neighbours), {} vertices, {} MB in {} buffers, "
			+ "{} ms per mesh on {} threads; {} MB of meshes on the CPU", stats.meshed(), stats.known(), stats.waiting(), stats.vertices(), stats.meshBytes() >> 20,
			stats.arenaBlocks(), String.format(java.util.Locale.ROOT, "%.2f", stats.meshMillis()), stats.workers(),
			com.comedymonkey.aetheris.mesh.MeshMemory.liveBytes() >> 20);
	}

	/** A frame ends. */
	void endFrame() {
		profiler.endFrame();
	}

	/** The game starts drawing the world. */
	void beginLevel() {
		if (inLevel)
			return;
		inLevel = true;
		terrainRenderer.beginFrame();
		profiler.begin(levelScope);
		levelTimer.begin();
	}

	/** The game has drawn the world. */
	void endLevel() {
		if (!inLevel)
			return;
		inLevel = false;
		// the frame's world is complete and the hand not yet drawn: the motion vectors are made from its depth
		terrainRenderer.levelDrawn();
		levelTimer.end();
		profiler.end(levelScope);
	}

	public GfxDevice device() {
		return device;
	}

	public MemoryBudget budget() {
		return budget;
	}

	public Profiler profiler() {
		return profiler;
	}

	public FrameTimeHistogram frameTimes() {
		return frameTimes;
	}

	/** CPU time the game spent drawing the world, smoothed over recent frames, in milliseconds. */
	public double levelCpuMillis() {
		return profiler.smoothedMillis(levelScope);
	}

	/** GPU time the game's world drawing took, smoothed over recent frames, in milliseconds. */
	public double levelGpuMillis() {
		return levelGpuMillis;
	}

	/** What the machine offers for hardware ray tracing, as found when the engine switched on. */
	public java.util.List<String> tracingDevice() {
		return tracingDevice;
	}

	/** Draws one pass of the terrain into the frame's current target. */
	void drawTerrain(TerrainRenderer.Pass pass, TerrainRenderer.View view) {
		profiler.begin(terrainDrawScope);
		terrainRenderer.draw(pass, view);
		profiler.end(terrainDrawScope);
	}

	public TerrainRenderer terrainRenderer() {
		return terrainRenderer;
	}

	/** CPU time the render thread spends each frame drawing terrain, smoothed, in milliseconds. */
	public double terrainDrawCpuMillis() {
		return profiler.smoothedMillis(terrainDrawScope);
	}

	/** Whether the first burst of terrain meshing since the engine switched on has finished. */
	public boolean terrainSettled() {
		return terrainReported;
	}

	/** The terrain's meshes and the work that keeps them current. */
	public TerrainStreamer terrain() {
		return terrain;
	}

	/** CPU time the render thread spends each frame keeping terrain meshes current, smoothed, in milliseconds. */
	public double terrainCpuMillis() {
		return profiler.smoothedMillis(terrainScope);
	}

	/** What brings the world up to the window's size (stages U3 and U4). */
	public com.comedymonkey.aetheris.upscale.Upscaler upscaler() {
		return upscaler;
	}

	/** Motion blur (docs/phases/13-motion-blur.md). */
	public com.comedymonkey.aetheris.blur.MotionBlur motionBlur() {
		return motionBlur;
	}

	/** The Portal Crossing's pass (docs/phases/16-the-portal-crossing.md). */
	public com.comedymonkey.aetheris.crossing.CrossingPass crossing() {
		return crossing;
	}

	/** The exposure meter, for automatic exposure. */
	public com.comedymonkey.aetheris.exposure.ExposureMeter exposureMeter() {
		return exposureMeter;
	}

	/** Frames since the engine switched on. */
	public long frames() {
		return frames;
	}

	@Override
	public void close() {
		if (inLevel) {
			inLevel = false;
			levelTimer.end();
		}
		levelTimer.close();
		motionBlur.close();
		crossing.close();
		exposureMeter.close();
		upscaler.close();
		terrainRenderer.close();
		terrain.close();
		// (the whole frame's GPU readings were made on this device, and go before it)
		com.comedymonkey.aetheris.diag.WholeFrame.deviceClosing(device);
		device.close();
	}
}
