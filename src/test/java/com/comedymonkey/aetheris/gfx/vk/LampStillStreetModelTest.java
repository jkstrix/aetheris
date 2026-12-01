package com.comedymonkey.aetheris.gfx.vk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.mesh.TerrainVertex;
import com.comedymonkey.aetheris.scene.SectionKey;

/**
 * What kept the lamps' pictures being made again in a still street (open item RT28, docs/phases/15-culling-the-lights.md),
 * and that nothing does now: frames of a still street of 63 lamps are played through the keeping's own CPU side
 * (LampKeeping.Slots: lookAt, chooseFaces, what the GPU tells three frames late) and a model of its GPU side made of the
 * keeping shader's own arithmetic as LampKeeping spells it out in Java (nearPoint, terrainHash, quadHash, the comparison).
 * <p>
 * In the street, sections near the lamps are built again several times a frame with the same blocks (the light levels in
 * their vertices changed: a lamp lit or put out near by builds every section round it again), the block entities' shapes
 * are taken again every game tick the same in another order, and a rotor turns beside a lamp, just outside the sphere its
 * picture is made in. As RT27 had it, every section built again near a lamp had the lamp's picture made again, and the
 * rotor, inside the box round the sphere that the shapes were hashed in, had its lamp's made again and again.
 */
class LampStillStreetModelTest {
	/** The frames the GPU's word comes back after (the frames in flight). */
	static final int LATE = 3;

	/** A terrain quad as the mesher keeps it: its four vertices, seven words each, and its kind (0 solid, 1 with holes, 2 glass). */
	record Quad(int[] words, int kind) {
		float[][] corners(long key) {
			float[][] corners = new float[4][3];
			for (int k = 0; k < 4; k++) {
				int xy = words[k * 7], zm = words[k * 7 + 1];
				corners[k][0] = SectionKey.x(key) * 16 + unpack(xy & 0xFFFF);
				corners[k][1] = SectionKey.y(key) * 16 + unpack(xy >>> 16);
				corners[k][2] = SectionKey.z(key) * 16 + unpack(zm & 0xFFFF);
			}
			return corners;
		}
	}

	static float unpack(int packed) {
		return packed / 65535.0f * (TerrainVertex.POSITION_MAX - TerrainVertex.POSITION_MIN) + TerrainVertex.POSITION_MIN;
	}

	static int pack(double withinSection) {
		return (int) Math.round((withinSection - TerrainVertex.POSITION_MIN) / (TerrainVertex.POSITION_MAX - TerrainVertex.POSITION_MIN) * 65535);
	}

	/** The faces of a box as terrain quads in its section's own places, with light words that can be changed apart. */
	static List<Quad> boxQuads(double x0, double y0, double z0, double x1, double y1, double z1, long key, int kind, int light) {
		List<Quad> quads = new ArrayList<>();
		for (double[][] face : LampKeepingModelTest.boxFaces(x0, y0, z0, x1, y1, z1, null)) {
			int[] words = new int[28];
			for (int k = 0; k < 4; k++) {
				words[k * 7] = pack(face[k][0] - SectionKey.x(key) * 16) | pack(face[k][1] - SectionKey.y(key) * 16) << 16;
				words[k * 7 + 1] = pack(face[k][2] - SectionKey.z(key) * 16) | 3 << 16;
				words[k * 7 + 2] = 0x12345678 + k;
				words[k * 7 + 3] = 0xFFFFFFFF;
				// block light, sky light and occlusion in the low three bytes, the flags (1: with holes) in the top
				words[k * 7 + 4] = light | (kind == 1 ? 1 : 0) << 24;
			}
			quads.add(new Quad(words, kind));
		}
		return quads;
	}

	static long keyOf(double x, double y, double z) {
		return SectionKey.pack((int) Math.floor(x / 16), (int) Math.floor(y / 16), (int) Math.floor(z / 16));
	}

	/** A model street: its lamps, the terrain's quads by section, and the shapes (block entities and a Flywheel rotor). */
	static final class Street {
		final List<double[]> lamps = new ArrayList<>();
		final Map<Long, List<Quad>> terrain = new HashMap<>();
		final Set<Long> waiting = new HashSet<>();
		final List<float[][]> shapes = new ArrayList<>();
		/** Where the rotor turns, beside lamp 5: its axis's middle. */
		double[] rotor;
		int light = 0x00F0F0;

