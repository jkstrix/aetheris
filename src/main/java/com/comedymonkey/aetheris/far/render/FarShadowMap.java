package com.comedymonkey.aetheris.far.render;

import java.util.List;
import java.util.Map;

import org.joml.Matrix4f;
import org.joml.Matrix4fc;

import com.comedymonkey.aetheris.gfx.api.DrawState;
import com.comedymonkey.aetheris.gfx.api.FramebufferDesc;
import com.comedymonkey.aetheris.gfx.api.GfxDevice;
import com.comedymonkey.aetheris.gfx.api.GpuBuffer;
import com.comedymonkey.aetheris.gfx.api.GpuFramebuffer;
import com.comedymonkey.aetheris.gfx.api.GpuProgram;
import com.comedymonkey.aetheris.gfx.api.GpuTexture;
import com.comedymonkey.aetheris.gfx.api.ProgramDesc;
import com.comedymonkey.aetheris.gfx.api.ShaderStage;
import com.comedymonkey.aetheris.gfx.api.TextureDesc;
import com.comedymonkey.aetheris.gfx.api.TextureFormat;
import com.comedymonkey.aetheris.memory.MemoryCategory;
import com.comedymonkey.aetheris.shader.GlslPreprocessor;

/**
 * The far shadow map: the sun's shadows on far terrain, and on the game's terrain beyond its own shadow maps, drawn a
 * part at a time into one of two pictures while the other is read ({@link #update}). The patches drawn into it, their
 * commands and the drawing of them are far terrain's (FarTerrainRenderer), which this reads as it stands.
 */
final class FarShadowMap {
	/** The far shadow map's width and height in texels. */
	static final int SHADOW_SIZE = 4096;
	/** The most triangles drawn into the far shadow map in one frame. */
	private static final int SHADOW_TRIANGLES = 700_000;
	/** The sun must have moved this far (as the difference of unit vectors) before the far shadow map is drawn again. */
	private static final float SHADOW_SUN_MOVED = 0.0025f;
	/**
	 * How long the far shadow map may go unwanted before its two pictures (128 MB at 4096 by 4096 in 32-bit depth) are
	 * let go of: while far terrain is answered by rays nothing reads the map. When it is wanted again the pictures are
	 * made again; they would have to be drawn again from nothing then in any case. A few seconds, so that a frame or two
	 * without traced answers does not make and free them over and over. -Daetheris.farShadowRelease=false keeps them
	 * from the first frame they are made until far terrain is closed, as before.
	 */
	static final long RELEASE_AFTER_NANOS = 5_000_000_000L;
	private static final boolean RELEASE = Boolean.parseBoolean(System.getProperty("aetheris.farShadowRelease", "true"));
	/**
	 * -Daetheris.farShadowOffset=true draws the far shadow map with no fragment shader at all, its bias given by the
	 * rasteriser's own depth offset (review FAR17, the second part), so that the card can test depth before anything and
	 * runs nothing for a fragment. Off by default, because it is not the same bias to the bit: far/shadow.frag adds 1.5
	 * times the sum of the depth's two slopes and a fixed 6e-5, where the offset adds a factor times the larger slope and
	 * a number of the depth's smallest steps, which in a 32-bit float depth halve with each halving of the depth. The
	 * numbers below give at least the shader's bias wherever the map's depth is a quarter or more (the sun's side of the
	 * map's nearest quarter gets less), and at most twice it, so a still of far shadows should be compared before this
	 * becomes the default. It matters only while the far map is drawn, that is with far terrain's rays off.
	 */
	static final boolean OFFSET = Boolean.parseBoolean(System.getProperty("aetheris.farShadowOffset", "false"));
	/** The offset's factor: the larger slope times this is at least 1.5 times the sum of both slopes, and at most twice it. */
	static final float OFFSET_SLOPE = 3.0f;
	/** The offset's units: 2014 steps of 2^-25 (a 32-bit float depth's step between a quarter and a half) are just over 6e-5. */
	static final float OFFSET_UNITS = 2014.0f;

	private final FarTerrainRenderer far;
	private final GfxDevice device;
	private final GpuTexture[] shadowDepth = new GpuTexture[2];
	private final GpuFramebuffer[] shadowTarget = new GpuFramebuffer[2];
	/** Which of the two pictures is read; the other is the one being drawn. */
	private int shadowShown;
	private boolean shadowValid, shadowBuilding;
	private final ShadowView shown = new ShadowView(), building = new ShadowView();
	private int shadowNext;
	private long shadowBuilt, shadowBuilds;
	/** When the map was last wanted (System.nanoTime), for letting its pictures go once it has not been for a while. */
	private long lastWanted;
	private final Matrix4f shadowMatrix = new Matrix4f(), buildMatrix = new Matrix4f();
	/** The patches the picture being drawn is made of, and their commands. */
	private final FarTerrainRenderer.DrawList shadowList;
	private final GpuProgram shadowProgram;

