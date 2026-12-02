package com.comedymonkey.aetheris.terrain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;

import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.gfx.api.GfxDevice;
import com.comedymonkey.aetheris.gfx.api.GpuBuffer;
import com.comedymonkey.aetheris.memory.MemoryBudget;
import com.comedymonkey.aetheris.mesh.QuadWriter;
import com.comedymonkey.aetheris.mesh.SectionMesh;
import com.comedymonkey.aetheris.scene.SectionKey;
import com.comedymonkey.aetheris.shader.GlslPreprocessor;
import com.comedymonkey.aetheris.testing.FakeDevice;

/**
 * Which light sources the terrain renderer gives its lighting pass: the nearest to the camera, up to a limit, from the
 * terrain's own and from those handed in from outside.
 * <p>
 * How many were chosen is asked of the renderer. Which ones is read from the block of numbers it sends the shaders each
 * frame, at the places lib/terrain_frame.glsl declares: uLightInfo (x is the count), uLightPlace and uLightColor.
 */
class LightChoosingTest {
	/** The lighting pass takes 64 lights, and one of those places is kept for a light the player carries. */
	private static final int LIMIT = 63;
	private static final int LIGHT_INFO = 544, LIGHT_PLACE = 560, LIGHT_COLOUR = 1584;
	private static final double CAMERA_X = 100.5, CAMERA_Y = 64, CAMERA_Z = -200.5;

	/** A light as the shaders were given it: where it is from the camera, how far it reaches, and its colour. */
	private record Sent(float x, float y, float z, float reach, float red, float green, float blue, float kind) {
		double distance() {
			return Math.sqrt(x * x + y * y + z * z);
		}
	}

	/** A renderer over a fake device, with the frame's numbers kept each time they are sent to the shaders. */
	private static final class Rig implements AutoCloseable {
		final Map<Long, SectionMesh> meshes = new HashMap<>();
		final FakeDevice fake = new FakeDevice(new MemoryBudget(1L << 31));
		final TerrainStreamer streamer;
		final TerrainRenderer renderer;
		ByteBuffer uniforms;

		Rig() {
			// the fake device, with a look at each write to the frame's uniform buffer on the way through
			GfxDevice device = (GfxDevice) Proxy.newProxyInstance(GfxDevice.class.getClassLoader(), new Class<?>[] {GfxDevice.class},
				(proxy, method, arguments) -> {
					if (method.getName().equals("writeBuffer") && "terrain/frame uniforms".equals(((GpuBuffer) arguments[0]).label())) {
						ByteBuffer data = (ByteBuffer) arguments[2];
						uniforms = ByteBuffer.allocateDirect(data.remaining()).order(ByteOrder.nativeOrder());
						uniforms.put(0, data, data.position(), data.remaining());
					}
					try {
						return method.invoke(fake, arguments);
					} catch (InvocationTargetException e) {
						throw e.getCause();
					}
				});
			TerrainStreamer.Source source = section -> {
				SectionMesh mesh = meshes.get(section);
				return mesh == null ? TerrainStreamer.Source.Snapshot.EMPTY
					: new TerrainStreamer.Source.Snapshot(TerrainStreamer.Source.State.READY, () -> mesh);
			};
			GlslPreprocessor.SourceLoader shaders = path -> Optional.of("#version 460 core\nvoid main() {}\n");
			streamer = new TerrainStreamer(device, source);
			renderer = new TerrainRenderer(device, streamer, shaders);
		}

		/** Gives a section a mesh of one solid quad and these lights, and waits for it to be on the GPU. */
		void section(long section, float... lights) throws InterruptedException {
			QuadWriter writer = new QuadWriter(4);
			for (float[] corner : new float[][] {{0, 0}, {0, 1}, {1, 1}, {1, 0}})
				writer.vertex(corner[0], 1, corner[1], 0, corner[0], corner[1], 255, 255, 255, 255, 240, 240, 1, 0, 0, 1, 0);
			meshes.put(section, new SectionMesh(writer.take(), null, 0, lights.length == 0 ? null : lights));
			streamer.markDirty(section);
			for (int i = 0; i < 2000; i++) {
				streamer.frame();
				TerrainStreamer.Stats stats = streamer.stats();
				if (stats.building() == 0 && stats.waiting() == 0 && i > 2)
					return;
				Thread.sleep(1);
			}
			throw new AssertionError("the streamer never went idle: " + streamer.stats());
		}

