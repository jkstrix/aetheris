package com.comedymonkey.aetheris.terrain;

import org.joml.Matrix4fc;

/**
 * Which of another renderer's instanced parts are drawn into the G-buffer and which are written down for the ray tracer
 * (docs/phases/15-flywheel-parts-out-of-sight.md): Flywheel's, through the engine's Flywheel backend (compat.flywheel),
 * which otherwise drew every instance of every loaded block entity visual every frame, looked at or behind the player,
 * and wrote every vertex of all of them down for the tracer.
 * <p>
 * Each instance is a sphere that holds everything its vertex shader can make of its mesh, worked out here from the bytes
 * the instance is sent to the GPU as, in the way Flywheel's own culling works it out on the GPU from the same bytes (its
 * instance types' cull shaders, flywheel:internal/indirect/cull.glsl), but made sure to hold in every case where the cull
 * shader only nearly holds (see each method). From the spheres, once a frame, on the CPU:
 * <ul>
 * <li>in view: a sphere not wholly outside one of the four side planes of the view the parts are drawn with. The near and
 * far planes are not used: the four side planes meet at the eye, so what they leave out is outside the picture whatever
 * the depth range and whether or not depth is clamped;</li>
 * <li>for the tracer: a sphere that reaches within {@code reach} blocks of the camera, in view or not, since a part behind
 * the camera casts its shadow in front of it.</li>
 * </ul>
 * Each instancer's instances are listed ({@link Lists}): first those for the tracer, so that they are written down one
 * after another as the capture expects, then those only in view. An entry is the instance's index with {@link #IN_VIEW}
 * set when it is to be drawn. Those in view are then tested against the depth pyramid the terrain built from what it drew
 * this frame (shaders/cull/parts.comp, {@link PartOcclusion}), which clears the bit of one hidden behind it; {@link #hidden}
 * is that test as the shader does it, for the tests. Nothing is kept from an earlier frame, so nothing can be missing
 * when the camera turns: the view is this frame's, and the pyramid is of what is drawn this frame.
 * <p>
 * Plain arithmetic, kept apart so that it can be tested without a graphics card. Places are relative to the other
 * renderer's own origin (Flywheel's render origin), as its instances are.
 */
public final class PartCulling {
	/** The bit of an entry that says the instance is to be drawn; the rest is its index in its instancer. */
	public static final int IN_VIEW = 0x80000000;
	/** Floats a sphere takes: its centre's x, y and z, then its radius. */
	public static final int SPHERE = 4;
	/**
	 * What every sphere is made larger by before it is tested against the view, in blocks: a sixteenth of a block, so that
	 * the CPU's arithmetic and the GPU's, which round differently, cannot disagree about a part at the very edge.
	 */
	public static final float MARGIN = 1 / 16f;
	/** Bytes a test for the depth pyramid takes as it is sent (shaders/cull/parts.comp's Test): four floats and the entry. */
	public static final int TEST_BYTES = 20;
	/** How near the camera a corner of a part's box may come, in clip space's w, before the pyramid is not asked about it. */
	public static final float NEAREST_W = 0.05f;

	private PartCulling() {}

	/** A sphere that holds anything at all: the instance is always drawn and always written down. */
	public static void unbounded(float[] out, int at) {
		out[at] = out[at + 1] = out[at + 2] = 0;
		out[at + 3] = Float.POSITIVE_INFINITY;
	}

	/** Whether a sphere is one that can be tested (a finite radius, not below zero, and a finite centre). */
	public static boolean bounded(float[] spheres, int at) {
		float r = spheres[at + 3];
		return r >= 0 && r < Float.POSITIVE_INFINITY && Float.isFinite(spheres[at]) && Float.isFinite(spheres[at + 1]) && Float.isFinite(spheres[at + 2]);
	}

