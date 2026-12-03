package com.comedymonkey.aetheris.terrain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.gfx.api.BufferDesc;
import com.comedymonkey.aetheris.gfx.api.BufferUsage;
import com.comedymonkey.aetheris.gfx.api.GfxDevice;
import com.comedymonkey.aetheris.gfx.api.GpuBuffer;
import com.comedymonkey.aetheris.gfx.api.GpuTexture;
import com.comedymonkey.aetheris.gfx.api.TextureDesc;
import com.comedymonkey.aetheris.gfx.api.TextureFormat;
import com.comedymonkey.aetheris.gfx.buffers.GeometryArena;
import com.comedymonkey.aetheris.memory.MemoryBudget;
import com.comedymonkey.aetheris.memory.MemoryCategory;
import com.comedymonkey.aetheris.mesh.QuadWriter;
import com.comedymonkey.aetheris.mesh.SectionMesh;
import com.comedymonkey.aetheris.mesh.TerrainVertex;
import com.comedymonkey.aetheris.scene.SectionKey;
import com.comedymonkey.aetheris.shader.GlslPreprocessor;
import com.comedymonkey.aetheris.testing.FakeDevice;

/**
 * What the terrain renderer tells a ray tracer (SunTracer) and when, played through with a tracer that writes down what
 * it is told, over a fake device: the sections it is told of when it is set and as they come and go, where their meshes
 * lie, when it is asked for rays, what it is given each frame, what happens when it fails, and when it is closed.
 * (gfx.vk.TracedSun, the tracer the game uses, needs a graphics card; its own arithmetic is tested in TracedSunTest.)
 */
class SunTracerTest {
	private static final int UNIFORM_BYTES = FrameUniforms.BYTES;
	/** Where lib/terrain_frame.glsl has "the sun's shadows on solid terrain were traced this frame" (uEntityShadow.y). */
	private static final int TRACED = 2820;
	private static final double CAMERA_X = 100.5, CAMERA_Y = 64, CAMERA_Z = -200.5;
	private static final float DAYLIGHT = 0.75f;
	private static final long HERE = SectionKey.pack(6, 4, -13), AHEAD = SectionKey.pack(6, 4, -14);

	/** A tracer that writes down what it is told, and answers as it is set to. */
	private static final class Recorder implements SunTracer {
		final FakeDevice fake;
		final List<String> events = new ArrayList<>();
		/** Each section it holds: its mesh buffer, offset, solid and holed vertices, blended vertices. */
		final Map<Long, Object[]> sections = new LinkedHashMap<>();
		final List<GpuBuffer> made = new ArrayList<>();
		/** What was still open of the buffers it gave, when it was closed. */
		final List<String> openAtClose = new ArrayList<>();
		boolean closed, failTrace, noDepthImage, answerNothing;
		int traces, atlases, depthDispatchesBefore = -1;
		float[] lights;
		int lightCount;
		float[] mirrorLight;
		GpuTexture depth, mirror, answer;
		/** What it was last told of how many rays to send (setRayShares), before each trace. */
		final List<String> shares = new ArrayList<>();

		/** What the buffers it gives are named, to be told from another tracer's. */
		final String name;

		Recorder(FakeDevice fake, String name) {
			this.fake = fake;
			this.name = name;
		}

		@Override
		public GeometryArena.BufferSource meshBuffers() {
			return (label, bytes) -> {
				GpuBuffer buffer = fake.createBuffer(new BufferDesc(name + "'s " + label, bytes, BufferUsage.GPU_ONLY, MemoryCategory.MESH));
				made.add(buffer);
				return buffer;
			};
		}

		@Override
		public void sectionStored(long section, GpuBuffer meshBuffer, long meshOffset, int solidVertices, int holedVertices, ByteBuffer blended, int blendedCount) {
			events.add("stored " + section);
			sections.put(section, new Object[] {meshBuffer, meshOffset, solidVertices, holedVertices, blended == null ? 0 : blendedCount});
		}

		@Override
		public void sectionReleased(long section) {
			events.add("released " + section);
			sections.remove(section);
		}

		@Override
		public void structureStored(long structure, ByteBuffer vertices, int vertexCount, ByteBuffer blended, int blendedCount) {}

