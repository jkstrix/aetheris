package com.comedymonkey.aetheris.integration;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * When the block entities' shapes are taken again for the ray tracer, and whether what was taken is new
 * (integration.BlockEntityCapture). Nothing in the game says when a block entity's renderer would draw something
 * different (a chest's lid lifting, a bell swinging, a book turning its pages), so the shapes are taken again once every
 * game tick and compared with the last: while they differ, they are taken every frame, so that a lid opening casts a
 * shadow that moves as smoothly as the lid does; once two in a row are the same, every tick again. Only shapes that
 * differ from the last given are given to the tracer, which builds them again each time it is given them. The shapes'
 * looks (what a mirrored ray sees of them) are compared with them: a texture read since, or a banner dyed anew, is a
 * change too.
 * <p>
 * Knows nothing of the game: the tick is a number, the shapes and their looks are bytes.
 */
final class CaptureSchedule {
	/**
	 * Where a schedule keeps the last shapes and looks it was given, to compare the next with: some megabytes, made once and
	 * given to each schedule made anew over it (BlockEntityCapture makes one with each tracer). What it holds is read only
	 * as far as the schedule it serves has written it, so a new schedule over it is one that has taken nothing.
	 */
	static final class Kept {
		final ByteBuffer last, lastLooks;

		/**
		 * @param mostBytes     the most bytes a capture's shapes can be
		 * @param mostLookBytes and their looks
		 */
		Kept(int mostBytes, int mostLookBytes) {
			last = ByteBuffer.allocateDirect(Math.max(mostBytes, 1)).order(ByteOrder.nativeOrder());
			lastLooks = ByteBuffer.allocateDirect(Math.max(mostLookBytes, 1)).order(ByteOrder.nativeOrder());
		}
	}

	private final ByteBuffer last, lastLooks;
	private int lastBytes = -1, lastLookBytes = -1;
	private long tick = Long.MIN_VALUE;
	private boolean moving;

	/** @param mostBytes the most bytes a capture's shapes can be */
	CaptureSchedule(int mostBytes) {
		this(mostBytes, 0);
	}

	/**
	 * @param mostBytes     the most bytes a capture's shapes can be
	 * @param mostLookBytes and their looks
	 */
	CaptureSchedule(int mostBytes, int mostLookBytes) {
		this(new Kept(mostBytes, mostLookBytes));
	}

	/** A schedule that has taken nothing, keeping what it is given in {@code kept} (which no other schedule in use may share). */
	CaptureSchedule(Kept kept) {
		last = kept.last;
		lastLooks = kept.lastLooks;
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
		return taken(gameTick, shapes, bytes, null, 0);
	}

	/**
	 * The shapes have been taken in this game tick, the first {@code bytes} of {@code shapes}, and the first
	 * {@code lookBytes} of {@code looks} say how they look (null for nothing said).
	 *
	 * @return whether either differs from what was last taken, and so they are to be given to the tracer
	 */
	boolean taken(long gameTick, ByteBuffer shapes, int bytes, ByteBuffer looks, int lookBytes) {
		tick = gameTick;
		if (looks == null)
			lookBytes = 0;
		boolean differs = bytes != lastBytes || bytes > 0 && last.slice(0, bytes).mismatch(shapes.slice(0, bytes)) != -1;
		differs |= lookBytes != lastLookBytes || lookBytes > 0 && lastLooks.slice(0, lookBytes).mismatch(looks.slice(0, lookBytes)) != -1;
		moving = differs;
		if (differs) {
			last.put(0, shapes, 0, bytes);
			lastBytes = bytes;
			if (lookBytes > 0)
				lastLooks.put(0, looks, 0, lookBytes);
			lastLookBytes = lookBytes;
		}
		return differs;
	}
}
