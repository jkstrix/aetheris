package com.comedymonkey.aetheris.integration;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.Map;

import com.comedymonkey.aetheris.terrain.ShapeLooks;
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
 * <li>A quad whose texture is mostly holes where it shows it (less than {@link #LEAST_COVERED} of it covered) is left
 * out: the outer layer of a player's skin where the skin has nothing there, the parts of a glowing-eyes texture that are
 * not eyes. It neither casts a shadow nor is mirrored. Until a texture has been read its quads are all kept.</li>
 * <li>Many creatures and block entities are drawn as a model and then the same model again with another texture over it
 * (a villager's clothes, a horse's markings, a banner's patterns): those quads lie exactly on the model's own, and a ray
 * would meet the one or the other by chance, a speckle of both. So the quads of each further render type a thing is
 * drawn with are moved out along the way they face, a {@link #LAYER_STEP} more for each, and the last drawn is met
 * first, as it is the one seen in the game.</li>
 * </ul>
 * Render thread only.
 */
final class ShapeWriter {
	/** Bytes a quad's corners take: four corners of three floats. */
	static final int QUAD_BYTES = 4 * 3 * Float.BYTES;
	/** A quad less covered than this, where its texture is known, is left out. */
	static final float LEAST_COVERED = 0.25f;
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
	};

	/** Where lanes find the mean colours of their textures (TextureLooks in the game). */
	interface Textures {
		/**
		 * The means of a texture, by the key {@link #lane} was given for it; null where it is not known yet (it is asked
		 * again in a later capture); {@link TextureMeans#NONE} where it will never be.
		 */
		TextureMeans means(Object texture);
	}

	private final ByteBuffer corners, looks;
	private final int mostQuads;
	private final Map<Object, Lane> lanes = new IdentityHashMap<>();
	/** The lanes written to while the present thing has been drawn: to be finished with it. */
	private final ArrayList<Lane> busy = new ArrayList<>();
	private final float[] mean = new float[4];
	private Textures textures = texture -> TextureMeans.NONE;
	private int quads, capture, thing, layers;
	private boolean full, unknown;

	ShapeWriter(int mostQuads) {
		this.mostQuads = mostQuads;
		corners = ByteBuffer.allocateDirect(Math.max(mostQuads, 1) * QUAD_BYTES).order(ByteOrder.nativeOrder());
		looks = ByteBuffer.allocateDirect(Math.max(mostQuads, 1) * ShapeLooks.BYTES).order(ByteOrder.nativeOrder());
	}

	/** A capture begins: everything written down before is forgotten, and textures are looked up in {@code textures}. */
	void begin(Textures textures) {
		busy.clear();
		this.textures = textures;
		quads = 0;
		full = false;
		unknown = false;
		capture++;
		thing();
	}

	/** The thing drawn so far is finished (its last quads are written down), and another begins. */
	void thing() {
		for (Lane lane : busy)
			lane.finish();
		busy.clear();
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

	/** Whether some texture was not yet known, so that its quads are kept whole and grey: the capture is to be taken again. */
	boolean unknown() {
		return unknown;
	}

	/** The corners: {@link #quads} times four of them from the start, three floats each in the machine's own order. */
	ByteBuffer corners() {
		return corners;
	}

	/** The looks: one for each quad, {@link ShapeLooks#BYTES} each, in the order of the corners. */
	ByteBuffer looks() {
		return looks;
	}

	/** Writes down a lane's whole quad, or leaves it out. */
	private void write(Lane lane) {
		if (lane.capture != capture) {
			lane.capture = capture;
			lane.means = lane.texture == null ? TextureMeans.NONE : textures.means(lane.texture);
		}
		TextureMeans means = lane.means;
		if (means == null) {
			unknown = true;
			means = TextureMeans.NONE;
		}
		float[] uv = lane.uv;
		float u0 = Math.min(Math.min(uv[0], uv[2]), Math.min(uv[4], uv[6])), u1 = Math.max(Math.max(uv[0], uv[2]), Math.max(uv[4], uv[6]));
		float v0 = Math.min(Math.min(uv[1], uv[3]), Math.min(uv[5], uv[7])), v1 = Math.max(Math.max(uv[1], uv[3]), Math.max(uv[5], uv[7]));
		means.mean(u0, v0, u1, v1, mean);
		int[] colour = lane.colour;
		float red = (colour[0] + colour[4] + colour[8] + colour[12]) / (4 * 255f), green = (colour[1] + colour[5] + colour[9] + colour[13]) / (4 * 255f),
			blue = (colour[2] + colour[6] + colour[10] + colour[14]) / (4 * 255f), alpha = (colour[3] + colour[7] + colour[11] + colour[15]) / (4 * 255f);
		if (lane.means != null && mean[3] * alpha < LEAST_COVERED)
			return;
		if (quads >= mostQuads) {
			full = true;
			return;
		}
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
		for (int corner = 0; corner < 4; corner++)
			corners.putFloat((quads * 4 + corner) * 12, at[corner * 3] + nx * out).putFloat((quads * 4 + corner) * 12 + 4, at[corner * 3 + 1] + ny * out)
				.putFloat((quads * 4 + corner) * 12 + 8, at[corner * 3 + 2] + nz * out);
		// the light it is drawn in: the most of its corners', block and sky (the game's 0 to 240, in sixteens)
		int[] light = lane.light;
		int block = Math.max(Math.max(light[0], light[2]), Math.max(light[4], light[6])), sky = Math.max(Math.max(light[1], light[3]), Math.max(light[5], light[7]));
		ShapeLooks.put(looks, quads, ShapeLooks.colour(mean[0] * red, mean[1] * green, mean[2] * blue, block >> 4, sky >> 4), ShapeLooks.facing(nx, ny, nz));
		quads++;
	}

	/** One render type's quads, gathered a quad at a time. */
	private final class Lane implements VertexConsumer {
		final Object texture;
		/** The quad being gathered: its corners' places, texture places, colours (red, green, blue, alpha, 0 to 255) and light (block, sky, 0 to 240). */
		final float[] at = new float[12], uv = new float[8];
		final int[] colour = new int[16], light = new int[8];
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

		@Override
		public VertexConsumer addVertex(float x, float y, float z) {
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
			uv[v * 2] = uv[v * 2 + 1] = 0;
			colour[v * 4] = colour[v * 4 + 1] = colour[v * 4 + 2] = colour[v * 4 + 3] = 255;
			light[v * 2] = light[v * 2 + 1] = 0;
			return this;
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
		public VertexConsumer setUv2(int u, int v) {
			if (vertices > 0) {
				light[(vertices - 1) * 2] = u;
				light[(vertices - 1) * 2 + 1] = v;
			}
			return this;
		}

		@Override
		public VertexConsumer setNormal(float x, float y, float z) {
			return this;
		}
	}
}
