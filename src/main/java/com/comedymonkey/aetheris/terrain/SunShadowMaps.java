package com.comedymonkey.aetheris.terrain;

import java.nio.ByteBuffer;
import java.util.List;
import java.util.function.IntPredicate;

import org.joml.Matrix4f;
import org.joml.Matrix4fc;

import com.comedymonkey.aetheris.gfx.api.FramebufferDesc;
import com.comedymonkey.aetheris.gfx.api.GfxDevice;
import com.comedymonkey.aetheris.gfx.api.GpuFramebuffer;
import com.comedymonkey.aetheris.gfx.api.GpuTexture;
import com.comedymonkey.aetheris.gfx.api.TextureDesc;
import com.comedymonkey.aetheris.gfx.api.TextureFormat;
import com.comedymonkey.aetheris.memory.MemoryCategory;

/**
 * The sun's shadow maps: the terrain's depth as the sun sees it, over a square of ground around the camera, twice, a small
 * sharp map near the camera and a wide one beyond it. Where each map looks this frame and whether its picture still
 * stands are worked out here ({@link #update}), and the pictures drawn again only where they do not ({@link #draw}); the
 * renderer draws into them, by the culling pass it runs for each.
 * <p>
 * A map is drawn again only when what it shows has changed. Its square does not follow the camera continuously: it
 * moves in steps of many texels, and in between the same picture is read with a matrix that allows for how far the
 * camera has moved since.
 */
final class SunShadowMaps {
	/** The near shadow map's reach in blocks (less when the shadow distance is short). */
	private static final float SHADOW_NEAR = 24;
	/** A shadow map's square moves in steps of this many texels, and along the light in steps of this many blocks. */
	private static final int SHADOW_STEP_TEXELS = 32;
	private static final double SHADOW_STEP_AWAY = 8;
	/** How far either side of the camera, along the sun's direction, the shadow map reaches for things that cast shadows. */
	static final float SHADOW_DEPTH = 256;
	/**
	 * How much nearer than where far terrain begins a drawn map is taken to be read (drawnMapRead): a pixel is looked up a
	 * little off its surface, by up to three quarters of a block towards the sun for a plant (terrain/resolve.frag).
	 */
	static final float DRAWN_MAP_MARGIN = 2;
	/** The size of the cells, in blocks, whose corners the shadow map's grid is laid out from. */
	private static final double SHADOW_ANCHOR = 64;
	/** How far the shadow map's grid is turned from the world's axes: 37 degrees, no simple fraction of a right angle. */
	private static final float SHADOW_TURN_COS = (float) Math.cos(Math.toRadians(37)), SHADOW_TURN_SIN = (float) Math.sin(Math.toRadians(37));
	private static final String[] SHADOW_MAP_NAMES = {"shadow map 0", "shadow map 1"};

	/** One shadow map: its picture, where it looks this frame, and what its picture was drawn for. */
	private static final class ShadowMap {
		GpuTexture depth;
		GpuFramebuffer target;
		/** From camera-relative world position to this map, for this frame. */
		final Matrix4f matrix = new Matrix4f();
		float radius;
		/** What the map's picture was drawn for; it is drawn again when any of this differs. */
		long drawnAcross = Long.MIN_VALUE, drawnUp, drawnAway;
		double drawnAnchorX, drawnAnchorY, drawnAnchorZ;
		float drawnLightX, drawnLightY, drawnLightZ, drawnRadius;
		/**
		 * The matrix the picture was drawn with and where the camera then was: together, where in the world the picture
		 * is, for telling whether a section that has changed is in it.
		 */
		final Matrix4f drawnMatrix = new Matrix4f();
		double drawnCameraX, drawnCameraY, drawnCameraZ;
		/** Solid terrain within the picture has changed since it was drawn. */
		boolean terrainChanged;
		/** The same, for this frame. */
		long across, up, away;
		double anchorX, anchorY, anchorZ;
		boolean stale;

		void close() {
			if (depth == null)
				return;
			target.close();
			depth.close();
			depth = null;
			drawnAcross = Long.MIN_VALUE;
		}
	}

	/** Draws the terrain into one map's picture, as the culling shader chooses it by the map's own bounds. */
	@FunctionalInterface
	interface MapDrawer {
		void draw(int map, GpuFramebuffer target, Matrix4fc matrix);
	}

