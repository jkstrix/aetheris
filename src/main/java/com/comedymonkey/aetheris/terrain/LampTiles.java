package com.comedymonkey.aetheris.terrain;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import org.joml.Matrix4fc;

/**
 * Which lights the light in the air can find along the lines of sight of each part of its picture (shaders/sky/volumetric.frag,
 * lampGlow; review SH13), worked out on the CPU so that a pixel goes through those lights alone and not through every light
 * of the frame. A light's glow is walked only where the line of sight passes through the sphere of its reach, and a line
 * passes through it only where its pixel is within the sphere's outline on the screen: within the outline of the box round
 * the sphere, as {@link Bending} projects a box (a pixel wider all round, and the whole screen for a box partly behind the
 * camera), with the very matrix the pass's lines of sight are made with. So each tile of {@link #TILE} by TILE of the
 * picture's pixels is given a bit for each light whose box's outline reaches it, and a light whose bit is clear in a tile
 * would have been passed over by the first test of the loop at every pixel of it: exactly the same lights glow.
 * <p>
 * The picture is at half the frame's size; a tile's pixels look along the lines of the frame's pixels about twice as far
 * from the corner, and two of the frame's pixels more each way are taken in for the rounding.
 */
final class LampTiles {
	/** A tile's pixels each way, in the picture of the light in the air (shaders/sky/volumetric.frag's LAMP_TILE). */
	static final int TILE = 32;

	private final Bending projector = new Bending();
	private final int[] covers = new int[4];
	private int frameWidth, frameHeight, width, height, columns, rows;
	/**
	 * The tiles row by row from the bottom left, two 32-bit numbers each, the lights 0 to 31 and then 32 to 63, a bit each:
	 * as a texture of four bytes a texel, two texels a tile (as the light grid's cells are kept), the bytes of each number low
	 * first (the shader puts them back together so).
	 */
	private ByteBuffer bytes = ByteBuffer.allocateDirect(8).order(ByteOrder.LITTLE_ENDIAN);

	/**
	 * A new frame: no light in any tile.
	 *
	 * @param frameWidth the G-buffer's size, in pixels, which the matrix projects to
	 * @param width      the light in the air's picture's size
	 */
	void begin(int frameWidth, int frameHeight, int width, int height) {
		this.frameWidth = frameWidth;
		this.frameHeight = frameHeight;
		this.width = width;
		this.height = height;
		projector.begin(frameWidth, frameHeight);
		columns = Math.max(1, (width + TILE - 1) / TILE);
		rows = Math.max(1, (height + TILE - 1) / TILE);
		int wanted = columns * rows * 8;
		if (bytes.capacity() < wanted)
			bytes = ByteBuffer.allocateDirect(wanted).order(ByteOrder.LITTLE_ENDIAN);
		bytes.clear();
		for (int i = 0; i < wanted; i += 8)
			bytes.putLong(i, 0L);
		bytes.limit(wanted);
	}

	/**
	 * Light number {@code light} (0 to 63), as the shaders are given it: where it is relative to the camera, and how far its
	 * light reaches.
	 *
	 * @param viewProjection the matrix the frame was drawn with (its jitter and all), from camera-relative position to clip space
	 */
	void add(int light, Matrix4fc viewProjection, float x, float y, float z, float reach) {
		if (light < 0 || light >= 64 || !(reach > 0))
			return;
		if (!projector.covers(viewProjection, x - reach, y - reach, z - reach, x + reach, y + reach, z + reach, covers))
			return;
		// (from the frame's pixels to the picture's, and to its tiles, two of the frame's pixels wider each way)
		int fromX = tileOf(covers[0] - 2, frameWidth, width, columns), toX = tileOf(covers[2] + 2, frameWidth, width, columns);
		int fromY = tileOf(covers[1] - 2, frameHeight, height, rows), toY = tileOf(covers[3] + 2, frameHeight, height, rows);
		int word = light >> 5, bit = 1 << (light & 31);
		for (int ty = fromY; ty <= toY; ty++)
			for (int tx = fromX; tx <= toX; tx++) {
				int at = (ty * columns + tx) * 8 + word * 4;
				bytes.putInt(at, bytes.getInt(at) | bit);
			}
	}

	/** The tile of the picture a pixel of the frame is in, within the picture. */
	static int tileOf(int framePixel, int frameSize, int size, int tiles) {
		int pixel = (int) Math.floor((double) framePixel * size / Math.max(frameSize, 1));
		return Math.max(0, Math.min(tiles - 1, Math.floorDiv(pixel, TILE)));
	}

	int columns() {
		return columns;
	}

	int rows() {
		return rows;
	}

	/** The tiles' bits as written so far, from its start to its limit: a texture of four bytes a texel, columns() * 2 by rows(). */
	ByteBuffer bytes() {
		return bytes;
	}

	/** Whether light number {@code light}'s bit is set in the tile of the picture's pixel x, y (for the tests). */
	boolean holds(int x, int y, int light) {
		int at = ((y / TILE) * columns + x / TILE) * 8 + (light >> 5) * 4;
		return (bytes.getInt(at) >>> (light & 31) & 1) != 0;
	}
}
