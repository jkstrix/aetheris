package com.comedymonkey.aetheris.terrain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Random;

import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

/**
 * Which of Flywheel's parts are drawn and which written down for the tracer (PartCulling), on the CPU: each instance
 * kind's sphere holds every point its vertex shader can make of the model (tried over many random instances, against the
 * vertex shaders' own sums written here again), the view test never leaves out a sphere any point of which is in the
 * picture, the reach is measured as it says, the lists come out in the order the vertex shader and the capture expect,
 * and the test against the depth pyramid (as cull/parts.comp does it) never hides a sphere any point of which is in front
 * of what was drawn where it appears, for made-up pictures and pyramids built as cull/pyramid.comp builds them, of odd
 * sizes and even.
 */
class PartCullingTest {
	private static final float EPSILON = 1e-4f;
	private final Random random = new Random(20261130);

	/** A random point within a sphere (on its surface one time in four, where a sphere is most likely to fail). */
	private float[] pointIn(float x, float y, float z, float r) {
		Vector3f d = new Vector3f(random.nextFloat() * 2 - 1, random.nextFloat() * 2 - 1, random.nextFloat() * 2 - 1);
		if (d.lengthSquared() < 1e-6f)
			d.set(1, 0, 0);
		d.normalize().mul(random.nextInt(4) == 0 ? r : r * (float) Math.cbrt(random.nextFloat()));
		return new float[] {x + d.x, y + d.y, z + d.z};
	}

	private static boolean holds(float[] sphere, float[] p) {
		float dx = p[0] - sphere[0], dy = p[1] - sphere[1], dz = p[2] - sphere[2];
		return Math.sqrt(dx * dx + dy * dy + dz * dz) <= sphere[3] + EPSILON * Math.max(1, sphere[3]);
	}

	private Quaternionf randomTurn() {
		return new Quaternionf().rotateXYZ(random.nextFloat() * 7, random.nextFloat() * 7, random.nextFloat() * 7);
	}

	/** flywheel:util/quaternion.glsl's rotateByQuaternion, written again from the GLSL. */
	private static float[] rotateByQuaternion(float[] v, float qx, float qy, float qz, float qw) {
		Vector3f i = new Vector3f(qx, qy, qz), vv = new Vector3f(v[0], v[1], v[2]);
		Vector3f inner = new Vector3f(i).cross(vv).add(new Vector3f(vv).mul(qw));
		Vector3f out = new Vector3f(i).cross(inner).mul(2).add(vv);
		return new float[] {out.x, out.y, out.z};
	}

	@Test
	void createsTurningPartsAreHeldWhereverTheyTurn() {
		float[] sphere = new float[4];
		for (int trial = 0; trial < 2000; trial++) {
			float mx = random.nextFloat() * 3 - 1, my = random.nextFloat() * 3 - 1, mz = random.nextFloat() * 3 - 1, mr = 0.05f + random.nextFloat() * 1.5f;
			float px = random.nextFloat() * 400 - 200, py = random.nextFloat() * 200 - 60, pz = random.nextFloat() * 400 - 200;
			PartCulling.aboutBlockMiddle(mx, my, mz, mr, px, py, pz, sphere, 0);
			for (int sample = 0; sample < 20; sample++) {
				float[] v = pointIn(mx, my, mz, mr);
				// create:instance/rotating.vert: turn(v - 0.5) by the instance's rotation, then by the turning, plus pos + 0.5
				Quaternionf rotation = randomTurn(), kinetic = randomTurn();
				float[] turned = rotateByQuaternion(new float[] {v[0] - 0.5f, v[1] - 0.5f, v[2] - 0.5f}, rotation.x, rotation.y, rotation.z, rotation.w);
				turned = rotateByQuaternion(turned, kinetic.x, kinetic.y, kinetic.z, kinetic.w);
				float[] p = {turned[0] + px + 0.5f, turned[1] + py + 0.5f, turned[2] + pz + 0.5f};
				assertTrue(holds(sphere, p), "trial " + trial);
			}
		}
	}

