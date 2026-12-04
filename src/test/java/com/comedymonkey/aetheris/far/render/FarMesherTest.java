package com.comedymonkey.aetheris.far.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.far.FarTile;
import com.comedymonkey.aetheris.far.FarTileKey;

class FarMesherTest {
	private static final int GRASS = 0, STONE = 1, LEAVES = 2, WATER = 3, SAND = 4;
	private static final long[] PALETTE = {FarTile.material(0x60A040, 0x806040, 0, 0), FarTile.material(0x808080, 0x707070, 0, 0),
		FarTile.material(0x308020, 0x287018, FarTile.MATERIAL_FOLIAGE, 0), FarTile.material(0x3050E0, 0x3050E0, FarTile.MATERIAL_WATER, 0),
		FarTile.material(0xE0D0A0, 0xE0D0A0, 0, 0)};

	/** What stands in a column, highest first. */
	private interface Columns {
		long[] at(int x, int z);
	}

	private record Quad(int x, int z, int y, int face, int along, int across, int corners, int flags, int colour, int material, int sky, int bed) {}

	/** A patch and the ring round it (columns -16 to 79), or only the patch's own tiles. */
	private static List<Quad> mesh(Columns columns, boolean withRing) {
		last = FarMesher.mesh(tiles(0, columns, withRing));
		return quads(last);
	}

	private static FarTile[] tiles(int level, Columns columns) {
		return tiles(level, columns, true);
	}

	private static FarTile[] tiles(int level, Columns columns, boolean withRing) {
		FarTile[] tiles = new FarTile[FarMesher.INPUT_TILES * FarMesher.INPUT_TILES];
		for (int tileZ = -1; tileZ <= FarMesher.TILES; tileZ++)
			for (int tileX = -1; tileX <= FarMesher.TILES; tileX++) {
				boolean own = tileX >= 0 && tileX < FarMesher.TILES && tileZ >= 0 && tileZ < FarMesher.TILES;
				if (!own && !withRing)
					continue;
				int[] starts = new int[FarTile.COLUMNS + 1];
				List<Long> runs = new ArrayList<>();
				for (int z = 0; z < FarTile.SIZE; z++)
					for (int x = 0; x < FarTile.SIZE; x++) {
						starts[z * FarTile.SIZE + x] = runs.size();
						for (long run : columns.at(tileX * FarTile.SIZE + x, tileZ * FarTile.SIZE + z))
							runs.add(run);
					}
				starts[FarTile.COLUMNS] = runs.size();
				tiles[(tileZ + 1) * FarMesher.INPUT_TILES + tileX + 1] = new FarTile(new FarTileKey(level, tileX, tileZ), starts,
					runs.stream().mapToLong(Long::longValue).toArray(), PALETTE, 0, FarTile.KIND_SEEN);
			}
		return tiles;
	}

	/** The mesh the last call of mesh made. */
	private static FarMesher.Mesh last;

	@Test
	void aCurtainStopsAtTheLowerGroundAndLeavesOutWhatFloats() {
		// high ground west of x 32 with a crown over part of it, low ground east: the edge between chunks at x 31 | 32
		mesh((x, z) -> x < 32 ? new long[] {FarTile.run(90, 93, LEAVES, 15, 0), FarTile.run(79, 80, GRASS, 15, 0), FarTile.run(70, 79, STONE, 0, 0)} : ground(64), true);
		List<Quad> east = curtains(last).stream().filter(quad -> quad.face == FarMesher.FACE_EAST && quad.x == 31).toList();
		// from far below up to the low ground's top; above that the high ground's own side stands
		assertEquals(1, east.size());
		assertEquals(-4095, east.get(0).y);
		assertEquals(64 + 4095, east.get(0).across);
		// and the curtains do not count in how far down the mesh reaches
		assertEquals(64, last.minY());
		assertEquals(0, count(curtains(last), quad -> (quad.material & FarTile.MATERIAL_FOLIAGE) != 0));
	}

