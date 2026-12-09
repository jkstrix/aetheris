package com.comedymonkey.aetheris.terrain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;
import com.comedymonkey.aetheris.memory.MemoryBudget;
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
		// culling on the GPU, and the draws whose count it leaves there: to be listed on the CPU in 4.1
		"compute program: cull/pyramid", "compute program: cull/sections", "compute dispatch: cull/pyramid", "compute dispatch: cull/sections",
		"counted draw: terrain/gbuffer", "counted draw: terrain/gbuffer, plain", "counted draw: terrain/shadow",
		// each section's place and the lights, read from storage buffers
		"storage buffers in a draw: terrain/forward", "storage buffers in a draw: terrain/gbuffer", "storage buffers in a draw: terrain/gbuffer, plain",
		"storage buffers in a draw: terrain/shadow",
		// water's ripples and foam, made in compute
		"compute program: water/foam", "compute program: water/ripples",
		// only for the rays, and made though nothing traces: to be made when first wanted
		"compute program: trace/depth", "compute program: trace/lamps", "compute program: trace/late", "compute program: trace/mirror");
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

	private static ByteBuffer quad() {
		QuadWriter writer = new QuadWriter(4);
		for (float[] corner : new float[][] {{0, 0}, {0, 1}, {1, 1}, {1, 0}})
			writer.vertex(corner[0], 1, corner[1], 0, corner[0], corner[1], 255, 255, 255, 255, 240, 240, 1, 0, 0, 1, 0);
		return writer.take();
	}
}
