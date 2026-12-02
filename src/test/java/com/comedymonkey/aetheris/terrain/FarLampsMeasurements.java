package com.comedymonkey.aetheris.terrain;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Optional;
import java.util.Random;

import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import com.comedymonkey.aetheris.gfx.api.GfxDevice;
import com.comedymonkey.aetheris.gfx.api.GpuBuffer;
import com.comedymonkey.aetheris.memory.MemoryBudget;
import com.comedymonkey.aetheris.shader.GlslPreprocessor;
import com.comedymonkey.aetheris.testing.FakeDevice;

/**
 * What the far lamps cost (docs/phases/16-far-lamps.md): building their grid on the CPU for a street, a town and a world of
 * scattered torches, with the memory the grid takes; and, counted from the grid itself and lib/lighting.glsl's own
 * decisions, how many texels the lighting pass reads at each pixel of the owner's street seen from its west end at
 * 3840 x 2160, and how many far lamps it lights each with. It asserts nothing, so it is left out of the normal run. From
 * Git Bash:
 * <pre>
 * AETHERIS_MEASURE=1 ./gradlew test --tests "com.comedymonkey.aetheris.terrain.FarLampsMeasurements"
 * </pre>
 */
@EnabledIfEnvironmentVariable(named = "AETHERIS_MEASURE", matches = "1")
class FarLampsMeasurements {
	private static final double STREET_WEST = -175, STREET_EAST = -45, STREET_Y = 230.5, STREET_Z = 520;

	/** Lamps as FarLamps gathers them: a street of {@code street} lamps and its Veil lights, and {@code scattered} torches over 512 blocks square. */
	private static FarLamps.Input lamps(int street, boolean veil, int scattered, long seed) {
		Random random = new Random(seed);
		int count = street * (veil ? 2 : 1) + scattered;
		double[] l = new double[count * FarLamps.NUMBERS];
		int[] added = new int[count];
		int n = 0;
		for (int i = 0; i < street; i++) {
			int side = street / 2, along = i % side;
			double x = STREET_WEST + 0.5 + along * (STREET_EAST - STREET_WEST) / (side - 1), z = STREET_Z + (i < side ? -3.5 : 3.5);
			put(l, n, x, STREET_Y + 3, z, 15, 1, 1, 1, 0);
			added[n++] = -1;
			if (veil) {
				put(l, n, x, STREET_Y + 2.7, z, 9.25, 0.4, 0.5, 0.9 + 8 * 128, 15);
				added[n++] = -1;
			}
		}
		for (int i = 0; i < scattered; i++) {
			put(l, n, Math.floor(random.nextDouble() * 512 - 256) + 0.5, 200 + random.nextInt(60) + 0.5, Math.floor(random.nextDouble() * 512 + 264) + 0.5, 14, 1, 1, 1, 0);
			added[n++] = -1;
		}
		return new FarLamps.Input(l, added, n, new double[0], 0, new float[0], seed);
	}

	private static void put(double[] l, int i, double x, double y, double z, double reach, double r, double g, double b, double pair) {
		int at = i * FarLamps.NUMBERS;
		l[at] = x;
		l[at + 1] = y;
		l[at + 2] = z;
		l[at + 3] = reach;
		l[at + 4] = r;
		l[at + 5] = g;
		l[at + 6] = b;
		l[at + 7] = pair;
	}

	@Test
	void buildingTheGrid() {
		Object[][] scenes = {{"the street of 150 lamps", 150, false, 0}, {"the street with its 150 Veil lights", 150, true, 0}, {"the street and 1000 torches about it", 150, true, 1000},
			{"the street and 2500 torches", 150, true, 2500}, {"4000 torches scattered", 0, false, 4000}};
		for (Object[] scene : scenes) {
			FarLamps.Input input = lamps((int) scene[1], (boolean) scene[2], (int) scene[3], 7);
			double best = Double.MAX_VALUE;
			FarLamps.Built built = null;
			for (int trial = 0; trial < 15; trial++) {
				long began = System.nanoTime();
				built = FarLamps.build(input);
				best = Math.min(best, (System.nanoTime() - began) / 1.0e6);
			}
			System.out.printf(java.util.Locale.ROOT, "%s: %d lights, built in %.2f ms (best of 15); %d bricks reached of %d, %d with cells, %d lists; grid %d KB, lamps %d KB%n",
				scene[0], input.count, best, built.bricksReached, built.bricksX * built.bricksY * built.bricksZ, built.bricksCelled, built.lists,
				built.grid.capacity() / 1024, built.lamps.capacity() / 1024);
		}
	}

