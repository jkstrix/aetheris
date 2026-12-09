package com.comedymonkey.aetheris.mesh;

import java.nio.ByteBuffer;

/**
 * The engine's terrain vertex: 20 bytes, against the 32 of Minecraft's block format, and carrying what Minecraft's does
 * not (a material, ambient occlusion kept apart from colour); with each quad's own record of 16 bytes beside its four
 * vertices (a tangent, the extent of its quad's texture). 96 bytes a quad in all.
 *
 * <pre>
 * vertex:
 *  0  u16 x, y, z     position in the section, fixed point over -2 to 18 blocks (models may reach outside their block)
 *  6  u16 material    row in the material table
 *  8  u16 u, v        atlas coordinates, 0 to 65535 across the atlas
 * 12  u8  r, g, b, a  tint times texture colour, with no shading or ambient occlusion in it
 * 16  u8  block, sky  light, 0 to 240 as in Minecraft's lightmap coordinates
 * 18  u8  occlusion   ambient occlusion, 255 = none
 * 19  u8  flags       {@link #FLAG_CUTOUT} and the rest
 *
 * quad's record (four 32-bit words):
 *  0  i8  nx, ny      corner 0's normal, octahedral ({@link #packNormal})
 *  2  i8  nx, ny      corner 2's normal
 *  4  u8  tangent     angle of the tangent around the normal, 256 steps to the turn
 *  5  u8  reserved    zero, three of them
 *  8  u16 u, v        the least atlas coordinates of corners 0 and 2
 * 12  u16 u, v        the greatest: the two corners are diagonally opposite, so together they bound the part of the
 *                     texture the quad shows, which parallax mapping must stay inside
 * </pre>
 *
 * A mesh on the CPU is one buffer of all its quads' vertices, four to a quad, followed by all their records in the same
 * order ({@link #recordsOffset}). On the GPU the vertices are in the geometry arena's buffers and the records in a buffer
 * beside each (gfx.buffers.GeometryArena), which the vertex shaders read by the quad's number.
 * <p>
 * Why a corner's normal can go in its quad's record: every output of the vertex shaders taken from it is flat, and with
 * OpenGL's last-vertex convention and the quads' indices (0, 1, 2 and 2, 3, 0) a flat output is taken from corner 2 for
 * the first triangle and corner 0 for the second; corners 1 and 3 never give one. Corners 1 and 2 are given corner 2's
 * normal, and 3 and 0 corner 0's. The one smooth use of the normal (the game's shading of blended terrain) sees the same
 * at every corner of a quad whose corners share a normal, as every block's and fluid's do.
 * <p>
 * The shaders' decoding of this lives in {@code lib/terrain_frame.glsl} and {@code lib/terrain_vertex.glsl}; the two must be changed together.
 */
public final class TerrainVertex {
	/** A vertex's bytes. */
	public static final int BYTES = 20;
	/** The bytes of a quad's four vertices. */
	public static final int QUAD_VERTEX_BYTES = 4 * BYTES;
	/** The bytes of a quad's record. */
	public static final int RECORD_BYTES = 16;
	/** The bytes of a quad in a mesh, its four vertices and its record. */
	public static final int MESH_QUAD_BYTES = QUAD_VERTEX_BYTES + RECORD_BYTES;
	/**
	 * The storage block the vertex shaders read the records from (lib/terrain_vertex.glsl): each draw binds there the
	 * records beside the buffer its vertices are in (gfx.buffers.GeometryArena.records).
	 */
	public static final int RECORDS_BINDING = 4;
	/**
	 * On OpenGL 4.1, the storage block the solid passes' vertex shaders read each quad's section slot from
	 * (lib/terrain_vertex.glsl, quadSlots41): the slots beside the buffer its vertices are in (terrain.TerrainStreamer.meshSlots).
	 */
	public static final int SLOTS_BINDING = 5;

	/** Position range: models may extend this far outside the section. */
	public static final float POSITION_MIN = -2.0f, POSITION_MAX = 18.0f;
	private static final float POSITION_SCALE = 65535.0f / (POSITION_MAX - POSITION_MIN);

