package com.comedymonkey.aetheris.terrain;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

/**
 * The views the motion vectors are measured between (MotionViews, review TR13): this frame's main view is its first solid
 * pass's, measured against last frame's; a frame without one breaks the chain; and the vectors are made once a frame and
 * read only once made.
 */
class MotionViewsTest {
	private static TerrainRenderer.View view(double x, double y, double z) {
		Matrix4f viewProjection = new Matrix4f().setPerspective((float) Math.toRadians(70), 16f / 9f, 0.05f, 512).lookAlong(1, 0, 0, 0, 1, 0);
		return new TerrainRenderer.View(viewProjection, x, y, z, 320, 180, 1, 2, 3, 4, 0.5f, 0.6f, 0.7f, 1, 100, 200, false, false, 0, 1, 0, 0, 0, 0, 0, 0.4f,
			0.6f, 1, 0, 1, 0, 0, 1, 0, 0, 0, 0, Float.NaN, 0, 0.4f, 0);
	}

	private static Matrix4f steady(float shift) {
		return new Matrix4f().translation(shift, 0, 0);
	}

	@Test
	void theFirstMainViewHasNothingToBeMeasuredAgainstAndTheSecondHasTheFirst() {
		MotionViews views = new MotionViews();
		Matrix4f current = new Matrix4f(), previous = new Matrix4f();
		double[] moved = new double[3];
		views.frameStarted();
		assertNull(views.mainView(), "none before it is drawn");
		TerrainRenderer.View first = view(10, 64, 20);
		views.take(first, steady(1));
		assertSame(first, views.mainView());
		assertFalse(views.frameViews(current, previous, moved), "no last frame");
		views.frameStarted();
		TerrainRenderer.View second = view(10.5, 64, 19);
		views.take(second, steady(2));
		assertTrue(views.frameViews(current, previous, moved));
		assertEquals(steady(2), current);
		assertEquals(steady(1), previous);
		assertArrayEquals(new double[] {0.5, 0, -1}, moved, 1e-12);
	}

	@Test
	void onlyTheFirstSolidPassOfAFrameIsItsMainView() {
		MotionViews views = new MotionViews();
		views.frameStarted();
		TerrainRenderer.View main = view(0, 0, 0);
		views.take(main, steady(1));
		assertTrue(views.taken());
		views.take(view(5, 5, 5), steady(9));
		assertSame(main, views.mainView(), "another view drawn in the frame (a portal's) is not its main view");
		views.frameStarted();
		views.take(view(1, 0, 0), steady(2));
		Matrix4f current = new Matrix4f(), previous = new Matrix4f();
		double[] moved = new double[3];
		assertTrue(views.frameViews(current, previous, moved));
		assertEquals(steady(1), previous, "measured against the main view, not the later one");
		assertArrayEquals(new double[] {1, 0, 0}, moved, 1e-12);
	}

	@Test
	void aFrameWithoutTheWorldBreaksTheChain() {
		MotionViews views = new MotionViews();
		views.frameStarted();
		views.take(view(0, 0, 0), steady(1));
		// (a menu over a loading screen: no world drawn this frame)
		views.frameStarted();
		assertFalse(views.taken());
		views.frameStarted();
		views.take(view(1, 0, 0), steady(2));
		assertFalse(views.frameViews(new Matrix4f(), new Matrix4f(), new double[3]), "nothing to measure against");
		views.frameStarted();
		views.take(view(2, 0, 0), steady(3));
		assertTrue(views.frameViews(new Matrix4f(), new Matrix4f(), new double[3]), "the chain again from there");
	}

	@Test
	void theFramesBlockIsGivenLastFramesViewAndHowFarTheCameraHasMovedSince() {
		MotionViews views = new MotionViews();
		ByteBuffer block = ByteBuffer.allocateDirect(96).order(ByteOrder.nativeOrder());
		views.frameStarted();
		views.putPrevious(block, 0, 64, 5, 6, 7);
		assertEquals(0, block.getFloat(76), "no last frame before the first");
		views.take(view(30_000_000.25, 64, -20), steady(1));
		views.frameStarted();
		views.take(view(30_000_000.5, 64, -20), steady(2));
		views.putPrevious(block, 0, 64, 30_000_000.5, 65, -21);
		Matrix4f previous = new Matrix4f().set(0, block);
		assertEquals(steady(1), previous, "last frame's main view, without its jitter");
		assertEquals(0.25f, block.getFloat(64), "worked out in doubles, far from the world's origin");
		assertEquals(1, block.getFloat(68));
		assertEquals(-1, block.getFloat(72));
		assertEquals(1, block.getFloat(76), "there was a last frame");
	}

	@Test
	void theVectorsAreMadeOnceAFrameAndReadOnlyOnceMade() {
		MotionViews views = new MotionViews();
		views.frameStarted();
		assertFalse(views.made());
		views.making();
		assertTrue(views.made());
		assertFalse(views.valid(), "being made, not yet made");
		views.madeWhole();
		assertTrue(views.valid());
		views.lost();
		assertFalse(views.valid(), "their texture let go of");
		views.madeWhole();
		views.frameStarted();
		assertFalse(views.made(), "made again in the next frame");
		assertFalse(views.valid(), "last frame's are not this frame's");
	}
}
