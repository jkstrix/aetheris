package com.comedymonkey.aetheris.terrain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.gfx.api.GfxDevice;
import com.comedymonkey.aetheris.gfx.api.GpuBuffer;
import com.comedymonkey.aetheris.gfx.api.GpuTexture;
import com.comedymonkey.aetheris.memory.MemoryBudget;
import com.comedymonkey.aetheris.shader.GlslPreprocessor;
import com.comedymonkey.aetheris.testing.FakeDevice;

/**
 * The far lamps (open item RT29, docs/phases/16-far-lamps.md; FarLamps), on the fake device and in Java beside the
 * shaders' text: the grid is built once and not again while nothing changes; down the owner's street of 150 lamps every
 * light within the distance is near or far, never both and never neither, at every step of a walk; a light changing kind
 * is already lit as a far lamp on the near side; the hand-over's two shares make one; at 48 blocks the frame's numbers are
 * exactly what they were before there were far lamps; Veil's lights are taken once; the far rule is the near rule's
 * arithmetic; and the grid lists, as the shader reads it, every lamp that reaches a place.
 */
class FarLampsTest {
	private static final Path SHADERS = Path.of(System.getProperty("aetheris.mainSources")).resolveSibling("resources").resolve("assets/aetheris/shaders");
	/** Where lib/terrain_frame.glsl has the lights and the far lamps' numbers. */
	private static final int LIGHT_INFO = 544, LIGHT_PLACE = 560, LIGHT_COLOUR = 1584, FAR = FrameUniforms.FAR_LAMPS, PAIRS = FAR + 64, FADES = FAR + 320,
		FAR_END = FAR + FarLamps.UNIFORM_BYTES, BLOCK = FrameUniforms.BYTES;
	/** The street of lamps at night in the test world: about -175 to -45 east, at 230 up and 520 south (the owner's). */
	private static final double STREET_WEST = -175, STREET_EAST = -45, STREET_Y = 230.5, STREET_Z = 520;
	private static final double SECOND = 1.0e9;

	private static String shader(String path) throws IOException {
		return Files.readString(SHADERS.resolve(path));
	}

	/** A renderer over the fake device, its grids built at once, its fading by a clock of the test's, the frame's numbers kept. */
	private static final class Rig implements AutoCloseable {
		final FakeDevice fake = new FakeDevice(new MemoryBudget(1L << 31));
		final TerrainStreamer streamer;
		final TerrainRenderer renderer;
		ByteBuffer uniforms;
		/** How many times each texture was written, by its label, and how many far lamps' textures were made. */
		final Map<String, Integer> writes = new HashMap<>();
		int farTexturesMade;
		long clock = 1;

		Rig() {
			GfxDevice device = (GfxDevice) Proxy.newProxyInstance(GfxDevice.class.getClassLoader(), new Class<?>[] {GfxDevice.class},
				(proxy, method, arguments) -> {
					if (method.getName().equals("writeBuffer") && "terrain/frame uniforms".equals(((GpuBuffer) arguments[0]).label())) {
						ByteBuffer data = (ByteBuffer) arguments[2];
						int offset = (int) (long) arguments[1];
						if (offset == 0 && data.remaining() == BLOCK)
							uniforms = ByteBuffer.allocateDirect(BLOCK).order(ByteOrder.nativeOrder());
						uniforms.put(offset, data, data.position(), data.remaining());
					}
					if (method.getName().equals("writeTexture") || method.getName().equals("writeTextureRows"))
						writes.merge(((GpuTexture) arguments[0]).label(), 1, Integer::sum);
					if (method.getName().equals("createTexture") && ((com.comedymonkey.aetheris.gfx.api.TextureDesc) arguments[0]).label().startsWith("far lamps"))
						farTexturesMade++;
					try {
						return method.invoke(fake, arguments);
					} catch (InvocationTargetException e) {
						throw e.getCause();
					}
				});
			GlslPreprocessor.SourceLoader shaders = path -> Optional.of("#version 460 core\nvoid main() {}\n");
			streamer = new TerrainStreamer(device, section -> TerrainStreamer.Source.Snapshot.EMPTY);
			renderer = new TerrainRenderer(device, streamer, shaders);
			renderer.setFarLampsExecutor(Runnable::run);
			renderer.farLamps().setClock(() -> clock);
		}

		/** One frame's solid pass with the camera here, a sixtieth of a second after the last. */
		void draw(double x, double y, double z) {
			clock += (long) (SECOND / 60);
			renderer.beginFrame();
			renderer.draw(TerrainRenderer.Pass.OPAQUE, view(x, y, z));
		}

		int writes(String label) {
			return writes.getOrDefault(label, 0);
		}

		/** The lights given places this frame, in the world: where each is (the camera's place added back). */
		List<double[]> near(double cameraX, double cameraY, double cameraZ) {
			int count = Math.round(uniforms.getFloat(LIGHT_INFO));
			List<double[]> lights = new ArrayList<>();
			for (int i = 0; i < count; i++) {
				int place = LIGHT_PLACE + i * 16;
				// (not the carried light, which is no lamp: there is none here)
				lights.add(new double[] {cameraX + uniforms.getFloat(place), cameraY + uniforms.getFloat(place + 4), cameraZ + uniforms.getFloat(place + 8),
					uniforms.getFloat(place + 12), i});
			}
			return lights;
		}

		@Override
		public void close() {
			renderer.close();
			streamer.close();
		}
	}

	/** A frame at night, looking east down the street. */
	private static TerrainRenderer.View view(double x, double y, double z) {
		Matrix4f viewProjection = new Matrix4f().setPerspective((float) Math.toRadians(70), 16f / 9f, 0.05f, 512).lookAlong(1, 0, 0, 0, 1, 0);
		return new TerrainRenderer.View(viewProjection, x, y, z, 320, 180, 1, 2, 3, 4, 0.5f, 0.6f, 0.7f, 1, 100, 200, false, false, 0, 1, 0, 0, 0, 0, 0, 0.4f,
			0.6f, 1, 0, 1, 0, 0, 1, 0, 0, 0, 0, Float.NaN, 0, 0.4f, 0);
	}

