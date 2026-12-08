package com.comedymonkey.aetheris.terrain;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.comedymonkey.aetheris.gfx.api.GfxDevice;
import com.comedymonkey.aetheris.gfx.api.GpuSampler;
import com.comedymonkey.aetheris.gfx.api.GpuTexture;
import com.comedymonkey.aetheris.gfx.api.TextureBinding;
import com.comedymonkey.aetheris.gfx.api.TextureDesc;
import com.comedymonkey.aetheris.gfx.api.TextureFormat;
import com.comedymonkey.aetheris.memory.MemoryCategory;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;

/**
 * The far lamps (open item RT29, docs/phases/16-far-lamps.md). The lighting pass is given at most 63 light sources near
 * the camera, each with rays (or shadow pictures), chosen in ChosenLights.choose; a lamp beyond those was left to
 * the game's light level, which has no colour and no pool of light, and on the owner's street of coloured lamps it looked
 * switched off a few chunks away. Every other light within the setting Lamp Distance is now a far lamp: lit without rays,
 * by the same arithmetic as those 63 (lib/lighting.glsl, farLampsLight), with what stops its light taken from the game's
 * light level at the surface, as all lamps were lit before there were rays.
 * <p>
 * This keeps them for the shaders. What it holds is every light within the distance and a margin of where it was last
 * gathered, near or far, in a grid of their own: bricks of {@link #BRICK} blocks, a brick that no more than
 * {@link #CELL_LAMPS} lamps reach listing them all, and a brick that more reach holding 64 cells of {@link #CELL} blocks,
 * each listing the {@link #CELL_LAMPS} that matter most in it (as ChosenLights.sortLightsIntoCells does for the 63).
 * Which of its lamps are among the 63 at this moment is marked in the lamps' texture (the reach written negative), not by
 * building the grid again: the 63 are chosen again every couple of blocks, and the grid of a town is several milliseconds'
 * work. So the grid is built only when the lights in reach change or the camera has gone {@link #MARGIN} blocks from where
 * they were gathered, on a thread of its own, from a copy of the lights gathered on the render thread; and while nothing
 * changes nothing at all is done, on the CPU or sent to the GPU.
 * <p>
 * Lights from outside the engine (terrain.AddedLights: Veil's) are far lamps like any other. One that stands at a
 * light-giving block of its own (a lamp whose colour another mod gives through Veil, at the lamp's lens) has that block's
 * light level beside it, from which the far rule guesses what stops its light. Creatures' lights are not far lamps: they
 * move every frame, and the grid is not built every frame.
 */
public final class FarLamps implements AutoCloseable {
	private static final Logger LOGGER = LoggerFactory.getLogger("Aetheris");

	/** A cell's size and a brick's, in blocks: a brick is 4 cells each way. lib/lighting.glsl's farCellList must agree. */
	public static final int CELL = 4, BRICK_CELLS = 4, BRICK = CELL * BRICK_CELLS;
	/** The most lamps a cell, or a brick without cells, lists (four bits of a list's entry; farCellList takes them so). */
	public static final int CELL_LAMPS = 8;
	/** How far the camera may go from where the lights were gathered before they are gathered again, in blocks. */
	public static final double MARGIN = 32;
	/** How far a light's reach is listed at most, in blocks: a larger light's is cut there (none of the game's is). */
	public static final double MOST_REACH_LISTED = 32;
	/** The width of both textures, in texels (farTexel in lib/lighting.glsl). */
	public static final int TEXELS_WIDE = 4096;
	/** How many blocks a far lamp's light fades over, at the end of the setting's distance (lib/lighting.glsl). */
	public static final double FADE = 16;
	/**
	 * The band over which a light being handed over goes from its rays to the far rule (lib/terrain_frame.glsl): this wide,
	 * or four tenths of the edge's distance where that is less, but no less than the least; the last of it, the slack, all
	 * far rule.
	 */
	public static final double HAND_OVER_BAND = 10, HAND_OVER_LEAST_BAND = 6, HAND_OVER_SLACK = 3.5;
	/** How long a light that has just been given its place takes to go over from the far rule to its rays, in seconds. */
	public static final double FADE_IN_SECONDS = 0.5;
	/**
	 * How far beyond LIGHT_RANGE past its reach a light may be and still take a place by the time the lights are chosen
	 * again: the camera goes two blocks before they are, and a frame's step more.
	 */
	static final double JOINING = 3.5;
	/** The fewest frames between two gatherings for anything but the setting changing: the lights change every few frames while sections load. */
	static final int GATHER_EVERY = 8;
	/** Numbers per lamp in what is gathered: where, its reach, its colour and marks, the light level of the block it stands at. */
	static final int NUMBERS = 8;
	/** A list's place among the lists is kept in a float with its count: it must stay below this, in texels. */
	static final int MOST_LIST_TEXELS = 1 << 20;
	/** No edge: where no light could take a place from one of the 63. */
	static final double NO_EDGE = 1.0e6;
	/** The places the lighting pass has for lights chosen near the camera (ChosenLights.MAX_LIGHTS, less the carried light's). */
	static final int PLACES = 63;

	// ---- what a build is made from, and what it makes

	/** The lights gathered on the render thread for one build, and what they were gathered by. */
	static final class Input {
		/** {@link #NUMBERS} numbers a lamp. */
		final double[] lamps;
		/** For each lamp, which of the added lights it is (TerrainRenderer.setAddedLights), or -1. */
		final int[] added;
		final int count;
		/** The added lights' list it was gathered from, how many it held, and which of its versions (by place). */
		final double[] addedFrom;
		final int addedCount, addedGeneration;
		/** For each added light, the light level of the light-giving block it stands at, 0 for none. */
		final float[] pairs;
		/** The same for every gathering of the same lights, in whatever order they come: what a build depends on. */
		final long signature;

		Input(double[] lamps, int[] added, int count, double[] addedFrom, int addedGeneration, float[] pairs, long signature) {
			this.lamps = lamps;
			this.added = added;
			this.count = count;
			this.addedFrom = addedFrom;
			this.addedCount = addedFrom.length / AddedLights.NUMBERS;
			this.addedGeneration = addedGeneration;
			this.pairs = pairs;
			this.signature = signature;
		}
	}

	/** A finished grid, ready to be sent; made on the build thread and only read afterwards. */
	static final class Built {
		final Input input;
		final int count;
		/** The lamps' texture: two texels a lamp ({@link #TEXELS_WIDE} wide, {@link #lampRows} high). Patched by the render thread once taken. */
		final ByteBuffer lamps;
		final int lampRows;
		/** The grid's texture: bricks, then cells, then lists, as lib/lighting.glsl reads them. */
		final ByteBuffer grid;
		final int gridRows;
		final double cornerX, cornerY, cornerZ;
		final int bricksX, bricksY, bricksZ, cellsStart, listsStart;
		/** Each lamp's reach as built, for putting back what a mark took. */
		final float[] reach;
		/** Each added light's lamp, by its place in the added lights' list, or -1. */
		final int[] addedIds;
		/** Where each lamp is looked up by its place, reach and marks, and the next lamp with the same (exactly the same lights twice). */
		final Long2IntOpenHashMap keys;
		final int[] nextSame;
		/** The lists each lamp is in (their words), lamp i's from listsFrom[i] to listsFrom[i + 1] of listsOf. */
		final int[] listsFrom, listsOf;
		/** Bricks a lamp reaches, those with cells of their own, distinct lists, and how long it took. */
		final int bricksReached, bricksCelled, lists;
		final long buildNanos;

