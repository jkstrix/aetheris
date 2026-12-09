package com.comedymonkey.aetheris.terrain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;
import com.comedymonkey.aetheris.gfx.api.GfxDevice;
import com.comedymonkey.aetheris.gfx.api.GpuBuffer;
import com.comedymonkey.aetheris.memory.MemoryBudget;
import com.comedymonkey.aetheris.mesh.TerrainVertex;
import com.comedymonkey.aetheris.mesh.QuadWriter;
import com.comedymonkey.aetheris.mesh.SectionMesh;
import com.comedymonkey.aetheris.scene.SectionKey;
import com.comedymonkey.aetheris.shader.GlslPreprocessor;
import com.comedymonkey.aetheris.testing.FakeDevice;

/**
 * What a frame of terrain asks of the graphics device that a Mac's OpenGL 4.1 cannot do (Aetheris - OpenGL, stage 2).
 * The lists here are the work still owed: each must match what the engine does exactly, so a line can only leave a
 * list by the engine no longer asking for it, and nothing new can be asked for unnoticed.
 */
class Like41Test {
	/** What the terrain renderer asks for that 4.1 has no form of at all. */
	private static final List<String> STILL_ASKED_FOR = List.of(
		// the culling programs are made, though neither the solid pass nor the shadow pictures run them: all are listed on
		// the CPU (TerrainRenderer.drawListed)
		"compute program: cull/pyramid", "compute program: cull/sections",
		// water's ripples and foam, made in compute
		"compute program: water/foam", "compute program: water/ripples");
	/** The buffers it keeps mapped, which a 4.1 device must stand in for with memory of its own. */
	private static final List<String> KEPT_MAPPED = List.of("terrain/command counts read-back", "terrain/upload ring");

	@Test
	void aFrameOfTerrainAsksOnlyForWhatIsListed() throws InterruptedException {
		FakeDevice device = FakeDevice.like41(new MemoryBudget(1L << 31));
		Map<Long, SectionMesh> meshes = new HashMap<>();
		TerrainStreamer.Source source = section -> {
			SectionMesh mesh = meshes.get(section);
			return mesh == null ? TerrainStreamer.Source.Snapshot.EMPTY : new TerrainStreamer.Source.Snapshot(TerrainStreamer.Source.State.READY, () -> mesh);
		};
		GlslPreprocessor.SourceLoader shaders = path -> Optional.of("#version 460 core\nvoid main() {}\n");
		TerrainStreamer streamer = new TerrainStreamer(device, source);
		TerrainRenderer renderer = new TerrainRenderer(device, streamer, shaders);
		try {
			long ahead = SectionKey.pack(6, 4, -14);
			meshes.put(ahead, new SectionMesh(quad(), quad(), 0, new float[] {100.5f, 66, -220.5f, 10, 1, 0.5f, 0.2f}));
			streamer.markDirty(ahead);
			for (int i = 0;; i++) {
				streamer.frame();
				TerrainStreamer.Stats stats = streamer.stats();
				if (stats.building() == 0 && stats.waiting() == 0 && i > 2)
					break;
				assertFalse(i > 2000, "the streamer never went idle: " + stats);
				Thread.sleep(1);
			}
			Matrix4f projection = new Matrix4f().setPerspective((float) Math.toRadians(70), 320f / 240f, 0.05f, 512);
			TerrainRenderer.View view = new TerrainRenderer.View(projection, 100.5, 64, -200.5, 320, 240, 1, 2, 3, 4, 0.5f, 0.6f, 0.7f, 1, 100, 200, false,
				false, 0.6f, 0.8f, 0, 1, 1, 1, 0, 0.4f, 0.6f, 1, 0, 1, 0, 0.6f, 0.8f, 0, 0, 0, 0, Float.NaN, 0, 0.4f, 0);
			for (int frame = 0; frame < 3; frame++) {
				renderer.beginFrame();
				renderer.draw(TerrainRenderer.Pass.OPAQUE, view);
				renderer.draw(TerrainRenderer.Pass.TRANSLUCENT, view);
			}
		} finally {
			renderer.close();
			streamer.close();
		}
		assertEquals(String.join("\n", new TreeSet<>(STILL_ASKED_FOR)), String.join("\n", device.beyond41),
			"what a frame of terrain asks for that OpenGL 4.1 does not have");
		assertEquals(String.join("\n", new TreeSet<>(KEPT_MAPPED)), String.join("\n", device.mapped41), "the buffers a frame of terrain keeps mapped");
	}