	/**
	 * The owner's street: 150 lamps, 75 on each side, from its west end to its east, each of reach 15 and of a colour of its
	 * own, as lights of a block's kind (seven numbers each).
	 */
	private static double[] street(int lamps) {
		double[] lights = new double[lamps * 7];
		int side = lamps / 2;
		for (int i = 0; i < lamps; i++) {
			int along = i % side;
			lights[i * 7] = STREET_WEST + 0.5 + along * (STREET_EAST - STREET_WEST) / (side - 1);
			lights[i * 7 + 1] = STREET_Y + 3;
			lights[i * 7 + 2] = STREET_Z + (i < side ? -3.5 : 3.5);
			lights[i * 7 + 3] = 15;
			lights[i * 7 + 4] = 0.4 + 0.6 * (i % 3) / 2.0;
			lights[i * 7 + 5] = 0.3 + 0.7 * (i % 5) / 4.0;
			lights[i * 7 + 6] = 0.2 + 0.8 * (i % 7) / 6.0;
		}
		return lights;
	}

	/** At each of the street's lamps, the lamp's coloured light through Veil at its lens, as Flight Goggles Compat makes one. */
	private static double[] veilAt(double[] lamps) {
		int count = lamps.length / 7;
		double[] added = new double[count * AddedLights.NUMBERS];
		for (int i = 0; i < count; i++)
			AddedLights.point(added, i * AddedLights.NUMBERS, lamps[i * 7], lamps[i * 7 + 1] - 0.3, lamps[i * 7 + 2], 9.25, 0.2 + 0.1 * (i % 4), 0.5, 0.9 - 0.1 * (i % 3),
				true, false);
		return added;
	}

	private static double distance(double[] a, double x, double y, double z) {
		double dx = a[0] - x, dy = a[1] - y, dz = a[2] - z;
		return Math.sqrt(dx * dx + dy * dy + dz * dz);
	}

	/** The far lamps unmarked in the grid as last sent (not among the 63, not left out): where each is, and its number. */
	private static List<double[]> farUnmarked(Rig rig) {
		FarLamps.Built built = rig.renderer.farLamps().built();
		List<double[]> far = new ArrayList<>();
		if (built == null)
			return far;
		ByteBuffer lamps = rig.renderer.farLamps().lampBytes();
		for (int id = 0; id < built.count; id++)
			if (lamps.getFloat(id * 32 + 12) > 0) {
				int at = id * FarLamps.NUMBERS;
				far.add(new double[] {built.input.lamps[at], built.input.lamps[at + 1], built.input.lamps[at + 2], built.input.lamps[at + 3], id});
			}
		return far;
	}

	private static boolean same(double[] a, double[] b) {
		return Math.abs(a[0] - b[0]) < 1.0e-3 && Math.abs(a[1] - b[1]) < 1.0e-3 && Math.abs(a[2] - b[2]) < 1.0e-3 && Math.abs(a[3] - b[3]) < 1.0e-3;
	}

	// ---- the grid, built once

	@Test
	void theGridIsBuiltOnceAndNotAgainWhileNothingChanges() {
		try (Rig rig = new Rig()) {
			rig.renderer.setExtraLights(street(150));
			TestSettings.set(rig.renderer, "lampDistance", 256);
			// (in the middle of the street, where going on changes which lamps are nearest)
			double x = -112, y = STREET_Y + 1.6, z = STREET_Z;
			rig.draw(x, y, z);
			assertEquals(1, rig.renderer.farLamps().builds(), "built on the first frame");
			// (the grid sent on its way in, and the rows of the lists sorted again as the 63 were marked in it)
			int firstGridWrites = rig.writes("far lamps' grid");
			assertTrue(firstGridWrites >= 1, "the grid sent");
			int lampWrites = rig.writes("far lamps");
			assertTrue(lampWrites >= 1, "the lamps sent, marked");
			// standing still: nothing at all, built or sent
			for (int frame = 0; frame < 300; frame++)
				rig.draw(x, y, z);
			assertEquals(1, rig.renderer.farLamps().builds(), "not built again standing still");
			assertEquals(firstGridWrites, rig.writes("far lamps' grid"), "the grid not sent again");
			assertEquals(lampWrites, rig.writes("far lamps"), "nor the lamps");
			// a step that does not have the lights chosen again: nothing
			rig.draw(x + 1, y, z);
			assertEquals(lampWrites, rig.writes("far lamps"));
			// three blocks on, the 63 are chosen again: the lamps' marks and the lists sorted again are sent, the grid is not
			// built again (the same lights, within the margin)
			for (int step = 1; step <= 6; step++)
				rig.draw(x + 1 + step * 0.5, y, z);
			assertEquals(1, rig.renderer.farLamps().builds(), "the grid stands while the camera is within the margin and the lights are the same");
			assertTrue(rig.writes("far lamps") > lampWrites, "the marks of the 63 chosen again were sent");
			assertTrue(rig.writes("far lamps' grid") > firstGridWrites, "the rows of the lists sorted again with them");
			// and standing there, nothing again
			int gridWrites = rig.writes("far lamps' grid");
			lampWrites = rig.writes("far lamps");
			for (int frame = 0; frame < 100; frame++)
				rig.draw(x + 4, y, z);
			assertEquals(gridWrites, rig.writes("far lamps' grid"));
			assertEquals(lampWrites, rig.writes("far lamps"));
			// gone past the margin, the lights are gathered again; the street is the same lights, and the grid still stands
			for (int step = 1; step <= 100; step++)
				rig.draw(x + 4 + step * 0.5, y, z);
			assertEquals(1, rig.renderer.farLamps().builds(), "the same lights gathered from farther on: the grid stands");
			// a lamp more: built again, once
			double[] more = java.util.Arrays.copyOf(street(150), 151 * 7);
			System.arraycopy(new double[] {-110.5, STREET_Y + 3, STREET_Z, 15, 1, 1, 1}, 0, more, 150 * 7, 7);
			rig.renderer.setExtraLights(more);
			for (int frame = 0; frame < 20; frame++)
				rig.draw(x + 54, y, z);
			assertEquals(2, rig.renderer.farLamps().builds());
		}
	}

	/**
	 * Every list of the grid as last sent holds its far lamps first, then one nought, then the lights given places (and
	 * any left out): what lib/lighting.glsl's farLampsLight stops at.
	 */
	private static void listsSorted(Rig rig) {
		FarLamps.Built built = rig.renderer.farLamps().built();
		if (built == null)
			return;
		ByteBuffer lamps = rig.renderer.farLamps().lampBytes();
		for (int at = 0; at < built.listsOf.length; at++) {
			int word = built.listsOf[at], first = (built.listsStart + (word >> 4)) * 4, slots = word & 15;
			int noughts = 0;
			for (int k = 0; k < slots; k++) {
				int id = (int) built.grid.getFloat((first + k) * 4) - 1;
				if (id < 0) {
					noughts++;
					continue;
				}
				assertEquals(noughts == 0, lamps.getFloat(id * 32 + 12) > 0, "lamp " + id + " is on the wrong side of its list's nought");
			}
			assertEquals(1, noughts, "one nought a list");
		}
	}

