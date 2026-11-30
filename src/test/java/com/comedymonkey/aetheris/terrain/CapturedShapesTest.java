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

	/** Vertices of one quad facing up and one triangle, each with how it looks as the vertex shader writes it. */
	@Test
	void eachQuadLooksAsItsVerticesSayTheMeanOfTheirColoursTheMostOfTheirLight() {
		ByteBuffer positions = ByteBuffer.allocateDirect(7 * CapturedShapes.VERTEX_BYTES).order(ByteOrder.nativeOrder());
		float[][] places = {{0, 0, 0}, {0, 0, 1}, {1, 0, 1}, {1, 0, 0}, {0, 0, 0}, {0, 1, 0}, {1, 0, 0}};
		// red, green, blue and a light word for each: the quad two reds and two blacks; the triangle all white, one corner lit
		int[] looks = {0x2F0000FF, 0x2F0000FF, 0x2F000000, 0x5F000000, 0x00FFFFFF, 0x00FFFFFF, 0xF3FFFFFF};
		for (int i = 0; i < 7; i++)
			positions.putFloat(i * 16, places[i][0]).putFloat(i * 16 + 4, places[i][1]).putFloat(i * 16 + 8, places[i][2]).putInt(i * 16 + 12, looks[i]);
		ByteBuffer corners = corners(2), lookBuffer = ByteBuffer.allocateDirect(2 * ShapeLooks.BYTES).order(ByteOrder.nativeOrder());
		List<CapturedShapes.Draw> draws = List.of(new CapturedShapes.Draw(0, 4, 1, null), new CapturedShapes.Draw(4, 3, 1, new int[] {0, 1, 2}));
		assertEquals(2, CapturedShapes.assemble(positions, 7, draws, corners, lookBuffer, 2));
		// the quad: half red; block light the most of 15, 15, 15, 15; sky light the most of 2, 2, 2, 5
		assertEquals(ShapeLooks.colour(127.5f / 255f, 0, 0, 15, 5), lookBuffer.getInt(0));
		float[] up = ShapeLooks.unpackFacing(lookBuffer.getInt(4));
		assertEquals(1, up[1], 1e-3, "it faces up, the way it is wound");
		// the triangle: its three corners, not four with the last twice; white, block light 3 and sky light 15 from its last
		assertEquals(ShapeLooks.colour(1, 1, 1, 3, 15), lookBuffer.getInt(ShapeLooks.BYTES));
		float[] facing = ShapeLooks.unpackFacing(lookBuffer.getInt(ShapeLooks.BYTES + 4));
		assertEquals(-1, facing[2], 1e-3, "a triangle in the plane of x and y, wound to face -z");
		// and without somewhere to put them, the corners alone, as before
		assertEquals(2, CapturedShapes.assemble(positions, 7, draws, corners(2), 2));
	}

	/**
	 * What is put together for a made-up frame of Flywheel's parts (meshes of quads and of triangles, many instances, every
	 * colour and light, quads turned every way) is, corners and looks, the bytes it was before it was made faster: their
	 * CRC-32, taken as it was (commit 0e603b4).
	 */
	@Test
	void aFrameOfPartsIsPutTogetherAsTheBytesItWasBefore() {
		int vertices = 12_000;
		ByteBuffer positions = ByteBuffer.allocateDirect(vertices * CapturedShapes.VERTEX_BYTES).order(ByteOrder.nativeOrder());
		java.util.Random random = new java.util.Random(22);
		for (int i = 0; i < vertices; i++)
			positions.putFloat(i * 16, random.nextFloat() * 40 - 20).putFloat(i * 16 + 4, random.nextFloat() * 8).putFloat(i * 16 + 8, random.nextFloat() * 40 - 20)
				.putInt(i * 16 + 12, random.nextInt());
		List<CapturedShapes.Draw> draws = List.of(new CapturedShapes.Draw(0, 24, 100, null), new CapturedShapes.Draw(2400, 9, 200, new int[] {0, 1, 2, 3, 4, 5, 6, 7, 8, 8, 0, 4}),
			new CapturedShapes.Draw(4200, 4, 1500, null));
		int most = 4000;
		ByteBuffer corners = corners(most), looks = ByteBuffer.allocateDirect(most * ShapeLooks.BYTES).order(ByteOrder.nativeOrder());
		int quads = CapturedShapes.assemble(positions, vertices, draws, corners, looks, most);
		assertEquals(EXPECTED_QUADS, quads);
		java.util.zip.CRC32 crc = new java.util.zip.CRC32();
		crc.update(corners.slice(0, quads * 4 * CapturedShapes.CORNER_BYTES));
		crc.update(looks.slice(0, quads * ShapeLooks.BYTES));
		assertEquals(EXPECTED_CRC, crc.getValue());
	}

	private static final int EXPECTED_QUADS = 2900;
	private static final long EXPECTED_CRC = 2514876053L;

	@Test
	void quadsOfCountsWhatADrawMakes() {
		assertEquals(6, CapturedShapes.quadsOf(new CapturedShapes.Draw(0, 8, 3, null)));
		assertEquals(4, CapturedShapes.quadsOf(new CapturedShapes.Draw(0, 4, 2, new int[] {0, 1, 2, 0, 2, 3})));
	}
}