		@Override
		public void structurePlaced(long structure, float[] rotation, double x, double y, double z) {}

		@Override
		public void structureReleased(long structure) {}

		@Override
		public GpuTexture depthImage(int width, int height) {
			events.add("depth image " + width + "x" + height);
			if (noDepthImage)
				return null;
			if (depth == null || depth.width() != width || depth.height() != height) {
				depth = fake.createTexture(TextureDesc.of("tracer's rays", width, height, TextureFormat.RGBA32F, MemoryCategory.FRAME));
				mirror = fake.createTexture(TextureDesc.of("tracer's mirrored rays", width, height, TextureFormat.RGBA32F, MemoryCategory.FRAME));
			}
			return depth;
		}

		@Override
		public GpuTexture mirrorImage() {
			events.add("mirror image");
			return mirror;
		}

		@Override
		public void setEntities(ByteBuffer corners, int quadCount, double anchorX, double anchorY, double anchorZ) {}

		@Override
		public void setRayShares(int lampTurn, int bounceShare) {
			shares.add(lampTurn + " " + bounceShare);
		}

		@Override
		public void setAtlas(ByteBuffer pixels, int width, int height) {
			atlases++;
			assertEquals(width * height * 4, pixels.remaining(), "the whole atlas, four bytes a texel");
		}

		@Override
		public GpuTexture trace(double cameraX, double cameraY, double cameraZ, int cameraBlockX, int cameraBlockY, int cameraBlockZ, float cameraFractionX,
			float cameraFractionY, float cameraFractionZ, float towardsLightX, float towardsLightY, float towardsLightZ, float[] lightPlaces, int lightCount,
			float[] mirrorLight) {
			traces++;
			events.add("trace");
			this.lights = lightPlaces.clone();
			this.lightCount = lightCount;
			this.mirrorLight = mirrorLight == null ? null : mirrorLight.clone();
			assertEquals(Math.floor(cameraX), cameraBlockX, "the block the camera is in");
			assertEquals(cameraX - cameraBlockX, cameraFractionX, 1e-4, "and where in it");
			assertEquals(cameraZ - cameraBlockZ, cameraFractionZ, 1e-4);
			if (failTrace)
				throw new IllegalStateException("the device was lost");
			if (answerNothing)
				return null;
			if (answer == null)
				answer = fake.createTexture(TextureDesc.of("tracer's answer", depth.width(), depth.height(), TextureFormat.RGBA32F, MemoryCategory.FRAME));
			return answer;
		}

		@Override
		public String stats() {
			return "recorder";
		}

		@Override
		public void close() {
			closed = true;
			events.add("closed");
			for (String leak : fake.leaked())
				if (leak.startsWith("buffer " + name + "'s"))
					openAtClose.add(leak);
		}
	}

	/** A renderer over a fake device, with a look at the frame's numbers it sends the shaders (as RendererFrameTest has). */
	private static final class Rig implements AutoCloseable {
		final Map<Long, SectionMesh> meshes = new HashMap<>();
		final FakeDevice fake = new FakeDevice(new MemoryBudget(1L << 31));
		final TerrainStreamer streamer;
		final TerrainRenderer renderer;
		ByteBuffer uniforms;
		boolean sun = true;

		Rig() {
			GfxDevice device = (GfxDevice) Proxy.newProxyInstance(GfxDevice.class.getClassLoader(), new Class<?>[] {GfxDevice.class},
				(proxy, method, arguments) -> {
					if (method.getName().equals("writeBuffer") && "terrain/frame uniforms".equals(((GpuBuffer) arguments[0]).label())) {
						ByteBuffer data = (ByteBuffer) arguments[2];
						int offset = (int) (long) arguments[1];
						if (offset == 0 && data.remaining() == UNIFORM_BYTES)
							uniforms = ByteBuffer.allocateDirect(UNIFORM_BYTES).order(ByteOrder.nativeOrder());
						uniforms.put(offset, data, data.position(), data.remaining());
					}
					try {
						return method.invoke(fake, arguments);
					} catch (InvocationTargetException e) {
						throw e.getCause();
					}
				});
			TerrainStreamer.Source source = section -> {
				SectionMesh mesh = meshes.get(section);
				return mesh == null ? TerrainStreamer.Source.Snapshot.EMPTY
					: new TerrainStreamer.Source.Snapshot(TerrainStreamer.Source.State.READY, () -> mesh);
			};
			GlslPreprocessor.SourceLoader shaders = path -> Optional.of("#version 460 core\nvoid main() {}\n");
			streamer = new TerrainStreamer(device, source);
			renderer = new TerrainRenderer(device, streamer, shaders);
		}