	// ---- every lamp near or far, exactly once

	/** Walks the camera down the street and back, a block in two frames, and checks every frame. */
	private static void walk(Rig rig, double[] lamps, double[] added, java.util.function.BiConsumer<double[], Integer> check) {
		double y = STREET_Y + 1.6, z = STREET_Z;
		int frame = 0;
		for (double x = STREET_WEST - 30; x <= STREET_EAST + 30; x += 0.5, frame++) {
			rig.draw(x, y, z);
			check.accept(new double[] {x, y, z}, frame);
		}
		for (double x = STREET_EAST + 30; x >= STREET_WEST - 30; x -= 0.5, frame++) {
			rig.draw(x, y, z);
			check.accept(new double[] {x, y, z}, frame);
		}
	}

	@Test
	void everyLightWithinTheDistanceIsNearOrFarExactlyOnceDownTheStreet() {
		for (boolean withVeil : new boolean[] {false, true})
			for (int distance : new int[] {64, 128, 256})
				try (Rig rig = new Rig()) {
					double[] lamps = street(150), added = withVeil ? veilAt(lamps) : new double[0];
					rig.renderer.setExtraLights(lamps);
					rig.renderer.setAddedLights(added);
					TestSettings.set(rig.renderer, "lampDistance", distance);
					List<double[]> every = new ArrayList<>();
					for (int i = 0; i < lamps.length / 7; i++)
						every.add(new double[] {lamps[i * 7], lamps[i * 7 + 1], lamps[i * 7 + 2], lamps[i * 7 + 3]});
					for (int a = 0; a < added.length / AddedLights.NUMBERS; a++)
						every.add(new double[] {added[a * 7], added[a * 7 + 1], added[a * 7 + 2], added[a * 7 + 3]});
					int[] counted = new int[3];
					walk(rig, lamps, added, (camera, frame) -> {
						listsSorted(rig);
						List<double[]> near = rig.near(camera[0], camera[1], camera[2]), far = farUnmarked(rig);
						for (double[] light : every) {
							if (distance(light, camera[0], camera[1], camera[2]) >= distance)
								continue;
							int asNear = 0, asFar = 0;
							for (double[] one : near)
								if (same(light, one))
									asNear++;
							for (double[] one : far)
								if (same(light, one))
									asFar++;
							assertEquals(1, asNear + asFar, "frame " + frame + ", distance " + distance + (withVeil ? " with Veil" : "") + ": the light at "
								+ java.util.Arrays.toString(light) + " is near " + asNear + " times and far " + asFar + " times");
							counted[asNear > 0 ? 0 : 1]++;
						}
						// and the shaders' skip is safe: within allNear of where the 63 were chosen no far lamp reaches
						FarLamps lampsKept = rig.renderer.farLamps();
						double gx = camera[0] + rig.uniforms.getFloat(FAR + 48), gy = camera[1] + rig.uniforms.getFloat(FAR + 52), gz = camera[2] + rig.uniforms.getFloat(FAR + 56);
						// (nought skips nothing: a light left without a place reaches back to where they were chosen)
						for (double[] one : far)
							assertTrue(lampsKept.allNear() == 0 || distance(one, gx, gy, gz) - one[3] >= lampsKept.allNear() - 1.0e-3,
								() -> "frame " + frame + ", distance " + distance + (withVeil ? " with Veil" : "") + ": the far lamp at " + java.util.Arrays.toString(one)
									+ " reaches within " + (distance(one, gx, gy, gz) - one[3]) + " of where the 63 were chosen, where the shaders skip far lamps within "
									+ lampsKept.allNear() + "; near: " + near.stream().anyMatch(n -> same(n, one)));
						counted[2]++;
					});
					assertTrue(counted[0] > 0 && counted[1] > 0, "both kinds were seen: " + counted[0] + " near, " + counted[1] + " far, over " + counted[2] + " frames");
				}
	}

	// ---- the hand-over

	/** lib/terrain_frame.glsl's lampHandOver, for light i of the frame's numbers. */
	private static double handOver(ByteBuffer u, int i, double widest, double least, double slack) {
		if (u.getFloat(FAR) < 0.5)
			return 0;
		int place = LIGHT_PLACE + i * 16;
		double edge = Math.min(u.getFloat(FAR + 4) + u.getFloat(place + 12), u.getFloat(FAR + 8));
		double band = Math.max(least, Math.min(widest, edge * 0.4));
		double away = Math.sqrt(sq(u.getFloat(place)) + sq(u.getFloat(place + 4)) + sq(u.getFloat(place + 8)));
		return Math.max(smoothstep(edge - band, edge - slack, away), u.getFloat(FADES + i * 4));
	}

	private static double sq(double v) {
		return v * v;
	}

	private static double smoothstep(double from, double to, double x) {
		double t = Math.max(0, Math.min(1, (x - from) / (to - from)));
		return t * t * (3 - 2 * t);
	}