	/** How the sun saw the world for one picture of the far shadow map. */
	private static final class ShadowView {
		double centreX, centreY, centreZ;
		float lightX, lightY, lightZ, radius, depth;
		int meshVersion;

		void set(ShadowView other) {
			centreX = other.centreX;
			centreY = other.centreY;
			centreZ = other.centreZ;
			lightX = other.lightX;
			lightY = other.lightY;
			lightZ = other.lightZ;
			radius = other.radius;
			depth = other.depth;
			meshVersion = other.meshVersion;
		}
	}

	FarShadowMap(FarTerrainRenderer far, GfxDevice device, GlslPreprocessor.SourceLoader shaders) {
		this.far = far;
		this.device = device;
		this.shadowList = far.new DrawList("shadow");
		String vertex = GlslPreprocessor.process("far/shadow.vert", shaders, Map.of()).source();
		this.shadowProgram = device.createProgram(OFFSET ? new ProgramDesc("far/shadow", Map.of(ShaderStage.VERTEX, vertex))
			: ProgramDesc.graphics("far/shadow", vertex, GlslPreprocessor.process("far/shadow.frag", shaders, Map.of()).source()));
	}

	/** The far shadow map's draws: depth only, offset by the rasteriser with -Daetheris.farShadowOffset=true. */
	static DrawState drawState() {
		return OFFSET ? new DrawState(true, false, OFFSET_SLOPE, OFFSET_UNITS) : DrawState.OPAQUE;
	}

	/** Every patch has been let go of: there is no picture to read, and none being drawn. */
	void drop() {
		shadowValid = shadowBuilding = false;
	}

	/** How many pictures have been finished since far terrain started. */
	long builds() {
		return shadowBuilds;
	}

	/**
	 * The sun's shadows on far terrain, and on the game's terrain beyond its own shadow maps: one more shadow map, of
	 * everything far terrain holds, out to its whole reach.
	 * <p>
	 * It is not drawn every frame, nor all in one frame. There are two pictures. One is read by the lighting; the other
	 * is drawn a few hundred thousand triangles a frame, and when it is finished the two change places. A new one is
	 * begun when the sun has moved a little, when the camera has gone a good way from the middle of the picture in use, or
	 * when the far mesh has changed. So the cost in any one frame is small and bounded, however much far terrain there
	 * is, and between changes of picture nothing about a shadow moves at all: the picture in use is read with the
	 * matrix it was drawn with, wherever the camera has gone since.
	 * <p>
	 * A map over the whole reach at this size has texels about three quarters of a block across: enough for a tree's
	 * shadow on the ground beside it and a mountain's across a valley, which is what can be seen at these distances.
	 *
	 * @param lightX  the direction towards the sun or moon
	 * @param indices the index buffer every quad shares
	 * @param writeBuilding called with the matrix of the picture being drawn before any of it is drawn, to put it in the
	 *                      frame's uniforms
	 * @return how many triangles were drawn into the picture being made
	 */
	int update(boolean wanted, float lightX, float lightY, float lightZ, GpuBuffer indices, GpuBuffer uniforms,
		java.util.function.Consumer<Matrix4fc> writeBuilding) {
		return update(wanted, lightX, lightY, lightZ, indices, uniforms, writeBuilding, System.nanoTime());
	}