		Built(Input input, ByteBuffer lamps, int lampRows, ByteBuffer grid, int gridRows, double cornerX, double cornerY, double cornerZ, int bricksX, int bricksY,
			int bricksZ, int cellsStart, int listsStart, float[] reach, int[] addedIds, Long2IntOpenHashMap keys, int[] nextSame, int[] listsFrom, int[] listsOf,
			int bricksReached, int bricksCelled, int lists, long buildNanos) {
			this.listsFrom = listsFrom;
			this.listsOf = listsOf;
			this.input = input;
			this.count = input.count;
			this.lamps = lamps;
			this.lampRows = lampRows;
			this.grid = grid;
			this.gridRows = gridRows;
			this.cornerX = cornerX;
			this.cornerY = cornerY;
			this.cornerZ = cornerZ;
			this.bricksX = bricksX;
			this.bricksY = bricksY;
			this.bricksZ = bricksZ;
			this.cellsStart = cellsStart;
			this.listsStart = listsStart;
			this.reach = reach;
			this.addedIds = addedIds;
			this.keys = keys;
			this.nextSame = nextSame;
			this.bricksReached = bricksReached;
			this.bricksCelled = bricksCelled;
			this.lists = lists;
			this.buildNanos = buildNanos;
		}

		/**
		 * The lamp that is this light, not yet taken by {@code taken}, or -1: looked up by its place, reach and marks, and
		 * checked against what was gathered (two lights can share a key only by being the same light twice).
		 */
		int find(double x, double y, double z, double reach, double blue, java.util.function.IntPredicate taken) {
			int id = keys.get(key(x, y, z, reach, blue));
			for (; id >= 0; id = nextSame[id]) {
				int at = id * NUMBERS;
				double[] lamps = input.lamps;
				if (lamps[at] == x && lamps[at + 1] == y && lamps[at + 2] == z && lamps[at + 3] == reach && AddedLights.marks(lamps[at + 6]) == AddedLights.marks(blue)
					&& !taken.test(id))
					return id;
			}
			return -1;
		}
	}

	/** Lights gathered into growing arrays. */
	private static final class Gathering implements TerrainStreamer.LightVisitor {
		final double anchorX, anchorY, anchorZ, window;
		double[] lamps = new double[256 * NUMBERS];
		int[] added = new int[256];
		int count;
		/** Light-giving blocks by their block, and the most light any gives there: for the added lights' pairs. Null with no added lights. */
		final Long2IntOpenHashMap blocks;

		Gathering(double anchorX, double anchorY, double anchorZ, double window, boolean pairs) {
			this.anchorX = anchorX;
			this.anchorY = anchorY;
			this.anchorZ = anchorZ;
			this.window = window;
			this.blocks = pairs ? new Long2IntOpenHashMap() : null;
		}

		@Override
		public void accept(double x, double y, double z, float reach, float red, float green, float blue) {
			// (one of the terrain's that is an added light is no far lamp: TERRAIN_ADDED)
			if (AddedLights.isAdded(blue))
				return;
			light(x, y, z, reach, red, green, blue, 0, -1);
		}

		/** Takes a light if its light can reach within the window of where the lights are gathered for (as TerrainRenderer.candidate tests). */
		void light(double x, double y, double z, double reach, double red, double green, double blue, double pair, int addedIndex) {
			double ax = x - anchorX, ay = y - anchorY, az = z - anchorZ;
			if (Math.sqrt(ax * ax + ay * ay + az * az) - reach >= window)
				return;
			if (blocks != null && addedIndex < 0)
				blocks.mergeInt(blockKey(x, y, z), (int) Math.round(reach), Math::max);
			if (count == added.length) {
				lamps = Arrays.copyOf(lamps, lamps.length * 2);
				added = Arrays.copyOf(added, added.length * 2);
			}
			int at = count * NUMBERS;
			lamps[at] = x;
			lamps[at + 1] = y;
			lamps[at + 2] = z;
			lamps[at + 3] = reach;
			lamps[at + 4] = red;
			lamps[at + 5] = green;
			lamps[at + 6] = blue;
			lamps[at + 7] = pair;
			added[count++] = addedIndex;
		}
	}

	/**
	 * Gathers, on the render thread, every light whose light can reach within the distance and {@link #MARGIN} of a place:
	 * the terrain's, the extra lights and the added lights (not creatures': see the class). For each added light, the most
	 * light any light-giving block gives in the 27 blocks round it.
	 */
	static Input gather(TerrainStreamer terrain, double[] extra, double[] added, int addedGeneration, double x, double y, double z, double distance) {
		Gathering gathering = new Gathering(x, y, z, distance + MARGIN, added.length > 0);
		terrain.forEachLightNear(x, y, z, distance + MARGIN, gathering);
		for (int i = 0; i + 7 <= extra.length; i += 7)
			gathering.light(extra[i], extra[i + 1], extra[i + 2], extra[i + 3], extra[i + 4], extra[i + 5], extra[i + 6], 0, -1);
		int addedCount = added.length / AddedLights.NUMBERS;
		float[] pairs = new float[addedCount];
		for (int a = 0; a < addedCount; a++) {
			int at = a * AddedLights.NUMBERS;
			int most = 0;
			int bx = (int) Math.floor(added[at]), by = (int) Math.floor(added[at + 1]), bz = (int) Math.floor(added[at + 2]);
			for (int dz = -1; dz <= 1; dz++)
				for (int dy = -1; dy <= 1; dy++)
					for (int dx = -1; dx <= 1; dx++)
						most = Math.max(most, gathering.blocks.getOrDefault(blockKey(bx + dx, by + dy, bz + dz), 0));
			pairs[a] = most;
			gathering.light(added[at], added[at + 1], added[at + 2], added[at + 3], added[at + 4], added[at + 5], added[at + 6], most, a);
		}
		// what a build depends on, in no order: each lamp's place, reach, marks and pair, and for the terrain's and the extra
		// lights their colour too (an added light's colour is put in place without building again: it flickers)
		long signature = gathering.count * 0x9E3779B97F4A7C15L;
		for (int i = 0; i < gathering.count; i++) {
			int at = i * NUMBERS;
			double[] l = gathering.lamps;
			long one = key(l[at], l[at + 1], l[at + 2], l[at + 3], l[at + 6]) ^ Double.doubleToLongBits(l[at + 7]) * 0xC2B2AE3D27D4EB4FL;
			if (gathering.added[i] < 0)
				one ^= mix(Double.doubleToLongBits(l[at + 4]) * 31 + Double.doubleToLongBits(l[at + 5]) * 17 + Double.doubleToLongBits(l[at + 6]));
			signature += mix(one);
		}
		return new Input(gathering.lamps, gathering.added, gathering.count, added, addedGeneration, pairs, signature);
	}

	/** A block's place as one number (as the game packs one: 26 bits east, 26 south, 12 up). */
	static long blockKey(double x, double y, double z) {
		return blockKey((int) Math.floor(x), (int) Math.floor(y), (int) Math.floor(z));
	}

	static long blockKey(int x, int y, int z) {
		return ((long) (x & 0x3FFFFFF) << 38) | ((long) (z & 0x3FFFFFF) << 12) | (y & 0xFFF);
	}

	/** A light looked up by its place, reach and marks (not its colour, which may change while it stays the same light). */
	static long key(double x, double y, double z, double reach, double blue) {
		long h = mix(Double.doubleToLongBits(x));
		h = mix(h ^ Double.doubleToLongBits(y));
		h = mix(h ^ Double.doubleToLongBits(z));
		h = mix(h ^ Double.doubleToLongBits(reach));
		return mix(h ^ AddedLights.marks(blue));
	}