		void addTerrain(double x0, double y0, double z0, double x1, double y1, double z1, int kind) {
			long key = keyOf((x0 + x1) / 2, (y0 + y1) / 2, (z0 + z1) / 2);
			terrain.computeIfAbsent(key, k -> new ArrayList<>()).addAll(boxQuads(x0, y0, z0, x1, y1, z1, key, kind, light));
		}

		/** Every section built again with the same blocks and new light levels (a lamp lit or put out near by). */
		void relight(Random random) {
			for (List<Quad> quads : terrain.values())
				for (Quad quad : quads)
					for (int k = 0; k < 4; k++)
						quad.words[k * 7 + 4] = quad.words[k * 7 + 4] & 0xFF000000 | random.nextInt(1 << 24);
		}
	}

	static Street street() {
		Street street = new Street();
		double floor = 65;
		for (double x = 2.5; x < 128; x += 4)
			for (double z : new double[] {41.5, 48.5}) {
				boolean post = ((int) x / 4) % 2 == 0;
				double y = post ? floor + 3.5 : floor + 0.75;
				if (street.lamps.size() == 63)
					break;
				street.lamps.add(new double[] {x, y, z});
				if (post) {
					// the post and arm (terrain), a pendant shade (a block entity's six faces) round the lamp
					street.addTerrain(x - 0.06, floor, z - 0.06, x + 0.06, y + 1.0, z + 0.06, 0);
					street.shapes.addAll(faces(x - 0.3, y + 0.25, z - 0.3, x + 0.3, y + 0.3, z + 0.3));
				} else {
					// the bollard's body (terrain), its lantern (with holes) and its cap (a block entity's)
					street.addTerrain(x - 0.25, floor, z - 0.25, x + 0.25, floor + 0.5, z + 0.25, 0);
					street.addTerrain(x - 0.2, floor + 0.55, z - 0.2, x + 0.2, floor + 0.95, z + 0.2, 1);
					street.shapes.addAll(faces(x - 0.28, floor + 1.0, z - 0.28, x + 0.28, floor + 1.06, z + 0.28));
				}
			}
		// the floor under the street, a slab of quads a section
		for (double x = 0; x < 128; x += 16) {
			street.addTerrain(x, floor - 1, 38, x + 16, floor, 48, 0);
			street.addTerrain(x, floor - 1, 48, x + 16, floor, 52, 0);
		}
		// (a hair more than the sphere and its margin from lamp 5's middle, and well inside the box round it)
		double[] five = street.lamps.get(5);
		street.rotor = new double[] {five[0] + 1.03, five[1], five[2]};
		return street;
	}

	static List<float[][]> faces(double x0, double y0, double z0, double x1, double y1, double z1) {
		List<float[][]> faces = new ArrayList<>();
		for (double[][] face : LampKeepingModelTest.boxFaces(x0, y0, z0, x1, y1, z1, null)) {
			float[][] corners = new float[4][3];
			for (int k = 0; k < 4; k++)
				for (int a = 0; a < 3; a++)
					corners[k][a] = (float) face[k][a];
			faces.add(corners);
		}
		return faces;
	}

	/** The rotor's two blades at a turn: two thin quads about the x axis through its middle (Flywheel's part, turned on the GPU). */
	static List<float[][]> rotor(double[] at, double angle) {
		List<float[][]> blades = new ArrayList<>();
		for (int blade = 0; blade < 2; blade++) {
			double a = angle + blade * Math.PI / 2, c = Math.cos(a) * 0.3, s = Math.sin(a) * 0.3;
			blades.add(new float[][] {{(float) at[0], (float) (at[1] - c), (float) (at[2] - s)}, {(float) (at[0] + 0.1), (float) (at[1] - c), (float) (at[2] - s)},
				{(float) (at[0] + 0.1), (float) (at[1] + c), (float) (at[2] + s)}, {(float) at[0], (float) (at[1] + c), (float) (at[2] + s)}});
		}
		return blades;
	}

	static float[] low(float[][] corners) {
		float[] low = {Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE};
		for (float[] corner : corners)
			for (int a = 0; a < 3; a++)
				low[a] = Math.min(low[a], corner[a]);
		return low;
	}

