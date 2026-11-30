package com.comedymonkey.aetheris.far.render;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.Consumer;

import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.far.FarTile;
import com.comedymonkey.aetheris.far.FarTileKey;
import com.comedymonkey.aetheris.far.FarTileSource;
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
 * Far terrain drawn in the order the game draws it (docs/phases/15-far-terrain-culling-and-shader.md), over the fake device:
 * frames with no patches at all, then the made-up world's tiles arriving a few a frame over many frames, as a real store
 * answers; frames with nothing in view (straight up) once there is far terrain, frames straight down and at the horizon;
 * the first and second passes with a depth pyramid, and frames without one; the game's chunks arriving, going and coming
 * back, in stripes, so that curtains are cut along every other line; the far shadow map drawn between; and the switches
 * flipped in the middle of it. Nothing may fail. (The card found that the first frame with far terrain to draw and nothing of
 * it in view had a list with no buffers: a list asked for nothing was never made.)
 */
class FarRealOrderTest {
	private static final GlslPreprocessor.SourceLoader SHADERS = path -> Optional.of("#version 460 core\nvoid main() {}\n");
	private static final double X = 8.5, Y = 420.6, Z = 8.5;

	/** The made-up world's tiles, held back and handed out a few at a time. */
	private static final class Trickle implements FarTileSource {
		private record Asked(FarTileKey key, CompletableFuture<FarTile> answer) {}

		private final ConcurrentLinkedQueue<Asked> waiting = new ConcurrentLinkedQueue<>();

		@Override
		public CompletableFuture<FarTile> request(FarTileKey key) {
			CompletableFuture<FarTile> answer = new CompletableFuture<>();
			waiting.add(new Asked(key, answer));
			return answer;
		}

		/** Answers this many of the tiles asked for, oldest first. */
		void release(int count) {
			for (int i = 0; i < count; i++) {
				Asked asked = waiting.poll();
				if (asked == null)
					return;
				asked.answer.complete(asked.key.level() > DevFarSource.MOST_LEVEL ? null : DevFarSource.tile(asked.key));
			}
		}

		@Override
		public AutoCloseable onChanged(Consumer<FarTileKey> listener) {
			return () -> {};
		}
	}

	private static Matrix4f view(double yaw, double down) {
		return new Matrix4f().perspective((float) Math.toRadians(70), 16 / 9f, 0.05f, 40 * 16 + 512).rotateX((float) Math.toRadians(down)).rotateY((float) Math.toRadians(yaw));
	}

	/** The game's chunks round the camera, in stripes across x: every other column of chunks drawn by the game. */
	private static void stripes(FarTerrainRenderer far, int reach, int change) {
		for (int z = -reach; z <= reach; z++)
			for (int x = -reach; x <= reach; x++)
				if ((x & 1) == 0)
					far.nearChunk(x, z, change);
	}

	/**
	 * Patches of coarse levels near the camera carry curtains along many lines (a level-4 column is a chunk wide: 64 lines
	 * each way), and with the game's chunks in stripes every other line is cut: a patch's curtains become dozens of commands.
	 * The list must hold them all.
	 */
	@Test
	void manyCutLinesOfCurtainsAreHeld() throws InterruptedException {
		FakeDevice fake = new FakeDevice(new MemoryBudget(1L << 31));
		Trickle source = new Trickle();
		try (FarTerrainRenderer far = new FarTerrainRenderer(fake, SHADERS)) {
			GpuFramebuffer target = fake.createFramebuffer(new FramebufferDesc("g-buffer", List.of(),
				fake.createTexture(TextureDesc.of("depth", 320, 180, TextureFormat.DEPTH32F, MemoryCategory.FRAME))));
			GpuBuffer indices = fake.createBuffer(new BufferDesc("indices", 4, BufferUsage.DYNAMIC, MemoryCategory.FRAME));
			GpuBuffer uniforms = fake.createBuffer(new BufferDesc("uniforms", 4, BufferUsage.DYNAMIC, MemoryCategory.FRAME));
			far.want(source, true, 1, 3, 40, 16);
			stripes(far, 40, 1);
			int most = 0;
			for (int frame = 0; frame < 400; frame++) {
				source.release(60);
				far.frame(X, 120.6, Z);
				far.draw(target, view(frame * 11.0, 30), indices, uniforms);
				int commands = 0;
				for (FakeDevice.Draw draw : fake.draws)
					commands += draw.commands().length;
				fake.draws.clear();
				most = Math.max(most, commands - far.patchesDrawnLastFrame() * 7);
				Thread.sleep(1);
			}
			assertTrue(most > 0, "some frame held more commands than seven a patch: " + most + " more");
		}
	}

