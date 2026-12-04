package com.comedymonkey.aetheris.far.render;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

import com.comedymonkey.aetheris.far.FarTile;

/**
 * Turns a patch of far terrain, four tiles by four at one level of detail, into quads.
 * <p>
 * Every run of every column is a box. A box has a top unless another run sits on it, an underside where it hangs over a
 * gap, and sides wherever the column beside it is not solid at that height, in the run's own side colour. So a tree is
 * a crown standing clear of the ground on its trunk, a cliff shows the layers it is made of, and an overhang has an
 * underside. (The first far terrain kept only the top of each column and drew its sides down to the neighbour: every
 * tree was a pillar and every cliff a smear, and the owner called it melted.)
 * <p>
 * <b>Slopes at coarse levels.</b> A hillside whose steps are a block high becomes, in columns four blocks wide, a
 * staircase of steps four blocks high, and seen from the side the staircase is nearly all risers. A riser's colour was
 * at first that of whatever run it cut through, which under a block of grass is earth and then stone: every grassy
 * hill beyond the first level of detail was drawn as a grey cliff with grass on top (the owner's real world, 2026-11-29).
 * A riser that is there only because the columns are coarse is the hillside's surface seen from far off, and is
 * coloured as the surface is. So above level 0 the top of each column's ground, down to twice the column's width, has
 * its sides in the colour its top run shows from above; only what is deeper (a face more than twice as high as the
 * column is wide, which is steeper than about 63 degrees at this sampling: a cliff) shows what it is made of. At
 * level 0 nothing is changed: a block of grass shows its own side, as the game's terrain does.
 * <p>
 * <b>Columns with nothing in them.</b> Towards a column that has no runs there are no sides at all, whether its tile
 * has not arrived or has arrived with that column empty (a tile made from a chunk half known, or reduced from tiles of
 * which some were missing, has such columns, and nothing in a tile tells them from open sky). The record of a column
 * goes down to the bottom of the world, and a side drawn against nothing was a wall from the hilltop to bedrock round
 * every hole in what was known: the owner's real world was ringed with them. With no side, the ground simply stops
 * there until the rest comes, and the coarser patch under it shows meanwhile. The price: land that truly ends in
 * nothing (an island in a void) has no side there either. So in a dimension with only a void below (the End: the
 * {@code voidBelow} of {@link #mesh(FarTile[], boolean)}) a column of a tile that is there and empty is taken as empty,
 * and the land beside it has its side down to its real bottom; see below.
 * <p>
 * <b>Holes in the sea.</b> The rest does not always come. A coarser tile reduced while some of the tiles under it were
 * missing keeps their columns empty, and a server reduces its tiles from the chunks it has, which round the part of the
 * world anyone has visited is a scatter of chunks with ungenerated ones between. Nothing is drawn in such a column, and
 * through it the sky shows: on land among hills, but on the sea, an even dark plane, as pale flat oblongs, a chunk or a
 * few across, out to the horizon (the owner, 2026-12-03: "That's where the rendering stops"). So, with
 * {@code -Daetheris.seaEdgeFog} (on unless it is false, as the sky's part of it in sky/sky.frag), an empty column of a
 * tile that is there is given the sea's surface when the sea is what lies round it: looking from it east, west, north
 * and south over the grid, past any other empty columns, at least two of the four ways come to a column, and every
 * column they come to has water at its top, all at one height. It is given that water's run, which as the lowest run of
 * its column goes on down (so nothing beside it shows a side into it, and it is deep: no bed shows through it). Land and
 * the shore are left as they were, and a column of a tile that has not arrived is still left to the coarser patch under it.
 * <p>
 * The lowest run of a column is taken to go on down for ever when sides are worked out. Whatever recorded the column
 * may have stopped a few blocks under the surface, and a cliff higher than that would otherwise show a slot of sky
 * between the bottom of one column's record and the top of the next.
 * <p>
 * <b>A void below.</b> Not so in the End, where under the islands there is nothing, and its tiles keep every run down
 * to an island's underside. There every far island was drawn as its top and the steps across it alone, with no flank
 * and no underside: a flat slab with a ragged fringe hanging under it (the owner, 2026-12-04). With {@code voidBelow}
 * the lowest run ends where it ends, so each island has its underside, its sides go down to its real bottom (towards
 * empty columns of a tile that is there as well), and its curtains hang no lower than it does.
 * <p>
 * Faces that lie in one plane and look alike are merged into one quad, as far as their shading allows: a top face is
 * darker in the corners where taller columns stand beside it, and faces merge along a direction only if that shading
 * does not change along it.
 * <p>
 * A quad is sixteen bytes, read by the vertex shader straight from the buffer (far/quad.glsl, which must agree):
 * <pre>
 * word 0  bits 0-5 x, 6-11 z (in columns, within the patch), 12-24 y plus FarTile.Y_BIAS (in blocks), 25-27 face
 * word 1  bits 0-5 extent along the face's first direction less one (columns), 6-18 extent along its second (columns
 *         for a top or underside, blocks for a side), 19-26 shading of the four corners (two bits each, 3 for open),
 *         27 the side stands on ground, 28 the side ends under an overhang, 29 the quad is a curtain
 * word 2  bits 0-23 colour, 24-31 the material's flags (FarTile.MATERIAL_*)
 * word 3  bits 0-3 sky light, 4-7 block light, 8-11 light given off, 12-27 for water the colour of its bed (5-6-5)
 * </pre>
 * On water's top the four corners' two bits say how shallow the water is there instead (3 at the shore).
 * <p>
 * <b>Curtains.</b> Far terrain is left out, chunk by chunk, wherever the game's own terrain is drawn, and that leaves
 * it cut open along the chunk's edge: a hill of far terrain sliced through shows the sky through its inside, unless what
 * the game draws on the other side of the cut is exactly what far terrain had there. It usually is, but not where the
 * record is out of date or the game's blocks are not whole blocks. So along every chunk's edge the mesh also has the
 * whole cut face of the ground, as quads of their own kind (the curtains), which the shader shows only where the cut
 * is: where the chunk they face is the game's to draw. They are kept apart from the other quads, so that a patch far
 * from the game's terrain does not send them at all.
 * <p>
 * No state is shared between calls; each thread keeps its own working arrays.
 */