	private final GfxDevice device;
	private final ShadowMap[] shadowMaps = {new ShadowMap(), new ShadowMap()};
	/** Whether this frame has shadow maps at all. */
	private boolean active;
	/** How many times a map was drawn in the last finished frame, and so far in this one. */
	private int redraws, redrawsThisFrame;

	SunShadowMaps(GfxDevice device) {
		this.device = device;
	}

	/** Whether this frame has shadow maps at all, to be read and drawn. */
	boolean active() {
		return active;
	}

	/** Nothing will be drawn into a shadow map this frame, so none may be read. */
	void deactivate() {
		active = false;
	}

	/** From camera-relative world position to map {@code i}, for this frame. */
	Matrix4fc matrix(int i) {
		return shadowMaps[i].matrix;
	}

	/** Map {@code i}'s picture (null until it is first drawn). */
	GpuTexture depth(int i) {
		return shadowMaps[i].depth;
	}

	/**
	 * Solid geometry within a box of the world has come, gone, changed or moved: the pictures the box can be seen in are
	 * out of date, and only those.
	 *
	 * @param half half the box's greatest width
	 */
	void solidChanged(double middleX, double middleY, double middleZ, float half) {
		// (a map with no picture yet is drawn whatever happens)
		for (ShadowMap map : shadowMaps)
			if (!map.terrainChanged && map.depth != null && inPicture(map, middleX, middleY, middleZ, half))
				map.terrainChanged = true;
	}

	/**
	 * Whether a box in the world (its middle, and half its width) reaches into a sun map's picture as it was last drawn:
	 * the test the culling shader makes of a section against the map's bounds, made here against the bounds the picture
	 * was drawn with.
	 */
	private static boolean inPicture(ShadowMap map, double x, double y, double z, float half) {
		float px = (float) (x - map.drawnCameraX), py = (float) (y - map.drawnCameraY), pz = (float) (z - map.drawnCameraZ);
		Matrix4f m = map.drawnMatrix;
		// The map's view is flat (no perspective), so each of the picture's three directions is a plain sum: the box's
		// middle along it, and the farthest the box reaches from its middle along it. The picture is from -1 to 1 each way.
		return Math.abs(m.m00() * px + m.m10() * py + m.m20() * pz + m.m30()) <= 1 + (Math.abs(m.m00()) + Math.abs(m.m10()) + Math.abs(m.m20())) * half
			&& Math.abs(m.m01() * px + m.m11() * py + m.m21() * pz + m.m31()) <= 1 + (Math.abs(m.m01()) + Math.abs(m.m11()) + Math.abs(m.m21())) * half
			&& Math.abs(m.m02() * px + m.m12() * py + m.m22() * pz + m.m32()) <= 1 + (Math.abs(m.m02()) + Math.abs(m.m12()) + Math.abs(m.m22())) * half;
	}

	/** A frame has finished: its count of maps drawn is the one told ({@link #redraws}), and the next frame's starts again. */
	void frameEnded() {
		redraws = redrawsThisFrame;
		redrawsThisFrame = 0;
	}

	/** How many times a shadow map was drawn in the last finished frame: 0 when neither had changed, 2 at most. */
	int redraws() {
		return redraws;
	}

