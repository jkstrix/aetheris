package com.comedymonkey.aetheris.integration;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

import org.joml.Matrix4f;
import org.joml.Vector3f;

import com.comedymonkey.aetheris.terrain.ShapeLooks;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;

/**
 * Takes what renderers draw and writes down its quads for the ray tracer (terrain.SunTracer.setEntities and its like):
 * where their corners are, three 32-bit floats a corner, and how each quad looks (terrain.ShapeLooks): the mean colour of
 * the part of its texture it shows, times its vertices' colour, the light it is drawn in, and which way it faces. Nothing
 * is drawn. Used by EntityCapture and BlockEntityCapture.
 * <p>
 * Each render type a renderer asks for gets a lane of its own ({@link #lane}), which gathers a quad's four corners, with
 * their texture places, colours and light, and writes the quad down once it is whole: at the next corner it is given, or
 * when the thing being drawn is finished ({@link #thing}, {@link #finish}). So a renderer may write to two buffers in
 * turn (an enchanted item writes each corner to its glint's buffer and its own; with one buffer for both, every corner
 * was written twice and the item's quads came out as nothing), and a quad's last corner keeps the colour and light set
 * after it.
 * <p>
 * Two things change what is written beside the bare shape:
 * <ul>
 * <li>A small quad whose texture is partly holes where it shows it (no more than {@link #PIECE_MOST_SIDE} texels a side,
 * less than {@link #WHOLE_FROM} covered) is given as the parts of it that are covered, a strip for each run of covered
 * texels along a row (at most {@link #MOST_PIECES} of them), each with its own colour: an item lying about or held, drawn
 * as one square with its picture on it, is mirrored and casts its shadow as its own outline, not as a square of its mean
 * colour (the owner, 2026-12-07, of items floating on water: "reflections are sqaures"). One with nothing covered is left
 * out.</li>
 * <li>Any other quad whose texture is mostly holes where it shows it (less than {@link #LEAST_COVERED} of it covered) is
 * left out: the outer layer of a player's skin where the skin has nothing there, the parts of a glowing-eyes texture that
 * are not eyes. It neither casts a shadow nor is mirrored. Until a texture has been read its quads are all kept.</li>
 * <li>Many creatures and block entities are drawn as a model and then the same model again with another texture over it
 * (a villager's clothes, a horse's markings, a banner's patterns): those quads lie exactly on the model's own, and a ray
 * would meet the one or the other by chance, a speckle of both. So the quads of each further render type a thing is
 * drawn with are moved out along the way they face, a {@link #LAYER_STEP} more for each, and the last drawn is met
 * first, as it is the one seen in the game.</li>
 * </ul>
 * A writer may keep what the capture before wrote down ({@link #ShapeWriter(int, boolean)}), so that what has not changed
 * since can be copied from there rather than drawn again (ReusedShapes).
 * <p>
 * What it costs (docs/phases/15-cost-of-entities-in-the-ray-scene.md): the game's models give a corner in one call, which
 * a lane takes in one call too (the game's own default would make six of it, one for each part of the corner); a corner's
 * normal, which nothing here reads, is not turned by the pose; and a quad's corners and look go into memory in one go
 * each. The bytes written are the same as they were (ShapeWriterBytesTest).
 * <p>
 * Render thread only.
 */
final class ShapeWriter {
	/** Bytes a quad's corners take: four corners of three floats. */
	static final int QUAD_BYTES = 4 * 3 * Float.BYTES;
	/** A quad less covered than this, where its texture is known, is left out. */
	static final float LEAST_COVERED = 0.25f;
	/**
	 * A quad showing no more texels than this a side, and less covered than {@link #WHOLE_FROM}, is given in pieces, at most
	 * {@link #MOST_PIECES} of them (more, and it is given whole, as before).
	 */
	static final int PIECE_MOST_SIDE = 32, MOST_PIECES = 64;
	static final float WHOLE_FROM = 0.95f;
	/**
	 * How far, in blocks, each further layer of a thing's drawing is moved out over the one before: a millimetre, thirty
	 * times the step between floats at the farthest a mirrored ray goes (256 blocks), and too little to see.
	 */
	static final float LAYER_STEP = 1f / 1024;
	/** No more lanes are kept than this; past it they are forgotten and made again (a mod that makes a render type each time it draws). */
	private static final int MOST_LANES = 4096;