	/**
	 * A part turned about the middle of its block and placed at {@code pos}: Create's rotating and scrolling instances
	 * (create:instance/rotating.vert and scrolling.vert put a vertex v at turn(v - 0.5) + pos + 0.5, by turns that keep
	 * lengths). A point of the model within its sphere (c, r) is no farther than r + |c - 0.5| from the middle of the
	 * block, wherever the turning has taken it, so the sphere is about pos + 0.5 with that radius. (Create's cull shader,
	 * create:instance/cull/rotating.glsl, puts the centre at c + pos with the same radius, which holds the part only while
	 * the model's sphere is about the block's middle; for one that is not, it may leave the tip of a turning part out.)
	 */
	public static void aboutBlockMiddle(float modelX, float modelY, float modelZ, float modelRadius, float posX, float posY, float posZ, float[] out, int at) {
		float dx = modelX - 0.5f, dy = modelY - 0.5f, dz = modelZ - 0.5f;
		set(out, at, posX + 0.5f, posY + 0.5f, posZ + 0.5f, modelRadius + (float) Math.sqrt(dx * dx + dy * dy + dz * dz));
	}

	/**
	 * A part placed by a matrix (column by column, sixteen floats from {@code m}): Flywheel's transformed and posed
	 * instances, Create's fluid and scrolling-transformed ones (each vertex shader puts a vertex at pose times it). The
	 * centre goes where the matrix takes it; the radius is made as long as the longest any length can become under the
	 * matrix's turning and stretching part (see {@link #stretch}). A matrix whose last row is not 0, 0, 0, 1 would make the
	 * vertex a point of perspective, and gives a sphere that holds anything.
	 */
	public static void placedBy(float[] m, float modelX, float modelY, float modelZ, float modelRadius, float[] out, int at) {
		if (m[3] != 0 || m[7] != 0 || m[11] != 0 || m[15] != 1) {
			unbounded(out, at);
			return;
		}
		float x = m[0] * modelX + m[4] * modelY + m[8] * modelZ + m[12];
		float y = m[1] * modelX + m[5] * modelY + m[9] * modelZ + m[13];
		float z = m[2] * modelX + m[6] * modelY + m[10] * modelZ + m[14];
		set(out, at, x, y, z, modelRadius * stretch(m[0], m[1], m[2], m[4], m[5], m[6], m[8], m[9], m[10]));
	}

	/**
	 * As {@link #placedBy}, but with the model first squeezed upright by {@code heightScale} (Create's fluid instances:
	 * create:instance/fluid.vert multiplies a vertex's height by the instance's progress before placing it). The model's
	 * sphere is taken as the box round it, the box's height scaled, and the sphere round that box placed. (Create's cull
	 * shader, create:instance/cull/fluid.glsl, leaves the squeeze out, which holds only while the model sits at height 0.)
	 */
	public static void placedBySqueezed(float[] m, float heightScale, float modelX, float modelY, float modelZ, float modelRadius, float[] out, int at) {
		float low = (modelY - modelRadius) * heightScale, high = (modelY + modelRadius) * heightScale;
		float middle = (low + high) * 0.5f, halfHeight = Math.abs(high - low) * 0.5f;
		// (the box reaches r either side in x and z and halfHeight up and down; the sphere round it reaches its corners)
		placedBy(m, modelX, middle, modelZ, (float) Math.sqrt(2 * modelRadius * modelRadius + halfHeight * halfHeight), out, at);
	}

	/**
	 * A part turned about a pivot by a quaternion and placed (Flywheel's oriented instances: flywheel:instance/oriented.vert
	 * puts a vertex v at rotateByQuaternion(v - pivot, q) + pivot + position). That sum is a turn for a quaternion of
	 * length one; for any other it also stretches, so the radius is made as long as the longest length can become under it,
	 * as it is for a matrix ({@link #stretch}), from the three axes as the shader's sum turns them.
	 */
	public static void oriented(float posX, float posY, float posZ, float pivotX, float pivotY, float pivotZ, float qx, float qy, float qz, float qw, float modelX,
		float modelY, float modelZ, float modelRadius, float[] out, int at) {
		float[] a = rotated(1, 0, 0, qx, qy, qz, qw), b = rotated(0, 1, 0, qx, qy, qz, qw), c = rotated(0, 0, 1, qx, qy, qz, qw);
		float vx = modelX - pivotX, vy = modelY - pivotY, vz = modelZ - pivotZ;
		float x = a[0] * vx + b[0] * vy + c[0] * vz, y = a[1] * vx + b[1] * vy + c[1] * vz, z = a[2] * vx + b[2] * vy + c[2] * vz;
		set(out, at, x + pivotX + posX, y + pivotY + posY, z + pivotZ + posZ, modelRadius * stretch(a[0], a[1], a[2], b[0], b[1], b[2], c[0], c[1], c[2]));
	}

