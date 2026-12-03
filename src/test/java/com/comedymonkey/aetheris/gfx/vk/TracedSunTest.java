package com.comedymonkey.aetheris.gfx.vk;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;

import com.comedymonkey.aetheris.mesh.TerrainVertex;
import com.comedymonkey.aetheris.scene.SectionKey;
import com.comedymonkey.aetheris.terrain.StructureBook;

/**
 * What the ray tracer (TracedSun, its ray scene RayScene) works out on the CPU before anything goes to Vulkan, checked without a graphics card:
 * how its slabs hand out and take back memory, which blended quads colour light, the order a moving structure's quads
 * are copied in, the table entry each structure has and how the ray shader reads it back, and where each structure is
 * placed relative to the camera. What it then asks of the GPU (building the structures, sending the rays) needs one, and
 * is not here: see docs/phases/13-tracer-tests.md.
 */
class TracedSunTest {
	private static final int VERTEX = TerrainVertex.BYTES, QUAD = 4 * VERTEX;
	private final List<Long> allocated = new ArrayList<>();

	private long allocate(long bytes) {
		long at = MemoryUtil.nmemCalloc(1, bytes);
		allocated.add(at);
		return at;
	}

	@AfterEach
	void free() {
		allocated.forEach(MemoryUtil::nmemFree);
	}

	private static int constant(String name) throws ReflectiveOperationException {
		Field field = RayScene.class.getDeclaredField(name);
		field.setAccessible(true);
		return field.getInt(null);
	}

	// ---- the slabs

	/** A slab of {@code blockBytes} blocks that counts the blocks it makes (which here are nothing: no GPU). */
	private static final class Slabs {
		int made;
		final RayScene.Slab slab;

		Slabs(long blockBytes) {
			slab = new RayScene.Slab(blockBytes, () -> {
				made++;
				return null;
			});
		}

		long[] take(long bytes) {
			return slab.allocate(bytes);
		}
	}

	@Test
	void aSlabHandsOutPiecesRoundedUpTo256BytesOneAfterAnotherAndCountsThem() {
		Slabs slabs = new Slabs(4096);
		assertArrayEquals(new long[] {0, 0}, slabs.take(1));
		assertEquals(256, slabs.slab.used, "one byte takes a whole 256");
		assertArrayEquals(new long[] {0, 256}, slabs.take(300));
		assertArrayEquals(new long[] {0, 768}, slabs.take(256), "300 took 512");
		assertEquals(1024, slabs.slab.used);
		assertEquals(1, slabs.made, "all from the one block");
	}

	@Test
	void aSlabFillsTheFirstGapLargeEnoughBeforeAnythingAfterIt() {
		Slabs slabs = new Slabs(4096);
		long[] a = slabs.take(256), b = slabs.take(512), c = slabs.take(256);
		slabs.slab.free((int) b[0], b[1], 512);
		assertArrayEquals(new long[] {0, 256}, slabs.take(200), "into b's gap, at its start");
		assertArrayEquals(new long[] {0, 512}, slabs.take(256), "and the rest of it");
		assertArrayEquals(new long[] {0, 1024}, slabs.take(256), "past c once the gap is used up");
		assertEquals(0, a[1]);
		assertEquals(768, c[1]);
	}

	@Test
	void piecesLetGoOfJoinUpSoThatAWholeBlockFitsAgainWithoutAnotherBeingMade() {
		Slabs slabs = new Slabs(1024);
		long[][] pieces = new long[4][];
		for (int i = 0; i < 4; i++)
			pieces[i] = slabs.take(256);
		// let go of out of order: each joins the gaps beside it, before and after
		for (int i : new int[] {1, 3, 0, 2})
			slabs.slab.free((int) pieces[i][0], pieces[i][1], 256);
		assertEquals(0, slabs.slab.used);
		assertArrayEquals(new long[] {0, 0}, slabs.take(1024), "the whole block, from the one already made");
		assertEquals(1, slabs.made);
	}

