package com.comedymonkey.aetheris.far.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import java.util.Set;

import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.gfx.api.BufferDesc;
import com.comedymonkey.aetheris.gfx.api.BufferUsage;
import com.comedymonkey.aetheris.gfx.api.FramebufferDesc;
import com.comedymonkey.aetheris.gfx.api.GpuBuffer;
import com.comedymonkey.aetheris.gfx.api.GpuFramebuffer;
import com.comedymonkey.aetheris.gfx.api.TextureDesc;
import com.comedymonkey.aetheris.gfx.api.TextureFormat;
import com.comedymonkey.aetheris.memory.MemoryBudget;
import com.comedymonkey.aetheris.memory.MemoryCategory;
import com.comedymonkey.aetheris.shader.GlslPreprocessor;
import com.comedymonkey.aetheris.testing.FakeDevice;

/**
 * How far terrain is drawn into the G-buffer (FarTerrainRenderer.draw; docs/phases/15-far-terrain-culling-and-shader.md),
 * played through over the fake device with the made-up world, the game's terrain drawing the chunks round the camera:
 * <ul>
 * <li>a call for each of the two shaders, each of the arena's buffers and each 192 blocks of distance, those that may
 * leave fragments out first, each patch's commands together and its curtains apart, nearest first within each call, and
 * the triangles said are the triangles sent; every patch given the shader that leaves nothing out would have had nothing
 * left out of it by the shader's own rules, at every place and pixel tried;</li>
 * <li>curtains sent only along the lines where a chunk is cut;</li>
 * <li>far terrain off draws nothing; the far shadow map is still drawn; everything far terrain made is let go of when it is
 * closed.</li>
 * </ul>
 * (The occlusion test and the switches for measuring, with the tests of them, were taken out by review FAR19.)
 */
class FarDrawingTest {
	private static final GlslPreprocessor.SourceLoader SHADERS = path -> Optional.of("#version 460 core\nvoid main() {}\n");
	private static final double X = 8.5, Y = 70.6, Z = 8.5;
	/**
	 * The game's own terrain reaches two chunks; far terrain 48; columns are a block wide out to 384 blocks, as by default,
	 * so that there are patches clear of the bands between levels.
	 */
	private static final int NEAR = 2, REACH = 48, DETAIL = 384;

	private record Rig(FakeDevice fake, FarTerrainRenderer far, DevFarSource source, Set<Long> covered, GpuFramebuffer target, GpuBuffer indices, GpuBuffer uniforms)
		implements AutoCloseable {
		@Override
		public void close() {
			far.close();
			source.close();
		}
	}

	private static Rig rig() throws InterruptedException {
		FakeDevice fake = new FakeDevice(new MemoryBudget(1L << 31));
		FarTerrainRenderer far = new FarTerrainRenderer(fake, SHADERS);
		DevFarSource source = new DevFarSource();
		far.want(source, true, 1, NEAR, REACH, DETAIL);
		Set<Long> covered = new HashSet<>();
		for (int z = -NEAR; z <= NEAR; z++)
			for (int x = -NEAR; x <= NEAR; x++) {
				far.nearChunk(x, z, 1);
				covered.add(FarCullMeasurements.chunk(x, z));
			}
		FarCullMeasurements.settle(far, X, Y, Z);
		FarCullMeasurements.awaitIdle(far, X, Y, Z);
		FarCullMeasurements.settle(far, X, Y, Z);
		GpuFramebuffer target = fake.createFramebuffer(new FramebufferDesc("g-buffer", List.of(),
			fake.createTexture(TextureDesc.of("depth", 320, 180, TextureFormat.DEPTH32F, MemoryCategory.FRAME))));
		GpuBuffer indices = fake.createBuffer(new BufferDesc("indices", 4, BufferUsage.DYNAMIC, MemoryCategory.FRAME));
		GpuBuffer uniforms = fake.createBuffer(new BufferDesc("uniforms", 4, BufferUsage.DYNAMIC, MemoryCategory.FRAME));
		return new Rig(fake, far, source, covered, target, indices, uniforms);
	}

