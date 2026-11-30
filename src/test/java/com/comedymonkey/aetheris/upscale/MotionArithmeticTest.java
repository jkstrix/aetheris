package com.comedymonkey.aetheris.upscale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.junit.jupiter.api.Test;

/**
 * The reprojection arithmetic of shaders/upscale/motion.frag (stage U2), done here in Java step for step, against what
 * the motion vectors must show: nothing standing still; turning, the same motion near and far along a row; walking,
 * more near than far; and the frames' jitter never in them.
 */
class MotionArithmeticTest {
	private static final float ASPECT = 16f / 9f;

	/** A view looking along -z, turned by a yaw (radians, about the up axis), from camera-relative world positions to clip space. */
	static Matrix4f view(float yaw) {
		return new Matrix4f().perspective((float) Math.toRadians(70), ASPECT, 0.05f, 2000).rotateY(yaw);
	}

	/**
	 * motion.frag, line for line: from a place on the screen (0 to 1) and the depth stored there, with this frame's view as
	 * drawn (jitter in it), last frame's view without its jitter, how far the camera moved, and this frame's jitter.
	 *
	 * @return the motion as a share of the screen (last frame's place minus this frame's), and 1 or 0 for whether the
	 *         surface was on the screen last frame
	 */
	static float[] motion(Matrix4f drawn, Matrix4f previousSteady, Vector3f moved, float jitterX, float jitterY, float screenX, float screenY, float depth) {
		Vector4f clip = new Matrix4f(drawn).invert().transform(new Vector4f(screenX * 2 - 1, screenY * 2 - 1, depth * 2 - 1, 1));
		Vector3f position = new Vector3f(clip.x / clip.w, clip.y / clip.w, clip.z / clip.w);
		float nowX = screenX - jitterX * 0.5f, nowY = screenY - jitterY * 0.5f;
		Vector4f before = previousSteady.transform(new Vector4f(position.x + moved.x, position.y + moved.y, position.z + moved.z, 1));
		float thenX = before.x / before.w * 0.5f + 0.5f, thenY = before.y / before.w * 0.5f + 0.5f;
		boolean known = before.w > 0 && thenX >= 0 && thenX <= 1 && thenY >= 0 && thenY <= 1;
		return new float[] {known ? thenX - nowX : 0, known ? thenY - nowY : 0, known ? 1 : 0};
	}

	/** Where a camera-relative point lands under a view: x and y on the screen (0 to 1) and its stored depth. */
	static float[] screen(Matrix4f view, Vector3f point) {
		Vector4f clip = view.transform(new Vector4f(point, 1));
		return new float[] {clip.x / clip.w * 0.5f + 0.5f, clip.y / clip.w * 0.5f + 0.5f, clip.z / clip.w * 0.5f + 0.5f};
	}

	/** The motion of a point in the world seen this frame from a camera, last frame from a camera {@code moved} behind it. */
	static float[] motionOfPoint(Matrix4f previous, Matrix4f now, Vector3f moved, float jitterX, float jitterY, Vector3f point) {
		Matrix4f drawn = new Matrix4f(now).translateLocal(jitterX, jitterY, 0);
		float[] at = screen(drawn, point);
		return motion(drawn, previous, moved, jitterX, jitterY, at[0], at[1], at[2]);
	}

	@Test
	void standingStillThereIsNoMotion() {
		Matrix4f view = view(0.3f);
		for (Vector3f point : new Vector3f[] {new Vector3f(1, 0.5f, -3), new Vector3f(-20, 4, -60), new Vector3f(100, -30, -900)}) {
			float[] motion = motionOfPoint(view, view, new Vector3f(), 0, 0, point);
			assertEquals(1, motion[2]);
			assertEquals(0, motion[0], 1e-5);
			assertEquals(0, motion[1], 1e-5);
		}
	}

	/** The jitter moves where the surface is drawn, not where it is: motion with jitter is the motion without it. */
	@Test
	void theJitterIsNeverInTheMotion() {
		Matrix4f before = view(0), now = view(0.02f);
		Vector3f moved = new Vector3f(0.1f, 0, -0.3f);
		for (Vector3f point : new Vector3f[] {new Vector3f(2, 1, -5), new Vector3f(-30, 2, -80)}) {
			float[] plain = motionOfPoint(before, now, moved, 0, 0, point);
			float[] jittered = motionOfPoint(before, now, moved, 2 * 0.4f / 1920, 2 * -0.3f / 1080, point);
			assertEquals(plain[0], jittered[0], 2e-5);
			assertEquals(plain[1], jittered[1], 2e-5);
		}
		// and standing still with a different jitter each frame: still none
		float[] still = motionOfPoint(view(0), view(0), new Vector3f(), 2 * 0.25f / 1920, 2 * 0.1f / 1080, new Vector3f(1, 1, -10));
		assertEquals(0, still[0], 1e-5);
		assertEquals(0, still[1], 1e-5);
	}

