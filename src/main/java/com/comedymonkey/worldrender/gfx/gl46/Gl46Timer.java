package com.comedymonkey.worldrender.gfx.gl46;

import java.util.OptionalLong;

import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL33;
import org.lwjgl.opengl.GL45;

import com.comedymonkey.worldrender.gfx.api.GpuTimer;

/**
 * A GPU timer made of timestamp queries: one at the start and one at the end of each measurement. Timestamps, unlike
 * elapsed-time queries, can be nested and don't clash with another mod's timers. A few measurements can be waiting for
 * the GPU at once; when all are, new ones are skipped until one is read.
 */
final class Gl46Timer implements GpuTimer {
	private static final int SLOTS = 6;

	private final String label;
	private final int[] startQueries = new int[SLOTS], endQueries = new int[SLOTS];
	/** The next slot to measure into, and the oldest one not yet read. */
	private int write, read;
	private int pending;
	/** The measurement in progress was skipped: every slot was waiting. */
	private boolean skipping;
	private boolean measuring;
	private boolean closed;

	Gl46Timer(String label) {
		this.label = label;
		GL45.glCreateQueries(GL33.GL_TIMESTAMP, startQueries);
		GL45.glCreateQueries(GL33.GL_TIMESTAMP, endQueries);
	}

	@Override
	public String label() {
		return label;
	}

	@Override
	public void begin() {
		if (measuring)
			throw new IllegalStateException(label + ": begin without end");
		measuring = true;
		skipping = pending == SLOTS;
		if (!skipping)
			GL33.glQueryCounter(startQueries[write], GL33.GL_TIMESTAMP);
	}

	@Override
	public void end() {
		if (!measuring)
			throw new IllegalStateException(label + ": end without begin");
		measuring = false;
		if (skipping)
			return;
		GL33.glQueryCounter(endQueries[write], GL33.GL_TIMESTAMP);
		write = (write + 1) % SLOTS;
		pending++;
	}

	@Override
	public OptionalLong poll() {
		if (pending == 0 || GL15.glGetQueryObjecti(endQueries[read], GL15.GL_QUERY_RESULT_AVAILABLE) == 0)
			return OptionalLong.empty();
		long start = GL33.glGetQueryObjectui64(startQueries[read], GL15.GL_QUERY_RESULT);
		long end = GL33.glGetQueryObjectui64(endQueries[read], GL15.GL_QUERY_RESULT);
		read = (read + 1) % SLOTS;
		pending--;
		return OptionalLong.of(Math.max(0, end - start));
	}

	@Override
	public void close() {
		if (closed)
			return;
		closed = true;
		GL15.glDeleteQueries(startQueries);
		GL15.glDeleteQueries(endQueries);
	}
}