	@Test
	void anIslandOverAVoidHasItsFlanksAndItsUndersideOnlyWhenTheVoidIsSaid() {
		// an island ten columns across, from y 60 up to 70, with nothing round it in tiles that are there
		FarTile[] tiles = tiles(0, (x, z) -> x >= 20 && x < 30 && z >= 20 && z < 30 ? new long[] {FarTile.run(60, 70, STONE, 0, 0)} : new long[0], true);
		// as anywhere else: its top alone (nothing tells an empty column from one not known, and the ground goes on down)
		List<Quad> land = quads(FarMesher.mesh(tiles, false, false));
		assertEquals(0, count(land, quad -> quad.face == FarMesher.FACE_DOWN));
		assertEquals(0, count(land, quad -> quad.face >= FarMesher.FACE_EAST && (quad.flags & FarMesher.SIDE_CURTAIN) == 0));
		// over a void: its underside at its bottom, and its flanks from its bottom to its top on every side
		last = FarMesher.mesh(tiles, false, true);
		List<Quad> island = quads(last);
		assertEquals(100, island.stream().filter(quad -> quad.face == FarMesher.FACE_DOWN && quad.y == 60).mapToLong(quad -> (long) quad.along * quad.across).sum());
		for (int face = FarMesher.FACE_EAST; face <= FarMesher.FACE_NORTH; face++) {
			int f = face;
			List<Quad> flank = island.stream().filter(quad -> quad.face == f && (quad.flags & FarMesher.SIDE_CURTAIN) == 0).toList();
			assertEquals(10, flank.stream().mapToInt(quad -> quad.along).sum(), "face " + face);
			assertTrue(flank.stream().allMatch(quad -> quad.y == 60 && quad.across == 10), "face " + face);
		}
		// and nothing, curtains neither, hangs under it
		assertEquals(60, last.minY());
		assertTrue(curtains(last).stream().allMatch(quad -> quad.y >= 60));
	}

	@Test
	void theQuadsOfEachFaceAreTogetherInTheFacesOrder() {
		mesh((x, z) -> x >= 20 && x < 23 && z >= 30 && z < 33 ? new long[] {FarTile.run(70, 73, LEAVES, 15, 0), FarTile.run(58, 64, STONE, 12, 0)} : ground(64), true);
		List<Quad> all = quads(last, 0, last.count());
		for (int face = 0; face < 6; face++)
			for (int i = last.faceStarts()[face]; i < last.faceStarts()[face + 1]; i++) {
				assertEquals(face, all.get(i).face);
				assertEquals(0, all.get(i).flags & FarMesher.SIDE_CURTAIN);
			}
		assertTrue(last.faceStarts()[FarMesher.FACE_DOWN + 1] > last.faceStarts()[FarMesher.FACE_DOWN], "the crown has an underside");
	}

	@Test
	void everyChunkEdgeHasACurtainOfAllThatIsSolidThere() {
		mesh((x, z) -> ground(64), true);
		List<Quad> curtains = curtains(last);
		assertTrue(curtains.stream().allMatch(quad -> quad.face >= FarMesher.FACE_EAST && (quad.flags & FarMesher.SIDE_CURTAIN) != 0));
		// four chunks each way, four edges a chunk; on each the ground from as far down as can be said up to its top, in
		// the colour of its top run's side: one quad the length of the patch, since the ground is level
		assertEquals(4 * 4, curtains.size());
		assertEquals(4, count(curtains, quad -> quad.face == FarMesher.FACE_EAST && quad.y == -4095 && quad.across == 64 + 4095 && quad.along == 64
			&& quad.colour == 0x806040 && quad.sky == 15));
		// an east curtain is on the east edge of its chunk, a west one on the west
		assertTrue(curtains.stream().filter(quad -> quad.face == FarMesher.FACE_EAST).allMatch(quad -> quad.x % 16 == 15));
		assertTrue(curtains.stream().filter(quad -> quad.face == FarMesher.FACE_WEST).allMatch(quad -> quad.x % 16 == 0));
		assertTrue(curtains.stream().filter(quad -> quad.face == FarMesher.FACE_SOUTH).allMatch(quad -> quad.z % 16 == 15));
		assertTrue(curtains.stream().filter(quad -> quad.face == FarMesher.FACE_NORTH).allMatch(quad -> quad.z % 16 == 0));
	}