	@Test
	void aFullBlockMakesAnotherAndAPieceLargerThanABlockIsRefused() {
		Slabs slabs = new Slabs(1024);
		assertArrayEquals(new long[] {0, 0}, slabs.take(1024));
		assertArrayEquals(new long[] {1, 0}, slabs.take(1), "a second block");
		assertArrayEquals(new long[] {1, 256}, slabs.take(1));
		assertEquals(2, slabs.made);
		// a whole block let go of and taken again: no gap of nothing is left to trip over
		slabs.slab.free(0, 0, 1024);
		assertArrayEquals(new long[] {0, 0}, slabs.take(768));
		assertArrayEquals(new long[] {0, 768}, slabs.take(256));
		assertThrows(IllegalStateException.class, () -> slabs.take(1025));
		assertEquals(2, slabs.made);
		assertEquals(1024 + 512, slabs.slab.used);
	}

	@Test
	void emptyBlocksAreGivenBackAllButOneAndTheirNumbersUsedAgain() {
		List<Integer> givenBack = new ArrayList<>();
		int[] made = {0};
		RayScene.Slab slab = new RayScene.Slab(1024, () -> {
			made[0]++;
			return null;
		}, block -> givenBack.add(made[0]));
		long[] a = slab.allocate(1024), b = slab.allocate(1024), c = slab.allocate(512);
		assertEquals(3, made[0]);
		assertEquals(3 * 1024, slab.held());
		assertEquals(0, slab.trim(1), "nothing is empty");
		// (a compacted copy goes into a gap low down and the first build is let go of: the higher blocks empty out)
		slab.free((int) b[0], b[1], 1024);
		slab.free((int) c[0], c[1], 512);
		assertEquals(1, slab.trim(1), "two empty: the first is kept, the second given back");
		assertEquals(1, givenBack.size());
		assertEquals(2 * 1024, slab.held());
		assertEquals(0, slab.trim(1), "the one kept stays kept");
		assertArrayEquals(new long[] {1, 0}, slab.allocate(1024), "into the kept block");
		assertArrayEquals(new long[] {2, 0}, slab.allocate(256), "a new block takes the number given back");
		assertEquals(4, made[0]);
		assertEquals(3 * 1024, slab.held());
		assertEquals(1024 + 1024 + 256, slab.used);
		assertEquals(0, a[1]);
		// and with none to be kept, every empty block goes
		slab.free(1, 0, 1024);
		slab.free(2, 0, 256);
		assertEquals(2, slab.trim(0));
		assertEquals(1024, slab.held());
	}

	@Test
	void sectionsStructuresGoInSmallBlocksAndMovingOnesAndTheLargestInLargeOnes() throws ReflectiveOperationException {
		long small = longConstant("STRUCTURE_BLOCK_BYTES"), large = longConstant("SLAB_BYTES");
		assertTrue(small < large);
		assertTrue(!RayScene.inLargeSlab(false, 60_000), "a section's, about 60 kB");
		assertTrue(!RayScene.inLargeSlab(false, small), "one that fills a small block exactly");
		assertTrue(RayScene.inLargeSlab(false, small + 1), "one that would not fit one");
		assertTrue(RayScene.inLargeSlab(true, 1000), "a moving structure's, however small");
		// (a section's mesh has at most a quad for each face of each of its 4,096 blocks, say twice that with plants and the
		// like: at a generous 100 bytes a triangle (the owner's world has 62, 237 MB over 3.8 million) it fits a small block)
		assertTrue(2L * 6 * 4096 * 2 * 100 < small);
	}