	/** flywheel:util/quaternion.glsl's rotateByQuaternion, for one vector: v + 2 cross(q.xyz, cross(q.xyz, v) + q.w v). */
	static float[] rotated(float vx, float vy, float vz, float qx, float qy, float qz, float qw) {
		float cx = qy * vz - qz * vy + qw * vx, cy = qz * vx - qx * vz + qw * vy, cz = qx * vy - qy * vx + qw * vz;
		return new float[] {vx + 2 * (qy * cz - qz * cy), vy + 2 * (qz * cx - qx * cz), vz + 2 * (qx * cy - qy * cx)};
	}

	/**
	 * A part stretched across and placed, its height kept (Flywheel's entity shadows: flywheel:instance/shadow.vert puts a
	 * vertex at v times (size x, 1, size z) plus pos). The model's sphere is taken as the box round it, the box stretched,
	 * and the sphere round that placed. (Flywheel's cull shader for them leaves the model out and assumes a flat square of
	 * one block from the corner, which is what its shadows' model is.)
	 */
	public static void stretchedFlat(float posX, float posY, float posZ, float sizeX, float sizeZ, float modelX, float modelY, float modelZ, float modelRadius,
		float[] out, int at) {
		float halfX = Math.abs(sizeX) * modelRadius, halfZ = Math.abs(sizeZ) * modelRadius;
		set(out, at, modelX * sizeX + posX, modelY + posY, modelZ * sizeZ + posZ, (float) Math.sqrt(halfX * halfX + modelRadius * modelRadius + halfZ * halfZ));
	}

	/**
	 * The most any length can be made longer by the linear map with these columns: at least its largest singular value.
	 * Worked out as the square root of the largest row sum (of magnitudes) of the map's matrix times itself transposed,
	 * which is never below that matrix's largest eigenvalue (Gershgorin), whose square root the largest singular value is.
	 * For a turn and an even scale it is exactly that scale; for a shear it is a little more than the truth, never less.
	 * (Flywheel's own transformBoundingSphere takes the longest column, which is less than the truth for a shear.)
	 */
	public static float stretch(float a0, float a1, float a2, float b0, float b1, float b2, float c0, float c1, float c2) {
		float aa = a0 * a0 + a1 * a1 + a2 * a2, bb = b0 * b0 + b1 * b1 + b2 * b2, cc = c0 * c0 + c1 * c1 + c2 * c2;
		float ab = Math.abs(a0 * b0 + a1 * b1 + a2 * b2), ac = Math.abs(a0 * c0 + a1 * c1 + a2 * c2), bc = Math.abs(b0 * c0 + b1 * c1 + b2 * c2);
		float most = Math.max(aa + ab + ac, Math.max(ab + bb + bc, ac + bc + cc));
		// (a hair more, for the rounding of the sums)
		return (float) Math.sqrt(most) * 1.0001f;
	}

	private static void set(float[] out, int at, float x, float y, float z, float r) {
		out[at] = x;
		out[at + 1] = y;
		out[at + 2] = z;
		out[at + 3] = r;
		if (!bounded(out, at))
			unbounded(out, at);
	}

	/**
	 * The four side planes of a view, from the matrix the parts are drawn with (from their places to clip space), each of
	 * length one: a point is inside where x, y and z with the plane's normal plus its distance is not below zero.
	 */
	public static final class View {
		private final float[] planes = new float[16];