	@Test
	void aLightChangingKindIsAlreadyLitAsAFarLampOnTheNearSide() throws IOException {
		// (the hand-over is worked out once a frame on the CPU, LampRecords.handOver, with FarLamps' numbers, and the
		// shaders read it from the frame's block: review SH9)
		String frame = shader("lib/terrain_frame.glsl");
		double band = FarLamps.HAND_OVER_BAND, least = FarLamps.HAND_OVER_LEAST_BAND, slack = FarLamps.HAND_OVER_SLACK;
		assertTrue(frame.replaceAll("\\s+", " ").contains("float lampHandOver(int i) { return uLampWay[i].w; }"));
		// a street with room for all its lamps among the 63 (60), the owner's street (150, more than there are places), and
		// the same with each lamp's Veil light beside it (300)
		for (int lampsInStreet : new int[] {60, 150, 300})
			try (Rig rig = new Rig()) {
				double[] lamps = street(Math.min(lampsInStreet, 150)), added = lampsInStreet > 150 ? veilAt(lamps) : new double[0];
				rig.renderer.setExtraLights(lamps);
				rig.renderer.setAddedLights(added);
				TestSettings.set(rig.renderer, "lampDistance", 256);
				List<double[]> every = new ArrayList<>();
				for (int i = 0; i < lamps.length / 7; i++)
					every.add(new double[] {lamps[i * 7], lamps[i * 7 + 1], lamps[i * 7 + 2], lamps[i * 7 + 3]});
				for (int a = 0; a < added.length / AddedLights.NUMBERS; a++)
					every.add(new double[] {added[a * 7], added[a * 7 + 1], added[a * 7 + 2], added[a * 7 + 3]});
				double[] lowest = {1, 1};
				int[] changes = {0, 0};
				List<Map<Integer, Double>> before = new ArrayList<>();
				walk(rig, lamps, added, (camera, step) -> {
					// each light given a place this frame, by which of the street's it is, and how far it is handed over
					Map<Integer, Double> now = new HashMap<>();
					for (double[] light : rig.near(camera[0], camera[1], camera[2])) {
						int which = -1;
						for (int k = 0; k < every.size() && which < 0; k++)
							if (same(every.get(k), light))
								which = k;
						assertTrue(which >= 0, "a light given a place is one of the street's");
						// (what the shaders read, which is the sum as the shader had it)
						double handed = rig.uniforms.getFloat(FrameUniforms.LAMP_WAY + (int) light[4] * 16 + 12);
						assertEquals(handOver(rig.uniforms, (int) light[4], band, least, slack), handed, 1.0e-5);
						now.put(which, handed);
					}
					if (!before.isEmpty()) {
						// a light that has just left the 63 was lit as a far lamp in its last frame among them
						for (Map.Entry<Integer, Double> left : before.get(0).entrySet())
							if (!now.containsKey(left.getKey())) {
								changes[0]++;
								lowest[0] = Math.min(lowest[0], left.getValue());
							}
						// and one that has just been given a place is lit as one in its first
						for (Map.Entry<Integer, Double> joined : now.entrySet())
							if (!before.get(0).containsKey(joined.getKey())) {
								changes[1]++;
								lowest[1] = Math.min(lowest[1], joined.getValue());
							}
					}
					before.clear();
					before.add(now);
				});
				assertTrue(changes[0] > 0 && changes[1] > 0, lampsInStreet + " lamps: lights changed kind on the walk (" + changes[0] + " left, " + changes[1] + " joined)");
				assertEquals(1.0, lowest[0], 1.0e-4, lampsInStreet + " lamps: every light leaving the 63 was wholly handed over (" + changes[0] + " left)");
				assertEquals(1.0, lowest[1], 1.0e-4, lampsInStreet + " lamps: every light joining the 63 came in wholly handed over (" + changes[1] + " joined)");
			}
	}

	@Test
	void aLightJustGivenItsPlaceGoesOverToItsRaysOverHalfASecond() {
		try (Rig rig = new Rig()) {
			rig.renderer.setExtraLights(street(60));
			TestSettings.set(rig.renderer, "lampDistance", 256);
			double x = -110, y = STREET_Y + 1.6, z = STREET_Z;
			rig.draw(x, y, z);
			assertEquals(1, rig.uniforms.getFloat(FADES), 0, "new among the 63: lit as a far lamp");
			for (int frame = 1; frame < 15; frame++)
				rig.draw(x, y, z);
			assertEquals(1 - 14 / 60.0 / FarLamps.FADE_IN_SECONDS, rig.uniforms.getFloat(FADES), 1.0e-3, "falling over half a second");
			for (int frame = 0; frame < 30; frame++)
				rig.draw(x, y, z);
			assertEquals(0, rig.uniforms.getFloat(FADES), 0, "and then lit by its rays alone");
			// chosen again two blocks on, the same lights keep what they had: nothing comes in again
			for (int step = 1; step <= 6; step++)
				rig.draw(x + step * 0.5, y, z);
			int count = Math.round(rig.uniforms.getFloat(LIGHT_INFO));
			for (int i = 0; i < count; i++)
				assertEquals(0, rig.uniforms.getFloat(FADES + i * 4), 0, "light " + i + " was among the 63 already");
		}
	}

	@Test
	void theHandOversTwoSharesMakeOneAndAtItsEndTheNearRuleIsTheFarRule() throws IOException {
		String lighting = shader("lib/lighting.glsl");
		// every sum a light above adds to is taken down by its handed-over share, and the far rule's part added beside it
		for (String rule : List.of("float agrees = tracedLightsKnown ? mix(1.0, guess, handed) : guess;",
			"float given = open * (tracedLightsKnown ? guess : 1.0) * handed;",
			"facing += share * towards * reaches * (1.0 - handed) + share * towards * given;",
			"gleam += share * reaches * hue * lift * (1.0 - handed) + share * given * hue * lift;",
			"direct += strength * reaches * towards * own * glass * (1.0 - handed);", "directGleam += strength * reaches * own * glass * lift * (1.0 - handed);",
			"farDirect += strength * given * towards * handedOwn;", "farDirectGleam += strength * given * handedOwn * lift;",
			// an added light: its own colour through glass, or the far rule's
			"carried += handedOwn * strength * faces * given * handed;", "addedSteadied += own * strength * faces * glass * (1.0 - handed);",
			"carried += own * strength * faces * reaches * glass * (1.0 - handed);",
			// the far rule's part is not taken down by the steadied share of the rays' answers
			"direct += farDirect;"))
			assertTrue(lighting.contains(rule), "lib/lighting.glsl no longer has: " + rule);
		int steadied = lighting.indexOf("direct *= tracedLampsSteady.rgb;"), added = lighting.indexOf("direct += farDirect;");
		assertTrue(steadied >= 0 && added > steadied, "the far rule's part is added after the steadied share has taken down the rays' part");
		// The block light's direct sum and its share, step for step as directBlockLight has them, against farLampsLight's for
		// the same light: at every point of the band the two shares weigh 1 together, at its start the light is the near
		// rule's and at its end exactly the far rule's.
		Random random = new Random(29);
		for (int trial = 0; trial < 20_000; trial++) {
			double nearness = random.nextDouble(), towards = random.nextDouble(), strength = random.nextDouble(), open = random.nextDouble(),
				traced = random.nextDouble(), glass = random.nextDouble(), guess = random.nextDouble();
			// (the band's two ends exactly, and anywhere between)
			double handed = trial % 3 == 0 ? 0 : trial % 3 == 1 ? 1 : random.nextDouble();
			boolean rays = random.nextBoolean();
			// directBlockLight, for one of the 63 handed over by `handed`
			double agrees = rays ? 1 + (guess - 1) * handed : guess, share = nearness * agrees;
			double reaches = open * (rays ? traced : 1.0);
			double given = open * (rays ? guess : 1.0) * handed;
			double direct = strength * reaches * towards * glass * (1 - handed) + strength * given * towards;
			double facing = share * towards * reaches * (1 - handed) + share * towards * given;
			// the near rule alone (as before there were far lamps), and farLampsLight's for the same light
			double nearRule = strength * reaches * towards * glass, nearShare = nearness * (rays ? 1 : guess);
			double farReaches = open * (rays ? guess : 1.0), farRule = strength * farReaches * towards, farShare = nearness * guess;
			assertEquals((1 - handed) * nearRule + handed * farRule, direct, 1.0e-9, "the two shares weigh one together");
			if (handed == 0) {
				assertEquals(nearRule, direct, 0, "at the band's start, the near rule as it was");
				assertEquals(nearShare, share, 0);
				assertEquals(nearShare * towards * reaches, facing, 1.0e-15);
			}
			if (handed == 1) {
				assertEquals(farRule, direct, 1.0e-12, "at its end, exactly the far rule");
				assertEquals(farShare, share, 1.0e-12);
				assertEquals(farShare * towards * farReaches, facing, 1.0e-12);
			}
		}
		// and the steadied share of the rays' answers does not count what is handed over: it takes down only the near part
		// (with no lamp's share handed, exactly as before)
		// (and one crowded out of its cell, lit there wholly by the far rule, review LMP15)
		assertTrue(lighting.contains("float handed = shadowless ? 0.0 : farRule ? 1.0 : lampHandOver(i);"), "a light nothing stops is lit alike by both rules");
	}