	/** Takes what is not to be kept (lines, writing, light that is not a thing), and keeps none of it. */
	static final VertexConsumer NOTHING = new VertexConsumer() {
		@Override
		public VertexConsumer addVertex(float x, float y, float z) {
			return this;
		}

		@Override
		public VertexConsumer setColor(int red, int green, int blue, int alpha) {
			return this;
		}

		@Override
		public VertexConsumer setUv(float u, float v) {
			return this;
		}

		@Override
		public VertexConsumer setUv1(int u, int v) {
			return this;
		}

		@Override
		public VertexConsumer setUv2(int u, int v) {
			return this;
		}

		@Override
		public VertexConsumer setNormal(float x, float y, float z) {
			return this;
		}

		// (nothing is kept, so a corner given whole, or turned by a pose, need not be looked at)
		@Override
		public void addVertex(float x, float y, float z, int argb, float u, float v, int overlay, int packedLight, float normalX, float normalY, float normalZ) {}

		@Override
		public VertexConsumer addVertex(Matrix4f pose, float x, float y, float z) {
			return this;
		}

		@Override
		public VertexConsumer setNormal(PoseStack.Pose pose, float x, float y, float z) {
			return this;
		}
	};

	/** Where lanes find the mean colours of their textures (TextureLooks in the game). */
	interface Textures {
		/**
		 * The means of a texture, by the key {@link #lane} was given for it; null where it is not known yet (it is asked
		 * again in a later capture); {@link TextureMeans#NONE} where it will never be.
		 */
		TextureMeans means(Object texture);
	}

	private final int mostQuads;
	private final boolean keepsLast;
	/** This capture's corners and looks, and (when the last is kept) the last capture's: swapped as a capture begins. */
	private ByteBuffer corners, looks, lastCorners, lastLooks;
	/** The same memory as floats and as words, for writing a quad's corners and its look in one go each. */
	private FloatBuffer cornerFloats, lastCornerFloats;
	private IntBuffer lookWords, lastLookWords;
	private int lastQuads;
	private final Map<Object, Lane> lanes = new IdentityHashMap<>();
	/** The lanes written to while the present thing has been drawn: to be finished with it. */
	private final ArrayList<Lane> busy = new ArrayList<>();
	/** The textures found not yet known in this capture, by the keys their lanes were given. */
	private final ArrayList<Object> unknownTextures = new ArrayList<>();
	private final float[] mean = new float[4], pieceMean = new float[4], quadCorners = new float[12];
	/** A partly covered quad's runs of covered texels: row, first and one past the last texel, three numbers each. */
	private final int[] runs = new int[MOST_PIECES * 3];
	/** The corners of a thing being moved (copyLastMoved), grown as needed. */
	private float[] moving = new float[1024];
	private Textures textures = texture -> TextureMeans.NONE;
	private int quads, capture, thing, layers, unknownQuads;
	private boolean full;

	ShapeWriter(int mostQuads) {
		this(mostQuads, false);
	}

	/**
	 * @param keepLast whether what a capture wrote down is kept through the next, to be copied from ({@link #copyLast}) and
	 *                 compared with ({@link #sameAsLast}): twice the memory
	 */
	ShapeWriter(int mostQuads, boolean keepLast) {
		this.mostQuads = mostQuads;
		keepsLast = keepLast;
		corners = cornersFor(mostQuads);
		looks = looksFor(mostQuads);
		cornerFloats = corners.asFloatBuffer();
		lookWords = looks.asIntBuffer();
		if (keepLast) {
			lastCorners = cornersFor(mostQuads);
			lastLooks = looksFor(mostQuads);
			lastCornerFloats = lastCorners.asFloatBuffer();
			lastLookWords = lastLooks.asIntBuffer();
		}
	}

	private static ByteBuffer cornersFor(int mostQuads) {
		return ByteBuffer.allocateDirect(Math.max(mostQuads, 1) * QUAD_BYTES).order(ByteOrder.nativeOrder());
	}

