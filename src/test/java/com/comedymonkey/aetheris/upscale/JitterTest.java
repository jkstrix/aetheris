package com.comedymonkey.aetheris.upscale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.Set;

import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.junit.jupiter.api.Test;

/** The sub-pixel jitter's sequence (stage U1), and what shifting a projection by it does to the points it draws. */
class JitterTest {
	@Test
	void theHaltonSequenceIsTheDigitsWrittenBackwards() {
		assertEquals(0, Jitter.halton(0, 2));
		assertEquals(1 / 2f, Jitter.halton(1, 2));
		assertEquals(1 / 4f, Jitter.halton(2, 2));
		assertEquals(3 / 4f, Jitter.halton(3, 2));
		assertEquals(1 / 8f, Jitter.halton(4, 2));
		assertEquals(5 / 8f, Jitter.halton(5, 2));
		assertEquals(1 / 3f, Jitter.halton(1, 3), 1e-7);
		assertEquals(2 / 3f, Jitter.halton(2, 3), 1e-7);
		assertEquals(1 / 9f, Jitter.halton(3, 3), 1e-7);
		assertEquals(4 / 9f, Jitter.halton(4, 3), 1e-7);
		assertEquals(7 / 9f, Jitter.halton(5, 3), 1e-7);
	}

	/**
	 * Eight times the square of the factor, as the table in section 3.7.1.1 of DLSS's guide has it for each mode, and
	 * never fewer than the sixteen its section 2.2 asks for.
	 */
	@Test
	void thePhasesGrowWithTheSquareOfTheUpscalingFactor() {
		assertEquals(16, Jitter.phases(3840, 3840), "native (DLAA): the guide's table says 8, its summary at least 16");
		assertEquals(16, Jitter.phases(3840, 7680), "drawn larger than shown is never fewer than sixteen");
		assertEquals(16, Jitter.phases(3840, 0));
		assertEquals(18, Jitter.phases(3840, 2560), "quality, factor 1.5");
		assertEquals(24, Jitter.phases(3840, 2227), "balanced, factor 1.724");
		assertEquals(32, Jitter.phases(3840, 1920), "performance, factor 2");
		assertEquals(72, Jitter.phases(3840, 1280), "ultra performance, factor 3");
	}

	@Test
	void everyShiftIsInsideThePixelAndTheSequenceRepeats() {
		Jitter jitter = new Jitter();
		assertEquals(-1, jitter.phase(), "nothing before the first frame");
		Set<Long> seen = new HashSet<>();
		double sumX = 0, sumY = 0;
		float firstX = 0, firstY = 0;
		for (int frame = 0; frame < 16; frame++) {
			jitter.advance(1920, 1920);
			assertEquals(frame, jitter.phase());
			assertTrue(jitter.pixelX() >= -0.5f && jitter.pixelX() < 0.5f, "across: " + jitter.pixelX());
			assertTrue(jitter.pixelY() >= -0.5f && jitter.pixelY() < 0.5f, "up: " + jitter.pixelY());
			assertTrue(seen.add(((long) Float.floatToIntBits(jitter.pixelX()) << 32) | Float.floatToIntBits(jitter.pixelY()) & 0xffffffffL), "each phase is a place of its own");
			sumX += jitter.pixelX();
			sumY += jitter.pixelY();
			if (frame == 0) {
				firstX = jitter.pixelX();
				firstY = jitter.pixelY();
			}
		}
		// over a whole sequence the shifts nearly balance: the picture is not dragged to one side
		assertEquals(0, sumX / 16, 0.05);
		assertEquals(0, sumY / 16, 0.05);
		jitter.advance(1920, 1920);
		assertEquals(0, jitter.phase(), "after sixteen, the first again");
		assertEquals(firstX, jitter.pixelX());
		assertEquals(firstY, jitter.pixelY());
		assertEquals(0, firstX, "the first phase is Halton place 1 less a half: the middle across");
		assertEquals(1 / 3f - 0.5f, firstY, 1e-7);
	}

	@Test
	void rayReconstructionIsGivenAtLeastThirtyTwoPhases() {
		Jitter jitter = new Jitter();
		jitter.advance(3840, 2560, Jitter.RAY_RECONSTRUCTION_PHASES);
		assertEquals(32, jitter.phases(), "quality would be 18");
		jitter.advance(3840, 1280, Jitter.RAY_RECONSTRUCTION_PHASES);
		assertEquals(72, jitter.phases(), "more where the factor asks for more");
		jitter.advance(3840, 2560);
		assertEquals(18, jitter.phases(), "without it, as before");
	}

	@Test
	void aChangeOfScaleStartsTheSequenceAgain() {
		Jitter jitter = new Jitter();
		for (int frame = 0; frame < 5; frame++)
			jitter.advance(3840, 3840);
		assertEquals(4, jitter.phase());
		assertEquals(16, jitter.phases());
		jitter.advance(3840, 1920);
		assertEquals(0, jitter.phase());
		assertEquals(32, jitter.phases());
		jitter.advance(3840, 1920);
		jitter.reset();
		jitter.advance(3840, 1920);
		assertEquals(0, jitter.phase(), "a reset starts it again too");
	}

	@Test
	void theShiftInClipSpaceIsTwoPerPixelOverTheSize() {
		Jitter jitter = new Jitter();
		jitter.advance(1920, 1920);
		jitter.advance(1920, 1920);
		assertEquals(2 * jitter.pixelX() / 1920, jitter.clipX(1920));
		assertEquals(2 * jitter.pixelY() / 1080, jitter.clipY(1080));
	}

	/**
	 * The shift is put in front of the projection (Matrix4f.translateLocal, as integration.Upscaling.sizeAndJitter does): every
	 * point, near or far, lands exactly that far over on the screen, its depth unchanged, and the same translation the
	 * other way (TerrainRenderer.steady) gives back the projection as it was. A projection with view bobbing folded in, as
	 * the game's is, behaves the same.
	 */
	@Test
	void shiftingTheProjectionMovesEveryPointByTheSameFractionOfAPixel() {
		Matrix4f bobbed = new Matrix4f().perspective((float) Math.toRadians(70), 16f / 9f, 0.05f, 2000).mul(new Matrix4f().translate(0.02f, -0.03f, 0).rotateZ(0.01f));
		float clipX = 2 * 0.375f / 1920, clipY = 2 * -0.2f / 1080;
		Matrix4f shifted = new Matrix4f(bobbed).translateLocal(clipX, clipY, 0);
		for (float[] point : new float[][] {{0, 0, -1}, {3, 2, -10}, {-50, 7, -400}, {0.1f, -0.2f, -0.06f}}) {
			Vector4f plain = bobbed.transform(new Vector4f(point[0], point[1], point[2], 1));
			Vector4f moved = shifted.transform(new Vector4f(point[0], point[1], point[2], 1));
			assertEquals(plain.x / plain.w + clipX, moved.x / moved.w, 1e-6, "across");
			assertEquals(plain.y / plain.w + clipY, moved.y / moved.w, 1e-6, "up");
			assertEquals(plain.z / plain.w, moved.z / moved.w, 1e-7, "depth is untouched");
		}
		Matrix4f back = new Matrix4f(shifted).translateLocal(-clipX, -clipY, 0);
		assertTrue(back.equals(bobbed, 1e-6f), "the shift taken out again gives the projection as it was");
	}
}