	/** The mesh's quads but for its curtains. */
	private static List<Quad> quads(FarMesher.Mesh mesh) {
		return quads(mesh, 0, mesh.faceStarts()[FarMesher.CURTAINS]);
	}

	private static List<Quad> curtains(FarMesher.Mesh mesh) {
		return quads(mesh, mesh.faceStarts()[FarMesher.CURTAINS], mesh.count());
	}

	private static List<Quad> quads(FarMesher.Mesh mesh, int from, int to) {
		List<Quad> quads = new ArrayList<>();
		assertEquals(mesh.count() * FarMesher.QUAD_BYTES, mesh.quads().remaining());
		assertEquals(mesh.count(), mesh.faceStarts()[7]);
		for (int i = from; i < to; i++) {
			int a = mesh.quads().getInt(i * 16), b = mesh.quads().getInt(i * 16 + 4), c = mesh.quads().getInt(i * 16 + 8), d = mesh.quads().getInt(i * 16 + 12);
			quads.add(new Quad(a & 63, a >> 6 & 63, (a >> 12 & 8191) - FarTile.Y_BIAS, a >> 25 & 7, (b & 63) + 1, b >> 6 & 8191, b >> 19 & 255,
				b & (FarMesher.SIDE_FOOT | FarMesher.SIDE_UNDER | FarMesher.SIDE_CURTAIN), c & 0xFFFFFF, c >>> 24, d & 15, d >> 12 & 0xFFFF));
		}
		return quads;
	}

	private static long count(List<Quad> quads, Predicate<Quad> which) {
		return quads.stream().filter(which).count();
	}

	private static long[] ground(int top) {
		return new long[] {FarTile.run(top - 1, top, GRASS, 15, 0), FarTile.run(top - 6, top - 1, STONE, 0, 0)};
	}

	@Test
	void flatGroundIsOneQuad() {
		List<Quad> quads = mesh((x, z) -> ground(64), true);
		assertEquals(1, quads.size());
		Quad top = quads.get(0);
		assertEquals(FarMesher.FACE_UP, top.face);
		assertEquals(64, top.y);
		assertEquals(64, top.along);
		assertEquals(64, top.across);
		assertEquals(0x60A040, top.colour);
		assertEquals(15, top.sky);
	}

	@Test
	void groundWhoseNeighboursHaveNotArrivedHasNoWallsRoundIt() {
		// the record goes deep, as a real one does; nothing is known of what is round the patch
		List<Quad> quads = mesh((x, z) -> new long[] {FarTile.run(63, 64, GRASS, 15, 0), FarTile.run(-64, 63, STONE, 0, 0)}, false);
		assertEquals(1, quads.size());
		assertEquals(FarMesher.FACE_UP, quads.get(0).face);
		// (the only curtains are along the chunk edges inside the patch: none faces what is not known)
		assertEquals(3 * 4, curtains(last).size());
	}

	@Test
	void groundBesideColumnsWithNothingInThemHasNoWallsEither() {
		// the tiles round the patch are there, but empty; and a hole of empty columns in the patch itself
		List<Quad> quads = mesh((x, z) -> x >= 0 && x < 64 && z >= 0 && z < 64 && !(x >= 20 && x < 24 && z >= 20 && z < 24)
			? new long[] {FarTile.run(63, 64, GRASS, 15, 0), FarTile.run(-64, 63, STONE, 0, 0)} : new long[0], true);
		assertTrue(quads.stream().allMatch(quad -> quad.face == FarMesher.FACE_UP));
	}

	@Test
	void aLowWallBesideGroundShowsItsLayers() {
		// ground at 64 with a strip six higher
		List<Quad> quads = mesh((x, z) -> x < 32 ? ground(70) : ground(64), true);
		List<Quad> face = quads.stream().filter(quad -> quad.face == FarMesher.FACE_EAST).toList();
		assertEquals(2, face.size());
		assertEquals(1, count(face, quad -> quad.colour == 0x806040 && quad.y == 69 && quad.across == 1 && quad.along == 64));
		assertEquals(1, count(face, quad -> quad.colour == 0x707070 && quad.y == 64 && quad.across == 5 && quad.along == 64));
	}

