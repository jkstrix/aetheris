package com.comedymonkey.aetheris.integration;

import java.util.function.Supplier;

import com.comedymonkey.aetheris.terrain.SunTracer;

/**
 * Whether there is a ray tracer, from the setting, asked each frame: one is made when traced shadows are switched on,
 * and let go of when they are switched off. One that could not be made (no ray tracing on the card, no Vulkan, a
 * driver that refuses) is not tried again every frame: only once the setting has been switched off and on again.
 * <p>
 * Kept apart from AetherisClient, which asks it, so that it can be tested without the game.
 */
final class TracerSwitch {
	private static final org.slf4j.Logger LOGGER = org.slf4j.LoggerFactory.getLogger("Aetheris");

	private boolean failed;

	/**
	 * @param wanted  whether traced shadows are wanted this frame
	 * @param current the tracer the renderer has now, or null
	 * @param make    makes a tracer; may throw, saying why it cannot
	 * @return the tracer the renderer is to have: {@code current} while it is still wanted, a new one when one was wanted
	 *         and there was none, null when none is wanted or none could be made
	 */
	SunTracer next(boolean wanted, SunTracer current, Supplier<SunTracer> make) {
		if (!wanted) {
			failed = false;
			return null;
		}
		if (current != null || failed)
			return current;
		try {
			return make.get();
		} catch (RuntimeException | LinkageError e) {
			failed = true;
			LOGGER.warn("Traced shadows could not start; the shadow maps are used. {}", e.toString());
			return null;
		}
	}
}