		/** Draws one frame's solid pass with the camera at a place. */
		void draw(double x, double y, double z) {
			renderer.beginFrame();
			renderer.draw(TerrainRenderer.Pass.OPAQUE, view(x, y, z));
		}

		void draw() {
			draw(CAMERA_X, CAMERA_Y, CAMERA_Z);
		}

		/** The lights the shaders were given by the last draw. */
		List<Sent> sent() {
			assertNotNull(uniforms, "the renderer sent the frame's numbers to the shaders");
			int count = Math.round(uniforms.getFloat(LIGHT_INFO));
			List<Sent> lights = new ArrayList<>();
			for (int i = 0; i < count; i++) {
				int place = LIGHT_PLACE + i * 16, colour = LIGHT_COLOUR + i * 16;
				lights.add(new Sent(uniforms.getFloat(place), uniforms.getFloat(place + 4), uniforms.getFloat(place + 8), uniforms.getFloat(place + 12),
					uniforms.getFloat(colour), uniforms.getFloat(colour + 4), uniforms.getFloat(colour + 8), uniforms.getFloat(colour + 12)));
			}
			return lights;
		}

		@Override
		public void close() {
			renderer.close();
			streamer.close();
		}
	}

	/** A frame at night under a roof: no sun or moon, so nothing here turns on the sun's shadow maps. */
	private static TerrainRenderer.View view(double x, double y, double z) {
		Matrix4f viewProjection = new Matrix4f().setPerspective((float) Math.toRadians(70), 320f / 240f, 0.05f, 512);
		return new TerrainRenderer.View(viewProjection, x, y, z, 320, 240, 1, 2, 3, 4, 0.5f, 0.6f, 0.7f, 1, 100, 200, false, false, 0, 1, 0, 0, 0, 0, 0, 0.4f,
			0.6f, 1, 0, 1, 0, 0, 1, 0, 0, 0, 0, Float.NaN, 0, 0.4f, 0);
	}

	/** Lights from outside the engine in a row east of the camera, each this far from it. */
	private static double[] row(double[] distances, float reach) {
		double[] lights = new double[distances.length * 7];
		for (int i = 0; i < distances.length; i++) {
			lights[i * 7] = CAMERA_X + distances[i];
			lights[i * 7 + 1] = CAMERA_Y;
			lights[i * 7 + 2] = CAMERA_Z;
			lights[i * 7 + 3] = reach;
			lights[i * 7 + 4] = 1;
			lights[i * 7 + 5] = 0.5;
			lights[i * 7 + 6] = 0.25;
		}
		return lights;
	}

	@Test
	void withNoLightsAnywhereNoneAreInUse() {
		try (Rig rig = new Rig()) {
			rig.draw();
			assertEquals(0, rig.renderer.lightsInUse());
			assertEquals(List.of(), rig.sent());
		}
	}

	@Test
	void aLightFromOutsideIsSentToTheShadersRelativeToTheCamera() {
		try (Rig rig = new Rig()) {
			rig.renderer.setExtraLights(new double[] {CAMERA_X + 3, CAMERA_Y - 2, CAMERA_Z + 6, 12, 1, 0.5, 0.25});
			rig.draw();
			assertEquals(1, rig.renderer.lightsInUse());
			List<Sent> sent = rig.sent();
			assertEquals(1, sent.size());
			assertEquals(new Sent(3, -2, 6, 12, 1, 0.5f, 0.25f, 0), sent.get(0));
		}
	}

	@Test
	void withMoreLightsThanTheLimitTheNearestAreKept() {
		// a hundred lights, all in range, handed over in no particular order
		List<Double> distances = new ArrayList<>();
		for (int i = 1; i <= 100; i++)
			distances.add(i * 0.375);
		List<Double> shuffled = new ArrayList<>(distances);
		Collections.shuffle(shuffled, new Random(5));
		try (Rig rig = new Rig()) {
			rig.renderer.setExtraLights(row(shuffled.stream().mapToDouble(Double::doubleValue).toArray(), 6));
			rig.draw();
			assertEquals(LIMIT, rig.renderer.lightsInUse());
			List<Sent> sent = rig.sent();
			assertEquals(LIMIT, sent.size());
			List<Double> kept = new ArrayList<>();
			for (Sent light : sent)
				kept.add((double) light.x());
			Collections.sort(kept);
			assertEquals(distances.subList(0, LIMIT), kept, "the " + LIMIT + " nearest, each once");
		}
	}

