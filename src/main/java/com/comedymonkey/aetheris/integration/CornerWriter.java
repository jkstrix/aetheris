package com.comedymonkey.aetheris.integration;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import com.mojang.blaze3d.vertex.VertexConsumer;

/**
 * Takes what a renderer draws and writes down where the corners of its quads are, three 32-bit floats a corner, and
 * nothing else: the shapes the ray tracer stops light with (terrain.SunTracer.setBlockEntities). Colour, texture places,
 * light and normals are let go of.
 * <p>
 * No more than a set number of quads is kept; corners past that are let go of, and a quad cut off part-way is not
 * counted ({@link #quads}).
 */
final class CornerWriter implements VertexConsumer {
	/** Bytes a quad takes: four corners of three floats. */
	static final int QUAD_BYTES = 4 * 3 * Float.BYTES;

	private final ByteBuffer corners;
	private final int mostVertices;
	private int vertices;

	CornerWriter(int mostQuads) {
		corners = ByteBuffer.allocateDirect(mostQuads * QUAD_BYTES).order(ByteOrder.nativeOrder());
		mostVertices = mostQuads * 4;
	}

	/** Forgets every corner written down, to begin again. */
	void clear() {
		vertices = 0;
	}

	/** How many whole quads have been written down. */
	int quads() {
		return vertices / 4;
	}

	/** Whether quads were let go of for want of room since the last {@link #clear}. */
	boolean full() {
		return vertices >= mostVertices;
	}

	/** The corners: {@link #quads} times four of them from the start, three floats each in the machine's own order. */
	ByteBuffer corners() {
		return corners;
	}

	@Override
	public VertexConsumer addVertex(float x, float y, float z) {
		if (vertices < mostVertices) {
			corners.putFloat(vertices * 12, x).putFloat(vertices * 12 + 4, y).putFloat(vertices * 12 + 8, z);
			vertices++;
		}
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
}