	static float[] high(float[][] corners) {
		float[] high = {-Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE};
		for (float[] corner : corners)
			for (int a = 0; a < 3; a++)
				high[a] = Math.max(high[a], corner[a]);
		return high;
	}

	/** A lamp's place to a sixteenth of a block, as the keeping shader is told it (LampKeeping.keyPlace, from the world's 0). */
	static float[] keyed(LampKeeping.LampKey key) {
		return new float[] {LampKeeping.keyPlace(key.x(), 0), LampKeeping.keyPlace(key.y(), 0), LampKeeping.keyPlace(key.z(), 0)};
	}

	/**
	 * The keeping's GPU side, as the keeping shader does it: the shapes' hash near each light, the terrain's near each
	 * picture looked at again, the comparison (what it tells the CPU, and whether each light's picture is believed), and the
	 * made hashes copied as a picture's first face is made.
	 */
	static final class Gpu {
		final int[] shapesNow = new int[LampKeeping.LAMPS], shapesMade = new int[LampKeeping.SLOTS], terrainNow = new int[LampKeeping.SLOTS],
			terrainMade = new int[LampKeeping.SLOTS];
		final boolean[] trust = new boolean[LampKeeping.LAMPS];

		void shapes(List<float[][]> shapes, LampKeeping.LampKey[] keys) {
			java.util.Arrays.fill(shapesNow, 0);
			for (int i = 0; i < keys.length; i++) {
				float[] lamp = keyed(keys[i]);
				for (float[][] quad : shapes)
					if (LampKeeping.nearPoint(low(quad), high(quad), lamp, LampKeeping.HASH_REACH))
						shapesNow[i] += LampKeeping.quadHash(quad, lamp);
			}
		}

		void terrain(LampKeeping.Slots slots, int slot, Street street) {
			terrainNow[slot] = 0;
			float[] lamp = keyed(slots.slots[slot].lamp);
			for (long key : slots.sectionsNear(slot)) {
				List<Quad> quads = street.terrain.get(key);
				if (quads == null)
					continue;
				for (Quad quad : quads) {
					float[][] corners = quad.corners(key);
					if (LampKeeping.nearPoint(low(corners), high(corners), lamp, LampKeeping.HASH_REACH))
						terrainNow[slot] += LampKeeping.terrainHash(quad.words(), quad.kind(), SectionKey.x(key), SectionKey.y(key), SectionKey.z(key));
				}
			}
		}

		/** The comparison: each picture's bits out of date, for the CPU; and which lights' pictures are believed. */
		int[] compare(int[] slotOf, boolean[] ready) {
			int[] stale = new int[LampKeeping.SLOTS];
			for (int i = 0; i < slotOf.length; i++) {
				trust[i] = false;
				int s = slotOf[i];
				if (s == LampKeeping.NO_SLOT)
					continue;
				int bits = (shapesNow[i] != shapesMade[s] ? LampKeeping.STALE_SHAPES : 0) | (terrainNow[s] != terrainMade[s] ? LampKeeping.STALE_TERRAIN : 0);
				stale[s] |= bits;
				trust[i] = ready[i] && bits == 0;
			}
			return stale;
		}

		void firstFace(int light, int slot) {
			shapesMade[slot] = shapesNow[light];
			terrainMade[slot] = terrainNow[slot];
		}
	}

	/** What a run of frames came to. */
	record Played(int faces, int distrusted, int lightFrames, int notReady) {}