	/** The texture's alpha cuts holes: fragments under half alpha are discarded. */
	public static final int FLAG_CUTOUT = 1;
	/** Sample the texture without mip levels (Minecraft's "cutout" layer, as against "cutout mipped"). */
	public static final int FLAG_NO_MIPS = 2;
	/** The bitangent points against the cross product of normal and tangent (mirrored texture). */
	public static final int FLAG_MIRRORED = 4;
	/** A fluid surface. */
	public static final int FLAG_FLUID = 8;
	/** The model asks that this quad not be darkened for the way it faces. */
	public static final int FLAG_UNSHADED = 16;
	/** The quad belongs to a block that gives light: the bright parts of its texture glow (a lamp's bulb, a torch's flame). */
	public static final int FLAG_EMITS = 32;
	/**
	 * The quad's model says the quad itself gives off light (NeoForge's "neoforge_data": {"block_light": ...} on a face
	 * or element): the whole of it glows, whatever its texture's brightness. Nothing is guessed for such a quad.
	 */
	public static final int FLAG_EMITS_WHOLE = 64;
	/**
	 * The quad is part of a Nether portal: the portal's own surface (blended), whose colour then says where on the portal
	 * the quad is (integration.terrain.McTerrainSource), or the obsidian that touches it (solid). Drawn as a tear in the
	 * world while the look is on (shaders/lib/rift.glsl).
	 */
	public static final int FLAG_RIFT = 128;

	/**
	 * The material row of the End portal's surface (integration.terrain.McTerrainSource's END_OCEAN, terrain.Bending's):
	 * terrain/gbuffer.frag draws nothing of it while the look is off, so that the game's own portal shows.
	 */
	public static final int MATERIAL_END_OCEAN = 32;

	/**
	 * The material row of ice (the block tag, which takes in other mods' ice too; integration.terrain.McTerrainSource):
	 * nothing draws it otherwise, but the rays let much less light through it than through stained glass
	 * (vk/traced_light.comp's metThere). Not glass's 16 and a bit for each side (shaders/lib/glass.glsl).
	 */
	public static final int MATERIAL_ICE = 34;

	private TerrainVertex() {}

	/**
	 * Whether terrain/gbuffer.frag may throw away a fragment of a vertex with this material and these flags: one of a quad
	 * with holes, or of the End portal's surface. Quads none of whose vertices may be thrown away are drawn with that
	 * shader built without {@code discard}, which lets the depth test run before it; the two tests must agree.
	 */
	public static boolean mayDiscard(int material, int flags) {
		return (flags & FLAG_CUTOUT) != 0 || material == MATERIAL_END_OCEAN && (flags & FLAG_FLUID) == 0;
	}

	/** Whether a fragment of the quad whose first vertex is at {@code at} may be thrown away ({@link #mayDiscard}, for any corner). */
	public static boolean quadMayDiscard(ByteBuffer quads, int at) {
		for (int corner = 0; corner < 4; corner++) {
			int vertex = at + corner * BYTES;
			if (mayDiscard(quads.getShort(vertex + 6) & 0xFFFF, quads.get(vertex + 19) & 0xFF))
				return true;
		}
		return false;
	}

	/** Writes one vertex at {@code at}. Colours and light are 0 to 255; {@code occlusion} is 0 to 1. */
	public static void put(ByteBuffer out, int at, float x, float y, float z, int material, float u, float v, int red, int green, int blue,
		int alpha, int blockLight, int skyLight, float occlusion, int flags) {
		out.putShort(at, packPosition(x));
		out.putShort(at + 2, packPosition(y));
		out.putShort(at + 4, packPosition(z));
		out.putShort(at + 6, (short) material);
		out.putShort(at + 8, packUnit(u));
		out.putShort(at + 10, packUnit(v));
		out.put(at + 12, (byte) red);
		out.put(at + 13, (byte) green);
		out.put(at + 14, (byte) blue);
		out.put(at + 15, (byte) alpha);
		out.put(at + 16, (byte) Math.min(255, Math.max(0, blockLight)));
		out.put(at + 17, (byte) Math.min(255, Math.max(0, skyLight)));
		out.put(at + 18, (byte) Math.round(Math.min(1, Math.max(0, occlusion)) * 255));
		out.put(at + 19, (byte) flags);
	}

	/** How many whole quads a mesh holds (its vertices, then its records); 0 for none. */
	public static int quads(ByteBuffer mesh) {
		return mesh == null ? 0 : mesh.capacity() / MESH_QUAD_BYTES;
	}