	@Test
	void createsOwnSphereForATurningPartCanLeaveItsTipOutWhichTheEnginesDoesNot() {
		// a model whose sphere is above the block's middle: half a block across, a block up
		float mx = 0.5f, my = 1.5f, mz = 0.5f, mr = 0.5f;
		// its top, turned half round about x through the block's middle, at pos 0
		float[] p = rotateByQuaternion(new float[] {0, 2 - 0.5f, 0}, (float) Math.sin(Math.PI / 2), 0, 0, (float) Math.cos(Math.PI / 2));
		p = new float[] {p[0] + 0.5f, p[1] + 0.5f, p[2] + 0.5f};
		// create:instance/cull/rotating.glsl: radius + |centre - 0.5|, centre + pos
		float createsRadius = mr + (float) Math.sqrt(0 + 1 + 0);
		assertFalse(holds(new float[] {mx, my, mz, createsRadius}, p), "Create's sphere leaves the turned tip out");
		float[] sphere = new float[4];
		PartCulling.aboutBlockMiddle(mx, my, mz, mr, 0, 0, 0, sphere, 0);
		assertTrue(holds(sphere, p), "the engine's holds it");
	}

	private float[] randomMatrix(boolean shear) {
		Matrix4f m = new Matrix4f().translate(random.nextFloat() * 400 - 200, random.nextFloat() * 100, random.nextFloat() * 400 - 200).rotate(randomTurn())
			.scale(0.2f + random.nextFloat() * 3, 0.2f + random.nextFloat() * 3, 0.2f + random.nextFloat() * 3);
		if (shear)
			m.mul(new Matrix4f().m10(random.nextFloat() * 2 - 1).m21(random.nextFloat() * 2 - 1).m02(random.nextFloat() * 2 - 1));
		float[] out = new float[16];
		m.get(out);
		return out;
	}

	private static float[] times(float[] m, float x, float y, float z) {
		return new float[] {m[0] * x + m[4] * y + m[8] * z + m[12], m[1] * x + m[5] * y + m[9] * z + m[13], m[2] * x + m[6] * y + m[10] * z + m[14]};
	}

	@Test
	void partsPlacedByAMatrixAreHeldEvenWhenItShears() {
		float[] sphere = new float[4];
		for (int trial = 0; trial < 2000; trial++) {
			float[] m = randomMatrix(trial % 2 == 1);
			float mx = random.nextFloat() * 2 - 0.5f, my = random.nextFloat() * 2 - 0.5f, mz = random.nextFloat() * 2 - 0.5f, mr = 0.05f + random.nextFloat();
			PartCulling.placedBy(m, mx, my, mz, mr, sphere, 0);
			for (int sample = 0; sample < 20; sample++) {
				float[] v = pointIn(mx, my, mz, mr);
				// pose times the vertex (flywheel:instance/transformed.vert and the rest)
				assertTrue(holds(sphere, times(m, v[0], v[1], v[2])), "trial " + trial);
			}
		}
	}

	@Test
	void flywheelsLongestColumnIsNotEnoughForAShearAndTheEnginesStretchIs() {
		// a shear: x gains y
		float[] m = {1, 0, 0, 0, 1, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1};
		float longestColumn = (float) Math.sqrt(2);
		// (the unit vector it stretches most: along the shear's largest singular vector)
		float most = 0;
		for (int i = 0; i < 3600; i++) {
			double a = i * Math.PI / 1800;
			float[] p = times(m, (float) Math.cos(a), (float) Math.sin(a), 0);
			most = Math.max(most, (float) Math.sqrt(p[0] * p[0] + p[1] * p[1] + p[2] * p[2]));
		}
		assertTrue(most > longestColumn + 0.1f, "the shear stretches more than its longest column: " + most);
		assertTrue(PartCulling.stretch(m[0], m[1], m[2], m[4], m[5], m[6], m[8], m[9], m[10]) >= most);
		// and for a turn and an even scale it is that scale
		Matrix4f even = new Matrix4f().rotate(randomTurn()).scale(2.5f);
		assertEquals(2.5f, PartCulling.stretch(even.m00(), even.m01(), even.m02(), even.m10(), even.m11(), even.m12(), even.m20(), even.m21(), even.m22()), 0.01f);
	}