	/** Turning on the spot, a near and a far point at the same place on the screen moved the same. */
	@Test
	void turningMovesNearAndFarAlike() {
		Matrix4f before = view(0), now = view(0.03f);
		float nearDistance = 2, farDistance = 600;
		for (float across : new float[] {-0.4f, 0, 0.3f}) {
			// two points in the same direction from the camera, at very different distances
			Vector3f near = new Vector3f(across, 0, -1).normalize(nearDistance), far = new Vector3f(across, 0, -1).normalize(farDistance);
			float[] a = motionOfPoint(before, now, new Vector3f(), 0, 0, near);
			float[] b = motionOfPoint(before, now, new Vector3f(), 0, 0, far);
			assertTrue(Math.abs(a[0]) > 0.005f, "turning moves the picture across");
			assertEquals(a[0], b[0], 1e-4);
			assertEquals(a[1], b[1], 1e-4);
		}
	}

	/** Walking forward, what is near moves across the screen more than what is far. */
	@Test
	void walkingMovesNearMoreThanFar() {
		Matrix4f view = view(0);
		// last frame the camera was 0.2 blocks further back (the view looks along -z, so back is +z): what is added to a
		// position relative to this frame's camera to have it relative to last frame's is this camera less that one
		Vector3f moved = new Vector3f(0, 0, -0.2f);
		float[] near = motionOfPoint(view, view, moved, 0, 0, new Vector3f(1, -0.5f, -3));
		float[] far = motionOfPoint(view, view, moved, 0, 0, new Vector3f(100, -50, -300));
		assertTrue(Math.abs(near[0]) > 10 * Math.abs(far[0]), "near " + near[0] + ", far " + far[0]);
		// walking in, everything spreads out from the middle: last frame it was nearer the middle
		assertTrue(near[0] < 0 && near[1] > 0, "to the right and below: it was further left and higher, towards the middle");
	}

	/**
	 * shaders/upscale/temporal.frag looks for a point of the unshifted screen among this frame's samples at its place plus
	 * the jitter, in pixels of the render size: a point drawn with the shifted projection does land there.
	 */
	@Test
	void theUpscalerFindsAPointAmongTheSamplesAtItsPlacePlusTheJitter() {
		int width = 1280, height = 720;
		Jitter jitter = new Jitter();
		for (int phase = 0; phase < 5; phase++) {
			jitter.advance(2560, width);
			Matrix4f plain = view(0.1f), drawn = new Matrix4f(plain).translateLocal(jitter.clipX(width), jitter.clipY(height), 0);
			Vector3f point = new Vector3f(1.5f, -0.75f, -9);
			float[] unshifted = screen(plain, point), sampled = screen(drawn, point);
			assertEquals(unshifted[0] * width + jitter.pixelX(), sampled[0] * width, 1e-3, "across");
			assertEquals(unshifted[1] * height + jitter.pixelY(), sampled[1] * height, 1e-3, "up");
		}
	}

	/** What was behind the camera last frame, or off the side of the screen, has no motion: it is marked as not seen. */
	@Test
	void whatWasNotOnTheScreenIsMarked() {
		Matrix4f before = view(0), now = view(1.2f);
		// straight ahead now (the view turns points by 1.2 radians, so this is that turn undone from straight ahead), and
		// 69 degrees round to the side last frame, beyond the edge of the screen
		Vector3f point = new Vector3f(5 * (float) Math.sin(1.2), 0, -5 * (float) Math.cos(1.2));
		float[] at = screen(now, point);
		assertEquals(0.5f, at[0], 1e-5, "in the middle of the screen now");
		float[] motion = motionOfPoint(before, now, new Vector3f(), 0, 0, point);
		assertEquals(0, motion[2]);
		assertEquals(0, motion[0]);
		assertEquals(0, motion[1]);
		assertFalse(Float.isNaN(motion[1]));
	}
}