	@Test
	void farTerrainDrawnInTheGamesOrderNeverFails() throws InterruptedException {
		FakeDevice fake = new FakeDevice(new MemoryBudget(1L << 31));
		Trickle source = new Trickle();
		String[] switches = {"farAllCurtains", "farEmptyCommands", "farOneCommand", "farNoCurtains", "farShortCurtains", "farSkipNear", "farHalf", "farFullVertices",
			"farOldOrder"};
		try (FarTerrainRenderer far = new FarTerrainRenderer(fake, SHADERS)) {
			GpuFramebuffer target = fake.createFramebuffer(new FramebufferDesc("g-buffer", List.of(),
				fake.createTexture(TextureDesc.of("depth", 320, 180, TextureFormat.DEPTH32F, MemoryCategory.FRAME))));
			GpuBuffer indices = fake.createBuffer(new BufferDesc("indices", 4, BufferUsage.DYNAMIC, MemoryCategory.FRAME));
			GpuBuffer uniforms = fake.createBuffer(new BufferDesc("uniforms", 4, BufferUsage.DYNAMIC, MemoryCategory.FRAME));
			TextureBinding pyramid = new TextureBinding(0, fake.createTexture(TextureDesc.of("depth pyramid", 160, 90, TextureFormat.R32F, MemoryCategory.FRAME)),
				fake.createSampler(new SamplerDesc("layer", false, SamplerDesc.Mips.NONE)));
			far.setWorldFloor(-64);
			// columns a block wide only to 64 blocks, so that patches of levels 1 and 2 lie near the game's chunks and carry
			// curtains along many lines
			far.want(source, true, 1, 3, 40, 64);
			// the game's chunks are there before any far terrain is
			stripes(far, 1, 1);
			int drawnFrames = 0, emptyWithFarTerrain = 0, culledFrames = 0, framesWithFarTerrain = 0;
			for (int frame = 0; frame < 900; frame++) {
				// nothing arrives for the first frames, then a few tiles a frame
				source.release(frame < 30 ? 0 : 25);
				if (frame == 150)
					stripes(far, 3, 1);
				if (frame == 400)
					stripes(far, 3, -1);
				if (frame == 550)
					stripes(far, 2, 1);
				int flipped = frame / 60 % (switches.length + 1);
				// (the occlusion test asked for, but for a while in the middle)
				if (frame / 50 % 4 == 3)
					System.clearProperty("aetheris.farOcclusion");
				else
					System.setProperty("aetheris.farOcclusion", "true");
				for (int i = 0; i < switches.length; i++)
					if (i + 1 == flipped)
						System.setProperty("aetheris." + switches[i], "true");
					else
						System.clearProperty("aetheris." + switches[i]);
				// moving a little, and looking round, up (nothing in view), down and at the horizon
				double x = X + frame * 0.3, z = Z - frame * 0.1;
				far.frame(x, Y, z);
				boolean drawing = far.drawing();
				framesWithFarTerrain += drawing ? 1 : 0;
				// (the first frames with far terrain to draw have none of it in view, as when the first patches to arrive lie
				// under the game's chunks: the first time the list is chosen, it is chosen empty)
				double down = framesWithFarTerrain < 12 || frame % 37 == 0 ? -90 : frame % 29 == 0 ? 90 : 4;
				Matrix4f matrix = view(frame * 7.0, down);
				if (frame % 3 != 0 || framesWithFarTerrain < 12) {
					far.drawFirst(target, matrix, indices, uniforms);
					far.drawSecond(target, matrix, indices, uniforms, pyramid);
					culledFrames++;
				} else {
					far.draw(target, matrix, indices, uniforms);
				}
				if (drawing && far.patchesDrawnLastFrame() == 0)
					emptyWithFarTerrain++;
				if (far.patchesDrawnLastFrame() > 0)
					drawnFrames++;
				far.updateShadow(true, 0.4f, 0.8f, 0.2f, indices, uniforms, m -> {});
				far.describe();
				far.describeDrawn();
				Thread.sleep(1);
			}
			assertTrue(drawnFrames > 300, "far terrain was drawn in most frames once it had arrived: " + drawnFrames);
			assertTrue(emptyWithFarTerrain > 5, "frames with far terrain and none of it in view were played: " + emptyWithFarTerrain);
			assertTrue(culledFrames > 500);
		} finally {
			for (String name : switches)
				System.clearProperty("aetheris." + name);
			System.clearProperty("aetheris.farOcclusion");
		}
	}
}