	private static ByteBuffer looksFor(int mostQuads) {
		return ByteBuffer.allocateDirect(Math.max(mostQuads, 1) * ShapeLooks.BYTES).order(ByteOrder.nativeOrder());
	}

	/**
	 * A capture begins: everything written down before is forgotten (or, by a writer that keeps the last, kept as the
	 * last), and textures are looked up in {@code textures}.
	 */
	void begin(Textures textures) {
		if (keepsLast) {
			ByteBuffer swapCorners = corners, swapLooks = looks;
			corners = lastCorners;
			looks = lastLooks;
			lastCorners = swapCorners;
			lastLooks = swapLooks;
			FloatBuffer swapFloats = cornerFloats;
			cornerFloats = lastCornerFloats;
			lastCornerFloats = swapFloats;
			IntBuffer swapWords = lookWords;
			lookWords = lastLookWords;
			lastLookWords = swapWords;
			lastQuads = quads;
		}
		busy.clear();
		unknownTextures.clear();
		this.textures = textures;
		quads = 0;
		full = false;
		unknownQuads = 0;
		capture++;
		thing();
	}

	/** The thing drawn so far is finished (its last quads are written down), and another begins. */
	void thing() {
		for (int i = 0; i < busy.size(); i++)
			busy.get(i).finish();
		busy.clear();
		thing++;
		layers = 0;
	}

	/**
	 * The thing being drawn is given up, its drawing having thrown part of the way through: its quads written down from
	 * the {@code from}th on are taken back, those still being gathered are dropped, and another thing begins. (The count
	 * of quads with a texture not yet known is not taken back: at worst the capture is taken again once it is known.)
	 */
	void abandon(int from) {
		for (int i = 0; i < busy.size(); i++)
			busy.get(i).vertices = 0;
		busy.clear();
		if (from < quads)
			quads = from;
		thing++;
		layers = 0;
	}

	/** The capture is finished: the last quads are written down. @return how many quads there are */
	int finish() {
		thing();
		return quads;
	}

	/**
	 * Where a render type's quads are to be written: the same lane each time it is asked for the same type.
	 *
	 * @param type    the render type, kept apart from others by identity
	 * @param texture what {@link Textures} knows its texture by; null for a texture that cannot be known (its quads are a
	 *                mid grey)
	 */
	VertexConsumer lane(Object type, Object texture) {
		Lane lane = lanes.get(type);
		if (lane == null) {
			if (lanes.size() >= MOST_LANES)
				lanes.clear();
			lane = new Lane(texture);
			lanes.put(type, lane);
		}
		return lane;
	}

	/** How many whole quads have been written down. */
	int quads() {
		return quads;
	}

	/** Whether quads were let go of for want of room since the capture began. */
	boolean full() {
		return full;
	}

	/**
	 * Whether some texture was not yet known, so that its quads are kept whole and grey: the capture is to be taken again
	 * once it is ({@link #texturesNowKnown}).
	 */
	boolean unknown() {
		return unknownQuads > 0;
	}

	/** How many quads have come with a texture not yet known since the capture began (written down or not). */
	int unknownQuads() {
		return unknownQuads;
	}

	/** The textures found not yet known since the capture began, by the keys their lanes were given ({@link #lane}). */
	List<Object> unknownTextures() {
		return unknownTextures;
	}

	/**
	 * Quads written in an earlier capture with these textures not yet known have been copied or moved into this one
	 * (ReusedShapes): they count as this capture's not known, so that it is taken again once they are known.
	 */
	void stillUnknown(Object[] textures, int quadCount) {
		for (Object texture : textures)
			if (!unknownTextures.contains(texture))
				unknownTextures.add(texture);
		unknownQuads += quadCount;
	}

	/**
	 * Whether a texture the capture did not know is known now, so that taken again it would come out otherwise: each is
	 * asked of {@code textures} as a lane asks for it (and may be read in the asking, as it would be by a lane).
	 */
	boolean texturesNowKnown(Textures textures) {
		for (int i = 0; i < unknownTextures.size(); i++)
			if (textures.means(unknownTextures.get(i)) != null)
				return true;
		return false;
	}