	/**
	 * Plays {@code frames} frames of the street from {@code first}, as record does them: the lights' slots; sections built
	 * again (told to the slots), the terrain near the pictures to look at again, the shapes and the comparison, the faces to
	 * make; and three frames later what the comparison said. {@code change} is called before each frame to change the
	 * world, with the frame's number.
	 */
	static Played play(LampKeeping.Slots slots, Gpu gpu, Street street, int first, int frames, java.util.function.IntConsumer change,
		ArrayDeque<Object[]> told) {
		int faces = 0, distrusted = 0, lightFrames = 0, notReady = 0;
		for (int frame = first; frame < first + frames; frame++) {
			change.accept(frame);
			// what the GPU said of the frame LATE before
			while (!told.isEmpty() && (int) told.peekFirst()[0] <= frame - LATE) {
				Object[] word = told.pollFirst();
				int when = (int) word[0];
				int[] stale = (int[]) word[1];
				for (int s = 0; s < LampKeeping.SLOTS; s++) {
					if ((stale[s] & LampKeeping.STALE_SHAPES) != 0)
						slots.shapesChanged(s, when);
					if ((stale[s] & LampKeeping.STALE_TERRAIN) != 0)
						slots.terrainChanged(s, when);
				}
				for (int s = 0; s < LampKeeping.SLOTS; s++)
					if (slots.slots[s].lamp != null)
						slots.seen(s, when, 12);
			}
			int lights = street.lamps.size();
			int[] slotOf = new int[lights];
			LampKeeping.LampKey[] keys = new LampKeeping.LampKey[lights];
			float[] places = new float[lights * 4];
			for (int i = 0; i < lights; i++) {
				double[] at = street.lamps.get(i);
				keys[i] = LampKeeping.LampKey.of(at[0], at[1], at[2], 15);
				slotOf[i] = slots.slotFor(keys[i], at[0], at[1], at[2], frame);
				for (int a = 0; a < 3; a++)
					places[i * 4 + a] = (float) (at[a] - 64);
				places[i * 4 + 3] = 15;
			}
			List<Integer> looked = slots.lookAt(slotOf, street.waiting::contains, s -> true);
			for (int s : looked)
				gpu.terrain(slots, s, street);
			gpu.shapes(street.shapes, keys);
			boolean[] ready = new boolean[lights];
			for (int i = 0; i < lights; i++) {
				ready[i] = slotOf[i] != LampKeeping.NO_SLOT && slots.ready(slotOf[i]);
				notReady += ready[i] ? 0 : 1;
			}
			int[] stale = gpu.compare(slotOf, ready);
			List<int[]> made = slots.chooseFaces(slotOf, places, lights, frame, false);
			for (int[] face : made)
				if (face[2] == 0)
					gpu.firstFace(face[0], face[1]);
			faces += made.size();
			for (int i = 0; i < lights; i++) {
				lightFrames++;
				distrusted += gpu.trust[i] ? 0 : 1;
			}
			told.addLast(new Object[] {frame, stale});
			slots.endFrame();
		}
		return new Played(faces, distrusted, lightFrames, notReady);
	}

	/** Sections near lamps built again this frame with the same blocks: told to the slots, as TracedSun tells LampKeeping. */
	static void rebuildNearLamps(LampKeeping.Slots slots, Street street, Random random, int count) {
		List<Long> keys = new ArrayList<>(street.terrain.keySet());
		for (int n = 0; n < count; n++)
			slots.sectionChanged(keys.get(random.nextInt(keys.size())));
	}