	@Test
	void theLightingPassesReadsDownTheStreet() {
		FakeDevice fake = new FakeDevice(new MemoryBudget(1L << 31));
		ByteBuffer[] uniforms = {null};
		int block = TerrainRenderer.FAR_LAMPS_AT + FarLamps.UNIFORM_BYTES;
		GfxDevice device = (GfxDevice) Proxy.newProxyInstance(GfxDevice.class.getClassLoader(), new Class<?>[] {GfxDevice.class}, (proxy, method, arguments) -> {
			if (method.getName().equals("writeBuffer") && "terrain/frame uniforms".equals(((GpuBuffer) arguments[0]).label()) && (long) arguments[1] == 0) {
				ByteBuffer data = (ByteBuffer) arguments[2];
				uniforms[0] = ByteBuffer.allocateDirect(block).order(ByteOrder.nativeOrder());
				uniforms[0].put(0, data, data.position(), data.remaining());
			}
			try {
				return method.invoke(fake, arguments);
			} catch (InvocationTargetException e) {
				throw e.getCause();
			}
		});
		GlslPreprocessor.SourceLoader shaders = path -> Optional.of("#version 460 core\nvoid main() {}\n");
		for (boolean veil : new boolean[] {false, true})
			for (double x : new double[] {STREET_WEST - 5, -110})
				try (TerrainStreamer streamer = new TerrainStreamer(device, section -> TerrainStreamer.Source.Snapshot.EMPTY);
					TerrainRenderer renderer = new TerrainRenderer(device, streamer, shaders)) {
					renderer.setFarLampsExecutor(Runnable::run);
					FarLamps.Input street = lamps(150, false, 0, 1);
					double[] extra = new double[150 * 7];
					for (int i = 0; i < 150; i++)
						System.arraycopy(street.lamps, i * FarLamps.NUMBERS, extra, i * 7, 7);
					renderer.setExtraLights(extra);
					if (veil) {
						double[] added = new double[150 * AddedLights.NUMBERS];
						for (int i = 0; i < 150; i++)
							AddedLights.point(added, i * AddedLights.NUMBERS, extra[i * 7], extra[i * 7 + 1] - 0.3, extra[i * 7 + 2], 9.25, 0.4, 0.5, 0.9, true, false);
						renderer.setAddedLights(added);
					}
					TestSettings.set(renderer, "lampDistance", 256);
					double y = STREET_Y + 1.6, z = STREET_Z;
					Matrix4f viewProjection = new Matrix4f().setPerspective((float) Math.toRadians(70), 16f / 9f, 0.05f, 512).lookAlong(1, -0.05f, 0, 0, 1, 0);
					TerrainRenderer.View view = new TerrainRenderer.View(viewProjection, x, y, z, 320, 180, 1, 2, 3, 4, 0.5f, 0.6f, 0.7f, 1, 100, 200, false, false, 0, 1, 0, 0,
						0, 0, 0, 0.4f, 0.6f, 1, 0, 1, 0, 0, 1, 0, 0, 0, 0, Float.NaN, 0, 0.4f, 0);
					for (int frame = 0; frame < 3; frame++) {
						renderer.beginFrame();
						renderer.draw(TerrainRenderer.Pass.OPAQUE, view);
					}
					count(renderer, uniforms[0], viewProjection, x, y, z, (veil ? "with Veil lights, " : "") + "camera at " + x);
				}
	}