		/** Quads of one block's top, each with these flags. */
		private static ByteBuffer quads(int... flags) {
			QuadWriter writer = new QuadWriter(4 * flags.length);
			for (int flag : flags)
				for (float[] corner : new float[][] {{0, 0}, {0, 1}, {1, 1}, {1, 0}})
					writer.vertex(corner[0], 1, corner[1], 0, corner[0], corner[1], 255, 255, 255, 255, 240, 240, 1, flag, 0, 1, 0);
			return writer.take();
		}

		/** Gives a section a mesh and waits for it to be on the GPU (or gone, for null). */
		void section(long section, SectionMesh mesh) throws InterruptedException {
			if (mesh == null) {
				meshes.remove(section);
				streamer.remove(section);
			} else {
				meshes.put(section, mesh);
				streamer.markDirty(section);
			}
			for (int i = 0; i < 2000; i++) {
				streamer.frame();
				TerrainStreamer.Stats stats = streamer.stats();
				if (stats.building() == 0 && stats.waiting() == 0 && i > 2)
					return;
				Thread.sleep(1);
			}
			throw new AssertionError("the streamer never went idle: " + streamer.stats());
		}

		/** A solid quad and one with holes. */
		void solidSection(long section) throws InterruptedException {
			section(section, new SectionMesh(quads(0, TerrainVertex.FLAG_CUTOUT), null, 0));
		}

		/** Stained glass and nothing else. */
		void glassOnlySection(long section) throws InterruptedException {
			section(section, new SectionMesh(null, quads(0), 0));
		}

		TerrainRenderer.View view() {
			float light = sun ? 1 : 0;
			Matrix4f projection = new Matrix4f().setPerspective((float) Math.toRadians(70), 320f / 240f, 0.05f, 512);
			return new TerrainRenderer.View(projection, CAMERA_X, CAMERA_Y, CAMERA_Z, 320, 240, 1, 2, 3, 4, 0.5f, 0.6f, 0.7f, 1, 100, 200, false, false, 0.6f, 0.8f, 0,
				light, light, light, 0, 0.4f, 0.6f, 1, DAYLIGHT, 1, 0, 0.6f, 0.8f, 0, 0, 0, 0, Float.NaN, 0, 0.4f, 0);
		}

		void draw() {
			renderer.beginFrame();
			renderer.draw(TerrainRenderer.Pass.OPAQUE, view());
		}

		/** Whether the lighting pass was told this frame's sun was traced, and so reads the tracer's answer. */
		boolean tracedRead() {
			assertNotNull(uniforms, "the renderer sent the frame's numbers to the shaders");
			return uniforms.getFloat(TRACED) == 1;
		}

		private int tracers;

		Recorder tracer() {
			Recorder tracer = new Recorder(fake, "tracer " + ++tracers);
			renderer.setSunTracer(tracer);
			return tracer;
		}

		@Override
		public void close() {
			renderer.close();
			streamer.close();
		}
	}

	@Test
	void aTracerSetAfterSectionsAreStoredIsToldOfEachWithItsMeshWhereItNowLies() throws InterruptedException {
		try (Rig rig = new Rig()) {
			rig.solidSection(HERE);
			rig.glassOnlySection(AHEAD);
			Recorder tracer = rig.tracer();
			assertEquals(2, tracer.sections.size(), "both sections, at once: " + tracer.events);
			Object[] here = tracer.sections.get(HERE);
			assertTrue(tracer.made.contains(here[0]), "the solid mesh is told of in a buffer the tracer gave: the arena moved it there first");
			assertEquals(4, here[2], "four vertices of quads with no holes");
			assertEquals(4, here[3], "then four of quads with holes");
			assertEquals(0, here[4]);
			Object[] ahead = tracer.sections.get(AHEAD);
			assertNull(ahead[0], "stained glass alone has no solid mesh");
			assertEquals(0, ahead[2]);
			assertEquals(4, ahead[4], "its blended quad is given");
		}
	}

