package com.comedymonkey.aetheris.gfx.gl46;

import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL33;
import org.lwjgl.opengl.GL45;

import com.comedymonkey.aetheris.gfx.api.GpuTimestamps;

/**
 * Readings of the GPU's clock as OpenGL timestamp queries ({@code glQueryCounter} with {@code GL_TIMESTAMP}), one query
 * for each place. Timestamps, unlike elapsed-time queries, do not clash with one another or with another mod's timers.
 */
final class Gl46Timestamps implements GpuTimestamps {
	private final String label;
	private final int[] queries;
	private boolean closed;

	Gl46Timestamps(String label, int size) {
		if (size <= 0)
			throw new IllegalArgumentException(label + ": a row of timestamps needs at least one place");
		this.label = label;
		queries = new int[size];
		GL45.glCreateQueries(GL33.GL_TIMESTAMP, queries);
	}

	@Override
	public String label() {
		return label;
	}

	@Override
	public int size() {
		return queries.length;
	}

	@Override
	public void stamp(int index) {
		GL33.glQueryCounter(queries[index], GL33.GL_TIMESTAMP);
	}

	@Override
	public boolean ready(int index) {
		return GL15.glGetQueryObjecti(queries[index], GL15.GL_QUERY_RESULT_AVAILABLE) != 0;
	}

	@Override
	public long read(int index) {
		return GL33.glGetQueryObjectui64(queries[index], GL15.GL_QUERY_RESULT);
	}

	@Override
	public void close() {
		if (closed)
			return;
		closed = true;
		GL15.glDeleteQueries(queries);
	}
}