	private static long mix(long h) {
		h ^= h >>> 33;
		h *= 0xFF51AFD7ED558CCDL;
		h ^= h >>> 33;
		h *= 0xC4CEB9FE1A85EC53L;
		return h ^ h >>> 33;
	}

	/** Builds the grid from what was gathered: on the build thread, touching nothing else. */
	static Built build(Input input) {
		long began = System.nanoTime();
		int count = input.count;
		double[] l = input.lamps;
		// the lamps first: two texels each, the place from the grid's corner and the reach, then the colour and the pair
		double minX = Double.POSITIVE_INFINITY, minY = Double.POSITIVE_INFINITY, minZ = Double.POSITIVE_INFINITY;
		double maxX = Double.NEGATIVE_INFINITY, maxY = Double.NEGATIVE_INFINITY, maxZ = Double.NEGATIVE_INFINITY;
		for (int i = 0; i < count; i++) {
			int at = i * NUMBERS;
			double r = Math.min(l[at + 3], MOST_REACH_LISTED);
			minX = Math.min(minX, l[at] - r);
			minY = Math.min(minY, l[at + 1] - r);
			minZ = Math.min(minZ, l[at + 2] - r);
			maxX = Math.max(maxX, l[at] + r);
			maxY = Math.max(maxY, l[at + 1] + r);
			maxZ = Math.max(maxZ, l[at + 2] + r);
		}
		double cornerX = count == 0 ? 0 : Math.floor(minX / BRICK) * BRICK, cornerY = count == 0 ? 0 : Math.floor(minY / BRICK) * BRICK,
			cornerZ = count == 0 ? 0 : Math.floor(minZ / BRICK) * BRICK;
		int bricksX = count == 0 ? 0 : (int) Math.floor((maxX - cornerX) / BRICK) + 1, bricksY = count == 0 ? 0 : (int) Math.floor((maxY - cornerY) / BRICK) + 1,
			bricksZ = count == 0 ? 0 : (int) Math.floor((maxZ - cornerZ) / BRICK) + 1;
		int lampRows = rows(count * 2);
		ByteBuffer lamps = ByteBuffer.allocateDirect(TEXELS_WIDE * lampRows * 16).order(ByteOrder.nativeOrder());
		float[] reach = new float[count];
		int[] addedIds = new int[input.addedCount];
		Arrays.fill(addedIds, -1);
		Long2IntOpenHashMap keys = new Long2IntOpenHashMap(Math.max(16, count));
		keys.defaultReturnValue(-1);
		int[] nextSame = new int[count];
		for (int i = 0; i < count; i++) {
			int at = i * NUMBERS, to = i * 32;
			reach[i] = (float) l[at + 3];
			lamps.putFloat(to, (float) (l[at] - cornerX)).putFloat(to + 4, (float) (l[at + 1] - cornerY)).putFloat(to + 8, (float) (l[at + 2] - cornerZ))
				.putFloat(to + 12, reach[i]);
			lamps.putFloat(to + 16, (float) l[at + 4]).putFloat(to + 20, (float) l[at + 5]).putFloat(to + 24, (float) l[at + 6]).putFloat(to + 28, (float) l[at + 7]);
			int added = input.added[i];
			if (added >= 0) {
				addedIds[added] = i;
				nextSame[i] = -1;
			} else {
				long key = key(l[at], l[at + 1], l[at + 2], l[at + 3], l[at + 6]);
				nextSame[i] = keys.get(key);
				keys.put(key, i);
			}
		}

		// Which lamps reach each brick: counted, then listed (a lamp reaches a brick its sphere of reach comes into).
		int brickCount = bricksX * bricksY * bricksZ;
		int[] reached = new int[brickCount + 1];
		for (int pass = 0; pass < 2; pass++) {
			int[] filled = pass == 1 ? new int[brickCount] : null;
			int[] list = pass == 1 ? new int[reached[brickCount]] : null;
			for (int i = 0; i < count; i++) {
				int at = i * NUMBERS;
				double x = l[at] - cornerX, y = l[at + 1] - cornerY, z = l[at + 2] - cornerZ, r = Math.min(l[at + 3], MOST_REACH_LISTED);
				int fromX = Math.max(0, (int) Math.floor((x - r) / BRICK)), toX = Math.min(bricksX - 1, (int) Math.floor((x + r) / BRICK));
				int fromY = Math.max(0, (int) Math.floor((y - r) / BRICK)), toY = Math.min(bricksY - 1, (int) Math.floor((y + r) / BRICK));
				int fromZ = Math.max(0, (int) Math.floor((z - r) / BRICK)), toZ = Math.min(bricksZ - 1, (int) Math.floor((z + r) / BRICK));
				for (int bz = fromZ; bz <= toZ; bz++)
					for (int by = fromY; by <= toY; by++)
						for (int bx = fromX; bx <= toX; bx++) {
							if (nearest(x, y, z, bx * BRICK, by * BRICK, bz * BRICK, BRICK) >= r * r)
								continue;
							int brick = (bz * bricksY + by) * bricksX + bx;
							if (pass == 0)
								reached[brick + 1]++;
							else
								list[reached[brick] + filled[brick]++] = i;
						}
			}
			if (pass == 0)
				for (int b = 0; b < brickCount; b++)
					reached[b + 1] += reached[b];
			else
				return finish(input, began, lamps, lampRows, cornerX, cornerY, cornerZ, bricksX, bricksY, bricksZ, reach, addedIds, keys, nextSame, reached, list);
		}
		throw new AssertionError();
	}

	/** The squared distance from a point to the nearest point of a cube with this corner and side. */
	private static double nearest(double x, double y, double z, double cornerX, double cornerY, double cornerZ, double side) {
		double dx = Math.max(Math.max(cornerX - x, x - (cornerX + side)), 0), dy = Math.max(Math.max(cornerY - y, y - (cornerY + side)), 0),
			dz = Math.max(Math.max(cornerZ - z, z - (cornerZ + side)), 0);
		return dx * dx + dy * dy + dz * dz;
	}

