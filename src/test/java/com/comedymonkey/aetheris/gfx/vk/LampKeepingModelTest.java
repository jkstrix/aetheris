package com.comedymonkey.aetheris.gfx.vk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.mesh.TerrainVertex;
import com.comedymonkey.aetheris.scene.SectionKey;

/**
 * The lamps kept (gfx.vk.LampKeeping; docs/phases/15-the-lamps-rays.md), played on the CPU: the arithmetic the shaders
 * have (a lamp's picture's faces and texels, the sphere's end, the blocks a quad marks and the walk that proves a stretch
 * clear), and the bookkeeping that says which sections' bits and which lamps' pictures can be believed. Above all: a
 * stretch the grid says is clear meets no quad, over random scenes of blocks, slabs, posts, plants, model boxes reaching
 * out of their blocks and creatures' turned quads, the terrain's places packed as the mesher packs them.
 */
class LampKeepingModelTest {
	// ---- the picture's faces

	@Test
	void everyWayFallsInOneTexelOfOneFaceAndATexelsMiddleLooksBackIntoItself() {
		Random random = new Random(7);
		for (int n = 0; n < 200_000; n++) {
			float x = (float) random.nextGaussian(), y = (float) random.nextGaussian(), z = (float) random.nextGaussian();
			if (x * x + y * y + z * z < 1.0e-6f)
				continue;
			int face = LampKeeping.faceOf(x, y, z);
			float[] across = LampKeeping.acrossOf(x, y, z);
			assertTrue(face >= 0 && face < 6);
			assertTrue(Math.abs(across[0]) <= 1.0001f && Math.abs(across[1]) <= 1.0001f, "on its face");
		}
		for (int face = 0; face < 6; face++)
			for (int j = 0; j < LampKeeping.NEAR_SIZE; j++)
				for (int i = 0; i < LampKeeping.NEAR_SIZE; i++) {
					float[] way = LampKeeping.wayOf(face, i, j);
					assertEquals(1, way[0] * way[0] + way[1] * way[1] + way[2] * way[2], 1.0e-5);
					assertEquals(face, LampKeeping.faceOf(way[0], way[1], way[2]));
					float[] across = LampKeeping.acrossOf(way[0], way[1], way[2]);
					// (the shader's lookup: at = (across / 2 + 1/2) * size - 1/2, the texel's middle at a whole number)
					assertEquals(i, (across[0] * 0.5f + 0.5f) * LampKeeping.NEAR_SIZE - 0.5f, 1.0e-3);
					assertEquals(j, (across[1] * 0.5f + 0.5f) * LampKeeping.NEAR_SIZE - 0.5f, 1.0e-3);
				}
	}

	@Test
	void aRayFromWithinTheBallLeavesTheSphereWhereNearEndSays() {
		Random random = new Random(11);
		float[] centre = {3.25f, -1.5f, 7.75f};
		for (int n = 0; n < 50_000; n++) {
			float[] from = new float[3], way = randomWay(random);
			for (int k = 0; k < 3; k++)
				from[k] = centre[k] + (random.nextFloat() - 0.5f) * 0.07f;
			float t = LampKeeping.nearEnd(from, way, centre);
			double dx = from[0] + way[0] * t - centre[0], dy = from[1] + way[1] * t - centre[1], dz = from[2] + way[2] * t - centre[2];
			assertEquals(LampKeeping.NEAR_REACH, Math.sqrt(dx * dx + dy * dy + dz * dz), 1.0e-4);
			assertTrue(t > LampKeeping.NEAR_REACH - 0.07f && t < LampKeeping.NEAR_REACH + 0.07f);
			// and further than the lamp's own block reaches along it from the ray's place on the ball (clear), whichever
			// way: the stretch where the lamps' own rules hold is all within the sphere, answered by the picture
			float clear = 0.49f / Math.max(Math.abs(way[0]), Math.max(Math.abs(way[1]), Math.abs(way[2])));
			assertTrue(t > clear, "the sphere holds the lamp's own block from anywhere on the ball");
		}
		// (the own block's farthest corner from the lamp's middle, from the ball's farthest place: within the sphere)
		assertTrue(Math.sqrt(3) * (0.49 + 0.035) < LampKeeping.NEAR_REACH);
		// a picture's texel is no wider at the sphere's edge than a fifth of the ball's spread
		assertTrue(LampKeeping.NEAR_REACH * 2.0 / LampKeeping.NEAR_SIZE < 0.07 / 4.5);
		// and a pixel answered by the picture is beyond where the picture's second share's rays meet
		assertTrue(LampKeeping.NEAR_MEET <= LampKeeping.NEAR_REACH + 0.05f + 1.0e-6f);
		for (int n = 0; n < 0; n++) {
		}
	}

	// ---- the grid's proof

	/** A quad of the scene: its corners, and whether the terrain's packing moved them (only for telling, not used). */
	record Quad(double[][] corners) {}

	/** A scene: quads in blocks from the window's first block, and the blocks they mark. */
	static final class Scene {
		final List<Quad> quads = new ArrayList<>();
		final Set<Long> marked = new HashSet<>();
		final java.util.Map<Long, List<Integer>> byBlock = new java.util.HashMap<>();

		void add(double[][] corners) {
			int index = quads.size();
			quads.add(new Quad(corners));
			float[][] kept = new float[4][3];
			for (int k = 0; k < 4; k++)
				for (int a = 0; a < 3; a++)
					kept[k][a] = (float) corners[k][a];
			int most = LampKeeping.WINDOW * 16 - 1;
			LampKeeping.markQuad(kept, new int[] {0, 0, 0}, new int[] {most, most, most}, (x, y, z) -> marked.add(key(x, y, z)));
			// (for finding a stretch's quads quickly: every block the quad's box touches, a block wider)
			double[] low = {1e9, 1e9, 1e9}, high = {-1e9, -1e9, -1e9};
			for (double[] c : corners)
				for (int a = 0; a < 3; a++) {
					low[a] = Math.min(low[a], c[a]);
					high[a] = Math.max(high[a], c[a]);
				}
			for (int x = (int) Math.floor(low[0]) - 1; x <= (int) Math.floor(high[0]) + 1; x++)
				for (int y = (int) Math.floor(low[1]) - 1; y <= (int) Math.floor(high[1]) + 1; y++)
					for (int z = (int) Math.floor(low[2]) - 1; z <= (int) Math.floor(high[2]) + 1; z++)
						byBlock.computeIfAbsent(key(x, y, z), unused -> new ArrayList<>()).add(index);
		}

		static long key(int x, int y, int z) {
			return SectionKey.pack(x, y, z);
		}

		boolean proven(float[] begin, float[] end) {
			return LampKeeping.provenClear(begin, end, (x, y, z) -> !marked.contains(key(x, y, z)));
		}