public final class FarMesher {
	/** A patch is this many tiles, and so this many columns, along each side. */
	public static final int TILES = 4, COLUMNS = TILES * FarTile.SIZE;
	public static final int QUAD_BYTES = 16;
	public static final int FACE_UP = 0, FACE_DOWN = 1, FACE_EAST = 2, FACE_WEST = 3, FACE_SOUTH = 4, FACE_NORTH = 5;
	/** In word 1: the side's foot is on the neighbouring column's ground; its head is under the neighbouring column's overhang. */
	public static final int SIDE_FOOT = 1 << 27, SIDE_UNDER = 1 << 28;
	/** In word 1: a curtain. And where the curtains are among a mesh's quads: after the six faces. */
	public static final int SIDE_CURTAIN = 1 << 29, CURTAINS = 6;
	/**
	 * Where a curtain's foot is: as far down as a quad can say. A curtain costs the same however long it is, and one that
	 * stopped a little below the record left a strip of sky under it wherever the game's ground on the other side of the
	 * cut was lower than that.
	 */
	private static final int CURTAIN_FOOT = 1 - FarTile.Y_BIAS;
	/** The tiles a patch is meshed from: its own sixteen and the ring of twenty round them, six by six. */
	public static final int INPUT_TILES = TILES + 2;

	/** The columns with a ring of one round them. */
	private static final int GRID = COLUMNS + 2;
	/** Every corner open: the shading of a face nothing stands beside. */
	private static final int OPEN = 0xFF;
	private static final int MOST_OPEN = 32;

	/**
	 * {@code -Daetheris.seaEdgeFog=false} leaves empty columns in the sea empty, as before (see Holes in the sea, above);
	 * on by default. The same switch builds sky/sky.frag with SEA_EDGE_FOG (TerrainRenderer.SEA_EDGE_FOG).
	 */
	public static final boolean SEA_ACROSS_HOLES = Boolean.parseBoolean(System.getProperty("aetheris.seaEdgeFog", "true"));

	private FarMesher() {}

	/**
	 * @param quads      the quads, ready to be read from its start; a buffer of this mesh's own. Those of each face are
	 *                   together, in the order of FACE_*
	 * @param faceStarts eight numbers: the quads of face f are those from faceStarts[f] up to faceStarts[f + 1], and
	 *                   the curtains those from faceStarts[CURTAINS]. So a patch can be drawn without the faces that
	 *                   point away from whoever is looking, and without its curtains
	 * @param minY       the lowest and highest block the quads reach
	 * @param tileMask   which of the patch's own tiles were there: bit {@code z * 4 + x}
	 */
	public record Mesh(ByteBuffer quads, int count, int[] faceStarts, int minY, int maxY, int tileMask) {}

