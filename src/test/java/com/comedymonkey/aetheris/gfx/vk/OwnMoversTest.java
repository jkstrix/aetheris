package com.comedymonkey.aetheris.gfx.vk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.Test;

/**
 * A light's own moving parts (LMP19, the owner's decision, option 1): Flywheel's parts do not cast a light's shadow within
 * LampKeeping.OWN_MOVERS_REACH of it, so a Create machine's own lights shine past its own spinning parts, whose shadow swept
 * about faster than the lamps' steadying could follow. Which lights are marked as having such parts near them (the keeping
 * shader, as LampArithmetic restates it); that the margin it marks them with leaves no part a marked light's rays would
 * pass unmarked; that a marked light's two queries answer what the rule says; that a light not marked is asked as it was;
 * and the switch that puts back what was done before.
 */
class OwnMoversTest {
	/** A small quad round a point (a blade's corner, as near the lamp as it comes). */
	private static float[][] quadAt(float x, float y, float z) {
		float s = 0.01f;
		return new float[][] {{x - s, y, z - s}, {x + s, y, z - s}, {x + s, y, z + s}, {x - s, y, z + s}};
	}

	private static float[][] lamps(float[]... places) {
		float[][] all = new float[places.length][];
		for (int i = 0; i < places.length; i++)
			all[i] = new float[] {places[i][0], places[i][1], places[i][2], LampKeeping.HASH_REACH};
		return all;
	}

	@Test
	void aPartMarksTheLightsItComesNearAndNoOthers() {
		// a lamp on a machine's side, a fan's blade a block and a half from it; a street lamp eight blocks off
		float[][] lamps = lamps(new float[] {10.5f, 20.5f, 30.5f}, new float[] {18.5f, 20.5f, 30.5f});
		assertEquals(1L, LampArithmetic.ownMovers(quadAt(12f, 20.5f, 30.5f), lamps));
		// two and a half blocks off: not its own
		assertEquals(0L, LampArithmetic.ownMovers(quadAt(13f, 20.5f, 30.5f), lamps));
		// a long shaft running past both: both
		float[][] shaft = {{9f, 20.4f, 30.4f}, {20f, 20.4f, 30.4f}, {20f, 20.6f, 30.6f}, {9f, 20.6f, 30.6f}};
		assertEquals(3L, LampArithmetic.ownMovers(shaft, lamps));
		// a light given no reach (one terrain does not stop, sent no ray: lampAt's w below nothing) is never marked
		lamps[0][3] = -1;
		assertEquals(0L, LampArithmetic.ownMovers(quadAt(12f, 20.5f, 30.5f), lamps));
		// light 40's bit is in the second word
		float[][] many = new float[41][];
		for (int i = 0; i < 41; i++)
			many[i] = new float[] {i * 10f, 0, 0, i == 40 ? LampKeeping.HASH_REACH : -1};
		long marked = LampArithmetic.ownMovers(quadAt(401f, 0, 0), many);
		assertEquals(1L << 40, marked);
		assertTrue(LampArithmetic.ownMoversOf((int) marked, (int) (marked >>> 32), 40));
		assertFalse(LampArithmetic.ownMoversOf((int) marked, (int) (marked >>> 32), 8));
	}

	@Test
	void anyPartAnUnmarkedLightsRayWouldPassWithinTheReachMarksIt() {
		// The rays of a marked light leave Flywheel's parts out within OWN_MOVERS_REACH of where they start, anywhere on the
		// little ball (0.035 each way from the middle); the light is marked from its place as its picture is known by, to a
		// sixteenth of a block. So a part anywhere a ray could leave out must mark it: else an unmarked light would be
		// asked differently from the rule. Random lamps, starts, ways and places along the first OWN_MOVERS_REACH.
		Random random = new Random(19);
		for (int n = 0; n < 200_000; n++) {
			double lx = random.nextDouble() * 64, ly = random.nextDouble() * 64, lz = random.nextDouble() * 64;
			// (the light's place known to a sixteenth, as LampBook.LampKey rounds it)
			float[] known = {Math.round(lx * 16) / 16f, Math.round(ly * 16) / 16f, Math.round(lz * 16) / 16f, LampKeeping.HASH_REACH};
			double fx = lx + (random.nextDouble() - 0.5) * 0.07, fy = ly + (random.nextDouble() - 0.5) * 0.07, fz = lz + (random.nextDouble() - 0.5) * 0.07;
			double wx = random.nextGaussian(), wy = random.nextGaussian(), wz = random.nextGaussian(), length = Math.sqrt(wx * wx + wy * wy + wz * wz);
			double t = random.nextDouble() * LampKeeping.OWN_MOVERS_REACH;
			float px = (float) (fx + wx / length * t), py = (float) (fy + wy / length * t), pz = (float) (fz + wz / length * t);
			float[][] point = {{px, py, pz}, {px, py, pz}, {px, py, pz}, {px, py, pz}};
			assertEquals(1L, LampArithmetic.ownMovers(point, new float[][] {known}), "a part " + t + " along a ray of a lamp at " + lx + ", " + ly + ", " + lz);
		}
		// and a part near enough to be in a lamp's picture (within HASH_REACH, which no ray of the picture leaves) marks it,
		// so the picture and the rays within the sphere of a light not marked have no part to leave out
		assertTrue(LampKeeping.OWN_MOVERS_NEAR > LampKeeping.HASH_REACH);
		// (two blocks, the owner's)
		assertEquals(2.0f, LampKeeping.OWN_MOVERS_REACH);
		assertTrue(LampKeeping.OWN_MOVERS_NEAR < LampKeeping.OWN_MOVERS_REACH + 0.2f, "not marking lights far more than the reach off");
	}