	@Test
	void aStillStreetWhoseSectionsAreBuiltAgainEveryFrameAndWhoseShapesAreTakenAgainHasNoPictureMadeAgain() {
		Street street = street();
		assertEquals(63, street.lamps.size());
		Random random = new Random(28);
		LampKeeping.Slots slots = new LampKeeping.Slots();
		Gpu gpu = new Gpu();
		ArrayDeque<Object[]> told = new ArrayDeque<>();
		// arriving: every picture made (63 lamps, six faces each, two a frame), with sections built again and shapes taken
		// again all the while
		List<float[][]> turning = new ArrayList<>();
		java.util.function.IntConsumer still = frame -> {
			street.relight(random);
			rebuildNearLamps(slots, street, random, 4);
			street.shapes.removeAll(turning);
			turning.clear();
			turning.addAll(rotor(street.rotor, frame * 0.21));
			street.shapes.addAll(turning);
			Collections.shuffle(street.shapes, random);
		};
		Played arriving = play(slots, gpu, street, 1, 260, still, told);
		assertTrue(arriving.faces() >= 63 * 6, "every picture made on arriving: " + arriving.faces());
		// standing still: no face made, every light's picture believed every frame
		Played standing = play(slots, gpu, street, 261, 1200, still, told);
		assertEquals(0, standing.faces(), "faces made standing still");
		assertEquals(0, standing.distrusted(), "lights' pictures not believed standing still");
		assertEquals(0, standing.notReady());
		assertEquals(0, slots.begun[LampKeeping.CAUSE_SHAPES] + slots.begun[LampKeeping.CAUSE_TERRAIN] + slots.begun[LampKeeping.CAUSE_SECTION]);
		// The causes, as they stood. (1) The rotor is outside the sphere its lamp's picture is made in, and inside the box
		// round it in which RT27 hashed the shapes: its hash for the lamp changed every frame.
		double[] five = street.lamps.get(5);
		float[] lamp = {(float) five[0], (float) five[1], (float) five[2]};
		int before = 0, after = 0;
		for (float[][] blade : rotor(street.rotor, 0.4)) {
			float[] lo = low(blade), hi = high(blade);
			boolean inBox = true;
			for (int a = 0; a < 3; a++)
				inBox &= lo[a] <= lamp[a] + LampKeeping.NEAR_REACH + LampKeeping.NEAR_MARGIN && hi[a] >= lamp[a] - LampKeeping.NEAR_REACH - LampKeeping.NEAR_MARGIN;
			before += inBox ? 1 : 0;
			after += LampKeeping.nearPoint(lo, hi, keyed(LampKeeping.LampKey.of(five[0], five[1], five[2], 15)), LampKeeping.HASH_REACH) ? 1 : 0;
		}
		assertEquals(2, before, "RT27's box held the rotor");
		assertEquals(0, after, "the sphere does not");
		// (2) By the switch to compare (RT27's rule: any section built again near a lamp has its picture made again), the
		// same still frames make pictures again all the time, and leave lamps' rays sent whole while they are made.
		slots.remakeOnSectionChange = true;
		Played asBefore = play(slots, gpu, street, 1461, 600, still, told);
		slots.remakeOnSectionChange = false;
		System.out.printf(java.util.Locale.ROOT, "a still street, 63 lamps, four sections near lamps built again a frame: by RT27's rule %.2f faces made a frame, "
			+ "%.1f lights a frame not read; now %.2f and %.1f%n", asBefore.faces() / 600.0, asBefore.notReady() / 600.0, standing.faces() / 1200.0,
			standing.notReady() / 1200.0);
		assertTrue(asBefore.faces() > 300 && asBefore.notReady() > 600, "RT27's rule made pictures again: " + asBefore);
	}

	@Test
	void aBlockPlacedByALampAndACreatureByOneAreNotBelievedFromThatVeryFrameAndTheirPicturesAreMadeAgain() {
		Street street = street();
		Random random = new Random(5);
		LampKeeping.Slots slots = new LampKeeping.Slots();
		Gpu gpu = new Gpu();
		ArrayDeque<Object[]> told = new ArrayDeque<>();
		play(slots, gpu, street, 1, 260, frame -> {}, told);
		double[] lamp = street.lamps.get(10);
		LampKeeping.LampKey key = LampKeeping.LampKey.of(lamp[0], lamp[1], lamp[2], 15);
		int slot = slots.byLamp.get(key);
		assertTrue(slots.ready(slot));
		// a block placed against the lamp: its section built again with a new quad in the sphere; that very frame the
		// lamp's picture is not believed, and it is made again
		int[] placedAt = {300};
		Played placing = play(slots, gpu, street, 261, 60, frame -> {
			if (frame == placedAt[0]) {
				street.addTerrain(lamp[0] + 0.5, lamp[1] - 0.5, lamp[2] - 0.5, lamp[0] + 1.5, lamp[1] + 0.5, lamp[2] + 0.5, 0);
				slots.sectionChanged(keyOf(lamp[0] + 1, lamp[1], lamp[2]));
			}
		}, told);
		assertTrue(placing.faces() >= 6 && placing.faces() <= 12, "the one picture made again: " + placing.faces());
		assertEquals(1, slots.begun[LampKeeping.CAUSE_TERRAIN]);
		assertTrue(slots.ready(slot));
		// the frame it was placed in: not believed at once (the comparison, the same frame)
		Played oneFrame = play(slots, gpu, street, 321, 1, frame -> {
			street.addTerrain(lamp[0] - 1.5, lamp[1] - 0.5, lamp[2] - 0.5, lamp[0] - 0.5, lamp[1] + 0.5, lamp[2] + 0.5, 0);
			slots.sectionChanged(keyOf(lamp[0] - 1, lamp[1], lamp[2]));
		}, told);
		assertEquals(1, oneFrame.distrusted(), "the lamp's picture not believed the frame the block was placed");
		play(slots, gpu, street, 322, 30, frame -> {}, told);
		// a creature standing by a lamp, its quads moving every frame: never believed while it moves there, and made again
		// at longer and longer waits; believed again once it has gone and the picture is made again
		List<float[][]> creature = new ArrayList<>();
		Played moving = play(slots, gpu, street, 352, 200, frame -> {
			street.shapes.removeAll(creature);
			creature.clear();
			double sway = 0.05 * Math.sin(frame * 0.3);
			creature.addAll(faces(lamp[0] + 0.4 + sway, lamp[1] - 1.8, lamp[2] - 0.3, lamp[0] + 1.0 + sway, lamp[1] + 0.1, lamp[2] + 0.3));
			street.shapes.addAll(creature);
		}, told);
		// (not quite every frame: near the ends of its sway it moves less than a 64th of a block in a frame, and its quads
		// hash the same, rightly)
		assertTrue(moving.distrusted() >= 170, "its lamp's picture not believed while it moves by it: " + moving.distrusted());
		assertTrue(moving.faces() < 60, "made again at longer waits: " + moving.faces());
		street.shapes.removeAll(creature);
		play(slots, gpu, street, 552, 400, frame -> {}, told);
		Played gone = play(slots, gpu, street, 952, 60, frame -> {}, told);
		assertEquals(0, gone.distrusted());
		assertEquals(0, gone.faces());
		assertTrue(slots.mostBegun().contains("the lamp at"));
	}