	/** A thread's working arrays, kept from one patch to the next. */
	private static final class Scratch {
		final int[] starts = new int[GRID * GRID + 1];
		/** Whether each column's tile is there (its column may still be empty). */
		final boolean[] known = new boolean[GRID * GRID];
		/** The sea given to empty columns (seaAcrossHoles): which column, and the run and material it is given. */
		int[] holeColumn = new int[256];
		long[] holeRun = new long[256], holeMaterial = new long[256];
		int holes;
		/** How far down from the top of a column's ground its sides are coloured as its surface: 0 at level 0. */
		int skin;
		// every column's runs, highest first, and each run's material as its tile's palette has it
		long[] runs = new long[1 << 15], materials = new long[1 << 15];
		// faces that lie flat, before merging: which column, which plane (twice its height, plus one for an underside), and
		// what they look like (words 2 and 3 of the quad, and the corners' shading)
		int[] flatCell = new int[1 << 14], flatPlane = new int[1 << 14], flatA = new int[1 << 14], flatB = new int[1 << 14], flatC = new int[1 << 14];
		int[] order = new int[1 << 14];
		int flats;
		final int[] planeStarts = new int[(2 * FarTile.Y_BIAS + 1) * 2 + 2];
		final int[] maskA = new int[COLUMNS * COLUMNS], maskB = new int[COLUMNS * COLUMNS], maskC = new int[COLUMNS * COLUMNS];
		// sides still being lengthened along the line being walked
		final int[] openY0 = new int[MOST_OPEN], openY1 = new int[MOST_OPEN], openA = new int[MOST_OPEN], openB = new int[MOST_OPEN],
			openFlags = new int[MOST_OPEN], openStart = new int[MOST_OPEN], openLength = new int[MOST_OPEN];
		final boolean[] openTouched = new boolean[MOST_OPEN];
		int open;
		// for the run whose sides are being made: the surface's look, and the height from which its sides take it
		int pieceSurface, pieceSkinFrom;
		// the piece of side last made in the column being walked, held back in case the next piece carries it on downwards
		int heldY0, heldY1, heldA, heldB, heldFlags;
		boolean held;
		// the quads found so far, those of each face apart
		final int[][] outs = new int[7][1 << 13];
		final int[] wordsOf = new int[7];
		int minY, maxY;
		/** While the curtains are being made: sides go among them, marked. */
		boolean curtains;
		/** Whether there is only a void below (the End): a column's lowest run ends at its bottom (see the class comment). */
		boolean voidBelow;

		void quad(int x, int z, int y, int face, int along, int across, int corners, int flags, int a, int b) {
			int group = curtains ? CURTAINS : face;
			int[] out = outs[group];
			int words = wordsOf[group];
			if (curtains)
				flags |= SIDE_CURTAIN;
			if (words + 4 > out.length)
				out = outs[group] = Arrays.copyOf(out, out.length * 2);
			out[words] = x | z << 6 | y + FarTile.Y_BIAS << 12 | face << 25;
			out[words + 1] = along - 1 | across << 6 | corners << 19 | flags;
			out[words + 2] = a;
			out[words + 3] = b;
			wordsOf[group] = words + 4;
			// (the curtains hang far below everything else, and are not counted in how far the mesh reaches)
			if (!curtains) {
				minY = Math.min(minY, y);
				maxY = Math.max(maxY, face >= FACE_EAST ? y + across : y);
			}
		}

		void flat(int cell, int plane, int a, int b, int c) {
			if (flats == flatCell.length) {
				int size = flats * 2;
				flatCell = Arrays.copyOf(flatCell, size);
				flatPlane = Arrays.copyOf(flatPlane, size);
				flatA = Arrays.copyOf(flatA, size);
				flatB = Arrays.copyOf(flatB, size);
				flatC = Arrays.copyOf(flatC, size);
				order = new int[size];
			}
			flatCell[flats] = cell;
			flatPlane[flats] = plane;
			flatA[flats] = a;
			flatB[flats] = b;
			flatC[flats++] = c;
		}

		int bottom(int run) {
			return FarTile.bottom(runs[run]);
		}

		int top(int run) {
			return FarTile.top(runs[run]);
		}

		/** Whether a column is solid in the block at this height; its lowest run counts as going on down, but over a void. */
		boolean solid(int column, int y) {
			int from = starts[column], to = starts[column + 1];
			for (int run = from; run < to; run++) {
				if (y >= top(run))
					return false;
				if (y >= bottom(run) || run == to - 1 && !voidBelow)
					return true;
			}
			return false;
		}
	}

	private static final ThreadLocal<Scratch> SCRATCH = ThreadLocal.withInitial(Scratch::new);

	/**
	 * @param tiles six by six, the tile at {@code (z + 1) * 6 + (x + 1)} being the patch's own tile (x, z) for x and z from
	 *              0 to 3 and its neighbours' for -1 and 4; null where there is none. All of one level
	 */
	public static Mesh mesh(FarTile[] tiles) {
		return mesh(tiles, SEA_ACROSS_HOLES, false);
	}

	/**
	 * As {@link #mesh(FarTile[])}, in a dimension with only a void below or not.
	 *
	 * @param voidBelow whether there is nothing under the land (the End): see the class comment
	 */
	public static Mesh mesh(FarTile[] tiles, boolean voidBelow) {
		return mesh(tiles, SEA_ACROSS_HOLES, voidBelow);
	}