	/** The place kept back from the limit is the carried light's: with one, the shaders get one more than were chosen. */
	@Test
	void aCarriedLightTakesThePlaceKeptForIt() {
		double[] distances = new double[100];
		for (int i = 0; i < distances.length; i++)
			distances[i] = 1 + i * 0.25;
		try (Rig rig = new Rig()) {
			rig.renderer.setExtraLights(row(distances, 6));
			TestSettings.set(rig.renderer, "heldReach", 14, "heldRed", 1, "heldGreen", 0.75f, "heldBlue", 0.5f);
			rig.draw();
			assertEquals(LIMIT, rig.renderer.lightsInUse());
			List<Sent> sent = rig.sent();
			assertEquals(LIMIT + 1, sent.size(), "as many as the shaders have room for, and no more");
			Sent held = sent.get(LIMIT);
			assertEquals(14, held.reach());
			assertEquals(1, held.kind(), "marked as a light the game's light levels know nothing of");
			assertTrue(held.distance() < 1, "at the camera: " + held);
		}
	}

	@Test
	void lightsBeyondTheRangeAreDropped() {
		try (Rig rig = new Rig()) {
			// 10 blocks off; 55 blocks off but reaching back to 40; 70 blocks off, reaching back only to 55; and far away
			rig.renderer.setExtraLights(row(new double[] {10, 55, 70, 300}, 15));
			rig.draw();
			assertEquals(2, rig.renderer.lightsInUse());
			List<Sent> sent = rig.sent();
			assertEquals(2, sent.size());
			assertEquals(10, sent.get(0).x(), 1e-4);
			assertEquals(55, sent.get(1).x(), 1e-4);
		}
	}

	@Test
	void theChoiceIsMadeAgainWhenTheCameraHasMoved() {
		try (Rig rig = new Rig()) {
			rig.renderer.setExtraLights(row(new double[] {10, 300}, 15));
			rig.draw();
			assertEquals(1, rig.renderer.lightsInUse());
			assertEquals(10, rig.sent().get(0).x(), 1e-4);
			// walk east to the far light: the near one is now out of range
			rig.draw(CAMERA_X + 295, CAMERA_Y, CAMERA_Z);
			assertEquals(1, rig.renderer.lightsInUse());
			assertEquals(5, rig.sent().get(0).x(), 1e-4);
		}
	}

	@Test
	void turningLightSourcesOffGivesNoneAndOnAgainBringsThemBack() {
		try (Rig rig = new Rig()) {
			rig.renderer.setExtraLights(row(new double[] {4, 8, 12}, 10));
			TestSettings.set(rig.renderer, "heldReach", 14, "heldRed", 1, "heldGreen", 1, "heldBlue", 1);
			rig.draw();
			assertEquals(3, rig.renderer.lightsInUse());

			TestSettings.set(rig.renderer, "lightSources", false);
			rig.draw();
			assertEquals(0, rig.renderer.lightsInUse());
			assertEquals(List.of(), rig.sent(), "not even the carried light");

			TestSettings.set(rig.renderer, "lightSources", true);
			rig.draw();
			assertEquals(3, rig.renderer.lightsInUse());
			assertEquals(4, rig.sent().size());
		}
	}

	/** Lights with a place are part of the engine's lighting: with the game's own shading there are none. */
	@Test
	void withTheEnginesLightingOffThereAreNone() {
		try (Rig rig = new Rig()) {
			rig.renderer.setExtraLights(row(new double[] {4, 8}, 10));
			rig.draw();
			assertEquals(2, rig.renderer.lightsInUse());
			TestSettings.set(rig.renderer, "engineLighting", false);
			rig.draw();
			assertEquals(0, rig.renderer.lightsInUse());
			assertEquals(List.of(), rig.sent());
		}
	}