	// ---- at 48 blocks, as before

	@Test
	void atFortyEightBlocksTheFramesNumbersAreExactlyWhatTheyWereBeforeThereWereFarLamps() {
		double[] lamps = street(150);
		double[] added = veilAt(lamps);
		ByteBuffer[] seen = new ByteBuffer[3];
		for (int run = 0; run < 3; run++)
			try (Rig rig = new Rig()) {
				rig.renderer.setExtraLights(lamps);
				rig.renderer.setAddedLights(added);
				// 48: none; 256: far lamps; 256 with the dev remote's switch: none
				TestSettings.set(rig.renderer, "lampDistance", run == 1 || run == 2 ? 256 : 48);
				if (run == 2)
					System.setProperty("aetheris.farLampsOff", "true");
				try {
					for (double x = -120; x <= -100; x += 0.5)
						rig.draw(x, STREET_Y + 1.6, STREET_Z);
				} finally {
					System.clearProperty("aetheris.farLampsOff");
				}
				seen[run] = rig.uniforms;
				if (run != 1) {
					assertEquals(0, rig.farTexturesMade, "no far lamps' texture is made");
					for (int at = FAR; at < FAR_END; at += 4)
						assertEquals(0, rig.uniforms.getFloat(at), 0, "the far lamps' numbers are noughts, at byte " + at);
					assertFalse(rig.renderer.addedLightInUse(149), "a Veil light beyond the 63 is Veil's to draw");
				} else {
					assertEquals(2, rig.farTexturesMade);
					assertEquals(1, rig.uniforms.getFloat(FAR), 0);
				}
			}
		// the 63 and everything else as they were: the same bytes, every one before the far lamps' own
		for (int run = 1; run < 3; run++)
			for (int at = 0; at < FAR; at++)
				assertEquals(seen[0].get(at), seen[run].get(at), "byte " + at + " of the frame's numbers differs at run " + run);
	}

	// ---- Veil's lights

	@Test
	void veilsLightsAreTakenOnceNearOrFarAndLeftToVeilBeyond() {
		try (Rig rig = new Rig()) {
			double[] lamps = street(150);
			double[] added = veilAt(lamps);
			rig.renderer.setExtraLights(lamps);
			rig.renderer.setAddedLights(added);
			TestSettings.set(rig.renderer, "lampDistance", 64);
			double x = STREET_WEST - 10, y = STREET_Y + 1.6, z = STREET_Z;
			for (int frame = 0; frame < 10; frame++)
				rig.draw(x, y, z);
			List<double[]> near = rig.near(x, y, z), far = farUnmarked(rig);
			int taken = 0, left = 0;
			for (int a = 0; a < added.length / AddedLights.NUMBERS; a++) {
				double[] light = {added[a * 7], added[a * 7 + 1], added[a * 7 + 2], added[a * 7 + 3]};
				int times = 0;
				for (double[] one : near)
					times += same(light, one) ? 1 : 0;
				for (double[] one : far)
					times += same(light, one) ? 1 : 0;
				boolean within = distance(light, x, y, z) < 64;
				assertEquals(within, rig.renderer.addedLightInUse(a), "Veil light " + a + ": the engine lights it if and only if it is within the distance");
				// (beyond the distance it may still be in the grid, which holds a margin more, but its light is faded to nothing there)
				if (within)
					assertEquals(1, times, "Veil light " + a + " is lit by the engine " + times + " times");
				if (within)
					taken++;
				else
					left++;
			}
			int asFar = 0;
			for (int a = 0; a < added.length / AddedLights.NUMBERS; a++)
				asFar += rig.renderer.farLamps().addedInUse(a) ? 1 : 0;
			assertTrue(taken > 31 && asFar > 0 && left > 0, taken + " taken, " + asFar + " of them as far lamps, " + left + " left to Veil");
			// its colour alone changing (a flicker): the grid is not built again, and the new colour is in place
			int builds = rig.renderer.farLamps().builds();
			double[] flicker = added.clone();
			int lastFar = -1;
			for (int a = flicker.length / AddedLights.NUMBERS - 1; a >= 0 && lastFar < 0; a--)
				if (rig.renderer.farLamps().addedInUse(a))
					lastFar = a;
			assertTrue(lastFar >= 0);
			flicker[lastFar * 7 + 4] = Math.floor(flicker[lastFar * 7 + 4] / 8) * 8 + 0.01;
			rig.renderer.setAddedLights(flicker);
			rig.draw(x, y, z);
			assertEquals(builds, rig.renderer.farLamps().builds(), "a colour alone: not built again");
			int id = rig.renderer.farLamps().built().addedIds[lastFar];
			assertEquals((float) flicker[lastFar * 7 + 4], rig.renderer.farLamps().lampBytes().getFloat(id * 32 + 16), "the new colour is in the grid's lamps");
			// a list with a light fewer (a lamp broken): the grid's are left out until it is built again, so none is lit twice
			double[] fewer = java.util.Arrays.copyOf(flicker, flicker.length - AddedLights.NUMBERS);
			rig.renderer.setAddedLights(fewer);
			rig.draw(x, y, z);
			for (int a = 0; a < fewer.length / AddedLights.NUMBERS; a++) {
				double[] light = {fewer[a * 7], fewer[a * 7 + 1], fewer[a * 7 + 2], fewer[a * 7 + 3]};
				int times = 0;
				for (double[] one : rig.near(x, y, z))
					times += same(light, one) ? 1 : 0;
				for (double[] one : farUnmarked(rig))
					times += same(light, one) ? 1 : 0;
				assertTrue(times <= 1, "Veil light " + a + " lit twice while the grid is built again");
			}
			for (int frame = 0; frame < 10; frame++)
				rig.draw(x, y, z);
			assertEquals(builds + 1, rig.renderer.farLamps().builds(), "built again for the new list");
			for (int a = 0; a < fewer.length / AddedLights.NUMBERS; a++)
				assertEquals(distance(new double[] {fewer[a * 7], fewer[a * 7 + 1], fewer[a * 7 + 2]}, x, y, z) < 64, rig.renderer.addedLightInUse(a));
		}
	}