	/**
	 * Works out how the sun sees the world this frame: looking along its light at a square of ground around the camera,
	 * once for each shadow map, and whether each map's picture is still good.
	 */
	void update(TerrainRenderer.View view, RendererSettings settings) {
		float lx = view.lightX(), ly = view.lightY(), lz = view.lightZ();
		// across the map: square to the light and to the world's north-south line, which the sun never lies along
		float length = (float) Math.sqrt(lx * lx + ly * ly);
		active = settings.shadows() && settings.engineLighting() && length > 1.0e-4f && view.lightRed() + view.lightGreen() + view.lightBlue() > 0;
		if (!active)
			return;
		float ax = -ly / length, ay = lx / length, az = 0;
		// up the map: square to both
		float bx = ly * az - lz * ay, by = lz * ax - lx * az, bz = lx * ay - ly * ax;
		// Then both are turned about the light's direction. Left as they were, the map's rows and columns run along the
		// world's own axes as the sun sees them, so the shadow of a block's edge lies exactly along a row of texels, and as
		// the sun moves the whole edge jumps from one row to the next at once. Turned, the edge crosses the rows at a
		// slant, the steps are spread along it, and the filter that softens the edge hides them.
		float rx = ax * SHADOW_TURN_COS + bx * SHADOW_TURN_SIN, ry = ay * SHADOW_TURN_COS + by * SHADOW_TURN_SIN, rz = az * SHADOW_TURN_COS + bz * SHADOW_TURN_SIN;
		float ux = bx * SHADOW_TURN_COS - ax * SHADOW_TURN_SIN, uy = by * SHADOW_TURN_COS - ay * SHADOW_TURN_SIN, uz = bz * SHADOW_TURN_COS - az * SHADOW_TURN_SIN;
		// The map's grid of texels is laid out from a fixed point near the camera, not from the world's origin. As the sun
		// moves the grid turns about that point, and anything far from it sees the grid slide past: laid out from the
		// origin, a thousand blocks away, it slid a hundred texels a second and every shadow's edge shook. The point
		// changes only when the camera crosses into another 64-block cell, where the grid shifts once.
		double anchorX = Math.floor(view.cameraX() / SHADOW_ANCHOR) * SHADOW_ANCHOR, anchorY = Math.floor(view.cameraY() / SHADOW_ANCHOR) * SHADOW_ANCHOR,
			anchorZ = Math.floor(view.cameraZ() / SHADOW_ANCHOR) * SHADOW_ANCHOR;
		double fromX = view.cameraX() - anchorX, fromY = view.cameraY() - anchorY, fromZ = view.cameraZ() - anchorZ;
		// where the camera is from that point, measured along the map's three directions (the third is away from the sun)
		double across = fromX * rx + fromY * ry + fromZ * rz;
		double up = fromX * ux + fromY * uy + fromZ * uz;
		double away = -(fromX * lx + fromY * ly + fromZ * lz);

		shadowMaps[0].radius = Math.min(SHADOW_NEAR, settings.shadowDistance() / 2);
		shadowMaps[1].radius = settings.shadowDistance();
		for (ShadowMap map : shadowMaps) {
			// The square's middle sits on the grid, a whole number of steps from the fixed point; the camera is somewhere
			// within a step of it. The matrix carries that remainder, so it changes every frame while the picture does not.
			double step = 2.0 * map.radius / settings.shadowSize() * SHADOW_STEP_TEXELS;
			map.across = (long) Math.floor(across / step);
			map.up = (long) Math.floor(up / step);
			map.away = (long) Math.floor(away / SHADOW_STEP_AWAY);
			float shiftX = (float) (across - map.across * step), shiftY = (float) (up - map.up * step), shiftZ = (float) (away - map.away * SHADOW_STEP_AWAY);
			float r = map.radius;
			// depth grows away from the sun
			map.matrix.set(rx / r, ux / r, -lx / SHADOW_DEPTH, 0, ry / r, uy / r, -ly / SHADOW_DEPTH, 0, rz / r, uz / r, -lz / SHADOW_DEPTH, 0,
				shiftX / r, shiftY / r, shiftZ / SHADOW_DEPTH, 1);
			map.stale = map.depth == null || map.across != map.drawnAcross || map.up != map.drawnUp || map.away != map.drawnAway
				|| anchorX != map.drawnAnchorX || anchorY != map.drawnAnchorY || anchorZ != map.drawnAnchorZ || lx != map.drawnLightX
				|| ly != map.drawnLightY || lz != map.drawnLightZ || map.radius != map.drawnRadius || map.terrainChanged;
			// (the point the picture is laid out from is written down as the picture's when it is drawn, not before: a map
			// left undrawn this frame keeps the point its old picture was drawn from, so it is still known to be out of date)
			map.anchorX = anchorX;
			map.anchorY = anchorY;
			map.anchorZ = anchorZ;
		}
	}