	/** The corners: {@link #quads} times four of them from the start, three floats each in the machine's own order. */
	ByteBuffer corners() {
		return corners;
	}

	/** The looks: one for each quad, {@link ShapeLooks#BYTES} each, in the order of the corners. */
	ByteBuffer looks() {
		return looks;
	}

	/** How many quads the last capture wrote down (by a writer that keeps the last). */
	int lastQuads() {
		return lastQuads;
	}

	/**
	 * Writes down {@code count} quads and their looks as the last capture wrote them from its {@code from}th, after those
	 * written so far (by a writer that keeps the last). Past the most quads the rest are let go of, as drawn quads are.
	 *
	 * @return whether every one of them was written down
	 */
	boolean copyLast(int from, int count) {
		int room = Math.max(0, Math.min(count, mostQuads - quads));
		if (room > 0) {
			corners.put(quads * QUAD_BYTES, lastCorners, from * QUAD_BYTES, room * QUAD_BYTES);
			looks.put(quads * ShapeLooks.BYTES, lastLooks, from * ShapeLooks.BYTES, room * ShapeLooks.BYTES);
			quads += room;
		}
		if (room < count)
			full = true;
		return room == count;
	}

	/**
	 * As {@link #copyLast}, the quads moved rigidly as they go: each corner turned about the upright line through
	 * {@code (pivotX, pivotZ)} by the angle whose cosine and sine are given (as the game turns a model: x to cos x + sin z,
	 * z to cos z - sin x), and then carried so that the pivot, {@code (pivotX, pivotY, pivotZ)}, ends up at {@code (toX,
	 * toY, toZ)}: a creature that has walked and turned a little since it was drawn (EntityCapture, ReusedShapes). The looks
	 * are copied as they were: which way a quad faces is not turned (a tick's turn, at the distances this is used at, is not
	 * seen in how a quad is lit).
	 *
	 * @return whether every one of them was written down
	 */
	boolean copyLastMoved(int from, int count, float pivotX, float pivotY, float pivotZ, float cos, float sin, float toX, float toY, float toZ) {
		int room = Math.max(0, Math.min(count, mostQuads - quads));
		// (all of its corners at once: out of the memory, turned and carried, and back)
		if (moving.length < room * 12)
			moving = new float[Math.max(room * 12, moving.length * 2)];
		float[] all = moving;
		lastCornerFloats.get(from * 12, all, 0, room * 12);
		float carryY = toY - pivotY;
		for (int corner = 0; corner < room * 12; corner += 3) {
			float x = all[corner] - pivotX, z = all[corner + 2] - pivotZ;
			all[corner] = cos * x + sin * z + toX;
			all[corner + 1] += carryY;
			all[corner + 2] = cos * z - sin * x + toZ;
		}
		cornerFloats.put(quads * 12, all, 0, room * 12);
		if (room > 0) {
			looks.put(quads * ShapeLooks.BYTES, lastLooks, from * ShapeLooks.BYTES, room * ShapeLooks.BYTES);
			quads += room;
		}
		if (room < count)
			full = true;
		return room == count;
	}

	/**
	 * Whether {@code count} quads written down in this capture from its {@code from}th are, corners and looks, what the
	 * last capture wrote from its {@code lastFrom}th (by a writer that keeps the last).
	 */
	boolean sameAsLast(int from, int lastFrom, int count) {
		return corners.slice(from * QUAD_BYTES, count * QUAD_BYTES).mismatch(lastCorners.slice(lastFrom * QUAD_BYTES, count * QUAD_BYTES)) == -1
			&& looks.slice(from * ShapeLooks.BYTES, count * ShapeLooks.BYTES).mismatch(lastLooks.slice(lastFrom * ShapeLooks.BYTES, count * ShapeLooks.BYTES)) == -1;
	}

	/** Whether this capture wrote down exactly what the last one did (by a writer that keeps the last). */
	boolean sameAsLast() {
		return quads == lastQuads && sameAsLast(0, 0, quads);
	}