	/** The lists, written once each: a brick with few enough lamps lists them all, a crowded one has cells. */
	private static Built finish(Input input, long began, ByteBuffer lamps, int lampRows, double cornerX, double cornerY, double cornerZ, int bricksX, int bricksY, int bricksZ,
		float[] reach, int[] addedIds, Long2IntOpenHashMap keys, int[] nextSame, int[] reached, int[] list) {
		double[] l = input.lamps;
		int brickCount = bricksX * bricksY * bricksZ;
		// each brick's word: 0 none, start * 16 + count + 1 for a brick listing its lamps, -(its cells' place + 1) for one with cells
		float[] brickWords = new float[brickCount];
		// the cells' words (start * 16 + count, 0 for none), 64 to a brick with cells; the lists, four ids to a texel
		IntList cellWords = new IntList(), listFloats = new IntList(), listWords = new IntList();
		// lists already written, by what they hold: one list for every cell or brick that lists the same lamps
		Long2IntOpenHashMap written = new Long2IntOpenHashMap();
		written.defaultReturnValue(-1);
		int[] chosen = new int[CELL_LAMPS];
		float[] scores = new float[CELL_LAMPS];
		int reachedBricks = 0, celled = 0;
		for (int brick = 0; brick < brickCount; brick++) {
			int from = reached[brick], many = reached[brick + 1] - from;
			if (many == 0)
				continue;
			reachedBricks++;
			if (many <= CELL_LAMPS) {
				// (the lamps were listed in their own order, which is the order a list is kept in)
				brickWords[brick] = list(list, from, many, listFloats, written, listWords) + 1;
				continue;
			}
			int slot = celled++;
			brickWords[brick] = -(slot + 1);
			int bx = brick % bricksX, by = brick / bricksX % bricksY, bz = brick / (bricksX * bricksY);
			for (int cell = 0; cell < 64; cell++) {
				int cx = bx * BRICK_CELLS + (cell & 3), cy = by * BRICK_CELLS + (cell >> 2 & 3), cz = bz * BRICK_CELLS + (cell >> 4);
				// the cell's strongest lamps, as the 63's grid scores them: how near the lamp comes to the cell, over its reach
				int found = 0;
				for (int k = 0; k < many; k++) {
					int lamp = list[from + k], at = lamp * NUMBERS;
					double r = Math.min(l[at + 3], MOST_REACH_LISTED);
					double away2 = nearest(l[at] - cornerX, l[at + 1] - cornerY, l[at + 2] - cornerZ, cx * CELL, cy * CELL, cz * CELL, CELL);
					if (away2 >= r * r)
						continue;
					float score = (float) (1 - Math.sqrt(away2) / l[at + 3]);
					if (found < CELL_LAMPS) {
						chosen[found] = lamp;
						scores[found++] = score;
						continue;
					}
					int weakest = 0;
					for (int s = 1; s < CELL_LAMPS; s++)
						if (scores[s] < scores[weakest])
							weakest = s;
					if (score > scores[weakest]) {
						chosen[weakest] = lamp;
						scores[weakest] = score;
					}
				}
				Arrays.sort(chosen, 0, found);
				cellWords.add(found == 0 ? 0 : list(chosen, 0, found, listFloats, written, listWords));
			}
		}
		int brickTexels = (brickCount + 3) / 4, cellsStart = brickTexels, cellTexels = (cellWords.size + 3) / 4, listsStart = cellsStart + cellTexels;
		int listTexels = listFloats.size / 4;
		if (listTexels >= MOST_LIST_TEXELS)
			return build(trimmed(input));
		int gridRows = rows(listsStart + listTexels);
		ByteBuffer grid = ByteBuffer.allocateDirect(TEXELS_WIDE * gridRows * 16).order(ByteOrder.nativeOrder());
		for (int b = 0; b < brickCount; b++)
			grid.putFloat(b * 4, brickWords[b]);
		for (int c = 0; c < cellWords.size; c++)
			grid.putFloat((cellsStart * 4 + c) * 4, cellWords.items[c]);
		for (int f = 0; f < listFloats.size; f++)
			grid.putFloat((listsStart * 4 + f) * 4, listFloats.items[f]);
		// which lists each lamp is in, for sorting them again when it changes kind: counted, then listed
		int[] listsFrom = new int[input.count + 1];
		for (int w = 0; w < listWords.size; w++) {
			int start = listWords.items[w] >> 4, slots = listWords.items[w] & 15;
			for (int k = 0; k < slots - 1; k++)
				listsFrom[listFloats.items[start * 4 + k]]++;
		}
		for (int i = 0; i < input.count; i++)
			listsFrom[i + 1] += listsFrom[i];
		int[] listsOf = new int[listsFrom[input.count]], filled = new int[input.count];
		for (int w = 0; w < listWords.size; w++) {
			int start = listWords.items[w] >> 4, slots = listWords.items[w] & 15;
			for (int k = 0; k < slots - 1; k++) {
				int lamp = listFloats.items[start * 4 + k] - 1;
				listsOf[listsFrom[lamp] + filled[lamp]++] = listWords.items[w];
			}
		}
		return new Built(input, lamps, lampRows, grid, gridRows, cornerX, cornerY, cornerZ, bricksX, bricksY, bricksZ, cellsStart, listsStart, reach, addedIds, keys, nextSame,
			listsFrom, listsOf, reachedBricks, celled, written.size(), System.nanoTime() - began);
	}

	/**
	 * Where a list of these lamps is among the lists, times 16, plus how many it holds: the list already written that holds
	 * the same, or a new one (one more than each lamp's number, four to a texel, the last texel filled out with noughts).
	 */
	private static int list(int[] ids, int from, int many, IntList lists, Long2IntOpenHashMap written, IntList words) {
		long hash = many;
		for (int k = 0; k < many; k++)
			hash = mix(hash * 31 + ids[from + k]);
		for (long probe = hash;; probe = mix(probe + 1)) {
			int word = written.get(probe);
			if (word < 0) {
				// (a place more than it has lamps, for the nought that parts the far lamps from the 63 once they are marked: sortList)
				int start = lists.size / 4;
				for (int k = 0; k < many; k++)
					lists.add(ids[from + k] + 1);
				lists.add(0);
				while (lists.size % 4 != 0)
					lists.add(0);
				word = start * 16 + many + 1;
				written.put(probe, word);
				words.add(word);
				return word;
			}
			// (another list under the same hash is the same only if it holds the same lamps, as many of them)
			if ((word & 15) == many + 1) {
				boolean same = true;
				for (int k = 0; k < many && same; k++)
					same = lists.items[(word >> 4) * 4 + k] == ids[from + k] + 1;
				if (same)
					return word;
			}
		}
	}

	/** Too many lists for the floats that point at them (never for the game's worlds): the nearest three quarters of the lamps. */
	private static Input trimmed(Input input) {
		int keep = input.count * 3 / 4;
		Integer[] order = new Integer[input.count];
		for (int i = 0; i < order.length; i++)
			order[i] = i;
		double[] l = input.lamps;
		// (by distance from the middle of what was gathered, which is the camera's place then)
		double cx = 0, cy = 0, cz = 0;
		for (int i = 0; i < input.count; i++) {
			cx += l[i * NUMBERS] / input.count;
			cy += l[i * NUMBERS + 1] / input.count;
			cz += l[i * NUMBERS + 2] / input.count;
		}
		final double mx = cx, my = cy, mz = cz;
		Arrays.sort(order, (a, b) -> Double.compare(squared(l, a, mx, my, mz), squared(l, b, mx, my, mz)));
		double[] lamps = new double[keep * NUMBERS];
		int[] added = new int[keep];
		for (int k = 0; k < keep; k++) {
			System.arraycopy(l, order[k] * NUMBERS, lamps, k * NUMBERS, NUMBERS);
			added[k] = input.added[order[k]];
		}
		LOGGER.warn("Too many far lamps' lists for their grid: kept the nearest {} of {}", keep, input.count);
		return new Input(lamps, added, keep, input.addedFrom, input.addedGeneration, input.pairs, input.signature);
	}

	private static double squared(double[] l, int i, double x, double y, double z) {
		double dx = l[i * NUMBERS] - x, dy = l[i * NUMBERS + 1] - y, dz = l[i * NUMBERS + 2] - z;
		return dx * dx + dy * dy + dz * dz;
	}

	/** How many rows of {@link #TEXELS_WIDE} texels hold this many, at least one. */
	static int rows(int texels) {
		return Math.max(1, (texels + TEXELS_WIDE - 1) / TEXELS_WIDE);
	}

	/** A growing list of ints. */
	private static final class IntList {
		int[] items = new int[64];
		int size;

		void add(int value) {
			if (size == items.length)
				items = Arrays.copyOf(items, size * 2);
			items[size++] = value;
		}
	}