	@Test
	void aStructureIsCompactedOnlyWhenItsCompactedSizeTakesFewerOfTheSlabsPieces() {
		assertTrue(RayScene.worthCompacting(100_000, 48_000), "about half, as the card usually says");
		assertTrue(RayScene.worthCompacting(1024, 768));
		assertTrue(!RayScene.worthCompacting(1024, 1000), "both round up to 1024: nothing saved");
		assertTrue(!RayScene.worthCompacting(1024, 1024));
		assertTrue(!RayScene.worthCompacting(1024, 2048), "a card that says larger is not believed");
		assertTrue(!RayScene.worthCompacting(1024, 0), "no answer");
		assertTrue(!RayScene.worthCompacting(1024, -1));
	}

	@Test
	void theCopySlabsBlocksHoldTheLargestStructureATracerTakes() throws ReflectiveOperationException {
		// (a structure of more quads than one list of indices covers, 2^18, is let go of rather than built)
		long largest = (1L << 18) * QUAD;
		assertTrue(largest <= longConstant("COPY_SLAB_BYTES"), "the most quads a structure may have fit one block: " + largest);
		// (and a patch of far terrain's vertices, and its records, a block of far terrain's slabs)
		assertTrue((1L << 18) * com.comedymonkey.aetheris.far.render.FarRayMesh.QUAD_BYTES <= RayScene.FAR_SLAB_BYTES, "far terrain's vertices");
		assertTrue((1L << 18) * com.comedymonkey.aetheris.far.render.FarRayMesh.RECORD_BYTES <= RayScene.FAR_SLAB_BYTES, "far terrain's records");
		// (one larger than a frame's share of the staging memory would wait at the head of the line for room that never
		// comes, and nothing after it would be built: it is built alone, first in its frame, with staging of its own)
		long share = longConstant("STAGING_BYTES") / constant("FRAMES");
		assertTrue(largest > share, "the share is smaller than the largest structure since RT-A8, so the way round it is needed");
		assertEquals(RayScene.ROOM_OWN, RayScene.room(0, largest, share, true), "first in its frame: built with memory of its own");
		assertEquals(RayScene.ROOM_LATER, RayScene.room(1000, largest, share, false), "after others: in a frame of its own, first");
	}

	@Test
	void aBuildTakesTheFramesShareWhileItFitsAndWaitsOtherwise() {
		long share = 1000;
		assertEquals(RayScene.ROOM_SHARED, RayScene.room(0, 400, share, true));
		assertEquals(RayScene.ROOM_SHARED, RayScene.room(600, 400, share, false), "to the last byte");
		assertEquals(RayScene.ROOM_LATER, RayScene.room(601, 400, share, false), "the next frame");
		assertEquals(RayScene.ROOM_SHARED, RayScene.room(1000, 0, share, false), "nothing to copy takes no room");
		assertEquals(RayScene.ROOM_SHARED, RayScene.room(0, share, share, true), "the whole share is still the share");
		assertEquals(RayScene.ROOM_OWN, RayScene.room(0, share + 1, share, true), "larger than all of it, first: its own");
		assertEquals(RayScene.ROOM_LATER, RayScene.room(0, share + 1, share, false), "larger, after another that took nothing");
	}

	private static long longConstant(String name) throws ReflectiveOperationException {
		Field field = RayScene.class.getDeclaredField(name);
		field.setAccessible(true);
		return field.getLong(null);
	}

	// ---- quads

	/** Quads of one block's top face, each with these flags, packed as the terrain's are (their records, after them, nought). */
	private static ByteBuffer quads(int... flags) {
		ByteBuffer quads = ByteBuffer.allocateDirect(flags.length * TerrainVertex.MESH_QUAD_BYTES).order(ByteOrder.nativeOrder());
		for (int quad = 0; quad < flags.length; quad++)
			for (int corner = 0; corner < 4; corner++)
				TerrainVertex.put(quads, quad * QUAD + corner * VERTEX, corner & 1, 1, corner >> 1, quad, 0, 0, 255, 255, 255, 128, 0, 240, 1, flags[quad]);
		return quads;
	}