	@Test
	void whileATracerIsSetSectionsAreToldOfAsTheyComeChangeAndGo() throws InterruptedException {
		try (Rig rig = new Rig()) {
			Recorder tracer = rig.tracer();
			assertEquals(List.of(), tracer.events, "nothing to tell yet");
			rig.solidSection(HERE);
			assertTrue(tracer.made.contains(tracer.sections.get(HERE)[0]), "a section meshed now goes straight into the tracer's memory");
			rig.glassOnlySection(AHEAD);
			assertEquals(2, tracer.sections.size());

			// meshed again, now with no quad with holes
			rig.section(HERE, new SectionMesh(Rig.quads(0, 0, 0), null, 0));
			assertEquals(12, tracer.sections.get(HERE)[2]);
			assertEquals(0, tracer.sections.get(HERE)[3]);

			rig.section(HERE, null);
			rig.section(AHEAD, null);
			assertEquals(Map.of(), tracer.sections, "both let go of: " + tracer.events);
		}
	}

	@Test
	void takingTheTracerAwayMovesTheMeshesBackBeforeClosingItAndTellsItNothingMore() throws InterruptedException {
		try (Rig rig = new Rig()) {
			rig.solidSection(HERE);
			Recorder tracer = rig.tracer();
			assertFalse(tracer.made.isEmpty(), "the arena's buffers came from the tracer");
			rig.renderer.setSunTracer(null);
			assertTrue(tracer.closed);
			assertEquals(List.of(), tracer.openAtClose, "every buffer the tracer gave was let go of before it was closed");
			int told = tracer.events.size();
			rig.solidSection(AHEAD);
			rig.section(HERE, null);
			assertEquals(told, tracer.events.size(), "a closed tracer is told nothing");
			// (the fake device refuses to draw from a buffer that has been closed: the meshes are where they can be drawn)
			rig.draw();
			assertNull(rig.renderer.sunTracer());
		}
	}

	@Test
	void anotherTracerClosesTheFirstAndIsToldEverythingWhileTheSameOneGivenAgainIsToldNothingAgain() throws InterruptedException {
		try (Rig rig = new Rig()) {
			rig.solidSection(HERE);
			Recorder first = rig.tracer();
			int told = first.events.size();
			rig.renderer.setSunTracer(first);
			assertEquals(told, first.events.size(), "the same tracer again: nothing is told twice");
			assertFalse(first.closed);

			Recorder second = rig.tracer();
			assertTrue(first.closed);
			assertEquals(List.of(), first.openAtClose, "the meshes had moved to the second tracer's buffers first");
			assertTrue(second.made.contains(second.sections.get(HERE)[0]));
		}
	}

	@Test
	void closingTheRendererClosesItsTracer() throws InterruptedException {
		Recorder tracer;
		try (Rig rig = new Rig()) {
			rig.solidSection(HERE);
			tracer = rig.tracer();
		}
		assertTrue(tracer.closed);
		assertEquals(List.of(), tracer.openAtClose);
	}

	@Test
	void eachFrameWithTheSunUpTheTracerIsAskedForRaysOnceAfterTheirStartsAreStored() throws InterruptedException {
		try (Rig rig = new Rig()) {
			rig.solidSection(HERE);
			Recorder tracer = rig.tracer();
			rig.draw();
			assertEquals(1, tracer.traces);
			int depthAt = tracer.events.indexOf("depth image 320x240"), traceAt = tracer.events.indexOf("trace");
			assertTrue(depthAt >= 0 && depthAt < traceAt, "the image the starts go in is asked for first, at the frame's size: " + tracer.events);
			assertTrue(rig.tracedRead(), "the lighting pass reads the answer");
			rig.draw();
			assertEquals(2, tracer.traces, "once a frame");
			assertEquals(1, tracer.atlases, "the block atlas is sent once, not every frame");
		}
	}

