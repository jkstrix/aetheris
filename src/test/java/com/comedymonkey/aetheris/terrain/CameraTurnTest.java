package com.comedymonkey.aetheris.terrain;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

/** Ray reconstruction's two matrices, out of the one view-projection the renderer keeps (TerrainRenderer.cameraTurn). */
class CameraTurnTest {
	private static void assertSame(Matrix4f expected, Matrix4f actual, String what) {
		float[] e = expected.get(new float[16]), a = actual.get(new float[16]);
		for (int i = 0; i < 16; i++)
			assertEquals(e[i], a[i], 1.0e-4f, what + " at " + i);
	}

	@Test
	void theTurnAndTheProjectionComeBackOutOfTheirProduct() {
		Matrix4f projection = new Matrix4f().perspective((float) Math.toRadians(70), 16f / 9f, 0.05f, 1024f);
		Matrix4f turn = new Matrix4f().rotateX(0.4f).rotateY(-2.1f);
		Matrix4f viewProjection = new Matrix4f(projection).mul(turn);
		Matrix4f found = TerrainRenderer.cameraTurn(viewProjection);
		assertSame(turn, found, "the turn");
		assertSame(projection, new Matrix4f(viewProjection).mul(new Matrix4f(found).transpose()), "the projection");
	}

	@Test
	void aBobbedProjectionStillMultipliesBackToTheWhole() {
		// (the game's view bobbing: a small tilt and shift put into the projection)
		Matrix4f projection = new Matrix4f().perspective(1.2f, 1.5f, 0.05f, 512f).mul(new Matrix4f().rotateZ(0.02f).translate(0.01f, -0.02f, 0));
		Matrix4f viewProjection = new Matrix4f(projection).mul(new Matrix4f().rotateX(-0.3f).rotateY(0.7f));
		Matrix4f found = TerrainRenderer.cameraTurn(viewProjection);
		assertEquals(1f, found.determinant(), 1.0e-4f, "a turn, nothing stretched or mirrored");
		Matrix4f rest = new Matrix4f(viewProjection).mul(new Matrix4f(found).transpose());
		assertSame(viewProjection, new Matrix4f(rest).mul(found), "the two together");
	}
}