	/** The material number of each quad from {@code at}: the tests number their quads by it. */
	private static int[] materials(long at, int quads) {
		int[] materials = new int[quads];
		for (int quad = 0; quad < quads; quad++)
			for (int corner = 0; corner < 4; corner++) {
				int material = MemoryUtil.memGetShort(at + (long) quad * QUAD + corner * VERTEX + 6) & 0xFFFF;
				assertEquals(corner == 0 ? material : materials[quad], material, "quad " + quad + "'s corners stay together");
				materials[quad] = material;
			}
		return materials;
	}

	@Test
	void stainedGlassColoursLightAndWaterAndPortalsDoNot() {
		ByteBuffer blended = quads(0, TerrainVertex.FLAG_FLUID, TerrainVertex.FLAG_CUTOUT, TerrainVertex.FLAG_RIFT, TerrainVertex.FLAG_FLUID | TerrainVertex.FLAG_EMITS, 0);
		long from = MemoryUtil.memAddress(blended);
		assertEquals(3, RayScene.tintedQuads(from, 6), "the glass, and the glass with holes; not water, a portal, or lava's surface");
		long to = allocate(3 * QUAD);
		RayScene.copyTinted(from, 6, to);
		assertArrayEquals(new int[] {0, 2, 5}, materials(to, 3), "in the order given");
		for (int i = 0; i < QUAD; i++)
			assertEquals(MemoryUtil.memGetByte(from + 2 * QUAD + i), MemoryUtil.memGetByte(to + QUAD + i), "copied as they are, byte " + i);
		assertEquals(0, RayScene.tintedQuads(from, 0));
	}

	@Test
	void aMovingStructuresQuadsAreCopiedThoseWithNoHolesFirstEachRunInTheOrderGiven() {
		ByteBuffer mesh = quads(0, TerrainVertex.FLAG_CUTOUT, 0, TerrainVertex.FLAG_CUTOUT | TerrainVertex.FLAG_EMITS, TerrainVertex.FLAG_FLUID);
		long from = MemoryUtil.memAddress(mesh);
		assertEquals(2, RayScene.holedQuads(from, 5), "a quad with holes is one whose first corner says so, whatever else it says");
		long to = allocate(5 * QUAD);
		assertEquals(to + 5 * QUAD, RayScene.copyHoledLast(from, 5, to), "where the copy ends: the stained glass goes on from there");
		assertArrayEquals(new int[] {0, 2, 4, 1, 3}, materials(to, 5));
		assertEquals(0, RayScene.holedQuads(from, 0));
		assertEquals(to, RayScene.copyHoledLast(from, 0, to));
	}

	// ---- the table the ray shader reads

	/**
	 * What the ray shader's quadAt finds for a ray that met triangle {@code primitive} of geometry {@code geometry} of the
	 * structure whose entry is at {@code entry}: the address of the vertices, the first vertex of the quad there, and the
	 * kind of geometry. (As TracedSun.SHADER has it, reading the entry as two uvec4: TraceShaderTest checks the layout.)
	 */
	private static long[] quadAt(long entry, int geometry, int primitive) throws ReflectiveOperationException {
		int[] first = new int[4], second = new int[4];
		for (int i = 0; i < 4; i++) {
			first[i] = MemoryUtil.memGetInt(entry + i * 4L);
			second[i] = MemoryUtil.memGetInt(entry + 16 + i * 4L);
		}
		int kind = first[3] >>> 2 * geometry & 3;
		int vertex = (kind == constant("KIND_HOLED") ? first[2] : 0) + (primitive >> 1) * 4;
		int[] address = kind == constant("KIND_TINTS") ? second : first;
		return new long[] {address[0] & 0xFFFFFFFFL | (long) address[1] << 32, vertex, kind};
	}

