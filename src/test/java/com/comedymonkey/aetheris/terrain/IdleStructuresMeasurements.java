package com.comedymonkey.aetheris.terrain;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import com.comedymonkey.aetheris.gfx.api.GpuBuffer;
import com.comedymonkey.aetheris.gfx.buffers.GeometryArena;
import com.comedymonkey.aetheris.memory.MemoryBudget;
import com.comedymonkey.aetheris.shader.GlslPreprocessor;
import com.comedymonkey.aetheris.testing.FakeDevice;

import it.unimi.dsi.fastutil.ints.Int2ObjectLinkedOpenHashMap;

/**
 * What moving structures and Flywheel's drawing through the engine cost on the CPU where there is little or nothing of
 * them (open item E11; docs/phases/15-idle-cost-of-moving-structures.md): the parts of that work that run without a
 * graphics card, on the fake device. What the driver does with the calls is not in these figures. Each figure is the best
 * of 25 trials, to keep the machine's other work out of it. It asserts nothing, so it is left out of the normal test run.
 * From Git Bash:
 * <pre>
 * AETHERIS_MEASURE=1 ./gradlew test --tests "com.comedymonkey.aetheris.terrain.IdleStructuresMeasurements"
 * </pre>
 */
@EnabledIfEnvironmentVariable(named = "AETHERIS_MEASURE", matches = "1")
class IdleStructuresMeasurements {
	/** The best time of one run of {@code work}, in microseconds, over 25 trials of {@code rounds} runs. */
	private static double best(Runnable work, int rounds) {
		double best = Double.MAX_VALUE;
		for (int trial = 0; trial < 25; trial++) {
			long began = System.nanoTime();
			for (int r = 0; r < rounds; r++)
				work.run();
			best = Math.min(best, (System.nanoTime() - began) / 1.0e3 / rounds);
		}
		return best;
	}

	/** Made-up vertices as Flywheel's vertex shader writes them down: places in a few blocks, and any look at all. */
	private static ByteBuffer vertices(int count) {
		java.util.Random random = new java.util.Random(3);
		ByteBuffer positions = ByteBuffer.allocateDirect(count * CapturedShapes.VERTEX_BYTES).order(ByteOrder.nativeOrder());
		for (int i = 0; i < count; i++)
			positions.putFloat(i * 16, random.nextFloat() * 64).putFloat(i * 16 + 4, random.nextFloat() * 64).putFloat(i * 16 + 8, random.nextFloat() * 64)
				.putInt(i * 16 + 12, random.nextInt());
		return positions;
	}

	/**
	 * Making the quads of Flywheel's parts again from what came back (CapturedShapes.assemble), against copying it and
	 * comparing it with what came back before, which is all an unchanged result costs now.
	 */
	@Test
	void makingQuadsAgainAgainstComparing() {
		for (int quads : new int[] {1_000, 10_000, 60_000}) {
			int count = quads * 4;
			ByteBuffer positions = vertices(count);
			// (meshes of six quads, as a cube's faces)
			List<CapturedShapes.Draw> draws = List.of(new CapturedShapes.Draw(0, 24, count / 24, null));
			ByteBuffer corners = ByteBuffer.allocateDirect(ShapeCapture.MOST_QUADS * 4 * CapturedShapes.CORNER_BYTES).order(ByteOrder.nativeOrder());
			ByteBuffer looks = ByteBuffer.allocateDirect(ShapeCapture.MOST_QUADS * ShapeLooks.BYTES).order(ByteOrder.nativeOrder());
			int rounds = Math.max(5, 200_000 / quads);
			double withLooks = best(() -> CapturedShapes.assemble(positions, count, draws, corners, looks, ShapeCapture.MOST_QUADS), rounds);
			double without = best(() -> CapturedShapes.assemble(positions, count, draws, corners, null, ShapeCapture.MOST_QUADS), rounds);
			ByteBuffer copy = ByteBuffer.allocateDirect(positions.capacity()).order(ByteOrder.nativeOrder());
			ByteBuffer other = ByteBuffer.allocateDirect(positions.capacity()).order(ByteOrder.nativeOrder());
			other.put(0, positions, 0, positions.capacity());
			double compare = best(() -> {
				copy.put(0, positions, 0, positions.capacity());
				if (copy.mismatch(other) != -1)
					throw new AssertionError();
			}, rounds);
			System.out.printf(Locale.ROOT, "%,d quads: made again with their looks in %.1f us (%.1f ns a quad), corners alone %.1f us; copied and compared in %.1f us%n",
				quads, withLooks, withLooks * 1000 / quads, without, compare);
		}
	}

	/**
	 * A result coming back through ShapeCapture and given to a tracer that does nothing with it, frame after frame, for
	 * parts that do not move (the same bytes each time) and for parts that do (one vertex changed each time). Run against
	 * ShapeCapture as it was and as it is, to compare.
	 */
	@Test
	void aResultComingBack() {
		FakeDevice device = new FakeDevice(new MemoryBudget(1L << 31));
		for (int quads : new int[] {1_000, 10_000}) {
			int count = quads * 4;
			ByteBuffer positions = vertices(count);
			try (ShapeCapture capture = new ShapeCapture(device, 7)) {
				GpuBuffer written = capture.buffer().get(0).buffer();
				SunTracer tracer = new IdleTracer();
				int[] frame = new int[1];
				Runnable still = () -> {
					capture.beginFrame(0, 0, 0);
					capture.reserve(24, count / 24, null);
					device.writeBuffer(written, 0, positions);
					capture.endFrame();
					capture.poll(tracer);
				};
				Runnable moving = () -> {
					capture.beginFrame(0, 0, 0);
					capture.reserve(24, count / 24, null);
					positions.putFloat(0, frame[0]++);
					device.writeBuffer(written, 0, positions);
					capture.endFrame();
					capture.poll(tracer);
				};
				// (the fake device's own copies, the buffer written as the shaders would write it, are timed alone and taken off)
				Runnable writing = () -> device.writeBuffer(written, 0, positions);
				int rounds = Math.max(5, 100_000 / quads);
				double copying = best(writing, rounds) * 2;
				System.out.printf(Locale.ROOT, "%,d quads coming back: %.1f us a frame for parts standing still, %.1f us for parts moving (the fake device's copies taken off)%n",
					quads, best(still, rounds) - copying, best(moving, rounds) - copying);
			}
		}
	}