	/** How many vertices a mesh holds, four to each of its {@link #quads}. */
	public static int vertices(ByteBuffer mesh) {
		return quads(mesh) * 4;
	}

	/** Where the records begin in a mesh of this many quads: after all their vertices. */
	public static int recordsOffset(int quads) {
		return quads * QUAD_VERTEX_BYTES;
	}

	/** Where quad {@code quad}'s record is in a mesh of {@code quads} quads. */
	public static int recordAt(int quads, int quad) {
		return recordsOffset(quads) + quad * RECORD_BYTES;
	}

	/**
	 * Writes a quad's record at {@code at}.
	 *
	 * @param normal0 corner 0's normal, as {@link #packNormal} gives it; {@code normal2} corner 2's
	 * @param tangent as {@link #packTangent} gives it
	 * @param uv0     corner 0's atlas coordinates as stored in its vertex (u in the low 16 bits, v in the high); {@code uv2}
	 *                corner 2's
	 */
	public static void putRecord(ByteBuffer out, int at, int normal0, int normal2, int tangent, int uv0, int uv2) {
		putRecord(out, at, normal0, normal2, tangent, uv0, uv0, uv2, uv2);
	}

	/**
	 * Writes a quad's record at {@code at}, the part of the atlas it shows bounded by all four corners' coordinates (each as
	 * stored in its vertex). For a quad whose texture runs along its sides, as every block's does, that is what its corners
	 * 0 and 2 bound; a texture turned some other way on its quad (flowing water's, turned with the flow) reaches past what
	 * two opposite corners bound, and the shaders hold every read inside these bounds (lib/within_texture.glsl).
	 */
	public static void putRecord(ByteBuffer out, int at, int normal0, int normal2, int tangent, int uv0, int uv1, int uv2, int uv3) {
		int uLeast = Math.min(Math.min(uv0 & 0xFFFF, uv1 & 0xFFFF), Math.min(uv2 & 0xFFFF, uv3 & 0xFFFF));
		int vLeast = Math.min(Math.min(uv0 >>> 16, uv1 >>> 16), Math.min(uv2 >>> 16, uv3 >>> 16));
		int uMost = Math.max(Math.max(uv0 & 0xFFFF, uv1 & 0xFFFF), Math.max(uv2 & 0xFFFF, uv3 & 0xFFFF));
		int vMost = Math.max(Math.max(uv0 >>> 16, uv1 >>> 16), Math.max(uv2 >>> 16, uv3 >>> 16));
		out.putInt(at, normal0 & 0xFFFF | (normal2 & 0xFFFF) << 16);
		out.putInt(at + 4, tangent & 0xFF);
		out.putInt(at + 8, uLeast | vLeast << 16);
		out.putInt(at + 12, uMost | vMost << 16);
	}

	/** The packed normal ({@link #packNormal}) the vertex shaders give a corner (0 to 3) of the quad whose record is at {@code at}. */
	public static int recordNormal(ByteBuffer mesh, int at, int corner) {
		int both = mesh.getInt(at);
		return corner == 1 || corner == 2 ? both >>> 16 : both & 0xFFFF;
	}

	/** The packed tangent ({@link #packTangent}) of the quad whose record is at {@code at}. */
	public static int recordTangent(ByteBuffer mesh, int at) {
		return mesh.getInt(at + 4) & 0xFF;
	}

	/**
	 * The part of the atlas the quad whose record is at {@code at} shows, as stored, 0 to 65535: its least u, least v,
	 * greatest u and greatest v, into {@code out}.
	 */
	public static void recordUvBounds(ByteBuffer mesh, int at, int[] out) {
		int low = mesh.getInt(at + 8), high = mesh.getInt(at + 12);
		out[0] = low & 0xFFFF;
		out[1] = low >>> 16;
		out[2] = high & 0xFFFF;
		out[3] = high >>> 16;
	}

	/**
	 * Copies quad {@code fromQuad} of a mesh of {@code fromQuads} quads, its vertices and its record, to be quad
	 * {@code toQuad} of a mesh of {@code toQuads} quads.
	 */
	public static void copyQuad(ByteBuffer from, int fromQuads, int fromQuad, ByteBuffer to, int toQuads, int toQuad) {
		to.put(toQuad * QUAD_VERTEX_BYTES, from, fromQuad * QUAD_VERTEX_BYTES, QUAD_VERTEX_BYTES);
		to.put(recordAt(toQuads, toQuad), from, recordAt(fromQuads, fromQuad), RECORD_BYTES);
	}