	private static Matrix4f view(int yawDegrees) {
		return new Matrix4f().perspective((float) Math.toRadians(70), 16 / 9f, 0.05f, REACH * 16 + 64).rotateX((float) Math.toRadians(5))
			.rotateY((float) Math.toRadians(yawDegrees));
	}

	@Test
	void eachShaderIsACallForEachBufferAndDistanceNearestFirstAndTheWholeShaderLeavesNothingOutThatTheOtherWould() throws InterruptedException {
		try (Rig rig = rig()) {
			FarTerrainRenderer far = rig.far;
			Random random = new Random(3);
			int wholeSeen = 0, checks = 0;
			for (int yaw = 0; yaw < 360; yaw += 60) {
				rig.fake.draws.clear();
				far.frame(X, Y, Z);
				int triangles = far.draw(rig.target, view(yaw), rig.indices, rig.uniforms);
				assertTrue(triangles > 0, "something is drawn looking at " + yaw);
				assertEquals(far.drawCalls(), rig.fake.draws.size());
				// (a call for each shader, each of the arena's buffers in use and each 192 blocks, each with that one buffer of quads)
				long buffers = rig.fake.draws.stream().map(FakeDevice.Draw::vertices).distinct().count();
				long bands = (REACH * 16 + 64) / 192 + 1;
				assertTrue(rig.fake.draws.size() <= 2 * buffers * bands, "at most a call for each shader, buffer and 192 blocks: " + rig.fake.draws.size());
				for (FakeDevice.Draw draw : rig.fake.draws)
					assertEquals(1, draw.storage().stream().filter(binding -> binding.index() == 3 || binding.index() >= 6).count(), "one buffer of quads a call");
				long sum = 0;
				boolean seenWhole = false;
				for (FakeDevice.Draw draw : rig.fake.draws) {
					boolean whole = draw.program().equals("far/terrain, whole");
					assertTrue(whole || draw.program().equals("far/terrain"), "the patches' shaders: " + draw.program());
					assertFalse(seenWhole && !whole, "those that may leave fragments out are drawn first");
					seenWhole |= whole;
					for (int[] command : draw.commands())
						sum += command[0] / 3;
				}
				assertEquals(triangles, sum, "the triangles said are those sent");

				FarCullMeasurements.Scene scene = FarCullMeasurements.Scene.read(rig.fake, far, X, Y, Z, rig.covered);
				// each patch's commands together, its curtains last and apart; and nearest first within each call
				int lastPatch = -1, lastCall = -1;
				boolean curtainsDone = false;
				double lastNearest = -1;
				for (FarCullMeasurements.Quad quad : scene.quads) {
					if (quad.patch() != lastPatch) {
						assertTrue(quad.patch() > lastPatch, "a patch's commands are together, in the patches' order");
						FarCullMeasurements.DrawnPatch patch = scene.patches.get(quad.patch());
						double nearest = FarRings.nearest(0, 0, patch.originX(), patch.originZ(), FarMesher.COLUMNS << patch.level());
						if (quad.call() == lastCall)
							assertTrue(nearest >= lastNearest - 1e-6, "nearest first: " + nearest + " after " + lastNearest);
						lastNearest = nearest;
						lastCall = quad.call();
						lastPatch = quad.patch();
						curtainsDone = false;
					}
					assertFalse(curtainsDone && !quad.curtain(), "a patch's curtains come after all its own faces");
					curtainsDone |= quad.curtain();
				}
				for (int[] command : scene.commands) {
					int curtains = 0, others = 0;
					for (FarCullMeasurements.Quad quad : scene.quads)
						if (scene.commands.get(quad.command()) == command) {
							curtains += quad.curtain() ? 1 : 0;
							others += quad.curtain() ? 0 : 1;
						}
					assertTrue(curtains == 0 || others == 0, "curtains are a command of their own");
				}
				// every patch drawn with the shader that leaves nothing out: the shader's rules leave nothing out of it
				for (FarCullMeasurements.Quad quad : scene.quads) {
					if (!quad.whole())
						continue;
					assertFalse(quad.curtain(), "no curtains are drawn with the shader that leaves nothing out");
					FarCullMeasurements.DrawnPatch patch = scene.patches.get(quad.patch());
					double[] c = quad.corners();
					for (int sample = 0; sample < 6; sample++) {
						double u = random.nextDouble(), v = random.nextDouble();
						double[] at = new double[3];
						for (int axis = 0; axis < 3; axis++)
							at[axis] = (c[axis] * (1 - u) + c[3 + axis] * u) * (1 - v) + (c[9 + axis] * (1 - u) + c[6 + axis] * u) * v;
						double fragX = random.nextInt(2560) + 0.5, fragY = random.nextInt(1440) + 0.5;
						assertTrue(FarCullMeasurements.kept(quad, patch, at[0], at[1], at[2], X, Y, Z, rig.covered, far.coverBlocks(), far.reachBlocks(), far.dissolveBlocks(),
							far.bandShare(), fragX, fragY), "nothing of a whole patch is left out");
						checks++;
					}
					wholeSeen++;
				}
			}
			assertTrue(wholeSeen > 0 && checks > 1000, "patches were drawn with the shader that leaves nothing out: " + wholeSeen + " quads");
		}
	}

