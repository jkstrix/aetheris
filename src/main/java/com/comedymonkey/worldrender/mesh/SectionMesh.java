package com.comedymonkey.worldrender.mesh;

import java.nio.ByteBuffer;

/**
 * One section's geometry as the mesher made it, before it reaches the GPU: packed {@link TerrainVertex}es, four to a
 * quad, in two passes.
 *
 * @param opaque      solid and cutout geometry, or null if there is none
 * @param translucent geometry drawn blended (water, glass), or null if there is none
 * @param nanos       how long meshing took
 */
public record SectionMesh(ByteBuffer opaque, ByteBuffer translucent, long nanos) {
	public int opaqueVertices() {
		return opaque == null ? 0 : opaque.capacity() / TerrainVertex.BYTES;
	}

	public int translucentVertices() {
		return translucent == null ? 0 : translucent.capacity() / TerrainVertex.BYTES;
	}

	public boolean isEmpty() {
		return opaque == null && translucent == null;
	}
}