	/** Casts a line of sight from every eighth pixel each way of 3840 x 2160 at the street (its floor and the house fronts on either side) and counts. */
	private static void count(TerrainRenderer renderer, ByteBuffer u, Matrix4f viewProjection, double cameraX, double cameraY, double cameraZ, String what) {
		FarLamps.Built built = renderer.farLamps().built();
		ByteBuffer lamps = renderer.farLamps().lampBytes();
		int far = TerrainRenderer.FAR_LAMPS_AT;
		double allNear = u.getFloat(far + 60);
		double gx = u.getFloat(far + 48), gy = u.getFloat(far + 52), gz = u.getFloat(far + 56);
		double cornerX = u.getFloat(2848), cornerY = u.getFloat(2852), cornerZ = u.getFloat(2856);
		boolean grid = u.getFloat(2860) > 0.5;
		Matrix4f inverse = new Matrix4f(viewProjection).invert();
		long pixels = 0, surface = 0, looked = 0, reads = 0, evaluated = 0;
		long[] byLit = new long[17];
		long[] readsByLit = new long[17];
		for (int py = 4; py < 2160; py += 8)
			for (int px = 4; px < 3840; px += 8) {
				pixels++;
				Vector4f far4 = inverse.transform(new Vector4f(px / 1920f - 1, py / 1080f - 1, 1, 1));
				Vector3f way = new Vector3f(far4.x / far4.w, far4.y / far4.w, far4.z / far4.w).normalize();
				// the street's floor (y 230) and house fronts (z 514 and 526, up to y 245), from x -200 to -20
				double t = Double.MAX_VALUE;
				if (way.y < 0)
					t = Math.min(t, (STREET_Y - 0.5 - cameraY) / way.y);
				for (double wall : new double[] {STREET_Z - 6, STREET_Z + 6})
					if (way.z != 0) {
						double tw = (wall - cameraZ) / way.z;
						if (tw > 0 && cameraY + way.y * tw < STREET_Y + 15)
							t = Math.min(t, tw);
					}
				double hx = cameraX + way.x * t;
				if (t == Double.MAX_VALUE || hx < -200 || hx > -20)
					continue;
				surface++;
				double rx = way.x * t, ry = way.y * t, rz = way.z * t;
				int cx = (int) Math.floor((rx - cornerX) / 4), cy = (int) Math.floor((ry - cornerY) / 4), cz = (int) Math.floor((rz - cornerZ) / 4);
				boolean inNearGrid = grid && cx >= 0 && cy >= 0 && cz >= 0 && cx < 32 && cy < 16 && cz < 32;
				int pixelReads = 0, lit = 0;
				double dg = Math.sqrt((rx - gx) * (rx - gx) + (ry - gy) * (ry - gy) + (rz - gz) * (rz - gz));
				if (!(inNearGrid && dg < allNear) && built != null && built.count > 0) {
					looked++;
					double wx = cameraX + rx, wy = cameraY + ry, wz = cameraZ + rz;
					double lx = wx - built.cornerX, ly = wy - built.cornerY, lz = wz - built.cornerZ;
					int bx = (int) Math.floor(lx / 16), by = (int) Math.floor(ly / 16), bz = (int) Math.floor(lz / 16);
					if (bx >= 0 && by >= 0 && bz >= 0 && bx < built.bricksX && by < built.bricksY && bz < built.bricksZ) {
						int b = (bz * built.bricksY + by) * built.bricksX + bx;
						pixelReads++;
						float word = built.grid.getFloat(b * 4);
						int entry = -1;
						if (word > 0.5)
							entry = (int) (word + 0.5f) - 1;
						else if (word < -0.5) {
							int c = ((int) (-word + 0.5f) - 1) * 64 + ((Math.max(0, Math.min(3, (int) Math.floor(lz / 4) - bz * 4))) * 4
								+ Math.max(0, Math.min(3, (int) Math.floor(ly / 4) - by * 4))) * 4 + Math.max(0, Math.min(3, (int) Math.floor(lx / 4) - bx * 4));
							pixelReads++;
							entry = (int) (built.grid.getFloat((built.cellsStart * 4 + c) * 4) + 0.5f);
						}
						if (entry >= 0) {
							int count = entry & 15, start = built.listsStart + (entry >> 4);
							for (int k = 0; k < count; k++) {
								// (a list texel is read once for each four places)
								if ((k & 3) == 0)
									pixelReads++;
								int id = (int) (built.grid.getFloat(((start + (k >> 2)) * 4 + (k & 3)) * 4) + 0.5f) - 1;
								if (id < 0) {
									if (inNearGrid)
										break;
									continue;
								}
								pixelReads++;
								float reach = lamps.getFloat(id * 32 + 12);
								if (reach < 0 && inNearGrid)
									continue;
								double ex = built.cornerX + lamps.getFloat(id * 32) - wx, ey = built.cornerY + lamps.getFloat(id * 32 + 4) - wy,
									ez = built.cornerZ + lamps.getFloat(id * 32 + 8) - wz;
								if (Math.sqrt(ex * ex + ey * ey + ez * ez) >= Math.abs(reach))
									continue;
								pixelReads++;
								lit++;
							}
						}
					}
				}
				reads += pixelReads;
				evaluated += lit;
				byLit[Math.min(lit, 16)]++;
				readsByLit[Math.min(lit, 16)] += pixelReads;
			}
		StringBuilder spread = new StringBuilder();
		for (int lit = 0; lit <= 16; lit++)
			if (byLit[lit] > 0)
				spread.append(String.format(java.util.Locale.ROOT, " %d far lamps: %.1f%% of the street's pixels, %.1f reads;", lit, 100.0 * byLit[lit] / surface,
					(double) readsByLit[lit] / byLit[lit]));
		System.out.printf(java.util.Locale.ROOT,
			"%s: %d lights among the 63, %d far within the distance, the edge at %.1f, none far within %.1f; street %.1f%% of the screen, far lamps looked for at %.1f%% of it; reads a street pixel %.2f, far lamps lit a street pixel %.2f;%s%n",
			what, renderer.lightsInUse(), renderer.farLamps().farInRange(), u.getFloat(far + 8), allNear, 100.0 * surface / pixels, 100.0 * looked / surface,
			(double) reads / surface, (double) evaluated / surface, spread);
	}
}