	@Test
	void theShaderFindsEachQuadOfEachGeometryWhereTheStructureHasIt() throws ReflectiveOperationException {
		int solid = constant("KIND_SOLID"), holed = constant("KIND_HOLED"), tints = constant("KIND_TINTS");
		long entry = allocate(constant("TABLE_ENTRY_BYTES"));
		long mesh = 0x0000_7F12_3456_7000L, glass = 0x0000_7FAB_CDEF_0100L;
		// (high addresses on purpose: both halves of each must come back)
		for (int solidQuads : new int[] {0, 5})
			for (int holedQuads : new int[] {0, 3})
				for (int tintedQuads : new int[] {0, 2}) {
					if (solidQuads + holedQuads + tintedQuads == 0)
						continue;
					String what = solidQuads + " solid, " + holedQuads + " with holes, " + tintedQuads + " stained glass";
					RayScene.tableEntry(entry, solidQuads + holedQuads > 0 ? mesh : 0, solidQuads * 4, RayScene.kinds(solidQuads, holedQuads, tintedQuads),
						tintedQuads > 0 ? glass : 0);
					// the geometries are built solid, with holes, stained glass, those with no quads left out
					List<int[]> geometries = new ArrayList<>();
					if (solidQuads > 0)
						geometries.add(new int[] {solid, solidQuads});
					if (holedQuads > 0)
						geometries.add(new int[] {holed, holedQuads});
					if (tintedQuads > 0)
						geometries.add(new int[] {tints, tintedQuads});
					for (int geometry = 0; geometry < geometries.size(); geometry++) {
						int kind = geometries.get(geometry)[0];
						for (int quad = 0; quad < geometries.get(geometry)[1]; quad++)
							for (int triangle = 0; triangle < 2; triangle++) {
								long[] found = quadAt(entry, geometry, quad * 2 + triangle);
								assertEquals(kind, found[2], what + ": geometry " + geometry + "'s kind");
								assertEquals(kind == tints ? glass : mesh, found[0], what + ": where geometry " + geometry + "'s vertices are");
								assertEquals((kind == holed ? solidQuads * 4 : 0) + quad * 4, found[1], what + ": quad " + quad + " of geometry " + geometry);
							}
					}
				}
	}

	@Test
	void anEntryOfNothingIsAllZeroWhateverWasThereBefore() throws ReflectiveOperationException {
		// (each frame's table is written over the one three frames before: an entry must leave nothing of that one's)
		long entry = allocate(constant("TABLE_ENTRY_BYTES"));
		MemoryUtil.memSet(entry, 0xFF, constant("TABLE_ENTRY_BYTES"));
		RayScene.tableEntry(entry, 0, 0, 0, 0);
		for (int i = 0; i < constant("TABLE_ENTRY_BYTES"); i++)
			assertEquals(0, MemoryUtil.memGetByte(entry + i), "a structure's entry leaves nothing of the last frame's: byte " + i);
	}

	@Test
	void aSetOfShapesEntrySaysWhereItsLooksAreAndIsToldFromAStructuresByItsMark() throws ReflectiveOperationException {
		int bytes = constant("TABLE_ENTRY_BYTES"), mark = constant("SHAPE_ENTRY");
		long entry = allocate(bytes);
		MemoryUtil.memSet(entry, 0xFF, bytes);
		long looks = 0x0000_7F12_3456_7800L;
		RayScene.shapeEntry(entry, looks);
		// read as the shader reads it: section[at] is xyzw, four words; the looks' address in x and y, the mark in w
		int[] first = new int[4], second = new int[4];
		for (int i = 0; i < 4; i++) {
			first[i] = MemoryUtil.memGetInt(entry + i * 4L);
			second[i] = MemoryUtil.memGetInt(entry + 16 + i * 4L);
		}
		assertEquals(looks, first[0] & 0xFFFFFFFFL | (long) first[1] << 32, "where this frame's looks are, both halves");
		assertEquals(0, first[2]);
		assertEquals(mark, first[3], "the mark where a structure's kinds are");
		assertArrayEquals(new int[4], second, "and nothing of the last frame's in the rest");
		// No structure's kinds have that bit: two bits a geometry, solid, holed and stained glass at most.
		int most = RayScene.kinds(5, 3, 2);
		assertEquals(0, most & mark, "a structure with every kind of geometry");
		assertTrue(Integer.bitCount(mark) == 1 && (mark & 0xFFFF) == 0, "one bit, far above the kinds");
		// and none known: the address is nothing, and the shader gives a mid grey
		RayScene.shapeEntry(entry, 0);
		assertEquals(0, MemoryUtil.memGetLong(entry));
		assertEquals(mark, MemoryUtil.memGetInt(entry + 12));
	}