	/**
	 * As {@link #mesh(FarTile[], boolean)}, with the sea given to empty columns round which it lies or not
	 * (SEA_ACROSS_HOLES).
	 */
	static Mesh mesh(FarTile[] tiles, boolean seaAcrossHoles, boolean voidBelow) {
		Scratch s = SCRATCH.get();
		s.voidBelow = voidBelow;
		int tileMask = gather(s, tiles);
		if (seaAcrossHoles && tileMask != 0)
			seaAcrossHoles(s);
		Arrays.fill(s.wordsOf, 0);
		s.flats = 0;
		s.minY = Integer.MAX_VALUE;
		s.maxY = Integer.MIN_VALUE;
		if (tileMask != 0) {
			int level = level(tiles);
			s.skin = level == 0 ? 0 : 2 << level;
			flats(s);
			mergeFlats(s);
			for (int face = FACE_EAST; face <= FACE_NORTH; face++)
				sides(s, face);
			// a chunk is this many columns wide; beyond level 4 a column is wider than a chunk, and there are no curtains
			if (level <= 4) {
				s.curtains = true;
				for (int face = FACE_EAST; face <= FACE_NORTH; face++)
					curtains(s, face, 16 >> level);
				s.curtains = false;
			}
		}
		int[] faceStarts = new int[8];
		for (int face = 0; face < 7; face++)
			faceStarts[face + 1] = faceStarts[face] + s.wordsOf[face] / 4;
		int count = faceStarts[7];
		ByteBuffer quads = ByteBuffer.allocateDirect(Math.max(count, 1) * QUAD_BYTES).order(ByteOrder.nativeOrder());
		java.nio.IntBuffer words = quads.asIntBuffer();
		for (int face = 0; face < 7; face++)
			words.put(s.outs[face], 0, s.wordsOf[face]);
		quads.limit(count * QUAD_BYTES);
		return new Mesh(quads, count, faceStarts, count == 0 ? 0 : s.minY, count == 0 ? 0 : s.maxY, tileMask);
	}

	private static int level(FarTile[] tiles) {
		for (FarTile tile : tiles)
			if (tile != null)
				return tile.key().level();
		return 0;
	}

	/** Lays the tiles' columns out as one grid. */
	private static int gather(Scratch s, FarTile[] tiles) {
		int count = 0, mask = 0;
		for (int gz = 0; gz < GRID; gz++) {
			int z = gz - 1, tileZ = Math.floorDiv(z, FarTile.SIZE), inZ = z - tileZ * FarTile.SIZE;
			for (int gx = 0; gx < GRID; gx++) {
				int x = gx - 1, tileX = Math.floorDiv(x, FarTile.SIZE), inX = x - tileX * FarTile.SIZE;
				s.starts[gz * GRID + gx] = count;
				FarTile tile = tiles[(tileZ + 1) * INPUT_TILES + tileX + 1];
				s.known[gz * GRID + gx] = tile != null;
				if (tile == null)
					continue;
				if (tileX >= 0 && tileX < TILES && tileZ >= 0 && tileZ < TILES)
					mask |= 1 << tileZ * TILES + tileX;
				int from = tile.start(inX, inZ), to = tile.end(inX, inZ);
				if (count + to - from > s.runs.length) {
					int size = Math.max(s.runs.length * 2, count + to - from);
					s.runs = Arrays.copyOf(s.runs, size);
					s.materials = Arrays.copyOf(s.materials, size);
				}
				for (int i = from; i < to; i++) {
					long run = tile.run(i);
					s.runs[count] = run;
					s.materials[count++] = tile.material(FarTile.materialOf(run));
				}
			}
		}
		s.starts[GRID * GRID] = count;
		return mask;
	}

	/**
	 * Gives the sea to the patch's empty columns round which it lies (see Holes in the sea, above). Each column is judged
	 * by the columns as they were gathered, not as others have been given the sea, so the order they are looked at in
	 * changes nothing.
	 */
	private static void seaAcrossHoles(Scratch s) {
		s.holes = 0;
		for (int gz = 1; gz < GRID - 1; gz++)
			for (int gx = 1; gx < GRID - 1; gx++) {
				int column = gz * GRID + gx;
				if (!s.known[column] || s.starts[column] != s.starts[column + 1])
					continue;
				int found = 0, height = 0, from = -1;
				boolean sea = true;
				for (int way = 0; way < 4 && sea; way++) {
					int dx = way == 0 ? 1 : way == 1 ? -1 : 0, dz = way == 2 ? 1 : way == 3 ? -1 : 0;
					for (int x = gx + dx, z = gz + dz; x >= 0 && x < GRID && z >= 0 && z < GRID; x += dx, z += dz) {
						int there = z * GRID + x;
						if (s.starts[there] == s.starts[there + 1])
							continue;
						int run = s.starts[there];
						if ((FarTile.flags(s.materials[run]) & FarTile.MATERIAL_WATER) == 0 || found > 0 && s.top(run) != height) {
							sea = false;
						} else {
							height = s.top(run);
							if (found++ == 0)
								from = run;
						}
						break;
					}
				}
				if (!sea || found < 2)
					continue;
				if (s.holes == s.holeColumn.length) {
					s.holeColumn = Arrays.copyOf(s.holeColumn, s.holes * 2);
					s.holeRun = Arrays.copyOf(s.holeRun, s.holes * 2);
					s.holeMaterial = Arrays.copyOf(s.holeMaterial, s.holes * 2);
				}
				s.holeColumn[s.holes] = column;
				s.holeRun[s.holes] = s.runs[from];
				s.holeMaterial[s.holes++] = s.materials[from];
			}
		if (s.holes == 0)
			return;
		// the runs laid out again with each column given the sea in its place (the columns are in the order they were found)
		int count = s.starts[GRID * GRID];
		long[] runs = new long[Math.max(s.runs.length, count + s.holes)], materials = new long[runs.length];
		int to = 0, hole = 0;
		for (int column = 0; column < GRID * GRID; column++) {
			int from = s.starts[column], end = s.starts[column + 1];
			s.starts[column] = to;
			if (hole < s.holes && s.holeColumn[hole] == column) {
				runs[to] = s.holeRun[hole];
				materials[to++] = s.holeMaterial[hole++];
				continue;
			}
			System.arraycopy(s.runs, from, runs, to, end - from);
			System.arraycopy(s.materials, from, materials, to, end - from);
			to += end - from;
		}
		s.starts[GRID * GRID] = to;
		s.runs = runs;
		s.materials = materials;
	}