	/** Whether two lists of added lights hold the same lights in the same places: the same count, places, reaches, marks and ways. */
	static boolean samePlaces(double[] a, double[] b) {
		if (a.length != b.length)
			return false;
		for (int i = 0; i + AddedLights.NUMBERS <= a.length; i += AddedLights.NUMBERS)
			if (a[i] != b[i] || a[i + 1] != b[i + 1] || a[i + 2] != b[i + 2] || a[i + 3] != b[i + 3] || Math.floor(a[i + 4] / AddedLights.STEP) != Math.floor(b[i + 4] / AddedLights.STEP)
				|| Math.floor(a[i + 5] / AddedLights.STEP) != Math.floor(b[i + 5] / AddedLights.STEP) || AddedLights.marks(a[i + 6]) != AddedLights.marks(b[i + 6]))
				return false;
		return true;
	}

	// ---- the render thread's side

	/** The thread grids are built on, made when first wanted. */
	private static Executor worker;

	private static synchronized Executor worker() {
		if (worker == null)
			worker = Executors.newSingleThreadExecutor(task -> {
				Thread thread = new Thread(task, "Aetheris far lamps");
				thread.setDaemon(true);
				thread.setPriority(Thread.NORM_PRIORITY - 1);
				return thread;
			});
		return worker;
	}

	private final GfxDevice device;
	/** Where builds are run: the build thread, or in the tests at once. */
	private Executor executor;
	private boolean active, shown;
	private double distance;
	/** The grid the shaders read, and one being built. */
	private Built built;
	private CompletableFuture<Built> pending;
	/** What the last gathering was made by: the lights' version, the extra lights, the added lights' version, the distance, and where. */
	private int gatheredVersion;
	private double[] gatheredExtra;
	private int gatheredGeneration;
	private double gatheredDistance = Double.NaN, anchorX, anchorY, anchorZ;
	private int framesSinceGather;
	/** The added lights' pairs from the last gathering, and which version of the added lights they are of. */
	private float[] pairs = new float[0];
	private int pairsGeneration = Integer.MIN_VALUE;
	/** The built lamps' texture as the shaders are to have it (marks put in), and whether it has changed since it was sent. */
	private ByteBuffer lampBytes;
	private boolean lampsDirty;
	/**
	 * Which rows of the grid have lists sorted again since it was sent (only those are sent again), and whether any have;
	 * and whether a lamp was marked before, for finding which have changed kind.
	 */
	private boolean[] gridDirtyRows = new boolean[0];
	private boolean gridDirty;
	private boolean[] wasMarked = new boolean[0];
	private GpuTexture gridTexture, lampTexture;
	/**
	 * A finished grid on its way in (the owner, 2026-12-04: hitches as chunks load; sending a new grid whole took up to 8 ms
	 * of a frame): sent into the second grid texture {@link #SLICE_ROWS} rows a frame, how many sent so far, and once it is
	 * all there the two grid textures swap and it is taken. So no frame sends more than a slice of it, and a texture the GPU
	 * may still be reading is never written while the new grid goes in.
	 */
	private Built incoming;
	private int incomingSent;
	private GpuTexture backGrid;
	private TextureBinding gridBinding, lampBinding;
	/** The lamps whose reach is marked (negative: one of the 63; nought: left out for now), to be put back. */
	private int[] marked = new int[64];
	private int markedCount;
	/** The added lights whose colours are in lampBytes. */
	private double[] coloursFrom;
	/** The choice of the 63 last marked, by its count, and the added lights' version marked by. */
	private int chosenMarked = Integer.MIN_VALUE, generationMarked = Integer.MIN_VALUE;
	/** Which added lights are lit as far lamps (for Veil: compat.veil.VeilLights leaves the engine's lights out of its own drawing). */
	private boolean[] addedFar = new boolean[0];
	/** For each of the 63, the light level of the block it stands at, for the far rule's share of an added light being handed over. */
	private final float[] nearPairs = new float[64];
	/**
	 * In place of an added light's number, for one of the terrain's own lights that is an added light: the light a block
	 * casts whose texture has glowing parts (integration.terrain.TextureLights). The game's light levels know nothing of
	 * it, so far off, where a lamp is lit by those levels, there is nothing to stop it going through walls: it is no far
	 * lamp at all, and is drawn only as one of the 63.
	 */
	static final int TERRAIN_ADDED = -2;
	/**
	 * The pair such a light is given: more than any game light, so that the share of it handed over to the far rule near
	 * the edge of the 63 (lib/lighting.glsl) comes to nothing. It fades out there, where a far lamp would take over.
	 */
	static final float TERRAIN_ADDED_PAIR = 40;
	/**
	 * For each of the 63, how far it is still handed over for having just been given its place (1 new, falling to nought
	 * over FADE_IN_SECONDS), how many of them there are, and each one's by the light it is (its key, or for an added light
	 * its place in the list) from the last choosing, to carry over to the next; and when the last frame was.
	 */
	private final float[] nearFade = new float[64];
	private final long[] nearKeys = new long[64];
	private int nearFaded;
	/** The clock the fading goes by (the tests' own). */
	private java.util.function.LongSupplier clock = System::nanoTime;
	private final it.unimi.dsi.fastutil.longs.Long2FloatOpenHashMap fadeOf = new it.unimi.dsi.fastutil.longs.Long2FloatOpenHashMap();
	private long lastFrameNanos;
	/** The edge of the 63 where lights in view were left without a place ({@link #NO_EDGE} for none), and within how far every light has one. */
	private double edge = NO_EDGE, allNear;
	private double chosenX, chosenY, chosenZ;
	private double lightRange;
	/** For the report: far lamps within the distance, builds begun, and when the grid was last taken and how long it took to build. */
	private int farInRange, builds;
	private long takenAt;
	private double lastBuildMillis;

	FarLamps(GfxDevice device) {
		this.device = device;
	}

	/** Builds on another executor (the tests' runs them at once). */
	void setExecutor(Executor executor) {
		this.executor = executor;
	}

	/** Fades by another clock (the tests'), in nanoseconds. */
	void setClock(java.util.function.LongSupplier clock) {
		this.clock = clock;
	}

