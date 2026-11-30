package com.comedymonkey.aetheris.gfx.vk;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.junit.jupiter.api.Test;

/**
 * The camera as frame generation is told it: each convention docs/phases/12-frame-generation.md settles, checked on
 * numbers. NGX's matrices are read here as NGX reads them, a row vector on the left of a matrix stored row by row.
 */
class GenerationCameraTest {
	private static final float FOV = (float) Math.toRadians(70), ASPECT = 16f / 9, NEAR = 0.05f, FAR = 1024;
	private static final int WIDTH = 1280, HEIGHT = 720;

	/** The game's kind of projection: OpenGL's perspective, depth -1 to 1. */
	private static Matrix4f projection() {
		return new Matrix4f().perspective(FOV, ASPECT, NEAR, FAR);
	}

	/** The engine's view-projection for a camera turned so: positions relative to the camera, the view the turn's inverse. */
	private static Matrix4f viewProjection(Quaternionf turn) {
		return projection().rotate(new Quaternionf(turn).conjugate());
	}

	/** A row vector times a matrix stored row by row, as NGX multiplies. */
	private static Vector4f ngx(float[] matrix, Vector4f v) {
		float[] in = {v.x, v.y, v.z, v.w}, out = new float[4];
		for (int column = 0; column < 4; column++)
			for (int row = 0; row < 4; row++)
				out[column] += in[row] * matrix[row * 4 + column];
		return new Vector4f(out[0], out[1], out[2], out[3]);
	}

	private static Vector4f ngxClip(Vector4f openGlClip) {
		return GenerationCamera.toNgxClip(false).transform(new Vector4f(openGlClip));
	}

	private static void assertSamePoint(Vector4f expected, Vector4f actual) {
		assertEquals(expected.x / expected.w, actual.x / actual.w, 1e-4);
		assertEquals(expected.y / expected.w, actual.y / actual.w, 1e-4);
		assertEquals(expected.z / expected.w, actual.z / actual.w, 1e-5);
	}

	private final Quaternionf now = new Quaternionf().rotateY(0.4f).rotateX(-0.15f), before = new Quaternionf().rotateY(0.35f).rotateX(-0.12f);
	private final Vector3f moved = new Vector3f(0.3f, 0.1f, -0.2f);

	private GenerationCamera camera(boolean flipY, boolean normalised) {
		return GenerationCamera.of(viewProjection(now), viewProjection(before), moved.x, moved.y, moved.z, now, 100.5, 70, -20.25, new Vector3f(0, 1, 0),
			new Vector3f(1, 0, 0), new Vector3f(0, 0, -1), 0.001f, -0.002f, WIDTH, HEIGHT, flipY, normalised);
	}

	@Test
	void clipToPreviousClipTakesAPointToWhereLastFramesCameraSawIt() {
		GenerationCamera camera = camera(false, false);
		for (Vector4f relative : new Vector4f[] {new Vector4f(1, 2, -10, 1), new Vector4f(-3, -1, -40, 1), new Vector4f(0.5f, 0.2f, -0.7f, 1)}) {
			Vector4f current = ngxClip(viewProjection(now).transform(new Vector4f(relative)));
			// last frame the same point was this far from that frame's camera: its place here plus how far the camera has come
			Vector4f previous = ngxClip(viewProjection(before).transform(new Vector4f(relative.x + moved.x, relative.y + moved.y, relative.z + moved.z, 1)));
			assertSamePoint(previous, ngx(camera.clipToPrevious(), current));
			assertSamePoint(current, ngx(camera.previousToClip(), previous));
		}
	}

	@Test
	void ngxsDepthIsTheDepthBuffersValueAndRunsFromZeroNearToOneFar() {
		Vector4f openGl = viewProjection(now).transform(new Vector4f(1, 2, -10, 1));
		float depthBuffer = (openGl.z / openGl.w + 1) / 2;
		Vector4f converted = ngxClip(openGl);
		assertEquals(depthBuffer, converted.z / converted.w, 1e-6);
		// the near plane is 0 and the far plane 1: not inverted
		Vector4f near = ngxClip(projection().transform(new Vector4f(0, 0, -NEAR, 1)));
		Vector4f far = ngxClip(projection().transform(new Vector4f(0, 0, -FAR, 1)));
		assertEquals(0, near.z / near.w, 1e-5);
		assertEquals(1, far.z / far.w, 1e-4);
	}

	@Test
	void viewToClipIsTheProjectionAloneAndClipToViewItsInverse() {
		GenerationCamera camera = camera(false, false);
		Vector4f relative = new Vector4f(2, -1, -12, 1);
		// the view is the turn's inverse, as the game makes it (GameRenderer.renderLevel)
		Vector4f inView = new Matrix4f().rotation(new Quaternionf(now).conjugate()).transform(new Vector4f(relative));
		Vector4f clip = ngxClip(viewProjection(now).transform(new Vector4f(relative)));
		assertSamePoint(clip, ngx(camera.viewToClip(), inView));
		Vector4f back = ngx(camera.clipToView(), clip);
		assertEquals(inView.x, back.x / back.w, 1e-3);
		assertEquals(inView.z, back.z / back.w, 1e-3);
	}