	/**
	 * Draws the terrain's depth as the sun sees it, into each shadow map whose picture is out of date and is wanted. A map
	 * not wanted keeps its old picture and stays out of date, and is drawn the first frame it is wanted again.
	 *
	 * @param wanted whether map {@code i} is to be drawn, asked only of a map that is out of date
	 */
	void draw(TerrainRenderer.View view, RendererSettings settings, IntPredicate wanted, MapDrawer drawer) {
		for (int i = 0; i < shadowMaps.length; i++) {
			ShadowMap map = shadowMaps[i];
			if (map.depth == null) {
				map.depth = device.createTexture(TextureDesc.of("shadow map " + i, settings.shadowSize(), settings.shadowSize(), TextureFormat.DEPTH32F, MemoryCategory.FRAME));
				map.target = device.createFramebuffer(new FramebufferDesc("shadow map " + i, List.of(), map.depth));
				if (!map.target.isComplete())
					throw new IllegalStateException("a shadow map could not be built: " + map.target.status());
			}
			if (!map.stale || !wanted.test(i))
				continue;
			device.pushDebugGroup(SHADOW_MAP_NAMES[i]);
			drawer.draw(i, map.target, map.matrix);
			device.popDebugGroup();
			map.drawnAcross = map.across;
			map.drawnUp = map.up;
			map.drawnAway = map.away;
			map.drawnAnchorX = map.anchorX;
			map.drawnAnchorY = map.anchorY;
			map.drawnAnchorZ = map.anchorZ;
			map.drawnLightX = view.lightX();
			map.drawnLightY = view.lightY();
			map.drawnLightZ = view.lightZ();
			map.drawnRadius = map.radius;
			map.drawnMatrix.set(map.matrix);
			map.drawnCameraX = view.cameraX();
			map.drawnCameraY = view.cameraY();
			map.drawnCameraZ = view.cameraZ();
			map.terrainChanged = false;
			redrawsThisFrame++;
		}
	}

	/** Puts the maps' matrices and their numbers (uShadowViewProjection, uShadow) in the frame's block. */
	void putUniforms(ByteBuffer u, RendererSettings settings) {
		shadowMaps[0].matrix.get(FrameUniforms.SHADOW_VIEW_PROJECTION, u);
		shadowMaps[1].matrix.get(FrameUniforms.SHADOW_VIEW_PROJECTION + 64, u);
		u.putFloat(FrameUniforms.SHADOW, settings.shadowSize()).putFloat(FrameUniforms.SHADOW + 4, shadowMaps[1].radius).putFloat(FrameUniforms.SHADOW + 8, active ? 1 : 0)
			.putFloat(FrameUniforms.SHADOW + 12, shadowMaps[0].radius);
	}

	/**
	 * Whether anything will read a drawn shadow map this frame, once the frame's rays have been asked for (RT1). Without
	 * a traced answer this frame (no tracer, one that failed or found nothing, or a debug layer shown) everything reads the
	 * drawn maps, as it always did. With one, the light in the air, the hand, entities and the water and glass read the
	 * sun's maps traced by rays (TerrainRenderer.sunMap), and the game's terrain reads its rays; what still reads the drawn
	 * maps is the lighting pass at a pixel beyond where far terrain begins (terrain/resolve.frag takes the traced answer only
	 * nearer than uFar.x while far terrain is drawn), and only where such a pixel can be inside the map's box. With far
	 * terrain in the rays' world (farTraced) the lighting pass takes the traced answer everywhere, and nothing reads them.
	 *
	 * @param answered  whether this frame has traced answers (and the sun's maps traced by rays)
	 * @param farDrawn  whether far terrain is drawn
	 * @param farTraced whether far terrain was in this frame's rays
	 * @param reaches   whether the map holds a point beyond where far terrain begins
	 */
	static boolean drawnMapRead(boolean answered, boolean farDrawn, boolean farTraced, java.util.function.BooleanSupplier reaches) {
		if (!answered)
			return true;
		return farDrawn && !farTraced && reaches.getAsBoolean();
	}

	/**
	 * Whether any point a shadow map holds can be {@code distance} blocks or more from the camera across the ground (in x
	 * and z): whether the farthest corner of the box it covers (its clip space, -1 to 1 each way, read with {@code toMap},
	 * which takes a place relative to the camera into it) is that far. The box is the whole of what the map is ever read
	 * over (lib/lighting.glsl castShadow reads nothing outside it), and across the ground nothing in a box is farther than
	 * its farthest corner.
	 */
	static boolean reachesBeyond(Matrix4fc toMap, float distance) {
		Matrix4f back = toMap.invert(new Matrix4f());
		org.joml.Vector4f corner = new org.joml.Vector4f();
		double farthest = 0;
		for (int i = 0; i < 8; i++) {
			back.transform(corner.set((i & 1) == 0 ? -1 : 1, (i & 2) == 0 ? -1 : 1, (i & 4) == 0 ? -1 : 1, 1));
			farthest = Math.max(farthest, Math.hypot(corner.x / corner.w, corner.z / corner.w));
		}
		return farthest >= distance;
	}

	/** Lets go of both maps' pictures (when the maps' size changes, and with the renderer); they are made again when next drawn. */
	void close() {
		for (ShadowMap map : shadowMaps)
			map.close();
	}
}
