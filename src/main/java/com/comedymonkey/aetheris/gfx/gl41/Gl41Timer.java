package com.comedymonkey.aetheris.gfx.gl41;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalLong;

import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL33;

import com.comedymonkey.aetheris.gfx.api.GpuTimer;

/**
 * A GPU timer on OpenGL 4.1, of the queries 3.3 has. Where the driver keeps timestamps (it says in how many bits), it
 * is made of them as the 4.6 device's is: one at the start and one at the end of each measurement, so timers nest.
 * <p>
 * A Mac's driver keeps none (0 bits) and has only the elapsed-time query, of which one runs at a time. There the time
 * is measured in pieces: whenever a timer begins or ends, the piece in progress is ended and, while any timer is still
 * measuring, another begun; each piece belongs to every timer that was measuring through it, and a measurement is the
 * sum of its pieces. So timers nest there too, at the price of a query for each begin and end.
 */
final class Gl41Timer implements GpuTimer {
	private static final int SLOTS = 6;
	/** Whether the driver keeps timestamps; found once, on the render thread. */
	private static Boolean timestamps;

	/** One elapsed-time query, shared by the measurements it is a piece of. */
	private static final class Piece {
		final int query = GL15.glGenQueries();
		int users;
		long nanos = -1;

		boolean ready() {
			if (nanos < 0 && GL15.glGetQueryObjecti(query, GL15.GL_QUERY_RESULT_AVAILABLE) != 0)
				nanos = GL33.glGetQueryObjectui64(query, GL15.GL_QUERY_RESULT);
			return nanos >= 0;
		}
	}

	/** The timers measuring now, the piece in progress, and pieces to use again. */
	private static final List<Gl41Timer> measuringNow = new ArrayList<>();
	private static final ArrayDeque<Piece> spare = new ArrayDeque<>();
	private static Piece current;

	private final String label;
	private final int[] startQueries = new int[SLOTS], endQueries = new int[SLOTS];
	/** Without timestamps: each slot's pieces. */
	@SuppressWarnings("unchecked")
	private final List<Piece>[] pieces = new List[SLOTS];
	private int write, read, pending;
	private boolean skipping, measuring, closed;

	Gl41Timer(String label) {
		this.label = label;
		if (timestamps == null)
			timestamps = GL15.glGetQueryi(GL33.GL_TIMESTAMP, GL15.GL_QUERY_COUNTER_BITS) > 0;
		if (timestamps) {
			GL15.glGenQueries(startQueries);
			GL15.glGenQueries(endQueries);
		} else
			for (int i = 0; i < SLOTS; i++)
				pieces[i] = new ArrayList<>();
	}

	/** Ends the piece in progress and, while any timer is measuring, begins the next, which is theirs. */
	private static void cut() {
		if (current != null) {
			GL15.glEndQuery(GL33.GL_TIME_ELAPSED);
			current = null;
		}
		if (measuringNow.isEmpty())
			return;
		current = spare.isEmpty() ? new Piece() : spare.pop();
		current.nanos = -1;
		current.users = measuringNow.size();
		for (Gl41Timer timer : measuringNow)
			timer.pieces[timer.write].add(current);
		GL15.glBeginQuery(GL33.GL_TIME_ELAPSED, current.query);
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
		if (skipping)
			return;
		if (timestamps)
			GL33.glQueryCounter(startQueries[write], GL33.GL_TIMESTAMP);
		else {
			measuringNow.add(this);
			cut();
		}
	}

	@Override
	public void end() {
		if (!measuring)
			throw new IllegalStateException(label + ": end without begin");
		measuring = false;
		if (skipping)
			return;
		if (timestamps)
			GL33.glQueryCounter(endQueries[write], GL33.GL_TIMESTAMP);
		else {
			measuringNow.remove(this);
			cut();
		}
		write = (write + 1) % SLOTS;
		pending++;
	}

	@Override
	public OptionalLong poll() {
		if (pending == 0)
			return OptionalLong.empty();
		long nanos;
		if (timestamps) {
			if (GL15.glGetQueryObjecti(endQueries[read], GL15.GL_QUERY_RESULT_AVAILABLE) == 0)
				return OptionalLong.empty();
			nanos = Math.max(0, GL33.glGetQueryObjectui64(endQueries[read], GL15.GL_QUERY_RESULT) - GL33.glGetQueryObjectui64(startQueries[read], GL15.GL_QUERY_RESULT));
		} else {
			nanos = 0;
			for (Piece piece : pieces[read]) {
				if (!piece.ready())
					return OptionalLong.empty();
				nanos += piece.nanos;
			}
			release(pieces[read]);
		}
		read = (read + 1) % SLOTS;
		pending--;
		return OptionalLong.of(nanos);
	}

	private static void release(List<Piece> pieces) {
		for (Piece piece : pieces)
			if (--piece.users == 0)
				spare.push(piece);
		pieces.clear();
	}

	@Override
	public void close() {
		if (closed)
			return;
		closed = true;
		if (timestamps) {
			GL15.glDeleteQueries(startQueries);
			GL15.glDeleteQueries(endQueries);
			return;
		}
		if (measuringNow.remove(this))
			cut();
		// (a piece still running for another timer, or not yet answered, is kept for use again: never deleted while it runs)
		for (List<Piece> slot : pieces)
			release(slot);
	}
}
