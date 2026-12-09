package com.comedymonkey.aetheris.terrain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;

import org.joml.Matrix4f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.memory.MemoryBudget;
import com.comedymonkey.aetheris.testing.FakeDevice;

/**
 * Lights from outside that only change colour (a Veil light that flickers or warms up): where the choosing would be made
 * again from the same place, the colours alone are put in, and what is chosen is exactly what choosing again gives.
 */
class ChosenLightsTest {
	private final FakeDevice device = new FakeDevice(new MemoryBudget(1L << 30));
	private final TerrainStreamer terrain = new TerrainStreamer(device, section -> TerrainStreamer.Source.Snapshot.EMPTY);

	@AfterEach
	void close() {
		terrain.close();
	}

	private static TerrainRenderer.View view(double x, double y, double z, float turn) {
		Matrix4f projection = new Matrix4f().setPerspective((float) Math.toRadians(70), 320f / 240f, 0.05f, 512).rotateY(turn);
		return new TerrainRenderer.View(projection, x, y, z, 320, 240, 1, 2, 3, 4, 0.5f, 0.6f, 0.7f, 1, 100, 200, false, false, 0.6f, 0.8f, 0, 1, 1, 1, 0,
			0.4f, 0.6f, 1, 0, 1, 0, 0.6f, 0.8f, 0, 0, 0, 0, Float.NaN, 0, 0.4f, 0);
	}

	/** So many lights in a row along x, each a different colour by {@code shade}; every third one casts no shadow. */
	private static double[] lights(int count, double shade) {
		double[] lights = new double[count * AddedLights.NUMBERS];
		for (int i = 0; i < count; i++)
			assertTrue(AddedLights.point(lights, i * AddedLights.NUMBERS, i * 0.5 - 20, 64, -10 - i % 5, 6 + i % 3, 0.5 + shade * (i % 7) / 10, 1 - shade / 3,
				0.25 + shade / 4, i % 3 != 0, false));
		return lights;
	}

	/** What a choosing left: how many, where, how far and what colour each, and which added lights are in use. */
	private static String chosen(ChosenLights lights, int added) {
		StringBuilder out = new StringBuilder().append(lights.lightCount).append('\n');
		out.append(Arrays.toString(Arrays.copyOf(lights.lightPlace, lights.lightCount * 3))).append('\n');
		out.append(Arrays.toString(Arrays.copyOf(lights.lightLook, lights.lightCount * 4))).append('\n');
		for (int i = 0; i < added; i++)
			out.append(lights.addedInUse(i) ? '1' : '0');
		return out.toString();
	}

	/** The same lights chosen by one made anew and given only {@code given}. */
	private String chosenAfresh(double[] given, TerrainRenderer.View view, boolean tracer) {
		ChosenLights fresh = new ChosenLights(device, terrain);
		try {
			fresh.setAddedLights(given);
			fresh.choose(view, RendererSettings.DEFAULTS, tracer);
			return chosen(fresh, given.length / AddedLights.NUMBERS);
		} finally {
			fresh.close();
		}
	}

	private void check(int count, boolean tracer) {
		ChosenLights lights = new ChosenLights(device, terrain);
		try {
			TerrainRenderer.View still = view(0.25, 64, 0.5, 0.3f);
			lights.setAddedLights(lights(count, 0));
			lights.choose(still, RendererSettings.DEFAULTS, tracer);
			assertEquals(0, lights.recoloured);
			// flickering, the camera still: only the colours are put in, and they are what choosing again gives
			for (int frame = 1; frame <= 3; frame++) {
				double[] flicker = lights(count, frame / 3.0);
				lights.setAddedLights(flicker);
				lights.choose(still, RendererSettings.DEFAULTS, tracer);
				assertEquals(frame, lights.recoloured, "colours only, frame " + frame);
				assertEquals(chosenAfresh(flicker, still, tracer), chosen(lights, count), "frame " + frame);
			}
			// the camera moved a little: chosen again from where it is now, as before
			TerrainRenderer.View moved = view(0.75, 64, 0.5, 0.3f);
			double[] flicker = lights(count, 0.5);
			lights.setAddedLights(flicker);
			lights.choose(moved, RendererSettings.DEFAULTS, tracer);
			assertEquals(3, lights.recoloured, "moved: chosen again");
			assertEquals(chosenAfresh(flicker, moved, tracer), chosen(lights, count));
			// turned, where the lights were chosen by the view: chosen again
			TerrainRenderer.View turned = view(0.75, 64, 0.5, 0.31f);
			flicker = lights(count, 0.75);
			lights.setAddedLights(flicker);
			lights.choose(turned, RendererSettings.DEFAULTS, tracer);
			boolean byView = tracer && count > 63;
			assertEquals(byView ? 3 : 4, lights.recoloured, "turned");
			assertEquals(chosenAfresh(flicker, turned, tracer), chosen(lights, count));
			// a light moved: chosen again
			double[] shifted = lights(count, 0.75);
			shifted[0] += 1;
			lights.setAddedLights(shifted);
			int before = lights.recoloured;
			lights.choose(turned, RendererSettings.DEFAULTS, tracer);
			assertEquals(before, lights.recoloured, "a light moved: chosen again");
			assertEquals(chosenAfresh(shifted, turned, tracer), chosen(lights, count));
		} finally {
			lights.close();
		}
	}

	@Test
	void aFewLightsThatFlickerHaveOnlyTheirColoursPutIn() {
		check(12, false);
		check(12, true);
	}

	@Test
	void moreLightsThanPlacesChosenByTheViewHaveOnlyTheirColoursPutIn() {
		check(90, true);
		check(90, false);
	}

	@Test
	void theSameListWrittenOverInPlaceIsChosenAgain() {
		ChosenLights lights = new ChosenLights(device, terrain);
		try {
			TerrainRenderer.View still = view(0.25, 64, 0.5, 0);
			double[] given = lights(8, 0);
			lights.setAddedLights(given);
			lights.choose(still, RendererSettings.DEFAULTS, false);
			given[0] -= 3;
			lights.setAddedLights(given);
			lights.choose(still, RendererSettings.DEFAULTS, false);
			assertEquals(0, lights.recoloured);
			assertEquals(chosenAfresh(given.clone(), still, false), chosen(lights, 8));
		} finally {
			lights.close();
		}
	}
}
