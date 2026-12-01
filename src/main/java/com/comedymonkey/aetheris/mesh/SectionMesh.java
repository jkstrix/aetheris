package com.comedymonkey.aetheris.mesh;

import java.nio.ByteBuffer;

/**
 * One section's geometry as the mesher made it, before it reaches the GPU: packed {@link TerrainVertex}es, four to a
 * quad, in two passes.
 *
 * @param opaque      solid and cutout geometry, or null if there is none
 * @param translucent geometry drawn blended (water, glass), or null if there is none
 * @param nanos       how long meshing took
 * @param lights      the section's light-giving blocks, seven numbers each ({@link #LIGHT_FLOATS}): where the light is
 *                    within the section (x, y, z in blocks), how far it reaches in blocks (the game's light level, 1 to
 *                    15), and its colour relative to plain torchlight (red, green, blue); or null if there are none
 */
public record SectionMesh(ByteBuffer opaque, ByteBuffer translucent, long nanos, float[] lights) {
	public static final int LIGHT_FLOATS = 7;

	public SectionMesh(ByteBuffer opaque, ByteBuffer translucent, long nanos) {
		this(opaque, translucent, nanos, null);
	}

	public int opaqueVertices() {
		return opaque == null ? 0 : opaque.capacity() / TerrainVertex.BYTES;
	}

	/**
	 * How many of the opaque mesh's vertices, from its start, belong to quads with no holes in them, before the first
	 * quad that has holes ({@link TerrainVertex#FLAG_CUTOUT}). The mesher puts all such quads first
	 * ({@link QuadWriter#takeCutoutLast}); a mesh made otherwise is still told truly, everything from its first quad with
	 * holes on counting as having them.
	 */
	public int opaqueSolidVertices() {
		int count = opaqueVertices() & ~3;
		for (int vertex = 0; vertex < count; vertex += 4)
			if ((opaque.get(vertex * TerrainVertex.BYTES + 19) & TerrainVertex.FLAG_CUTOUT) != 0)
				return vertex;
		return count;
	}

	/**
	 * How many of the opaque mesh's vertices, from its start, belong to quads no fragment of which the G-buffer's shader
	 * may throw away ({@link TerrainVertex#mayDiscard}), before the first quad of which it may. Those are drawn with the
	 * shader built without {@code discard}, and everything from there on with the shader as it is. The mesher puts all
	 * such quads first ({@link QuadWriter#takeCutoutLast}); a mesh made otherwise is still told truly, everything from its
	 * first quad that may lose a fragment on counting as one that may.
	 */
	public int opaquePlainVertices() {
		int count = opaqueVertices() & ~3;
		for (int vertex = 0; vertex < count; vertex += 4)
			if (TerrainVertex.quadMayDiscard(opaque, vertex * TerrainVertex.BYTES))
				return vertex;
		return count;
	}

	/**
	 * Where the groups of the opaque mesh's quads by the way they face end, for the section table ({@link QuadGroups#ends});
	 * null if there is no opaque mesh.
	 */
	public int[] opaqueGroupEnds() {
		return opaque == null ? null : QuadGroups.ends(opaque, opaqueVertices() / 4);
	}

	public int translucentVertices() {
		return translucent == null ? 0 : translucent.capacity() / TerrainVertex.BYTES;
	}

	public boolean isEmpty() {
		return opaque == null && translucent == null;
	}
}