	@Test
	void aVeilLightAtALampTakesTheLampsLightLevelForWhatStopsIt() {
		double[] lamps = {10.5, 64.5, 10.5, 14, 1, 1, 1};
		double[] added = new double[2 * AddedLights.NUMBERS];
		// one at the lamp's lens, half a block below the lamp; one in the open air, by no lamp
		AddedLights.point(added, 0, 10.5, 64.0, 10.5, 9.25, 0.5, 0.2, 0.2, true, false);
		AddedLights.point(added, AddedLights.NUMBERS, 30.5, 64.5, 10.5, 9.25, 0.5, 0.2, 0.2, true, false);
		FarLamps.Input input;
		try (Rig rig = new Rig()) {
			input = FarLamps.gather(rig.streamer, lamps, added, 0, 0, 64, 0, 256);
		}
		assertEquals(14, input.pairs[0], 0, "the lamp's light level beside the Veil light at its lens");
		assertEquals(0, input.pairs[1], 0, "none beside the one in the open");
	}

	// ---- the far rule, the near rule's arithmetic

	/** The text of a function of lib/lighting.glsl, from its first line to the next function's comment. */
	private static String body(String source, String start) {
		source = source.replace("\r\n", "\n");
		int from = source.indexOf(start);
		assertTrue(from >= 0, start + " was not found");
		int to = source.indexOf("\n}\n", from);
		return source.substring(from, to);
	}

	@Test
	void theFarRuleIsTheNearRulesArithmeticWithTheGuessForTheRays() throws IOException {
		String lighting = shader("lib/lighting.glsl");
		String near = body(lighting, "void directBlockLight("), far = body(lighting, "void farLampsLight(");
		// the same text in both, for each rule a far lamp is lit by
		for (String rule : List.of(
			// a block's light: its share and strength, its facing
			"clamp((level - (reach - away * 1.4) + 3.0) / 3.0, 0.0, 1.0)", "float nearness = 1.0 - away / reach;",
			"float towards = max(dot(normal, normalize(to + normal * (tracedLightsKnown ? 0.6 : 0.35))), 0.0);",
			"float strength = left * left * left / (1.0 + 0.08 * away * away) * (reach / 15.0) * wavers", "open = smoothstep(-0.3, 0.15, dot(-toLight, ",
			"weight += share;", "colour += share * hue;",
			// an added light: its falloff and cone and facing as Veil's
			"if (alsoDrawn && !sharedLightsFall)", "float off = acos(clamp(dot(-toLight, way), -1.0, 1.0));",
			"strength *= 1.0 - smoothstep(0.0, 1.0, min(off, spread) / spread);", "faces = (dot(normal, toLight) * 0.5 + 0.5 + 0.4) / 1.4;",
			"faces = (max(dot(normal, toLight), 0.0) + 0.4) / 1.4;", "float left = 1.0 - away / reach;"))
		{
			assertTrue(near.contains(rule), "directBlockLight no longer has: " + rule + " (farLampsLight copies it; change both)");
			assertTrue(far.contains(rule), "farLampsLight does not have: " + rule);
		}
		// Each light above is taken apart on the CPU (LampRecords, held to lib/lamps.glsl's lampAt by LampRecordsTest), and
		// directBlockLight reads what it made; a far lamp is taken apart in farLampsLight by lampAt's rules, written alike.
		String lamps = shader("lib/lamps.glsl");
		for (String rule : List.of(
			// a block's light: its marks, its wavering, its lens, its colour made strong
			"floor(hue.b / 8.0);", "hue.b -= aim * 8.0;", "if (aim > 31.5)", "if (aim > 15.5) {", "if (aim > 7.5) {",
			// (the wavering, the lens's way and an added light's way and spread are lib/lamp_marks.glsl's, written once)
			"lampWavers(", "lampAimWay(aim)",
			"vec3 own = hue / max(dot(hue, vec3(0.299, 0.587, 0.114)), 0.3);", "own = max(mix(vec3(dot(own, vec3(0.299, 0.587, 0.114))), own, 2.2), 0.0);",
			// an added light: taken apart
			"floor(hue.rg / 8.0)", "-= marks * 8.0;", "marks -= 128.0;", "mod(marks, 2.0) > 0.5", "lampAddedWay(folded);", "lampAddedSpread(cone);"))
		{
			assertTrue(lamps.contains(rule), "lib/lamps.glsl no longer has: " + rule + " (farLampsLight and LampRecords copy it; change all three)");
			assertTrue(far.contains(rule.replace("marks", "addedMarks").replace("hue.rg", "own.rg")), "farLampsLight does not have: " + rule);
		}
		assertTrue(near.contains("vec3 hue = uLampHue[i].rgb;") && near.contains("vec3 own = uLampOwn[i].rgb;") && near.contains("vec3 way = uLampWay[i].xyz;"),
			"directBlockLight reads its lights taken apart");
		// what stops a far lamp's light: the game's light level's guess, standing where the rays' answer stands for the 63
		assertTrue(far.contains("float share = nearness * agrees * kept;"));
		assertTrue(far.contains("float reaches = open * (tracedLightsKnown ? agrees : 1.0);"));
		assertTrue(far.contains("direct += strength * reaches * towards * own;"));
		// and an added light's, the guess from the light level of the block it stands at, or nothing
		assertTrue(far.contains("float reaches = shadowless || pair < 0.5 ? 1.0 : clamp((level - (pair - away * 1.4) + 3.0) / 3.0, 0.0, 1.0);"));
		assertTrue(near.contains("float given = pair < 0.5 ? 1.0 : clamp((level - (pair - away * 1.4) + 3.0) / 3.0, 0.0, 1.0);"));
		// the far lamps fade over FADE blocks at the setting's distance
		assertTrue(far.contains("float kept = 1.0 - smoothstep(uFarLamps.w - " + (int) FarLamps.FADE + ".0, uFarLamps.w, length(lamp));"));

		// Step for step in Java: a far lamp of a block's kind and the same light as one of the 63 wholly handed over give
		// the same sums.
		Random random = new Random(16);
		for (int trial = 0; trial < 5000; trial++) {
			double reach = 1 + random.nextInt(15), away = random.nextDouble() * reach, level = random.nextInt(16), open = random.nextDouble(), towards = random.nextDouble();
			double wavers = 0.8 + 0.4 * random.nextDouble();
			boolean rays = random.nextBoolean();
			double guess = Math.max(0, Math.min(1, (level - (reach - away * 1.4) + 3) / 3));
			double nearness = sq(1 - away / reach), left = 1 - away / reach, strength = left * left * left / (1 + 0.08 * away * away) * (reach / 15) * wavers;
			// the far rule (kept 1, well inside the distance)
			double farShare = nearness * guess, farReaches = open * (rays ? guess : 1), farDirect = strength * farReaches * towards;
			// one of the 63, handed over wholly (handed 1), whatever its rays and glass said (traced, glass)
			double handed = 1, traced = random.nextDouble(), glass = random.nextDouble();
			double nearAgrees = rays ? 1 + (guess - 1) * handed : guess, nearShare = nearness * nearAgrees;
			double reaches = open * (rays ? traced : 1), given = open * (rays ? guess : 1) * handed;
			double nearDirect = strength * reaches * towards * glass * (1 - handed) + strength * given * towards;
			double nearFacing = nearShare * towards * reaches * (1 - handed) + nearShare * towards * given;
			assertEquals(farShare, nearShare, 1.0e-12, "the share, by which the place is accounted for and its hue");
			assertEquals(farDirect, nearDirect, 1.0e-12, "the direct light");
			assertEquals(farShare * towards * farReaches, nearFacing, 1.0e-12, "the facing, without rays");
		}
	}