	@Test
	void aMatrixOfPerspectiveHoldsAnything() {
		float[] m = randomMatrix(false);
		m[3] = 0.1f;
		float[] sphere = new float[4];
		PartCulling.placedBy(m, 0, 0, 0, 1, sphere, 0);
		assertFalse(PartCulling.bounded(sphere, 0));
	}

	@Test
	void createsFluidIsHeldSqueezedToAnyHeight() {
		float[] sphere = new float[4];
		for (int trial = 0; trial < 2000; trial++) {
			float[] m = randomMatrix(trial % 3 == 0);
			float progress = random.nextFloat() * 3 - 1;
			float mx = random.nextFloat() * 2 - 0.5f, my = random.nextFloat() * 4 - 1, mz = random.nextFloat() * 2 - 0.5f, mr = 0.05f + random.nextFloat();
			PartCulling.placedBySqueezed(m, progress, mx, my, mz, mr, sphere, 0);
			for (int sample = 0; sample < 20; sample++) {
				float[] v = pointIn(mx, my, mz, mr);
				// create:instance/fluid.vert: the height times progress, then pose times it
				assertTrue(holds(sphere, times(m, v[0], v[1] * progress, v[2])), "trial " + trial);
			}
		}
	}

	@Test
	void orientedPartsAreHeldForAnyQuaternionUnitOrNot() {
		float[] sphere = new float[4];
		for (int trial = 0; trial < 2000; trial++) {
			Quaternionf q = randomTurn();
			float length = trial % 2 == 0 ? 1 : 0.5f + random.nextFloat();
			float qx = q.x * length, qy = q.y * length, qz = q.z * length, qw = q.w * length;
			float[] pos = {random.nextFloat() * 100, random.nextFloat() * 100, random.nextFloat() * 100}, pivot = {random.nextFloat(), random.nextFloat(), random.nextFloat()};
			float mx = random.nextFloat() * 2 - 0.5f, my = random.nextFloat() * 2 - 0.5f, mz = random.nextFloat() * 2 - 0.5f, mr = 0.05f + random.nextFloat();
			PartCulling.oriented(pos[0], pos[1], pos[2], pivot[0], pivot[1], pivot[2], qx, qy, qz, qw, mx, my, mz, mr, sphere, 0);
			for (int sample = 0; sample < 20; sample++) {
				float[] v = pointIn(mx, my, mz, mr);
				// flywheel:instance/oriented.vert
				float[] turned = rotateByQuaternion(new float[] {v[0] - pivot[0], v[1] - pivot[1], v[2] - pivot[2]}, qx, qy, qz, qw);
				float[] p = {turned[0] + pivot[0] + pos[0], turned[1] + pivot[1] + pos[1], turned[2] + pivot[2] + pos[2]};
				assertTrue(holds(sphere, p), "trial " + trial);
			}
		}
	}

	@Test
	void shadowsStretchedFlatAreHeld() {
		float[] sphere = new float[4];
		for (int trial = 0; trial < 1000; trial++) {
			float sx = random.nextFloat() * 4 - 2, sz = random.nextFloat() * 4 - 2;
			float[] pos = {random.nextFloat() * 100, random.nextFloat() * 100, random.nextFloat() * 100};
			float mx = random.nextFloat(), my = random.nextFloat() * 0.1f, mz = random.nextFloat(), mr = 0.05f + random.nextFloat();
			PartCulling.stretchedFlat(pos[0], pos[1], pos[2], sx, sz, mx, my, mz, mr, sphere, 0);
			for (int sample = 0; sample < 20; sample++) {
				float[] v = pointIn(mx, my, mz, mr);
				// flywheel:instance/shadow.vert
				assertTrue(holds(sphere, new float[] {v[0] * sx + pos[0], v[1] + pos[1], v[2] * sz + pos[2]}), "trial " + trial);
			}
		}
	}

	/** The game's kind of view: a perspective, turned and placed somewhere, as Flywheel's flw_viewProjection is. */
	private Matrix4f randomView() {
		return new Matrix4f().perspective((float) Math.toRadians(50 + random.nextFloat() * 60), 1 + random.nextFloat(), 0.05f, 512)
			.rotateX(random.nextFloat() * 3 - 1.5f).rotateY(random.nextFloat() * 7).translate(random.nextFloat() * 20 - 10, random.nextFloat() * 20 - 10, random.nextFloat() * 20 - 10);
	}