	@Test
	void aCoarseSlopeIsTheColourOfItsSurfaceAndACoarseCliffShowsItsRock() {
		// level 2 (columns four blocks wide): a hillside rising four blocks a column west of x 32, and east of it a drop of forty
		last = FarMesher.mesh(tiles(2, (x, z) -> {
			int top = x < 32 ? 100 + x * 4 : 184;
			return x < 40 ? new long[] {FarTile.run(top - 1, top, GRASS, 15, 0), FarTile.run(-64, top - 1, STONE, 0, 0)} : new long[] {FarTile.run(143, 144, GRASS, 15, 0), FarTile.run(-64, 143, STONE, 0, 0)};
		}));
		List<Quad> quads = quads(last);
		// the hillside's risers face west and are four high: all of each is the grass's colour as seen from above
		List<Quad> risers = quads.stream().filter(quad -> quad.face == FarMesher.FACE_WEST && quad.x > 0 && quad.x < 32).toList();
		assertEquals(31, risers.size());
		assertTrue(risers.stream().allMatch(quad -> quad.colour == 0x60A040 && quad.across == 4));
		// the cliff faces east: its top eight blocks (twice the column's width) as the surface, the thirty-two below as rock
		List<Quad> cliff = quads.stream().filter(quad -> quad.face == FarMesher.FACE_EAST && quad.x == 39).toList();
		assertEquals(2, cliff.size());
		assertEquals(1, count(cliff, quad -> quad.y == 176 && quad.across == 8 && quad.colour == 0x60A040));
		assertEquals(1, count(cliff, quad -> quad.y == 144 && quad.across == 32 && quad.colour == 0x707070 && quad.flags == FarMesher.SIDE_FOOT));
	}

	@Test
	void aCrownStandsClearOfTheGround() {
		List<Quad> quads = mesh((x, z) -> x >= 20 && x < 23 && z >= 30 && z < 33
			? new long[] {FarTile.run(70, 73, LEAVES, 15, 0), FarTile.run(63, 64, GRASS, 12, 0), FarTile.run(58, 63, STONE, 0, 0)} : ground(64), true);
		Predicate<Quad> leaves = quad -> (quad.material & FarTile.MATERIAL_FOLIAGE) != 0;
		// a top, an underside and four sides, each three columns long and none reaching below the crown
		assertEquals(6, count(quads, leaves));
		assertEquals(1, count(quads, leaves.and(quad -> quad.face == FarMesher.FACE_UP && quad.y == 73 && quad.along == 3 && quad.across == 3)));
		assertEquals(1, count(quads, leaves.and(quad -> quad.face == FarMesher.FACE_DOWN && quad.y == 70 && quad.along == 3 && quad.across == 3)));
		assertEquals(4, count(quads, leaves.and(quad -> quad.face >= FarMesher.FACE_EAST && quad.y == 70 && quad.across == 3 && quad.along == 3)));
		// the underside is lit as the ground under it is
		assertEquals(12, quads.stream().filter(leaves.and(quad -> quad.face == FarMesher.FACE_DOWN)).findFirst().orElseThrow().sky);
		// nothing joins crown to ground: no side anywhere between them
		assertEquals(0, count(quads, quad -> quad.face >= FarMesher.FACE_EAST && quad.y < 70));
		// the ground under the crown is there, in its own (darker) light
		assertEquals(1, count(quads, quad -> quad.face == FarMesher.FACE_UP && quad.y == 64 && quad.sky == 12 && quad.along == 3 && quad.across == 3));
	}