	// ---- the grid as the shader reads it

	/** lib/lighting.glsl's farCellList, word for word: the lamps the shader would look at for a place in the world. */
	private static List<Integer> listed(FarLamps.Built built, double x, double y, double z) {
		List<Integer> ids = new ArrayList<>();
		if (built.count == 0)
			return ids;
		ByteBuffer grid = built.grid;
		double gx = x - built.cornerX, gy = y - built.cornerY, gz = z - built.cornerZ;
		int bx = (int) Math.floor(gx / 16.0), by = (int) Math.floor(gy / 16.0), bz = (int) Math.floor(gz / 16.0);
		if (bx < 0 || by < 0 || bz < 0 || bx >= built.bricksX || by >= built.bricksY || bz >= built.bricksZ)
			return ids;
		int b = (bz * built.bricksY + by) * built.bricksX + bx;
		float word = texel(grid, b >> 2)[b & 3];
		int entry;
		if (word > 0.5) {
			entry = (int) (word + 0.5f) - 1;
		} else if (word < -0.5) {
			int cx = Math.max(0, Math.min(3, (int) Math.floor(gx * 0.25) - bx * 4)), cy = Math.max(0, Math.min(3, (int) Math.floor(gy * 0.25) - by * 4)),
				cz = Math.max(0, Math.min(3, (int) Math.floor(gz * 0.25) - bz * 4));
			int c = ((int) (-word + 0.5f) - 1) * 64 + (cz * 4 + cy) * 4 + cx;
			entry = (int) (texel(grid, built.cellsStart + (c >> 2))[c & 3] + 0.5f);
		} else {
			return ids;
		}
		int start = built.listsStart + (entry >> 4), count = entry & 15;
		// (the far lamps, up to the nought; the lights above, after it, are left out here as the shader leaves them out where
		// their own grid lists them)
		for (int k = 0; k < count; k++) {
			int id = (int) (texel(grid, start + (k >> 2))[k & 3] + 0.5f) - 1;
			if (id < 0)
				break;
			ids.add(id);
		}
		return ids;
	}

	private static float[] texel(ByteBuffer map, int n) {
		int at = n * 16;
		return new float[] {map.getFloat(at), map.getFloat(at + 4), map.getFloat(at + 8), map.getFloat(at + 12)};
	}

	@Test
	void theShaderReadsTheGridAsItIsWritten() throws IOException {
		String lighting = shader("lib/lighting.glsl");
		String cells = body(lighting, "int farCellList(");
		for (String rule : List.of("ivec3 brick = ivec3(floor(inGrid / " + FarLamps.BRICK + ".0))", "int b = (brick.z * bricks.y + brick.y) * bricks.x + brick.x;",
			"float word = farTexel(uFarGridMap, b >> 2)[b & 3];", "entry = int(word + 0.5) - 1;",
			"ivec3 cell = clamp(ivec3(floor(inGrid * 0.25)) - brick * 4, ivec3(0), ivec3(3));", "int c = (int(-word + 0.5) - 1) * 64 + (cell.z * 4 + cell.y) * 4 + cell.x;",
			"entry = int(farTexel(uFarGridMap, int(uFarGrid.w + 0.5) + (c >> 2))[c & 3] + 0.5);", "start = int(uFarShape.w + 0.5) + (entry >> 4);", "return entry & 15;"))
			assertTrue(cells.contains(rule), "farCellList no longer has: " + rule + " (FarLampsTest.listed reads it so)");
		assertEquals(4, FarLamps.CELL);
		assertEquals(16, FarLamps.BRICK);
		assertTrue(FarLamps.CELL_LAMPS <= 15, "a list's count is four bits");
		assertTrue(lighting.contains("return texelFetch(map, ivec2(n & " + (FarLamps.TEXELS_WIDE - 1) + ", n >> " + Integer.numberOfTrailingZeros(FarLamps.TEXELS_WIDE) + "), 0);"));
		String far = body(lighting, "void farLampsLight(");
		assertTrue(far.contains("int id = int(ids[k & 3] + 0.5) - 1;") && far.contains("vec4 place = farTexel(uFarLampMap, id * 2);")
			&& far.contains("vec4 look = farTexel(uFarLampMap, id * 2 + 1);"), "two texels a lamp, the place first");
		assertTrue(far.contains("if (place.w < 0.0 && inNearGrid)"), "one of the 63 is marked by its reach written negative");
	}

