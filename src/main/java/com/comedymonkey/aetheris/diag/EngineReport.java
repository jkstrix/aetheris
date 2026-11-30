package com.comedymonkey.aetheris.diag;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.OptionalLong;

import com.comedymonkey.aetheris.core.ActivationBlocker;
import com.comedymonkey.aetheris.core.Engine;
import com.comedymonkey.aetheris.core.EngineController;
import com.comedymonkey.aetheris.gfx.api.Capabilities;
import com.comedymonkey.aetheris.memory.MemoryBudget;
import com.comedymonkey.aetheris.memory.MemoryCategory;
import com.comedymonkey.aetheris.terrain.TerrainRenderer;
import com.comedymonkey.aetheris.terrain.TerrainStreamer;

/**
 * The engine's state as lines of text, for the on-screen overlay and for logs: whether it is on and why not, what it is
 * running on, frame times, and memory.
 */
public final class EngineReport {
	private EngineReport() {}

	/**
	 * The few figures worth watching while playing: who is rendering, the frame time, and what the engine's terrain pass
	 * costs. Short on purpose: drawing text costs time every frame, and the full report costs about a millisecond.
	 *
	 * @param enabled whether the player has the engine switched on
	 */
	public static List<String> brief(EngineController controller, boolean enabled) {
		Engine engine = controller.engine();
		if (engine == null)
			return lines(controller, enabled);
		List<String> lines = new ArrayList<>();
		FrameTimeHistogram frames = engine.frameTimes();
		lines.add(String.format(Locale.ROOT, "Aetheris: %.2f ms (%.0f fps), 99th %.2f ms", frames.percentileMillis(0.5), frames.medianFps(),
			frames.percentileMillis(0.99)));
		var renderer = engine.terrainRenderer();
		double cpu = 0, gpu = 0;
		for (int stage = 0; stage < 8; stage++) {
			cpu += renderer.timings().cpuMillis(stage);
			gpu += renderer.timings().gpuMillis(stage);
		}
		lines.add(String.format(Locale.ROOT, "terrain: %d of %d solid sections, %d blended; %.2f ms CPU, %.2f ms GPU",
			renderer.solidDrawnFirstPass() + renderer.solidDrawnSecondPass(), renderer.solidSections(), renderer.sectionsDrawn(), cpu, gpu));
		return lines;
	}

	/** @param enabled whether the player has the engine switched on */
	public static List<String> lines(EngineController controller, boolean enabled) {
		List<String> lines = new ArrayList<>();
		Engine engine = controller.engine();
		if (engine == null) {
			lines.add("Aetheris: off (vanilla rendering)");
			if (enabled)
				for (ActivationBlocker blocker : controller.blockers())
					lines.add("  can't run: " + blocker.message());
			return lines;
		}

		Capabilities caps = engine.device().capabilities();
		lines.add("Aetheris: on");
		lines.add(caps.renderer() + ", " + caps.api());
		lines.addAll(engine.tracingDevice());

		FrameTimeHistogram frames = engine.frameTimes();
		lines.add(String.format(Locale.ROOT, "frame %.2f ms median (%.0f fps), %.2f ms 99th, %.2f ms worst of %d",
			frames.percentileMillis(0.5), frames.medianFps(), frames.percentileMillis(0.99), frames.worstMillis(), frames.count()));
		lines.add(String.format(Locale.ROOT, "world drawn by the game: %.2f ms CPU, %.2f ms GPU",
			engine.levelCpuMillis(), engine.levelGpuMillis()));

		TerrainStreamer.Stats terrain = engine.terrain().stats();
		lines.add(String.format(Locale.ROOT, "terrain: %d sections known, %d meshed, %d waiting, %d building on %d threads",
			terrain.known(), terrain.meshed(), terrain.waiting(), terrain.building(), terrain.workers()));
		lines.add(String.format(Locale.ROOT, "  %,d vertices, %s MB of mesh in %d buffers (%s MB), %.2f ms per mesh, %,d built",
			terrain.vertices(), megabytes(terrain.meshBytes()), terrain.arenaBlocks(), megabytes(terrain.arenaBytes()), terrain.meshMillis(),
			terrain.meshesBuilt()));
		lines.add(String.format(Locale.ROOT, "  %.2f ms of the frame, %s KB uploaded last frame", engine.terrainCpuMillis(), terrain.uploadBytes() >> 10));
		var renderer = engine.terrainRenderer();
		lines.add(String.format(Locale.ROOT, "drawing: %d of %d solid sections (%d seen before + %d newly in view), chosen on the GPU",
			renderer.solidDrawnFirstPass() + renderer.solidDrawnSecondPass(), renderer.solidSections(), renderer.solidDrawnFirstPass(),
			renderer.solidDrawnSecondPass()));
		lines.add("  " + cullingLine(renderer.cullingCounts()));
		lines.add(String.format(Locale.ROOT, "  %d blended sections, %d draw calls, %.2f ms CPU, %,d transparency re-sorts", renderer.sectionsDrawn(),
			renderer.drawCalls(), engine.terrainDrawCpuMillis(), engine.terrain().translucentResorts()));

		lines.add("materials: " + renderer.pbrCoverage());
		for (String line : renderer.timings().lines())
			lines.add("  " + line);
		if (engine.terrainRenderer().debugLayer() != com.comedymonkey.aetheris.terrain.TerrainRenderer.DebugLayer.NONE)
			lines.add("showing G-buffer layer: " + engine.terrainRenderer().debugLayer().description());

		MemoryBudget budget = engine.budget();
		lines.add("engine video memory: " + megabytes(budget.totalUsed()) + " of " + megabytes(budget.totalLimit()) + " MB budget");
		for (Map.Entry<MemoryCategory, MemoryBudget.Usage> entry : budget.snapshot().entrySet()) {
			MemoryBudget.Usage usage = entry.getValue();
			if (usage.usedBytes() > 0 || usage.peakBytes() > 0)
				lines.add("  " + entry.getKey().name().toLowerCase(Locale.ROOT) + ": " + megabytes(usage.usedBytes()) + " of "
					+ megabytes(usage.limitBytes()) + " MB, peak " + megabytes(usage.peakBytes()) + " MB, " + usage.allocations() + " objects");
		}
		OptionalLong free = engine.device().availableVideoMemoryBytes();
		OptionalLong total = caps.totalVideoMemoryBytes();
		if (free.isPresent() && total.isPresent())
			lines.add("card video memory: " + megabytes(free.getAsLong()) + " MB free of " + megabytes(total.getAsLong()));
		return lines;
	}

	/**
	 * What region-level culling did in the view's two passes, as one line: how many regions there are, how many each pass
	 * passed over and why, and how many sections were then tested one by one.
	 */
	public static String cullingLine(TerrainRenderer.CullingCounts counts) {
		return String.format(Locale.ROOT, "regions: %d holding %d solid sections; first pass %d outside the view, %d sections tested; "
			+ "second pass %d outside the view, %d hidden, %d sections tested", counts.regions(), counts.sections(), counts.firstOutside(),
			counts.firstTested(), counts.secondOutside(), counts.secondHidden(), counts.secondTested());
	}

	private static String megabytes(long bytes) {
		long mb = bytes >> 20;
		// small amounts would all read as 0
		return mb >= 10 || bytes == 0 ? Long.toString(mb) : String.format(Locale.ROOT, "%.1f", bytes / (double) (1 << 20));
	}
}