	@Test
	void aPictureIsNotReadWhileASectionNearItWaitsToBeBuiltAndIsBelievedOnceItIsIfItHoldsTheSame() {
		Street street = street();
		LampKeeping.Slots slots = new LampKeeping.Slots();
		Gpu gpu = new Gpu();
		ArrayDeque<Object[]> told = new ArrayDeque<>();
		play(slots, gpu, street, 1, 260, frame -> {}, told);
		double[] lamp = street.lamps.get(20);
		int slot = slots.byLamp.get(LampKeeping.LampKey.of(lamp[0], lamp[1], lamp[2], 15));
		long key = keyOf(lamp[0], lamp[1] - 2, lamp[2]);
		// stored again: waiting to be built for three frames, then built with the same blocks
		Played waiting = play(slots, gpu, street, 261, 3, frame -> {
			street.waiting.add(key);
			slots.sectionChanged(key);
		}, told);
		assertFalse(slots.ready(slot));
		assertEquals(LampKeeping.WHY_WAITING, slots.why(slot));
		assertTrue(waiting.notReady() >= 3);
		assertFalse(slots.wanted(slot, 264), "no picture begun while the rays' world lacks the section");
		street.waiting.remove(key);
		Played built = play(slots, gpu, street, 264, 30, frame -> {
			if (frame == 264)
				slots.sectionChanged(key);
		}, told);
		assertTrue(slots.ready(slot));
		assertEquals(0, built.faces(), "the same blocks: the same picture");
		assertEquals(0, built.distrusted());
	}