		/**
		 * The nearest quad a ray from {@code from} going {@code way} (length 1) meets within {@code reach}, either side of it:
		 * {x, y, z, distance, normal x, y, z} (the normal as the quad is wound), or null for none.
		 */
		double[] firstHit(double[] from, double[] way, double reach) {
			double best = reach;
			double[] found = null;
			for (double t = 0; t < reach && found == null; t += 0.25) {
				Set<Integer> near = new HashSet<>();
				for (double s = t; s <= Math.min(t + 1.0, reach); s += 0.25) {
					List<Integer> here = byBlock.get(key((int) Math.floor(from[0] + way[0] * s), (int) Math.floor(from[1] + way[1] * s), (int) Math.floor(from[2] + way[2] * s)));
					if (here != null)
						near.addAll(here);
				}
				double[] end = {from[0] + way[0] * reach, from[1] + way[1] * reach, from[2] + way[2] * reach};
				for (int index : near) {
					double[][] c = quads.get(index).corners();
					for (int tri = 0; tri < 2; tri++) {
						double[] b = tri == 0 ? c[1] : c[2], d = tri == 0 ? c[2] : c[3];
						double hit = segmentHitAt(from, end, c[0], b, d) * reach;
						if (hit >= 0 && hit < best) {
							best = hit;
							double[] n = cross(new double[] {c[1][0] - c[0][0], c[1][1] - c[0][1], c[1][2] - c[0][2]},
								new double[] {c[2][0] - c[0][0], c[2][1] - c[0][1], c[2][2] - c[0][2]});
							double l = Math.sqrt(dot(n, n));
							found = new double[] {0, 0, 0, hit, n[0] / l, n[1] / l, n[2] / l};
						}
					}
				}
			}
			if (found == null)
				return null;
			for (int a = 0; a < 3; a++)
				found[a] = from[a] + way[a] * found[3];
			return found;
		}

		/** Whether the stretch meets any quad (either side of it, edges counting), exactly. */
		boolean meets(double[] p0, double[] p1) {
			Set<Integer> near = new HashSet<>();
			int steps = (int) Math.ceil(Math.max(Math.abs(p1[0] - p0[0]), Math.max(Math.abs(p1[1] - p0[1]), Math.abs(p1[2] - p0[2]))) * 4) + 1;
			for (int s = 0; s <= steps; s++) {
				double t = s / (double) steps;
				List<Integer> here = byBlock.get(key((int) Math.floor(p0[0] + (p1[0] - p0[0]) * t), (int) Math.floor(p0[1] + (p1[1] - p0[1]) * t),
					(int) Math.floor(p0[2] + (p1[2] - p0[2]) * t)));
				if (here != null)
					near.addAll(here);
			}
			for (int index : near) {
				double[][] c = quads.get(index).corners();
				if (segmentMeetsTriangle(p0, p1, c[0], c[1], c[2]) || segmentMeetsTriangle(p0, p1, c[0], c[2], c[3]))
					return true;
			}
			return false;
		}
	}

	/** Möller and Trumbore's test, either side, edges counting (a hair wider), for a stretch from p0 to p1. */
	static boolean segmentMeetsTriangle(double[] p0, double[] p1, double[] a, double[] b, double[] c) {
		double[] d = {p1[0] - p0[0], p1[1] - p0[1], p1[2] - p0[2]};
		double[] e1 = {b[0] - a[0], b[1] - a[1], b[2] - a[2]}, e2 = {c[0] - a[0], c[1] - a[1], c[2] - a[2]};
		double[] h = cross(d, e2);
		double det = dot(e1, h);
		if (Math.abs(det) < 1.0e-14)
			return false;
		double inv = 1 / det;
		double[] s = {p0[0] - a[0], p0[1] - a[1], p0[2] - a[2]};
		double u = dot(s, h) * inv;
		if (u < -1.0e-9 || u > 1 + 1.0e-9)
			return false;
		double[] q = cross(s, e1);
		double v = dot(d, q) * inv;
		if (v < -1.0e-9 || u + v > 1 + 1.0e-9)
			return false;
		double t = dot(e2, q) * inv;
		return t >= -1.0e-9 && t <= 1 + 1.0e-9;
	}

	/** Where along a stretch from p0 to p1 (0 to 1) it meets a triangle, either side; less than nothing where it does not. */
	static double segmentHitAt(double[] p0, double[] p1, double[] a, double[] b, double[] c) {
		double[] d = {p1[0] - p0[0], p1[1] - p0[1], p1[2] - p0[2]};
		double[] e1 = {b[0] - a[0], b[1] - a[1], b[2] - a[2]}, e2 = {c[0] - a[0], c[1] - a[1], c[2] - a[2]};
		double[] h = cross(d, e2);
		double det = dot(e1, h);
		if (Math.abs(det) < 1.0e-14)
			return -1;
		double inv = 1 / det;
		double[] s = {p0[0] - a[0], p0[1] - a[1], p0[2] - a[2]};
		double u = dot(s, h) * inv;
		if (u < 0 || u > 1)
			return -1;
		double[] q = cross(s, e1);
		double v = dot(d, q) * inv;
		if (v < 0 || u + v > 1)
			return -1;
		double t = dot(e2, q) * inv;
		return t >= 0 && t <= 1 ? t : -1;
	}