	@Test
	void theFarShadowMapIsDrawnAndFarTerrainOffDrawsNothing() throws InterruptedException {
		Rig rig = rig();
		try {
			FarTerrainRenderer far = rig.far;
			int triangles = 0;
			for (int frame = 0; frame < 40 && !far.shadowReady(); frame++) {
				far.frame(X, Y, Z);
				rig.fake.draws.clear();
				triangles += far.updateShadow(true, 0.4f, 0.8f, 0.2f, rig.indices, rig.uniforms, matrix -> {});
				for (FakeDevice.Draw draw : rig.fake.draws)
					assertEquals("far/shadow", draw.program());
			}
			assertTrue(far.shadowReady() && triangles > 0, "the far shadow map was drawn");

			far.want(rig.source, false, 1, NEAR, REACH, DETAIL);
			far.frame(X, Y, Z);
			rig.fake.draws.clear();
			rig.fake.dispatches.clear();
			assertEquals(0, far.draw(rig.target, view(0), rig.indices, rig.uniforms));
			assertTrue(rig.fake.draws.isEmpty() && rig.fake.dispatches.isEmpty(), "far terrain off: nothing drawn, nothing worked out on the GPU");
			far.close();
			for (String left : rig.fake.leaked())
				assertFalse(left.contains("far terrain") || left.contains("far/"), "left behind: " + left);
		} finally {
			rig.source.close();
		}
	}

	@Test
	void theFarShadowMapsPicturesAreLetGoOfWhenUnwantedForAWhileAndMadeAgain() throws InterruptedException {
		try (Rig rig = rig()) {
			FarTerrainRenderer far = rig.far;
			long now = System.nanoTime();
			for (int frame = 0; frame < 40 && !far.shadowReady(); frame++) {
				far.frame(X, Y, Z);
				far.updateShadow(true, 0.4f, 0.8f, 0.2f, rig.indices, rig.uniforms, matrix -> {}, now);
			}
			assertTrue(far.shadowReady() && far.shadowHeld(), "the far shadow map was drawn");
			// unwanted (as while rays answer for it): kept for a few seconds, then let go of
			far.updateShadow(false, 0.4f, 0.8f, 0.2f, rig.indices, rig.uniforms, matrix -> {}, now + 1_000_000_000L);
			assertTrue(far.shadowHeld() && !far.shadowReady(), "kept for a moment, not read");
			far.updateShadow(false, 0.4f, 0.8f, 0.2f, rig.indices, rig.uniforms, matrix -> {}, now + FarShadowMap.RELEASE_AFTER_NANOS + 2_000_000_000L);
			assertFalse(far.shadowHeld(), "let go of");
			for (String left : rig.fake.leaked())
				assertFalse(left.contains("far shadow map"), "left behind: " + left);
			// wanted again: made again and drawn from nothing
			long later = now + FarShadowMap.RELEASE_AFTER_NANOS + 3_000_000_000L;
			int triangles = 0;
			for (int frame = 0; frame < 40 && !far.shadowReady(); frame++) {
				far.frame(X, Y, Z);
				triangles += far.updateShadow(true, 0.4f, 0.8f, 0.2f, rig.indices, rig.uniforms, matrix -> {}, later);
			}
			assertTrue(far.shadowReady() && far.shadowHeld() && triangles > 0, "the far shadow map was made and drawn again");
		}
	}