	@Test
	void takingTheOutsideLightsAwayLeavesNone() {
		try (Rig rig = new Rig()) {
			rig.renderer.setExtraLights(row(new double[] {4, 8}, 10));
			rig.draw();
			assertEquals(2, rig.renderer.lightsInUse());
			rig.renderer.setExtraLights(null);
			rig.draw();
			assertEquals(0, rig.renderer.lightsInUse());
			rig.renderer.setExtraLights(row(new double[] {6}, 10));
			rig.draw();
			assertEquals(1, rig.renderer.lightsInUse());
			rig.renderer.setExtraLights(new double[0]);
			rig.draw();
			assertEquals(0, rig.renderer.lightsInUse());
		}
	}

	/** The terrain's lights and those from outside are chosen among together, and the terrain's follow its sections. */
	@Test
	void theTerrainsLightsAreChosenWithThoseFromOutsideAndFollowTheirSections() throws InterruptedException {
		try (Rig rig = new Rig()) {
			// the section the camera is in: its corner is at (96, 64, -208)
			long here = SectionKey.pack(6, 4, -13), far = SectionKey.pack(40, 4, -13);
			rig.section(here, 8.5f, 2.5f, 4.5f, 14, 1, 0.9f, 0.8f, 1.5f, 1.5f, 1.5f, 7, 0.2f, 0.4f, 0.6f);
			rig.section(far, 8, 8, 8, 15, 1, 1, 1);
			rig.renderer.setExtraLights(new double[] {CAMERA_X + 1, CAMERA_Y, CAMERA_Z, 10, 0, 1, 0});
			rig.draw();
			assertEquals(3, rig.renderer.lightsInUse(), "two in the camera's section and one from outside; the far section's is out of range");
			List<Sent> sent = rig.sent();
			assertEquals(3, sent.size());
			// nearest first; the last number is not compared, since it says whether the light has shadow pictures yet
			assertEquals(1, sent.get(0).x(), 1e-4);
			assertEquals(10, sent.get(0).reach());
			assertEquals(1, sent.get(0).green());
			// (104.5, 66.5, -203.5) in the world
			assertEquals(4, sent.get(1).x(), 1e-4);
			assertEquals(2.5, sent.get(1).y(), 1e-4);
			assertEquals(-3, sent.get(1).z(), 1e-4);
			assertEquals(14, sent.get(1).reach());
			assertEquals(0.9f, sent.get(1).green());
			// (97.5, 65.5, -206.5) in the world
			assertEquals(-3, sent.get(2).x(), 1e-4);
			assertEquals(1.5, sent.get(2).y(), 1e-4);
			assertEquals(-6, sent.get(2).z(), 1e-4);
			assertEquals(7, sent.get(2).reach());
			assertEquals(0.6f, sent.get(2).blue());

			// the section is meshed again with one light fewer; the camera has not moved
			rig.section(here, 8.5f, 2.5f, 4.5f, 14, 1, 0.9f, 0.8f);
			rig.draw();
			assertEquals(2, rig.renderer.lightsInUse());

			rig.streamer.remove(here);
			rig.draw();
			assertEquals(1, rig.renderer.lightsInUse(), "only the light from outside is left");
			assertEquals(1, rig.sent().get(0).x(), 1e-4);
		}
	}

	@Test
	void theTerrainsLightsAloneAreHeldToTheLimit() throws InterruptedException {
		try (Rig rig = new Rig()) {
			// eighty lights up a column of the camera's section, the camera level with the lowest
			float[] lights = new float[80 * SectionMesh.LIGHT_FLOATS];
			for (int i = 0; i < 80; i++) {
				lights[i * 7] = 4.5f;
				lights[i * 7 + 1] = i * 0.1875f;
				lights[i * 7 + 2] = 7.5f;
				lights[i * 7 + 3] = 15;
				lights[i * 7 + 4] = lights[i * 7 + 5] = lights[i * 7 + 6] = 1;
			}
			rig.section(SectionKey.pack(6, 4, -13), lights);
			rig.draw();
			assertEquals(LIMIT, rig.renderer.lightsInUse());
			List<Sent> sent = rig.sent();
			assertEquals(LIMIT, sent.size());
			for (Sent light : sent)
				assertTrue(light.y() < LIMIT * 0.1875f - 0.01f, "one of the " + LIMIT + " lowest, which are the nearest: " + light);
		}
	}