	/** As {@link #update(boolean, float, float, float, GpuBuffer, GpuBuffer, java.util.function.Consumer)}, at a given time (for tests). */
	int update(boolean wanted, float lightX, float lightY, float lightZ, GpuBuffer indices, GpuBuffer uniforms,
		java.util.function.Consumer<Matrix4fc> writeBuilding, long now) {
		if (!wanted || !far.drawing()) {
			shadowValid = shadowBuilding = false;
			if (RELEASE && shadowDepth[0] != null && now - lastWanted > RELEASE_AFTER_NANOS)
				release();
			return 0;
		}
		lastWanted = now;
		if (shadowDepth[0] == null)
			for (int i = 0; i < 2; i++) {
				shadowDepth[i] = device.createTexture(TextureDesc.of("far shadow map " + i, SHADOW_SIZE, SHADOW_SIZE, TextureFormat.DEPTH32F, MemoryCategory.FRAME));
				shadowTarget[i] = device.createFramebuffer(new FramebufferDesc("far shadow map " + i, List.of(), shadowDepth[i]));
				if (!shadowTarget[i].isComplete())
					throw new IllegalStateException("a far shadow map could not be built: " + shadowTarget[i].status());
			}
		if (!shadowBuilding && shadowStale(lightX, lightY, lightZ))
			beginShadow(lightX, lightY, lightZ);
		int triangles = 0;
		if (shadowBuilding) {
			matrix(building, buildMatrix);
			writeBuilding.accept(buildMatrix);
			int from = shadowNext, sum = 0;
			// (a patch that has been dropped or meshed again since the list was made is passed over)
			while (shadowNext < shadowList.chosen.size() && (sum == 0 || sum < SHADOW_TRIANGLES)) {
				FarTerrainRenderer.Patch patch = shadowList.chosen.get(shadowNext);
				if (patch.range == null || patch.cancelled) {
					shadowList.chosen.remove(shadowNext);
					continue;
				}
				sum += patch.quads * 2;
				shadowNext++;
			}
			shadowList.chosen.subList(from, shadowNext).sort(FarTerrainRenderer.BY_BUFFER);
			// only the faces turned to the light: a solid's other faces are behind them
			int lit = 1 << FarMesher.FACE_UP | (building.lightX > 0 ? 1 << FarMesher.FACE_EAST : 1 << FarMesher.FACE_WEST)
				| (building.lightZ > 0 ? 1 << FarMesher.FACE_SOUTH : 1 << FarMesher.FACE_NORTH);
			triangles = submitShadow(from, shadowNext, shadowTarget[1 - shadowShown], indices, uniforms, lit);
			if (shadowNext >= shadowList.chosen.size()) {
				shadowBuilding = false;
				shadowShown = 1 - shadowShown;
				shown.set(building);
				shadowValid = true;
				shadowBuilds++;
				shadowBuilt = System.nanoTime();
			}
		}
		if (shadowValid)
			matrix(shown, shadowMatrix);
		return triangles;
	}

	/**
	 * Draws some of the shadow map's list into the picture being made: these faces of each patch, whole, with no test of
	 * what is turned away or hidden (the light, not the camera, looks at them).
	 *
	 * @return how many triangles were drawn
	 */
	private int submitShadow(int from, int to, GpuFramebuffer target, GpuBuffer indices, GpuBuffer uniforms, int faces) {
		FarTerrainRenderer.DrawList list = shadowList;
		int count = to - from;
		if (count <= 0)
			return 0;
		list.reserve(count, count * 7);
		list.calls.clear();
		long now = System.nanoTime();
		int command = 0, callFrom = 0, callGroup = -1;
		long triangles = 0;
		long[] counts = new long[4];
		for (int i = 0; i < count; i++) {
			FarTerrainRenderer.Patch patch = list.chosen.get(from + i);
			int group = patch.range.block();
			if (command > callFrom && group != callGroup) {
				list.calls.add(new int[] {callFrom, command - callFrom, callGroup, 0});
				callFrom = command;
			}
			callGroup = group;
			far.fading(patch, now, false);
			far.describe(list.patchBytes, i * FarTerrainRenderer.PATCH_BYTES, patch);
			command += far.commands(list, command, patch, i, faces, false, counts);
			triangles += counts[2];
		}
		if (command == 0)
			return 0;
		list.calls.add(new int[] {callFrom, command - callFrom, callGroup, 0});
		device.writeBuffer(list.commands, 0, list.commandBytes.slice(0, command * FarTerrainRenderer.COMMAND_BYTES));
		device.writeBuffer(list.patches, 0, list.patchBytes.slice(0, count * FarTerrainRenderer.PATCH_BYTES));
		far.drawList(list, list.commands, target, shadowProgram, shadowProgram, indices, uniforms, false, drawState());
		return (int) triangles;
	}

	private boolean shadowStale(float lightX, float lightY, float lightZ) {
		if (!shadowValid)
			return true;
		float dx = lightX - shown.lightX, dy = lightY - shown.lightY, dz = lightZ - shown.lightZ;
		if (dx * dx + dy * dy + dz * dz > SHADOW_SUN_MOVED * SHADOW_SUN_MOVED)
			return true;
		double movedX = far.cameraX - shown.centreX, movedZ = far.cameraZ - shown.centreZ;
		if (movedX * movedX + movedZ * movedZ > 96 * 96 || shown.radius != shadowRadius())
			return true;
		// the mesh changes many times a second while far terrain is arriving; the picture follows a few times a second
		return shown.meshVersion != far.meshVersion && System.nanoTime() - shadowBuilt > 400_000_000L;
	}

	private float shadowRadius() {
		return far.rings.reach() + 96 + 64;
	}

