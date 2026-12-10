package com.comedymonkey.aetheris.terrain;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Comparator;
import java.util.List;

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
 * The light sources the lighting pass is given, and their shadow pictures: the nearest to the camera of the terrain's own
 * lights and those from outside the engine, chosen again only when some light has changed or the camera has moved
 * ({@link #choose}); the grid they are sorted into, so that a pixel goes through only the lights that matter in its cell;
 * the places in one shadow texture the nearest few have, six pictures to a place, and the drawing of those pictures, one
 * light a frame ({@link #drawShadows}); and their numbers in the frame's block ({@link #putUniforms}).
 * <p>
 * The renderer reads the lights as they were chosen ({@link #lightCount}, {@link #lightPlace}, {@link #lightLook}) for the
 * rays it sends and the passes it binds the grid and the shadow texture to.
 */
final class ChosenLights {
	/**
	 * The grid the light sources are sorted into: cells of this many blocks, this many of them each way, centred on the
	 * camera, each holding the lights that matter most in it (lib/lighting.glsl reads it and must agree).
	 */
	private static final int CELL = 4, CELLS_X = 32, CELLS_Y = 16, CELLS_Z = 32, CELL_LIGHTS = 8;
	/**
	 * The texels of four bytes a cell takes in the grid's texture: two for the numbers of its eight lights, and two for the
	 * lights that reach it and did not find a place in it, a bit each (crowded, review LMP15), which lib/lighting.glsl lights
	 * there by the far rule.
	 */
	private static final int CELL_TEXELS = 4;
	/**
	 * Whether a light that reaches a cell and did not find one of its eight places is lit there by the far rule (review LMP15):
	 * it gave the cell no light at all, and in a street where each lamp is two lights (the block and its Veil light) a cell
	 * between lamps lost a fifth lamp's pool and colour at its border. Off by default (the owner's decision of 2026-12-02,
	 * until they have seen the light it adds): it cost the lighting pass 0.25 to 0.65 ms in the street at night; {@code
	 * -Daetheris.crowdedLampsFarRule=true} turns it on. Read once.
	 */
	static final boolean CROWDED_BY_FAR_RULE = Boolean.parseBoolean(System.getProperty("aetheris.crowdedLampsFarRule", "false"));
	/** The most light sources that can have shadows, and the width and height in texels of each of a light's six pictures. */
	static final int MAX_SHADOWED_LIGHTS = 8;
	private static final int LIGHT_FACE = 512;
	/** How near a light's shadow pictures begin, in blocks. */
	private static final float LIGHT_NEAR = 0.25f;
	/** The place in the shadow texture kept for a light the player carries. */
	private static final int CARRIED_PLACE = MAX_SHADOWED_LIGHTS - 1;
	/** The six ways a light looks for its shadow pictures, in the order lib/lighting.glsl counts them. */
	private static final float[][] LIGHT_FACES = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};
	/** The most light sources the lighting pass takes; the nearest to the camera are chosen. */
	private static final int MAX_LIGHTS = 64;
	/**
	 * Light sources farther from the camera than this, in blocks, beyond their reach, are not among the 63 the lighting pass
	 * lights with rays: they are far lamps (FarLamps) out to lampDistance, and left to the game's light levels beyond that.
	 */
	static final double LIGHT_RANGE = 48;
	private static final Comparator<double[]> NEAREST_FIRST = Comparator.comparingDouble(candidate -> candidate[0]);
	private static final double TERRAIN_SLACK = 2;

	/** Draws the terrain into one picture of one light's shadows: a square of the shadow texture, seen through {@code face}. */
	@FunctionalInterface
	interface FaceDrawer {
		void draw(GpuFramebuffer target, int x, int y, int size, Matrix4fc face);
	}

	private final GfxDevice device;
	private final TerrainStreamer terrain;
	/**
	 * How many times the lights have been chosen (FarLamps marks the chosen in its grid each time); and which version of
	 * the added lights' places this is (a list whose lights only changed colour is the same version).
	 */
	private int lightsChosen, addedGeneration;
	/** The lights chosen: how many, where each is in the world, and how far each reaches with its colour and marks. */
	int lightCount;
	private int gatheredVersion = -1;
	private double gatheredX = Double.NaN, gatheredY, gatheredZ;
	/**
	 * What the last choosing went by, for telling a choosing that would come out as it did but for the added lights'
	 * colours: the terrain's lights' version, whether there was a tracer, and the view; and whether, since, nothing but
	 * the added lights' colours has changed (a Veil light that flickers or warms up). How many times the colours alone were
	 * put in, for the tests.
	 */
	private int chosenTerrainVersion = -1;
	private boolean chosenWithTracer, onlyColoursSince;
	private final Matrix4f chosenView = new Matrix4f();
	int recoloured;
	final double[] lightPlace = new double[MAX_LIGHTS * 3];
	final float[] lightLook = new float[MAX_LIGHTS * 4];
	/**
	 * The lights in range, nine numbers each (distance first, and last which of the added lights it is, or -1 for one that
	 * is not), in arrays used again at each choosing; and how many.
	 */
	private double[][] lightCandidates = new double[128][];
	private int candidateCount;
	/**
	 * The terrain's lights as last walked (TerrainStreamer.forEachLightNear), seven numbers each, from within LIGHT_RANGE
	 * and TERRAIN_SLACK more of where they were walked from, with the lights' version then. While the version stands and
	 * the camera is within TERRAIN_SLACK of that place, the lights are chosen again from these (each still tested from
	 * where the camera is now, as before) and the loaded world is not walked: a glow squid in range, or a Veil light that
	 * flickers or warms up, has them chosen again every frame (review LMP2).
	 */
	private double[] terrainLights = new double[7 * 64];
	private int terrainLightCount, terrainLightsVersion = -1;
	private double terrainLightsX, terrainLightsY, terrainLightsZ;
	private final TerrainStreamer.LightVisitor terrainLightKeeper = (x, y, z, reach, red, green, blue) -> {
		if ((terrainLightCount + 1) * 7 > terrainLights.length)
			terrainLights = java.util.Arrays.copyOf(terrainLights, terrainLights.length * 2);
		int at = terrainLightCount++ * 7;
		terrainLights[at] = x;
		terrainLights[at + 1] = y;
		terrainLights[at + 2] = z;
		terrainLights[at + 3] = reach;
		terrainLights[at + 4] = red;
		terrainLights[at + 5] = green;
		terrainLights[at + 6] = blue;
	};
	private double[] extraLights = new double[0];
	private double[] creatureLights = new double[0];
	/** Lights from outside that the game's light levels know nothing of (AddedLights), and which of them were chosen. */
	private double[] addedLights = new double[0];
	/**
	 * The view the lights were last chosen by, where there were more within range than places for them and a tracer to
	 * read them (open item RT28: LampsInView); whether the last choosing went by it.
	 */
	private final LampsInView lampsInView = new LampsInView();
	private boolean lightsByView;
	private boolean[] addedInUse = new boolean[0];
	/** Which of the chosen lights may have shadow pictures, in order (assignPlaces). */
	private final int[] picturedLights = new int[MAX_SHADOWED_LIGHTS];
	// the grid: for each cell the numbers of its lights (one more than the light's place in the list, 0 for none), and the
	// lights that reach it without a place in it, a bit each (review LMP15), kept in a texture four texels to a cell
	// (CELL_TEXELS); and where the grid's corner is in the world
	GpuTexture lightCells;
	private final ByteBuffer cellBytes = ByteBuffer.allocateDirect(CELLS_X * CELLS_Y * CELL_TEXELS * CELLS_Z * 4).order(ByteOrder.nativeOrder());
	private final float[] cellScores = new float[CELLS_X * CELLS_Y * CELLS_Z * CELL_LIGHTS];
	/** For each cell, every light that reaches it, a bit each, whether it found a place in it or not (crowded). */
	private final long[] cellReached = new long[CELLS_X * CELLS_Y * CELLS_Z];
	private double gridX, gridY, gridZ;
	/**
	 * For each cell of the grid, the lights it lists, a bit each (light i's bit i), cell by cell in the order ((z * CELLS_Y
	 * + y) * CELLS_X + x); and how many times the grid has been made, so that whoever copies them knows when to again. What
	 * the ray tracer is told (tellTracer): a lamp the cell under a pixel does not list gives the lighting nothing there, and
	 * its ray is asked in turn (review LMP4).
	 */
	private final long[] cellMasks = new long[CELLS_X * CELLS_Y * CELLS_Z];
	private int cellsMade;
	// shadows of light sources: the nearest few each have a place in one texture, six pictures to a place
	GpuTexture lightShadows;
	private GpuFramebuffer lightShadowTarget;
	/** Which light source has each place (a number made from where it is; 0 for none). */
	private final long[] placeLight = new long[MAX_SHADOWED_LIGHTS];
	/**
	 * Whether each place has pictures at all, and whether solid terrain within their reach has changed since they were
	 * drawn; and where the light was and how far the pictures reach, for telling that.
	 */
	private final boolean[] placeDrawn = new boolean[MAX_SHADOWED_LIGHTS], placeStale = new boolean[MAX_SHADOWED_LIGHTS];
	private final double[] placeAt = new double[MAX_SHADOWED_LIGHTS * 3];
	private final float[] placeReach = new float[MAX_SHADOWED_LIGHTS];
	private final boolean[] placeTaken = new boolean[MAX_SHADOWED_LIGHTS];
	private final long[] placeKeys = new long[MAX_SHADOWED_LIGHTS];
	/** Each chosen light's place in that texture, or -1. */
	private final int[] lightPlaceOf = new int[MAX_LIGHTS];
	/** The picture being drawn of one light's shadows (uLightFace); the last drawn stays in it. */
	private final Matrix4f lightFace = new Matrix4f();
	private int lightRedraws, lightRedrawsThisFrame;
	/**
	 * Where a carried light was when its shadow pictures were last drawn (NaN: never), how far they reach, and whether
	 * solid terrain within that reach has changed since.
	 */
	private double carriedX = Double.NaN, carriedY, carriedZ;
	private float carriedReach;
	private boolean carriedStale;

	ChosenLights(GfxDevice device, TerrainStreamer terrain) {
		this.device = device;
		this.terrain = terrain;
	}

	/**
	 * Creatures that give light (a glow squid), as light sources: {@link AddedLights#NUMBERS} numbers each, as
	 * {@link AddedLights} writes them, chosen among with all the other lights. Null for none. Told only when they are to
	 * change: the lights are chosen again each time.
	 */
	void setCreatureLights(double[] lights) {
		creatureLights = lights == null ? new double[0] : lights;
		gatheredVersion = -1;
		onlyColoursSince = false;
	}

	/**
	 * Light sources that are not blocks of the terrain, from outside the engine: seven numbers each, where the light is in
	 * the world (x, y, z), how far it reaches in blocks, and its colour relative to plain torchlight (red, green, blue).
	 * They are chosen among with the terrain's own. Null or empty for none.
	 */
	void setExtraLights(double[] lights) {
		extraLights = lights == null ? new double[0] : lights;
		gatheredVersion = -1;
		onlyColoursSince = false;
	}

	/**
	 * Light sources from outside the engine that the game's light levels know nothing of (another mod's dynamic lights):
	 * {@link AddedLights#NUMBERS} numbers each, as {@link AddedLights} writes them. Their light is added to what a surface
	 * receives, where the terrain's own lights only give the game's light a direction. They are chosen among with the
	 * terrain's own and the other lights from outside, nearest first. The array is kept as it is, not copied; null or
	 * empty for none.
	 */
	void setAddedLights(double[] lights) {
		double[] next = lights == null ? new double[0] : lights;
		// (the far lamps' grid holds the added lights by their places in the list; one whose lights have only changed colour
		// is the same list to it)
		if (!FarLamps.samePlaces(addedLights, next)) {
			addedGeneration++;
			onlyColoursSince = false;
		}
		// (the same array given again may have been written over in place: what changed in it is not known)
		if (next == addedLights)
			onlyColoursSince = false;
		addedLights = next;
		addedInUse = new boolean[addedLights.length / AddedLights.NUMBERS];
		gatheredVersion = -1;
	}

	/** Whether one of the added lights, by its place in their list, is among those chosen at the last choosing. */
	boolean addedInUse(int index) {
		return index >= 0 && index < addedInUse.length && addedInUse[index];
	}

	/**
	 * Chooses the light sources nearest the camera. Done again only when some section's light sources have changed or
	 * the camera has moved a couple of blocks, not every frame.
	 *
	 * @param tracer whether there is a tracer to read the lights, one that has not failed
	 */
	void choose(TerrainRenderer.View view, RendererSettings settings, boolean tracer) {
		if (!settings.lightSources() || !settings.engineLighting()) {
			lightCount = 0;
			lightsChosen++;
			gatheredVersion = -1;
			onlyColoursSince = false;
			java.util.Arrays.fill(addedInUse, false);
			return;
		}
		double dx = view.cameraX() - gatheredX, dy = view.cameraY() - gatheredY, dz = view.cameraZ() - gatheredZ;
		// (and again once the view has turned by half the margin it was chosen with, where it was chosen by the view)
		boolean turned = lightsByView && !lampsInView.stillCovers(view.viewProjection());
		if (terrain.lightsVersion() == gatheredVersion && dx * dx + dy * dy + dz * dz < 4 && !turned)
			return;
		// Only the added lights' colours have changed since the last choosing, and it would be made from the same place, the
		// same terrain lights, the same view and the same tracer: the same lights would be taken, in the same order, with the
		// same places and grid. Only their colours are put in.
		if (onlyColoursSince && terrain.lightsVersion() == chosenTerrainVersion && view.cameraX() == gatheredX && view.cameraY() == gatheredY
			&& view.cameraZ() == gatheredZ && tracer == chosenWithTracer && !turned && (!lightsByView || chosenView.equals(view.viewProjection(), 0f))) {
			recolour();
			gatheredVersion = chosenTerrainVersion;
			lightsChosen++;
			recoloured++;
			return;
		}
		gatheredVersion = terrain.lightsVersion();
		gatheredX = view.cameraX();
		gatheredY = view.cameraY();
		gatheredZ = view.cameraZ();
		chosenTerrainVersion = gatheredVersion;
		chosenWithTracer = tracer;
		chosenView.set(view.viewProjection());
		onlyColoursSince = true;
		candidateCount = 0;
		double kx = gatheredX - terrainLightsX, ky = gatheredY - terrainLightsY, kz = gatheredZ - terrainLightsZ;
		if (terrain.lightsVersion() != terrainLightsVersion || kx * kx + ky * ky + kz * kz > TERRAIN_SLACK * TERRAIN_SLACK) {
			terrainLightCount = 0;
			terrainLightsVersion = terrain.lightsVersion();
			terrainLightsX = gatheredX;
			terrainLightsY = gatheredY;
			terrainLightsZ = gatheredZ;
			terrain.forEachLightNear(gatheredX, gatheredY, gatheredZ, LIGHT_RANGE + TERRAIN_SLACK, terrainLightKeeper);
		}
		for (int i = 0; i < terrainLightCount; i++) {
			int at = i * 7;
			// (one of the terrain's that is an added light, cast by a block whose texture glows, is told apart: FarLamps.mark)
			candidate(terrainLights[at], terrainLights[at + 1], terrainLights[at + 2], terrainLights[at + 3], terrainLights[at + 4], terrainLights[at + 5],
				terrainLights[at + 6], AddedLights.isAdded(terrainLights[at + 6]) ? FarLamps.TERRAIN_ADDED : -1);
		}
		for (int i = 0; i + 7 <= extraLights.length; i += 7)
			candidate(extraLights[i], extraLights[i + 1], extraLights[i + 2], extraLights[i + 3], extraLights[i + 4], extraLights[i + 5], extraLights[i + 6], -1);
		for (int i = 0; i + AddedLights.NUMBERS <= creatureLights.length; i += AddedLights.NUMBERS)
			candidate(creatureLights[i], creatureLights[i + 1], creatureLights[i + 2], creatureLights[i + 3], creatureLights[i + 4], creatureLights[i + 5],
				creatureLights[i + 6], -1);
		for (int i = 0; i + AddedLights.NUMBERS <= addedLights.length; i += AddedLights.NUMBERS)
			candidate(addedLights[i], addedLights[i + 1], addedLights[i + 2], addedLights[i + 3], addedLights[i + 4], addedLights[i + 5], addedLights[i + 6],
				i / AddedLights.NUMBERS);
		java.util.Arrays.sort(lightCandidates, 0, candidateCount, NEAREST_FIRST);
		// one place is kept for a carried light
		int count = Math.min(MAX_LIGHTS - 1, candidateCount);
		// Where there are more lights within range than places, and a tracer to read them, those whose reach can meet the view
		// are given places first, nearest first, and the rest after, nearest first (open item RT28: LampsInView; a light
		// whose reach lies wholly outside the view lights no pixel). Not without a tracer, nor where every light has a place:
		// there the lights are chosen as they always were.
		lightsByView = candidateCount > count && tracer;
		if (lightsByView) {
			lampsInView.gather(view.viewProjection());
			int seen = 0;
			double[][] behind = new double[candidateCount][];
			int unseen = 0;
			for (int i = 0; i < candidateCount; i++) {
				double[] one = lightCandidates[i];
				if (lampsInView.holds(one[1] - gatheredX, one[2] - gatheredY, one[3] - gatheredZ, one[4]))
					lightCandidates[seen++] = one;
				else
					behind[unseen++] = one;
			}
			System.arraycopy(behind, 0, lightCandidates, seen, unseen);
		}
		java.util.Arrays.fill(addedInUse, false);
		// Whether the places and the grid made last time stand: they depend on where each light is, how far it reaches and
		// its marks (which say whether it may have shadow pictures), not on its colour. A light from outside that flickers
		// or warms up changes its colour every frame, and is then chosen again every frame; only its colour is new.
		boolean same = count == lightCount;
		for (int i = 0; i < count; i++) {
			double[] candidate = lightCandidates[i];
			same &= lightPlace[i * 3] == candidate[1] && lightPlace[i * 3 + 1] == candidate[2] && lightPlace[i * 3 + 2] == candidate[3]
				&& lightLook[i * 4] == (float) candidate[4] && AddedLights.marks(lightLook[i * 4 + 3]) == AddedLights.marks((float) candidate[7]);
			int added = (int) candidate[8];
			if (added >= 0 && added < addedInUse.length)
				addedInUse[added] = true;
			lightPlace[i * 3] = candidate[1];
			lightPlace[i * 3 + 1] = candidate[2];
			lightPlace[i * 3 + 2] = candidate[3];
			lightLook[i * 4] = (float) candidate[4];
			lightLook[i * 4 + 1] = (float) candidate[5];
			lightLook[i * 4 + 2] = (float) candidate[6];
			lightLook[i * 4 + 3] = (float) candidate[7];
		}
		lightCount = count;
		// (the far lamps are whatever this choice did not take: FarLamps marks it, after)
		lightsChosen++;
		double cornerX = Math.floor(gatheredX / CELL) * CELL - CELLS_X * CELL / 2, cornerY = Math.floor(gatheredY / CELL) * CELL - CELLS_Y * CELL / 2,
			cornerZ = Math.floor(gatheredZ / CELL) * CELL - CELLS_Z * CELL / 2;
		// The same lights in the same order, and the grid's corner where it was: the places and the grid made last time are
		// this time's too. Lights are chosen again whenever any section with a light is stored or released, anywhere, and
		// every couple of blocks of travel; most times the choice comes out as it was, and making the grid and sending it
		// again was most of what choosing cost. (With no light there is no grid to be the same or different.)
		if (same && (count == 0 || lightCells != null && cornerX == gridX && cornerY == gridY && cornerZ == gridZ))
			return;
		gridX = cornerX;
		gridY = cornerY;
		gridZ = cornerZ;
		assignPlaces(settings);
		sortLightsIntoCells();
	}

	/**
	 * Puts the added lights' colours, as they are now, into the lights chosen and those chosen among, which are otherwise
	 * as the last choosing left them; and says again which added lights are in use (their list is a new one).
	 */
	private void recolour() {
		for (int i = 0; i < candidateCount; i++) {
			double[] candidate = lightCandidates[i];
			int added = (int) candidate[8];
			if (added < 0 || (added + 1) * AddedLights.NUMBERS > addedLights.length)
				continue;
			int at = added * AddedLights.NUMBERS;
			candidate[5] = addedLights[at + 4];
			candidate[6] = addedLights[at + 5];
			candidate[7] = addedLights[at + 6];
		}
		java.util.Arrays.fill(addedInUse, false);
		for (int i = 0; i < lightCount; i++) {
			double[] candidate = lightCandidates[i];
			int added = (int) candidate[8];
			if (added >= 0 && added < addedInUse.length)
				addedInUse[added] = true;
			lightLook[i * 4 + 1] = (float) candidate[5];
			lightLook[i * 4 + 2] = (float) candidate[6];
			lightLook[i * 4 + 3] = (float) candidate[7];
		}
	}

	/**
	 * Takes a light as one to choose among, if its light can reach within range of where the lights are being chosen for.
	 * (The terrain's lights come as single-precision numbers and those from outside as double; both are kept as double.)
	 *
	 * @param added which of the added lights it is ({@link #setAddedLights}), or -1 for any other light
	 */
	private void candidate(double x, double y, double z, double reach, double red, double green, double blue, int added) {
		double ax = x - gatheredX, ay = y - gatheredY, az = z - gatheredZ;
		double distance = Math.sqrt(ax * ax + ay * ay + az * az);
		if (distance - reach >= LIGHT_RANGE)
			return;
		if (candidateCount == lightCandidates.length)
			lightCandidates = java.util.Arrays.copyOf(lightCandidates, candidateCount * 2);
		double[] candidate = lightCandidates[candidateCount];
		if (candidate == null)
			candidate = lightCandidates[candidateCount] = new double[9];
		candidateCount++;
		candidate[0] = distance;
		candidate[1] = x;
		candidate[2] = y;
		candidate[3] = z;
		candidate[4] = reach;
		candidate[5] = red;
		candidate[6] = green;
		candidate[7] = blue;
		candidate[8] = added;
	}

	/**
	 * Gives every light within the setting's distance that this choosing did not take to the far lamps
	 * (docs/phases/16-far-lamps.md), with what they are to know of the choosing.
	 *
	 * @param on whether there are far lamps this frame at all
	 */
	void tellFarLamps(FarLamps farLamps, boolean on, double distance, TerrainRenderer.View view) {
		farLamps.frame(on, distance, LIGHT_RANGE, terrain, extraLights, addedLights, addedGeneration, lightsChosen, lightCandidates, candidateCount, lightCount,
			lightsByView, lampsInView, gatheredX, gatheredY, gatheredZ, view.cameraX(), view.cameraY(), view.cameraZ());
	}

	/**
	 * Sorts the chosen light sources into the grid. A light goes into every cell its light can reach; a cell that more
	 * than eight reach keeps the eight that are strongest in it. Without this every lit pixel went through every light:
	 * measured at 3840×2160 with 63 lights, that took the frame rate from 564 to 269.
	 */
	private void sortLightsIntoCells() {
		// (eight bytes at a time; the grid's size is a multiple of eight)
		for (int i = 0; i < cellBytes.capacity(); i += Long.BYTES)
			cellBytes.putLong(i, 0L);
		java.util.Arrays.fill(cellScores, 0);
		java.util.Arrays.fill(cellReached, 0);
		int rowBytes = CELLS_X * CELLS_Y * CELL_TEXELS * 4;
		for (int light = 0; light < lightCount; light++) {
			double x = lightPlace[light * 3] - gridX, y = lightPlace[light * 3 + 1] - gridY, z = lightPlace[light * 3 + 2] - gridZ;
			float reach = lightLook[light * 4];
			int fromX = Math.max(0, (int) Math.floor((x - reach) / CELL)), toX = Math.min(CELLS_X - 1, (int) Math.floor((x + reach) / CELL));
			int fromY = Math.max(0, (int) Math.floor((y - reach) / CELL)), toY = Math.min(CELLS_Y - 1, (int) Math.floor((y + reach) / CELL));
			int fromZ = Math.max(0, (int) Math.floor((z - reach) / CELL)), toZ = Math.min(CELLS_Z - 1, (int) Math.floor((z + reach) / CELL));
			for (int cz = fromZ; cz <= toZ; cz++)
				for (int cy = fromY; cy <= toY; cy++)
					for (int cx = fromX; cx <= toX; cx++) {
						// how near the light comes to the cell: the distance to the nearest point of the cell's box
						double dx = Math.max(Math.max(cx * CELL - x, x - (cx + 1) * CELL), 0), dy = Math.max(Math.max(cy * CELL - y, y - (cy + 1) * CELL), 0),
							dz = Math.max(Math.max(cz * CELL - z, z - (cz + 1) * CELL), 0);
						double away = Math.sqrt(dx * dx + dy * dy + dz * dz);
						if (away >= reach)
							continue;
						float score = (float) (1 - away / reach);
						// the cell's weakest place, or an empty one, is given up to a stronger light
						int cell = (cz * CELLS_Y + cy) * CELLS_X + cx, weakest = 0;
						cellReached[cell] |= 1L << light;
						for (int slot = 1; slot < CELL_LIGHTS; slot++)
							if (cellScores[cell * CELL_LIGHTS + slot] < cellScores[cell * CELL_LIGHTS + weakest])
								weakest = slot;
						if (score <= cellScores[cell * CELL_LIGHTS + weakest])
							continue;
						cellScores[cell * CELL_LIGHTS + weakest] = score;
						cellBytes.put(cz * rowBytes + ((cy * CELLS_X + cx) * CELL_TEXELS) * 4 + weakest, (byte) (light + 1));
					}
		}
		// the same lists as a bit a light, for the ray tracer (review LMP4); and the lights that reach a cell without a place in
		// it, in its last two texels, low byte first, for the lighting pass to light by the far rule (review LMP15)
		for (int cz = 0; cz < CELLS_Z; cz++)
			for (int cy = 0; cy < CELLS_Y; cy++)
				for (int cx = 0; cx < CELLS_X; cx++) {
					int at = cz * rowBytes + ((cy * CELLS_X + cx) * CELL_TEXELS) * 4;
					long mask = 0;
					for (int slot = 0; slot < CELL_LIGHTS; slot++) {
						int one = cellBytes.get(at + slot) & 0xFF;
						if (one > 0 && one <= lightCount)
							mask |= 1L << (one - 1);
					}
					int cell = (cz * CELLS_Y + cy) * CELLS_X + cx;
					cellMasks[cell] = mask;
					long crowded = CROWDED_BY_FAR_RULE ? cellReached[cell] & ~mask : 0;
					for (int b = 0; b < 8; b++)
						cellBytes.put(at + CELL_LIGHTS + b, (byte) (crowded >>> (b * 8)));
				}
		cellsMade++;
		if (lightCells == null)
			lightCells = device.createTexture(TextureDesc.of("light cells", CELLS_X * CELLS_Y * CELL_TEXELS, CELLS_Z, TextureFormat.RGBA8, MemoryCategory.FRAME));
		// (the buffer is only ever written to by position, so it stands at its start with all of itself remaining)
		device.writeTexture(lightCells, 0, cellBytes);
	}

	/**
	 * Tells the ray tracer the lights each cell of the grid lists, and where the grid's corner is relative to the camera
	 * (review LMP4): a lamp the cell under a pixel does not list gives the lighting nothing at that pixel (directBlockLight
	 * reads only the cell's), and its ray is asked in turn there. Nothing (null) while there is no grid.
	 */
	void tellTracer(SunTracer tracer, TerrainRenderer.View view) {
		boolean grid = lightCells != null && lightCount > 0;
		tracer.setLightCells(grid ? cellMasks : null, cellsMade, (float) (gridX - view.cameraX()), (float) (gridY - view.cameraY()), (float) (gridZ - view.cameraZ()));
	}

	/**
	 * Gives the nearest light sources places in the shadow texture. A light that already has a place keeps it, so its
	 * pictures are not drawn again just because another light came nearer.
	 */
	void assignPlaces(RendererSettings settings) {
		boolean[] taken = placeTaken;
		java.util.Arrays.fill(taken, false);
		long[] keys = placeKeys;
		for (int i = 0; i < lightCount; i++)
			lightPlaceOf[i] = -1;
		// The nearest lights whose light terrain stops, as many as are to have pictures; the last place in the texture is
		// kept for a carried light. (A light from outside whose maker asked for no shadows has none to draw.)
		int wanted = Math.min(settings.shadowedLights(), CARRIED_PLACE), pictured = 0;
		for (int i = 0; i < lightCount && pictured < wanted; i++)
			if (!AddedLights.shadowless(lightLook[i * 4 + 3]))
				picturedLights[pictured++] = i;
		for (int n = 0; n < pictured; n++) {
			int i = picturedLights[n];
			keys[n] = (long) Math.floor(lightPlace[i * 3] * 2) * 73856093L ^ (long) Math.floor(lightPlace[i * 3 + 1] * 2) * 19349663L
				^ (long) Math.floor(lightPlace[i * 3 + 2] * 2) * 83492791L | 1L;
			for (int place = 0; place < CARRIED_PLACE; place++)
				if (placeLight[place] == keys[n] && !taken[place]) {
					lightPlaceOf[i] = place;
					taken[place] = true;
					break;
				}
		}
		for (int n = 0; n < pictured; n++) {
			int i = picturedLights[n];
			if (lightPlaceOf[i] >= 0)
				continue;
			for (int place = 0; place < CARRIED_PLACE; place++)
				if (!taken[place]) {
					lightPlaceOf[i] = place;
					taken[place] = true;
					placeLight[place] = keys[n];
					placeDrawn[place] = false;
					break;
				}
		}
		for (int place = 0; place < CARRIED_PLACE; place++)
			if (!taken[place])
				placeLight[place] = 0;
	}

	/**
	 * Solid geometry within a box of the world (its low corner and its widths) has come, gone, changed or moved: the
	 * lights' pictures the box can be seen in are out of date, and only those.
	 */
	void solidChanged(double lowX, double lowY, double lowZ, double sizeX, double sizeY, double sizeZ) {
		for (int place = 0; place < CARRIED_PLACE; place++)
			if (placeDrawn[place] && !placeStale[place]
				&& nearBox(placeAt[place * 3], placeAt[place * 3 + 1], placeAt[place * 3 + 2], placeReach[place], lowX, lowY, lowZ, sizeX, sizeY, sizeZ))
				placeStale[place] = true;
		if (!Double.isNaN(carriedX) && nearBox(carriedX, carriedY, carriedZ, carriedReach, lowX, lowY, lowZ, sizeX, sizeY, sizeZ))
			carriedStale = true;
	}

	/** Whether a box in the world (its low corner and its widths) comes within {@code reach} of a point, measured along each axis. */
	private static boolean nearBox(double x, double y, double z, float reach, double lowX, double lowY, double lowZ, double sizeX, double sizeY, double sizeZ) {
		return x + reach >= lowX && x - reach <= lowX + sizeX && y + reach >= lowY && y - reach <= lowY + sizeY && z + reach >= lowZ && z - reach <= lowZ + sizeZ;
	}

	/** A frame has finished: its count of pictures drawn is the one told ({@link #redraws}), and the next frame's starts again. */
	void frameEnded() {
		lightRedraws = lightRedrawsThisFrame;
		lightRedrawsThisFrame = 0;
	}

	/** How many of a light's six shadow pictures were drawn in the last finished frame. */
	int redraws() {
		return lightRedraws;
	}

	/**
	 * Draws the six shadow pictures of one light source whose pictures are out of date, if there is one. One light a
	 * frame at most: every change to the terrain makes them all out of date, and drawing them all at once would be felt.
	 */
	void drawShadows(TerrainRenderer.View view, RendererSettings settings, FaceDrawer drawer) {
		if (settings.shadowedLights() == 0 || lightCount == 0 && !carriedShadowWanted(settings))
			return;
		if (lightShadows == null) {
			lightShadows = device.createTexture(TextureDesc.of("light shadows", LIGHT_FACE * 6, LIGHT_FACE * MAX_SHADOWED_LIGHTS, TextureFormat.DEPTH32F,
				MemoryCategory.FRAME));
			lightShadowTarget = device.createFramebuffer(new FramebufferDesc("light shadows", List.of(), lightShadows));
			if (!lightShadowTarget.isComplete())
				throw new IllegalStateException("the light shadow texture could not be built: " + lightShadowTarget.status());
			java.util.Arrays.fill(placeDrawn, false);
		}
		// A carried light first: it moves with the player, so its pictures go out of date whenever the player has moved a
		// little, and a light in the hand is the one most looked at.
		if (carriedShadowWanted(settings)) {
			double x = view.cameraX(), y = view.cameraY() - 0.35, z = view.cameraZ();
			double dx = x - carriedX, dy = y - carriedY, dz = z - carriedZ;
			if (Double.isNaN(carriedX) || dx * dx + dy * dy + dz * dz > 0.04 || carriedStale) {
				drawFaces(view, CARRIED_PLACE, x, y, z, settings.heldReach() + 1, drawer);
				carriedX = x;
				carriedY = y;
				carriedZ = z;
				carriedReach = settings.heldReach() + 1;
				carriedStale = false;
				return;
			}
		} else {
			carriedX = Double.NaN;
		}
		int light = -1;
		for (int i = 0; i < lightCount && light < 0; i++)
			if (lightPlaceOf[i] >= 0 && (!placeDrawn[lightPlaceOf[i]] || placeStale[lightPlaceOf[i]]))
				light = i;
		if (light < 0)
			return;
		int place = lightPlaceOf[light];
		drawFaces(view, place, lightPlace[light * 3], lightPlace[light * 3 + 1], lightPlace[light * 3 + 2], lightLook[light * 4] + 1, drawer);
		placeDrawn[place] = true;
		placeStale[place] = false;
		placeAt[place * 3] = lightPlace[light * 3];
		placeAt[place * 3 + 1] = lightPlace[light * 3 + 1];
		placeAt[place * 3 + 2] = lightPlace[light * 3 + 2];
		placeReach[place] = lightLook[light * 4] + 1;
	}

	/** Whether a carried light is to cast shadows: there is one, and light sources' shadows are on. */
	private boolean carriedShadowWanted(RendererSettings settings) {
		return settings.heldReach() > 0 && settings.lightSources() && settings.engineLighting() && settings.shadowedLights() > 0;
	}

	/** Draws the six shadow pictures of a light at a place in the world into a place in the shadow texture. */
	private void drawFaces(TerrainRenderer.View view, int place, double worldX, double worldY, double worldZ, float far, FaceDrawer drawer) {
		float x = (float) (worldX - view.cameraX()), y = (float) (worldY - view.cameraY()), z = (float) (worldZ - view.cameraZ());
		device.pushDebugGroup("light shadows");
		for (int face = 0; face < 6; face++) {
			float[] way = LIGHT_FACES[face];
			// up is the world's up, except looking straight up or down, where it is south (lib/lighting.glsl does the same)
			float upY = way[1] != 0 ? 0 : 1, upZ = way[1] != 0 ? 1 : 0;
			lightFace.setPerspective((float) (Math.PI / 2), 1, LIGHT_NEAR, far).lookAlong(way[0], way[1], way[2], 0, upY, upZ).translate(-x, -y, -z);
			drawer.draw(lightShadowTarget, face * LIGHT_FACE, place * LIGHT_FACE, LIGHT_FACE, lightFace);
			lightRedrawsThisFrame++;
		}
		device.popDebugGroup();
	}

	/**
	 * Puts the lights in the frame's block (uLightPlace, uLightColor, uLightInfo, uLightFace, uLightGrid): each relative to
	 * the camera, and a carried light last, just below the eye.
	 */
	void putUniforms(ByteBuffer u, TerrainRenderer.View view, RendererSettings settings) {
		int count = lightCount;
		for (int i = 0; i < count; i++) {
			u.putFloat(FrameUniforms.LIGHT_PLACE + i * 16, (float) (lightPlace[i * 3] - view.cameraX()))
				.putFloat(FrameUniforms.LIGHT_PLACE + 4 + i * 16, (float) (lightPlace[i * 3 + 1] - view.cameraY()))
				.putFloat(FrameUniforms.LIGHT_PLACE + 8 + i * 16, (float) (lightPlace[i * 3 + 2] - view.cameraZ())).putFloat(FrameUniforms.LIGHT_PLACE + 12 + i * 16, lightLook[i * 4]);
			u.putFloat(FrameUniforms.LIGHT_COLOR + i * 16, lightLook[i * 4 + 1]).putFloat(FrameUniforms.LIGHT_COLOR + 4 + i * 16, lightLook[i * 4 + 2])
				.putFloat(FrameUniforms.LIGHT_COLOR + 8 + i * 16, lightLook[i * 4 + 3])
				.putFloat(FrameUniforms.LIGHT_COLOR + 12 + i * 16, lightShadows != null && lightPlaceOf[i] >= 0 && placeDrawn[lightPlaceOf[i]] ? 2 + lightPlaceOf[i] : 0);
		}
		if (settings.heldReach() > 0 && settings.lightSources() && settings.engineLighting()) {
			// With shadow pictures, the light is where it was when they were drawn (within a fifth of a block of the player), so
			// that light and shadow agree; without, just below the eye. 1.25 tells the shader it has pictures, in the last place.
			boolean pictured = carriedShadowWanted(settings) && lightShadows != null && !Double.isNaN(carriedX);
			u.putFloat(FrameUniforms.LIGHT_PLACE + count * 16, pictured ? (float) (carriedX - view.cameraX()) : 0)
				.putFloat(FrameUniforms.LIGHT_PLACE + 4 + count * 16, pictured ? (float) (carriedY - view.cameraY()) : -0.35f)
				.putFloat(FrameUniforms.LIGHT_PLACE + 8 + count * 16, pictured ? (float) (carriedZ - view.cameraZ()) : 0)
				.putFloat(FrameUniforms.LIGHT_PLACE + 12 + count * 16, settings.heldReach());
			u.putFloat(FrameUniforms.LIGHT_COLOR + count * 16, settings.heldRed()).putFloat(FrameUniforms.LIGHT_COLOR + 4 + count * 16, settings.heldGreen())
				.putFloat(FrameUniforms.LIGHT_COLOR + 8 + count * 16, settings.heldBlue()).putFloat(FrameUniforms.LIGHT_COLOR + 12 + count * 16, pictured ? 1.25f : 1);
			count++;
		}
		u.putFloat(FrameUniforms.LIGHT_INFO, count).putFloat(FrameUniforms.LIGHT_INFO + 4, LIGHT_NEAR).putFloat(FrameUniforms.LIGHT_INFO + 8, LIGHT_FACE * 6)
			.putFloat(FrameUniforms.LIGHT_INFO + 12, LIGHT_FACE * MAX_SHADOWED_LIGHTS);
		lightFace.get(FrameUniforms.LIGHT_FACE, u);
		u.putFloat(FrameUniforms.LIGHT_GRID, (float) (gridX - view.cameraX())).putFloat(FrameUniforms.LIGHT_GRID + 4, (float) (gridY - view.cameraY()))
			.putFloat(FrameUniforms.LIGHT_GRID + 8, (float) (gridZ - view.cameraZ())).putFloat(FrameUniforms.LIGHT_GRID + 12, lightCells != null && lightCount > 0 ? 1 : 0);
	}

	/** Lets go of the shadow texture and the grid (with the renderer). */
	void close() {
		if (lightShadows != null) {
			lightShadowTarget.close();
			lightShadows.close();
		}
		if (lightCells != null)
			lightCells.close();
	}
}