	@Test
	void everyInstanceNumberFitsTheTwentyFourBitsVulkanGivesIt() throws ReflectiveOperationException {
		// (instanceCustomIndex is 24 bits; the shader finds a structure's entry by it)
		assertTrue(constant("MOST_INSTANCES") <= 1 << 24);
	}

	// ---- where structures are placed

	/** Where a packed position goes under the instance transform at {@code matrix}: the structure reads it as 0 to 1. */
	private static double[] placed(long matrix, short x, short y, short z) {
		double[] unit = {(x & 0xFFFF) / 65535.0, (y & 0xFFFF) / 65535.0, (z & 0xFFFF) / 65535.0, 1};
		double[] out = new double[3];
		for (int row = 0; row < 3; row++)
			for (int column = 0; column < 4; column++)
				out[row] += MemoryUtil.memGetFloat(matrix + (row * 4 + column) * 4L) * unit[column];
		return out;
	}

	@Test
	void aSectionsVertexLandsWhereItIsInTheWorldRelativeToTheCamera() {
		long matrix = allocate(48);
		long section = SectionKey.pack(-7, 4, 1250);
		// the camera at (-100.25, 70.5, 20005.75): the block it is in, and where in that block
		RayScene.placeSection(matrix, section, -101, 70, 20005, 0.75f, 0.5f, 0.75f);
		for (int i : new int[] {1, 2, 4, 6, 8, 9})
			assertEquals(0, MemoryUtil.memGetFloat(matrix + i * 4L), "a section is not turned: entry " + i + " is left as it was");
		for (float local : new float[] {-2, 0, 7.5f, 16, 18}) {
			double[] at = placed(matrix, TerrainVertex.packPosition(local), TerrainVertex.packPosition(local * 0.5f), TerrainVertex.packPosition(16 - local));
			assertEquals(-7 * 16 + local - -100.25, at[0], 1e-3, "east, for a vertex " + local + " into its section");
			assertEquals(4 * 16 + local * 0.5 - 70.5, at[1], 1e-3, "up");
			assertEquals(1250 * 16 + (16 - local) - 20005.75, at[2], 1e-3, "south");
		}
	}

	@Test
	void aMovingStructuresVertexIsTurnedAboutItsOwnOriginAndCarriedToWhereItWasPlaced() {
		long matrix = allocate(48);
		// a quarter turn about up (x goes to -z, z to x), and placed far out, the camera near it
		float[] turned = {0, 0, 1, 0, 1, 0, -1, 0, 0};
		StructureBook.Placement where = new StructureBook.Placement(turned, 30_000.5, 64.25, -12_000.125);
		double cameraX = 29_990, cameraY = 70, cameraZ = -12_010;
		RayScene.placeMoving(matrix, where, cameraX, cameraY, cameraZ);
		float[][] locals = {{0, 0, 0}, {1, 0, 0}, {0, 0, 1}, {3.5f, 2, -1.5f}, {-2, 18, 17}};
		for (float[] local : locals) {
			double[] at = placed(matrix, TerrainVertex.packPosition(local[0]), TerrainVertex.packPosition(local[1]), TerrainVertex.packPosition(local[2]));
			double wantX = local[2] + where.x() - cameraX, wantY = local[1] + where.y() - cameraY, wantZ = -local[0] + where.z() - cameraZ;
			String which = local[0] + ", " + local[1] + ", " + local[2];
			assertEquals(wantX, at[0], 2e-3, which + ": east");
			assertEquals(wantY, at[1], 2e-3, which + ": up");
			assertEquals(wantZ, at[2], 2e-3, which + ": south");
		}
	}

