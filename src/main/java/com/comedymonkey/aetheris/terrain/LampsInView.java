package com.comedymonkey.aetheris.terrain;

import org.joml.Matrix4fc;
import org.joml.Vector3f;
import org.joml.Vector4f;

/**
 * Which light sources can light anything to be seen, by the view (open item RT28, docs/phases/15-culling-the-lights.md),
 * for choosing the 63 lights the frame is given when there are more than that within range. Nearest first, as the lights
 * have always been chosen, a base with hundreds of lamps gave its places to the 63 nearest, lamps behind the camera among
 * them, and lamps on the screen went without. While there is a ray tracer, the lights whose reach can meet the view are
 * chosen first, nearest first, and the rest after them.
 * <p>
 * Nothing reads a light whose sphere of reach lies wholly outside the view volume: the lighting pass, the lamps' steadying
 * and the tracer read lamps only at pixels on the screen, within their reach; the light in the air only along lines of
 * sight, which lie within the view; mirrored rays light what they meet by its light levels, not by the lamps. So a light
 * left out for lying outside it changes no pixel.
 * <p>
 * And it is chosen before it can be seen. The view the lights are chosen by is wider than the screen by
 * {@link #MARGIN} each way, and their spheres taken {@link #SLACK} blocks wider for the camera's going up to two blocks
 * before they are chosen again (TerrainRenderer.gatherLights); and they are chosen again as soon as the view has turned,
 * or widened, by half the margin ({@link #stillCovers}): at 200 degrees a second and 60 frames a second a frame turns 3.3
 * degrees, so a light whose sphere comes onto the screen has been chosen several frames before. A sphere across the
 * screen's edge is in the view.
 */
public final class LampsInView {
	/** How much wider than the screen the view the lights are chosen by is, each way, in radians. */
	public static final double MARGIN = Math.toRadians(20);
	/** How much wider a light's sphere is taken, in blocks: the camera goes up to two blocks before the lights are chosen again. */
	public static final double SLACK = 2.5;

	private final Vector4f[] planes = {new Vector4f(), new Vector4f(), new Vector4f(), new Vector4f()};
	private final Vector3f corner = new Vector3f();
	private boolean placed;

	/** The view the lights are chosen by: the screen's four sides, from the matrix the frame is drawn with (camera-relative). */
	public void gather(Matrix4fc viewProjection) {
		for (int i = 0; i < 4; i++)
			viewProjection.frustumPlane(Matrix4fc.PLANE_NX + i, planes[i]);
		placed = true;
	}

	/**
	 * Whether a light's sphere of reach can meet the view the lights were last chosen by (widened by MARGIN, the sphere by
	 * SLACK).
	 *
	 * @param x where the light is, relative to the camera as it was when they were chosen
	 */
	public boolean holds(double x, double y, double z, double reach) {
		if (!placed)
			return true;
		double away = Math.sqrt(x * x + y * y + z * z), wide = reach + SLACK;
		if (wide >= away)
			return true;
		// (The screen's sides are planes through the eye: a sphere seen a little more than its angle wide, by the margin,
		// meets the view widened by the margin.)
		double angle = Math.asin(wide / away) + MARGIN;
		if (angle >= Math.PI / 2)
			return true;
		double within = away * Math.sin(angle);
		for (Vector4f plane : planes)
			if (plane.x * x + plane.y * y + plane.z * z + plane.w < -within)
				return false;
		return true;
	}

	/**
	 * Whether the view now is still within the one the lights were chosen by, by half the margin: each corner of the screen
	 * within it so. Where not, the lights are to be chosen again.
	 */
	public boolean stillCovers(Matrix4fc viewProjection) {
		if (!placed)
			return false;
		double inside = -Math.sin(MARGIN / 2);
		for (int k = Matrix4fc.CORNER_PXNYPZ; k <= Matrix4fc.CORNER_PXPYPZ; k++) {
			viewProjection.frustumCorner(k, corner);
			float length = corner.length();
			if (!(length > 0))
				return false;
			for (Vector4f plane : planes)
				if ((plane.x * corner.x + plane.y * corner.y + plane.z * corner.z) / length < inside)
					return false;
		}
		return true;
	}

	/** Forgets the view: every light holds until it is gathered again. */
	public void forget() {
		placed = false;
	}
}