	/** A face a ray meets: how far along it, and whether it is one of Flywheel's parts. */
	private record Face(float t, boolean part) {}

	/** The shader's blocked as far as which faces count: those with a bit in the mask, from queryFrom to reach. */
	private static boolean blocked(List<Face> faces, float queryFrom, float reach, int mask) {
		for (Face one : faces)
			if (one.t >= queryFrom && one.t <= reach && (mask & (one.part ? LampKeeping.MASK_PARTS : 0x07)) != 0)
				return true;
		return false;
	}

	/** The shader's lampBlocked and ownMoversBeyond, restated. */
	private static boolean lampBlocked(List<Face> faces, float queryFrom, float reach, int mask, boolean own) {
		if (!own)
			return blocked(faces, queryFrom, reach, mask);
		if (blocked(faces, queryFrom, reach, mask & ~LampKeeping.MASK_PARTS))
			return true;
		if ((mask & LampKeeping.MASK_PARTS) == 0 || reach <= LampKeeping.OWN_MOVERS_REACH)
			return false;
		return blocked(faces, Math.max(queryFrom, LampKeeping.OWN_MOVERS_REACH), reach, LampKeeping.MASK_PARTS);
	}

	@Test
	void aMarkedLightsTwoQueriesAnswerTheOwnersRule() {
		// stopped by anything but a part within OWN_MOVERS_REACH of the start; an unmarked light by anything at all
		Random random = new Random(1919);
		int stoppedOnlyByOwn = 0;
		for (int n = 0; n < 100_000; n++) {
			List<Face> faces = new ArrayList<>();
			for (int k = random.nextInt(4); k > 0; k--)
				faces.add(new Face(random.nextFloat() * 6, random.nextInt(3) == 0));
			float reach = 0.2f + random.nextFloat() * 6, queryFrom = random.nextBoolean() ? 0 : random.nextFloat();
			int mask = random.nextBoolean() ? 0x0F : 0x06;
			boolean rule = false, any = false;
			for (Face one : faces)
				if (one.t >= queryFrom && one.t <= reach && (mask & (one.part ? LampKeeping.MASK_PARTS : 0x07)) != 0) {
					any = true;
					rule |= !(one.part && one.t < LampKeeping.OWN_MOVERS_REACH);
				}
			assertEquals(rule, lampBlocked(faces, queryFrom, reach, mask, true), faces + " to " + reach + " from " + queryFrom);
			assertEquals(any, lampBlocked(faces, queryFrom, reach, mask, false));
			stoppedOnlyByOwn += any && !rule ? 1 : 0;
		}
		assertTrue(stoppedOnlyByOwn > 1000, "the cases that differ were tried");
	}

