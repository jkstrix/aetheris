package com.comedymonkey.worldrender.mesh;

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

	public int translucentVertices() {
		return translucent == null ? 0 : translucent.capacity() / TerrainVertex.BYTES;
	}

	public boolean isEmpty() {
		return opaque == null && translucent == null;
	}
}