	private static float[] clip(Matrix4f m, float[] p) {
		return new float[] {m.m00() * p[0] + m.m10() * p[1] + m.m20() * p[2] + m.m30(), m.m01() * p[0] + m.m11() * p[1] + m.m21() * p[2] + m.m31(),
			m.m02() * p[0] + m.m12() * p[1] + m.m22() * p[2] + m.m32(), m.m03() * p[0] + m.m13() * p[1] + m.m23() * p[2] + m.m33()};
	}

	@Test
	void aSphereAnyPointOfWhichIsInThePictureIsAlwaysInView() {
		PartCulling.View view = new PartCulling.View();
		int seen = 0, left = 0;
		for (int trial = 0; trial < 3000; trial++) {
			Matrix4f m = randomView();
			view.set(m);
			float x = random.nextFloat() * 80 - 40, y = random.nextFloat() * 80 - 40, z = random.nextFloat() * 80 - 40, r = 0.01f + random.nextFloat() * 4;
			boolean holds = view.holds(x, y, z, r);
			boolean anyInPicture = false;
			for (int sample = 0; sample < 400 && !anyInPicture; sample++) {
				float[] c = clip(m, pointIn(x, y, z, r));
				anyInPicture = c[3] > 0 && Math.abs(c[0]) <= c[3] && Math.abs(c[1]) <= c[3];
			}
			if (anyInPicture)
				assertTrue(holds, "trial " + trial + ": a sphere with a point in the picture was left out");
			if (holds)
				seen++;
			else
				left++;
		}
		assertTrue(seen > 300 && left > 300, "both kinds were tried: " + seen + " in view, " + left + " left out");
	}

	@Test
	void theViewsEdgesKeepWhatTouchesThemAndTheMarginAndLeaveOutWhatIsBeyond() {
		// looking down -z from the origin, ninety degrees across and up: the left side is the plane x = z
		Matrix4f m = new Matrix4f().perspective((float) Math.toRadians(90), 1, 0.05f, 512);
		PartCulling.View view = new PartCulling.View().set(m);
		float sqrt2 = (float) Math.sqrt(2);
		// a sphere of radius 1 whose centre is (1 + d) from the left plane, outside it, at z = -10
		java.util.function.DoubleFunction<float[]> outsideLeftBy = d -> new float[] {-10 - (float) (1 + d) * sqrt2, 0, -10};
		float[] touching = outsideLeftBy.apply(0);
		assertTrue(view.holds(touching[0], touching[1], touching[2], 1), "touching the side");
		float[] inMargin = outsideLeftBy.apply(PartCulling.MARGIN * 0.5);
		assertTrue(view.holds(inMargin[0], inMargin[1], inMargin[2], 1), "beyond it by less than the margin");
		float[] beyond = outsideLeftBy.apply(PartCulling.MARGIN * 2);
		assertFalse(view.holds(beyond[0], beyond[1], beyond[2], 1), "beyond it by more");
		assertFalse(view.holds(0, 0, 10, 1), "behind the camera");
		assertTrue(view.holds(0, 0, 0, 0.01f), "at the eye, where the sides meet");
		assertTrue(view.holds(0, 0, 0.02f, 0.01f), "just behind the eye but between it and the near plane's side");
		assertTrue(view.holds(0, 0, -100000, 1), "beyond the far plane, which is not used");
		assertTrue(view.holds(5, 5, 5, Float.POSITIVE_INFINITY), "a sphere that holds anything");
	}

	@Test
	void theReachIsMeasuredFromTheCameraEveryWayAlikeWithThePartsOwnSize() {
		assertTrue(PartCulling.within(256, 0, 0, 0, 0, 0, 0, 256));
		assertTrue(PartCulling.within(258, 0, 0, 2, 0, 0, 0, 256), "a part reaching in");
		assertFalse(PartCulling.within(0, 256.5f, 0, 0.25f, 0, 0, 0, 256));
		assertTrue(PartCulling.within(100, 100, 100, 0, 10, 10, 10, 256));
		assertFalse(PartCulling.within(160, 160, 160, 0, 0, 0, 0, 256), "277 blocks away");
		assertTrue(PartCulling.within(1e6f, 0, 0, Float.POSITIVE_INFINITY, 0, 0, 0, 256), "a sphere that holds anything");
	}