	@Test
	void withNoSunOrNoShadowsOrNoEngineLightingTheTracerIsNotAskedAndTheMapsAreRead() throws InterruptedException {
		try (Rig rig = new Rig()) {
			rig.solidSection(HERE);
			Recorder tracer = rig.tracer();
			rig.sun = false;
			rig.draw();
			assertEquals(0, tracer.traces, "no sun or moon to send rays to");
			assertFalse(rig.tracedRead());

			rig.sun = true;
			TestSettings.set(rig.renderer, "shadows", false, "shadowDistance", 64, "shadowSize", 1024);
			rig.draw();
			assertEquals(0, tracer.traces, "shadows switched off");
			assertFalse(rig.tracedRead());

			TestSettings.set(rig.renderer, "shadows", true, "shadowDistance", 64, "shadowSize", 1024);
			TestSettings.set(rig.renderer, "engineLighting", false);
			rig.draw();
			assertEquals(0, tracer.traces, "the engine's lighting switched off");

			TestSettings.set(rig.renderer, "engineLighting", true);
			rig.draw();
			assertEquals(1, tracer.traces, "and asked again once all is back on");
			assertTrue(rig.tracedRead());
		}
	}

	@Test
	void aTracerWithNoImageForThisSizeOrNoAnswerLeavesTheShadowMapsInUse() throws InterruptedException {
		try (Rig rig = new Rig()) {
			rig.solidSection(HERE);
			Recorder tracer = rig.tracer();
			tracer.noDepthImage = true;
			rig.draw();
			assertEquals(0, tracer.traces, "not asked for rays it has nowhere to start from");
			assertFalse(rig.tracedRead());

			tracer.noDepthImage = false;
			tracer.answerNothing = true;
			rig.draw();
			assertEquals(1, tracer.traces);
			assertFalse(rig.tracedRead(), "no answer this frame: the maps are read");

			tracer.answerNothing = false;
			rig.draw();
			assertTrue(rig.tracedRead());
		}
	}

	@Test
	void aTracerThatFailsIsNotAskedAgainAndTheFrameGoesOnWithTheMapsUntilATracerIsSetAgain() throws InterruptedException {
		try (Rig rig = new Rig()) {
			rig.solidSection(HERE);
			Recorder tracer = rig.tracer();
			tracer.failTrace = true;
			rig.draw();
			assertEquals(1, tracer.traces);
			assertFalse(rig.tracedRead(), "the failure does not reach the frame: the maps are read");
			tracer.failTrace = false;
			rig.draw();
			assertEquals(1, tracer.traces, "a tracer that failed is not asked again");
			assertFalse(rig.tracedRead());
			// (it is still set, and still told of the terrain, so that switching traced shadows off closes it)
			rig.solidSection(AHEAD);
			assertTrue(tracer.sections.containsKey(AHEAD));

			Recorder next = rig.tracer();
			rig.draw();
			assertEquals(1, next.traces, "a tracer set afresh is asked");
			assertTrue(rig.tracedRead());
		}
	}

	@Test
	void theLightsAreGivenRelativeToTheCameraAndAtMostTheSixtyThreeNearest() throws InterruptedException {
		try (Rig rig = new Rig()) {
			rig.solidSection(HERE);
			Recorder tracer = rig.tracer();
			rig.renderer.setExtraLights(new double[] {CAMERA_X + 3, CAMERA_Y + 1, CAMERA_Z - 2, 10, 1, 1, 1});
			rig.draw();
			assertEquals(1, tracer.lightCount);
			assertEquals(3, tracer.lights[0], 1e-4);
			assertEquals(1, tracer.lights[1], 1e-4);
			assertEquals(-2, tracer.lights[2], 1e-4);
			assertEquals(10, tracer.lights[3], 1e-4, "and how far its light reaches");

			// seventy lights round the camera, each a little farther out than the last: the renderer places 63 of them (the
			// 64th place is kept for a carried light), and the rays are asked about those 63, which is as many as come back
			// (three numbers of 21 bits)
			double[] many = new double[70 * 7];
			for (int i = 0; i < 70; i++) {
				double angle = i * 2 * Math.PI / 70;
				many[i * 7] = CAMERA_X + Math.cos(angle) * (4 + i * 0.1);
				many[i * 7 + 1] = CAMERA_Y;
				many[i * 7 + 2] = CAMERA_Z + Math.sin(angle) * (4 + i * 0.1);
				many[i * 7 + 3] = 8;
				many[i * 7 + 4] = many[i * 7 + 5] = many[i * 7 + 6] = 1;
			}
			rig.renderer.setExtraLights(many);
			rig.draw();
			assertEquals(63, rig.renderer.lightsInUse());
			assertEquals(63, tracer.lightCount, "every light the renderer placed is asked about");
			for (int i = 0; i < 63; i++) {
				double away = Math.hypot(tracer.lights[i * 4], tracer.lights[i * 4 + 2]);
				assertTrue(away < 4 + 63 * 0.1 - 0.05, "light " + i + " is one of the 63 nearest: " + away);
			}
		}
	}

