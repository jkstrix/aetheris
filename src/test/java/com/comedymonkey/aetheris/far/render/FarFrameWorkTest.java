package com.comedymonkey.aetheris.far.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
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
import com.comedymonkey.aetheris.gfx.api.TextureDesc;
import com.comedymonkey.aetheris.gfx.api.TextureFormat;
import com.comedymonkey.aetheris.memory.MemoryBudget;
import com.comedymonkey.aetheris.memory.MemoryCategory;
import com.comedymonkey.aetheris.shader.GlslPreprocessor;
import com.comedymonkey.aetheris.testing.FakeDevice;

/**
 * What the render thread does for far terrain every frame, and what it no longer does (review FAR8): each patch's
 * neighbours in levels are kept beside it, and are always the patches held at their places, as patches come and go; the
 * occlusion test's buffers are made only once the test is asked for; and the tiles of a patch are asked for on the
 * workers, never on the thread that runs the frame.
 */
class FarFrameWorkTest {
	private static final GlslPreprocessor.SourceLoader SHADERS = path -> Optional.of("#version 460 core\nvoid main() {}\n");
	private static final double X = 8.5, Y = 70.6, Z = 8.5;
	private static final int NEAR = 2, REACH = 32, DETAIL = 384;

	/** A source that says which threads it was asked from. */
	private static final class Watched implements FarTileSource {
		final FarTileSource source;
		final Set<String> askedFrom = ConcurrentHashMap.newKeySet();

		Watched(FarTileSource source) {
			this.source = source;
		}

		@Override
		public CompletableFuture<FarTile> request(FarTileKey key) {
			askedFrom.add(Thread.currentThread().getName());
			return source.request(key);
		}

		@Override
		public AutoCloseable onChanged(Consumer<FarTileKey> listener) {
			return source.onChanged(listener);
		}
	}

	@Test
	void neighboursInLevelsAreThePatchesHeldTheOcclusionBuffersWaitForTheTestAndTilesAreAskedForOnWorkers() throws InterruptedException {
		FakeDevice fake = new FakeDevice(new MemoryBudget(1L << 31));
		try (FarTerrainRenderer far = new FarTerrainRenderer(fake, SHADERS); DevFarSource dev = new DevFarSource()) {
			Watched source = new Watched(dev);
			far.want(source, true, 1, NEAR, REACH, DETAIL);
			for (int z = -NEAR; z <= NEAR; z++)
				for (int x = -NEAR; x <= NEAR; x++)
					far.nearChunk(x, z, 1);
			FarCullMeasurements.settle(far, X, Y, Z);
			assertTrue(far.levelsLinked(), "every patch's parent and children are those held");
			assertFalse(source.askedFrom.isEmpty());
			for (String thread : source.askedFrom)
				assertTrue(thread.startsWith("Aetheris far terrain mesher"), "tiles asked for on a worker, not on " + thread);

			GpuFramebuffer target = fake.createFramebuffer(new FramebufferDesc("g-buffer", List.of(),
				fake.createTexture(TextureDesc.of("depth", 320, 180, TextureFormat.DEPTH32F, MemoryCategory.FRAME))));
			GpuBuffer indices = fake.createBuffer(new BufferDesc("indices", 4, BufferUsage.DYNAMIC, MemoryCategory.FRAME));
			GpuBuffer uniforms = fake.createBuffer(new BufferDesc("uniforms", 4, BufferUsage.DYNAMIC, MemoryCategory.FRAME));
			Matrix4f view = new Matrix4f().perspective((float) Math.toRadians(70), 16 / 9f, 0.05f, REACH * 16 + 64);
			far.frame(X, Y, Z);
			assertEquals(0, far.drawFirst(target, view, indices, uniforms), "the occlusion test is off unless asked for");
			assertTrue(far.draw(target, view, indices, uniforms) > 0);
			for (String made : fake.leaked())
				assertFalse(made.contains("boxes") || made.contains("pass"), "nothing made for the occlusion test while it is off: " + made);
			try {
				System.setProperty("aetheris.farOcclusion", "true");
				far.frame(X, Y, Z);
				assertTrue(far.drawFirst(target, view, indices, uniforms) > 0);
				assertTrue(fake.leaked().contains("buffer far terrain/view boxes"), "asked for, the test's buffers are made: " + fake.leaked());
			} finally {
				System.clearProperty("aetheris.farOcclusion");
			}

			// far off, so that every patch is new; and once those left behind have been let go of, back again
			double farX = X + 1500;
			FarCullMeasurements.settle(far, farX, Y, Z);
			assertTrue(far.levelsLinked(), "after moving");
			Thread.sleep(2100);
			for (int i = 0; i < 40; i++)
				far.frame(farX + i, Y, Z);
			assertTrue(far.levelsLinked(), "after the patches left behind are let go of");
			FarCullMeasurements.settle(far, X, Y, Z);
			assertTrue(far.levelsLinked(), "and after coming back");
		}
	}
}