	@Test
	void aMovingStructureMayBeScaledAsWellAsTurned() {
		long matrix = allocate(48);
		float[] doubled = {2, 0, 0, 0, 2, 0, 0, 0, 2};
		RayScene.placeMoving(matrix, new StructureBook.Placement(doubled, 10, 20, 30), 10, 20, 30);
		double[] at = placed(matrix, TerrainVertex.packPosition(3), TerrainVertex.packPosition(-1), TerrainVertex.packPosition(0));
		assertEquals(6, at[0], 2e-3);
		assertEquals(-2, at[1], 2e-3);
		assertEquals(0, at[2], 2e-3, "its own origin stays where it was placed");
	}

	// ---- at the limit of instances (RT20)

	@Test
	void theShapesAndTheMovingStructuresHaveTheirPlacesBeforeTheSections() throws ReflectiveOperationException {
		int most = constant("MOST_INSTANCES");
		assertEquals(most - 3, RayScene.roomForSections(3, 0), "the entities, the block entities and Flywheel's parts: one each");
		assertEquals(most - 3 - 40, RayScene.roomForSections(3, 40), "and every moving structure placed");
		assertEquals(most, RayScene.roomForSections(0, 0));
		assertEquals(0, RayScene.roomForSections(3, most), "never less than none");
	}

	@Test
	void atTheLimitTheFarthestSectionsAreLeftOut() {
		// a line of sections running east from the camera's, and one far below it
		List<Long> keys = new ArrayList<>();
		for (int x = 0; x < 10; x++)
			keys.add(SectionKey.pack(x, 4, 0));
		keys.add(SectionKey.pack(0, -4, 0));
		long[] given = keys.stream().mapToLong(Long::longValue).toArray();
		long[] out = RayScene.farthest(given, given.length, 7, 0, 4, 0);
		// distances: 0..9 along the line, 8 below; room for seven keeps 0 to 6
		assertArrayEquals(new long[] {SectionKey.pack(7, 4, 0), SectionKey.pack(0, -4, 0), SectionKey.pack(8, 4, 0), SectionKey.pack(9, 4, 0)}, out,
			"those beyond the seventh nearest, nearest first; the one below is as far as the eighth along and comes before it by key");
		assertEquals(0, RayScene.farthest(given, given.length, 11, 0, 4, 0).length, "all fit: none left out");
		assertEquals(0, RayScene.farthest(given, given.length, 50, 0, 4, 0).length);
		assertEquals(11, RayScene.farthest(given, given.length, 0, 0, 4, 0).length, "no room: every one");
		assertEquals(2, RayScene.farthest(given, 5, 3, 0, 4, 0).length, "only the first count of the keys are counted");
	}

	@Test
	void whichSectionsAreLeftOutDoesNotDependOnTheOrderTheyComeIn() {
		java.util.Random random = new java.util.Random(7);
		long[] keys = new long[2000];
		for (int i = 0; i < keys.length; i++)
			keys[i] = SectionKey.pack(random.nextInt(81) - 40, random.nextInt(24) - 4, random.nextInt(81) - 40);
		long[] first = RayScene.farthest(keys, keys.length, 1500, 3, 4, -2);
		assertEquals(500, first.length);
		for (int round = 0; round < 5; round++) {
			for (int i = keys.length - 1; i > 0; i--) {
				int j = random.nextInt(i + 1);
				long swap = keys[i];
				keys[i] = keys[j];
				keys[j] = swap;
			}
			assertArrayEquals(first, RayScene.farthest(keys, keys.length, 1500, 3, 4, -2), "the same answer for the same sections in another order");
		}
		// and every one kept is no farther than every one left out
		java.util.Set<Long> left = new java.util.HashSet<>();
		long nearestLeft = Long.MAX_VALUE;
		for (long key : first) {
			left.add(key);
			nearestLeft = Math.min(nearestLeft, distance(key, 3, 4, -2));
		}
		for (long key : keys)
			if (!left.contains(key))
				assertTrue(distance(key, 3, 4, -2) <= nearestLeft, "a kept section farther than one left out");
	}

