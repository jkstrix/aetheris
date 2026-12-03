package com.comedymonkey.aetheris.terrain;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;

import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.testing.GlslCompiling;

/**
 * Review SH3: places rebuilt from the distance ahead (lib/terrain_frame.glsl, placeAtDistance; TerrainRenderer.LINEAR_DISTANCE)
 * against places rebuilt from the depth as the lighting pass did, in 32-bit floats as the card has them, for a projection
 * like the game's with view bobbing's shift and tilt and a jitter: the depth's are a block and more out at 1000 to 4000
 * blocks, the distance's a hundredth of a block at most.
 */
class LinearDistanceTest {
	/** The game's projection (70 degrees, 16 by 9, near 0.05), a jitter in front, view bobbing's shift and tilt, and a view turned about. */
	private static Matrix4f viewProjection() {
		Matrix4f projection = new Matrix4f().perspective((float) Math.toRadians(70), 16f / 9f, 0.05f, 4096f);
		projection.translateLocal(0.3f / 3840, -0.2f / 2160, 0);
		Matrix4f bob = new Matrix4f().translate(0.03f, -0.05f, 0).rotateZ((float) Math.toRadians(1.2)).rotateX((float) Math.toRadians(0.8));
		Matrix4f view = new Matrix4f().rotateX((float) Math.toRadians(8)).rotateY((float) Math.toRadians(37));
		return projection.mul(bob).mul(view);
	}

	/** As terrain/resolve.frag did: the view undone at the depth, and divided. */
	private static Vector3f fromDepth(Matrix4f inverse, float screenX, float screenY, float depth) {
		Vector4f clip = inverse.transform(new Vector4f(screenX * 2 - 1, screenY * 2 - 1, depth * 2 - 1, 1));
		return new Vector3f(clip.x / clip.w, clip.y / clip.w, clip.z / clip.w);
	}

	/** As lib/terrain_frame.glsl's placeAtDistance does it. */
	private static Vector3f atDistance(Matrix4f inverse, float screenX, float screenY, float distance) {
		Vector4f nearer = inverse.transform(new Vector4f(screenX * 2 - 1, screenY * 2 - 1, -1, 1));
		Vector4f farther = inverse.transform(new Vector4f(screenX * 2 - 1, screenY * 2 - 1, 0, 1));
		Vector3f from = new Vector3f(nearer.x / nearer.w, nearer.y / nearer.w, nearer.z / nearer.w);
		Vector3f to = new Vector3f(farther.x / farther.w, farther.y / farther.w, farther.z / farther.w);
		float fromAhead = 1 / nearer.w, toAhead = 1 / farther.w;
		float along = (distance - fromAhead) / (toAhead - fromAhead);
		return new Vector3f(to).sub(from).mul(along).add(from);
	}

	@Test
	void theDistanceAheadGivesThePlaceFarOffWhereTheDepthIsABlockOut() {
		Matrix4f viewProjection = viewProjection(), inverse = new Matrix4f(viewProjection).invert();
		Random random = new Random(3);
		float worstByDepth = 0, worstByDistance = 0;
		for (int i = 0; i < 2000; i++) {
			// a point in view, 1000 to 4000 blocks off
			float screenX = 0.05f + 0.9f * random.nextFloat(), screenY = 0.05f + 0.9f * random.nextFloat();
			Vector3f way = atDistance(inverse, screenX, screenY, 1).sub(atDistance(inverse, screenX, screenY, 0)).normalize();
			Vector3f eye = atDistance(inverse, screenX, screenY, 0);
			Vector3f point = new Vector3f(way).mul(1000 + 3000 * random.nextFloat()).add(eye);
			// what the G-buffer holds for it: the depth (gl_FragCoord.z) and the distance ahead (1/gl_FragCoord.w), as floats
			Vector4f clip = viewProjection.transform(new Vector4f(point, 1));
			float x = (clip.x / clip.w) * 0.5f + 0.5f, y = (clip.y / clip.w) * 0.5f + 0.5f, depth = (clip.z / clip.w) * 0.5f + 0.5f;
			if (depth >= 1)
				continue;
			worstByDepth = Math.max(worstByDepth, fromDepth(inverse, x, y, depth).distance(point));
			worstByDistance = Math.max(worstByDistance, atDistance(inverse, x, y, clip.w).distance(point));
		}
		assertTrue(worstByDepth > 1, "from the depth, a block or more out: " + worstByDepth);
		assertTrue(worstByDistance < 0.01f, "from the distance ahead, within a hundredth of a block: " + worstByDistance);
	}

	@Test
	void theLightingPassBuiltToReadTheDistanceCompiles() {
		GlslCompiling.ready();
		java.util.Map<String, String> defines = new java.util.HashMap<>(TerrainRenderer.resolveDefines());
		defines.put("LINEAR_DISTANCE", "");
		GlslCompiling.compiles("terrain/resolve.frag", defines);
		defines.put("OUTLINE_AMBIENT", "");
		GlslCompiling.compiles("terrain/resolve.frag", defines);
	}
}
