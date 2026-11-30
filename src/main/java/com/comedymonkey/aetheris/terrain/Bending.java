package com.comedymonkey.aetheris.terrain;

import java.nio.ByteBuffer;

import org.joml.Matrix4fc;

import com.comedymonkey.aetheris.mesh.TerrainVertex;

/**
 * Where on the screen the picture may be bent this frame (terrain/resolve.frag, docs/phases/14-far-terrain-in-the-ray-scene.md,
 * RT17), worked out on the CPU so that the lighting pass looks for what bends the picture only where something can.
 * <p>
 * Two things bend it, both part of the look. The heat over lava: a pixel is drawn from beside itself when lava lies a
 * little way below it on the screen, nearer than itself and within {@link #HOT_REACH} blocks of the camera. And the
 * portals: a pixel is drawn from beside itself when, a fixed number of pixels to one side of it, the G-buffer holds a
 * Nether portal's frame (a quarter in the normal's spare number) or the End portal's surface (252 or 253 of 255 in the
 * glow). Each looks a bounded number of pixels away for marks the G-buffer can hold only where certain quads were drawn;
 * so where none of those quads can have been drawn within that many pixels, the look changes nothing, and the pass need
 * not look at all. Which quads can leave which mark:
 * <ul>
 * <li>a glow of 255 (lava to the heat): only a fluid that gives light, flags {@code FLAG_FLUID | FLAG_EMITS_WHOLE}
 * (terrain/gbuffer.frag gives such a quad 1.0 and everything else less), or far terrain's quads that give the strongest
 * light (far/terrain.frag, light 15);</li>
 * <li>a quarter in the normal's spare number: only quads marked {@code FLAG_RIFT} (the obsidian round a Nether portal);</li>
 * <li>252 or 253 in the glow: the End portal's surface (material {@link #END_OCEAN}, not a fluid), and nothing else as
 * long as no texture's specular map gives light: a LabPBR map whose alpha is under 255 can be sampled to any value
 * between, 252 and 253 among them, and there the region is the whole screen, as it was.</li>
 * </ul>
 * The regions are boxes of the world's blocks projected with the very matrix the G-buffer was drawn with, a pixel wider
 * all round than the projection, and then widened by as far as the pass looks: inclusive rectangles of pixels.
 */
public final class Bending {
	/** Kinds of mark, as bits. */
	public static final int PORTAL = 1, HEAT = 2;
	/** The material number of the End portal's surface (integration.terrain.McTerrainSource, terrain/gbuffer.frag). */
	public static final int END_OCEAN = 32;
	/**
	 * Lava farther than this many blocks from the camera bends nothing: terrain/resolve.frag fades the heat out over
	 * smoothstep(20, 56), which is exactly 0 from 56 on.
	 */
	public static final float HOT_REACH = 56;
	/** How many rows of 1080 the heat looks down the screen from a pixel (its farthest tap), and the portals to each side. */
	public static final float HEAT_LOOKS = 90, PORTAL_LOOKS = 26;
	/** A box with nothing in it. */
	private static final float NONE = Float.POSITIVE_INFINITY;

	/** The heat's region and the portals', each x0, y0, x1, y1 in pixels, inclusive; empty when x0 > x1. */
	private final int[] heat = new int[4], portal = new int[4];
	private int width, height;
	private final float[] corner = new float[4];

	public Bending() {
		clear(heat);
		clear(portal);
	}

	private static void clear(int[] rect) {
		rect[0] = rect[1] = 1;
		rect[2] = rect[3] = 0;
	}

	/**
	 * Which marks a solid mesh's quads can leave in the G-buffer, and where: null if none can; else twelve numbers, the box
	 * (least x, y, z, then greatest) of the quads that can bend the portals' way and then of those that can be lava, in
	 * the section's own blocks, each box empty (least infinite) if there are none of it. Every corner of a quad is looked at:
	 * the G-buffer takes a quad's flags and material from whichever corner the triangle is drawn by.
	 *
	 * @param quads    packed as mesh.TerrainVertex, four vertices a quad, from its start
	 * @param vertices how many
	 */
	public static float[] marks(ByteBuffer quads, int vertices) {
		float[] box = null;
		for (int quad = 0; quad + 4 <= vertices; quad += 4) {
			int kinds = 0;
			for (int corner = 0; corner < 4; corner++)
				kinds |= kinds(quads, (quad + corner) * TerrainVertex.BYTES);
			if (kinds == 0)
				continue;
			if (box == null)
				box = empty();
			for (int corner = 0; corner < 4; corner++) {
				int at = (quad + corner) * TerrainVertex.BYTES;
				float x = TerrainVertex.unpackPosition(quads.getShort(at)), y = TerrainVertex.unpackPosition(quads.getShort(at + 2)),
					z = TerrainVertex.unpackPosition(quads.getShort(at + 4));
				if ((kinds & PORTAL) != 0)
					grow(box, 0, x, y, z);
				if ((kinds & HEAT) != 0)
					grow(box, 6, x, y, z);
			}
		}
		return box;
	}