	static double[] cross(double[] a, double[] b) {
		return new double[] {a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0]};
	}

	static double dot(double[] a, double[] b) {
		return a[0] * b[0] + a[1] * b[1] + a[2] * b[2];
	}

	/** A place as the terrain's vertices pack it (mesh.TerrainVertex: sixteen bits over -2 to 18 blocks of its section). */
	static double packed(double place, int sectionOrigin) {
		float local = (float) (place - sectionOrigin);
		short kept = TerrainVertex.packPosition(local);
		return sectionOrigin + TerrainVertex.unpackPosition(kept);
	}

	/** The six faces of a box, wound outwards (counter-clockwise seen from outside), as the game draws a model's elements. */
	static List<double[][]> boxFaces(double x0, double y0, double z0, double x1, double y1, double z1, boolean[] skip) {
		List<double[][]> faces = new ArrayList<>();
		double[][][] all = {
			{{x1, y0, z0}, {x1, y1, z0}, {x1, y1, z1}, {x1, y0, z1}}, // +x
			{{x0, y0, z0}, {x0, y0, z1}, {x0, y1, z1}, {x0, y1, z0}}, // -x
			{{x0, y1, z0}, {x0, y1, z1}, {x1, y1, z1}, {x1, y1, z0}}, // +y
			{{x0, y0, z0}, {x1, y0, z0}, {x1, y0, z1}, {x0, y0, z1}}, // -y
			{{x0, y0, z1}, {x1, y0, z1}, {x1, y1, z1}, {x0, y1, z1}}, // +z
			{{x0, y0, z0}, {x0, y1, z0}, {x1, y1, z0}, {x1, y0, z0}}, // -z
		};
		for (int f = 0; f < 6; f++)
			if (skip == null || !skip[f])
				faces.add(all[f]);
		return faces;
	}

	/** Each face's corners packed as the terrain's are, for the section the block at (bx, by, bz) is in. */
	static void addTerrain(Scene scene, List<double[][]> faces, int bx, int by, int bz) {
		int sx = Math.floorDiv(bx, 16) * 16, sy = Math.floorDiv(by, 16) * 16, sz = Math.floorDiv(bz, 16) * 16;
		for (double[][] face : faces) {
			double[][] kept = new double[4][];
			for (int k = 0; k < 4; k++)
				kept[k] = new double[] {packed(face[k][0], sx), packed(face[k][1], sy), packed(face[k][2], sz)};
			scene.add(kept);
		}
	}

	/** A random scene in blocks 16 to 48 of each axis of the window (two sections each way, away from its edge). */
	static Scene randomScene(Random random, double fill) {
		Scene scene = new Scene();
		int from = 16, to = 48;
		int[][][] kind = new int[to - from][to - from][to - from];
		for (int x = 0; x < to - from; x++)
			for (int y = 0; y < to - from; y++)
				for (int z = 0; z < to - from; z++) {
					double roll = random.nextDouble();
					// Ground below a quarter of the way up (with caves in it), things standing on it (plants, posts, slabs,
					// model boxes), and over it a few blocks and things in the air; more of everything the fuller the scene.
					double[] odds = y < 8 ? new double[] {0.8, 0.02, 0.02, 0.01, 0.01}
						: y == 8 ? new double[] {0.04 * fill, 0.03 * fill, 0.02 * fill, 0.08 * fill, 0.04 * fill}
						: new double[] {0.02 * fill, 0.003 * fill, 0.004 * fill, 0.002 * fill, 0.008 * fill};
					int chosen = 0;
					double sum = 0;
					for (int k = 0; k < 5 && chosen == 0; k++) {
						sum += odds[k];
						if (roll < sum)
							chosen = k + 1;
					}
					kind[x][y][z] = chosen;
				}
		for (int x = 0; x < to - from; x++)
			for (int y = 0; y < to - from; y++)
				for (int z = 0; z < to - from; z++) {
					int bx = x + from, by = y + from, bz = z + from;
					switch (kind[x][y][z]) {
						case 1 -> {
							// a full block: only its faces beside a block that is not full, as the mesher draws them
							boolean[] skip = new boolean[6];
							int[][] beside = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};
							for (int f = 0; f < 6; f++) {
								int nx = x + beside[f][0], ny = y + beside[f][1], nz = z + beside[f][2];
								skip[f] = nx >= 0 && ny >= 0 && nz >= 0 && nx < to - from && ny < to - from && nz < to - from && kind[nx][ny][nz] == 1;
							}
							addTerrain(scene, boxFaces(bx, by, bz, bx + 1, by + 1, bz + 1, skip), bx, by, bz);
						}
						case 2 -> addTerrain(scene, boxFaces(bx, by, bz, bx + 1, by + 0.5, bz + 1, null), bx, by, bz);
						case 3 -> addTerrain(scene, boxFaces(bx + 6 / 16.0, by, bz + 6 / 16.0, bx + 10 / 16.0, by + 1, bz + 10 / 16.0, null), bx, by, bz);
						case 4 -> {
							// a plant: two quads crossing the block, each drawn both ways
							double[][] one = {{bx, by, bz}, {bx + 1, by, bz + 1}, {bx + 1, by + 1, bz + 1}, {bx, by + 1, bz}};
							double[][] two = {{bx + 1, by, bz}, {bx, by, bz + 1}, {bx, by + 1, bz + 1}, {bx + 1, by + 1, bz}};
							List<double[][]> faces = new ArrayList<>(List.of(one, two));
							faces.add(new double[][] {one[0], one[3], one[2], one[1]});
							faces.add(new double[][] {two[0], two[3], two[2], two[1]});
							addTerrain(scene, faces, bx, by, bz);
						}
						case 5 -> {
							// a model's element, anywhere from a quarter block outside its block to a quarter beyond, a sixteenth
							// at least each way, its corners on the model's sixteenths
							double[] a = new double[3], b = new double[3];
							for (int k = 0; k < 3; k++) {
								int p = random.nextInt(24) - 4, q = p + 1 + random.nextInt(Math.max(1, 20 - p));
								a[k] = p / 16.0;
								b[k] = Math.min(q, 20) / 16.0;
							}
							addTerrain(scene, boxFaces(bx + a[0], by + a[1], bz + a[2], bx + b[0], by + b[1], bz + b[2], null), bx, by, bz);
						}
						default -> {
						}
					}
				}
		// creatures and block entities: turned boxes anywhere above the ground, their corners as given (not packed)
		for (int n = 0; n < (int) (60 * fill); n++) {
			double cx = from + 2 + random.nextDouble() * (to - from - 4), cy = from + 8 + random.nextDouble() * 16, cz = from + 2 + random.nextDouble() * (to - from - 4);
			double sx = 0.05 + random.nextDouble() * 0.8, sy = 0.05 + random.nextDouble() * 1.5, sz = 0.05 + random.nextDouble() * 0.8;
			double turn = random.nextDouble() * Math.PI * 2, tilt = random.nextDouble() * 0.6;
			for (double[][] face : boxFaces(-sx, -sy, -sz, sx, sy, sz, null)) {
				double[][] turned = new double[4][];
				for (int k = 0; k < 4; k++) {
					double x = face[k][0], y = face[k][1], z = face[k][2];
					double x1 = x * Math.cos(turn) - z * Math.sin(turn), z1 = x * Math.sin(turn) + z * Math.cos(turn);
					double y2 = y * Math.cos(tilt) - z1 * Math.sin(tilt), z2 = y * Math.sin(tilt) + z1 * Math.cos(tilt);
					turned[k] = new double[] {cx + x1, cy + y2, cz + z2};
				}
				scene.add(turned);
			}
		}
		return scene;
	}

	static float[] randomWay(Random random) {
		float x, y, z, l;
		do {
			x = (float) random.nextGaussian();
			y = (float) random.nextGaussian();
			z = (float) random.nextGaussian();
			l = (float) Math.sqrt(x * x + y * y + z * z);
		} while (l < 1.0e-4f);
		return new float[] {x / l, y / l, z / l};
	}

	/**
	 * A lamp's ray as the tracer forms it. A camera somewhere in the air of the scene looks a random way; the place is the
	 * first quad that way (what the G-buffer holds), and the ray's start is that place lifted off its surface as
	 * trace/depth.comp lifts it: a hundredth of a block along the surface's normal turned to the camera, and back towards
	 * the camera by 0.004 and 0.0015 of its distance. From a lamp up to fifteen blocks off on the lit side, the ray's place
	 * on the ball chosen at random: its stretch from where it leaves the lamp's sphere to five hundredths short of the
	 * start. Null where the camera sees nothing near, or the lamp is too near for a stretch beyond its sphere.
	 */
	static float[][] lampStretch(Random random, Scene scene) {
		double[] eye = {17 + random.nextDouble() * 30, 25 + random.nextDouble() * 20, 17 + random.nextDouble() * 30};
		float[] look = randomWay(random);
		double[] hit = scene.firstHit(eye, new double[] {look[0], look[1], look[2]}, 40);
		if (hit == null)
			return null;
		double distance = hit[3];
		double[] place = {eye[0] + look[0] * distance, eye[1] + look[1] * distance, eye[2] + look[2] * distance};
		double[] normal = {hit[4], hit[5], hit[6]};
		if (dot(normal, new double[] {look[0], look[1], look[2]}) > 0)
			for (int a = 0; a < 3; a++)
				normal[a] = -normal[a];
		double[] start = new double[3];
		for (int a = 0; a < 3; a++)
			start[a] = place[a] + normal[a] * 0.01 - look[a] * (0.004 + distance * 0.0015);
		float[] toLamp = randomWay(random);
		if (dot(new double[] {toLamp[0], toLamp[1], toLamp[2]}, normal) < 0)
			for (int a = 0; a < 3; a++)
				toLamp[a] = -toLamp[a];
		double away = 1.5 + random.nextDouble() * 13.5;
		float[] centre = new float[3], from = new float[3];
		for (int a = 0; a < 3; a++) {
			centre[a] = (float) (start[a] + toLamp[a] * away);
			from[a] = centre[a] + (random.nextFloat() - 0.5f) * 0.07f;
		}
		float[] way = new float[3];
		float far = 0;
		for (int a = 0; a < 3; a++) {
			way[a] = (float) start[a] - from[a];
			far += way[a] * way[a];
		}
		far = (float) Math.sqrt(far);
		for (int a = 0; a < 3; a++)
			way[a] /= far;
		float near = LampKeeping.nearEnd(from, way, centre), reach = far - 0.05f;
		if (reach <= near + 0.05f)
			return null;
		float[] begin = new float[3], end = new float[3];
		for (int a = 0; a < 3; a++) {
			begin[a] = from[a] + way[a] * near;
			end[a] = from[a] + way[a] * reach;
		}
		return new float[][] {begin, end};
	}

	@Test
	void aStretchTheGridSaysIsClearMeetsNoQuadAsTheTracerFormsALampsRay() {
		Random random = new Random(2026_11_30L);
		int proven = 0, met = 0, asked = 0;
		for (int sceneNumber = 0; sceneNumber < 6; sceneNumber++) {
			Scene scene = randomScene(random, sceneNumber / 5.0);
			for (int n = 0; n < 20_000; n++) {
				float[][] stretch = lampStretch(random, scene);
				if (stretch == null)
					continue;
				asked++;
				double[] p0 = {stretch[0][0], stretch[0][1], stretch[0][2]}, p1 = {stretch[1][0], stretch[1][1], stretch[1][2]};
				boolean meets = scene.meets(p0, p1);
				boolean clear = scene.proven(stretch[0], stretch[1]);
				if (meets)
					met++;
				if (clear)
					proven++;
				assertFalse(meets && clear, "proven clear, but the ray meets a quad: " + java.util.Arrays.toString(p0) + " to " + java.util.Arrays.toString(p1));
			}
		}
		System.out.printf("lamps' stretches: %d asked, %d meet something, %d proven clear (%.0f%% of those that meet nothing)%n", asked, met, proven,
			100.0 * proven / Math.max(asked - met, 1));
		assertTrue(proven > (asked - met) / 3, "most stretches that meet nothing are proven so in these scenes");
	}

	/**
	 * Where the walk says a stretch is clear until (clearUntil: where it comes into the first block it cannot say is empty),
	 * nothing is met before that, less the hundredth of a block the query is begun before it (open item RT28: a lamp's ray
	 * not proven clear is asked from there, not from the sphere's edge). Over the lamps' rays as the tracer forms them in
	 * random scenes: the query from there meets what the query from the sphere's edge meets.
	 */
	@Test
	void aStretchMeetsNothingBeforeWhereTheWalkSaysItIsClearUntilSoTheQueryFromThereMeetsWhatTheWholeMeets() {
		Random random = new Random(2028);
		int asked = 0, shortened = 0, met = 0;
		double before = 0, after = 0;
		for (int sceneNumber = 0; sceneNumber < 5; sceneNumber++) {
			Scene scene = randomScene(random, sceneNumber / 4.0);
			for (int n = 0; n < 15_000; n++) {
				float[][] stretch = lampStretch(random, scene);
				if (stretch == null)
					continue;
				float until = LampKeeping.clearUntil(stretch[0], stretch[1], (x, y, z) -> !scene.marked.contains(Scene.key(x, y, z)));
				if (until >= 1)
					continue;
				asked++;
				double[] p0 = {stretch[0][0], stretch[0][1], stretch[0][2]}, p1 = {stretch[1][0], stretch[1][1], stretch[1][2]};
				double length = Math.sqrt((p1[0] - p0[0]) * (p1[0] - p0[0]) + (p1[1] - p0[1]) * (p1[1] - p0[1]) + (p1[2] - p0[2]) * (p1[2] - p0[2]));
				double from = Math.max(until * length - 0.01, 0);
				double[] start = new double[3];
				for (int a = 0; a < 3; a++)
					start[a] = p0[a] + (p1[a] - p0[a]) * from / length;
				boolean whole = scene.meets(p0, p1), shorter = scene.meets(start, p1);
				assertTrue(whole == shorter, "the query from where the walk says met " + shorter + ", the whole " + whole + ": " + java.util.Arrays.toString(p0) + " to "
					+ java.util.Arrays.toString(p1) + ", from " + from);
				met += whole ? 1 : 0;
				shortened += from > 0 ? 1 : 0;
				before += length;
				after += length - from;
			}
		}
		System.out.printf(java.util.Locale.ROOT, "lamps' stretches not proven clear: %d, %d of them asked from further on; the queries' stretches %.2f blocks long on average, "
			+ "%.2f from where the walk says (%d meet something)%n", asked, shortened, before / Math.max(asked, 1), after / Math.max(asked, 1), met);
		assertTrue(asked > 1000 && shortened > asked / 4);
	}

	/**
	 * Stretches from anywhere to anywhere: none the grid says is clear meets a quad, but where the stretch ends within a
	 * hair (EDGE) of the plane of a face lying flat across an axis, which is marked in the block behind it (see markQuad):
	 * a lamp's ray never ends there, ending a twentieth of a block short of a surface its start was lifted a hundredth off.
	 */
	@Test
	void anyStretchTheGridSaysIsClearMeetsNoQuadButOneEndingAHairFromAFlatFace() {
		Random random = new Random(42);
		int proven = 0, missed = 0, asked = 0;
		for (int sceneNumber = 0; sceneNumber < 4; sceneNumber++) {
			Scene scene = randomScene(random, 0.3 + sceneNumber * 0.2);
			for (int n = 0; n < 20_000; n++) {
				float[] begin = new float[3], end = new float[3];
				for (int a = 0; a < 3; a++) {
					begin[a] = 17 + random.nextFloat() * 30;
					end[a] = begin[a] + (random.nextFloat() - 0.5f) * 20;
					end[a] = Math.max(17, Math.min(47, end[a]));
				}
				asked++;
				double[] p0 = {begin[0], begin[1], begin[2]}, p1 = {end[0], end[1], end[2]};
				if (!scene.proven(begin, end))
					continue;
				proven++;
				if (scene.meets(p0, p1)) {
					missed++;
					assertTrue(nearAFlatFace(scene, p1) || nearAFlatFace(scene, p0), "proven clear, meets a quad, and ends nowhere near a flat face's plane: "
						+ java.util.Arrays.toString(p0) + " to " + java.util.Arrays.toString(p1));
				}
			}
		}
		System.out.printf("any stretches: %d asked, %d proven clear, %d of those meeting a quad, each ending a hair from a flat face%n", asked, proven, missed);
	}

	/** Whether a place is within EDGE of the plane of some face lying flat across an axis, across that face's extent. */
	static boolean nearAFlatFace(Scene scene, double[] place) {
		for (Quad quad : scene.quads) {
			double[][] c = quad.corners();
			for (int a = 0; a < 3; a++) {
				double low = Math.min(Math.min(c[0][a], c[1][a]), Math.min(c[2][a], c[3][a])), high = Math.max(Math.max(c[0][a], c[1][a]), Math.max(c[2][a], c[3][a]));
				if (high - low > 0.001 || Math.abs(place[a] - low) > LampKeeping.EDGE + 1.0e-4)
					continue;
				int b = (a + 1) % 3, d = (a + 2) % 3;
				double lb = Math.min(Math.min(c[0][b], c[1][b]), Math.min(c[2][b], c[3][b])) - 0.01, hb = Math.max(Math.max(c[0][b], c[1][b]), Math.max(c[2][b], c[3][b])) + 0.01;
				double ld = Math.min(Math.min(c[0][d], c[1][d]), Math.min(c[2][d], c[3][d])) - 0.01, hd = Math.max(Math.max(c[0][d], c[1][d]), Math.max(c[2][d], c[3][d])) + 0.01;
				if (place[b] >= lb && place[b] <= hb && place[d] >= ld && place[d] <= hd)
					return true;
			}
		}
		return false;
	}

	@Test
	void aFloorsTopMarksTheFloorsBlockAndNotTheAirAboveItWhereRaysToItEnd() {
		Scene scene = new Scene();
		// a floor of full blocks at y 20, their tops at 21, packed as the terrain's are (21 is 5 into its section: not exact)
		for (int x = 18; x < 40; x++)
			for (int z = 18; z < 40; z++)
				addTerrain(scene, boxFaces(x, 20, z, x + 1, 21, z + 1, new boolean[] {x < 39, x > 18, false, true, z < 39, z > 18}), x, 20, z);
		assertTrue(scene.marked.contains(Scene.key(25, 20, 25)));
		assertFalse(scene.marked.contains(Scene.key(25, 21, 25)), "the air over the floor");
		// a lamp three and a half blocks over the floor lights it all round, proven clear, to the floor's edge
		Random random = new Random(3);
		int clear = 0;
		for (int n = 0; n < 2000; n++) {
			float px = 19 + random.nextFloat() * 20, pz = 19 + random.nextFloat() * 20;
			float[] centre = {29.5f, 24.5f, 29.5f}, from = new float[3];
			for (int a = 0; a < 3; a++)
				from[a] = centre[a] + (random.nextFloat() - 0.5f) * 0.07f;
			float[] start = {px, 21.01f, pz}, way = new float[3];
			float far = 0;
			for (int a = 0; a < 3; a++) {
				way[a] = start[a] - from[a];
				far += way[a] * way[a];
			}
			far = (float) Math.sqrt(far);
			for (int a = 0; a < 3; a++)
				way[a] /= far;
			float near = LampKeeping.nearEnd(from, way, centre), reach = far - 0.05f;
			if (reach <= near + 0.05f)
				continue;
			float[] begin = {from[0] + way[0] * near, from[1] + way[1] * near, from[2] + way[2] * near};
			float[] end = {from[0] + way[0] * reach, from[1] + way[1] * reach, from[2] + way[2] * reach};
			if (scene.proven(begin, end))
				clear++;
			else
				throw new AssertionError("a ray from a lamp over an open floor not proven clear, to " + px + ", " + pz);
		}
		assertTrue(clear > 1500);
		// a post between the lamp and the floor: what lies behind it is not proven clear
		addTerrain(scene, boxFaces(27 + 6 / 16.0, 21, 29 + 6 / 16.0, 27 + 10 / 16.0, 23, 29 + 10 / 16.0, null), 27, 21, 29);
		float[] centre = {29.5f, 24.5f, 29.5f};
		// (aimed through the post's middle at 27.5, 22, from the lamp at 29.5, 24.5: down and to the west)
		float[] at = {27.5f - 29.5f, 22f - 24.5f, 0};
		float l = (float) Math.sqrt(at[0] * at[0] + at[1] * at[1]);
		float[] down = {at[0] / l, at[1] / l, 0};
		float near = LampKeeping.nearEnd(centre, down, centre);
		float reach = (24.5f - 21.01f) / -down[1];
		assertFalse(scene.proven(new float[] {centre[0] + down[0] * near, centre[1] + down[1] * near, centre[2]},
			new float[] {centre[0] + down[0] * reach, centre[1] + down[1] * reach, centre[2]}), "through the post");
	}

	// ---- which sections' bits are known

	@Test
	void eachSectionOfTheWindowHasAPlaceOfItsOwnAndIsKnownOnlyOnceItAndThoseBesideItAreMade() {
		LampKeeping.Window window = new LampKeeping.Window();
		window.moveTo(10, 4, -3);
		Set<Integer> places = new HashSet<>();
		for (int dx = -6; dx <= 6; dx++)
			for (int dy = -6; dy <= 6; dy++)
				for (int dz = -6; dz <= 6; dz++)
					assertTrue(places.add(LampKeeping.placeOf(10 + dx, 4 + dy, -3 + dz)));
		assertEquals(LampKeeping.PLACES, places.size());
		// nothing known until made
		boolean[] known = window.known();
		for (boolean one : known)
			assertFalse(one);
		long[] chosen = window.chosen(Integer.MAX_VALUE);
		assertEquals(LampKeeping.PLACES, chosen.length);
		assertEquals(SectionKey.pack(10, 4, -3), chosen[0], "the camera's section first");
		for (long key : chosen)
			window.made(key);
		known = window.known();
		int count = 0;
		for (int dx = -6; dx <= 6; dx++)
			for (int dy = -6; dy <= 6; dy++)
				for (int dz = -6; dz <= 6; dz++) {
					boolean edge = Math.abs(dx) == 6 || Math.abs(dy) == 6 || Math.abs(dz) == 6;
					assertEquals(!edge, known[LampKeeping.placeOf(10 + dx, 4 + dy, -3 + dz)], "the edge is never known");
					count += known[LampKeeping.placeOf(10 + dx, 4 + dy, -3 + dz)] ? 1 : 0;
				}
		assertEquals(11 * 11 * 11, count);
		// a section built anew: it and those beside it are not known until it is made again
		window.changed(SectionKey.pack(12, 4, -3));
		known = window.known();
		for (int dx = -1; dx <= 1; dx++)
			for (int dy = -1; dy <= 1; dy++)
				for (int dz = -1; dz <= 1; dz++)
					assertFalse(known[LampKeeping.placeOf(12 + dx, 4 + dy, -3 + dz)]);
		assertTrue(known[LampKeeping.placeOf(14, 4, -3)]);
		assertEquals(1, window.chosen(10).length);
		window.made(SectionKey.pack(12, 4, -3));
		assertTrue(window.known()[LampKeeping.placeOf(12, 4, -3)]);
		// a section outside the window is nobody's business
		window.changed(SectionKey.pack(40, 4, -3));
		assertEquals(0, window.chosen(10).length);
		// the window moves a section east: the places that now stand for new sections are to be made, and so not known,
		// with those beside them; the sections that stay keep their bits
		window.moveTo(11, 4, -3);
		assertEquals(13 * 13, window.chosen(Integer.MAX_VALUE).length, "a new face of the window");
		known = window.known();
		assertTrue(known[LampKeeping.placeOf(11, 4, -3)]);
		assertFalse(known[LampKeeping.placeOf(17, 4, -3)], "the new face itself (and the window's edge)");
		assertFalse(known[LampKeeping.placeOf(16, 4, -3)], "beside the new face, whose quads may reach into it");
		assertTrue(known[LampKeeping.placeOf(15, 4, -3)]);
		assertFalse(known[LampKeeping.placeOf(5, 4, -3)], "the window's new edge behind");
		assertTrue(known[LampKeeping.placeOf(6, 4, -3)]);
		// made, the section beside the new face is known again: the new face's quads have been marked into it
		for (long key : window.chosen(Integer.MAX_VALUE))
			window.made(key);
		assertTrue(window.known()[LampKeeping.placeOf(16, 4, -3)]);
	}

	@Test
	void theShadersTakeASectionsPlaceAsTheJavaSideDoesAndNeverANumberBelowNothing() {
		// (GLSL's % is not defined for numbers below 0: the shaders add WINDOW * WRAP first, which the world's sections never undo)
		int most = 30_000_000 / 16 + 1;
		assertTrue((long) LampKeeping.WINDOW * LampKeeping.WRAP > most + LampKeeping.WINDOW, "WRAP lifts every section above nothing");
		for (int s : new int[] {-most, -1_000_001, -13, -7, -1, 0, 1, 6, 12, 13, 999_999, most}) {
			int shader = (int) (Integer.toUnsignedLong(s + LampKeeping.WINDOW * LampKeeping.WRAP) % LampKeeping.WINDOW);
			assertEquals(Math.floorMod(s, LampKeeping.WINDOW), shader);
		}
		assertTrue(LampKeeping.RAY_SOURCE.contains("uvec3 wrapped = uvec3(centre - WINDOW / 2 + inWindow + WINDOW * WRAP) % uint(WINDOW);"));
		assertTrue(LampKeeping.KEEPING_SOURCE.contains("uvec3 wrapped = uvec3(centre - WINDOW / 2 + inWindow + WINDOW * WRAP) % uint(WINDOW);"));
		// a block's bit, and its section's place's numbers, as bitOf and placeOf have them
		for (String source : List.of(LampKeeping.RAY_SOURCE, LampKeeping.KEEPING_SOURCE)) {
			assertTrue(source.contains("uint((local.y * 16 + local.z) * 16 + local.x)"));
			assertTrue(source.contains("(wrapped.x * uint(WINDOW) + wrapped.y) * uint(WINDOW) + wrapped.z"));
		}
		assertEquals((5 * 16 + 9) * 16 + 3, LampKeeping.bitOf(3, 5, 9));
		// the window's first block is its first section's: the camera's section less WINDOW_REACH
		assertEquals(LampKeeping.WINDOW / 2, LampKeeping.WINDOW_REACH);
	}

	// ---- which lamps have pictures

	/** A slot's picture made, all six faces of it, in one frame (what lies near its lamp looked at first, as record does). */
	static void makeWhole(LampKeeping.Slots slots, int slot, int frame) {
		slots.lookedAt(slot);
		for (int face = 0; face < 6; face++) {
			assertTrue(slots.wanted(slot, frame));
			assertEquals(face, slots.nextFace(slot, frame));
			assertEquals(face == 5, slots.ready(slot), "read only once all six faces are made");
		}
		assertFalse(slots.wanted(slot, frame));
	}

	@Test
	void aPictureIsMadeAFaceAtATimeAndBegunAgainIfItGoesOutOfDateMeanwhile() {
		LampKeeping.Slots slots = new LampKeeping.Slots();
		LampKeeping.LampKey lamp = LampKeeping.LampKey.of(8.5, 70.5, 8.5, 15);
		slots.slotFor(lamp, 8.5, 70.5, 8.5, 1);
		slots.endFrame();
		int slot = slots.slotFor(lamp, 8.5, 70.5, 8.5, 2);
		// (what lies near a new lamp is looked at before its picture is begun)
		assertFalse(slots.wanted(slot, 2));
		slots.lookedAt(slot);
		assertEquals(0, slots.nextFace(slot, 2));
		assertEquals(1, slots.nextFace(slot, 2));
		assertEquals(2, slots.nextFace(slot, 3));
		// a section by the lamp is built again while it is made: what lies near it is looked at again before anything more;
		// the comparison finds the terrain changed (a block placed by it, told of frame 4): begun again, from its first face
		slots.sectionChanged(SectionKey.pack(0, 4, 0));
		assertFalse(slots.wanted(slot, 4), "not before what lies near it has been looked at again");
		slots.lookedAt(slot);
		slots.terrainChanged(slot, 4);
		assertTrue(slots.wanted(slot, 4));
		assertEquals(0, slots.nextFace(slot, 4));
		for (int face = 1; face < 6; face++)
			assertEquals(face, slots.nextFace(slot, 5));
		assertTrue(slots.ready(slot));
		assertEquals(LampKeeping.CAUSE_TERRAIN, slots.slots[slot].cause);
		// the GPU tells of the shapes near it, of a frame before it was begun (4): nothing; of a frame since: made again
		slots.shapesChanged(slot, 4);
		assertFalse(slots.wanted(slot, 6));
		slots.shapesChanged(slot, 6);
		assertTrue(slots.ready(slot), "what lies near it is compared on the GPU each frame: the CPU only makes it again");
		assertTrue(slots.wanted(slot, 6 + slots.slots[slot].wait));
	}

	@Test
	void aLampHasAPictureFromItsSecondFrameAtOnePlaceAndOneThatMovesNeverDoes() {
		LampKeeping.Slots slots = new LampKeeping.Slots();
		LampKeeping.LampKey still = LampKeeping.LampKey.of(100.5, 64.5, -20.5, 15);
		assertEquals(LampKeeping.NO_SLOT, slots.slotFor(still, 100.5, 64.5, -20.5, 1), "not the first frame it is seen");
		slots.endFrame();
		int slot = slots.slotFor(still, 100.5, 64.5, -20.5, 2);
		assertTrue(slot >= 0);
		slots.lookedAt(slot);
		assertTrue(slots.wanted(slot, 2));
		assertFalse(slots.ready(slot));
		makeWhole(slots, slot, 2);
		assertTrue(slots.ready(slot));
		assertFalse(slots.wanted(slot, 3));
		slots.endFrame();
		assertEquals(slot, slots.slotFor(still, 100.5, 64.5, -20.5, 3));
		slots.endFrame();
		// a light carried about: a new place each frame
		for (int frame = 4; frame < 20; frame++) {
			assertEquals(LampKeeping.NO_SLOT, slots.slotFor(LampKeeping.LampKey.of(frame * 0.3, 70, 0, 12), frame * 0.3, 70, 0, frame));
			slots.endFrame();
		}
	}

	@Test
	void aLampWhoseShapesKeepChangingHasThemPutApartAndOneWhoseShapesChangeNowAndThenDoesNot() {
		// (RT28's fourth round: the street's warning beacon, its own fitting turning, was made again fifteen times in four
		// seconds and never finished)
		LampKeeping.Slots slots = new LampKeeping.Slots();
		LampKeeping.LampKey lamp = LampKeeping.LampKey.of(32.5, 70.5, 32.5, 15);
		slots.slotFor(lamp, 32.5, 70.5, 32.5, 1);
		slots.endFrame();
		int slot = slots.slotFor(lamp, 32.5, 70.5, 32.5, 2);
		makeWhole(slots, slot, 2);
		// found changed long after each was made, three times: a door opened now and then; not apart
		int frame = 2;
		for (int k = 0; k < 3; k++) {
			frame += 100;
			slots.shapesChanged(slot, frame);
			makeWhole(slots, slot, frame + slots.slots[slot].wait);
			frame += slots.slots[slot].wait;
		}
		assertFalse(slots.apart(slot, false));
		// found changed soon after it was made, then twice while being made again: apart, unless the switch puts them back
		frame += 300;
		slots.shapesChanged(slot, frame);
		makeWhole(slots, slot, frame + slots.slots[slot].wait);
		frame += slots.slots[slot].wait;
		slots.shapesChanged(slot, frame + 1);
		for (int k = 1; k < LampKeeping.APART_AFTER; k++) {
			assertFalse(slots.apart(slot, false));
			frame += 2;
			for (int guard = 0; guard < 1000 && !slots.wanted(slot, frame); guard++)
				frame++;
			assertTrue(slots.wanted(slot, frame));
			slots.nextFace(slot, frame);
			slots.shapesChanged(slot, frame + 1);
		}
		assertTrue(slots.apart(slot, false));
		assertFalse(slots.apart(slot, true), "the switch puts every shape back in the picture");
		assertEquals(1, slots.apartCount());
		// the switch turned: forgotten, to be found again
		slots.forgetApart(frame + 2);
		slots.shapesChanged(slot, frame + 1);
		assertEquals(0, slots.slots[slot].strikes, "what was found of frames before the switch turned is not counted");
		assertFalse(slots.apart(slot, false));
		assertEquals(0, slots.apartCount());
	}

	@Test
	void aSectionBuiltAgainNearALampHasWhatLiesThereLookedAtAgainAndThePictureIsMadeAgainOnlyIfThatChanged() {
		LampKeeping.Slots slots = new LampKeeping.Slots();
		LampKeeping.LampKey lamp = LampKeeping.LampKey.of(32.5, 70.5, 32.5, 15);
		slots.slotFor(lamp, 32.5, 70.5, 32.5, 1);
		slots.endFrame();
		int slot = slots.slotFor(lamp, 32.5, 70.5, 32.5, 2);
		makeWhole(slots, slot, 2);
		// a section far off: nothing
		slots.sectionChanged(SectionKey.pack(10, 4, 10));
		assertTrue(slots.ready(slot));
		assertFalse(slots.slots[slot].rehash);
		// the section beside the lamp's (32.5 is in section 2; section 1 runs to 32, and its quads reach two blocks further):
		// not read until what lies near it has been looked at again (the same frame, unless a section near it waits to be
		// built); then read, and not made again while the comparison finds what was there
		slots.sectionChanged(SectionKey.pack(1, 4, 2));
		assertFalse(slots.ready(slot));
		assertEquals(LampKeeping.WHY_WAITING, slots.why(slot));
		slots.lookedAt(slot);
		assertTrue(slots.ready(slot));
		assertFalse(slots.wanted(slot, 3), "the same blocks built again: the same picture");
		// the comparison finds the terrain near it changed: made again
		slots.terrainChanged(slot, 4);
		assertTrue(slots.wanted(slot, 4));
		makeWhole(slots, slot, 4);
		assertTrue(slots.ready(slot));
		// a section whose quads end more than the sphere and its margin away: two sections off, nothing
		slots.sectionChanged(SectionKey.pack(0, 4, 2));
		assertTrue(slots.ready(slot));
		// and by the switch to compare, as RT27 had it: any section built again near it, and the picture is not read until
		// made again
		slots.remakeOnSectionChange = true;
		slots.sectionChanged(SectionKey.pack(1, 4, 2));
		slots.lookedAt(slot);
		assertFalse(slots.ready(slot));
		assertTrue(slots.wanted(slot, 5));
		makeWhole(slots, slot, 5);
		assertEquals(LampKeeping.CAUSE_SECTION, slots.slots[slot].cause);
		// the sections it looks at: those whose quads may reach its sphere, here its own and the one below x and z's
		long[] near = slots.sectionsNear(slot);
		java.util.Set<Long> keys = new java.util.HashSet<>();
		for (long key : near)
			keys.add(key);
		assertTrue(keys.contains(SectionKey.pack(2, 4, 2)) && keys.contains(SectionKey.pack(1, 4, 2)) && keys.contains(SectionKey.pack(2, 4, 1)));
		assertFalse(keys.contains(SectionKey.pack(0, 4, 2)) || keys.contains(SectionKey.pack(3, 4, 2)));
		for (long key : near)
			assertTrue(LampKeeping.Slots.near(slots.slots[slot], key));
	}

	@Test
	void aPictureFoundOutOfDateSoonAfterItWasMadeWaitsLongerEachTimeAndTheGpusWordIsTakenOnce() {
		LampKeeping.Slots slots = new LampKeeping.Slots();
		LampKeeping.LampKey lamp = LampKeeping.LampKey.of(0.5, 0.5, 0.5, 14);
		slots.slotFor(lamp, 0.5, 0.5, 0.5, 1);
		slots.endFrame();
		int slot = slots.slotFor(lamp, 0.5, 0.5, 0.5, 2);
		makeWhole(slots, slot, 2);
		// told of a frame before it was made: nothing
		slots.shapesChanged(slot, 2);
		assertFalse(slots.wanted(slot, 10));
		// a creature walking by: out of date a frame after it was made, again and again
		int frame = 3, waited = 0;
		for (int round = 0; round < 6; round++) {
			slots.shapesChanged(slot, frame);
			int from = frame;
			while (!slots.wanted(slot, frame))
				frame++;
			waited = frame - from;
			makeWhole(slots, slot, frame);
			frame++;
		}
		assertTrue(waited >= 16, "waits longer each time: " + waited);
		// once a picture has lasted, the wait is short again
		slots.shapesChanged(slot, frame + 100);
		frame += 100;
		while (!slots.wanted(slot, frame))
			frame++;
		makeWhole(slots, slot, frame);
		slots.shapesChanged(slot, frame + 1);
		assertTrue(slots.slots[slot].wait <= 2);
	}

	@Test
	void aLampsVolumeIsKeptAndMadeAgainOnlyWhenWhatItWasMadeFromChanges() {
		LampKeeping.Slots slots = new LampKeeping.Slots();
		int lamps = LampKeeping.VOLUMES_A_FRAME + 3;
		int[] slotOf = new int[lamps];
		for (int frame = 1; frame <= 2; frame++) {
			for (int i = 0; i < lamps; i++)
				slotOf[i] = slots.slotFor(LampKeeping.LampKey.of(8.5 + i * 40, 70.5, 8.5, 15), 8.5 + i * 40, 70.5, 8.5, frame);
			slots.endFrame();
		}
		for (int i = 0; i < lamps; i++) {
			makeWhole(slots, slotOf[i], 2);
			slots.seen(slotOf[i], 2, 10 + i);
		}
		// no more than VOLUMES_A_FRAME a frame, those lighting most of the screen first; none where a section near is waiting
		java.util.List<int[]> first = slots.chooseVolumes(slotOf, lamps, 3, s -> s == slotOf[lamps - 1]);
		assertEquals(LampKeeping.VOLUMES_A_FRAME, first.size());
		assertEquals(slotOf[lamps - 2], first.get(0)[1], "the lamp lighting most of the screen, the one waiting passed over");
		java.util.List<int[]> second = slots.chooseVolumes(slotOf, lamps, 4, s -> false);
		assertEquals(3, second.size(), "the rest the next frame, the one that was waiting among them");
		assertEquals(0, slots.chooseVolumes(slotOf, lamps, 5, s -> false).size(), "kept: nothing made again while nothing changes");
		int slot = slotOf[0];
		assertTrue(slots.volumeReadable(slot));
		// a section beyond its reach: nothing; one within its reach (twenty blocks over is beyond, ten within)
		slots.sectionChanged(SectionKey.pack(3, 4, 0));
		assertTrue(slots.volumeReadable(slot));
		slots.sectionChanged(SectionKey.pack(1, 4, 0));
		assertFalse(slots.volumeReadable(slot));
		assertEquals(1, slots.chooseVolumes(slotOf, lamps, 6, s -> false).size());
		assertTrue(slots.volumeReadable(slot));
		// its picture begun again: made again once the picture is (its high bits are the picture's)
		slots.terrainChanged(slot, 7);
		slots.nextFace(slot, 7);
		assertFalse(slots.volumeReadable(slot));
		assertEquals(0, slots.chooseVolumes(slotOf, lamps, 7, s -> false).size(), "not while the picture is being made");
		for (int face = 1; face < 6; face++)
			slots.nextFace(slot, 8);
		assertEquals(1, slots.chooseVolumes(slotOf, lamps, 8, s -> false).size());
		// the shapes in its reach changed (told by the GPU, three frames late): of a frame before it was made, nothing; after,
		// made again, waiting longer each time while they keep changing
		slots.reachChanged(slot, 8);
		assertTrue(slots.volumeReadable(slot));
		int frame = 9;
		for (int round = 0; round < 5; round++) {
			slots.reachChanged(slot, frame);
			assertFalse(slots.volumeReadable(slot));
			int from = frame;
			while (slots.chooseVolumes(slotOf, lamps, frame, s -> false).isEmpty())
				frame++;
			if (round == 4)
				assertTrue(frame - from >= 8, "waits longer each time: " + (frame - from));
			frame++;
		}
		// and the window moving: every volume made again (what lay at its edge was not known)
		slots.allVolumesStale();
		assertFalse(slots.volumeReadable(slotOf[1]));
	}

	@Test
	void theSlotLeastLatelyUsedGoesToANewLampWhenAllAreTaken() {
		LampKeeping.Slots slots = new LampKeeping.Slots();
		for (int frame = 1; frame <= 2; frame++) {
			for (int i = 0; i < LampKeeping.SLOTS; i++)
				slots.slotFor(LampKeeping.LampKey.of(i, 0, 0, 15), i, 0, 0, frame);
			slots.endFrame();
		}
		// frame 3: all but lamp 5 seen again
		for (int i = 0; i < LampKeeping.SLOTS; i++)
			if (i != 5)
				slots.slotFor(LampKeeping.LampKey.of(i, 0, 0, 15), i, 0, 0, 3);
		LampKeeping.LampKey fresh = LampKeeping.LampKey.of(500, 0, 0, 15);
		slots.slotFor(fresh, 500, 0, 0, 3);
		slots.endFrame();
		int given = slots.slotFor(fresh, 500, 0, 0, 4);
		assertTrue(given >= 0);
		assertEquals(LampKeeping.LampKey.of(500, 0, 0, 15), slots.slots[given].lamp);
		assertFalse(slots.byLamp.containsKey(LampKeeping.LampKey.of(5, 0, 0, 15)), "lamp 5's slot, least lately used, was given");
	}
}