	@Test
	void aCliffShowsItsLayersAndStandsOnTheGround() {
		List<Quad> quads = mesh((x, z) -> x < 32
			? new long[] {FarTile.run(79, 80, GRASS, 15, 0), FarTile.run(70, 79, STONE, 0, 0), FarTile.run(50, 70, SAND, 0, 0)} : ground(64), true);
		List<Quad> face = quads.stream().filter(quad -> quad.face == FarMesher.FACE_EAST).toList();
		// grass, stone, and the sand below it down to the low ground and no farther: each one quad the length of the cliff
		assertEquals(3, face.size());
		assertEquals(1, count(face, quad -> quad.y == 79 && quad.across == 1 && quad.colour == 0x806040 && quad.along == 64 && quad.flags == 0));
		assertEquals(1, count(face, quad -> quad.y == 70 && quad.across == 9 && quad.colour == 0x707070 && quad.along == 64 && quad.flags == 0));
		assertEquals(1, count(face, quad -> quad.y == 64 && quad.across == 6 && quad.colour == 0xE0D0A0 && quad.along == 64 && quad.flags == FarMesher.SIDE_FOOT));
		// lit as the open ground at its foot is, not as the buried rock is
		assertTrue(face.stream().allMatch(quad -> quad.sky == 15));
		// the low ground is darker along the foot of the cliff: its first row does not merge with the open rows
		assertTrue(count(quads, quad -> quad.face == FarMesher.FACE_UP && quad.y == 64 && quad.corners != 0xFF) >= 1);
		assertTrue(count(quads, quad -> quad.face == FarMesher.FACE_UP && quad.y == 64 && quad.corners == 0xFF && quad.along == 31) >= 1);
	}

	@Test
	void aRecordThatStopsShortOfTheGroundBelowLeavesNoSlot() {
		// the high ground was recorded four blocks deep; the low ground is sixteen below it
		List<Quad> quads = mesh((x, z) -> x < 32 ? new long[] {FarTile.run(76, 80, STONE, 15, 0)} : new long[] {FarTile.run(60, 64, STONE, 15, 0)}, true);
		List<Quad> face = quads.stream().filter(quad -> quad.face == FarMesher.FACE_EAST).toList();
		assertEquals(1, face.size());
		assertEquals(64, face.get(0).y);
		assertEquals(16, face.get(0).across);
		assertEquals(31, face.get(0).x);
	}

	@Test
	void anOverhangHasAnUndersideAndTheWallUnderItKnows() {
		// a shelf from x 32 to 34 at height 80 to 83, jutting from ground that is 83 high west of 32, over ground at 64
		List<Quad> quads = mesh((x, z) -> x < 32 ? new long[] {FarTile.run(60, 83, STONE, 15, 0)}
			: x < 35 ? new long[] {FarTile.run(80, 83, STONE, 15, 0), FarTile.run(60, 64, STONE, 6, 0)} : new long[] {FarTile.run(60, 64, STONE, 15, 0)}, true);
		assertEquals(1, count(quads, quad -> quad.face == FarMesher.FACE_DOWN && quad.y == 80 && quad.along == 3 && quad.across == 64 && quad.sky == 6));
		// the wall under the shelf: from the ground up to the shelf's underside
		assertEquals(1, count(quads, quad -> quad.face == FarMesher.FACE_EAST && quad.x == 31 && quad.y == 64 && quad.across == 16
			&& quad.flags == (FarMesher.SIDE_FOOT | FarMesher.SIDE_UNDER)));
	}

	@Test
	void waterIsShallowAtTheShoreAndShowsItsBed() {
		// a lake east of x 32, its bed one block down at the shore and deeper by a block every column
		List<Quad> quads = mesh((x, z) -> x < 32 ? ground(63)
			: new long[] {FarTile.run(62 - Math.min(x - 31, 12), 62, WATER, 15, 0), FarTile.run(40, 62 - Math.min(x - 31, 12), SAND, 10, 0)}, true);
		List<Quad> water = quads.stream().filter(quad -> (quad.material & FarTile.MATERIAL_WATER) != 0).toList();
		assertTrue(water.stream().allMatch(quad -> quad.face == FarMesher.FACE_UP && quad.y == 62));
		Quad shore = water.stream().filter(quad -> quad.x == 32).findFirst().orElseThrow();
		// its west corners are at the shore, and its bed is sand
		assertEquals(3, shore.corners & 3);
		assertEquals(3, shore.corners >> 2 & 3);
		assertTrue(shore.bed != 0);
		// far out it is deep, has no bed to show, and is one large quad
		assertEquals(1, count(water, quad -> quad.corners == 0 && quad.bed == 0 && quad.along >= 20 && quad.across == 64));
		// the bed under the water is not drawn, nor the bank below the water's surface
		assertEquals(0, count(quads, quad -> quad.colour == 0xE0D0A0));
	}

