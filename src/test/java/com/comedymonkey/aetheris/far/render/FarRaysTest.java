package com.comedymonkey.aetheris.far.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.gfx.api.GpuBuffer;
import com.comedymonkey.aetheris.gfx.api.GpuTexture;
import com.comedymonkey.aetheris.memory.MemoryBudget;
import com.comedymonkey.aetheris.shader.GlslPreprocessor;
import com.comedymonkey.aetheris.terrain.GeometryArena;
import com.comedymonkey.aetheris.terrain.SunTracer;
import com.comedymonkey.aetheris.testing.FakeDevice;

/**
 * What far terrain tells a ray tracer (FarTerrainRenderer.setTracer; docs/phases/14-far-terrain-in-the-ray-scene.md), played
 * through over a fake device with the made-up world and a tracer that writes down what it is told: which patches it is
 * given and how each is shown, as the game's own terrain covers chunks round the camera; the cover and the numbers given
 * with it every frame; that taking the tracer away lets go of everything, a new one is given everything without far
 * terrain being drawn again, and that far terrain switched off lets go of it all.
 */
class FarRaysTest {
	private static final GlslPreprocessor.SourceLoader SHADERS = path -> Optional.of("#version 460 core\nvoid main() {}\n");

	/** A tracer that writes down what far terrain tells it. */
	private static final class Recorder implements SunTracer {
		/** Each patch it holds: its quads, level and where its first column is. */
		final Map<Long, long[]> patches = new HashMap<>();
		final Map<Long, Integer> how = new HashMap<>();
		final List<String> events = new ArrayList<>();
		ByteBuffer cover;
		float coverBlocks, clearBlocks, topY = Float.NaN;
		int covers, maxY = Integer.MIN_VALUE;

		@Override
		public void farStored(long patch, ByteBuffer vertices, int quadCount, int level, long originX, long originZ) {
			assertEquals(quadCount * FarRayMesh.QUAD_BYTES, vertices.remaining(), "the whole of its quads, and nothing else");
			patches.put(patch, new long[] {quadCount, level, originX, originZ});
			for (int i = 0; i < quadCount * 4; i++)
				maxY = Math.max(maxY, (vertices.getShort(i * FarRayMesh.VERTEX_BYTES + 2) & 0xFFFF) / FarRayMesh.Y_STEP - com.comedymonkey.aetheris.far.FarTile.Y_BIAS);
			events.add("stored " + patch);
		}

		@Override
		public void farShown(long patch, int shown) {
			assertTrue(patches.containsKey(patch), "told how a patch it holds is shown");
			how.put(patch, shown);
		}

		@Override
		public void farReleased(long patch) {
			patches.remove(patch);
			how.remove(patch);
			events.add("released " + patch);
		}

		@Override
		public void farCover(ByteBuffer given, float coverBlocks, float clearBlocks, float topY) {
			covers++;
			cover = given == null ? null : ByteBuffer.allocate(given.capacity()).order(java.nio.ByteOrder.nativeOrder()).put(0, given, 0, given.capacity());
			this.coverBlocks = coverBlocks;
			this.clearBlocks = clearBlocks;
			this.topY = topY;
		}

		int shown(int shown) {
			return (int) how.values().stream().filter(value -> value == shown).count();
		}

		@Override
		public GeometryArena.BufferSource meshBuffers() {
			return null;
		}

		@Override
		public void sectionStored(long section, GpuBuffer meshBuffer, long meshOffset, int solidVertices, int holedVertices, ByteBuffer blended, int blendedCount) {}

		@Override
		public void sectionReleased(long section) {}

		@Override
		public void structureStored(long structure, ByteBuffer vertices, int vertexCount, ByteBuffer blended, int blendedCount) {}

		@Override
		public void structurePlaced(long structure, float[] rotation, double x, double y, double z) {}

		@Override
		public void structureReleased(long structure) {}

		@Override
		public GpuTexture depthImage(int width, int height) {
			return null;
		}

		@Override
		public GpuTexture mirrorImage() {
			return null;
		}

		@Override
		public void setEntities(ByteBuffer corners, int quadCount, double anchorX, double anchorY, double anchorZ) {}

		@Override
		public void setAtlas(ByteBuffer pixels, int width, int height) {}

		@Override
		public GpuTexture trace(double cameraX, double cameraY, double cameraZ, int cameraBlockX, int cameraBlockY, int cameraBlockZ, float cameraFractionX,
			float cameraFractionY, float cameraFractionZ, float towardsLightX, float towardsLightY, float towardsLightZ, float[] lightPlaces, int lightCount,
			float[] mirrorLight) {
			return null;
		}

		@Override
		public String stats() {
			return "recorder";
		}

		@Override
		public void close() {}
	}

	private static final double X = 8.5, Y = 90, Z = 8.5;
	/** The game's own terrain reaches two chunks; far terrain sixteen; columns are a block wide out to 64 blocks. */
	private static final int NEAR = 2, REACH = 16, DETAIL = 64;

	/** Runs frames until what the tracer holds has stood still a while. */
	private static void settle(FarTerrainRenderer far, Recorder tracer) throws InterruptedException {
		// (still only once it has been told something: the made-up world's tiles take a moment to come)
		int still = 0, events = -1;
		for (int i = 0; i < 20000 && still < 300; i++) {
			far.frame(X, Y, Z);
			still = tracer.events.size() == events && !tracer.events.isEmpty() ? still + 1 : 0;
			events = tracer.events.size();
			Thread.sleep(1);
		}
		assertTrue(still >= 300, "what the tracer holds never stood still: " + tracer.events.size() + " things told");
	}