	/**
	 * Keeps the far lamps up to date for a frame, after the 63 have been chosen (ChosenLights.choose). Does nothing
	 * while nothing has changed.
	 *
	 * @param wanted     whether there are far lamps at all (Light Sources and the engine's lighting on, the setting above
	 *                   LIGHT_RANGE, no prop aetheris.farLampsOff)
	 * @param chosen     goes up each time the 63 are chosen again
	 * @param candidates the lights chosen among, nine numbers each as TerrainRenderer.candidate keeps them (distance first,
	 *                   and last which added light it is), the first {@code nearCount} of them those given places
	 * @param byView     whether the 63 were chosen by the view ({@code inView}), lights in view first
	 * @param chosenX    where the 63 were chosen for
	 */
	void frame(boolean wanted, double distance, double lightRange, TerrainStreamer terrain, double[] extra, double[] added, int addedGeneration, int chosen,
		double[][] candidates, int candidateCount, int nearCount, boolean byView, LampsInView inView, double chosenX, double chosenY, double chosenZ, double cameraX,
		double cameraY, double cameraZ) {
		if (!wanted) {
			if (active || built != null || pending != null)
				off();
			return;
		}
		active = true;
		shown = Boolean.getBoolean("aetheris.farLampsShown");
		this.distance = distance;
		this.lightRange = lightRange;
		if (pending != null && pending.isDone())
			receive();
		framesSinceGather++;
		double ax = cameraX - anchorX, ay = cameraY - anchorY, az = cameraZ - anchorZ;
		boolean urgent = distance != gatheredDistance;
		boolean changed = urgent || terrain.lightsVersion() != gatheredVersion || extra != gatheredExtra || addedGeneration != gatheredGeneration
			|| ax * ax + ay * ay + az * az > MARGIN * MARGIN;
		if (changed && pending == null && (urgent || framesSinceGather >= GATHER_EVERY)) {
			com.comedymonkey.aetheris.diag.WholeFrame.enter(com.comedymonkey.aetheris.diag.WholeFrame.FAR_LAMPS_GATHER);
			Input input = gather(terrain, extra, added, addedGeneration, cameraX, cameraY, cameraZ, distance);
			com.comedymonkey.aetheris.diag.WholeFrame.leave(com.comedymonkey.aetheris.diag.WholeFrame.FAR_LAMPS_GATHER);
			gatheredVersion = terrain.lightsVersion();
			gatheredExtra = extra;
			gatheredGeneration = addedGeneration;
			gatheredDistance = distance;
			anchorX = cameraX;
			anchorY = cameraY;
			anchorZ = cameraZ;
			framesSinceGather = 0;
			pairs = input.pairs;
			pairsGeneration = addedGeneration;
			// the same lights as the grid already holds (the window moved over nothing new, or a section was meshed again
			// with the same lights): it stands. (Not where the added lights' list has another count: the grid holds them by
			// their places in it, which may all have moved up or down.)
			if (built == null || built.input.signature != input.signature || built.input.addedCount != input.addedCount) {
				builds++;
				pending = CompletableFuture.supplyAsync(() -> build(input), executor != null ? executor : worker());
				if (pending.isDone())
					receive();
			} else {
				generationMarked = Integer.MIN_VALUE;
			}
		}
		// a slice of the grid on its way in, and once it is all there, it is taken
		com.comedymonkey.aetheris.diag.WholeFrame.enter(com.comedymonkey.aetheris.diag.WholeFrame.FAR_LAMPS_UPLOAD);
		boolean taken = sendIncoming();
		com.comedymonkey.aetheris.diag.WholeFrame.leave(com.comedymonkey.aetheris.diag.WholeFrame.FAR_LAMPS_UPLOAD);
		// an added light's colour changed (a flicker, a lamp warming up): put in place, by its place in the list
		if (built != null && added != coloursFrom && sameAdded(added, addedGeneration)) {
			for (int a = 0; a < Math.min(added.length / AddedLights.NUMBERS, built.addedIds.length); a++) {
				int id = built.addedIds[a];
				if (id < 0)
					continue;
				int at = a * AddedLights.NUMBERS;
				lampBytes.putFloat(id * 32 + 16, (float) added[at + 4]).putFloat(id * 32 + 20, (float) added[at + 5]).putFloat(id * 32 + 24, (float) added[at + 6]);
			}
			coloursFrom = added;
			lampsDirty = true;
		}
		// the 63 that have only just been given their places go over to their rays (marked below, after this frame's fall)
		long now = clock.getAsLong();
		double seconds = lastFrameNanos == 0 ? 0 : (now - lastFrameNanos) / 1.0e9;
		lastFrameNanos = now;
		if (seconds > 0)
			for (int i = 0; i < nearFaded; i++)
				nearFade[i] = (float) Math.max(0, nearFade[i] - seconds / FADE_IN_SECONDS);
		if (taken || chosen != chosenMarked || addedGeneration != generationMarked) {
			com.comedymonkey.aetheris.diag.WholeFrame.enter(com.comedymonkey.aetheris.diag.WholeFrame.FAR_LAMPS_MARK);
			mark(added, addedGeneration, candidates, candidateCount, nearCount, byView, inView, chosenX, chosenY, chosenZ);
			com.comedymonkey.aetheris.diag.WholeFrame.leave(com.comedymonkey.aetheris.diag.WholeFrame.FAR_LAMPS_MARK);
			chosenMarked = chosen;
			generationMarked = addedGeneration;
		}
		com.comedymonkey.aetheris.diag.WholeFrame.enter(com.comedymonkey.aetheris.diag.WholeFrame.FAR_LAMPS_UPLOAD);
		if (gridDirty && gridTexture != null) {
			// (only the rows with lists sorted again: most choosings change a lamp or two, whose lists lie in a row or two)
			for (int row = 0; row < built.gridRows; row++) {
				if (!gridDirtyRows[row])
					continue;
				int to = row;
				while (to < built.gridRows && gridDirtyRows[to])
					gridDirtyRows[to++] = false;
				device.writeTextureRows(gridTexture, row, to - row, rows(built.grid, row, to));
				row = to;
			}
			gridDirty = false;
		}
		if (lampsDirty && lampTexture != null) {
			device.writeTextureRows(lampTexture, 0, built.lampRows, lampBytes.clear());
			lampsDirty = false;
		}
		com.comedymonkey.aetheris.diag.WholeFrame.leave(com.comedymonkey.aetheris.diag.WholeFrame.FAR_LAMPS_UPLOAD);
	}

	/**
	 * Sorts again every list a lamp is in: the far lamps (those unmarked) first, in their own order, then a nought, then the
	 * marked (the 63, and any left out for now). lib/lighting.glsl's farLampsLight stops at the nought where the 63's grid
	 * lists the 63, and goes on past it where it does not.
	 */
	private void sortLists(int lamp) {
		ByteBuffer grid = built.grid;
		int[] ids = sortScratch;
		for (int at = built.listsFrom[lamp]; at < built.listsFrom[lamp + 1]; at++) {
			int word = built.listsOf[at], first = (built.listsStart + (word >> 4)) * 4, slots = word & 15;
			int far = 0, marked = slots - 1;
			for (int k = 0; k < slots; k++) {
				int id = (int) grid.getFloat((first + k) * 4) - 1;
				if (id < 0)
					continue;
				if (lampBytes.getFloat(id * 32 + 12) > 0)
					ids[far++] = id;
				else
					ids[marked--] = id;
			}
			// (the marked were taken from the end; their own order back)
			for (int a = marked + 1, b = slots - 1; a < b; a++, b--) {
				int swap = ids[a];
				ids[a] = ids[b];
				ids[b] = swap;
			}
			for (int k = 0; k < slots; k++)
				grid.putFloat((first + k) * 4, k == far ? 0 : ids[k] + 1);
			// (the rows its texels lie in, to be sent again: four floats a texel)
			for (int row = (first >> 2) / TEXELS_WIDE, last = ((first + Math.max(slots, 1) - 1) >> 2) / TEXELS_WIDE; row <= last; row++)
				gridDirtyRows[row] = true;
		}
	}

	private final int[] sortScratch = new int[16];

	/** Whether the built grid's added lights are the list's by their places in it: the same version, or the same count (lights moved). */
	private boolean sameAdded(double[] added, int addedGeneration) {
		return built.input.addedGeneration == addedGeneration || built.input.addedCount == added.length / AddedLights.NUMBERS;
	}

	/** How many rows of a new grid are sent a frame: 512 KB (a row is 4096 texels of four floats). */
	static final int SLICE_ROWS = 8;

	/** A finished build has come: it is on its way in from now ({@link #sendIncoming}), in place of any still on its way. */
	private void receive() {
		Built next;
		try {
			next = pending.join();
		} catch (CompletionException e) {
			LOGGER.warn("The far lamps' grid could not be built ({}); the last one stands", String.valueOf(e.getCause()));
			pending = null;
			return;
		}
		pending = null;
		incoming = next;
		incomingSent = 0;
		backGrid = roomy(backGrid, next.gridRows, "far lamps' grid");
	}