	/** Lights from outside that the game's light levels know nothing of (AddedLights) are chosen with the rest, and the renderer says which were. */
	@Test
	void theRendererSaysWhichAddedLightsWereChosen() {
		try (Rig rig = new Rig()) {
			double[] added = new double[3 * AddedLights.NUMBERS];
			AddedLights.point(added, 0, CAMERA_X + 4, CAMERA_Y, CAMERA_Z, 9.25, 0.5, 0.1, 0.05, true, false);
			// far out of range
			AddedLights.point(added, AddedLights.NUMBERS, CAMERA_X + 300, CAMERA_Y, CAMERA_Z, 9.25, 0.5, 0.5, 0.5, true, false);
			AddedLights.spot(added, 2 * AddedLights.NUMBERS, CAMERA_X, CAMERA_Y + 2, CAMERA_Z, 15, 0.2, 0.3, 0.4, false, true, 0, -1, 0, 1);
			rig.renderer.setAddedLights(added);
			rig.renderer.setExtraLights(new double[] {CAMERA_X + 1, CAMERA_Y, CAMERA_Z, 10, 1, 1, 1});
			rig.draw();
			assertEquals(3, rig.renderer.lightsInUse(), "the other light from outside, and two of the added lights");
			assertTrue(rig.renderer.addedLightInUse(0));
			assertFalse(rig.renderer.addedLightInUse(1), "out of range");
			assertTrue(rig.renderer.addedLightInUse(2));
			assertFalse(rig.renderer.addedLightInUse(3), "there is no fourth");
			assertFalse(rig.renderer.addedLightInUse(-1));

			// the numbers reach the shaders as they were written, relative to the camera: marks, way and colour intact
			List<Sent> sent = rig.sent();
			Sent spot = sent.get(1), lamp = sent.get(2);
			assertEquals(2, spot.y(), 1e-4);
			assertEquals(15, spot.reach());
			assertEquals((float) added[2 * AddedLights.NUMBERS + 4], spot.red());
			assertEquals((float) added[2 * AddedLights.NUMBERS + 5], spot.green());
			assertEquals((float) added[2 * AddedLights.NUMBERS + 6], spot.blue());
			assertEquals(4, lamp.x(), 1e-4);
			assertEquals((float) added[6], lamp.blue());
			assertTrue(AddedLights.isAdded(lamp.blue()));
			assertFalse(AddedLights.isAdded(sent.get(0).blue()), "the other light from outside is of a block's kind");

			// light sources off: none was chosen
			TestSettings.set(rig.renderer, "lightSources", false);
			rig.draw();
			assertFalse(rig.renderer.addedLightInUse(0));
			assertFalse(rig.renderer.addedLightInUse(2));
			TestSettings.set(rig.renderer, "lightSources", true);
			rig.draw();
			assertTrue(rig.renderer.addedLightInUse(0));

			// a new list: nothing is said of it until it has been chosen among
			rig.renderer.setAddedLights(new double[0]);
			assertFalse(rig.renderer.addedLightInUse(0));
			rig.draw();
			assertEquals(1, rig.renderer.lightsInUse());
		}
	}

	/** The added lights crowd out and are crowded out by the others alike: the nearest are kept, whichever kind. */
	@Test
	void addedLightsAreHeldToTheLimitWithTheRest() {
		try (Rig rig = new Rig()) {
			double[] added = new double[50 * AddedLights.NUMBERS];
			for (int i = 0; i < 50; i++)
				AddedLights.point(added, i * AddedLights.NUMBERS, CAMERA_X + 1 + i * 0.5, CAMERA_Y, CAMERA_Z, 6, 0.5, 0.5, 0.5, true, false);
			double[] distances = new double[50];
			for (int i = 0; i < 50; i++)
				distances[i] = 1.25 + i * 0.5;
			rig.renderer.setAddedLights(added);
			rig.renderer.setExtraLights(row(distances, 6));
			rig.draw();
			assertEquals(LIMIT, rig.renderer.lightsInUse());
			int chosen = 0;
			for (int i = 0; i < 50; i++)
				if (rig.renderer.addedLightInUse(i))
					chosen++;
			assertEquals(32, chosen, "the 63 nearest of the two interleaved rows: 32 added and 31 others");
			assertTrue(rig.renderer.addedLightInUse(31));
			assertFalse(rig.renderer.addedLightInUse(32));
		}
	}
}
