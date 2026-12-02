package com.comedymonkey.aetheris.gfx.gl46;

import java.util.HashMap;
import java.util.Map;

import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL43;
import org.lwjgl.opengl.GLDebugMessageCallback;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * A dev tool ({@code -Daetheris.devGlTrace=true}, {@code -PdevGlTrace}): says which code raised an OpenGL error. The
 * game's own debug output names the error but not the caller, because the driver reports it on a thread of its own.
 * This asks the driver to report on the thread that made the call, at the call, and takes the game's place as the
 * listener for as long as the game runs: each different error is logged with the Java stack that raised it, the first
 * three times it comes. It slows OpenGL down, which is why it is a switch and nothing a player
 * meets. Like the other dev tools it is left out of the release jar (gradle/dev-only.txt), and the frame reaches it
 * through integration.DevHooks.
 */
public final class Gl46Trace {
	private static final String MODE = System.getProperty("aetheris.devGlTrace", "");
	public static final boolean ENABLED = !MODE.isEmpty() && !"false".equals(MODE);
	/** "async" leaves the driver reporting when it likes: no stack worth reading, but OpenGL runs at its usual pace. */
	private static final boolean AT_THE_CALL = !"async".equals(MODE);
	private static final Logger LOGGER = LoggerFactory.getLogger("Aetheris");
	private static final int TRACES_OF_EACH = 3;
	private static final Map<String, Integer> SEEN = new HashMap<>();
	/** Kept from the collector for as long as the driver may call it. */
	private static GLDebugMessageCallback callback;

	private Gl46Trace() {}

	/** At the start of each frame, on the render thread: sets the listener up the first time. */
	public static void frameStart() {
		if (!ENABLED || callback != null)
			return;
		if (!GL.getCapabilities().OpenGL43) {
			LOGGER.warn("OpenGL trace: this OpenGL has no debug output to listen to");
			callback = GLDebugMessageCallback.create((source, type, id, severity, length, message, user) -> {});
			return;
		}
		callback = GLDebugMessageCallback.create((source, type, id, severity, length, message, user) -> {
			if (type != GL43.GL_DEBUG_TYPE_ERROR)
				return;
			String said = GLDebugMessageCallback.getMessage(length, message);
			int times = SEEN.merge(said, 1, Integer::sum);
			if (times <= TRACES_OF_EACH)
				LOGGER.warn("OpenGL trace: \"{}\" (time {}), raised from:", said, times, new Throwable("the call that raised it"));
		});
		GL11.glEnable(GL43.GL_DEBUG_OUTPUT);
		if (AT_THE_CALL)
			GL11.glEnable(GL43.GL_DEBUG_OUTPUT_SYNCHRONOUS);
		else
			GL11.glDisable(GL43.GL_DEBUG_OUTPUT_SYNCHRONOUS);
		GL43.glDebugMessageCallback(callback, 0L);
		LOGGER.info("OpenGL trace: listening for OpenGL errors in place of the game, each logged with the code that raised it");
	}
}