	/**
	 * Sends the next slice of the grid on its way in; once it is all there, the grid textures swap and the build is taken.
	 * Whether a build was taken.
	 */
	private boolean sendIncoming() {
		if (incoming == null)
			return false;
		int rows = Math.min(SLICE_ROWS, incoming.gridRows - incomingSent);
		if (rows > 0) {
			device.writeTextureRows(backGrid, incomingSent, rows, rows(incoming.grid, incomingSent, incomingSent + rows));
			incomingSent += rows;
		}
		if (incomingSent < incoming.gridRows)
			return false;
		GpuTexture shown = gridTexture;
		gridTexture = backGrid;
		backGrid = shown;
		gridBinding = null;
		Built next = incoming;
		incoming = null;
		lampTexture = roomy(lampTexture, next.lampRows, "far lamps");
		lampBinding = null;
		built = next;
		lampBytes = next.lamps;
		markedCount = 0;
		coloursFrom = next.input.addedFrom;
		// (its grid is sent already; its lamps are sent once marked, this frame, and the rows of any lists sorted again)
		gridDirtyRows = new boolean[next.gridRows];
		gridDirty = false;
		lampsDirty = true;
		takenAt = System.nanoTime();
		lastBuildMillis = next.buildNanos / 1.0e6;
		return true;
	}

	/**
	 * A texture of at least {@code rows} rows: {@code texture} if it has them and is not more than twice as many again,
	 * otherwise a new one with a quarter more to spare, so that a grid a little larger than the last is sent into the same
	 * texture rather than one made for it (making and dropping one each build was part of the hitches).
	 */
	private GpuTexture roomy(GpuTexture texture, int rows, String label) {
		if (texture != null && texture.height() >= rows && texture.height() <= rows * 2 + 16)
			return texture;
		if (texture != null)
			texture.close();
		return device.createTexture(TextureDesc.of(label, TEXELS_WIDE, rows + rows / 4 + 4, TextureFormat.RGBA32F, MemoryCategory.FRAME));
	}

	/** Rows {@code from} to {@code to} of a grid or lamps' bytes, as a buffer of their own. */
	private static ByteBuffer rows(ByteBuffer bytes, int from, int to) {
		return bytes.duplicate().limit(to * TEXELS_WIDE * 16).position(from * TEXELS_WIDE * 16).slice();
	}

	/**
	 * Marks the 63 in the grid's lamps (their reach negative, so the shaders leave them to the near rule where the 63's grid
	 * lists them), and works out the edge and the reach the shaders hand over and skip by, the 63's pairs, and which added
	 * lights the engine lights as far lamps.
	 */
	private void mark(double[] added, int addedGeneration, double[][] candidates, int candidateCount, int nearCount, boolean byView, LampsInView inView, double chosenX,
		double chosenY, double chosenZ) {
		this.chosenX = chosenX;
		this.chosenY = chosenY;
		this.chosenZ = chosenZ;
		// Each of the 63 keeps how far it is still coming in from the last choosing, by the light it is; one new among them
		// comes in lit as a far lamp (1) and goes over to its rays over FADE_IN_SECONDS (frame).
		fadeOf.clear();
		for (int i = 0; i < nearFaded; i++)
			fadeOf.put(nearKeys[i], nearFade[i]);
		nearFaded = Math.min(nearCount, PLACES);
		Arrays.fill(nearPairs, 0);
		for (int i = 0; i < nearFaded; i++) {
			double[] one = candidates[i];
			int a = (int) one[8];
			nearKeys[i] = a >= 0 ? mix(0x5DEECE66DL + a) : key(one[1], one[2], one[3], one[4], one[7]);
			nearFade[i] = fadeOf.containsKey(nearKeys[i]) ? fadeOf.get(nearKeys[i]) : 1;
			if (a >= 0 && pairsGeneration == addedGeneration && a < pairs.length)
				nearPairs[i] = pairs[a];
			if (a == TERRAIN_ADDED)
				nearPairs[i] = TERRAIN_ADDED_PAIR;
		}
		for (int i = nearFaded; i < nearFade.length; i++)
			nearFade[i] = 0;
		// Within allNear of where they were chosen every light that can reach a place on the screen has a place itself: a
		// light reaching a place that near came within LIGHT_RANGE beyond its reach, and the lights left without one were all
		// farther. (Where the 63 were chosen by the view, a light left without one for lying out of it reaches no place on the
		// screen at all, the view being within the one they were chosen by until they are chosen again: it is not counted.
		// In a street of more lamps than places those are the lamps behind the camera, which would otherwise bring this to
		// nought.)
		allNear = lightRange;
		for (int i = nearCount; i < candidateCount; i++) {
			double[] one = candidates[i];
			if (!byView || inView.holds(one[1] - chosenX, one[2] - chosenY, one[3] - chosenZ, one[4]))
				allNear = Math.min(allNear, one[0] - one[4]);
		}
		allNear = Math.max(allNear, 0);
		// The lights that could take a place from one of the 63 by the time they are chosen again: those in reach left
		// without one, and those not yet in reach that will be once the camera has gone two blocks more. Where there are more
		// of them and the 63 together than places, the edge the 63 are handed over at is the nearest of those in view (by
		// view only where the 63 were chosen by it, as they are then taken in view first); otherwise a light leaves the 63
		// only by going beyond LIGHT_RANGE past its reach, and there is no edge but that.
		int threats = candidateCount - nearCount;
		double nearest = NO_EDGE;
		for (int i = nearCount; i < candidateCount; i++) {
			double[] one = candidates[i];
			if (!byView || inView.holds(one[1] - chosenX, one[2] - chosenY, one[3] - chosenZ, one[4]))
				nearest = Math.min(nearest, one[0]);
		}
		int addedCount = added.length / AddedLights.NUMBERS;
		if (addedFar.length != addedCount)
			addedFar = new boolean[addedCount];
		else
			Arrays.fill(addedFar, false);
		farInRange = 0;
		if (built != null) {
			// (what was marked before, to find the lamps that change kind)
			if (wasMarked.length < built.count)
				wasMarked = new boolean[built.count];
			for (int k = 0; k < markedCount; k++) {
				wasMarked[marked[k]] = true;
				lampBytes.putFloat(marked[k] * 32 + 12, built.reach[marked[k]]);
			}
			int before = markedCount;
			int[] beforeIds = before == 0 ? new int[0] : Arrays.copyOf(marked, before);
			markedCount = 0;
			boolean sameAdded = sameAdded(added, addedGeneration);
			// (another list of added lights than the grid was built from, not the same lights moved: the grid's are left out
			// until it is built again, so that none is lit twice)
			if (!sameAdded)
				for (int a = 0; a < built.addedIds.length; a++)
					if (built.addedIds[a] >= 0)
						mark(built.addedIds[a], 0);
			for (int i = 0; i < nearCount; i++) {
				double[] one = candidates[i];
				int a = (int) one[8];
				int id = a >= 0 ? (sameAdded && a < built.addedIds.length ? built.addedIds[a] : -1)
					: built.find(one[1], one[2], one[3], one[4], one[7], lamp -> lampBytes.getFloat(lamp * 32 + 12) <= 0);
				if (id >= 0 && lampBytes.getFloat(id * 32 + 12) > 0)
					mark(id, -built.reach[id]);
			}
			// The lamps that have changed kind have the lists they are in sorted again: the far lamps first, then a nought,
			// then the 63 (and those left out), so that where the 63's grid lists them the shaders stop at the nought and
			// read no lamp of the 63 at all. Most choosings change no lamp's kind, and then nothing is sent.
			boolean changed = false;
			for (int k = 0; k < markedCount; k++)
				if (!wasMarked[marked[k]]) {
					sortLists(marked[k]);
					changed = true;
				}
			for (int k = 0; k < before; k++) {
				int id = beforeIds[k];
				wasMarked[id] = false;
				if (lampBytes.getFloat(id * 32 + 12) > 0) {
					sortLists(id);
					changed = true;
				}
			}
			if (changed) {
				gridDirty = true;
				lampsDirty = true;
			}
			double[] l = built.input.lamps;
			for (int id = 0; id < built.count; id++) {
				if (lampBytes.getFloat(id * 32 + 12) <= 0)
					continue;
				int at = id * NUMBERS;
				double dx = l[at] - chosenX, dy = l[at + 1] - chosenY, dz = l[at + 2] - chosenZ;
				double away = Math.sqrt(dx * dx + dy * dy + dz * dz), beyond = away - l[at + 3];
				if (beyond >= lightRange && beyond < lightRange + JOINING) {
					threats++;
					if (!byView || inView.holds(dx, dy, dz, l[at + 3]))
						nearest = Math.min(nearest, away);
				}
				if (away >= distance)
					continue;
				farInRange++;
				int a = built.input.added[id];
				if (a >= 0 && a < addedCount)
					addedFar[a] = true;
			}
		}
		edge = nearCount + threats > PLACES ? nearest : NO_EDGE;
	}