	private void beginShadow(float lightX, float lightY, float lightZ) {
		building.lightX = lightX;
		building.lightY = lightY;
		building.lightZ = lightZ;
		building.radius = shadowRadius();
		// Far enough along the light either way for anything standing in the picture: its width over the ground, and the
		// world's height.
		building.depth = building.radius * (float) Math.sqrt(lightX * lightX + lightZ * lightZ) + 520 * Math.abs(lightY) + 64;
		// The middle of the picture sits on a grid of 64 blocks, so that pictures drawn from near the same place lay their
		// texels over the ground the same way.
		building.centreX = Math.floor(far.cameraX / 64) * 64 + 32;
		building.centreY = 96;
		building.centreZ = Math.floor(far.cameraZ / 64) * 64 + 32;
		building.meshVersion = far.meshVersion;
		shadowList.chosen.clear();
		double radius = building.radius;
		for (FarTerrainRenderer.Patch patch : far.patches.values()) {
			if (!patch.drawable() || patch.quads == 0)
				continue;
			// a patch with whole finer far.patches over all of it would only cast their shadows again, more coarsely
			if (patch.level > 0 && far.replaced(patch))
				continue;
			double size = patch.blocks();
			if (FarRings.nearest(building.centreX, building.centreZ, patch.x * size, patch.z * size, size) > radius)
				continue;
			shadowList.chosen.add(patch);
		}
		shadowNext = 0;
		shadowBuilding = true;
		device.clearDepth(shadowTarget[1 - shadowShown], 1);
	}

	/** From a position relative to the camera, as it is now, to a picture's own square. */
	private void matrix(ShadowView view, Matrix4f into) {
		float lx = view.lightX, ly = view.lightY, lz = view.lightZ;
		// across the picture: level, and square to the light; up it: square to both. Turned about the light by the same
		// 37 degrees as the near maps, so that the edges of blocks' shadows cross the texels at a slant
		// (terrain.SunShadowMaps.update says why).
		float length = (float) Math.sqrt(lx * lx + lz * lz);
		float ax = length < 1.0e-4f ? 1 : -lz / length, ay = 0, az = length < 1.0e-4f ? 0 : lx / length;
		float bx = ly * az - lz * ay, by = lz * ax - lx * az, bz = lx * ay - ly * ax;
		float cos = (float) Math.cos(Math.toRadians(37)), sin = (float) Math.sin(Math.toRadians(37));
		float rx = ax * cos + bx * sin, ry = ay * cos + by * sin, rz = az * cos + bz * sin;
		float ux = bx * cos - ax * sin, uy = by * cos - ay * sin, uz = bz * cos - az * sin;
		float r = view.radius, d = view.depth;
		// where the camera is from the picture's middle
		double fromX = far.cameraX - view.centreX, fromY = far.cameraY - view.centreY, fromZ = far.cameraZ - view.centreZ;
		float shiftX = (float) (fromX * rx + fromY * ry + fromZ * rz), shiftY = (float) (fromX * ux + fromY * uy + fromZ * uz),
			shiftZ = (float) -(fromX * lx + fromY * ly + fromZ * lz);
		// depth grows away from the sun
		into.set(rx / r, ux / r, -lx / d, 0, ry / r, uy / r, -ly / d, 0, rz / r, uz / r, -lz / d, 0, shiftX / r, shiftY / r, shiftZ / d, 1);
	}

	/** Whether there is a far shadow map to read this frame. */
	boolean ready() {
		return shadowValid;
	}

	/** The far shadow map to read; only while {@link #ready}. */
	GpuTexture texture() {
		return shadowDepth[shadowShown];
	}

	/** From a position relative to the camera to the far shadow map being read. */
	Matrix4fc matrix() {
		return shadowMatrix;
	}

	/** How many blocks of ground one texel of the far shadow map covers. */
	float texelBlocks() {
		return 2 * shown.radius / SHADOW_SIZE;
	}

	/** Whether the two pictures are held now (for tests, and the overlay). */
	boolean held() {
		return shadowDepth[0] != null;
	}

	/**
	 * Lets go of the two pictures, and forgets what was being drawn: the next frame the map is wanted makes them again
	 * and begins a picture from nothing. Called when the map has not been wanted for a while, so nothing reads them.
	 */
	void release() {
		for (int i = 0; i < 2; i++)
			if (shadowDepth[i] != null) {
				shadowTarget[i].close();
				shadowDepth[i].close();
				shadowTarget[i] = null;
				shadowDepth[i] = null;
			}
		shadowValid = shadowBuilding = false;
		shadowList.chosen.clear();
		shadowNext = 0;
	}

	/** Lets go of both pictures, the list's buffers and the program (with far terrain). */
	void close() {
		release();
		shadowList.close();
		shadowProgram.close();
	}
}
