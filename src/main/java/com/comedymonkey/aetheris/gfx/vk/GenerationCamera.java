package com.comedymonkey.aetheris.gfx.vk;

import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Quaternionfc;
import org.joml.Vector3fc;

/**
 * The camera as DLSS Frame Generation is to be told it each frame (frame generation guide 6, "Required Input Engine
 * Data"; API reference, NVSDK_NGX_DLSSG_Opt_Eval_Params), made from the engine's own matrices. Plain values only, so
 * every convention below is tested without a graphics card. docs/phases/12-frame-generation.md says which passage each
 * rests on.
 * <ul>
 * <li><b>Order in memory.</b> NGX takes each matrix "as a float[4][4] in row-major order (assuming
 * post-multiplication)", and the Ray Reconstruction guide in the same SDK says of its matrices "Row Major Order and use
 * left multiplication" (its section 3.4.9): a row vector on the left, {@code clip = v M}. That matrix is the transpose of
 * the engine's (JOML's, a column vector on the right, {@code clip = M v}), and the transpose stored row by row is JOML's
 * own column-by-column order, so each matrix is handed over as {@link Matrix4fc#get(float[])} gives it.</li>
 * <li><b>Which way clip to previous clip goes.</b> From this frame's clip space to the last frame's
 * ({@link #clipToPrevious}) and back ({@link #previousToClip}), both given, as the guide names both. Built as last
 * frame's view-projection, times the camera's movement since, times the inverse of this frame's: every position the
 * engine draws is relative to its frame's camera.</li>
 * <li><b>Depth range.</b> The game's OpenGL clip space has z/w from -1 to 1 and its depth buffer holds (z/w + 1) / 2;
 * NGX's clip space, like Direct3D's and Vulkan's, has z/w from 0 to 1, equal to the depth buffer's value. Every matrix
 * into clip space is put through {@code z' = (z + w) / 2} so that the depth handed over (0 near, 1 far: not inverted)
 * agrees with the matrices, which NVIDIA's header asks of it ("the input depth texture must be consistent with the input
 * camera transformation matrices").</li>
 * <li><b>Up and down.</b> Every picture frame generation is given is turned over on the way, so that its first row is
 * the top of the screen (the presented frame by the presenter's copy, the frame before the interface by the same copy,
 * depth and motion by shaders/upscale/fg_pack.frag), as the guide's own pixel co-ordinates have it ("(0, 0) as the
 * upper-left corner of the screen, with positive X extending to the right of the screen, and positive Y extending
 * down"). With pictures the right way up, the y of normalised device co-ordinates points up the screen exactly as
 * OpenGL's does, which is Direct3D's convention (and NVIDIA's own Vulkan samples', which flip Vulkan's viewport to match
 * it); so no matrix is turned over in y. {@code -Daetheris.fgClipY=flipped} turns y over in every matrix and in the
 * jitter, for trying the other convention on the card should the generated frames go wrong when the camera tilts.</li>
 * <li><b>Motion.</b> fg_pack.frag writes motion in pixels of the render size, x right and y down, so the scale is 1
 * and 1 (the guide: "Common values are 1 (if the values are already in the correct units)"). NVIDIA's header comment
 * says instead that the scale is to bring motion "in [-1,1] range"; {@code -Daetheris.fgMotionScale=normalized} hands
 * over 1/width and 1/height, for trying that on the card.</li>
 * <li><b>Jitter.</b> None in any matrix (the header: "All matrices should NOT contain temporal AA jitter offset"); the
 * jitter is given apart, in clip space, as NVIDIA's header names it ("clip space jitter offset"), since the depth was
 * drawn with it.</li>
 * </ul>
 */