	/**
	 * The 4.1 device draws a mesh buffer's listed sections in one call, which gives no draw a base instance, and the vertex
	 * shaders read each quad's slot from the slots beside the mesh buffer instead (TerrainStreamer.meshSlots). For every
	 * command a listed pass draws, the slot beside each quad it draws is the base instance the command carries, which is
	 * what the shaders were given when each command was drawn by itself: a wrong one would move a whole section.
	 */
	@Test
	void eachQuadAListedPassDrawsHasItsCommandsSlotBesideIt() throws InterruptedException {
		FakeDevice fake = FakeDevice.like41(new MemoryBudget(1L << 31));
		int[] checked = new int[1];
		java.util.Set<Integer> slotsSeen = new TreeSet<>();
		GfxDevice device = (GfxDevice) java.lang.reflect.Proxy.newProxyInstance(GfxDevice.class.getClassLoader(), new Class<?>[] {GfxDevice.class},
			(proxy, method, arguments) -> {
				if (method.getName().equals("drawIndexedIndirectRuns") && arguments[5] == null) {
					GpuBuffer commands = (GpuBuffer) arguments[4];
					@SuppressWarnings("unchecked")
					List<GfxDevice.IndirectRun> runs = (List<GfxDevice.IndirectRun>) arguments[10];
					for (GfxDevice.IndirectRun run : runs) {
						if (run.more() == null)
							continue;
						assertEquals(TerrainVertex.SLOTS_BINDING, run.more().index());
						ByteBuffer read = ByteBuffer.allocate(run.commandCount() * 20).order(ByteOrder.nativeOrder());
						fake.readBuffer(commands, run.commandOffset(), read);
						for (int i = 0; i < run.commandCount(); i++) {
							int count = read.getInt(i * 20), first = read.getInt(i * 20 + 8), base = read.getInt(i * 20 + 12), instance = read.getInt(i * 20 + 16);
							if (count == 0)
								continue;
							ByteBuffer slots = ByteBuffer.allocate(count / 6 * 4).order(ByteOrder.nativeOrder());
							fake.readBuffer(run.more().buffer(), (base / 4 + first / 6) * 4L, slots);
							for (int quad = 0; quad < count / 6; quad++)
								assertEquals(instance, slots.getInt(quad * 4), "the slot beside quad " + quad + " of a command whose base instance is " + instance);
							checked[0] += count / 6;
							slotsSeen.add(instance);
						}
					}
				}
				try {
					return method.invoke(fake, arguments);
				} catch (java.lang.reflect.InvocationTargetException e) {
					throw e.getCause();
				}
			});
		Map<Long, SectionMesh> meshes = new HashMap<>();
		TerrainStreamer.Source source = section -> {
			SectionMesh mesh = meshes.get(section);
			return mesh == null ? TerrainStreamer.Source.Snapshot.EMPTY : new TerrainStreamer.Source.Snapshot(TerrainStreamer.Source.State.READY, () -> mesh);
		};
		GlslPreprocessor.SourceLoader shaders = path -> Optional.of("#version 460 core\nvoid main() {}\n");
		TerrainStreamer streamer = new TerrainStreamer(device, source);
		TerrainRenderer renderer = new TerrainRenderer(device, streamer, shaders);
		try {
			// (four sections ahead, each of a different number of quads, so that their ranges and slots differ)
			long[] sections = {SectionKey.pack(6, 4, -14), SectionKey.pack(6, 4, -15), SectionKey.pack(7, 4, -14), SectionKey.pack(5, 4, -15)};
			for (int i = 0; i < sections.length; i++) {
				meshes.put(sections[i], new SectionMesh(quads(i + 1), null, 0));
				streamer.markDirty(sections[i]);
			}
			for (int i = 0;; i++) {
				streamer.frame();
				TerrainStreamer.Stats stats = streamer.stats();
				if (stats.building() == 0 && stats.waiting() == 0 && i > 2)
					break;
				assertFalse(i > 2000, "the streamer never went idle: " + stats);
				Thread.sleep(1);
			}
			Matrix4f projection = new Matrix4f().setPerspective((float) Math.toRadians(70), 320f / 240f, 0.05f, 512);
			TerrainRenderer.View view = new TerrainRenderer.View(projection, 100.5, 64, -200.5, 320, 240, 1, 2, 3, 4, 0.5f, 0.6f, 0.7f, 1, 100, 200, false,
				false, 0.6f, 0.8f, 0, 1, 1, 1, 0, 0.4f, 0.6f, 1, 0, 1, 0, 0.6f, 0.8f, 0, 0, 0, 0, Float.NaN, 0, 0.4f, 0);
			for (int frame = 0; frame < 3; frame++) {
				renderer.beginFrame();
				renderer.draw(TerrainRenderer.Pass.OPAQUE, view);
			}
		} finally {
			renderer.close();
			streamer.close();
		}
		assertEquals(4, slotsSeen.size(), "each section was drawn, by its own slot: " + slotsSeen);
		assertTrue(checked[0] >= 1 + 2 + 3 + 4, "only " + checked[0] + " quads were checked");
	}

	private static ByteBuffer quad() {
		return quads(1);
	}

	/** So many quads, side by side along x. */
	private static ByteBuffer quads(int count) {
		QuadWriter writer = new QuadWriter(4 * count);
		for (int quad = 0; quad < count; quad++)
			for (float[] corner : new float[][] {{0, 0}, {0, 1}, {1, 1}, {1, 0}})
				writer.vertex(quad + corner[0], 1, corner[1], 0, corner[0], corner[1], 255, 255, 255, 255, 240, 240, 1, 0, 0, 1, 0);
		return writer.take();
	}
}