	private void mark(int id, float reach) {
		if (markedCount == marked.length)
			marked = Arrays.copyOf(marked, markedCount * 2);
		marked[markedCount++] = id;
		lampBytes.putFloat(id * 32 + 12, reach);
	}

	/** Gives up the far lamps: nothing is drawn with them and their textures are freed. */
	private void off() {
		active = false;
		built = null;
		// (a build under way is left to finish, and forgotten)
		pending = null;
		lampBytes = null;
		markedCount = 0;
		gatheredDistance = Double.NaN;
		chosenMarked = generationMarked = Integer.MIN_VALUE;
		coloursFrom = null;
		addedFar = new boolean[0];
		farInRange = 0;
		nearFaded = 0;
		Arrays.fill(nearFade, 0);
		lastFrameNanos = 0;
		closeTextures();
	}

	private void closeTextures() {
		if (gridTexture != null)
			gridTexture.close();
		if (lampTexture != null)
			lampTexture.close();
		if (backGrid != null)
			backGrid.close();
		gridTexture = lampTexture = backGrid = null;
		gridBinding = lampBinding = null;
		incoming = null;
	}

	/** Whether the shaders have a grid to read this frame. */
	boolean gridShown() {
		return active && built != null && built.count > 0 && gridTexture != null && lampTexture != null;
	}

	/**
	 * Writes the far lamps' numbers into the frame's uniform block at {@code at} (lib/terrain_frame.glsl: uFarLamps, uFarGrid,
	 * uFarShape, uFarGather, uLightPair), relative to the camera. All noughts while there are none: the shaders then do as
	 * they did before there were far lamps.
	 */
	void putUniforms(ByteBuffer into, int at, double cameraX, double cameraY, double cameraZ) {
		boolean grid = gridShown();
		into.putFloat(at, active ? (shown ? 2 : 1) : 0).putFloat(at + 4, active ? (float) lightRange : 0).putFloat(at + 8, active ? (float) edge : 0)
			.putFloat(at + 12, active ? (float) distance : 0);
		into.putFloat(at + 16, grid ? (float) (built.cornerX - cameraX) : 0).putFloat(at + 20, grid ? (float) (built.cornerY - cameraY) : 0)
			.putFloat(at + 24, grid ? (float) (built.cornerZ - cameraZ) : 0).putFloat(at + 28, grid ? built.cellsStart : 0);
		into.putFloat(at + 32, grid ? built.bricksX : 0).putFloat(at + 36, grid ? built.bricksY : 0).putFloat(at + 40, grid ? built.bricksZ : 0)
			.putFloat(at + 44, grid ? built.listsStart : 0);
		into.putFloat(at + 48, active ? (float) (chosenX - cameraX) : 0).putFloat(at + 52, active ? (float) (chosenY - cameraY) : 0)
			.putFloat(at + 56, active ? (float) (chosenZ - cameraZ) : 0).putFloat(at + 60, active ? (float) allNear : 0);
		for (int i = 0; i < 64; i++)
			into.putFloat(at + 64 + i * 4, active ? nearPairs[i] : 0).putFloat(at + 320 + i * 4, active ? nearFade[i] : 0);
	}

	/** The bytes {@link #putUniforms} writes. */
	static final int UNIFORM_BYTES = 64 + 2 * 64 * 4;

	/** Adds the far lamps' two textures to a pass's, at their units (TextureUnits.FAR_GRID_MAP and FAR_LAMP_MAP), while there is a grid to read. */
	void bind(List<TextureBinding> textures, GpuSampler sampler) {
		if (!gridShown())
			return;
		if (gridBinding == null || gridBinding.sampler() != sampler)
			gridBinding = new TextureBinding(TextureUnits.FAR_GRID_MAP, gridTexture, sampler);
		if (lampBinding == null || lampBinding.sampler() != sampler)
			lampBinding = new TextureBinding(TextureUnits.FAR_LAMP_MAP, lampTexture, sampler);
		textures.add(gridBinding);
		textures.add(lampBinding);
	}

	/** Whether an added light, by its place in the added lights' list, is lit by the engine as a far lamp. */
	boolean addedInUse(int index) {
		return index >= 0 && index < addedFar.length && addedFar[index];
	}

	/** How many far lamps are lit (within the distance and not among the 63). */
	int farInRange() {
		return farInRange;
	}

	/** How many grids have been begun since the start. */
	int builds() {
		return builds;
	}

	/** The grid the shaders read, or null. */
	Built built() {
		return built;
	}

	/** The grid's lamps as last sent, with the 63 marked: two texels a lamp. */
	ByteBuffer lampBytes() {
		return lampBytes;
	}

	/** Whether there are far lamps this frame. */
	boolean active() {
		return active;
	}

	/** The edge handed over at, and within how far no far lamp is lit, from where the 63 were chosen. */
	double edge() {
		return edge;
	}

	double allNear() {
		return allNear;
	}

	/** For the dev remote's report. */
	String describe() {
		if (!active)
			return "far: none (far lamps off: Lamp Distance 48, Light Sources off, or prop aetheris.farLampsOff)";
		Built grid = built;
		if (grid == null)
			return "far: none yet (their grid is being built)";
		double ago = (System.nanoTime() - takenAt) / 1.0e9;
		return String.format(java.util.Locale.ROOT,
			"far: %d (of %d lights in the far grid, within %.0f blocks; the 63 handed over at %s, none far within %.1f); far grid: %d bricks with lamps, %d with cells of their own, %d lists; last built %.1f s ago in %.1f ms, %d grids begun",
			farInRange, grid.count, distance, edge >= NO_EDGE ? String.format(java.util.Locale.ROOT, "%.0f blocks past their reach", lightRange)
				: String.format(java.util.Locale.ROOT, "%.1f blocks", edge), allNear, grid.bricksReached, grid.bricksCelled, grid.lists, ago, lastBuildMillis, builds);
	}

	@Override
	public void close() {
		pending = null;
		closeTextures();
	}
}