	/** Writes down a lane's whole quad, or leaves it out. */
	private void write(Lane lane) {
		if (quads >= mostQuads) {
			full = true;
			return;
		}
		if (lane.capture != capture) {
			lane.capture = capture;
			lane.means = lane.texture == null ? TextureMeans.NONE : textures.means(lane.texture);
			if (lane.means == null)
				unknownTextures.add(lane.texture);
		}
		TextureMeans means = lane.means;
		if (means == null) {
			unknownQuads++;
			means = TextureMeans.NONE;
		}
		float[] uv = lane.uv;
		float u0 = Math.min(Math.min(uv[0], uv[2]), Math.min(uv[4], uv[6])), u1 = Math.max(Math.max(uv[0], uv[2]), Math.max(uv[4], uv[6]));
		float v0 = Math.min(Math.min(uv[1], uv[3]), Math.min(uv[5], uv[7])), v1 = Math.max(Math.max(uv[1], uv[3]), Math.max(uv[5], uv[7]));
		means.mean(u0, v0, u1, v1, mean);
		int[] colour = lane.colour;
		float red = (colour[0] + colour[4] + colour[8] + colour[12]) / (4 * 255f), green = (colour[1] + colour[5] + colour[9] + colour[13]) / (4 * 255f),
			blue = (colour[2] + colour[6] + colour[10] + colour[14]) / (4 * 255f), alpha = (colour[3] + colour[7] + colour[11] + colour[15]) / (4 * 255f);
		// (a small quad partly holes is given as its covered parts, below)
		boolean partly = lane.means != null && means.masked() && mean[3] < WHOLE_FROM;
		if (!partly && lane.means != null && mean[3] * alpha < LEAST_COVERED)
			return;
		// which way it faces: across its two diagonals, which is the way it is wound to face (the game's faces are wound
		// counter-clockwise seen from in front), and well defined for a quad that is a triangle with a corner twice
		float[] at = lane.at;
		float ax = at[6] - at[0], ay = at[7] - at[1], az = at[8] - at[2], bx = at[9] - at[3], by = at[10] - at[4], bz = at[11] - at[5];
		float nx = ay * bz - az * by, ny = az * bx - ax * bz, nz = ax * by - ay * bx;
		float length = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
		float out = 0;
		if (length > 1.0e-12f) {
			nx /= length;
			ny /= length;
			nz /= length;
			out = lane.layer * LAYER_STEP;
		}
		// the light it is drawn in: the most of its corners', block and sky (the game's 0 to 240, in sixteens)
		int[] light = lane.light;
		int block = Math.max(Math.max(light[0], light[2]), Math.max(light[4], light[6])), sky = Math.max(Math.max(light[1], light[3]), Math.max(light[5], light[7]));
		int facing = ShapeLooks.facing(nx, ny, nz);
		if (partly) {
			if (alpha < LEAST_COVERED || pieces(lane, means, u0, v0, u1, v1, nx * out, ny * out, nz * out, red, green, blue, block >> 4, sky >> 4, facing))
				return;
			// (too many pieces, or no way to place them: whole, or left out, as before)
			if (mean[3] * alpha < LEAST_COVERED)
				return;
		}
		float[] put = quadCorners;
		for (int corner = 0; corner < 12; corner += 3) {
			put[corner] = at[corner] + nx * out;
			put[corner + 1] = at[corner + 1] + ny * out;
			put[corner + 2] = at[corner + 2] + nz * out;
		}
		cornerFloats.put(quads * 12, put, 0, 12);
		// (two words a quad, in the order ShapeLooks.put writes them)
		lookWords.put(quads * 2, ShapeLooks.colour(mean[0] * red, mean[1] * green, mean[2] * blue, block >> 4, sky >> 4));
		lookWords.put(quads * 2 + 1, facing);
		quads++;
	}