	/** The sea: water from 48 up to its surface at 63, on sand. */
	private static long[] sea() {
		return new long[] {FarTile.run(48, 63, WATER, 15, 0), FarTile.run(30, 48, SAND, 10, 0)};
	}

	/** How many columns the water's tops cover. */
	private static long waterArea(List<Quad> quads) {
		return quads.stream().filter(quad -> quad.face == FarMesher.FACE_UP && (quad.material & FarTile.MATERIAL_WATER) != 0).mapToLong(quad -> (long) quad.along * quad.across).sum();
	}

	private static List<Quad> mesh(Columns columns, boolean withRing, boolean seaAcrossHoles) {
		last = FarMesher.mesh(tiles(0, columns, withRing), seaAcrossHoles, false);
		return quads(last);
	}

	@Test
	void aHoleInTheSeaIsGivenTheSeasSurfaceWhileTheSwitchIsOn() {
		// the open sea, with a hole of empty columns four wide and eight long in it (a tile reduced with chunks missing)
		Columns holed = (x, z) -> x >= 20 && x < 24 && z >= 20 && z < 28 ? new long[0] : sea();
		// as before: the hole is a hole, and nothing round it shows a side into it
		List<Quad> before = mesh(holed, true, false);
		assertEquals(64 * 64 - 4 * 8, waterArea(before));
		assertTrue(before.stream().allMatch(quad -> quad.face == FarMesher.FACE_UP));
		// with it: the sea's surface goes on across the hole, deep (no bed showing), level with the rest, and the whole of
		// it one quad, as the open sea is; nothing shows a side
		List<Quad> after = mesh(holed, true, true);
		assertEquals(1, after.size());
		Quad top = after.get(0);
		assertEquals(FarMesher.FACE_UP, top.face);
		assertEquals(63, top.y);
		assertEquals(64, top.along);
		assertEquals(64, top.across);
		assertEquals(0, top.corners);
		assertEquals(0, top.bed);
		assertEquals(15, top.sky);
		assertEquals(after, mesh((x, z) -> sea(), true, true), "the same as the sea with no hole in it");
		// and the default is on
		assertTrue(FarMesher.SEA_ACROSS_HOLES);
	}

	@Test
	void aHoleIsGivenTheSeaOnlyWhereTheSeaIsAllRoundIt() {
		// by the shore: land west of x 32, the sea east, a hole in the sea against the shore. Land is one of the ways, so
		// it is left a hole
		Columns shore = (x, z) -> x >= 32 && x < 36 && z >= 10 && z < 14 ? new long[0] : x < 32 ? ground(64) : sea();
		assertEquals(32 * 64 - 16, waterArea(mesh(shore, true, true)));
		assertEquals(mesh(shore, true, false), mesh(shore, true, true));
		// between waters at two heights (a lake above the sea), likewise
		Columns twoWaters = (x, z) -> x >= 22 && x < 26 && z >= 10 && z < 14 ? new long[0]
			: x < 22 ? new long[] {FarTile.run(60, 71, WATER, 15, 0), FarTile.run(40, 60, STONE, 0, 0)} : sea();
		assertEquals(mesh(twoWaters, true, false), mesh(twoWaters, true, true));
		// a hole on land is left as it was
		Columns land = (x, z) -> x >= 20 && x < 24 && z >= 20 && z < 24 ? new long[0] : ground(64);
		assertEquals(mesh(land, true, false), mesh(land, true, true));
		// with only one way to go by (a patch empty but for a corner of sea, and nothing round it), it is left
		List<Quad> lone = mesh((x, z) -> x >= 40 && x < 64 && z >= 0 && z < 24 ? sea() : new long[0], true, true);
		assertEquals(24 * 24, waterArea(lone));
		// a hole in the patch's corner, with the sea to its west and north and nothing known beyond the patch, is given the sea
		Columns corner = (x, z) -> x >= 0 && x < 64 && z >= 0 && z < 64 && !(x >= 40 && z >= 40) ? sea() : new long[0];
		assertEquals(64 * 64, waterArea(mesh(corner, true, true)));
	}

