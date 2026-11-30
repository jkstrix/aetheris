package com.comedymonkey.aetheris.terrain;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;

import org.junit.jupiter.api.Test;

/** The shapes of what Flywheel drew, made into quads again from where its vertices ended up. */
class CapturedShapesTest {
	/** Vertices numbered from zero, each at (n, 2n, 3n). */
	private static ByteBuffer numbered(int count) {
		ByteBuffer positions = ByteBuffer.allocateDirect(count * CapturedShapes.VERTEX_BYTES).order(ByteOrder.nativeOrder());
		for (int i = 0; i < count; i++)
			positions.putFloat(i * 16, i).putFloat(i * 16 + 4, 2 * i).putFloat(i * 16 + 8, 3 * i).putFloat(i * 16 + 12, 1);
		return positions;
	}

	private static ByteBuffer corners(int quads) {
		return ByteBuffer.allocateDirect(quads * 4 * CapturedShapes.CORNER_BYTES).order(ByteOrder.nativeOrder());
	}

	/** Which vertex a corner was taken from (its x is the vertex's number). */
	private static int vertexAt(ByteBuffer corners, int corner) {
		return Math.round(corners.getFloat(corner * CapturedShapes.CORNER_BYTES));
	}

	@Test
	void aMeshOfQuadsComesBackFourVerticesAQuadForEachInstance() {
		ByteBuffer corners = corners(16);
		// two instances of a mesh of two quads, starting at vertex 4
		int quads = CapturedShapes.assemble(numbered(32), 32, List.of(new CapturedShapes.Draw(4, 8, 2, null)), corners, 16);
		assertEquals(4, quads);
		for (int corner = 0; corner < 16; corner++)
			assertEquals(4 + corner, vertexAt(corners, corner));
		assertEquals(3 * 5, corners.getFloat(CapturedShapes.CORNER_BYTES + 8), 0, "and every coordinate of the vertex");
	}

	@Test
	void aTriangleBecomesAQuadWithItsLastCornerTwice() {
		ByteBuffer corners = corners(4);
		int quads = CapturedShapes.assemble(numbered(16), 16, List.of(new CapturedShapes.Draw(0, 3, 2, new int[] {2, 0, 1})), corners, 4);
		assertEquals(2, quads);
		assertEquals(List.of(2, 0, 1, 1, 5, 3, 4, 4), List.of(vertexAt(corners, 0), vertexAt(corners, 1), vertexAt(corners, 2), vertexAt(corners, 3),
			vertexAt(corners, 4), vertexAt(corners, 5), vertexAt(corners, 6), vertexAt(corners, 7)));
	}

	@Test
	void noMoreThanTheMostAreTakenAndADrawPastTheLimitIsLeftOut() {
		ByteBuffer corners = corners(3);
		List<CapturedShapes.Draw> draws = List.of(new CapturedShapes.Draw(0, 4, 1, null), new CapturedShapes.Draw(4, 4, 10, null));
		assertEquals(3, CapturedShapes.assemble(numbered(64), 64, draws, corners, 3));
		assertEquals(1, CapturedShapes.assemble(numbered(64), 20, draws, corners(16), 16), "the second draw's vertices were not all written down");
	}

	@Test
	void quadsOfCountsWhatADrawMakes() {
		assertEquals(6, CapturedShapes.quadsOf(new CapturedShapes.Draw(0, 8, 3, null)));
		assertEquals(4, CapturedShapes.quadsOf(new CapturedShapes.Draw(0, 4, 2, new int[] {0, 1, 2, 0, 2, 3})));
	}
}
