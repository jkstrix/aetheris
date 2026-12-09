package com.comedymonkey.aetheris.mesh;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Collects the quads of one section's mesh as packed {@link TerrainVertex}es, four to a quad, growing as needed. When a
 * quad's fourth vertex arrives, its tangent is worked out from its positions and texture coordinates and written into
 * its record, with the normals of its corners 0 and 2 and the part of the atlas it shows.
 * <p>
 * One writer per worker thread per pass; {@link #take} hands the finished mesh over and leaves the writer empty for
 * the next section.
 */
public final class QuadWriter {
	private ByteBuffer buffer;
	/** Each finished quad's record, in the order of the quads in {@link #buffer}. */
	private ByteBuffer records;
	private int vertices;
	/** The current quad's corners as they arrived, for the tangent. */
	private final float[] px = new float[4], py = new float[4], pz = new float[4], pu = new float[4], pv = new float[4];
	private float nx, ny, nz;
	/** The current quad's corners 0 and 2's normals, packed. */
	private int normal0, normal2;
	private int flags;
	/** Each quad's place in {@link #takeCutoutLast}'s order, kept from section to section. */
	private byte[] places = new byte[1024];

	public QuadWriter(int initialVertices) {
		buffer = ByteBuffer.allocateDirect(initialVertices * TerrainVertex.BYTES).order(ByteOrder.nativeOrder());
		records = ByteBuffer.allocateDirect(Math.max(1, (initialVertices + 3) / 4) * TerrainVertex.RECORD_BYTES).order(ByteOrder.nativeOrder());
	}

	/** What the next quad's record carries in its second word's bits 8 to 31 (living water's: LivingWater); 0 for nothing. */
	private int quadBits;

	/** Sets what the next quad to be completed carries in its record's second word, bits 8 to 31 (24 bits); used once. */
	public void nextQuadBits(int bits) {
		quadBits = bits & 0xFFFFFF;
	}

	/** What a quad's record carries in its second word, bits 8 to 31, for the part of the atlas the quad shows. */
	@FunctionalInterface
	public interface Marks {
		/** The bits, in place, for a quad whose texture is bounded by these atlas coordinates as stored (0 to 65535). */
		int bits(int uLeast, int vLeast, int uMost, int vMost);
	}

	/** The marks of the quads that follow; null for none. */
	private Marks marks;

	/**
	 * Sets what marks the quads that follow, from the part of the atlas each shows: where the normal and specular atlases
	 * hold only their fill (material.AtlasFill). Water is not marked: its record carries living water's bits there. Null
	 * marks none.
	 */
	public void marks(Marks marks) {
		this.marks = marks;
	}

	/** Adds one vertex. Every fourth completes a quad. */
	public void vertex(float x, float y, float z, int material, float u, float v, int red, int green, int blue, int alpha, int blockLight,
		int skyLight, float occlusion, int flags, float nx, float ny, float nz) {
		int at = vertices * TerrainVertex.BYTES;
		if (at + TerrainVertex.BYTES > buffer.capacity())
			grow();
		TerrainVertex.put(buffer, at, x, y, z, material, u, v, red, green, blue, alpha, blockLight, skyLight, occlusion, flags);
		int corner = vertices & 3;
		px[corner] = x;
		py[corner] = y;
		pz[corner] = z;
		pu[corner] = u;
		pv[corner] = v;
		if (corner == 0) {
			this.nx = nx;
			this.ny = ny;
			this.nz = nz;
			this.flags = flags;
			normal0 = TerrainVertex.packNormal(nx, ny, nz);
		} else if (corner == 2) {
			normal2 = TerrainVertex.packNormal(nx, ny, nz);
		}
		vertices++;
		if (corner == 3)
			finishQuad();
	}

	/**
	 * The quad's tangent is the direction along its surface in which the texture's u coordinate grows. It is found from
	 * two edges and how the texture coordinates change along them, then made square to the normal.
	 */
	private void finishQuad() {
		float e1x = px[1] - px[0], e1y = py[1] - py[0], e1z = pz[1] - pz[0];
		float e2x = px[2] - px[0], e2y = py[2] - py[0], e2z = pz[2] - pz[0];
		float du1 = pu[1] - pu[0], dv1 = pv[1] - pv[0], du2 = pu[2] - pu[0], dv2 = pv[2] - pv[0];
		float determinant = du1 * dv2 - du2 * dv1;
		float tx, ty, tz;
		boolean mirrored = false;
		if (Math.abs(determinant) < 1e-12f) {
			// no usable texture mapping (a degenerate quad): any direction in the surface will do
			float[] frame = new float[6];
			TerrainVertex.tangentFrame(nx, ny, nz, frame);
			tx = frame[0];
			ty = frame[1];
			tz = frame[2];
		} else {
			tx = (e1x * dv2 - e2x * dv1) / determinant;
			ty = (e1y * dv2 - e2y * dv1) / determinant;
			tz = (e1z * dv2 - e2z * dv1) / determinant;
			float bx = (e2x * du1 - e1x * du2) / determinant, by = (e2y * du1 - e1y * du2) / determinant, bz = (e2z * du1 - e1z * du2) / determinant;
			// square to the normal
			float along = tx * nx + ty * ny + tz * nz;
			tx -= nx * along;
			ty -= ny * along;
			tz -= nz * along;
			float length = (float) Math.sqrt(tx * tx + ty * ty + tz * tz);
			if (length < 1e-12f) {
				float[] frame = new float[6];
				TerrainVertex.tangentFrame(nx, ny, nz, frame);
				tx = frame[0];
				ty = frame[1];
				tz = frame[2];
			} else {
				tx /= length;
				ty /= length;
				tz /= length;
			}
			// the texture is mirrored when its v direction runs against cross(normal, tangent)
			float cx = ny * tz - nz * ty, cy = nz * tx - nx * tz, cz = nx * ty - ny * tx;
			mirrored = cx * bx + cy * by + cz * bz < 0;
		}
		int tangent = TerrainVertex.packTangent(nx, ny, nz, tx, ty, tz);
		int quadFlags = mirrored ? flags | TerrainVertex.FLAG_MIRRORED : flags;
		int first = (vertices - 4) * TerrainVertex.BYTES;
		for (int corner = 0; corner < 4; corner++)
			buffer.put(first + corner * TerrainVertex.BYTES + 19, (byte) quadFlags);
		int quad = vertices / 4 - 1;
		if ((quad + 1) * TerrainVertex.RECORD_BYTES > records.capacity()) {
			ByteBuffer larger = ByteBuffer.allocateDirect(records.capacity() * 2).order(ByteOrder.nativeOrder());
			larger.put(0, records, 0, quad * TerrainVertex.RECORD_BYTES);
			records = larger;
		}
		// the part of the texture it shows, bounded by its four corners' atlas coordinates (as stored): for a texture running
		// along the quad's sides what corners 0 and 2 bound, and for one turned on it (flowing water) all of it
		TerrainVertex.putRecord(records, quad * TerrainVertex.RECORD_BYTES, normal0, normal2, tangent, buffer.getInt(first + 8),
			buffer.getInt(first + TerrainVertex.BYTES + 8), buffer.getInt(first + 2 * TerrainVertex.BYTES + 8),
			buffer.getInt(first + 3 * TerrainVertex.BYTES + 8));
		if (quadBits != 0) {
			int word = quad * TerrainVertex.RECORD_BYTES + 4;
			records.putInt(word, records.getInt(word) | quadBits << 8);
			quadBits = 0;
		} else if (marks != null && (quadFlags & TerrainVertex.FLAG_FLUID) == 0) {
			// (marked by the bounds as stored, which are what the shaders read)
			int at = quad * TerrainVertex.RECORD_BYTES, low = records.getInt(at + 8), high = records.getInt(at + 12);
			records.putInt(at + 4, records.getInt(at + 4) | marks.bits(low & 0xFFFF, low >>> 16, high & 0xFFFF, high >>> 16) & 0xFFFFFF00);
		}
	}

	private void grow() {
		ByteBuffer larger = ByteBuffer.allocateDirect(buffer.capacity() * 2).order(ByteOrder.nativeOrder());
		larger.put(0, buffer, 0, vertices * TerrainVertex.BYTES);
		buffer = larger;
	}

	/** A finished mesh of {@code quads} quads: their vertices as written, then their records (TerrainVertex). */
	private ByteBuffer mesh(int quads) {
		ByteBuffer mesh = MeshMemory.allocate(quads * TerrainVertex.MESH_QUAD_BYTES);
		mesh.put(0, buffer, 0, quads * TerrainVertex.QUAD_VERTEX_BYTES);
		mesh.put(TerrainVertex.recordsOffset(quads), records, 0, quads * TerrainVertex.RECORD_BYTES);
		return mesh;
	}

	public int vertexCount() {
		return vertices;
	}

	/** Throws away whatever has been written: for a writer reused after a mesh that failed part-way. */
	public void reset() {
		vertices = 0;
		quadBits = 0;
	}

	/**
	 * The finished mesh as a buffer of its own (null if nothing was written), and an empty writer: every quad's vertices,
	 * then every quad's record (TerrainVertex). A trailing part-quad, which only a broken model could leave, is dropped.
	 */
	public ByteBuffer take() {
		int quads = vertices / 4;
		vertices = 0;
		if (quads == 0)
			return null;
		return mesh(quads);
	}

	/**
	 * As {@link #take}, with the quads that have no holes ({@link TerrainVertex#FLAG_CUTOUT} not set) first and those
	 * with holes after them, each in the order they were written. The ray tracer builds its structures from the mesh
	 * where it lies on the GPU, and needs the two kinds in two runs: a ray passes the first kind without asking, and must
	 * read the texture of the second (trace.TracedSun).
	 * <p>
	 * Of the quads with no holes, those of which the G-buffer's shader may still throw a fragment away (the End portal's
	 * surface: {@link TerrainVertex#mayDiscard}) go last, just before those with holes. Every quad before them can then
	 * be drawn by one command with the shader built without {@code discard}, which keeps the depth test ahead of the
	 * fragment shader, and every quad from them on by one with the shader as it is (terrain.TerrainRenderer).
	 * <p>
	 * Within the quads drawn without discard, and within those with holes, the quads are grouped by the way they face
	 * ({@link QuadGroups}), in the groups' order, so that the culling shader can leave out the groups turned from the
	 * camera; the End portal's surface is not grouped. Within a group the quads keep the order they were written in.
	 * <p>
	 * Drawing does not depend on the order, the depth test deciding what is seen, except between two quads in exactly the
	 * same plane, where the one drawn later shows (a grass block's side and the overlay on it). Two such quads facing the
	 * same way are in the same group and of the same kind, and keep their order; only two of different kinds could show
	 * the other one where they meet, as before there were groups.
	 */
	public ByteBuffer takeCutoutLast() {
		int quads = vertices / 4;
		vertices = 0;
		if (quads == 0)
			return null;
		ByteBuffer mesh = MeshMemory.allocate(quads * TerrainVertex.MESH_QUAD_BYTES);
		int quadBytes = TerrainVertex.QUAD_VERTEX_BYTES, records = TerrainVertex.recordsOffset(quads);
		// each quad's place in the order, and how many quads come before each place: a counting sort, which keeps the
		// order quads were written in among those of the same place
		if (places.length < quads)
			places = new byte[Math.max(quads, places.length * 2)];
		int[] starts = new int[3 * QuadGroups.COUNT + 1];
		for (int quad = 0; quad < quads; quad++) {
			int at = quad * quadBytes, kind = kind(buffer, at);
			int place = kind * QuadGroups.COUNT + (kind == 1 ? 0 : QuadGroups.of(buffer, at));
			places[quad] = (byte) place;
			starts[place + 1]++;
		}
		for (int place = 1; place < starts.length; place++)
			starts[place] += starts[place - 1];
		// (each quad's record goes with it)
		for (int quad = 0; quad < quads; quad++) {
			int place = starts[places[quad]]++;
			mesh.put(place * quadBytes, buffer, quad * quadBytes, quadBytes);
			mesh.put(records + place * TerrainVertex.RECORD_BYTES, this.records, quad * TerrainVertex.RECORD_BYTES, TerrainVertex.RECORD_BYTES);
		}
		return mesh;
	}

	/**
	 * Where a quad goes in {@link #takeCutoutLast}'s order: 0 for a quad with no holes no fragment of which may be thrown
	 * away, 1 for one with no holes of which some may be (the End portal's surface), 2 for one with holes.
	 */
	static int kind(ByteBuffer quads, int at) {
		if ((quads.get(at + 19) & TerrainVertex.FLAG_CUTOUT) != 0)
			return 2;
		return TerrainVertex.quadMayDiscard(quads, at) ? 1 : 0;
	}
}
