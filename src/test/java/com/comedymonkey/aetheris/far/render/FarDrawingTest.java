package com.comedymonkey.aetheris.far.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import java.util.Set;

import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.gfx.api.BufferBinding;
import com.comedymonkey.aetheris.gfx.api.BufferDesc;
import com.comedymonkey.aetheris.gfx.api.BufferUsage;
import com.comedymonkey.aetheris.gfx.api.FramebufferDesc;
import com.comedymonkey.aetheris.gfx.api.GpuBuffer;
import com.comedymonkey.aetheris.gfx.api.GpuFramebuffer;
import com.comedymonkey.aetheris.gfx.api.SamplerDesc;
import com.comedymonkey.aetheris.gfx.api.TextureBinding;
import com.comedymonkey.aetheris.gfx.api.TextureDesc;
import com.comedymonkey.aetheris.gfx.api.TextureFormat;
import com.comedymonkey.aetheris.memory.MemoryBudget;
import com.comedymonkey.aetheris.memory.MemoryCategory;
import com.comedymonkey.aetheris.shader.GlslPreprocessor;
import com.comedymonkey.aetheris.testing.FakeDevice;

/**
 * How far terrain is drawn into the G-buffer (FarTerrainRenderer.draw, drawFirst, drawSecond; docs/phases/
 * 15-far-terrain-culling-and-shader.md), played through over the fake device with the made-up world, the game's terrain
 * drawing the chunks round the camera:
 * <ul>
 * <li>without a depth pyramid: a call for each of the two shaders, those that may leave fragments out first, each patch's
 * commands together and its curtains apart, nearest first within each call, and the triangles said are the triangles sent;
 * every patch given the shader that leaves nothing out would have had nothing left out of it by the shader's own rules,
 * at every place and pixel tried;</li>
 * <li>with one: the first pass and the second each choose from the same commands, into lists of their own, from boxes that
 * hold every quad of their part of the patch, each patch with a place of its own in what was seen last frame;</li>
 * <li>a second pass without a first draws everything, as without a pyramid; far terrain off draws and tests nothing;</li>
 * <li>the far shadow map is still drawn; everything far terrain made is let go of when it is closed;</li>
 * <li>each saving can be undone by a property, to compare on the card.</li>
 * </ul>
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
		Thread.sleep(400);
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

	private static ByteBuffer read(FakeDevice fake, GpuBuffer buffer) {
		ByteBuffer bytes = ByteBuffer.allocateDirect((int) buffer.sizeBytes()).order(ByteOrder.nativeOrder());
		fake.readBuffer(buffer, 0, bytes);
		return bytes;
	}

	@Test
	void withoutAPyramidEachShaderIsOneCallNearestFirstAndTheWholeShaderLeavesNothingOutThatTheOtherWould() throws InterruptedException {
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
				// (one buffer of quads is in use at this reach, so one call for each shader)
				assertTrue(rig.fake.draws.size() <= 2, "at most a call for each shader: " + rig.fake.draws.size());
				long sum = 0;
				boolean seenWhole = false;
				for (FakeDevice.Draw draw : rig.fake.draws) {
					boolean whole = draw.program().equals("far/terrain, whole");
					assertTrue(whole || draw.program().equals("far/terrain"), draw.program());
					assertFalse(seenWhole && !whole, "those that may leave fragments out are drawn first");
					seenWhole |= whole;
					for (int[] command : draw.commands())
						sum += command[0] / 3;
				}
				assertEquals(triangles, sum, "the triangles said are those sent");

				FarCullMeasurements.Scene scene = FarCullMeasurements.Scene.read(rig.fake, far, X, Y, Z, rig.covered);
				// each patch's commands together, its curtains last and apart; and nearest first within each shader
				int lastPatch = -1;
				boolean lastWhole = false, curtainsDone = false;
				double lastNearest = -1;
				for (FarCullMeasurements.Quad quad : scene.quads) {
					if (quad.patch() != lastPatch) {
						assertTrue(quad.patch() > lastPatch, "a patch's commands are together, in the patches' order");
						FarCullMeasurements.DrawnPatch patch = scene.patches.get(quad.patch());
						double nearest = FarRings.nearest(0, 0, patch.originX(), patch.originZ(), FarMesher.COLUMNS << patch.level());
						if (quad.whole() == lastWhole)
							assertTrue(nearest >= lastNearest - 1e-6, "nearest first: " + nearest + " after " + lastNearest);
						lastNearest = nearest;
						lastWhole = quad.whole();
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
	void theTwoPassesChooseFromTheSameCommandsWithBoxesThatHoldEveryQuad() throws InterruptedException {
		try (Rig rig = rig()) {
			FarTerrainRenderer far = rig.far;
			TextureBinding pyramid = new TextureBinding(0, rig.fake.createTexture(TextureDesc.of("depth pyramid", 160, 90, TextureFormat.R32F, MemoryCategory.FRAME)),
				rig.fake.createSampler(new SamplerDesc("layer", false, SamplerDesc.Mips.NONE)));
			for (int yaw = 0; yaw < 360; yaw += 90) {
				// what is drawn without the test, read back (the fake device runs no compute shader, so the passes' own lists
				// stay empty): the same camera chooses the same commands next frame
				far.frame(X, Y, Z);
				rig.fake.draws.clear();
				far.draw(rig.target, view(yaw), rig.indices, rig.uniforms);
				FarCullMeasurements.Scene scene = FarCullMeasurements.Scene.read(rig.fake, far, X, Y, Z, rig.covered);
				far.frame(X, Y, Z);
				rig.fake.draws.clear();
				rig.fake.dispatches.clear();
				int triangles = far.drawFirst(rig.target, view(yaw), rig.indices, rig.uniforms);
				int patches = far.patchesDrawnLastFrame();
				assertTrue(triangles > 0 && patches > 0);
				assertEquals(1, rig.fake.dispatches.size(), "the first pass's test");
				FakeDevice.Dispatch first = rig.fake.dispatches.get(0);
				assertEquals("far/cull, first", first.program());
				assertTrue(first.textures().isEmpty(), "the first pass reads no pyramid");
				assertEquals((patches + 63) / 64, first.groupsX(), "one invocation a patch");
				GpuBuffer given = binding(first, 0), chosen = binding(first, 1), culls = binding(first, 2);
				assertEquals("far terrain/view commands, first pass", chosen.label());
				assertEquals("far terrain/seen last frame", binding(first, 3).label());
				assertEquals("far terrain/occlusion figures", binding(first, 4).label());
				int firstDraws = rig.fake.draws.size();
				assertTrue(firstDraws >= 1);

				assertEquals(scene.patches.size(), patches, "the same patches as without the test");
				// the boxes: each patch's commands, and boxes that hold all of its quads
				ByteBuffer givenBytes = read(rig.fake, given), cullBytes = read(rig.fake, culls);
				assertEquals(patches, cullBytes.getInt(0), "how many patches follow");
				Set<Integer> slots = new HashSet<>();
				int commandsSeen = 0;
				for (int i = 0; i < patches; i++) {
					int at = 16 + i * 48;
					int from = cullBytes.getInt(at), own = cullBytes.getInt(at + 4), curtains = cullBytes.getInt(at + 8), slot = cullBytes.getInt(at + 12);
					assertTrue(slots.add(slot), "a place of its own");
					assertTrue(curtains == 0 || curtains == 1);
					assertEquals(commandsSeen, from, "the patches' commands follow one another");
					commandsSeen += own + curtains;
					for (int c = from; c < from + own + curtains; c++)
						assertEquals(i, givenBytes.getInt(c * 20 + 16), "a command of the patch's own");
					float[] low = {cullBytes.getFloat(at + 16), cullBytes.getFloat(at + 20), cullBytes.getFloat(at + 24), cullBytes.getFloat(at + 28)};
					float[] high = {cullBytes.getFloat(at + 32), cullBytes.getFloat(at + 36), cullBytes.getFloat(at + 40), cullBytes.getFloat(at + 44)};
					for (FarCullMeasurements.Quad quad : scene.quads) {
						if (quad.patch() != i)
							continue;
						boolean curtain = quad.command() >= from + own;
						assertEquals(quad.curtain(), curtain, "curtains are the patch's last command, and only they");
						for (int corner = 0; corner < 4; corner++) {
							double x = quad.corners()[corner * 3], y = quad.corners()[corner * 3 + 1], z = quad.corners()[corner * 3 + 2];
							double lowY = curtain ? low[3] : low[1], highY = curtain ? high[3] : high[1];
							assertTrue(x >= low[0] - 1e-3 && x <= high[0] + 1e-3 && z >= low[2] - 1e-3 && z <= high[2] + 1e-3, "within the box across");
							assertTrue(y >= lowY - 1e-3 && y <= highY + 1e-3, "within the box up and down: " + y + " not in " + lowY + " to " + highY);
						}
					}
				}
				assertEquals(scene.commands.size(), commandsSeen, "every command belongs to a patch");
				for (int c = 0; c < commandsSeen; c++)
					for (int word = 0; word < 5; word++)
						assertEquals(scene.commands.get(c)[word], givenBytes.getInt(c * 20 + word * 4), "the test chooses from the commands drawn without it");

				rig.fake.dispatches.clear();
				far.drawSecond(rig.target, view(yaw), rig.indices, rig.uniforms, pyramid);
				assertEquals(1, rig.fake.dispatches.size(), "the second pass's test");
				FakeDevice.Dispatch second = rig.fake.dispatches.get(0);
				assertEquals("far/cull, second", second.program());
				assertEquals(List.of(pyramid), second.textures(), "it reads the pyramid");
				assertEquals(given, binding(second, 0), "from the same commands");
				assertEquals("far terrain/view commands, second pass", binding(second, 1).label());
				assertEquals(firstDraws * 2, rig.fake.draws.size(), "the same calls again, from the second pass's list");
				assertTrue(far.describe().contains("occlusion test:"), far.describe());
			}
			// a second pass with no first this frame draws everything, as without a pyramid
			far.frame(X, Y, Z);
			rig.fake.draws.clear();
			rig.fake.dispatches.clear();
			far.drawSecond(rig.target, view(0), rig.indices, rig.uniforms, pyramid);
			assertTrue(rig.fake.dispatches.isEmpty(), "no test");
			long sum = 0;
			for (FakeDevice.Draw draw : rig.fake.draws)
				for (int[] command : draw.commands())
					sum += command[0] / 3 * command[1];
			assertTrue(sum > 0, "everything in view drawn once");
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
			assertEquals(0, far.drawFirst(rig.target, view(0), rig.indices, rig.uniforms));
			assertTrue(rig.fake.draws.isEmpty() && rig.fake.dispatches.isEmpty(), "far terrain off: nothing drawn, nothing tested");
			far.close();
			for (String left : rig.fake.leaked())
				assertFalse(left.contains("far terrain") || left.contains("far/"), "left behind: " + left);
		} finally {
			rig.source.close();
		}
	}

	@Test
	void eachSavingCanBeUndoneToCompareOnTheCard() throws InterruptedException {
		try (Rig rig = rig()) {
			FarTerrainRenderer far = rig.far;
			TextureBinding pyramid = new TextureBinding(0, rig.fake.createTexture(TextureDesc.of("depth pyramid", 160, 90, TextureFormat.R32F, MemoryCategory.FRAME)),
				rig.fake.createSampler(new SamplerDesc("layer", false, SamplerDesc.Mips.NONE)));
			far.frame(X, Y, Z);
			int trimmed = far.draw(rig.target, view(30), rig.indices, rig.uniforms);
			try {
				System.setProperty("aetheris.farAllFaces", "true");
				far.frame(X, Y, Z);
				int all = far.draw(rig.target, view(30), rig.indices, rig.uniforms);
				assertTrue(all > trimmed, "every face sent: " + all + " triangles against " + trimmed);
				System.clearProperty("aetheris.farAllFaces");

				System.setProperty("aetheris.farNeverWhole", "true");
				far.frame(X, Y, Z);
				rig.fake.draws.clear();
				far.draw(rig.target, view(30), rig.indices, rig.uniforms);
				for (FakeDevice.Draw draw : rig.fake.draws)
					assertEquals("far/terrain", draw.program(), "every patch drawn with the shader that may leave fragments out");
				System.clearProperty("aetheris.farNeverWhole");

				System.setProperty("aetheris.farNoOcclusion", "true");
				far.frame(X, Y, Z);
				rig.fake.draws.clear();
				rig.fake.dispatches.clear();
				assertEquals(0, far.drawFirst(rig.target, view(30), rig.indices, rig.uniforms));
				assertTrue(rig.fake.draws.isEmpty(), "no first pass");
				assertEquals(trimmed, far.drawSecond(rig.target, view(30), rig.indices, rig.uniforms, pyramid), "the second draws everything in view");
				assertTrue(rig.fake.dispatches.isEmpty(), "and tests nothing");
				assertTrue(far.describe().contains("no occlusion test"));
			} finally {
				System.clearProperty("aetheris.farAllFaces");
				System.clearProperty("aetheris.farNeverWhole");
				System.clearProperty("aetheris.farNoOcclusion");
			}
		}
	}

	private static GpuBuffer binding(FakeDevice.Dispatch dispatch, int index) {
		for (BufferBinding binding : dispatch.buffers())
			if (binding.index() == index)
				return binding.buffer();
		throw new AssertionError("nothing bound at " + index);
	}
}