	/**
	 * Writes down a partly covered quad as its covered parts: for each row of texels it shows, a strip for each run of
	 * covered texels, placed on the quad where those texels are drawn (the quad's texture places taken as laid evenly over
	 * it, as the game's are) and coloured as they are.
	 *
	 * @return whether it was given so (or left out, nothing in it covered); false where it shows too many texels, would be
	 *         too many pieces, or its texture places do not span it, when it is to be given as before
	 */
	private boolean pieces(Lane lane, TextureMeans means, float u0, float v0, float u1, float v1, float outX, float outY, float outZ, float red,
		float green, float blue, int block, int sky, int facing) {
		int width = means.maskWidth(), height = means.maskHeight();
		int firstX = (int) Math.floor(u0 * width + 1.0e-3f), lastX = (int) Math.ceil(u1 * width - 1.0e-3f);
		int firstY = (int) Math.floor(v0 * height + 1.0e-3f), lastY = (int) Math.ceil(v1 * height - 1.0e-3f);
		if (lastX - firstX > PIECE_MOST_SIDE || lastY - firstY > PIECE_MOST_SIDE || lastX <= firstX || lastY <= firstY)
			return false;
		int count = 0;
		for (int y = firstY; y < lastY; y++)
			for (int x = firstX; x < lastX; x++) {
				if (!means.covered(x, y))
					continue;
				int from = x;
				while (x + 1 < lastX && means.covered(x + 1, y))
					x++;
				if (count == MOST_PIECES)
					return false;
				runs[count * 3] = y;
				runs[count * 3 + 1] = from;
				runs[count * 3 + 2] = x + 1;
				count++;
			}
		if (count == 0)
			return true;
		// Where a place on the texture is on the quad: from three of its corners whose texture places are not in a line, the
		// first and the ways to the other two.
		float[] at = lane.at, uv = lane.uv;
		int[][] threes = {{0, 1, 2}, {0, 1, 3}, {0, 2, 3}, {1, 2, 3}};
		int[] three = null;
		float det = 0;
		for (int[] each : threes) {
			det = (uv[each[1] * 2] - uv[each[0] * 2]) * (uv[each[2] * 2 + 1] - uv[each[0] * 2 + 1])
				- (uv[each[2] * 2] - uv[each[0] * 2]) * (uv[each[1] * 2 + 1] - uv[each[0] * 2 + 1]);
			if (Math.abs(det) > 1.0e-12f) {
				three = each;
				break;
			}
		}
		if (three == null)
			return false;
		int a = three[0], b = three[1], c = three[2];
		float au = uv[a * 2], av = uv[a * 2 + 1], bu = uv[b * 2] - au, bv = uv[b * 2 + 1] - av, cu = uv[c * 2] - au, cv = uv[c * 2 + 1] - av;
		float[] put = quadCorners;
		for (int i = 0; i < count; i++) {
			if (quads >= mostQuads) {
				full = true;
				return true;
			}
			int row = runs[i * 3];
			float pu0 = Math.max(u0, (float) runs[i * 3 + 1] / width), pu1 = Math.min(u1, (float) runs[i * 3 + 2] / width);
			float pv0 = Math.max(v0, (float) row / height), pv1 = Math.min(v1, (float) (row + 1) / height);
			// its four corners, round it in turn
			for (int corner = 0; corner < 4; corner++) {
				float u = corner == 1 || corner == 2 ? pu1 : pu0, v = corner >= 2 ? pv1 : pv0;
				float du = u - au, dv = v - av;
				float towardsB = (du * cv - cu * dv) / det, towardsC = (bu * dv - du * bv) / det;
				for (int axis = 0; axis < 3; axis++)
					put[corner * 3 + axis] = at[a * 3 + axis] + towardsB * (at[b * 3 + axis] - at[a * 3 + axis]) + towardsC * (at[c * 3 + axis] - at[a * 3 + axis]);
				put[corner * 3] += outX;
				put[corner * 3 + 1] += outY;
				put[corner * 3 + 2] += outZ;
			}
			cornerFloats.put(quads * 12, put, 0, 12);
			means.mean(pu0, pv0, pu1, pv1, pieceMean);
			lookWords.put(quads * 2, ShapeLooks.colour(pieceMean[0] * red, pieceMean[1] * green, pieceMean[2] * blue, block, sky));
			lookWords.put(quads * 2 + 1, facing);
			quads++;
		}
		return true;
	}