	public static short packPosition(float blocks) {
		float clamped = Math.min(POSITION_MAX, Math.max(POSITION_MIN, blocks));
		return (short) Math.round((clamped - POSITION_MIN) * POSITION_SCALE);
	}

	public static float unpackPosition(short packed) {
		return (packed & 0xFFFF) / POSITION_SCALE + POSITION_MIN;
	}

	/** A number from 0 to 1 as 16 bits, as atlas coordinates are stored. */
	public static short packUnit(float value) {
		return (short) Math.round(Math.min(1, Math.max(0, value)) * 65535);
	}

	/** A unit normal as two signed bytes (octahedral mapping), x in the low byte. */
	public static int packNormal(float x, float y, float z) {
		float sum = Math.abs(x) + Math.abs(y) + Math.abs(z);
		if (sum == 0)
			return 0;
		float ox = x / sum, oy = y / sum;
		if (z < 0) {
			float fx = (1 - Math.abs(oy)) * (ox >= 0 ? 1 : -1);
			float fy = (1 - Math.abs(ox)) * (oy >= 0 ? 1 : -1);
			ox = fx;
			oy = fy;
		}
		return (Math.round(ox * 127) & 0xFF) | (Math.round(oy * 127) & 0xFF) << 8;
	}

	/** The unit normal a packed value stands for, into {@code out}. */
	public static void unpackNormal(int packed, float[] out) {
		float ox = (byte) (packed & 0xFF) / 127.0f, oy = (byte) (packed >> 8 & 0xFF) / 127.0f;
		float z = 1 - Math.abs(ox) - Math.abs(oy);
		float x = ox, y = oy;
		if (z < 0) {
			x = (1 - Math.abs(oy)) * (ox >= 0 ? 1 : -1);
			y = (1 - Math.abs(ox)) * (oy >= 0 ? 1 : -1);
		}
		float length = (float) Math.sqrt(x * x + y * y + z * z);
		out[0] = x / length;
		out[1] = y / length;
		out[2] = z / length;
	}

	/**
	 * The two reference directions at right angles to a normal that tangent angles are measured from: the first three of
	 * {@code out} are angle zero, the last three a quarter turn. The shaders build the same pair.
	 */
	public static void tangentFrame(float nx, float ny, float nz, float[] out) {
		// any direction not along the normal
		float ax = 0, ay = 1, az = 0;
		if (Math.abs(ny) > 0.999f) {
			ax = 1;
			ay = 0;
		}
		// first = normalize(cross(a, n)), second = cross(n, first)
		float fx = ay * nz - az * ny, fy = az * nx - ax * nz, fz = ax * ny - ay * nx;
		float length = (float) Math.sqrt(fx * fx + fy * fy + fz * fz);
		fx /= length;
		fy /= length;
		fz /= length;
		out[0] = fx;
		out[1] = fy;
		out[2] = fz;
		out[3] = ny * fz - nz * fy;
		out[4] = nz * fx - nx * fz;
		out[5] = nx * fy - ny * fx;
	}

	/** A tangent, at right angles to the normal, as an angle around it in 256 steps. */
	public static int packTangent(float nx, float ny, float nz, float tx, float ty, float tz) {
		float[] frame = new float[6];
		tangentFrame(nx, ny, nz, frame);
		double angle = Math.atan2(tx * frame[3] + ty * frame[4] + tz * frame[5], tx * frame[0] + ty * frame[1] + tz * frame[2]);
		return (int) Math.round(angle / (2 * Math.PI) * 256) & 0xFF;
	}

	/** The tangent a packed angle stands for, around a normal, into {@code out}. */
	public static void unpackTangent(int packed, float nx, float ny, float nz, float[] out) {
		float[] frame = new float[6];
		tangentFrame(nx, ny, nz, frame);
		double angle = (packed & 0xFF) / 256.0 * 2 * Math.PI;
		float cos = (float) Math.cos(angle), sin = (float) Math.sin(angle);
		out[0] = frame[0] * cos + frame[3] * sin;
		out[1] = frame[1] * cos + frame[4] * sin;
		out[2] = frame[2] * cos + frame[5] * sin;
	}
}