	@Test
	void eachMatrixIsHandedOverInJomlsOwnOrderWhichIsTheTransposeRowByRow() {
		Matrix4f any = new Matrix4f(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16);
		Vector4f v = new Vector4f(0.5f, -2, 3, 1);
		// JOML's column vector on the right, and NGX's row vector on the left of what get() gives, agree
		Vector4f joml = any.transform(new Vector4f(v));
		Vector4f read = ngx(any.get(new float[16]), v);
		assertEquals(joml.x, read.x, 1e-4);
		assertEquals(joml.y, read.y, 1e-4);
		assertEquals(joml.z, read.z, 1e-4);
		assertEquals(joml.w, read.w, 1e-4);
	}

	@Test
	void motionInRenderPixelsDownwardsIsWhatTheMatricesGiveOnAPictureTheRightWayUp() {
		GenerationCamera camera = camera(false, false);
		Vector4f relative = new Vector4f(3, 1.5f, -20, 1);
		Vector4f current = ngxClip(viewProjection(now).transform(new Vector4f(relative)));
		Vector4f previous = ngx(camera.clipToPrevious(), current);
		// NGX's pixels: x right from the left edge, y down from the top edge, with y of the clip space up the screen
		float cx = (current.x / current.w + 1) / 2 * WIDTH, cy = (1 - current.y / current.w) / 2 * HEIGHT;
		float px = (previous.x / previous.w + 1) / 2 * WIDTH, py = (1 - previous.y / previous.w) / 2 * HEIGHT;
		// what shaders/upscale/fg_pack.frag writes: upscale/motion.frag's share of the screen (last frame's place less this
		// frame's, y up) times the render size, its y turned to point down
		float shareX = (previous.x / previous.w - current.x / current.w) / 2, shareY = (previous.y / previous.w - current.y / current.w) / 2;
		assertEquals(px - cx, shareX * WIDTH * camera.motionScaleX(), 1e-3);
		assertEquals(py - cy, -shareY * HEIGHT * camera.motionScaleY(), 1e-3);
	}

	@Test
	void theProjectionsNearFarFieldOfViewAndAspectAreFoundAgain() {
		Quaternionf straight = new Quaternionf();
		GenerationCamera camera = GenerationCamera.of(viewProjection(straight), viewProjection(straight), 0, 0, 0, straight, 0, 0, 0, new Vector3f(0, 1, 0),
			new Vector3f(1, 0, 0), new Vector3f(0, 0, -1), 0, 0, WIDTH, HEIGHT, false, false);
		assertEquals(NEAR, camera.near(), 1e-5);
		assertEquals(FAR, camera.far(), FAR * 0.002, "(within the precision of a float m22 at this ratio of far to near)");
		assertEquals(FOV, camera.fovRadians(), 1e-5);
		assertEquals(ASPECT, camera.aspect(), 1e-5);
		// standing still, clip to previous clip is no change at all
		float[] identity = new Matrix4f().get(new float[16]);
		assertArrayEquals(identity, camera.clipToPrevious(), 1e-4f);
	}

	@Test
	void theTwoConventionsForTryingAreTurnedOverYAndNormalisedMotion() {
		GenerationCamera usual = camera(false, false), flipped = camera(true, true);
		assertEquals(1, usual.motionScaleX());
		assertEquals(1, usual.motionScaleY());
		assertEquals(-0.002f, usual.jitterY());
		assertEquals(0.002f, flipped.jitterY());
		assertEquals(usual.jitterX(), flipped.jitterX());
		assertEquals(1f / WIDTH, flipped.motionScaleX());
		assertEquals(1f / HEIGHT, flipped.motionScaleY());
		// y turned over in clip space on both sides: a point's previous y is turned over too
		Vector4f relative = new Vector4f(1, 2, -10, 1);
		Vector4f current = GenerationCamera.toNgxClip(true).transform(viewProjection(now).transform(new Vector4f(relative)));
		Vector4f previous = GenerationCamera.toNgxClip(true).transform(viewProjection(before).transform(new Vector4f(relative.x + moved.x, relative.y + moved.y,
			relative.z + moved.z, 1)));
		assertSamePoint(previous, ngx(flipped.clipToPrevious(), current));
	}

	@Test
	void everythingIsPackedInTheOrderTheBridgeReadsIt() {
		GenerationCamera camera = camera(false, false);
		float[] packed = camera.packed();
		assertEquals(GenerationCamera.PACKED, packed.length);
		assertEquals(camera.viewToClip()[5], packed[5]);
		assertEquals(camera.clipToView()[0], packed[16]);
		assertEquals(camera.clipToPrevious()[15], packed[47]);
		assertEquals(camera.previousToClip()[3], packed[51]);
		assertEquals(camera.jitterX(), packed[64]);
		assertEquals(camera.motionScaleY(), packed[67]);
		assertEquals(100.5f, packed[68]);
		assertEquals(1, packed[72]);
		assertEquals(1, packed[74]);
		assertEquals(-1, packed[79]);
		assertEquals(camera.near(), packed[80]);
		assertEquals(camera.aspect(), packed[83]);
	}
}
