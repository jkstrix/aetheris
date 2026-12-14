package com.comedymonkey.aetheris.integration;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import net.neoforged.fml.InterModComms;
import net.neoforged.fml.event.lifecycle.InterModProcessEvent;

/**
 * Lights other mods say a creature carries or wears: a lamp on a backpack, a glowing helmet the engine cannot see glow
 * by its textures. As a torch's is: the player's own is part of the light carried (AetherisClient.heldLight), another's
 * is one of {@link CreatureLights}', under the same settings. It is drawing only: the game's light levels are not
 * touched, so a mod that asks for light here changes where nothing spawns.
 * <p>
 * HOW A MOD ASKS. While mods are being set up, it sends Aetheris a message ({@link InterModComms}), so it needs nothing
 * of Aetheris to build against and runs the same without it:
 * <pre>
 * InterModComms.sendTo("aetheris", "carried_light", () -&gt; (java.util.function.Function&lt;Entity, float[]&gt;) MyLights::of);
 * </pre>
 * The function is given a creature near the camera, the player included, on the render thread, about once a frame, and
 * answers null for no light, or four numbers: how far the light reaches, as a block's light level (1 to 15), and its
 * red, green and blue, relative to plain torchlight as the engine's lamps' are (1, 1, 1 is a torch's own light; a sea
 * lantern's cool light is 0.8, 0.95, 1.15; a dyed lamp's is its dye's hue made strong, the brightest part 1.15). It
 * must be quick, and must not change anything.
 * <p>
 * An answer that is not four numbers, or has a number that is not one, is taken as no light; a function that throws is
 * dropped for the session, with one line in the log naming the mod that sent it. Of several mods' answers for one
 * creature, the one that reaches farthest is taken. Render thread only, apart from {@link #take}.
 */
public final class OtherModLights {
	private static final Logger LOGGER = LoggerFactory.getLogger("Aetheris");
	/** The message's name, as other mods send it. */
	public static final String CARRIED_LIGHT = "carried_light";
	/** The most a colour's part may be: as bright as the engine's brightest lamp colours, and no more. */
	static final float MOST_COLOUR = 2;

	/** A function another mod sent, and the mod. */
	record Source(String mod, Function<Object, Object> lights) {}

	private static final List<Source> SOURCES = new CopyOnWriteArrayList<>();

	private OtherModLights() {}

	/** As mods are set up: the functions other mods sent. */
	static void take(InterModProcessEvent event) {
		event.getIMCStream(CARRIED_LIGHT::equals).forEach(message -> arrived(message.senderModId(), message.messageSupplier()));
	}

	/** One mod's message: its function is added; a message that fails or isn't a function is left out, never thrown on. */
	static void arrived(String mod, java.util.function.Supplier<?> message) {
		Object sent;
		try {
			sent = message.get();
		} catch (OutOfMemoryError e) {
			throw e;
		} catch (Throwable e) {
			// a sender that fails (a missing optional class, say) is left out, never takes the game down with it
			LOGGER.warn("{}'s carried light failed to arrive; it is left out", mod, e);
			return;
		}
		if (sent instanceof Function<?, ?> function) {
			@SuppressWarnings("unchecked")
			Function<Object, Object> lights = (Function<Object, Object>) function;
			add(mod, lights);
		} else
			LOGGER.warn("{} sent a carried light that is not a function ({}); it is left out", mod, sent);
	}

	/** Adds one mod's function (tests add their own). */
	static void add(String mod, Function<Object, Object> lights) {
		SOURCES.add(new Source(mod, lights));
		LOGGER.info("{} gives carried lights", mod);
	}

	/** Every function, for tests. */
	static void clear() {
		SOURCES.clear();
	}

	/** Whether any mod gives lights at all (nothing is asked when none does). */
	static boolean any() {
		return !SOURCES.isEmpty();
	}

	/**
	 * The light other mods say a creature carries: how far it reaches (a light level) and its colour relative to plain
	 * torchlight, red, green and blue; or null for none. The one that reaches farthest of all the mods' answers.
	 */
	static float[] of(Object creature) {
		if (SOURCES.isEmpty())
			return null;
		float[] best = null;
		List<Source> failed = null;
		for (Source source : SOURCES) {
			Object answer;
			try {
				answer = source.lights().apply(creature);
			} catch (OutOfMemoryError e) {
				throw e;
			} catch (Throwable e) {
				if (failed == null)
					failed = new ArrayList<>(1);
				failed.add(source);
				LOGGER.warn("{}'s carried lights failed and are left out for the session", source.mod(), e);
				continue;
			}
			float[] light = valid(answer);
			if (light != null && (best == null || light[0] > best[0]))
				best = light;
		}
		if (failed != null)
			SOURCES.removeAll(failed);
		return best;
	}

	/** An answer as a light, held to what the engine's lights may be; null for none, or one that is not a light. */
	static float[] valid(Object answer) {
		if (!(answer instanceof float[] numbers) || numbers.length != 4)
			return null;
		for (float number : numbers)
			if (!Float.isFinite(number))
				return null;
		float level = Math.min(numbers[0], 15);
		if (!(level > 0))
			return null;
		float red = clamp(numbers[1]), green = clamp(numbers[2]), blue = clamp(numbers[3]);
		if (!(red + green + blue > 0))
			return null;
		return new float[] {level, red, green, blue};
	}

	private static float clamp(float part) {
		return Math.max(0, Math.min(part, MOST_COLOUR));
	}
}