	@Test
	void aLightTerrainDoesNotStopIsGivenNoReachAndSoIsSentNoRay() throws InterruptedException {
		// (docs/phases/15-cost-of-the-frames-rays.md) no pass reads the answer for a light whose maker asked for no shadows:
		// the tracer is given it with no reach, so it sends it no ray (its rule: nothing at or beyond a light's reach)
		try (Rig rig = new Rig()) {
			rig.solidSection(HERE);
			Recorder tracer = rig.tracer();
			double[] added = new double[2 * AddedLights.NUMBERS];
			assertTrue(AddedLights.point(added, 0, CAMERA_X + 2, CAMERA_Y + 1, CAMERA_Z, 9, 1, 0.5, 0.25, true, false));
			assertTrue(AddedLights.point(added, AddedLights.NUMBERS, CAMERA_X - 2, CAMERA_Y + 1, CAMERA_Z, 11, 1, 0.5, 0.25, false, false));
			rig.renderer.setAddedLights(added);
			rig.draw();
			assertEquals(2, tracer.lightCount, "both are among the lights, and keep their places in the list");
			// (nearest first, both two blocks off: whichever is first, the shadowed one keeps its reach and the other has none)
			float first = tracer.lights[3], second = tracer.lights[7];
			assertEquals(Set.of(9f, 0f), Set.of(first, second), "the shadowed light reaches as far as it was given; the shadowless one nowhere");
			assertEquals(2, Math.abs(tracer.lights[first == 9f ? 0 : 4]), 1e-4, "and its place is as given");
		}
	}

	@Test
	void theTracerIsToldHowManyRaysToSendAndTheLightingPassWhichHalfOfTheLampsEachPixelAsked() throws InterruptedException {
		// (docs/phases/15-cost-of-the-frames-rays.md) by default every lamp at every pixel and every pixel's bounced ray
		try (Rig rig = new Rig()) {
			rig.solidSection(HERE);
			Recorder tracer = rig.tracer();
			rig.draw();
			assertEquals(List.of("0 1"), tracer.shares, "every lamp, every pixel: as the picture was approved");
			assertEquals(1, rig.uniforms.getFloat(FrameUniforms.RAY_SHARES), "the lighting pass: every lamp was asked about");
			// half the lamps in turn, and one pixel in three's bounced ray: the half changes every frame, and the lighting
			// pass is told which it was
			TestSettings.set(rig.renderer, "tracedLampRays", 2, "tracedBounceRays", 3);
			rig.draw();
			rig.draw();
			assertEquals(List.of("0 1", "1 3", "2 3"), tracer.shares);
			assertEquals(2, rig.uniforms.getFloat(FrameUniforms.RAY_SHARES), "half the lamps");
			assertEquals(1, rig.uniforms.getFloat(FrameUniforms.RAY_SHARES + 4), "the second half, as the tracer was told (2 - 1)");
			rig.draw();
			assertEquals(0, rig.uniforms.getFloat(FrameUniforms.RAY_SHARES + 4), "and the first again");
			// out of range is held to what there is; and back to all
			TestSettings.set(rig.renderer, "tracedLampRays", 7, "tracedBounceRays", 9);
			rig.draw();
			assertTrue(tracer.shares.get(tracer.shares.size() - 1).endsWith(" 4"));
			TestSettings.set(rig.renderer, "tracedLampRays", 1, "tracedBounceRays", 1);
			rig.draw();
			assertEquals("0 1", tracer.shares.get(tracer.shares.size() - 1));
			assertEquals(1, rig.uniforms.getFloat(FrameUniforms.RAY_SHARES));
			// a frame whose rays gave no answer tells the lighting pass nothing of halves
			TestSettings.set(rig.renderer, "tracedLampRays", 2, "tracedBounceRays", 1);
			tracer.answerNothing = true;
			rig.draw();
			assertEquals(1, rig.uniforms.getFloat(FrameUniforms.RAY_SHARES));
		}
	}