		public View set(Matrix4fc m) {
			// (clip w plus or minus clip x, then y: the sides where |x| = w and |y| = w)
			plane(0, m.m03() + m.m00(), m.m13() + m.m10(), m.m23() + m.m20(), m.m33() + m.m30());
			plane(1, m.m03() - m.m00(), m.m13() - m.m10(), m.m23() - m.m20(), m.m33() - m.m30());
			plane(2, m.m03() + m.m01(), m.m13() + m.m11(), m.m23() + m.m21(), m.m33() + m.m31());
			plane(3, m.m03() - m.m01(), m.m13() - m.m11(), m.m23() - m.m21(), m.m33() - m.m31());
			return this;
		}

		private void plane(int i, float x, float y, float z, float w) {
			float length = (float) Math.sqrt(x * x + y * y + z * z);
			if (!(length > 0)) {
				// (a matrix that makes no sense: let everything be in view)
				x = y = z = 0;
				w = 1;
				length = 1;
			}
			planes[i * 4] = x / length;
			planes[i * 4 + 1] = y / length;
			planes[i * 4 + 2] = z / length;
			planes[i * 4 + 3] = w / length;
		}

		/** Whether a sphere is not wholly outside any of the four planes (made larger by {@link #MARGIN} first). */
		public boolean holds(float x, float y, float z, float radius) {
			float reach = -(radius + MARGIN);
			for (int i = 0; i < 16; i += 4)
				if (planes[i] * x + planes[i + 1] * y + planes[i + 2] * z + planes[i + 3] < reach)
					return false;
			return true;
		}
	}

	/** Whether a sphere reaches within {@code reach} of a point (the camera). */
	public static boolean within(float x, float y, float z, float radius, float cameraX, float cameraY, float cameraZ, float reach) {
		float dx = x - cameraX, dy = y - cameraY, dz = z - cameraZ, most = reach + radius + MARGIN;
		return !(dx * dx + dy * dy + dz * dz > most * most);
	}

	/**
	 * One instancer's place in this frame's list: where its entries begin, how many there are, how many of them, the first,
	 * are written down for the tracer this frame (none when it is not written down this frame), and how many of its
	 * instances are within the reach at all (whose parts the tracer is to have, written down now or kept from before).
	 */
	public record Listed(int base, int count, int captured, int inReach) {}

	/**
	 * Decides whether an instancer is written down this frame, given which of its instances are within the reach (their
	 * indices, the first {@code count} of {@code inReach}, in order) and whether any of them moves by itself (turns or
	 * scrolls in its vertex shader). The array is the lists' own, good only for the call.
	 */
	@FunctionalInterface
	public interface Decider {
		boolean capture(int[] inReach, int count, boolean anyMoving);
	}

	/** Writes down every instancer that has anything within the reach, every frame. */
	public static final Decider ALWAYS = (inReach, count, anyMoving) -> count > 0;

	/**
	 * This frame's entries for every instancer that is listed, one after another, and the tests for the depth pyramid of
	 * those in view. Grows as it is needed and is used again frame after frame. Render thread only.
	 */
	public static final class Lists {
		private int[] entries = new int[1024];
		private float[] tests = new float[1024 * 4];
		private int[] testEntries = new int[1024];
		private byte[] marks = new byte[1024];
		private int[] reachIndices = new int[1024];
		private int size, testCount;
		private final View view = new View();
		private float cameraX, cameraY, cameraZ, reach;
		private boolean capturing;
		/** For the report: instances listed, of them in view, written down this frame, and within the reach. */
		private int instances, inView, captured, inReach;

		/**
		 * A new frame.
		 *
		 * @param viewProjection the matrix the parts are drawn with, from their places to clip space
		 * @param reach          how far from the camera parts are written down for the tracer; below zero for none at all
		 */
		public void begin(Matrix4fc viewProjection, float cameraX, float cameraY, float cameraZ, float reach) {
			view.set(viewProjection);
			this.cameraX = cameraX;
			this.cameraY = cameraY;
			this.cameraZ = cameraZ;
			this.reach = reach;
			capturing = reach >= 0;
			size = testCount = 0;
			instances = inView = captured = inReach = 0;
		}