	@Test
	void theShadersLeaveAMarkedLightsOwnPartsOutAndAskEveryOtherLightAsBefore() throws ReflectiveOperationException {
		String rays = spaced(LampKeeping.RAY_SOURCE), keeping = spaced(LampKeeping.KEEPING_SOURCE), loop = spaced(VulkanShaderFiles.read("traced_light.comp"));
		// the numbers put in, alike in both shaders and the Java side
		assertTrue(rays.contains("const int OWN_MOVERS = " + LampKeeping.OWN_MOVERS + ";"));
		assertTrue(rays.contains("const float OWN_MOVERS_REACH = " + LampKeeping.OWN_MOVERS_REACH + ";"));
		assertTrue(rays.contains("const uint MASK_PARTS = " + LampKeeping.MASK_PARTS + "u;"));
		assertTrue(keeping.contains("const int OWN_MOVERS = " + LampKeeping.OWN_MOVERS + ", OWN_MOVER_JOB = " + LampKeeping.OWN_MOVER_JOB + ";"));
		assertTrue(keeping.contains("const float OWN_MOVERS_NEAR = " + LampKeeping.OWN_MOVERS_NEAR + ";"));
		Field parts = RayScene.class.getDeclaredField("MASK_PARTS");
		parts.setAccessible(true);
		assertEquals(parts.getInt(null), LampKeeping.MASK_PARTS, "Flywheel's parts' bit, as the tracer places them");
		assertFalse(rays.contains("%OWN") || rays.contains("%MASK_PARTS%") || keeping.contains("%OWN"), "every number put in");
		// the keeping shader: a part's quad marks each light it comes within OWN_MOVERS_NEAR of, and is not hashed into it
		assertTrue(keeping.contains("bool ownMover = shape && one.high.w == OWN_MOVER_JOB;"));
		assertTrue(keeping.contains("if (ownMover) { uint word = uint(OWN_MOVERS + (i >> 5)), bit = 1u << uint(i & 31); "
			+ "// (read first: the quads of a whole machine near one light would all have added to the one word at once) "
			+ "if (nearPoint(lowAll, highAll, lamp.xyz, OWN_MOVERS_NEAR) && (hashes.word[word] & bit) == 0u) atomicOr(hashes.word[word], bit); continue; }"));
		// the rays: the two words, none where the lamps are not kept this frame
		assertTrue(rays.contains("if (kept[at].window.w == 0) return uvec2(0u); KeptWords hashes = KeptWords(kept[at].grids.zw); "
			+ "return uvec2(hashes.word[uint(OWN_MOVERS)], hashes.word[uint(OWN_MOVERS + 1)]);"));
		assertTrue(rays.contains("return ((i < 32 ? marked.x >> uint(i) : marked.y >> uint(i - 32)) & 1u) != 0u;"));
		// a marked light: everything but the parts all the way, then the parts alone beyond OWN_MOVERS_REACH
		assertTrue(rays.contains("if (blocked(from, along, reach, true, false, mask & ~MASK_PARTS)) return true; "
			+ "return (mask & MASK_PARTS) != 0u && ownMoversBeyond(from, along, reach);"));
		assertTrue(rays.contains("if (reach <= OWN_MOVERS_REACH) return false; float before = queryFrom; queryFrom = max(before, OWN_MOVERS_REACH); "
			+ "bool met = blocked(from, along, reach, true, false, MASK_PARTS); queryFrom = before; return met;"));
		// the lamps' loop reads the words once a pixel, and each light's bit
		assertTrue(loop.contains("uvec2 ownMovers = ownMoversNear();"));
		assertTrue(loop.contains("pixelOwnMovers = ownMovers;") && loop.contains("bool own = ownMoversOf(pixelOwnMovers, i);"));
		// a light not marked: the very queries it had, the same masks (the thrown-down one unchanged, the other blocked itself)
		assertTrue(loop.contains("blockedThrownDown(from, along, reach, clear, own ? MASK_ALL & ~MASK_PARTS : MASK_ALL) || own && ownMoversBeyond(from, along, reach);"));
		assertTrue(rays.contains("if (!own) return blocked(from, along, reach, true, false, mask);"));
		// its picture left without the parts, for a marked light
		assertTrue(rays.contains("if (ownMoversOf(ownMoversNear(), frame.bases.z)) mask &= ~MASK_PARTS;"));
	}

	@Test
	void theJobsAreMarkedWhereTheShaderReadsThemAndTheSwitchPutsBackWhatWasDone() {
		// the keeping shader reads a job's high.w, the job's word at 60 (high at 48), which putJob leaves nothing
		java.nio.ByteBuffer job = java.nio.ByteBuffer.allocateDirect(LampKeeping.JOB_BYTES).order(java.nio.ByteOrder.nativeOrder());
		LampKeeping.putJob(org.lwjgl.system.MemoryUtil.memAddress(job), LampKeeping.JOB_CORNERS, 0, 10, true, 0x1000L, 0x2000L, new int[] {0, 0, 0}, new int[] {9, 9, 9}, 0,
			new float[12]);
		assertEquals(0, job.getInt(60));
		assertTrue(LampKeeping.OWN_MOVER_JOB != 0);
		String java = spaced(readJava("gfx/vk/LampKeeping.java"));
		assertTrue(java.contains("boolean ownMoversLeftOut = !ownMoversCast();"), "the switch read every frame, as the keeping is recorded");
		assertTrue(java.contains("if (set1.parts() && ownMoversLeftOut) MemoryUtil.memPutInt(jobsRegion + (long) jobCount * JOB_BYTES + 60, OWN_MOVER_JOB);"));
		assertTrue(java.contains("vkCmdFillBuffer(commandBuffer, hashes.handle(), (long) OWN_MOVERS * 4, 8, 0);"), "put back to nothing each frame");
		assertTrue(spaced(readJava("gfx/vk/RayScene.java")).contains("maskBuilt != MASK_MIRRORED_ONLY, maskBuilt == MASK_ENTITIES, maskBuilt == MASK_PARTS);"),
			"Flywheel's parts told apart as the tracer holds them");
		// the switch: off by default, today's behaviour back with it
		assertFalse(LampKeeping.ownMoversCast());
		System.setProperty(LampKeeping.OWN_MOVERS_CAST, "true");
		try {
			assertTrue(LampKeeping.ownMoversCast());
		} finally {
			System.clearProperty(LampKeeping.OWN_MOVERS_CAST);
		}
		assertEquals("aetheris.ownMoversCast", LampKeeping.OWN_MOVERS_CAST);
	}

	private static String spaced(String source) {
		return source.replaceAll("\\s+", " ");
	}

	private static String readJava(String path) {
		try {
			return Files.readString(Path.of(System.getProperty("aetheris.mainSources")).resolve("com/comedymonkey/aetheris").resolve(path));
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}
}