	/** One render type's quads, gathered a quad at a time. */
	private final class Lane implements VertexConsumer {
		final Object texture;
		/** The quad being gathered: its corners' places, texture places, colours (red, green, blue, alpha, 0 to 255) and light (block, sky, 0 to 240). */
		final float[] at = new float[12], uv = new float[8];
		final int[] colour = new int[16], light = new int[8];
		/** Where a corner given through a pose ends up, worked out as the game's own default works it out. */
		final Vector3f turned = new Vector3f();
		int vertices;
		/** Which thing it was last written to in, and which layer of that thing's drawing it is. */
		int thing = -1, layer;
		/** The capture its texture's means were last looked up in, and what was found. */
		int capture = -1;
		TextureMeans means;

		Lane(Object texture) {
			this.texture = texture;
		}

		/** Writes down the quad gathered, if it is whole, and begins again. */
		void finish() {
			if (vertices == 4)
				write(this);
			vertices = 0;
		}

		/** A corner begins at this place, after the quad before it is written down if that was whole. @return which corner of its quad it is */
		private int corner(float x, float y, float z) {
			if (thing != ShapeWriter.this.thing) {
				// (a quad left from another thing was finished with it)
				thing = ShapeWriter.this.thing;
				layer = layers++;
				busy.add(this);
			}
			if (vertices == 4)
				finish();
			int v = vertices++;
			at[v * 3] = x;
			at[v * 3 + 1] = y;
			at[v * 3 + 2] = z;
			return v;
		}

		@Override
		public VertexConsumer addVertex(float x, float y, float z) {
			int v = corner(x, y, z);
			uv[v * 2] = uv[v * 2 + 1] = 0;
			colour[v * 4] = colour[v * 4 + 1] = colour[v * 4 + 2] = colour[v * 4 + 3] = 255;
			light[v * 2] = light[v * 2 + 1] = 0;
			return this;
		}

		/** A whole corner in one call, as the game's models give theirs: what the six calls the game's default makes of it would do. */
		@Override
		public void addVertex(float x, float y, float z, int argb, float u, float v, int overlay, int packedLight, float normalX, float normalY, float normalZ) {
			int c = corner(x, y, z);
			colour[c * 4] = argb >> 16 & 255;
			colour[c * 4 + 1] = argb >> 8 & 255;
			colour[c * 4 + 2] = argb & 255;
			colour[c * 4 + 3] = argb >>> 24;
			uv[c * 2] = u;
			uv[c * 2 + 1] = v;
			light[c * 2] = packedLight & 65535;
			light[c * 2 + 1] = packedLight >> 16 & 65535;
		}

		@Override
		public VertexConsumer addVertex(Matrix4f pose, float x, float y, float z) {
			pose.transformPosition(x, y, z, turned);
			return addVertex(turned.x(), turned.y(), turned.z());
		}

		@Override
		public VertexConsumer setColor(int red, int green, int blue, int alpha) {
			if (vertices > 0) {
				int v = (vertices - 1) * 4;
				colour[v] = red & 255;
				colour[v + 1] = green & 255;
				colour[v + 2] = blue & 255;
				colour[v + 3] = alpha & 255;
			}
			return this;
		}

		@Override
		public VertexConsumer setColor(int argb) {
			return setColor(argb >> 16 & 255, argb >> 8 & 255, argb & 255, argb >>> 24);
		}

		@Override
		public VertexConsumer setUv(float u, float v) {
			if (vertices > 0) {
				uv[(vertices - 1) * 2] = u;
				uv[(vertices - 1) * 2 + 1] = v;
			}
			return this;
		}

		@Override
		public VertexConsumer setUv1(int u, int v) {
			return this;
		}

		@Override
		public VertexConsumer setOverlay(int overlay) {
			return this;
		}

		@Override
		public VertexConsumer setUv2(int u, int v) {
			if (vertices > 0) {
				light[(vertices - 1) * 2] = u;
				light[(vertices - 1) * 2 + 1] = v;
			}
			return this;
		}

		@Override
		public VertexConsumer setLight(int packedLight) {
			return setUv2(packedLight & 65535, packedLight >> 16 & 65535);
		}

		@Override
		public VertexConsumer setNormal(float x, float y, float z) {
			return this;
		}

		/** (a normal is not kept, so it is not turned by the pose either) */
		@Override
		public VertexConsumer setNormal(PoseStack.Pose pose, float x, float y, float z) {
			return this;
		}
	}
}
