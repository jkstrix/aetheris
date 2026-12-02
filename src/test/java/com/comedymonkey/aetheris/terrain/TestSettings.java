package com.comedymonkey.aetheris.terrain;

import java.lang.reflect.Constructor;
import java.lang.reflect.RecordComponent;
import java.util.Arrays;

/**
 * For the tests: a renderer's settings with some of their values changed, the values named as the record names them,
 * and given to the renderer whole as the game gives them (TerrainRenderer.apply).
 */
public final class TestSettings {
	private TestSettings() {}

	/** {@code from} with each named value changed: pairs of a name of RendererSettings's and its new value. */
	public static RendererSettings with(RendererSettings from, Object... namesAndValues) {
		RecordComponent[] parts = RendererSettings.class.getRecordComponents();
		Object[] values = new Object[parts.length];
		try {
			for (int i = 0; i < parts.length; i++)
				values[i] = parts[i].getAccessor().invoke(from);
			for (int at = 0; at < namesAndValues.length; at += 2) {
				String name = (String) namesAndValues[at];
				int i = 0;
				while (i < parts.length && !parts[i].getName().equals(name))
					i++;
				if (i == parts.length)
					throw new IllegalArgumentException("RendererSettings has no " + name);
				values[i] = as(parts[i].getType(), namesAndValues[at + 1]);
			}
			Constructor<RendererSettings> make = RendererSettings.class.getDeclaredConstructor(Arrays.stream(parts).map(RecordComponent::getType).toArray(Class[]::new));
			return make.newInstance(values);
		} catch (ReflectiveOperationException e) {
			throw new AssertionError(e);
		}
	}

	/** Gives the renderer its settings with each named value changed, as {@link #with} makes them. */
	public static void set(TerrainRenderer renderer, Object... namesAndValues) {
		renderer.apply(with(renderer.settings(), namesAndValues));
	}

	private static Object as(Class<?> type, Object value) {
		if (value instanceof Number number) {
			if (type == int.class)
				return number.intValue();
			if (type == float.class)
				return number.floatValue();
			if (type == double.class)
				return number.doubleValue();
		}
		return value;
	}
}