	/** Words 2 and 3 of a quad of this material, lit as given. */
	private static int wordA(long material, boolean side) {
		return (side ? FarTile.sideColour(material) : FarTile.topColour(material)) | FarTile.flags(material) << 24;
	}

	private static int wordB(long material, int sky, int block) {
		return sky | block << 4 | FarTile.emission(material) << 8;
	}

	private static int to565(int colour) {
		return (colour >> 19 & 31) << 11 | (colour >> 10 & 63) << 5 | colour >> 3 & 31;
	}

	/** Finds every top and underside that can be seen, and how each is shaded. */
	private static void flats(Scratch s) {
		for (int z = 0; z < COLUMNS; z++)
			for (int x = 0; x < COLUMNS; x++) {
				int column = (z + 1) * GRID + x + 1, from = s.starts[column], to = s.starts[column + 1];
				for (int run = from; run < to; run++) {
					long material = s.materials[run];
					int top = s.top(run), bottom = s.bottom(run);
					// a top, unless the run above sits on it
					if (run == from || s.bottom(run - 1) != top) {
						boolean water = (FarTile.flags(material) & FarTile.MATERIAL_WATER) != 0;
						int b = wordB(material, FarTile.skyLight(s.runs[run]), FarTile.blockLight(s.runs[run]));
						int corners;
						if (water) {
							corners = shallows(s, column, top);
							// the bed shows through where the water is shallow: the run the water lies on
							if (corners != 0 && run + 1 < to && s.top(run + 1) == bottom)
								b |= to565(FarTile.topColour(s.materials[run + 1])) << 12;
						} else {
							corners = corners(s, column, top);
						}
						s.flat(z * COLUMNS + x, (top + FarTile.Y_BIAS) * 2, wordA(material, false), b, corners);
					}
					// an underside, where the run hangs over a gap; lit as the ground under it is (over a void, the lowest
					// run's too, lit as the run itself is)
					boolean lowest = run + 1 == to;
					if (lowest ? s.voidBelow : s.top(run + 1) != bottom) {
						long under = s.runs[lowest ? run : run + 1];
						s.flat(z * COLUMNS + x, (bottom + FarTile.Y_BIAS) * 2 + 1, wordA(material, true),
							wordB(material, FarTile.skyLight(under), FarTile.blockLight(under)), OPEN);
					}
				}
			}
	}

	/**
	 * How open each corner of a top is, as the game shades its own blocks: a corner is darker for each of the three
	 * columns round it that stand higher, and darkest where the two beside it both do. Two bits a corner, 3 for open, in
	 * the order the quad's corners are drawn: (x, z), (x, z + 1), (x + 1, z + 1), (x + 1, z).
	 */
	private static int corners(Scratch s, int column, int y) {
		boolean west = s.solid(column - 1, y), east = s.solid(column + 1, y), north = s.solid(column - GRID, y), south = s.solid(column + GRID, y);
		if (!west && !east && !north && !south && !s.solid(column - GRID - 1, y) && !s.solid(column - GRID + 1, y) && !s.solid(column + GRID - 1, y)
			&& !s.solid(column + GRID + 1, y))
			return OPEN;
		return corner(west, north, s.solid(column - GRID - 1, y)) | corner(west, south, s.solid(column + GRID - 1, y)) << 2
			| corner(east, south, s.solid(column + GRID + 1, y)) << 4 | corner(east, north, s.solid(column - GRID + 1, y)) << 6;
	}

	private static int corner(boolean one, boolean other, boolean between) {
		return one && other ? 0 : 3 - (one ? 1 : 0) - (other ? 1 : 0) - (between ? 1 : 0);
	}