public record GenerationCamera(float[] viewToClip, float[] clipToView, float[] clipToPrevious, float[] previousToClip, float jitterX, float jitterY,
	float motionScaleX, float motionScaleY, float[] position, float[] up, float[] right, float[] forward, float near, float far, float fovRadians, float aspect) {
	/** How many numbers {@link #packed} gives: four matrices, then 20 more. */
	static final int PACKED = 84;
	private static final boolean FLIP_Y = "flipped".equalsIgnoreCase(System.getProperty("aetheris.fgClipY", ""));
	private static final boolean NORMALISED_MOTION = "normalized".equalsIgnoreCase(System.getProperty("aetheris.fgMotionScale", ""))
		|| "normalised".equalsIgnoreCase(System.getProperty("aetheris.fgMotionScale", ""));

	/**
	 * The camera for one frame, with the conventions chosen by the system properties above.
	 *
	 * @param current      this frame's view-projection without its jitter, of positions relative to this frame's camera
	 * @param previous     the last frame's, likewise, relative to its own camera
	 * @param movedX       where the camera is this frame less where it was last frame
	 * @param rotation     the camera's turn this frame (the game's Camera.rotation()): the view is its inverse
	 * @param jitterClipX  this frame's jitter as a shift in OpenGL's clip space, for each unit of w
	 * @param renderWidth  the size depth and motion are given at, in pixels
	 */
	public static GenerationCamera of(Matrix4fc current, Matrix4fc previous, float movedX, float movedY, float movedZ, Quaternionfc rotation, double cameraX,
		double cameraY, double cameraZ, Vector3fc up, Vector3fc right, Vector3fc forward, float jitterClipX, float jitterClipY, int renderWidth, int renderHeight) {
		return of(current, previous, movedX, movedY, movedZ, rotation, cameraX, cameraY, cameraZ, up, right, forward, jitterClipX, jitterClipY, renderWidth,
			renderHeight, FLIP_Y, NORMALISED_MOTION);
	}

	/** As above, with the two conventions given rather than read from the system properties: for the tests. */
	static GenerationCamera of(Matrix4fc current, Matrix4fc previous, float movedX, float movedY, float movedZ, Quaternionfc rotation, double cameraX,
		double cameraY, double cameraZ, Vector3fc up, Vector3fc right, Vector3fc forward, float jitterClipX, float jitterClipY, int renderWidth, int renderHeight,
		boolean flipY, boolean normalisedMotion) {
		Matrix4f toNgx = toNgxClip(flipY);
		Matrix4f fromNgx = new Matrix4f(toNgx).invert();
		// this frame's clip to last frame's, in OpenGL's clip space, then in NGX's
		Matrix4f backwards = new Matrix4f(previous).translate(movedX, movedY, movedZ).mul(new Matrix4f(current).invert());
		Matrix4f clipToPrevious = new Matrix4f(toNgx).mul(backwards).mul(fromNgx);
		Matrix4f previousToClip = new Matrix4f(clipToPrevious).invert();
		// the projection alone: the view-projection with the camera's turn taken back out (the view is the turn's inverse)
		Matrix4f projection = new Matrix4f(current).rotate(rotation);
		Matrix4f viewToClip = new Matrix4f(toNgx).mul(projection);
		Matrix4f clipToView = new Matrix4f(viewToClip).invert();
		// (OpenGL's perspective: m22 = -(f + n) / (f - n), m32 = -2 f n / (f - n), m11 = cot(fov / 2), m00 = m11 / aspect)
		float near = projection.m32() / (projection.m22() - 1), far = projection.m32() / (projection.m22() + 1);
		float fov = (float) (2 * Math.atan(1 / Math.abs(projection.m11())));
		float aspect = Math.abs(projection.m11() / projection.m00());
		return new GenerationCamera(viewToClip.get(new float[16]), clipToView.get(new float[16]), clipToPrevious.get(new float[16]), previousToClip.get(new float[16]),
			jitterClipX, flipY ? -jitterClipY : jitterClipY, normalisedMotion ? 1f / renderWidth : 1, normalisedMotion ? 1f / renderHeight : 1,
			new float[] {(float) cameraX, (float) cameraY, (float) cameraZ}, new float[] {up.x(), up.y(), up.z()}, new float[] {right.x(), right.y(), right.z()},
			new float[] {forward.x(), forward.y(), forward.z()}, near, far, fov, aspect);
	}

	/**
	 * From OpenGL's clip space to NGX's: z' = (z + w) / 2, and y turned over only when asked.
	 */
	static Matrix4f toNgxClip(boolean flipY) {
		// (JOML names elements column first: m32 is column 3, row 2, the w that is added into z')
		Matrix4f matrix = new Matrix4f().m22(0.5f).m32(0.5f);
		if (flipY)
			matrix.m11(-1);
		return matrix;
	}

	/** Whether the system properties ask for y turned over or motion normalised: said in the report, since either is for trying only. */
	public static String conventions() {
		return (FLIP_Y ? "clip y turned over" : "clip y up") + ", motion " + (NORMALISED_MOTION ? "normalised" : "in pixels");
	}

	/** Everything in the order native/aetheris_dlss.cpp's generationEvaluate reads it. */
	float[] packed() {
		float[] all = new float[PACKED];
		System.arraycopy(viewToClip, 0, all, 0, 16);
		System.arraycopy(clipToView, 0, all, 16, 16);
		System.arraycopy(clipToPrevious, 0, all, 32, 16);
		System.arraycopy(previousToClip, 0, all, 48, 16);
		all[64] = jitterX;
		all[65] = jitterY;
		all[66] = motionScaleX;
		all[67] = motionScaleY;
		System.arraycopy(position, 0, all, 68, 3);
		System.arraycopy(up, 0, all, 71, 3);
		System.arraycopy(right, 0, all, 74, 3);
		System.arraycopy(forward, 0, all, 77, 3);
		all[80] = near;
		all[81] = far;
		all[82] = fovRadians;
		all[83] = aspect;
		return all;
	}
}