		/**
		 * Lists an instancer's instances, {@code count} spheres of {@link #SPHERE} floats from the start of {@code spheres},
		 * every one within the reach written down: those for the tracer first, in the order of their indices, then those
		 * only in view.
		 */
		public Listed add(float[] spheres, int count) {
			return add(spheres, null, count, ALWAYS);
		}

		/**
		 * The same, with the instancer written down this frame only when {@code decider} says so: then those within the
		 * reach first, then those only in view; otherwise only those in view, in the order of their indices.
		 *
		 * @param moving for each instance, not 0 when it moves by itself in its vertex shader; null for none that do
		 */
		public Listed add(float[] spheres, byte[] moving, int count, Decider decider) {
			int base = size;
			grow(size + count);
			if (marks.length < count)
				marks = new byte[Math.max(count, marks.length * 2)];
			if (reachIndices.length < count)
				reachIndices = new int[Math.max(count, reachIndices.length * 2)];
			int reached = 0;
			boolean anyMoving = false;
			for (int i = 0; i < count; i++) {
				int at = i * SPHERE;
				float x = spheres[at], y = spheres[at + 1], z = spheres[at + 2], r = spheres[at + 3];
				boolean seen = view.holds(x, y, z, r), kept = capturing && within(x, y, z, r, cameraX, cameraY, cameraZ, reach);
				marks[i] = (byte) ((seen ? 1 : 0) | (kept ? 2 : 0));
				if (kept) {
					reachIndices[reached++] = i;
					anyMoving |= moving != null && moving[i] != 0;
				}
			}
			boolean writing = reached > 0 && decider.capture(reachIndices, reached, anyMoving);
			if (writing)
				for (int k = 0; k < reached; k++) {
					int i = reachIndices[k];
					entry(i, (marks[i] & 1) != 0, spheres, i * SPHERE);
				}
			int forTracer = size - base;
			for (int i = 0; i < count; i++)
				if (writing ? marks[i] == 1 : (marks[i] & 1) != 0)
					entry(i, true, spheres, i * SPHERE);
			instances += count;
			captured += forTracer;
			inReach += reached;
			return new Listed(base, size - base, forTracer, reached);
		}

		private void entry(int index, boolean seen, float[] spheres, int at) {
			int place = size++;
			entries[place] = index | (seen ? IN_VIEW : 0);
			if (!seen)
				return;
			inView++;
			// (a sphere that holds anything cannot be hidden: it is drawn without being asked about)
			if (!bounded(spheres, at))
				return;
			if (tests.length < (testCount + 1) * 4) {
				tests = java.util.Arrays.copyOf(tests, tests.length * 2);
				testEntries = java.util.Arrays.copyOf(testEntries, testEntries.length * 2);
			}
			System.arraycopy(spheres, at, tests, testCount * 4, 4);
			testEntries[testCount++] = place;
		}

		private void grow(int needed) {
			if (entries.length < needed)
				entries = java.util.Arrays.copyOf(entries, Math.max(needed, entries.length * 2));
		}

		/** How many entries there are this frame. */
		public int size() {
			return size;
		}

		/** The entry at a place. */
		public int entry(int place) {
			return entries[place];
		}

		/** How many tests for the depth pyramid there are this frame. */
		public int testCount() {
			return testCount;
		}

		/** A test's sphere, its {@code part}th float (x, y, z, radius), and the place of its entry. */
		public float test(int test, int part) {
			return tests[test * 4 + part];
		}

		public int testEntry(int test) {
			return testEntries[test];
		}

		/** The entries as they are sent, four bytes each, from the buffer's start. */
		public void putEntries(java.nio.ByteBuffer into) {
			for (int i = 0; i < size; i++)
				into.putInt(i * 4, entries[i]);
		}

		/** The tests as they are sent, {@link #TEST_BYTES} each, from the buffer's start. */
		public void putTests(java.nio.ByteBuffer into) {
			for (int i = 0; i < testCount; i++) {
				int at = i * TEST_BYTES;
				into.putFloat(at, tests[i * 4]).putFloat(at + 4, tests[i * 4 + 1]).putFloat(at + 8, tests[i * 4 + 2]).putFloat(at + 12, tests[i * 4 + 3])
					.putInt(at + 16, testEntries[i]);
			}
		}

