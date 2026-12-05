package com.comedymonkey.aetheris.integration;

import java.util.List;

import com.comedymonkey.aetheris.core.EngineController;
import com.comedymonkey.aetheris.far.FarTileSource;
import com.comedymonkey.aetheris.gfx.vk.VulkanDevice;

/**
 * Where the game reaches the dev tools: the dev remote (DevRemote), the screenshots and reports (DevScreenshots), the
 * OpenGL error trace (gfx.gl46.Gl46Trace), the made-up far world (far.render.DevFarSource) and the trace spike
 * (trace.TraceSpike). The dev run has them all; the release jar leaves them out (gradle/dev-only.txt, review TD9),
 * so nothing that ships names them. It names this instead, whose dev side (DevTools, left out with them) is looked for
 * by name once; where it is not there, every hook here does nothing.
 */
interface DevHooks {
	/** The dev side's class, which the release jar does not have. */
	String DEV_TOOLS = "com.comedymonkey.aetheris.integration.DevTools";

	/** The hooks: the dev tools' in a dev run, these that do nothing in a release. */
	DevHooks HOOKS = find();

	/** As the client sets up: the dev tools' own event listeners (the stand-in mod button for the menus' pictures). */
	default void registerListeners() {}

	/** At the start of each frame, on the render thread. */
	default void frameStart() {}

	/** After each frame, on the render thread. */
	default void afterFrame(EngineController controller) {}

	/** Whether a dev tool that writes the frame's reports is on (FrameMarks); read once. */
	default boolean reportsWanted() {
		return false;
	}

	/** A made-up world for far terrain to be drawn from, when one is asked for; null when not. */
	default FarTileSource farSource() {
		return null;
	}

	/** What ray tracing terrain would cost on this machine, as lines for the start-up check, when asked for. */
	default List<String> traceSpike(VulkanDevice vulkan, int width, int height) {
		return List.of("trace spike: not in this build (it is a dev run's tool)");
	}

	/** While opacity micromaps are debugged: the smallest scene that uses them, as lines for the start-up check, when asked for. */
	default List<String> ommRepro(VulkanDevice vulkan) {
		return List.of("micromap repro: not in this build (it is a dev run's tool)");
	}

	private static DevHooks find() {
		try {
			return (DevHooks) Class.forName(DEV_TOOLS).getDeclaredConstructor().newInstance();
		} catch (ClassNotFoundException e) {
			// (a release jar)
			return new DevHooks() {};
		} catch (ReflectiveOperationException e) {
			throw new IllegalStateException("the dev tools are here and would not start", e);
		}
	}
}