	@Test
	void theListsPutWhatTheTracerHasFirstThenWhatIsOnlyInViewAndTestOnlyWhatIsInViewAndBounded() {
		Matrix4f m = new Matrix4f().perspective((float) Math.toRadians(90), 1, 0.05f, 512);
		PartCulling.Lists lists = new PartCulling.Lists();
		lists.begin(m, 0, 0, 0, 20);
		// 0: in view, near; 1: behind, near; 2: in view, far; 3: behind, far; 4: holds anything
		float[] first = {0, 0, -5, 1, 0, 0, 5, 1, 0, 0, -100, 1, 0, 0, 100, 1, 0, 0, 0, Float.POSITIVE_INFINITY};
		PartCulling.Listed one = lists.add(first, 5);
		assertEquals(new PartCulling.Listed(0, 4, 3, 3), one, "four listed, of them three for the tracer (0, 1 and 4), first");
		assertEquals(0 | PartCulling.IN_VIEW, lists.entry(0));
		assertEquals(1, lists.entry(1), "for the tracer and not drawn");
		assertEquals(4 | PartCulling.IN_VIEW, lists.entry(2));
		assertEquals(2 | PartCulling.IN_VIEW, lists.entry(3), "only in view, after");
		// a second instancer follows the first
		PartCulling.Listed two = lists.add(new float[] {0, 0, -10, 1, 0, 0, 50, 1}, 2);
		assertEquals(new PartCulling.Listed(4, 1, 1, 1), two);
		assertEquals(0 | PartCulling.IN_VIEW, lists.entry(4));
		// the pyramid is asked about what is in view and has a size: 0, 2 and the second's 0, not the one that holds anything
		assertEquals(3, lists.testCount());
		assertEquals(0, lists.testEntry(0));
		assertEquals(3, lists.testEntry(1));
		assertEquals(4, lists.testEntry(2));
		assertEquals(-100, lists.test(1, 2));
		assertEquals(7, lists.instances());
		assertEquals(4, lists.inView());
		assertEquals(4, lists.captured());
		// as sent
		ByteBuffer entries = ByteBuffer.allocate(5 * 4).order(ByteOrder.nativeOrder()), tests = ByteBuffer.allocate(3 * PartCulling.TEST_BYTES).order(ByteOrder.nativeOrder());
		lists.putEntries(entries);
		lists.putTests(tests);
		assertEquals(1, entries.getInt(4));
		assertEquals(-100, tests.getFloat(PartCulling.TEST_BYTES + 8));
		assertEquals(1, tests.getFloat(PartCulling.TEST_BYTES + 12));
		assertEquals(3, tests.getInt(PartCulling.TEST_BYTES + 16));
		// with nothing for the tracer, only what is in view
		lists.begin(m, 0, 0, 0, -1);
		assertEquals(new PartCulling.Listed(0, 3, 0, 0), lists.add(first, 5));
	}

