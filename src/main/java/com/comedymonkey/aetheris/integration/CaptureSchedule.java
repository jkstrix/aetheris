package com.comedymonkey.aetheris.integration;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * When the block entities' shapes are taken again for the ray tracer, and whether what was taken is new
 * (integration.BlockEntityCapture). Nothing in the game says when a block entity's renderer would draw something
 * different (a chest's lid lifting, a bell swinging, a book turning its pages), so the shapes are taken again once every
 * game tick and compared with the last: while they differ, they are taken every frame, so that a lid opening casts a
 * shadow that moves as smoothly as the lid does; once two in a row are the same, every tick again. Only shapes that
 * differ from the last given are given to the tracer, which builds them again each time it is given them.
 * <p>
 * Knows nothing of the game: the tick is a number, the shapes are bytes.
 */
final class CaptureSchedule {
	private final ByteBuffer last;
	private int lastBytes = -1;
	private long tick = Long.MIN_VALUE;
	private boolean moving;

	/** @param mostBytes the most bytes a capture can be */
	CaptureSchedule(int mostBytes) {
		last = ByteBuffer.allocateDirect(Math.max(mostBytes, 1)).order(ByteOrder.nativeOrder());
	}

	/** Whether the shapes are to be taken this frame: in a game tick not yet taken in, or while they are changing. */
	boolean due(long gameTick) {
		return moving || gameTick != tick;
	}

	/**
	 * The shapes have been taken in this game tick: the first {@code bytes} of {@code shapes}.
	 *
	 * @return whether they differ from those last taken, and so are to be given to the tracer
	 */
	boolean taken(long gameTick, ByteBuffer shapes, int bytes) {
		tick = gameTick;
		boolean differs = bytes != lastBytes || bytes > 0 && last.slice(0, bytes).mismatch(shapes.slice(0, bytes)) != -1;
		moving = differs;
		if (differs) {
			last.put(0, shapes, 0, bytes);
			lastBytes = bytes;
		}
		return differs;
	}

	/** Forgets what was taken: the next frame takes the shapes, and they count as new (a new tracer has none). */
	void forget() {
		tick = Long.MIN_VALUE;
		lastBytes = -1;
		moving = false;
	}
}