	@Test
	void mirroredAndBouncedRaysAreAskedForOnlyWhenWantedAndSaidSoInTheLastNumber() throws InterruptedException {
		try (Rig rig = new Rig()) {
			rig.solidSection(HERE);
			Recorder tracer = rig.tracer();
			TestSettings.set(rig.renderer, "tracedReflections", false);
			TestSettings.set(rig.renderer, "tracedBounce", 0);
			rig.draw();
			assertNull(tracer.mirrorLight, "neither: no numbers for lighting what such rays meet");
			assertFalse(tracer.events.contains("mirror image"));

			TestSettings.set(rig.renderer, "tracedReflections", true);
			rig.draw();
			assertNotNull(tracer.mirrorLight);
			assertEquals(1, tracer.mirrorLight[10], "mirrored rays only");
			assertEquals(DAYLIGHT, tracer.mirrorLight[9], 1e-6, "how far it is day");

			TestSettings.set(rig.renderer, "tracedBounce", 0.5f);
			rig.draw();
			assertEquals(3, tracer.mirrorLight[10], "both");

			TestSettings.set(rig.renderer, "reflections", false);
			rig.draw();
			assertEquals(2, tracer.mirrorLight[10], "with the game's reflections off, bounced light only");
		}
	}

	/** Where lib/terrain_frame.glsl has "far terrain was in this frame's rays" (uEntityShadow.x). */
	private static final int FAR_TRACED = 2816;

	@Test
	void farTerrainIsGivenToATracerOnlyWhileItsSettingIsOnAndTheLightingPassIsToldOnlyWhenItIsDrawn() throws InterruptedException {
		try (Rig rig = new Rig()) {
			assertFalse(rig.renderer.farTerrainInRays(), "no tracer, nothing to give it to");
			Recorder tracer = rig.tracer();
			assertTrue(rig.renderer.farTerrainInRays(), "given while the setting is on (its default)");
			TestSettings.set(rig.renderer, "tracedFarTerrain", false);
			assertFalse(rig.renderer.farTerrainInRays());
			TestSettings.set(rig.renderer, "tracedFarTerrain", true);
			assertTrue(rig.renderer.farTerrainInRays());
			rig.solidSection(HERE);
			rig.draw();
			assertTrue(rig.tracedRead());
			assertEquals(0, rig.uniforms.getFloat(FAR_TRACED), "with no far terrain drawn the lighting pass keeps its rule for far terrain's pixels");
			rig.renderer.setSunTracer(null);
			assertTrue(tracer.closed);
			assertFalse(rig.renderer.farTerrainInRays(), "the tracer gone, far terrain is given to nothing");
			rig.draw();
			assertEquals(0, rig.uniforms.getFloat(FAR_TRACED));
		}
	}

	@Test
	void theDrawnSunMapsAreReadByNothingWhileFarTerrainIsInTheRays() {
		// without a traced answer, everything reads them
		assertTrue(SunShadowMaps.drawnMapRead(false, true, false, () -> false));
		assertTrue(SunShadowMaps.drawnMapRead(false, false, false, () -> false));
		// with one: only far terrain's pixels inside the map, while far terrain is drawn and not in the rays
		assertTrue(SunShadowMaps.drawnMapRead(true, true, false, () -> true));
		assertFalse(SunShadowMaps.drawnMapRead(true, true, false, () -> false));
		assertFalse(SunShadowMaps.drawnMapRead(true, false, false, () -> true));
		assertFalse(SunShadowMaps.drawnMapRead(true, true, true, () -> true), "far terrain in the rays takes the traced answer everywhere");
	}
}