	@Test
	void anInstancerNotWrittenDownThisFrameListsOnlyWhatIsInViewAndTheDeciderIsToldWhatIsInReachAndWhetherItMoves() {
		Matrix4f m = new Matrix4f().perspective((float) Math.toRadians(90), 1, 0.05f, 512);
		PartCulling.Lists lists = new PartCulling.Lists();
		lists.begin(m, 0, 0, 0, 20);
		// 0: in view, near; 1: behind, near; 2: in view, far
		float[] spheres = {0, 0, -5, 1, 0, 0, 5, 1, 0, 0, -100, 1};
		int[][] told = new int[1][];
		boolean[] movingTold = new boolean[1];
		PartCulling.Listed kept = lists.add(spheres, new byte[] {0, 1, 0}, 3, (inReach, count, anyMoving) -> {
			told[0] = java.util.Arrays.copyOf(inReach, count);
			movingTold[0] = anyMoving;
			return false;
		});
		assertTrue(java.util.Arrays.equals(new int[] {0, 1}, told[0]), "told the two within the reach");
		assertTrue(movingTold[0], "one of them moves by itself");
		assertEquals(new PartCulling.Listed(0, 2, 0, 2), kept, "only the two in view, none written down, two within the reach");
		assertEquals(0 | PartCulling.IN_VIEW, lists.entry(0));
		assertEquals(2 | PartCulling.IN_VIEW, lists.entry(1));
		assertEquals(2, lists.testCount());
		// the same, written down
		PartCulling.Listed written = lists.add(spheres, null, 3, (inReach, count, anyMoving) -> !anyMoving);
		assertEquals(new PartCulling.Listed(2, 3, 2, 2), written);
		assertEquals(1, lists.entry(3), "the one behind, for the tracer and not drawn");
		assertEquals(2, lists.captured());
		assertEquals(4, lists.inReach());
		// nothing within the reach: the decider is not asked
		lists.begin(m, 0, 0, 1000, 20);
		lists.add(spheres, null, 3, (inReach, count, anyMoving) -> {
			throw new AssertionError("asked with nothing within the reach");
		});
	}

	@Test
	void theListsGrowForManyInstances() {
		Matrix4f m = new Matrix4f().perspective((float) Math.toRadians(90), 1, 0.05f, 512);
		PartCulling.Lists lists = new PartCulling.Lists();
		lists.begin(m, 0, 0, 0, 1000);
		float[] spheres = new float[5000 * 4];
		for (int i = 0; i < 5000; i++) {
			spheres[i * 4 + 2] = -1 - i;
			spheres[i * 4 + 3] = 0.5f;
		}
		// (the first thousand, one to a thousand blocks ahead, are within the reach)
		assertEquals(new PartCulling.Listed(0, 5000, 1000, 1000), lists.add(spheres, 5000));
		assertEquals(5000, lists.testCount());
		assertEquals(1000 | PartCulling.IN_VIEW, lists.entry(1000));
		assertEquals(4999 | PartCulling.IN_VIEW, lists.entry(4999));
	}

	/** A picture's depth and the pyramid built from it as cull/pyramid.comp builds it. */
	private static final class MadePyramid implements PartCulling.Pyramid {
		final int pictureWidth, pictureHeight;
		final float[] picture;
		final float[][] levels;
		final int[] widths, heights;

		MadePyramid(int pictureWidth, int pictureHeight, float[] picture) {
			this.pictureWidth = pictureWidth;
			this.pictureHeight = pictureHeight;
			this.picture = picture;
			// (TerrainRenderer: half the frame's size at its largest, halving down to a single texel)
			int width = Math.max(1, pictureWidth / 2), height = Math.max(1, pictureHeight / 2);
			int count = 32 - Integer.numberOfLeadingZeros(Math.max(width, height));
			levels = new float[count][];
			widths = new int[count];
			heights = new int[count];
			float[] source = picture;
			int sourceWidth = pictureWidth, sourceHeight = pictureHeight;
			for (int level = 0; level < count; level++) {
				int w = Math.max(1, width >> level), h = Math.max(1, height >> level);
				float[] made = new float[w * h];
				int reachX = 2 + (sourceWidth & 1), reachY = 2 + (sourceHeight & 1);
				for (int y = 0; y < h; y++)
					for (int x = 0; x < w; x++) {
						float farthest = 0;
						for (int dy = 0; dy < reachY; dy++)
							for (int dx = 0; dx < reachX; dx++)
								farthest = Math.max(farthest, source[Math.min(y * 2 + dy, sourceHeight - 1) * sourceWidth + Math.min(x * 2 + dx, sourceWidth - 1)]);
						made[y * w + x] = farthest;
					}
				levels[level] = made;
				widths[level] = w;
				heights[level] = h;
				source = made;
				sourceWidth = w;
				sourceHeight = h;
			}
		}

		@Override
		public int width() {
			return widths[0];
		}

		@Override
		public int height() {
			return heights[0];
		}

		@Override
		public int levels() {
			return levels.length;
		}

		@Override
		public float farthest(int level, int x, int y) {
			return levels[level][y * widths[level] + x];
		}
	}

