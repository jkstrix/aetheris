package com.comedymonkey.aetheris.integration;

import java.util.HashSet;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The renderers that threw when a capture for the ray tracer put something through them (EntityCapture,
 * BlockEntityCapture; review INT-3). Each is left out of that capture from then on, for the session, and named once in
 * the log; everything else is still captured. It used to be all or nothing: one mod's renderer that casts the buffer
 * source to the game's own kind, or reads state that only the game's own pass sets up, took traced shadows and
 * reflections away from every creature (or every block entity) for the session.
 * <p>
 * A renderer is known by its class: one renderer object draws every thing of its kinds, and a fault in it is a fault for
 * all of them. What it draws keeps what the game gives it without rays (a creature its round shadow). Render thread only.
 */
final class LeftOutRenderers {
	private static final Logger LOGGER = LoggerFactory.getLogger("Aetheris");

	/** What the capture gives, in the log's words: "entity", "block entity". */
	private final String what;
	private final Set<Class<?>> classes = new HashSet<>();

	LeftOutRenderers(String what) {
		this.what = what;
	}

	/** Whether none is left out: the test the captures make each frame before asking for a renderer at all. */
	boolean none() {
		return classes.isEmpty();
	}

	/** Whether this renderer is left out; false for none (a thing the game draws without one). */
	boolean leftOut(Object renderer) {
		return renderer != null && !classes.isEmpty() && classes.contains(renderer.getClass());
	}

	/**
	 * A renderer threw while putting {@code thing} through it: it is left out from now on, and said so once.
	 *
	 * @param renderer the renderer, or null where it could not be found (then nothing more is left out than this time)
	 * @param kind     what was being drawn, for the log (its entity type, say)
	 * @return whether it was newly left out
	 */
	boolean failed(Object renderer, Object kind, Throwable thrown) {
		if (renderer == null || !classes.add(renderer.getClass()))
			return false;
		LOGGER.warn("The renderer {} threw while a {} of {} was given to the ray tracer; what it draws is left out of the traced shadows and reflections this session "
			+ "(it keeps what the game gives it without rays), and every other {} is still given", renderer.getClass().getName(), what, kind, what, thrown);
		return true;
	}

	/** How many renderers are left out. */
	int count() {
		return classes.size();
	}
}