	private static long distance(long key, int x, int y, int z) {
		long dx = SectionKey.x(key) - x, dy = SectionKey.y(key) - y, dz = SectionKey.z(key) - z;
		return dx * dx + dy * dy + dz * dz;
	}

	// ---- far terrain (docs/phases/14-far-terrain-in-the-ray-scene.md)

	@Test
	void aPatchOfFarTerrainsVertexLandsWhereItIsInTheWorldRelativeToTheCamera() {
		long matrix = allocate(48);
		double cameraX = -12_345.25, cameraY = 71.5, cameraZ = 30_002.75;
		for (int level = 0; level <= 3; level++) {
			int blocks = com.comedymonkey.aetheris.far.render.FarMesher.COLUMNS << level;
			long originX = Math.floorDiv((long) cameraX, blocks) * blocks + 3L * blocks, originZ = Math.floorDiv((long) cameraZ, blocks) * blocks - 2L * blocks;
			RayScene.placeScaled(matrix, RayScene.farPlacement(level, originX, originZ), cameraX, cameraY, cameraZ);
			for (int column : new int[] {0, 13, 64})
				for (int y : new int[] {-64, 70, 319, 4095, -4096}) {
					// packed as far.render.FarRayMesh packs them
					short x = (short) (column * com.comedymonkey.aetheris.far.render.FarRayMesh.COLUMN_STEP),
						up = (short) ((y + com.comedymonkey.aetheris.far.FarTile.Y_BIAS) * com.comedymonkey.aetheris.far.render.FarRayMesh.Y_STEP),
						z = (short) ((64 - column) * com.comedymonkey.aetheris.far.render.FarRayMesh.COLUMN_STEP);
					double[] at = placed(matrix, x, up, z);
					String which = "level " + level + ", column " + column + ", height " + y;
					assertEquals(originX + ((long) column << level) - cameraX, at[0], 5e-3, which + ": east");
					assertEquals(y - cameraY, at[1], 5e-3, which + ": up");
					assertEquals(originZ + ((long) (64 - column) << level) - cameraZ, at[2], 5e-3, which + ": south");
				}
		}
	}

	@Test
	void theShaderFindsAFarPatchsQuadsAsOneGeometryOfItsOwnKind() throws ReflectiveOperationException {
		long entry = allocate(constant("TABLE_ENTRY_BYTES"));
		long mesh = 0x0000_7F55_0000_1200L;
		RayScene.tableEntry(entry, mesh, 0, constant("KIND_FAR"), 0);
		for (int quad = 0; quad < 5; quad++)
			for (int triangle = 0; triangle < 2; triangle++) {
				long[] found = quadAt(entry, 0, quad * 2 + triangle);
				assertEquals(constant("KIND_FAR"), found[2], "far terrain's kind");
				assertEquals(mesh, found[0], "its quads where the copy is");
				assertEquals(quad * 4L, found[1], "quad " + quad + "'s first vertex");
			}
		assertTrue(constant("KIND_FAR") != constant("KIND_HOLED") && constant("KIND_FAR") != constant("KIND_TINTS") && constant("KIND_FAR") < 4,
			"a kind of its own, in the two bits a geometry has");
	}
}