	private static int level(long key) {
		return (int) (key >>> 56);
	}

	@Test
	void aTracerIsGivenWhatIsDrawnAndToldHowEachPatchIsShownAsTheGamesTerrainComesAndGoes() throws InterruptedException {
		FakeDevice fake = new FakeDevice(new MemoryBudget(1L << 31));
		try (FarTerrainRenderer far = new FarTerrainRenderer(fake, SHADERS); DevFarSource source = new DevFarSource()) {
			Recorder tracer = new Recorder();
			far.setTracer(tracer);
			assertTrue(far.inRays());
			far.want(source, true, 1, NEAR, REACH, DETAIL);
			settle(far, tracer);
			assertFalse(tracer.patches.isEmpty(), "patches were given");
			for (Map.Entry<Long, long[]> patch : tracer.patches.entrySet()) {
				long[] given = patch.getValue();
				int level = level(patch.getKey());
				assertEquals(level, given[1], "its level");
				// (the key holds x and z in 28 bits each; the first column is at the patch's number times its width)
				long x = patch.getKey() << 8 >> 36, z = patch.getKey() << 36 >> 36;
				assertEquals(x * (FarMesher.COLUMNS << level), given[2], "where its first column is, east");
				assertEquals(z * (FarMesher.COLUMNS << level), given[3], "and south");
				assertNotNull(tracer.how.get(patch.getKey()), "and how it is shown");
			}
			// with no chunk of the game's drawn, every patch is wholly far terrain's, and nothing is near to cover
			assertEquals(tracer.patches.size(), tracer.shown(SunTracer.FAR_WHOLE) + tracer.shown(SunTracer.FAR_HIDDEN));
			assertTrue(tracer.shown(SunTracer.FAR_WHOLE) > 0);
			assertEquals(2048, tracer.cover.capacity(), "the cover's bits, 128 chunks by 128");
			assertEquals((NEAR + 3) * 16, tracer.coverBlocks, "asked of chunks within the game's reach and three more");
			assertEquals(0, tracer.clearBlocks, "far terrain all round, even at the camera");
			assertEquals(tracer.maxY, tracer.topY, 1.0, "the highest far terrain given");
			int covers = tracer.covers;
			far.frame(X, Y, Z);
			assertEquals(covers + 1, tracer.covers, "the cover is given every frame");

			// the game draws the five chunks by five round the camera: near patches are covered in part, or wholly
			for (int z = -2; z <= 2; z++)
				for (int x = -2; x <= 2; x++)
					far.nearChunk(x, z, 1);
			FarCullMeasurements.awaitIdle(far, X, Y, Z);
			settle(far, tracer);
			assertTrue(tracer.shown(SunTracer.FAR_PARTLY_COVERED) > 0, "patches with some of the game's chunks in them are asked about where they meet");
			int bit = 2 * 128 + 2;
			assertTrue((tracer.cover.getInt(bit >> 5 << 2) >> (bit & 31) & 1) != 0, "chunk (2, 2) is marked in the cover given");
			// (the nearest chunk not drawn is the third from the camera's own, two chunks' width of covered ground between)
			assertEquals(32, tracer.clearBlocks, 1e-3, "no far terrain to meet within the ground the game draws all round");
			for (Map.Entry<Long, long[]> patch : tracer.patches.entrySet()) {
				long[] given = patch.getValue();
				int blocks = FarMesher.COLUMNS << level(patch.getKey());
				boolean inside = given[2] >= -32 && given[2] + blocks <= 48 && given[3] >= -32 && given[3] + blocks <= 48;
				if (inside)
					assertEquals(SunTracer.FAR_HIDDEN, tracer.how.get(patch.getKey()), "a patch wholly under the game's terrain is not in the rays' world");
			}

			// taken away: everything let go of, and the cover with it
			far.setTracer(null);
			assertTrue(tracer.patches.isEmpty(), "every patch let go of: " + tracer.events.size());
			assertEquals(null, tracer.cover);
			assertFalse(far.inRays());

			// another: given everything again, from the workers, without far terrain being drawn again
			long meshed = far.patchesMeshed();
			Recorder second = new Recorder();
			far.setTracer(second);
			settle(far, second);
			assertFalse(second.patches.isEmpty(), "the new tracer was given the patches");
			assertEquals(meshed, far.patchesMeshed(), "only their quads for the rays were made again; nothing was sent to be drawn");

			// far terrain switched off: let go of
			far.want(source, false, 1, NEAR, REACH, DETAIL);
			far.frame(X, Y, Z);
			assertTrue(second.patches.isEmpty(), "far terrain off lets go of everything given");
			assertEquals(null, second.cover);
		}
	}

	@Test
	void quadsForTheRaysOlderThanWhatIsDrawnAreNotGiven() {
		// (review FAR4: a job for the rays alone, started at version 3, finishing after the ordinary job for version 4 was
		// drawn, left the tracer with the older tiles)
		assertTrue(FarTerrainRenderer.raysCurrent(3, 3), "made from what is drawn");
		assertTrue(FarTerrainRenderer.raysCurrent(4, 3), "newer: its mesh is drawn as soon as it is sent");
		assertFalse(FarTerrainRenderer.raysCurrent(3, 4), "older than what is drawn");
		// (the counter wrapping)
		assertTrue(FarTerrainRenderer.raysCurrent(Integer.MIN_VALUE, Integer.MAX_VALUE));
		assertFalse(FarTerrainRenderer.raysCurrent(Integer.MAX_VALUE, Integer.MIN_VALUE));
	}
}