	/** How shallow water whose surface is at this height is at each corner of a column, in the corners' order: 3 at the shore, 0 in deep water. */
	private static int shallows(Scratch s, int column, int surface) {
		int here = shallow(s, column, surface), west = shallow(s, column - 1, surface), east = shallow(s, column + 1, surface),
			north = shallow(s, column - GRID, surface), south = shallow(s, column + GRID, surface);
		return Math.max(Math.max(here, west), Math.max(north, shallow(s, column - GRID - 1, surface)))
			| Math.max(Math.max(here, west), Math.max(south, shallow(s, column + GRID - 1, surface))) << 2
			| Math.max(Math.max(here, east), Math.max(south, shallow(s, column + GRID + 1, surface))) << 4
			| Math.max(Math.max(here, east), Math.max(north, shallow(s, column - GRID + 1, surface))) << 6;
	}

	private static int shallow(Scratch s, int column, int surface) {
		int from = s.starts[column], to = s.starts[column + 1];
		for (int run = from; run < to; run++) {
			int top = s.top(run);
			if (top < surface)
				break;
			if (top == surface && (FarTile.flags(s.materials[run]) & FarTile.MATERIAL_WATER) != 0) {
				// water with nothing recorded under it is deep
				if (run + 1 >= to || s.top(run + 1) != s.bottom(run))
					return 0;
				int depth = top - s.bottom(run);
				return depth <= 1 ? 3 : depth <= 2 ? 2 : depth <= 4 ? 1 : 0;
			}
		}
		// not water: the shore, if it is land at the water's level
		return s.solid(column, surface - 1) ? 3 : 0;
	}

	/**
	 * Merges the flat faces plane by plane. A face is lengthened east while its neighbours look the same and its shading
	 * does not change from west to east, then widened south while whole rows do and its shading does not change from
	 * north to south.
	 */
	private static void mergeFlats(Scratch s) {
		int[] starts = s.planeStarts;
		Arrays.fill(starts, 0);
		for (int i = 0; i < s.flats; i++)
			starts[s.flatPlane[i] + 1]++;
		for (int i = 1; i < starts.length; i++)
			starts[i] += starts[i - 1];
		// sorted by plane, and within a plane left in the order they were found, which is by column
		for (int i = 0; i < s.flats; i++)
			s.order[starts[s.flatPlane[i]]++] = i;
		int at = 0;
		while (at < s.flats) {
			int plane = s.flatPlane[s.order[at]], end = at;
			while (end < s.flats && s.flatPlane[s.order[end]] == plane) {
				int face = s.order[end++], cell = s.flatCell[face];
				s.maskA[cell] = s.flatA[face];
				// (bit 31 marks a cell that has a face; the rest of the word never uses it)
				s.maskB[cell] = s.flatB[face] | 1 << 31;
				s.maskC[cell] = s.flatC[face];
			}
			int y = (plane >> 1) - FarTile.Y_BIAS;
			for (int i = at; i < end; i++) {
				int cell = s.flatCell[s.order[i]];
				if (s.maskB[cell] == 0)
					continue;
				int a = s.maskA[cell], b = s.maskB[cell], c = s.maskC[cell], x = cell % COLUMNS, z = cell / COLUMNS;
				boolean evenAlong = (c & 3) == (c >> 6 & 3) && (c >> 2 & 3) == (c >> 4 & 3), evenAcross = (c & 3) == (c >> 2 & 3) && (c >> 6 & 3) == (c >> 4 & 3);
				int width = 1, depth = 1;
				if (evenAlong)
					while (x + width < COLUMNS && s.maskB[cell + width] == b && s.maskA[cell + width] == a && s.maskC[cell + width] == c)
						width++;
				if (evenAcross)
					rows:
					while (z + depth < COLUMNS) {
						int row = cell + depth * COLUMNS;
						for (int i2 = 0; i2 < width; i2++)
							if (s.maskB[row + i2] != b || s.maskA[row + i2] != a || s.maskC[row + i2] != c)
								break rows;
						depth++;
					}
				for (int dz = 0; dz < depth; dz++)
					Arrays.fill(s.maskB, cell + dz * COLUMNS, cell + dz * COLUMNS + width, 0);
				s.quad(x, z, y, (plane & 1) == 0 ? FACE_UP : FACE_DOWN, width, depth, c, 0, a, b & 0x7FFFFFFF);
			}
			at = end;
		}
	}

	/**
	 * The sides facing one way. The patch is walked line by line along the faces' own plane, so that a side that carries
	 * on unchanged from one column to the next becomes one long quad.
	 */
	private static void sides(Scratch s, int face) {
		boolean alongZ = face == FACE_EAST || face == FACE_WEST;
		int toNeighbour = face == FACE_EAST ? 1 : face == FACE_WEST ? -1 : face == FACE_SOUTH ? GRID : -GRID;
		for (int line = 0; line < COLUMNS; line++) {
			s.open = 0;
			for (int along = 0; along < COLUMNS; along++) {
				int x = alongZ ? line : along, z = alongZ ? along : line;
				int column = (z + 1) * GRID + x + 1;
				column(s, face, line, along, column, column + toNeighbour);
				finishColumn(s, face, line);
			}
			for (int i = 0; i < s.open; i++)
				emitSide(s, face, line, i);
		}
	}

