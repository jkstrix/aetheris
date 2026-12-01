package com.comedymonkey.aetheris.mesh;

import java.nio.ByteBuffer;

/**
 * The engine's terrain vertex: 28 bytes, against the 32 of Minecraft's block format, and carrying what Minecraft's
 * does not (a material, a tangent, ambient occlusion kept apart from colour, the extent of its quad's texture).
 *
 * <pre>
 *  0  u16 x, y, z     position in the section, fixed point over -2 to 18 blocks (models may reach outside their block)
 *  6  u16 material    row in the material table
 *  8  u16 u, v        atlas coordinates, 0 to 65535 across the atlas
 * 12  u8  r, g, b, a  tint times texture colour, with no shading or ambient occlusion in it
 * 16  u8  block, sky  light, 0 to 240 as in Minecraft's lightmap coordinates
 * 18  u8  occlusion   ambient occlusion, 255 = none
 * 19  u8  flags       {@link #FLAG_CUTOUT} and the rest
 * 20  i8  nx, ny      normal, octahedral
 * 22  u8  tangent     angle of the tangent around the normal, 256 steps to the turn
 * 23  u8  reserved    zero
 * 24  u16 u, v        the atlas coordinates of the quad's opposite corner: with this vertex's own they bound the part
 *                     of the texture the quad shows, which parallax mapping must stay inside
 * </pre>
 *
 * The shaders' decoding of this lives in {@code lib/terrain_frame.glsl} and {@code lib/terrain_vertex.glsl}; the two must be changed together.
 */
public final class TerrainVertex {
	public static final int BYTES = 28;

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

	/** Writes one vertex at {@code at}. Colours and light are 0 to 255; {@code occlusion} and {@code normal} are 0 to 1 and unit length. */
	public static void put(ByteBuffer out, int at, float x, float y, float z, int material, float u, float v, int red, int green, int blue,
		int alpha, int blockLight, int skyLight, float occlusion, int flags, float nx, float ny, float nz, int tangent) {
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
		int normal = packNormal(nx, ny, nz);
		out.put(at + 20, (byte) (normal & 0xFF));
		out.put(at + 21, (byte) (normal >> 8));
		out.put(at + 22, (byte) tangent);
		out.put(at + 23, (byte) 0);
		// the opposite corner is written when the quad is complete (QuadWriter)
		out.putShort(at + 24, packUnit(u));
		out.putShort(at + 26, packUnit(v));
	}

	/** Sets the atlas coordinates of the quad's opposite corner in the vertex at {@code at}. */
	public static void putOppositeUv(ByteBuffer out, int at, float u, float v) {
		out.putShort(at + 24, packUnit(u));
		out.putShort(at + 26, packUnit(v));
	}

	public static short packPosition(float blocks) {
		float clamped = Math.min(POSITION_MAX, Math.max(POSITION_MIN, blocks));
		return (short) Math.round((clamped - POSITION_MIN) * POSITION_SCALE);
	}

	public static float unpackPosition(short packed) {
		return (packed & 0xFFFF) / POSITION_SCALE + POSITION_MIN;
	}

	private static short packUnit(float value) {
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