	/** The marks one vertex's flags and material say its quad can leave. */
	static int kinds(ByteBuffer quads, int at) {
		int flags = quads.get(at + 19) & 0xFF, material = quads.getShort(at + 6) & 0xFFFF;
		int kinds = 0;
		if ((flags & TerrainVertex.FLAG_RIFT) != 0 || material == END_OCEAN && (flags & TerrainVertex.FLAG_FLUID) == 0)
			kinds |= PORTAL;
		int lava = TerrainVertex.FLAG_FLUID | TerrainVertex.FLAG_EMITS_WHOLE;
		if ((flags & lava) == lava)
			kinds |= HEAT;
		return kinds;
	}

	/** Twelve numbers: two boxes with nothing in them. */
	public static float[] empty() {
		return new float[] {NONE, NONE, NONE, -NONE, -NONE, -NONE, NONE, NONE, NONE, -NONE, -NONE, -NONE};
	}

	/** Makes the box at {@code from} of these twelve take in a point. */
	public static void grow(float[] box, int from, float x, float y, float z) {
		box[from] = Math.min(box[from], x);
		box[from + 1] = Math.min(box[from + 1], y);
		box[from + 2] = Math.min(box[from + 2], z);
		box[from + 3] = Math.max(box[from + 3], x);
		box[from + 4] = Math.max(box[from + 4], y);
		box[from + 5] = Math.max(box[from + 5], z);
	}

	/** Whether the box at {@code from} of these twelve has anything in it. */
	public static boolean has(float[] box, int from) {
		return box[from] <= box[from + 3];
	}

	/**
	 * A new frame: both regions empty.
	 *
	 * @param width  the G-buffer's size, in pixels
	 */
	public void begin(int width, int height) {
		this.width = width;
		this.height = height;
		clear(heat);
		clear(portal);
	}

	/** The whole screen, for both kinds: what the pass did before there were regions. */
	public void everywhere() {
		whole(heat);
		whole(portal);
	}

	/** The whole screen for the portals' kind (a texture's specular map gives light: see the class's notes). */
	public void portalEverywhere() {
		whole(portal);
	}

	private void whole(int[] rect) {
		rect[0] = rect[1] = 0;
		rect[2] = Math.max(width - 1, 0);
		rect[3] = Math.max(height - 1, 0);
	}

	/**
	 * A box of the world, relative to the camera, in which quads that can leave these marks may have been drawn this frame.
	 *
	 * @param kinds          {@link #PORTAL}, {@link #HEAT} or both
	 * @param viewProjection the matrix the G-buffer was drawn with this frame (its jitter and all), from camera-relative
	 *                       position to clip space
	 */
	public void add(int kinds, Matrix4fc viewProjection, float x0, float y0, float z0, float x1, float y1, float z1) {
		if (kinds == 0 || !(x0 <= x1 && y0 <= y1 && z0 <= z1))
			return;
		// (lava farther off than the heat reaches changes nothing, wherever it is on the screen)
		if ((kinds & HEAT) != 0 && nearest(x0, y0, z0, x1, y1, z1) >= HOT_REACH + 1)
			kinds &= ~HEAT;
		if (kinds == 0)
			return;
		int[] covers = new int[4];
		if (!covers(viewProjection, x0, y0, z0, x1, y1, z1, covers))
			return;
		if ((kinds & PORTAL) != 0)
			join(portal, covers);
		if ((kinds & HEAT) != 0)
			join(heat, covers);
	}