	@Test
	void aTerrainQuadsHashTakesWhatALampsRayAsksOfItAndNotItsLight() {
		long key = SectionKey.pack(3, 4, -2);
		Quad holed = boxQuads(50, 70, -30, 51, 71, -29, key, 1, 0x00F0F0).get(0), solid = boxQuads(50, 70, -30, 51, 71, -29, key, 0, 0x00F0F0).get(0);
		int base = LampKeeping.terrainHash(holed.words(), 1, 3, 4, -2);
		int[] words = holed.words().clone();
		// its light levels and occlusion: the same
		for (int k = 0; k < 4; k++)
			words[k * 7 + 4] = words[k * 7 + 4] & 0xFF000000 | 0x000102;
		assertEquals(base, LampKeeping.terrainHash(words, 1, 3, 4, -2));
		// its tint, its normal and the atlas's opposite corner: not read by a lamp's ray
		words[3] = 0x11223344;
		words[5] = 0x55667788;
		words[6] = 0x7FFF7FFF;
		assertEquals(base, LampKeeping.terrainHash(words, 1, 3, 4, -2));
		// where it is, where in the atlas it is read (it has holes), what it is made of, its flags, its kind, its section: not
		int[] moved = holed.words().clone();
		moved[0] += 1;
		assertNotEquals(base, LampKeeping.terrainHash(moved, 1, 3, 4, -2));
		int[] read = holed.words().clone();
		read[2] += 1;
		assertNotEquals(base, LampKeeping.terrainHash(read, 1, 3, 4, -2));
		int[] made = holed.words().clone();
		made[1] += 1 << 16;
		assertNotEquals(base, LampKeeping.terrainHash(made, 1, 3, 4, -2));
		int[] flags = holed.words().clone();
		flags[4] |= 8 << 24;
		assertNotEquals(base, LampKeeping.terrainHash(flags, 1, 3, 4, -2));
		assertNotEquals(base, LampKeeping.terrainHash(holed.words(), 2, 3, 4, -2));
		assertNotEquals(base, LampKeeping.terrainHash(holed.words(), 1, 3, 4, -1));
		// a solid quad's atlas place and material are not read by a ray (it stops it wherever it is met)
		int solidBase = LampKeeping.terrainHash(solid.words(), 0, 3, 4, -2);
		int[] retextured = solid.words().clone();
		retextured[2] += 99;
		retextured[1] += 5 << 16;
		assertEquals(solidBase, LampKeeping.terrainHash(retextured, 0, 3, 4, -2));
		// and a shape's hash for a lamp is of its corners from the lamp to a 64th: the same from a lamp's place given a little
		// off by the floats, and the same however its quads come in order (it is a sum)
		float[][] quad = {{1.0625f, 2, 3}, {1.0625f, 2.5f, 3}, {1.5f, 2.5f, 3}, {1.5f, 2, 3}};
		assertEquals(LampKeeping.quadHash(quad, new float[] {0.5f, 2.5f, 3.5f}), LampKeeping.quadHash(quad, new float[] {0.500004f, 2.499996f, 3.500003f}));
	}