	@Test
	void curtainsAreSentOnlyAlongLinesWhereAChunkIsCut() throws InterruptedException {
		try (Rig rig = rig()) {
			FarTerrainRenderer far = rig.far;
			Random random = new Random(5);
			for (int yaw = 0; yaw < 360; yaw += 90) {
				far.frame(X, Y, Z);
				rig.fake.draws.clear();
				far.draw(rig.target, view(yaw), rig.indices, rig.uniforms);
				FarCullMeasurements.Scene cut = FarCullMeasurements.Scene.read(rig.fake, far, X, Y, Z, rig.covered);
				Set<String> sent = new HashSet<>();
				for (FarCullMeasurements.Quad quad : cut.quads)
					if (quad.curtain())
						sent.add(java.util.Arrays.toString(quad.corners()));
				// (every line of curtains, as the shadow map's are sent, to check what was left out against)
				try {
					far.everyFaceForTests = true;
					far.frame(X, Y, Z);
					rig.fake.draws.clear();
					far.draw(rig.target, view(yaw), rig.indices, rig.uniforms);
				} finally {
					far.everyFaceForTests = false;
				}
				FarCullMeasurements.Scene all = FarCullMeasurements.Scene.read(rig.fake, far, X, Y, Z, rig.covered);
				int curtains = 0, leftOut = 0;
				for (FarCullMeasurements.Quad quad : all.quads) {
					if (!quad.curtain())
						continue;
					curtains++;
					if (sent.contains(java.util.Arrays.toString(quad.corners())))
						continue;
					leftOut++;
					// every place on a curtain left out: the shader's own test would throw it away (its chunk is the game's, or
					// the chunk it faces is not)
					double[] c = quad.corners(), normal = FarCullMeasurements.NORMALS[quad.face()];
					for (int sample = 0; sample < 12; sample++) {
						double u = random.nextDouble() * 1.02 - 0.01, v = random.nextDouble();
						double x = (c[0] * (1 - u) + c[3] * u) * (1 - v) + (c[9] * (1 - u) + c[6] * u) * v;
						double z = (c[2] * (1 - u) + c[5] * u) * (1 - v) + (c[11] * (1 - u) + c[8] * u) * v;
						double insideX = X + x - normal[0] * 0.03, insideZ = Z + z - normal[2] * 0.03;
						boolean shown = !FarCullMeasurements.isCovered(rig.covered, insideX, insideZ)
							&& FarCullMeasurements.isCovered(rig.covered, insideX + normal[0] * 0.5, insideZ + normal[2] * 0.5);
						assertFalse(shown, "a curtain left out would have shown nothing");
					}
				}
				assertEquals(curtains, all.quads.stream().filter(FarCullMeasurements.Quad::curtain).count());
				assertTrue(curtains == 0 || leftOut > curtains / 2, "most curtains are along lines where nothing is cut: " + leftOut + " of " + curtains);
				assertTrue(curtains == 0 || leftOut < curtains, "those along the cut are sent");
			}
		}
	}
}