	/** Whatever was not carried on by the column just walked is finished. */
	private static void finishColumn(Scratch s, int face, int line) {
		int kept = 0;
		for (int i = 0; i < s.open; i++) {
			if (!s.openTouched[i]) {
				emitSide(s, face, line, i);
				continue;
			}
			if (kept != i)
				copyOpen(s, i, kept);
			s.openTouched[kept++] = false;
		}
		s.open = kept;
	}

	/**
	 * The curtains facing one way: along every chunk's edge on that side, the cut face of the ground, from as far down
	 * as can be said up to where the ground stops on the lower side of the edge. (Above that the higher side
	 * has a side of its own already.) Only the ground: the body of the column from its lowest run up through the runs
	 * that lie on one another. What floats over it, a crown or a ledge, is thin, and its cut edge is left open; a curtain
	 * for every run made half as many quads again as the terrain itself.
	 *
	 * @param chunk how many columns wide a chunk is at this level
	 */
	private static void curtains(Scratch s, int face, int chunk) {
		boolean alongZ = face == FACE_EAST || face == FACE_WEST, far = face == FACE_EAST || face == FACE_SOUTH;
		int toNeighbour = face == FACE_EAST ? 1 : face == FACE_WEST ? -1 : face == FACE_SOUTH ? GRID : -GRID;
		for (int line = far ? chunk - 1 : 0; line < COLUMNS; line += chunk) {
			s.open = 0;
			for (int along = 0; along < COLUMNS; along++) {
				int x = alongZ ? line : along, z = alongZ ? along : line;
				int column = (z + 1) * GRID + x + 1, to = s.starts[column + 1];
				if (to > s.starts[column] && s.starts[column + toNeighbour + 1] > s.starts[column + toNeighbour]) {
					int body = body(s, column), top = Math.min(s.top(body), s.top(body(s, column + toNeighbour)));
					// (over a void, from the column's real bottom: no lower than the island hangs)
					int bottom = s.voidBelow ? s.bottom(to - 1) : CURTAIN_FOOT;
					// in the colour of the ground's top run seen from the side, and lit as open ground is: a curtain is seen
					// only where the ground has been cut open
					if (top > bottom)
						side(s, face, line, along, bottom, top, wordA(s.materials[body], true), wordB(s.materials[body], 15, 0), 0);
				}
				finishColumn(s, face, line);
			}
			for (int i = 0; i < s.open; i++)
				emitSide(s, face, line, i);
		}
	}

	/** The highest run of a column's ground: of the runs that lie on one another from the lowest up. The column has runs. */
	private static int body(Scratch s, int column) {
		int run = s.starts[column + 1] - 1;
		while (run > s.starts[column] && s.bottom(run - 1) == s.top(run))
			run--;
		return run;
	}

	/** One column's sides towards one neighbour: each run's height, less wherever the neighbour is solid. */
	private static void column(Scratch s, int face, int line, int along, int column, int neighbour) {
		int from = s.starts[column], to = s.starts[column + 1];
		int theirFrom = s.starts[neighbour], theirTo = s.starts[neighbour + 1];
		// (over a void, towards an empty column of a tile that is there as well: that column is empty)
		if (from == to || theirFrom == theirTo && !(s.voidBelow && s.known[neighbour]))
			return;
		// the ground's surface, for the sides near its top (see the class comment); not water's, which has no hillside
		int ground = to, skinFrom = Integer.MAX_VALUE, surface = 0;
		if (s.skin > 0) {
			int body = body(s, column);
			if ((FarTile.flags(s.materials[body]) & FarTile.MATERIAL_WATER) == 0) {
				ground = body;
				skinFrom = s.top(body) - s.skin;
				surface = wordA(s.materials[body], false);
			}
		}
		for (int run = from; run < to; run++) {
			int top = s.top(run), low = s.bottom(run);
			long material = s.materials[run];
			int a = wordA(material, true);
			s.pieceSurface = surface;
			s.pieceSkinFrom = run >= ground ? skinFrom : Integer.MAX_VALUE;
			// The air a side stands in is lit as the neighbouring column's ground below it is; with nothing below, as open sky.
			// (over a void, lit as the run itself is: the End has no open sky)
			int sky = s.voidBelow ? FarTile.skyLight(s.runs[run]) : 15, block = s.voidBelow ? FarTile.blockLight(s.runs[run]) : 0;
			int floor = Integer.MIN_VALUE;
			int cursor = low;
			if (run == to - 1 && theirTo > theirFrom && !s.voidBelow)
				cursor = Math.min(low, s.top(theirTo - 1));
			// the neighbour's runs from the lowest up
			for (int their = theirTo - 1; their >= theirFrom && cursor < top; their--) {
				int theirTop = s.top(their), theirBottom = their == theirTo - 1 && !s.voidBelow ? Integer.MIN_VALUE : s.bottom(their);
				if (theirBottom >= top)
					break;
				if (theirBottom > cursor)
					piece(s, face, line, along, cursor, theirBottom, a, wordB(material, sky, block), (cursor == floor ? SIDE_FOOT : 0) | SIDE_UNDER);
				if (theirTop > cursor)
					cursor = theirTop;
				if (theirTop <= cursor) {
					floor = theirTop;
					sky = FarTile.skyLight(s.runs[their]);
					block = FarTile.blockLight(s.runs[their]);
				}
			}
			if (cursor < top)
				piece(s, face, line, along, cursor, top, a, wordB(material, sky, block), cursor == floor ? SIDE_FOOT : 0);
		}
		release(s, face, line, along);
	}