	/** A picture of blocks of random depth, some of it far (nothing there) and some near, of the given size. */
	private float[] blocks(int width, int height) {
		float[] picture = new float[width * height];
		int block = 1 + random.nextInt(24);
		float[][] depths = new float[height / block + 1][width / block + 1];
		for (float[] row : depths)
			for (int i = 0; i < row.length; i++)
				row[i] = random.nextInt(4) == 0 ? 1 : 0.9f + random.nextFloat() * 0.1f;
		for (int y = 0; y < height; y++)
			for (int x = 0; x < width; x++)
				picture[y * width + x] = depths[y / block][x / block];
		return picture;
	}

	@Test
	void theDepthTestNeverHidesASphereAnyPointOfWhichIsInFrontOfWhatWasDrawnThere() {
		int hiddenCount = 0, shownCount = 0;
		int[][] sizes = {{160, 90}, {161, 91}, {97, 203}, {1, 1}, {2, 3}, {255, 128}};
		for (int trial = 0; trial < 1200; trial++) {
			int[] size = sizes[trial % sizes.length];
			MadePyramid pyramid = new MadePyramid(size[0], size[1], blocks(size[0], size[1]));
			Matrix4f m = new Matrix4f().perspective((float) Math.toRadians(70), (float) size[0] / size[1], 0.05f, 512);
			float x = random.nextFloat() * 40 - 20, y = random.nextFloat() * 40 - 20, z = -random.nextFloat() * 80, r = 0.05f + random.nextFloat() * 3;
			boolean hidden = PartCulling.hidden(m, x, y, z, r, pyramid);
			if (!hidden) {
				shownCount++;
				continue;
			}
			hiddenCount++;
			for (int sample = 0; sample < 400; sample++) {
				float[] c = clip(m, pointIn(x, y, z, r));
				if (!(c[3] > 0 && Math.abs(c[0]) <= c[3] && Math.abs(c[1]) <= c[3]))
					continue;
				float u = c[0] / c[3] * 0.5f + 0.5f, v = c[1] / c[3] * 0.5f + 0.5f, depth = c[2] / c[3] * 0.5f + 0.5f;
				int px = Math.min((int) (u * size[0]), size[0] - 1), py = Math.min((int) (v * size[1]), size[1] - 1);
				assertTrue(depth > pyramid.picture[py * size[0] + px], "trial " + trial + ": a hidden sphere has a point in front of what was drawn at its pixel");
			}
		}
		assertTrue(hiddenCount > 100 && shownCount > 100, "both kinds were tried: " + hiddenCount + " hidden, " + shownCount + " not");
	}

	@Test
	void behindAWallIsHiddenInFrontOfItOrThroughAHoleInItIsNot() {
		int width = 160, height = 90;
		Matrix4f m = new Matrix4f().perspective((float) Math.toRadians(70), (float) width / height, 0.05f, 512);
		// a wall ten blocks ahead, everywhere
		float wall = clip(m, new float[] {0, 0, -10})[2] / clip(m, new float[] {0, 0, -10})[3] * 0.5f + 0.5f;
		float[] picture = new float[width * height];
		java.util.Arrays.fill(picture, wall);
		MadePyramid solid = new MadePyramid(width, height, picture);
		assertTrue(PartCulling.hidden(m, 0, 0, -20, 1, solid), "behind it");
		assertFalse(PartCulling.hidden(m, 0, 0, -5, 1, solid), "in front of it");
		assertFalse(PartCulling.hidden(m, 0, 0, -10.5f, 1, solid), "through it");
		assertFalse(PartCulling.hidden(m, 0, 0, 0.5f, 1, solid), "round the camera");
		// a hole in the middle, a few pixels across
		for (int py = 43; py < 47; py++)
			for (int px = 78; px < 82; px++)
				picture[py * width + px] = 1;
		MadePyramid holed = new MadePyramid(width, height, picture);
		assertFalse(PartCulling.hidden(m, 0, 0, -20, 1, holed), "seen through the hole");
		assertTrue(PartCulling.hidden(m, 15, 0, -20, 1, holed), "away from the hole");
	}
}