		/** Instances listed this frame. */
		public int instances() {
			return instances;
		}

		/** Of them, how many are in view (before the depth pyramid). */
		public int inView() {
			return inView;
		}

		/** Of them, how many are written down for the tracer this frame. */
		public int captured() {
			return captured;
		}

		/** Of them, how many are within the reach (the tracer has their parts, written down now or before). */
		public int inReach() {
			return inReach;
		}
	}

	/** A depth pyramid as shaders/cull/parts.comp reads it: each level half the one before (rounded down, never below 1). */
	public interface Pyramid {
		/** The largest level's size. */
		int width();

		int height();

		int levels();

		/** The farthest depth (0 to 1) of the region a texel of a level covers. */
		float farthest(int level, int x, int y);
	}

	/**
	 * Whether everything already drawn where the sphere appears on screen is nearer than the nearest point of the box round
	 * it: shaders/cull/parts.comp's test, written again for the CPU so that it can be tried against a made-up pyramid. The
	 * box's eight corners are projected; one at or behind the camera (w at most {@link #NEAREST_W}) makes it not hidden, as
	 * it may fill the screen. The rectangle they cover is read at the level where it is at most one texel each way, so
	 * that four texels cover it, and the farthest of the four is compared with the nearest corner's depth.
	 */
	public static boolean hidden(Matrix4fc m, float x, float y, float z, float radius, Pyramid pyramid) {
		float fromX = 1, fromY = 1, toX = 0, toY = 0, nearest = 1;
		for (int i = 0; i < 8; i++) {
			float cx = x + ((i & 1) == 0 ? -radius : radius), cy = y + ((i >> 1 & 1) == 0 ? -radius : radius), cz = z + ((i >> 2 & 1) == 0 ? -radius : radius);
			float clipX = m.m00() * cx + m.m10() * cy + m.m20() * cz + m.m30();
			float clipY = m.m01() * cx + m.m11() * cy + m.m21() * cz + m.m31();
			float clipZ = m.m02() * cx + m.m12() * cy + m.m22() * cz + m.m32();
			float clipW = m.m03() * cx + m.m13() * cy + m.m23() * cz + m.m33();
			if (clipW <= NEAREST_W)
				return false;
			float px = clipX / clipW * 0.5f + 0.5f, py = clipY / clipW * 0.5f + 0.5f, pz = clipZ / clipW * 0.5f + 0.5f;
			fromX = Math.min(fromX, px);
			fromY = Math.min(fromY, py);
			toX = Math.max(toX, px);
			toY = Math.max(toY, py);
			nearest = Math.min(nearest, pz);
		}
		fromX = clamp01(fromX);
		fromY = clamp01(fromY);
		toX = clamp01(toX);
		toY = clamp01(toY);
		float texels = Math.max(Math.max((toX - fromX) * pyramid.width(), (toY - fromY) * pyramid.height()), 1);
		int level = Math.min(Math.max((int) Math.ceil(Math.log(texels) / Math.log(2)), 0), pyramid.levels() - 1);
		int width = Math.max(1, pyramid.width() >> level), height = Math.max(1, pyramid.height() >> level);
		int ax = clampTo((int) (fromX * width), width), ay = clampTo((int) (fromY * height), height);
		int bx = clampTo((int) (toX * width), width), by = clampTo((int) (toY * height), height);
		float farthest = Math.max(Math.max(pyramid.farthest(level, ax, ay), pyramid.farthest(level, bx, ay)),
			Math.max(pyramid.farthest(level, ax, by), pyramid.farthest(level, bx, by)));
		return nearest > farthest;
	}

	private static float clamp01(float value) {
		return Math.min(Math.max(value, 0), 1);
	}

	private static int clampTo(int value, int size) {
		return Math.min(Math.max(value, 0), size - 1);
	}
}