	/**
	 * A piece of side, from the top of the column down. Pieces that look alike and lie one on the other are one piece:
	 * grass and the earth under it, both in the surface's colour, would otherwise be two quads for every step of a slope.
	 */
	private static void hold(Scratch s, int face, int line, int along, int y0, int y1, int a, int b, int flags) {
		if (s.held && s.heldY0 == y1 && s.heldA == a && s.heldB == b && (s.heldFlags & SIDE_FOOT) == 0 && (flags & SIDE_UNDER) == 0) {
			s.heldY0 = y0;
			s.heldFlags |= flags;
			return;
		}
		release(s, face, line, along);
		s.held = true;
		s.heldY0 = y0;
		s.heldY1 = y1;
		s.heldA = a;
		s.heldB = b;
		s.heldFlags = flags;
	}

	private static void release(Scratch s, int face, int line, int along) {
		if (s.held)
			side(s, face, line, along, s.heldY0, s.heldY1, s.heldA, s.heldB, s.heldFlags);
		s.held = false;
	}

	/** A piece of a run's side: in the run's own colour below the skin of the ground, and the surface's colour within it. */
	private static void piece(Scratch s, int face, int line, int along, int y0, int y1, int a, int b, int flags) {
		int skinFrom = s.pieceSkinFrom;
		if (y1 <= skinFrom) {
			hold(s, face, line, along, y0, y1, a, b, flags);
		} else if (y0 >= skinFrom) {
			hold(s, face, line, along, y0, y1, s.pieceSurface, b, flags);
		} else {
			hold(s, face, line, along, skinFrom, y1, s.pieceSurface, b, flags & ~SIDE_FOOT);
			hold(s, face, line, along, y0, skinFrom, a, b, flags & ~SIDE_UNDER);
		}
	}

	/** One piece of side: carried on from the column before if it matches one there, or begun. */
	private static void side(Scratch s, int face, int line, int along, int y0, int y1, int a, int b, int flags) {
		for (int i = 0; i < s.open; i++)
			if (!s.openTouched[i] && s.openY0[i] == y0 && s.openY1[i] == y1 && s.openA[i] == a && s.openB[i] == b && s.openFlags[i] == flags
				&& s.openStart[i] + s.openLength[i] == along) {
				s.openLength[i]++;
				s.openTouched[i] = true;
				return;
			}
		if (s.open == MOST_OPEN) {
			// more pieces on one line than are followed: this one is not merged
			emit(s, face, line, along, 1, y0, y1, a, b, flags);
			return;
		}
		int i = s.open++;
		s.openY0[i] = y0;
		s.openY1[i] = y1;
		s.openA[i] = a;
		s.openB[i] = b;
		s.openFlags[i] = flags;
		s.openStart[i] = along;
		s.openLength[i] = 1;
		s.openTouched[i] = true;
	}

	private static void copyOpen(Scratch s, int from, int to) {
		s.openY0[to] = s.openY0[from];
		s.openY1[to] = s.openY1[from];
		s.openA[to] = s.openA[from];
		s.openB[to] = s.openB[from];
		s.openFlags[to] = s.openFlags[from];
		s.openStart[to] = s.openStart[from];
		s.openLength[to] = s.openLength[from];
	}

	private static void emitSide(Scratch s, int face, int line, int i) {
		emit(s, face, line, s.openStart[i], s.openLength[i], s.openY0[i], s.openY1[i], s.openA[i], s.openB[i], s.openFlags[i]);
	}

	private static void emit(Scratch s, int face, int line, int start, int length, int y0, int y1, int a, int b, int flags) {
		boolean alongZ = face == FACE_EAST || face == FACE_WEST;
		// a side taller than a quad can say is cut into pieces
		for (int y = y0; y < y1; y += 8191)
			s.quad(alongZ ? line : start, alongZ ? start : line, y, face, length, Math.min(y1 - y, 8191), OPEN, y == y0 ? flags : flags & ~SIDE_FOOT, a, b);
	}
}