	/** How far the nearest point of a box is from the camera (0 inside it). */
	static float nearest(float x0, float y0, float z0, float x1, float y1, float z1) {
		float dx = Math.max(Math.max(x0, -x1), 0), dy = Math.max(Math.max(y0, -y1), 0), dz = Math.max(Math.max(z0, -z1), 0);
		return (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
	}

	private static void join(int[] rect, int[] more) {
		if (rect[0] > rect[2]) {
			System.arraycopy(more, 0, rect, 0, 4);
			return;
		}
		rect[0] = Math.min(rect[0], more[0]);
		rect[1] = Math.min(rect[1], more[1]);
		rect[2] = Math.max(rect[2], more[2]);
		rect[3] = Math.max(rect[3], more[3]);
	}

	/**
	 * The pixels a box can cover when drawn with this matrix, as a rectangle (x0, y0, x1, y1, inclusive, within the
	 * screen): the projection of its eight corners, a pixel wider all round (a pixel is drawn when its middle is inside a
	 * triangle; the margin also takes in far terrain's quads, drawn a fifth of a pixel larger, and any rounding between
	 * this and the GPU). A box partly behind the camera may cover any of the screen.
	 *
	 * @return false when it covers none of the screen
	 */
	boolean covers(Matrix4fc matrix, float x0, float y0, float z0, float x1, float y1, float z1, int[] out) {
		if (width <= 0 || height <= 0)
			return false;
		float least = Float.POSITIVE_INFINITY, leastY = Float.POSITIVE_INFINITY, most = Float.NEGATIVE_INFINITY, mostY = Float.NEGATIVE_INFINITY;
		int behind = 0, left = 0, right = 0, below = 0, above = 0;
		for (int c = 0; c < 8; c++) {
			project(matrix, (c & 1) == 0 ? x0 : x1, (c & 2) == 0 ? y0 : y1, (c & 4) == 0 ? z0 : z1);
			float w = corner[3];
			// (wholly on the outside of one of the view's sides: nothing of it is drawn)
			left += corner[0] < -w ? 1 : 0;
			right += corner[0] > w ? 1 : 0;
			below += corner[1] < -w ? 1 : 0;
			above += corner[1] > w ? 1 : 0;
			if (w <= 1.0e-4f) {
				behind++;
				continue;
			}
			float px = (corner[0] / w * 0.5f + 0.5f) * width, py = (corner[1] / w * 0.5f + 0.5f) * height;
			least = Math.min(least, px);
			most = Math.max(most, px);
			leastY = Math.min(leastY, py);
			mostY = Math.max(mostY, py);
		}
		if (behind == 8 || left == 8 || right == 8 || below == 8 || above == 8)
			return false;
		if (behind > 0) {
			out[0] = out[1] = 0;
			out[2] = width - 1;
			out[3] = height - 1;
			return true;
		}
		out[0] = Math.max((int) Math.floor(least) - 1, 0);
		out[1] = Math.max((int) Math.floor(leastY) - 1, 0);
		out[2] = Math.min((int) Math.ceil(most) + 1, width - 1);
		out[3] = Math.min((int) Math.ceil(mostY) + 1, height - 1);
		return out[0] <= out[2] && out[1] <= out[3];
	}

	private void project(Matrix4fc m, float x, float y, float z) {
		corner[0] = m.m00() * x + m.m10() * y + m.m20() * z + m.m30();
		corner[1] = m.m01() * x + m.m11() * y + m.m21() * z + m.m31();
		corner[2] = m.m02() * x + m.m12() * y + m.m22() * z + m.m32();
		corner[3] = m.m03() * x + m.m13() * y + m.m23() * z + m.m33();
	}

	/**
	 * The heat's region, as terrain/resolve.frag reads it (uBendHeat): every pixel whose taps, straight down the screen
	 * up to {@link #HEAT_LOOKS} rows of 1080, can fall on lava's pixels. Empty when x0 > x1.
	 */
	public int[] heat() {
		int[] out = heat.clone();
		if (out[0] <= out[2])
			out[3] = Math.min(out[3] + reach(HEAT_LOOKS), Math.max(height - 1, 0));
		return out;
	}

	/**
	 * The portals' region, as terrain/resolve.frag reads it (uBendPortal): every pixel whose taps, {@link #PORTAL_LOOKS}
	 * rows of 1080 to each side, can fall on a portal's marks. Empty when x0 > x1.
	 */
	public int[] portal() {
		int[] out = portal.clone();
		if (out[0] <= out[2]) {
			int by = reach(PORTAL_LOOKS);
			out[0] = Math.max(out[0] - by, 0);
			out[1] = Math.max(out[1] - by, 0);
			out[2] = Math.min(out[2] + by, Math.max(width - 1, 0));
			out[3] = Math.min(out[3] + by, Math.max(height - 1, 0));
		}
		return out;
	}

	/** How many pixels the pass looks for so many rows of 1080, as it works it out (int(rows * height / 1080)), and one more. */
	int reach(float rows) {
		float unit = height / 1080.0f;
		return (int) (rows * unit) + 1;
	}

	/** The two regions in words, for the overlay. */
	public String describe() {
		return "heat " + words(heat()) + ", portals " + words(portal());
	}

	private String words(int[] rect) {
		if (rect[0] > rect[2])
			return "none";
		long pixels = (long) (rect[2] - rect[0] + 1) * (rect[3] - rect[1] + 1);
		return String.format(java.util.Locale.ROOT, "%dx%d px (%.0f%%)", rect[2] - rect[0] + 1, rect[3] - rect[1] + 1, 100.0 * pixels / Math.max(1L, (long) width * height));
	}
}