	/** A tracer that takes parts and does nothing with them. */
	private static final class IdleTracer implements SunTracer {
		@Override
		public void setParts(ByteBuffer corners, int quadCount, double anchorX, double anchorY, double anchorZ) {}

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
		public com.comedymonkey.aetheris.gfx.api.GpuTexture depthImage(int width, int height) {
			return null;
		}

		@Override
		public com.comedymonkey.aetheris.gfx.api.GpuTexture mirrorImage() {
			return null;
		}

		@Override
		public void setEntities(ByteBuffer corners, int quadCount, double anchorX, double anchorY, double anchorZ) {}

		@Override
		public void setAtlas(ByteBuffer pixels, int width, int height) {}

		@Override
		public com.comedymonkey.aetheris.gfx.api.GpuTexture trace(double cameraX, double cameraY, double cameraZ, int cameraBlockX, int cameraBlockY, int cameraBlockZ,
			float cameraFractionX, float cameraFractionY, float cameraFractionZ, float towardsLightX, float towardsLightY, float towardsLightZ, float[] lightPlaces,
			int lightCount, float[] mirrorLight) {
			return null;
		}

		@Override
		public String stats() {
			return "";
		}

		@Override
		public void close() {}
	}

	/**
	 * The renderer's solid pass with no terrain (so that little else is in the figure), without a guest and with a guest
	 * that draws nothing, as Flywheel in the G-buffer is to the renderer when it has nothing; and the moving structures'
	 * own work in a frame with none of them: an update, and a shadow picture's pass.
	 */
	@Test
	void theRenderersPartWithNothingThere() {
		FakeDevice device = new FakeDevice(new MemoryBudget(1L << 31));
		GlslPreprocessor.SourceLoader shaders = path -> Optional.of("#version 460 core\nvoid main() {}\n");
		TerrainStreamer streamer = new TerrainStreamer(device, section -> TerrainStreamer.Source.Snapshot.EMPTY);
		TerrainRenderer renderer = new TerrainRenderer(device, streamer, shaders);
		try {
			Matrix4f projection = new Matrix4f().setPerspective((float) Math.toRadians(70), 320f / 240f, 0.05f, 512);
			TerrainRenderer.View view = new TerrainRenderer.View(projection, 100.5, 64, -200.5, 320, 240, 1, 2, 3, 4, 0.5f, 0.6f, 0.7f, 1, 100, 200, false, false, 0.6f,
				0.8f, 0, 1, 1, 1, 0, 0.4f, 0.6f, 1, 0, 1, 0, 0.6f, 0.8f, 0, 0, 0, 0, Float.NaN, 0, 0.4f, 0);
			Runnable frame = () -> {
				renderer.beginFrame();
				renderer.draw(TerrainRenderer.Pass.OPAQUE, view);
				device.draws.clear();
				device.debugGroups.clear();
			};
			double without = best(frame, 2000);
			renderer.setGbufferGuest(guestFrame -> {});
			double with = best(frame, 2000);
			System.out.printf(Locale.ROOT, "solid pass with no terrain: %.2f us without a guest, %.2f us with a guest that draws nothing (%.2f us more)%n", without, with,
				with - without);
			MovingStructures structures = renderer.structures();
			double update = best(() -> {
				structures.beginUpdate();
				structures.endUpdate(100.5, 64, -200.5);
			}, 100_000);
			double shadow = best(() -> structures.drawShadow(null, List.of(), null, projection, 100.5, 64, -200.5), 100_000);
			System.out.printf(Locale.ROOT, "moving structures with none there: an update %.3f us, a shadow picture's pass %.3f us%n", update, shadow);
		} finally {
			renderer.close();
			streamer.close();
		}
	}

	/**
	 * Create's contraptions are looked for among every entity the game draws, each frame (CreateStructures.update): the
	 * game's own list is a linked hash map of entities by number, gone through here with the same test, for a world of a
	 * few hundred and of a few thousand entities, none of them a contraption.
	 */
	@Test
	void lookingForContraptionsAmongTheEntities() {
		for (int entities : new int[] {300, 3000}) {
			Int2ObjectLinkedOpenHashMap<Object> byNumber = new Int2ObjectLinkedOpenHashMap<>();
			for (int i = 0; i < entities; i++)
				byNumber.put(i * 7 + 1, i % 3 == 0 ? new StringBuilder() : i % 3 == 1 ? new Object() : Integer.valueOf(i));
			Iterable<Object> all = byNumber.values();
			int[] found = new int[1];
			double each = best(() -> {
				for (Object entity : all)
					if (entity instanceof Runnable)
						found[0]++;
			}, 20_000);
			System.out.printf(Locale.ROOT, "%,d entities looked through for contraptions: %.2f us%n", entities, each);
		}
	}
}