	@Test
	void aTileThatHasNotArrivedIsStillLeftToTheCoarserPatch() {
		FarTile[] tiles = tiles(0, (x, z) -> sea());
		// the patch's own tile (1, 1) missing: its columns are not known, and are not given the sea
		tiles[2 * FarMesher.INPUT_TILES + 2] = null;
		FarMesher.Mesh mesh = FarMesher.mesh(tiles, true, false);
		assertEquals(0xFFFF & ~(1 << 5), mesh.tileMask());
		assertEquals(64 * 64 - 16 * 16, waterArea(quads(mesh)));
	}

	@Test
	void aMissingTileLeavesItsPlaceEmptyAndIsSaidToBeMissing() {
		FarTile[] tiles = new FarTile[36];
		tiles[7] = DevFarSource.tile(new FarTileKey(0, 0, 0));
		FarMesher.Mesh mesh = FarMesher.mesh(tiles);
		assertEquals(1, mesh.tileMask());
		assertTrue(mesh.count() > 0);
		assertTrue(quads(mesh, 0, mesh.count()).stream().allMatch(quad -> quad.x < 16 && quad.z < 16));
		assertEquals(0, FarMesher.mesh(new FarTile[36]).count());
	}

	@Test
	void theMadeUpWorldIsWellFormedAtEveryLevelAndHasItsDifficulties() {
		boolean crown = false, water = false, hang = false;
		for (int level = 0; level <= 3; level++)
			for (int tileZ = -3; tileZ < 3; tileZ++)
				for (int tileX = -3; tileX < 3; tileX++) {
					FarTile tile = DevFarSource.tile(new FarTileKey(level, tileX * 5, tileZ * 5));
					for (int z = 0; z < FarTile.SIZE; z++)
						for (int x = 0; x < FarTile.SIZE; x++) {
							assertTrue(tile.end(x, z) > tile.start(x, z), "every column has ground");
							for (int run = tile.start(x, z); run < tile.end(x, z); run++) {
								long here = tile.run(run);
								assertTrue(FarTile.top(here) > FarTile.bottom(here));
								int flags = FarTile.flags(tile.material(FarTile.materialOf(here)));
								water |= (flags & FarTile.MATERIAL_WATER) != 0;
								if (run + 1 < tile.end(x, z)) {
									long below = tile.run(run + 1);
									assertTrue(FarTile.bottom(here) >= FarTile.top(below), "runs are highest first and do not overlap");
									boolean gap = FarTile.bottom(here) > FarTile.top(below);
									crown |= gap && (flags & FarTile.MATERIAL_FOLIAGE) != 0;
									hang |= gap && flags == 0;
								}
							}
						}
				}
		assertTrue(crown, "a crown clear of the ground");
		assertTrue(water, "water");
		assertTrue(hang, "an overhang");
	}

	@Test
	void mergingKeepsTheMadeUpWorldsQuadsFew() {
		FarTile[] tiles = new FarTile[36];
		for (int z = 0; z < 6; z++)
			for (int x = 0; x < 6; x++)
				tiles[z * 6 + x] = DevFarSource.tile(new FarTileKey(0, 40 + x, 12 + z));
		FarMesher.Mesh mesh = FarMesher.mesh(tiles);
		assertEquals(0xFFFF, mesh.tileMask());
		// fewer than three quads a column, whatever stands there
		assertTrue(mesh.faceStarts()[FarMesher.CURTAINS] < 3 * 4096, mesh.faceStarts()[FarMesher.CURTAINS] + " quads");
		// and the curtains are a small addition
		assertTrue(mesh.count() - mesh.faceStarts()[FarMesher.CURTAINS] < 4096, mesh.count() - mesh.faceStarts()[FarMesher.CURTAINS] + " curtain quads");
		assertFalse(quads(mesh).isEmpty());
		assertTrue(mesh.minY() < mesh.maxY());
	}
}