	@Test
	void theKeepingShaderHashesAndComparesAsTheJavaSideHasIt() {
		String keeping = LampKeeping.KEEPING_SOURCE.replaceAll("\\s+", " ");
		// the sphere, not the box round it, for the shapes near each light; from the light's place as its picture is known by
		assertTrue(keeping.contains("bool near = byBox ? all(lessThanEqual(lowAll, lamp.xyz + lamp.w + 0.03)) && all(greaterThanEqual(highAll, lamp.xyz - lamp.w - 0.03)) : nearPoint(lowAll, highAll, lamp.xyz, lamp.w);"));
		assertTrue(keeping.contains("if (near) atomicAdd(hashes.word[i], h);"));
		assertTrue(keeping.contains("vec3 off = max(max(low - point, point - high), vec3(0.0)); return dot(off, off) < reach * reach;"));
		// the terrain's: from the words, its kind by where its quads with holes begin, into the picture's word
		assertTrue(keeping.contains("uint quadKind = one.where.w != 0u ? 2u : q >= one.where.z ? 1u : 0u; "
			+ "atomicAdd(hashes.word[uint(TERRAIN_NOW) + one.head.w], terrainHash(vertices, q, quadKind, one.low.xyz));"));
		assertTrue(keeping.contains("h = mixed(h ^ (vertices.word[at + 1u] & (kind == 1u ? 0xFFFFFFFFu : 0xFFFFu)) * 0x85ebca6bu);"));
		assertTrue(keeping.contains("if (kind == 1u) h = mixed(h ^ (vertices.word[q * 28u + 4u] >> 24));"));
		// the comparison: both, into one word a light the rays read, and told to the CPU by the picture and by the light
		assertTrue(keeping.contains("trusted = (kept[at].lamp[i].ready & ENTRY_READY) != 0u && stale == 0u ? TRUST_PICTURE : 0u;"));
		// (and the volume, where one is held, only while the shapes in its reach are those it was made with)
		assertTrue(keeping.contains("if (hashes.word[uint(REACH_NOW) + i] != hashes.word[uint(REACH_MADE) + slot]) told.word[slot] = stale | STALE_REACH; else if (trusted != 0u) trusted |= TRUST_VOLUME;"));
		assertTrue(keeping.contains("hashes.word[uint(TRUST) + i] = trusted;"));
		String rays = LampKeeping.RAY_SOURCE.replaceAll("\\s+", " ");
		assertTrue(rays.contains("uint trust = hashes.word[uint(TRUST + i)]; if ((trust & TRUST_PICTURE) == 0u) return -1;"));
		// (a creature near the lamp: its picture made without the creatures, and they asked of apart, RT28's fourth round)
		assertTrue(keeping.contains("if (trusted != 0u && hashes.word[uint(MOVERS) + i] != 0u) trusted |= TRUST_MOVERS;"));
		assertTrue(keeping.contains("bool creature = one.head.w == 2u && (kept[at].feedback.z & FLAG_MOVERS_IN) == 0u;"));
		assertTrue(keeping.contains("bool mover = creature || shape && (kept[at].lamp[i].ready & ENTRY_APART) != 0u;"));
		assertTrue(keeping.contains("if (near && mover) { atomicOr(hashes.word[uint(MOVERS) + i], 1u);"));
		assertTrue(keeping.contains("atomicMin(hashes.word[box + uint(a)], floatBitsToUint(max(lowAll[a], 0.0))); "
			+ "atomicMax(hashes.word[box + uint(3 * KEPT_LAMPS + a)], floatBitsToUint(max(highAll[a], 0.0))); } } else if (near) atomicAdd(hashes.word[i], h);"));
		assertTrue(rays.contains("hashes.word[uint(SHAPES_MADE + frame.bases.y)] = hashes.word[uint(frame.bases.z)]; "
			+ "hashes.word[uint(TERRAIN_MADE + frame.bases.y)] = hashes.word[uint(TERRAIN_NOW + frame.bases.y)];"));
		// the words' places, one after another
		assertEquals(LampKeeping.LAMPS, LampKeeping.SHAPES_MADE);
		assertEquals(LampKeeping.TRUST + LampKeeping.LAMPS, LampKeeping.SEEN);
		assertEquals(LampKeeping.SEEN + LampKeeping.LAMPS, LampKeeping.REACH_NOW);
		assertEquals(LampKeeping.REACH_NOW + LampKeeping.LAMPS, LampKeeping.REACH_MADE);
		assertEquals(LampKeeping.REACH_MADE + LampKeeping.SLOTS, LampKeeping.MOVERS);
		assertEquals(LampKeeping.MOVERS + LampKeeping.LAMPS, LampKeeping.MOVER_BOX);
		assertEquals(LampKeeping.MOVER_BOX + 6 * LampKeeping.LAMPS, LampKeeping.BINS);
		assertEquals(LampKeeping.BINS + LampKeeping.SLOTS * LampKeeping.BIN_WORDS, LampKeeping.COUNTS);
		assertEquals(LampKeeping.COUNTS + LampKeeping.COUNT_KINDS * LampKeeping.COUNT_SPREAD, LampKeeping.HASH_WORDS);
		// (the rays count each light's groups of pixels in the card's own memory, copied out after them to what the CPU reads)
		assertTrue(LampKeeping.RAY_SOURCE.contains("const int SEEN = " + LampKeeping.SEEN + ";"));
		assertEquals(LampKeeping.TOLD_SEEN + LampKeeping.LAMPS, LampKeeping.TOLD_COUNTS);
		assertEquals(LampKeeping.TOLD_COUNTS + LampKeeping.COUNT_KINDS * LampKeeping.COUNT_SPREAD, LampKeeping.TOLD_WORDS);
		// a job that hashes terrain: its words where the shader reads them
		java.nio.ByteBuffer job = java.nio.ByteBuffer.allocateDirect(LampKeeping.JOB_BYTES).order(java.nio.ByteOrder.nativeOrder());
		LampKeeping.putTerrainJob(org.lwjgl.system.MemoryUtil.memAddress(job), 17, 2048, 100, 0x1234_5678_9ABCL, 40, true, new int[] {3, -4, 5},
			new float[] {1, 0, 0, 2, 0, 1, 0, 3, 0, 0, 1, 4}, new float[] {10.5f, 20.25f, 30.0625f});
		assertEquals(LampKeeping.JOB_TERRAIN, job.getInt(0));
		assertEquals(2048, job.getInt(4));
		assertEquals(100, job.getInt(8));
		assertEquals(17, job.getInt(12));
		assertEquals(0x1234_5678_9ABCL, job.getLong(16));
		assertEquals(40, job.getInt(24));
		assertEquals(1, job.getInt(28));
		assertEquals(-4, job.getInt(36));
		assertEquals(20.25f, job.getFloat(52));
		assertEquals(LampKeeping.HASH_REACH, job.getFloat(60));
		assertEquals(4f, job.getFloat(64 + 11 * 4));
	}
}