	@Test
	void theGridListsEveryLampThatReachesAPlaceAndTheStrongestWhereCrowded() {
		Random random = new Random(1729);
		for (int scene = 0; scene < 12; scene++) {
			// lamps scattered, a few streets of them close together, and Veil lights of other reaches among them
			int count = 50 + random.nextInt(600);
			double[] lamps = new double[count * FarLamps.NUMBERS];
			int[] added = new int[count];
			for (int i = 0; i < count; i++) {
				boolean street = random.nextInt(3) > 0;
				double x = street ? -175 + random.nextDouble() * 130 : random.nextDouble() * 500 - 250, z = street ? 520 + (random.nextBoolean() ? 3.5 : -3.5) : random.nextDouble() * 500;
				lamps[i * FarLamps.NUMBERS] = Math.floor(x) + 0.5;
				lamps[i * FarLamps.NUMBERS + 1] = 230 + random.nextInt(8) + 0.5;
				lamps[i * FarLamps.NUMBERS + 2] = Math.floor(z) + 0.5;
				lamps[i * FarLamps.NUMBERS + 3] = random.nextInt(4) == 0 ? 9.25 : 1 + random.nextInt(15);
				lamps[i * FarLamps.NUMBERS + 4] = 1;
				lamps[i * FarLamps.NUMBERS + 5] = 1;
				lamps[i * FarLamps.NUMBERS + 6] = 1;
				added[i] = -1;
			}
			FarLamps.Built built = FarLamps.build(new FarLamps.Input(lamps, added, count, new double[0], 0, new float[0], 0));
			for (int probe = 0; probe < 4000; probe++) {
				double x = -260 + random.nextDouble() * 520, y = 215 + random.nextDouble() * 40, z = -10 + random.nextDouble() * 520;
				if (probe % 2 == 0) {
					// (half of them near a lamp, where the grid is busy)
					int near = random.nextInt(count);
					x = lamps[near * FarLamps.NUMBERS] + random.nextGaussian() * 4;
					y = lamps[near * FarLamps.NUMBERS + 1] + random.nextGaussian() * 2;
					z = lamps[near * FarLamps.NUMBERS + 2] + random.nextGaussian() * 4;
				}
				List<Integer> ids = listed(built, x, y, z);
				assertEquals(new HashSet<>(ids).size(), ids.size(), "no lamp listed twice");
				assertTrue(ids.size() <= FarLamps.CELL_LAMPS);
				// every lamp reaching the place, as the shader asks it, is listed; or the place is in a crowded cell, listing
				// the eight that come nearest the cell for their reach
				List<Integer> reaching = new ArrayList<>();
				for (int i = 0; i < count; i++) {
					double away = Math.sqrt(sq(lamps[i * FarLamps.NUMBERS] - x) + sq(lamps[i * FarLamps.NUMBERS + 1] - y) + sq(lamps[i * FarLamps.NUMBERS + 2] - z));
					if (away < lamps[i * FarLamps.NUMBERS + 3])
						reaching.add(i);
				}
				if (ids.size() < FarLamps.CELL_LAMPS)
					assertTrue(ids.containsAll(reaching), "scene " + scene + ": at " + x + " " + y + " " + z + " lamps " + reaching + " reach and " + ids + " are listed");
				else
					for (int one : reaching)
						if (!ids.contains(one))
							// (a lamp left out of a full list comes no nearer the cell, for its reach, than every lamp listed)
							for (int kept : ids)
								assertTrue(score(lamps, kept, built, x, y, z) >= score(lamps, one, built, x, y, z) - 1.0e-6, "a weaker lamp was kept over " + one);
			}
			assertTrue(built.lists < built.bricksReached * 64, "lists are shared: " + built.lists + " for " + built.bricksReached + " bricks");
		}
	}

	/** How near a lamp comes to the cell a place is in, over its reach, as the grid scores it. */
	private static double score(double[] lamps, int i, FarLamps.Built built, double x, double y, double z) {
		double cx = Math.floor((x - built.cornerX) / 4) * 4, cy = Math.floor((y - built.cornerY) / 4) * 4, cz = Math.floor((z - built.cornerZ) / 4) * 4;
		double lx = lamps[i * FarLamps.NUMBERS] - built.cornerX, ly = lamps[i * FarLamps.NUMBERS + 1] - built.cornerY, lz = lamps[i * FarLamps.NUMBERS + 2] - built.cornerZ;
		double dx = Math.max(Math.max(cx - lx, lx - (cx + 4)), 0), dy = Math.max(Math.max(cy - ly, ly - (cy + 4)), 0), dz = Math.max(Math.max(cz - lz, lz - (cz + 4)), 0);
		return 1 - Math.sqrt(dx * dx + dy * dy + dz * dz) / lamps[i * FarLamps.NUMBERS + 3];
	}

	@Test
	void theSameLightTwiceIsTwoLampsFoundOneAfterTheOther() {
		double[] lamps = new double[3 * FarLamps.NUMBERS];
		for (int i = 0; i < 3; i++) {
			lamps[i * FarLamps.NUMBERS] = i < 2 ? 4.5 : 9.5;
			lamps[i * FarLamps.NUMBERS + 1] = 64.5;
			lamps[i * FarLamps.NUMBERS + 2] = 4.5;
			lamps[i * FarLamps.NUMBERS + 3] = 14;
			lamps[i * FarLamps.NUMBERS + 6] = 1;
		}
		FarLamps.Built built = FarLamps.build(new FarLamps.Input(lamps, new int[] {-1, -1, -1}, 3, new double[0], 0, new float[0], 0));
		Set<Integer> taken = new HashSet<>();
		int first = built.find(4.5, 64.5, 4.5, 14, 1, taken::contains);
		taken.add(first);
		int second = built.find(4.5, 64.5, 4.5, 14, 1, taken::contains);
		taken.add(second);
		assertTrue(first >= 0 && second >= 0 && first != second, "both");
		assertEquals(-1, built.find(4.5, 64.5, 4.5, 14, 1, taken::contains), "and no third");
		assertEquals(2, built.find(9.5, 64.5, 4.5, 14, 1, taken::contains));
		assertEquals(-1, built.find(9.5, 64.5, 4.5, 13, 1, taken::contains), "another reach is another light");
	}

	@Test
	void theFarLampsTexturesAreSentAsFloats() {
		try (Rig rig = new Rig()) {
			rig.renderer.setExtraLights(street(150));
			TestSettings.set(rig.renderer, "lampDistance", 256);
			rig.draw(-110, STREET_Y + 1.6, STREET_Z);
			FarLamps.Built built = rig.renderer.farLamps().built();
			assertNotNull(built);
			assertEquals(FarLamps.TEXELS_WIDE * built.gridRows * 16, built.grid.capacity(), "four floats a texel, every texel of the texture");
			assertEquals(FarLamps.TEXELS_WIDE * built.lampRows * 16, built.lamps.capacity());
			assertTrue(rig.renderer.describeFarLamps().startsWith("far: "), rig.renderer.describeFarLamps());
		}
	}
}
