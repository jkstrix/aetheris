package com.comedymonkey.aetheris.terrain;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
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
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.gfx.api.BufferBinding;
import com.comedymonkey.aetheris.gfx.api.BufferDesc;
import com.comedymonkey.aetheris.gfx.api.BufferUsage;
import com.comedymonkey.aetheris.gfx.api.GfxDevice;
import com.comedymonkey.aetheris.gfx.api.GpuBuffer;
import com.comedymonkey.aetheris.gfx.api.GpuProgram;
import com.comedymonkey.aetheris.gfx.api.GpuTexture;
import com.comedymonkey.aetheris.gfx.api.ImageBinding;
import com.comedymonkey.aetheris.gfx.api.TextureBinding;
import com.comedymonkey.aetheris.gfx.api.TextureDesc;
import com.comedymonkey.aetheris.gfx.api.TextureFormat;
import com.comedymonkey.aetheris.gfx.buffers.GeometryArena;
import com.comedymonkey.aetheris.memory.MemoryBudget;
import com.comedymonkey.aetheris.memory.MemoryCategory;
import com.comedymonkey.aetheris.mesh.QuadWriter;
import com.comedymonkey.aetheris.mesh.SectionMesh;
import com.comedymonkey.aetheris.scene.SectionKey;
import com.comedymonkey.aetheris.shader.GlslPreprocessor;
import com.comedymonkey.aetheris.testing.FakeDevice;

/**
 * What the renderer does with a ray tracer beyond the solid terrain's own rays (docs/phases/13): the late rays for what
 * is drawn after those are sent (entities, water and glass), and the sun's maps traced by rays for what reads the world
 * from the sun's side (the light in the air, the hand, and what has no late ray). Seen from outside, through a tracer
 * that only records what it is asked, and the passes' bindings as the device is given them.
 */
class TracedFrameTest {
	/** Where lib/terrain_frame.glsl has the two shadow maps' views and the late rays' flag (uDepthScale.w). */
	private static final int SHADOW_VIEWS = 368, LATE_FLAG = 2844;
	/** Where lib/terrain_frame.glsl has the lamps' four numbers (uLamps; docs/phases/14). */
	private static final int LAMPS = 2752;
	private static final double CAMERA_X = 100.5, CAMERA_Y = 64, CAMERA_Z = -200.5;
	/** A torch two blocks from the camera, as setExtraLights takes it: where, how far it reaches, its colour. */
	private static final double[] TORCH = {CAMERA_X + 2, CAMERA_Y + 1, CAMERA_Z - 3, 14, 1, 0.8, 0.6};
	/** The section the camera is in, and the one in front of it, which is in view. */
	private static final long HERE = SectionKey.pack(6, 4, -13), AHEAD = SectionKey.pack(6, 4, -14);

	/** A tracer that answers with textures of the fake device and writes down what it was asked. */
	private static class Tracer implements SunTracer {
		final FakeDevice fake;
		final GpuTexture rays, mirror, late, lamps;
		final GpuBuffer maps;
		boolean picture = true, lateAnswers = true;
		int traces, lateTraces, mapRequests;
		float[] views;
		float depthRange;
		/** Whether the late rays were asked for after this frame's rays, as they must be. */
		boolean lateAfterTrace = true, tracedThisFrame;
		/** How many lamps the last frame's rays were told of. */
		int lampsTold = -1;

		Tracer(FakeDevice fake) {
			this.fake = fake;
			rays = fake.createTexture(TextureDesc.of("tracer rays", 512, 512, TextureFormat.RGBA32F, MemoryCategory.FRAME));
			mirror = fake.createTexture(TextureDesc.of("tracer mirror", 512, 512, TextureFormat.RGBA32F, MemoryCategory.FRAME));
			late = fake.createTexture(TextureDesc.of("tracer late rays", 512, 512, TextureFormat.RGBA32F, MemoryCategory.FRAME));
			// (two whole numbers a pixel in the tracer; the fake device's format does not matter here)
			lamps = fake.createTexture(TextureDesc.of("tracer lamps' colours", 512, 512, TextureFormat.RGBA16F, MemoryCategory.FRAME));
			maps = fake.createBuffer(new BufferDesc("tracer maps", (long) SUN_MAP_SIZE * SUN_MAP_SIZE * 8, BufferUsage.GPU_ONLY, MemoryCategory.FRAME));
		}

		@Override
		public GeometryArena.BufferSource meshBuffers() {
			return (label, bytes) -> fake.createBuffer(new BufferDesc(label, bytes, BufferUsage.GPU_ONLY, MemoryCategory.MESH));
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
			return rays;
		}

		@Override
		public GpuTexture mirrorImage() {
			return mirror;
		}

		@Override
		public GpuTexture lampColourImage() {
			return lamps;
		}

		/** What it was last told of bent light before a trace, and whether it was told before the trace it was for. */
		Boolean bent;
		boolean bentBeforeTrace;

		@Override
		public void setBentLight(boolean on) {
			bent = on;
			bentBeforeTrace = true;
		}

		@Override
		public void setEntities(ByteBuffer corners, int quadCount, double anchorX, double anchorY, double anchorZ) {}

		/** How many times the block atlas was given. */
		int atlases;

		@Override
		public void setAtlas(ByteBuffer pixels, int width, int height) {
			atlases++;
		}

		@Override
		public GpuTexture trace(double cameraX, double cameraY, double cameraZ, int cameraBlockX, int cameraBlockY, int cameraBlockZ, float cameraFractionX,
			float cameraFractionY, float cameraFractionZ, float towardsLightX, float towardsLightY, float towardsLightZ, float[] lightPlaces, int lightCount,
			float[] mirrorLight) {
			traces++;
			lampsTold = lightCount;
			tracedThisFrame = picture;
			assertTrue(bentBeforeTrace, "told whether to bend light before the frame's rays are sent");
			bentBeforeTrace = false;
			return picture ? rays : null;
		}

		@Override
		public GpuBuffer sunMaps(float[] fromMaps, float range) {
			mapRequests++;
			views = fromMaps.clone();
			depthRange = range;
			return maps;
		}

		@Override
		public GpuTexture lateImage() {
			return late;
		}

		/** What it was last told of the see-through surfaces' mirrored late rays. */
		Boolean lateMirrors;

		@Override
		public void setLateMirrors(boolean on) {
			lateMirrors = on;
		}

		@Override
		public GpuTexture traceLate() {
			lateTraces++;
			lateAfterTrace &= tracedThisFrame;
			tracedThisFrame = false;
			return lateAnswers ? late : null;
		}

		@Override
		public String stats() {
			return "";
		}

		@Override
		public void close() {}
	}

	/**
	 * One call to the device that draws or dispatches: which program, what it was given at each texture unit (and in what
	 * format), its images and its storage buffers, and for a dispatch how many groups each way.
	 */
	private record Call(String method, String program, Map<Integer, String> textures, List<String> images, Map<Integer, String> buffers,
		Map<Integer, TextureFormat> formats, List<Integer> groups) {}

	private static final class Rig implements AutoCloseable {
		final Map<Long, SectionMesh> meshes = new HashMap<>();
		final FakeDevice fake = new FakeDevice(new MemoryBudget(1L << 31));
		final TerrainStreamer streamer;
		final TerrainRenderer renderer;
		final List<Call> calls = new ArrayList<>();
		/** The frame's numbers as each of calls was given them (a copy of uniforms then), null for a mark; cleared with calls by frame. */
		final List<ByteBuffer> uniformsAt = new ArrayList<>();
		ByteBuffer uniforms;
		/** What was last sent of where the lamps' pass runs (trace/lamps.comp's LampsRegion: the region, then the area's corner and the air's flag). */
		final int[] lampsRegion = new int[8];

		Rig() {
			GfxDevice device = (GfxDevice) Proxy.newProxyInstance(GfxDevice.class.getClassLoader(), new Class<?>[] {GfxDevice.class},
				(proxy, method, arguments) -> {
					String name = method.getName();
					if (name.equals("writeBuffer") && "terrain/frame uniforms".equals(((GpuBuffer) arguments[0]).label())) {
						ByteBuffer data = (ByteBuffer) arguments[2];
						int offset = (int) (long) arguments[1];
						if (uniforms == null)
							uniforms = ByteBuffer.allocateDirect(FrameUniforms.BYTES).order(ByteOrder.nativeOrder());
						uniforms.put(offset, data, data.position(), data.remaining());
					}
					if (name.equals("writeBuffer") && "lamp shadows' region".equals(((GpuBuffer) arguments[0]).label())) {
						ByteBuffer data = ((ByteBuffer) arguments[2]).duplicate().order(ByteOrder.nativeOrder());
						for (int i = 0; i < 8; i++)
							lampsRegion[i] = data.getInt(data.position() + i * 4);
					}
					if (name.startsWith("draw") || name.equals("dispatchCompute") && arguments.length > 5) {
						calls.add(call(name, arguments));
						uniformsAt.add(uniforms == null ? null : copy(uniforms));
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

		private static Call call(String name, Object[] arguments) {
			String program = null;
			Map<Integer, String> textures = new HashMap<>(), buffers = new HashMap<>();
			Map<Integer, TextureFormat> formats = new HashMap<>();
			List<String> images = new ArrayList<>();
			List<Integer> groups = new ArrayList<>();
			if (name.equals("dispatchCompute"))
				for (int i = arguments.length - 3; i < arguments.length; i++)
					groups.add((Integer) arguments[i]);
			for (Object argument : arguments) {
				if (argument instanceof GpuProgram one)
					program = one.label();
				if (argument instanceof List<?> list)
					for (Object item : list) {
						if (item instanceof TextureBinding binding) {
							textures.put(binding.unit(), binding.texture().label());
							formats.put(binding.unit(), binding.texture().format());
						}
						if (item instanceof ImageBinding binding)
							images.add(binding.texture().label());
						if (item instanceof BufferBinding binding)
							buffers.put(binding.index(), binding.buffer().label());
					}
			}
			return new Call(name, program, textures, images, buffers, formats, groups);
		}

		private static ByteBuffer quad() {
			QuadWriter writer = new QuadWriter(4);
			for (float[] corner : new float[][] {{0, 0}, {0, 1}, {1, 1}, {1, 0}})
				writer.vertex(corner[0], 1, corner[1], 0, corner[0], corner[1], 255, 255, 255, 255, 240, 240, 1, 0, 0, 1, 0);
			return writer.take();
		}

		void section(long section, boolean blended) throws InterruptedException {
			meshes.put(section, new SectionMesh(quad(), blended ? quad() : null, 0, null));
			streamer.markDirty(section);
			for (int i = 0; i < 2000; i++) {
				streamer.frame();
				TerrainStreamer.Stats stats = streamer.stats();
				if (stats.building() == 0 && stats.waiting() == 0 && i > 2)
					return;
				Thread.sleep(1);
			}
			throw new AssertionError("the streamer never went idle: " + streamer.stats());
		}

		/** A view by day, the sun up. */
		TerrainRenderer.View view() {
			Matrix4f projection = new Matrix4f().setPerspective((float) Math.toRadians(70), 320f / 240f, 0.05f, 512);
			return new TerrainRenderer.View(projection, CAMERA_X, CAMERA_Y, CAMERA_Z, 320, 240, 1, 2, 3, 4, 0.5f, 0.6f, 0.7f, 1, 100, 200, false, false, 0.6f, 0.8f, 0,
				1, 1, 1, 0, 0.4f, 0.6f, 1, 0, 1, 0, 0.6f, 0.8f, 0, 0, 0, 0, Float.NaN, 0, 0.4f, 0);
		}

		private static ByteBuffer copy(ByteBuffer from) {
			ByteBuffer to = ByteBuffer.allocateDirect(from.capacity()).order(ByteOrder.nativeOrder());
			to.put(0, from, 0, from.capacity());
			return to;
		}

		/** Writes down, among the calls, something a tracer was asked to do (with no frame's numbers beside it). */
		void mark(String what) {
			calls.add(new Call(what, null, Map.of(), List.of(), Map.of(), Map.of(), List.of()));
			uniformsAt.add(null);
		}

		/** Where the first call of {@code method} (a mark's name, or a device method's) is among the calls, -1 for none. */
		int indexOfMethod(String method) {
			for (int i = 0; i < calls.size(); i++)
				if (calls.get(i).method().equals(method))
					return i;
			return -1;
		}

		/** One frame: its solid pass and its blended pass; what was drawn and dispatched is in {@link #calls}. */
		void frame() {
			calls.clear();
			uniformsAt.clear();
			renderer.beginFrame();
			renderer.draw(TerrainRenderer.Pass.OPAQUE, view());
			renderer.draw(TerrainRenderer.Pass.TRANSLUCENT, view());
		}

		List<Call> of(String program) {
			return calls.stream().filter(call -> program.equals(call.program())).toList();
		}

		Call only(String program) {
			List<Call> found = of(program);
			assertEquals(1, found.size(), "one call of " + program + " in " + calls);
			return found.get(0);
		}

		/** How many of the sun's two drawn maps the last frame drew. */
		int sunMapsDrawn() {
			renderer.beginFrame();
			return renderer.shadowRedraws();
		}

		/** How many of the light sources' shadow pictures the last frame drew. */
		int lightPicturesDrawn() {
			renderer.beginFrame();
			return renderer.lightShadowRedraws();
		}

		float lateFlag() {
			return uniforms.getFloat(LATE_FLAG);
		}

		@Override
		public void close() {
			renderer.close();
			streamer.close();
		}
	}

	/**
	 * The block atlas is given to the tracer when first seen, not again each frame, and again once the game has stitched it
	 * again: the game keeps the texture's name across a resource reload, so only the stitching says so (review TR2).
	 */
	@Test
	void theBlockAtlasIsGivenAgainWhenTheGameStitchesItAgain() throws InterruptedException {
		try (Rig rig = new Rig()) {
			Tracer tracer = new Tracer(rig.fake);
			rig.section(HERE, false);
			rig.renderer.setSunTracer(tracer);
			rig.frame();
			assertEquals(1, tracer.atlases);
			rig.frame();
			rig.renderer.setPbrAtlases(com.comedymonkey.aetheris.material.PbrAtlases.none());
			rig.frame();
			assertEquals(1, tracer.atlases, "the same atlas: not given again");
			com.comedymonkey.aetheris.material.PbrAtlases none = com.comedymonkey.aetheris.material.PbrAtlases.none();
			rig.renderer.setPbrAtlases(new com.comedymonkey.aetheris.material.PbrAtlases(none.normal(), none.specular(), 7, 0, 0, 0));
			rig.frame();
			assertEquals(2, tracer.atlases, "stitched again: given again");
			rig.frame();
			assertEquals(2, tracer.atlases);
		}
	}

	/** Water and glass in view, entities relit: the late rays are sent after the frame's own, and every reader is given them. */
	@Test
	void theLateRaysAreSentAfterTheFramesRaysAndReadWhereTheyAnswer() throws InterruptedException {
		try (Rig rig = new Rig()) {
			Tracer tracer = new Tracer(rig.fake);
			rig.section(HERE, false);
			rig.section(AHEAD, true);
			rig.renderer.setSunTracer(tracer);
			rig.frame();

			assertEquals(1, tracer.traces);
			assertEquals(1, tracer.lateTraces);
			assertTrue(tracer.lateAfterTrace, "the late rays go through what this frame's rays put together");
			// the water and glass are drawn to say where they are, and the starts stored where the tracer reads them
			assertEquals(1, rig.of("trace/see-through").size());
			assertEquals(List.of("tracer late rays"), rig.only("trace/late").images());
			assertEquals(1, rig.lateFlag(), "the shaders are told there are late answers");
			// what the game drew is relit with them, and the water and glass are drawn with them and the see-through depth
			assertEquals("tracer late rays", rig.only("foreign/light").textures().get(12));
			Call blended = rig.only("terrain/forward");
			assertEquals("tracer late rays", blended.textures().get(13));
			assertEquals("g-buffer/water's surface", blended.textures().get(14));
		}
	}

	/**
	 * With traced reflections, the see-through surfaces are drawn with the pack's maps, the ways they mirror beside their
	 * depth, and the late rays told to send their mirrored rays; without, as before.
	 */
	@Test
	void theSeeThroughSurfacesAreGivenMirroredLateRaysOnlyWithTracedReflections() throws InterruptedException {
		try (Rig rig = new Rig()) {
			Tracer tracer = new Tracer(rig.fake);
			rig.section(HERE, false);
			rig.section(AHEAD, true);
			rig.renderer.setSunTracer(tracer);
			TestSettings.set(rig.renderer, "tracedReflections", true, "reflections", true);
			rig.frame();
			Call seeThrough = rig.only("trace/see-through");
			assertTrue(seeThrough.textures().keySet().containsAll(List.of(0, 2, 3)), "the atlas and the normal and specular maps: " + seeThrough.textures());
			assertEquals("g-buffer/water's surface", rig.only("trace/late").textures().get(3));
			assertEquals("g-buffer/see-through surface's mirrored way", rig.only("trace/late").textures().get(4));
			assertEquals(Boolean.TRUE, tracer.lateMirrors);

			TestSettings.set(rig.renderer, "tracedReflections", false);
			rig.frame();
			assertEquals("g-buffer/water's surface", rig.only("trace/late").textures().get(4), "the ways are not read");
			assertEquals(Boolean.FALSE, tracer.lateMirrors);
		}
	}

	/** The sun's maps are traced from the drawn maps' own views, made into depth textures, and read in their place. */
	@Test
	void theSunsMapsAreTracedFromTheDrawnMapsViewsAndReadInTheirPlace() throws InterruptedException {
		try (Rig rig = new Rig()) {
			Tracer tracer = new Tracer(rig.fake);
			rig.section(HERE, false);
			rig.section(AHEAD, true);
			rig.renderer.setSunTracer(tracer);
			TestSettings.set(rig.renderer, "volumetric", 1);
			rig.frame();

			assertEquals(1, tracer.mapRequests);
			assertNotNull(tracer.views);
			assertEquals(512, tracer.depthRange, "the drawn maps' depth: twice SHADOW_DEPTH");
			// each view turned about undoes the drawn map's own view, as the shaders were given it
			for (int map = 0; map < 2; map++) {
				Matrix4f drawn = new Matrix4f().set(rig.uniforms.slice(SHADOW_VIEWS + map * 64, 64).order(ByteOrder.nativeOrder()));
				Matrix4f back = new Matrix4f().set(tracer.views, map * 16);
				Matrix4f both = drawn.mul(back, new Matrix4f());
				assertTrue(both.equals(new Matrix4f(), 1.0e-3f), "map " + map + ": " + both);
			}
			assertEquals(2, rig.fake.depthDraws, "both maps made into depth textures");
			assertEquals(2, rig.of("trace/sun map").size());
			// the light in the air, what the game drew and the water and glass read the traced maps in the drawn ones' place
			for (String reader : new String[] {"sky/volumetric", "foreign/light", "terrain/forward"}) {
				Call call = rig.only(reader);
				assertEquals("traced sun map 0", call.textures().get(6), reader);
				assertEquals("traced sun map 1", call.textures().get(7), reader);
			}
			// the solid terrain still reads the drawn maps where it has no traced answer (far terrain)
			assertEquals("shadow map 0", rig.only("terrain/resolve").textures().get(6));

			// and the hand, drawn after the world, is lit from them too
			rig.renderer.beforeHand();
			rig.calls.clear();
			rig.renderer.relightHand(0, 15);
			Call hand = rig.only("foreign/light");
			assertEquals("traced sun map 0", hand.textures().get(6));
		}
	}

	/**
	 * The colour stained glass gave the sun's light is steadied with the shadow (open item RT4): the denoiser reads what it
	 * kept of both last frame and writes both, and the lighting pass reads both as written this frame; the two pictures
	 * turn about from frame to frame.
	 */
	@Test
	void theSunsColourIsSteadiedWithItsShadowAndReadAsSteadied() throws InterruptedException {
		try (Rig rig = new Rig()) {
			Tracer tracer = new Tracer(rig.fake);
			rig.section(HERE, false);
			rig.renderer.setSunTracer(tracer);
			for (int frame = 0; frame < 2; frame++) {
				rig.frame();
				Call denoise = rig.only("trace/denoise");
				Call resolve = rig.only("terrain/resolve");
				String kept = denoise.textures().get(3), made = resolve.textures().get(24);
				assertNotNull(kept, "the colour kept last frame is read");
				assertNotNull(made, "the lighting reads the steadied colour");
				assertTrue(kept.contains("traced sun's colour, steadied") && made.contains("traced sun's colour, steadied"), kept + ", " + made);
				assertFalse(kept.equals(made), "read from one picture and written to the other");
				// (and the shadow beside it, from the same turn)
				assertEquals(made.replace("traced sun's colour, steadied", "traced sun, steadied"), resolve.textures().get(15));
			}
		}
	}

	/** Each lamp's colour through glass (open item RT18) is read by the lighting pass beside the rays' answers, and only with them. */
	@Test
	void theLampsColoursAreReadWithTheRaysAnswers() throws InterruptedException {
		try (Rig rig = new Rig()) {
			Tracer tracer = new Tracer(rig.fake);
			rig.section(HERE, false);
			rig.renderer.setSunTracer(tracer);
			rig.frame();
			Call resolve = rig.only("terrain/resolve");
			assertEquals("tracer rays", resolve.textures().get(12));
			assertEquals("tracer lamps' colours", resolve.textures().get(23));

			// no answer this frame: nothing of it is read
			tracer.picture = false;
			rig.frame();
			assertNull(rig.only("terrain/resolve").textures().get(23));
		}
	}

	/** Light through glass is bent as the setting says (open item RT3), told to the tracer every frame before its rays. */
	@Test
	void theTracerIsToldWhetherToBendLightThroughGlass() throws InterruptedException {
		try (Rig rig = new Rig()) {
			Tracer tracer = new Tracer(rig.fake);
			rig.section(HERE, false);
			rig.renderer.setSunTracer(tracer);
			rig.frame();
			assertEquals(Boolean.TRUE, tracer.bent, "bent unless switched off");
			TestSettings.set(rig.renderer, "tracedRefraction", false);
			rig.frame();
			assertEquals(Boolean.FALSE, tracer.bent);
			TestSettings.set(rig.renderer, "tracedRefraction", true);
			rig.frame();
			assertEquals(Boolean.TRUE, tracer.bent);
		}
	}

	/** A frame whose own rays found nothing to answer sends no late rays and traces no maps: the drawn maps are read. */
	@Test
	void withoutAPictureFromTheTracerTheDrawnMapsAreRead() throws InterruptedException {
		try (Rig rig = new Rig()) {
			Tracer tracer = new Tracer(rig.fake);
			tracer.picture = false;
			rig.section(HERE, false);
			rig.section(AHEAD, true);
			rig.renderer.setSunTracer(tracer);
			rig.frame();

			assertEquals(0, tracer.lateTraces);
			assertEquals(0, rig.fake.depthDraws);
			assertTrue(rig.of("trace/late").isEmpty());
			assertEquals(0, rig.lateFlag());
			Call blended = rig.only("terrain/forward");
			assertEquals("shadow map 0", blended.textures().get(6));
			assertNull(blended.textures().get(13));

			// the tracer answers again: the next frame reads it
			tracer.picture = true;
			rig.frame();
			assertEquals(1, tracer.lateTraces);
			assertEquals(1, rig.lateFlag());
		}
	}

	/** When the late rays bring nothing back, the shaders are told so and nothing reads them. */
	@Test
	void lateRaysThatBringNothingBackAreNotRead() throws InterruptedException {
		try (Rig rig = new Rig()) {
			Tracer tracer = new Tracer(rig.fake);
			tracer.lateAnswers = false;
			rig.section(HERE, false);
			rig.section(AHEAD, true);
			rig.renderer.setSunTracer(tracer);
			rig.frame();

			assertEquals(1, tracer.lateTraces);
			assertEquals(0, rig.lateFlag());
			assertNull(rig.only("foreign/light").textures().get(12));
			assertNull(rig.only("terrain/forward").textures().get(13));
		}
	}

	/** With nothing relit and no water or glass in view, there is nothing to send late rays from. */
	@Test
	void noLateRaysWithNothingToSendThemFrom() throws InterruptedException {
		try (Rig rig = new Rig()) {
			Tracer tracer = new Tracer(rig.fake);
			rig.section(HERE, false);
			rig.renderer.setSunTracer(tracer);
			TestSettings.set(rig.renderer, "relightForeign", false);
			rig.frame();
			assertEquals(1, tracer.traces);
			assertEquals(0, tracer.lateTraces);
			assertTrue(rig.of("trace/late").isEmpty());
			assertTrue(rig.of("trace/see-through").isEmpty());

			// entities relit again: their late rays are sent, the water and glass not drawn for there are none in view
			TestSettings.set(rig.renderer, "relightForeign", true);
			rig.frame();
			assertEquals(1, tracer.lateTraces);
			assertTrue(rig.of("trace/see-through").isEmpty());
			assertFalse(rig.of("trace/late").isEmpty());
		}
	}

	/** Without a tracer nothing of this is done: the picture is made as it was before rays. */
	@Test
	void withoutATracerNothingOfItIsDone() throws InterruptedException {
		try (Rig rig = new Rig()) {
			rig.section(HERE, false);
			rig.section(AHEAD, true);
			TestSettings.set(rig.renderer, "volumetric", 1);
			rig.frame();
			for (String program : new String[] {"trace/late", "trace/see-through", "trace/sun map"})
				assertTrue(rig.of(program).isEmpty(), program);
			assertEquals(0, rig.fake.depthDraws);
			assertEquals(0, rig.lateFlag());
			for (String reader : new String[] {"sky/volumetric", "foreign/light", "terrain/forward"})
				assertEquals("shadow map 0", rig.only(reader).textures().get(6), reader);
		}
	}

	// ---- the lamps (docs/phases/14)

	/**
	 * With rays and a lamp, the lamps' traced shadows are steadied once a frame, after the sun's, from this frame's rays,
	 * the depth, the normals and the grid, building on the other turn's picture; and the lighting pass reads them.
	 */
	@Test
	void theLampsTracedShadowsAreSteadiedEachFrameAndReadByTheLightingPass() throws InterruptedException {
		try (Rig rig = new Rig()) {
			Tracer tracer = new Tracer(rig.fake);
			rig.section(HERE, false);
			rig.renderer.setSunTracer(tracer);
			rig.renderer.setExtraLights(TORCH);
			rig.frame();

			Call steadied = rig.only("trace/lamps");
			assertTrue(rig.calls.indexOf(rig.only("trace/denoise")) < rig.calls.indexOf(steadied), "after the sun's steadying");
			assertTrue(rig.calls.indexOf(steadied) < rig.calls.indexOf(rig.only("terrain/resolve")), "before the lighting pass");
			assertEquals("tracer rays", steadied.textures().get(0));
			assertEquals("g-buffer/depth", steadied.textures().get(1));
			assertTrue(steadied.textures().get(2).startsWith("g-buffer/lamp shadows, steadied "), "what was kept: " + steadied.textures().get(2));
			assertEquals(TextureFormat.RGB10_A2, steadied.formats().get(2), "the share in ten bits a colour, and whether it holds");
			assertEquals("g-buffer/normal", steadied.textures().get(3));
			assertEquals("light cells", steadied.textures().get(4));
			assertNotNull(steadied.textures().get(5), "the lightmap");
			String kept = steadied.textures().get(2);
			String made = kept.endsWith("0") ? kept.replace(" 0", " 1") : kept.replace(" 1", " 0");
			assertEquals(made, rig.only("terrain/resolve").textures().get(10), "the lighting pass reads what was made this frame");
			assertEquals(1, rig.uniforms.getFloat(LAMPS + 8), "and is told it is there");
			assertEquals(0, rig.uniforms.getFloat(LAMPS + 12), "the first frame has nothing of last frame's to build on");
			// one dispatch makes it, and keeps the lamps' answers aside for the light in the air (on unless set off)
			assertEquals("dispatchCompute", steadied.method());
			assertEquals(List.of(made, "g-buffer/lamps' reach for the air"), steadied.images(), "into this turn's picture, and the air's");
			assertEquals("lamp shadows' region", steadied.buffers().get(0));
			// the torch is two blocks off, the camera inside the box round its reach: the whole screen, in groups of 16
			assertArrayEquals(new int[] {0, 0, 319, 239, 0, 0, 1, 0}, rig.lampsRegion);
			assertEquals(List.of(20, 15, 1), steadied.groups());

			// the next frame builds on this one's, and the two pictures turn about
			rig.frame();
			assertEquals(made, rig.only("trace/lamps").textures().get(2));
			assertEquals(kept, rig.only("terrain/resolve").textures().get(10));
			assertEquals(1, rig.uniforms.getFloat(LAMPS + 12), "last frame's is there to build on");
		}
	}

	/**
	 * Measuring without the lamps' rays (batch 14, 14.0; FrameRays.noLampRays): with the dev property set the tracer is told
	 * of no lamps, read every frame, and without it of every lamp as before.
	 */
	@Test
	void whileMeasuringWithoutLampRaysTheTracerIsToldOfNoLamps() throws InterruptedException {
		try (Rig rig = new Rig()) {
			Tracer tracer = new Tracer(rig.fake);
			rig.section(HERE, false);
			rig.renderer.setSunTracer(tracer);
			rig.renderer.setExtraLights(TORCH);
			rig.frame();
			assertEquals(1, tracer.lampsTold, "the torch, as before");
			System.setProperty("aetheris.devNoLampRays", "true");
			try {
				rig.frame();
				assertEquals(0, tracer.lampsTold, "no lamp, while measuring without them");
			} finally {
				System.clearProperty("aetheris.devNoLampRays");
			}
			rig.frame();
			assertEquals(1, tracer.lampsTold, "and the torch again");
		}
	}

	/**
	 * With the switch off (FrameRays.BOUNCE_TILE, review RT-A11) the bounced light is gathered a pixel at a time, drawn into
	 * this turn's picture from the other's, as before, and the pass by groups is neither made nor run.
	 */
	@Test
	void theBouncedLightIsGatheredAPixelAtATimeAsBeforeWithTheSwitchOff() throws InterruptedException {
		try (Rig rig = new Rig()) {
			Tracer tracer = new Tracer(rig.fake);
			rig.section(HERE, false);
			rig.renderer.setSunTracer(tracer);
			for (int frame = 0; frame < 2; frame++) {
				rig.frame();
				Call bounce = rig.only("trace/bounce");
				assertEquals("drawFullscreen", bounce.method());
				assertEquals("tracer mirror", bounce.textures().get(0));
				assertEquals("g-buffer/depth", bounce.textures().get(1));
				assertTrue(bounce.textures().get(2).startsWith("g-buffer/bounced light "), bounce.textures().get(2));
				assertEquals(TextureFormat.RGBA16F, bounce.formats().get(2));
				assertEquals("g-buffer/normal", bounce.textures().get(3));
				assertTrue(rig.of("trace/bounce, by groups").isEmpty(), "the pass by groups is not run");
				String kept = bounce.textures().get(2);
				assertEquals(kept.endsWith("0") ? kept.replace(" 0", " 1") : kept.replace(" 1", " 0"), rig.only("terrain/resolve").textures().get(16),
					"the lighting reads this turn's picture");
			}
		}
	}

	/**
	 * With the shared steadying off (FrameRays.SHARED_STEADYING, batch 14's item 10) the sun's shadow and colour are
	 * steadied by trace/denoise.frag into the pictures they always were, and nothing of the shared steadying is made, run
	 * or read.
	 */
	@Test
	void withTheSharedSteadyingOffTheSunIsSteadiedAsBefore() throws InterruptedException {
		try (Rig rig = new Rig()) {
			Tracer tracer = new Tracer(rig.fake);
			rig.section(HERE, false);
			rig.renderer.setSunTracer(tracer);
			for (int frame = 0; frame < 2; frame++) {
				rig.frame();
				Call denoise = rig.only("trace/denoise");
				assertEquals("drawFullscreen", denoise.method());
				assertEquals(TextureFormat.R32F, denoise.formats().get(2), "the shadow kept in one float, as before");
				assertEquals(TextureFormat.RGB10_A2, denoise.formats().get(3));
				assertEquals(TextureFormat.R32F, rig.only("terrain/resolve").formats().get(15));
				for (Call call : rig.calls) {
					assertFalse(call.program() != null && call.program().contains("steady"), call.program());
					assertFalse(call.textures().values().stream().anyMatch(label -> label.contains("steadying's distance")), call.toString());
				}
			}
		}
	}

	/** Without lamps, with light sources off, or without rays, nothing is steadied and the lighting pass reads as before. */
	@Test
	void nothingIsSteadiedWithoutLampsOrRays() throws InterruptedException {
		try (Rig rig = new Rig()) {
			Tracer tracer = new Tracer(rig.fake);
			rig.section(HERE, false);
			rig.renderer.setSunTracer(tracer);
			rig.frame();
			assertTrue(rig.of("trace/lamps").isEmpty(), "no lamps");
			assertNull(rig.only("terrain/resolve").textures().get(10));
			assertEquals(0, rig.uniforms.getFloat(LAMPS + 8));

			rig.renderer.setExtraLights(TORCH);
			TestSettings.set(rig.renderer, "lightSources", false);
			rig.frame();
			assertTrue(rig.of("trace/lamps").isEmpty(), "light sources off");
			assertNull(rig.only("terrain/resolve").textures().get(10));
			assertEquals(0, rig.uniforms.getFloat(LAMPS + 8));

			TestSettings.set(rig.renderer, "lightSources", true);
			rig.frame();
			assertEquals(1, rig.of("trace/lamps").size(), "on again");
			// a frame without the steadying in between: what is in the other picture is not last frame's
			TestSettings.set(rig.renderer, "lightSources", false);
			rig.frame();
			TestSettings.set(rig.renderer, "lightSources", true);
			rig.frame();
			assertEquals(0, rig.uniforms.getFloat(LAMPS + 12), "what was made two frames ago is not built on");

			// the tracer gone: nothing steadied, nothing read
			rig.renderer.setSunTracer(null);
			rig.frame();
			assertTrue(rig.of("trace/lamps").isEmpty(), "no rays");
			assertNull(rig.only("terrain/resolve").textures().get(10));
			assertEquals(0, rig.uniforms.getFloat(LAMPS + 8));
		}
	}

	/** A frame whose rays found nothing has nothing to steady. */
	@Test
	void withoutAPictureFromTheTracerNoLampsAreSteadied() throws InterruptedException {
		try (Rig rig = new Rig()) {
			Tracer tracer = new Tracer(rig.fake);
			tracer.picture = false;
			rig.section(HERE, false);
			rig.renderer.setSunTracer(tracer);
			rig.renderer.setExtraLights(TORCH);
			rig.frame();
			assertTrue(rig.of("trace/lamps").isEmpty());
			assertNull(rig.only("terrain/resolve").textures().get(10));
			assertEquals(0, rig.uniforms.getFloat(LAMPS + 8));
		}
	}

	/**
	 * The light in the air is given what it needs for the lamps' glow while there are lamps: the terrain's depth, normals
	 * and light levels, and the rays' answers with rays or the lamps' shadow pictures without; and nothing of it without
	 * lamps.
	 */
	@Test
	void theLightInTheAirIsGivenTheLampsTexturesOnlyWhileThereAreLamps() throws InterruptedException {
		try (Rig rig = new Rig()) {
			Tracer tracer = new Tracer(rig.fake);
			rig.section(HERE, false);
			TestSettings.set(rig.renderer, "volumetric", 1);
			rig.frame();
			Call air = rig.only("sky/volumetric");
			for (int unit : new int[] {1, 2, 3, 4, 8})
				assertNull(air.textures().get(unit), "no lamps, nothing at " + unit);

			// lamps without rays: the terrain's layers, and the lamps' shadow pictures once some lamp has them
			rig.renderer.setExtraLights(TORCH);
			rig.frame();
			rig.frame();
			air = rig.only("sky/volumetric");
			assertEquals("g-buffer/depth", air.textures().get(1));
			assertEquals("g-buffer/normal", air.textures().get(2));
			assertEquals("g-buffer/light", air.textures().get(3));
			assertNull(air.textures().get(4), "no rays");
			assertEquals("light shadows", air.textures().get(8));

			// with rays, their answers as kept aside for the air, and not the pictures (which may not be drawn at all while
			// rays answer)
			rig.renderer.setSunTracer(tracer);
			rig.frame();
			air = rig.only("sky/volumetric");
			assertEquals("g-buffer/lamps' reach for the air", air.textures().get(4));
			assertNull(air.textures().get(8));
			Call kept = rig.only("trace/lamps");
			assertTrue(kept.images().contains("g-buffer/lamps' reach for the air"), "kept aside by the lamps' pass");
			assertEquals("tracer rays", kept.textures().get(0));
			assertEquals("g-buffer/depth", kept.textures().get(1));
			assertEquals(1, rig.lampsRegion[6], "told to keep them");

			// the light in the air off: nothing kept aside for it
			TestSettings.set(rig.renderer, "volumetric", 0);
			rig.frame();
			assertEquals(List.of(1), rig.of("trace/lamps").stream().map(call -> call.images().size()).toList(), "the steadied picture alone");
			assertEquals(0, rig.lampsRegion[6], "told not to keep them");
		}
	}

	/**
	 * With the late rays in the frame's own image (docs/phases/14-tracer-structures-and-cost.md), both readers of the
	 * lamps' answers read them before the late starts are stored over them, and the light in the air, drawn after,
	 * reads what was kept aside and nothing of the tracer's image.
	 */
	@Test
	void theLampsAnswersAreReadBeforeTheLateRaysTakeTheImageOver() throws InterruptedException {
		try (Rig rig = new Rig()) {
			Tracer tracer = new Tracer(rig.fake) {
				@Override
				public GpuTexture lateImage() {
					return rays;
				}

				@Override
				public GpuTexture traceLate() {
					super.traceLate();
					return rays;
				}
			};
			rig.section(HERE, false);
			rig.section(AHEAD, true);
			rig.renderer.setSunTracer(tracer);
			TestSettings.set(rig.renderer, "volumetric", 1);
			rig.renderer.setExtraLights(TORCH);
			rig.frame();
			int late = indexOf(rig.calls, "trace/late"), steadied = indexOf(rig.calls, "trace/lamps"), air = indexOf(rig.calls, "sky/volumetric");
			assertTrue(late >= 0 && steadied >= 0 && air >= 0, "every pass ran: " + rig.calls);
			assertTrue(steadied < late, "the lamps' answers are read, for the steadying and for the air, before the late starts are stored over them");
			assertEquals("tracer rays", rig.calls.get(steadied).textures().get(0));
			assertTrue(rig.calls.get(steadied).images().contains("g-buffer/lamps' reach for the air"));
			assertTrue(air > late);
			assertFalse(rig.calls.get(air).textures().containsValue("tracer rays"), "the light in the air reads nothing of the tracer's image");
			assertEquals("g-buffer/lamps' reach for the air", rig.calls.get(air).textures().get(4));
		}
	}

	// ---- what the lamps' passes cost (docs/phases/15-cost-of-the-lamps-passes.md)

	/** A torch behind the camera, as setExtraLights takes it: its reach in no part of the view. */
	private static final double[] TORCH_BEHIND = {CAMERA_X, CAMERA_Y + 1, CAMERA_Z + 20, 6, 1, 0.8, 0.6};
	/** A torch thirty blocks ahead: its reach in a small part of the view. */
	private static final double[] TORCH_AHEAD = {CAMERA_X, CAMERA_Y, CAMERA_Z - 30, 3, 1, 0.8, 0.6};

	/** The rectangle LampReach gives for these lights, seen from the rig's view. */
	private static int[] reachOf(Rig rig, double[] lights) {
		LampReach reach = new LampReach();
		reach.begin(320, 240);
		for (int i = 0; i < lights.length; i += 7)
			reach.add(rig.view().viewProjection(), (float) (lights[i] - CAMERA_X), (float) (lights[i + 1] - CAMERA_Y), (float) (lights[i + 2] - CAMERA_Z), (float) lights[i + 3]);
		return reach.region();
	}

	/**
	 * Lamps whose reach covers no part of the screen: the pass is not run, the lighting pass is told no pixel has a
	 * steadied share (and reads no picture), the light in the air is given no kept answers; and when a lamp comes into
	 * view again, nothing of two frames ago is built on.
	 */
	@Test
	void lampsThatCanLightNoPixelAreNotSteadiedAndNothingIsRead() throws InterruptedException {
		try (Rig rig = new Rig()) {
			Tracer tracer = new Tracer(rig.fake);
			rig.section(HERE, false);
			rig.renderer.setSunTracer(tracer);
			TestSettings.set(rig.renderer, "volumetric", 1);
			rig.renderer.setExtraLights(TORCH);
			rig.frame();
			assertEquals(1, rig.of("trace/lamps").size());

			rig.renderer.setExtraLights(TORCH_BEHIND);
			rig.frame();
			assertTrue(LampReach.isEmpty(reachOf(rig, TORCH_BEHIND)));
			assertTrue(rig.of("trace/lamps").isEmpty(), "not run");
			assertEquals(2, rig.uniforms.getFloat(LAMPS + 8), "no pixel has a steadied share");
			assertNull(rig.only("terrain/resolve").textures().get(10), "no picture read");
			assertNull(rig.only("sky/volumetric").textures().get(4), "nothing kept aside for the air");
			assertEquals("tracer rays", rig.only("terrain/resolve").textures().get(12), "the rays' answers read as ever");

			rig.renderer.setExtraLights(TORCH);
			rig.frame();
			assertEquals(1, rig.of("trace/lamps").size());
			assertEquals(1, rig.uniforms.getFloat(LAMPS + 8));
			assertEquals(0, rig.uniforms.getFloat(LAMPS + 12), "what was made two frames ago is not built on");
			rig.frame();
			assertEquals(1, rig.uniforms.getFloat(LAMPS + 12));
		}
	}

	/**
	 * The pass runs only over the rectangle the lamps' reach covers, in whole groups, and over what this turn's picture held
	 * outside it before, which it puts back to nothing; once that is done, the rectangle alone.
	 */
	@Test
	void theLampsPassRunsWhereTheLampsReachAndPutsBackWhatItsPictureHeldBefore() throws InterruptedException {
		try (Rig rig = new Rig()) {
			Tracer tracer = new Tracer(rig.fake);
			rig.section(HERE, false);
			rig.renderer.setSunTracer(tracer);
			int[] small = reachOf(rig, TORCH_AHEAD);
			assertFalse(LampReach.isEmpty(small));
			assertTrue((small[2] - small[0] + 1) * (small[3] - small[1] + 1) < 320 * 240 / 4, "a small part of the screen: " + java.util.Arrays.toString(small));

			// the whole screen, into the first picture
			rig.renderer.setExtraLights(TORCH);
			rig.frame();
			String whole = rig.only("trace/lamps").images().get(0);
			assertEquals(List.of(20, 15, 1), rig.only("trace/lamps").groups());

			// the torch ahead, into the second picture, which has held nothing: its rectangle alone
			rig.renderer.setExtraLights(TORCH_AHEAD);
			rig.frame();
			Call second = rig.only("trace/lamps");
			assertFalse(whole.equals(second.images().get(0)));
			assertArrayEquals(new int[] {small[0], small[1], small[2], small[3], small[0], small[1]}, java.util.Arrays.copyOf(rig.lampsRegion, 6));
			assertEquals(List.of(LampReach.groups(small[0], small[2]), LampReach.groups(small[1], small[3]), 1), second.groups());

			// into the first again, which held the whole screen: all of it, to put back to nothing outside the rectangle
			rig.frame();
			Call third = rig.only("trace/lamps");
			assertEquals(whole, third.images().get(0));
			assertArrayEquals(new int[] {small[0], small[1], small[2], small[3], 0, 0}, java.util.Arrays.copyOf(rig.lampsRegion, 6));
			assertEquals(List.of(20, 15, 1), third.groups());

			// and from then on the rectangle alone, in each
			for (int frame = 0; frame < 2; frame++) {
				rig.frame();
				assertEquals(List.of(LampReach.groups(small[0], small[2]), LampReach.groups(small[1], small[3]), 1), rig.only("trace/lamps").groups());
			}
			assertEquals(1, rig.uniforms.getFloat(LAMPS + 12), "each built on the frame before");
		}
	}

	/** The game's light where the eye is goes to the shaders as it is told, and as "not known" until it is. */
	@Test
	void theLightWhereTheEyeIsIsSentAsItIsTold() throws InterruptedException {
		try (Rig rig = new Rig()) {
			rig.section(HERE, false);
			rig.frame();
			assertEquals(-1, rig.uniforms.getFloat(LAMPS));
			assertEquals(-1, rig.uniforms.getFloat(LAMPS + 4));
			TestSettings.set(rig.renderer, "eyeBlockLight", 11, "eyeSkyLight", 4);
			rig.frame();
			assertEquals(11, rig.uniforms.getFloat(LAMPS));
			assertEquals(4, rig.uniforms.getFloat(LAMPS + 4));
			TestSettings.set(rig.renderer, "eyeBlockLight", 40, "eyeSkyLight", -3);
			rig.frame();
			assertEquals(15, rig.uniforms.getFloat(LAMPS), "held to the game's levels");
			assertEquals(-1, rig.uniforms.getFloat(LAMPS + 4));
		}
	}

	// ---- the drawn maps while rays answer (RT1)

	/** While the tracer answers and there is no far terrain, nothing reads the sun's drawn maps, and they are not drawn. */
	@Test
	void theSunsDrawnMapsAreNotDrawnWhileRaysAnswer() throws InterruptedException {
		try (Rig rig = new Rig()) {
			Tracer tracer = new Tracer(rig.fake);
			rig.section(HERE, false);
			rig.section(AHEAD, true);
			rig.renderer.setSunTracer(tracer);
			TestSettings.set(rig.renderer, "volumetric", 1);
			rig.frame();
			assertEquals(1, tracer.traces);
			assertEquals(0, rig.sunMapsDrawn(), "the rays and the traced maps answer for everything that read them");
			// the lighting pass is still given the drawn maps' textures (it reads them nowhere while rays answer)
			assertEquals("shadow map 0", rig.only("terrain/resolve").textures().get(6));
			for (String reader : new String[] {"sky/volumetric", "foreign/light", "terrain/forward"})
				assertEquals("traced sun map 0", rig.only(reader).textures().get(6), reader);
			rig.frame();
			assertEquals(0, rig.sunMapsDrawn());
		}
	}

	/**
	 * A frame without an answer from the tracer draws the drawn maps after asking it, out of date as they are from the
	 * frames that left them undrawn, before anything reads them; the next frame that has an answer leaves them again.
	 */
	@Test
	void aFrameWithoutAnAnswerDrawsTheMapsItReads() throws InterruptedException {
		try (Rig rig = new Rig()) {
			Tracer tracer = new Tracer(rig.fake);
			rig.section(HERE, false);
			rig.section(AHEAD, true);
			rig.renderer.setSunTracer(tracer);
			rig.frame();
			assertEquals(0, rig.sunMapsDrawn());

			tracer.picture = false;
			rig.frame();
			assertEquals(2, rig.sunMapsDrawn(), "both maps, never drawn before, are read this frame");
			// drawn after the rays were asked for and before the lighting pass and the water read them
			int shadow = indexOf(rig.calls, "terrain/shadow"), resolve = indexOf(rig.calls, "terrain/resolve");
			assertTrue(shadow >= 0 && shadow < resolve, "drawn before the lighting pass: " + rig.calls);
			assertEquals("shadow map 0", rig.only("terrain/forward").textures().get(6));

			rig.frame();
			assertEquals(0, rig.sunMapsDrawn(), "up to date now, and not drawn again for nothing changed");
			tracer.picture = true;
			rig.frame();
			assertEquals(0, rig.sunMapsDrawn());
		}
	}

	/** A tracer that fails leaves the frame to the drawn maps, which are drawn in that same frame. */
	@Test
	void aTracerThatFailsLeavesTheFrameToTheDrawnMapsDrawnThatFrame() throws InterruptedException {
		try (Rig rig = new Rig()) {
			Tracer tracer = new Tracer(rig.fake) {
				@Override
				public GpuTexture trace(double cameraX, double cameraY, double cameraZ, int cameraBlockX, int cameraBlockY, int cameraBlockZ, float cameraFractionX,
					float cameraFractionY, float cameraFractionZ, float towardsLightX, float towardsLightY, float towardsLightZ, float[] lightPlaces, int lightCount,
					float[] mirrorLight) {
					throw new IllegalStateException("a device lost, say");
				}
			};
			rig.section(HERE, false);
			rig.renderer.setSunTracer(tracer);
			rig.frame();
			assertEquals(2, rig.sunMapsDrawn());
			assertEquals("shadow map 0", rig.only("terrain/resolve").textures().get(6));
			// and after it, with the tracer no longer asked, where they always were
			rig.frame();
			assertEquals(0, rig.sunMapsDrawn());
		}
	}

	/**
	 * The light sources' shadow pictures are still drawn while rays answer: a carried light is not among the lights the
	 * rays are sent from, and the water, glass and entities take every lamp's shadows from the pictures.
	 */
	@Test
	void theLightSourcesPicturesAreStillDrawnWhileRaysAnswer() throws InterruptedException {
		try (Rig rig = new Rig()) {
			Tracer tracer = new Tracer(rig.fake);
			rig.section(HERE, false);
			rig.renderer.setSunTracer(tracer);
			TestSettings.set(rig.renderer, "shadowedLights", 2);
			TestSettings.set(rig.renderer, "heldReach", 14, "heldRed", 1, "heldGreen", 1, "heldBlue", 1);
			rig.frame();
			assertEquals(1, tracer.traces);
			assertEquals(6, rig.lightPicturesDrawn(), "the carried light's six");
		}
	}

	/** What a drawn map covers reaches across the ground as far as its box's farthest corner, and no farther. */
	@Test
	void aDrawnMapReachesAsFarAsTheFarthestCornerOfItsBox() {
		// a map 96 blocks either way and 256 deep, the sun overhead: its box stands on a square 192 across
		Matrix4f overhead = new Matrix4f().ortho(-96, 96, -96, 96, -256, 256).lookAlong(0, -1, 0, 0, 0, -1);
		assertTrue(SunShadowMaps.reachesBeyond(overhead, 135));
		assertFalse(SunShadowMaps.reachesBeyond(overhead, 136), "the square's corner is 96 times the root of two away");
		// the sun on the horizon in the east: the box lies along the ground, 256 east and west and 96 north and south
		Matrix4f low = new Matrix4f().ortho(-96, 96, -96, 96, -256, 256).lookAlong(-1, 0, 0, 0, 1, 0);
		assertTrue(SunShadowMaps.reachesBeyond(low, 273));
		assertFalse(SunShadowMaps.reachesBeyond(low, 274), "hypot(256, 96) is 273.4");
		// a map read with the camera off its middle, as between the steps its picture moves in
		Matrix4f shifted = new Matrix4f().ortho(-96, 96, -96, 96, -256, 256).lookAlong(0, -1, 0, 0, 0, -1).translate(-40, 0, 0);
		assertTrue(SunShadowMaps.reachesBeyond(shifted, Math.round(Math.hypot(136, 96)) - 1));
		assertFalse(SunShadowMaps.reachesBeyond(shifted, Math.round(Math.hypot(136, 96)) + 1));
	}

	private static int indexOf(List<Call> calls, String program) {
		for (int i = 0; i < calls.size(); i++)
			if (program.equals(calls.get(i).program()))
				return i;
		return -1;
	}

	// ---- what the late rays cost (RT21)

	/**
	 * The late rays' starts say in a buffer of the tracer's whether any was stored, for the tracer to send the late rays over
	 * the image or not at all; with a tracer that keeps none the shader is given one of the renderer's own.
	 */
	@Test
	void theLateRaysStartsSayInTheTracersBufferWhetherAnyWasStored() throws InterruptedException {
		try (Rig rig = new Rig()) {
			Tracer tracer = new Tracer(rig.fake);
			rig.section(HERE, false);
			rig.section(AHEAD, true);
			rig.renderer.setSunTracer(tracer);
			rig.frame();
			assertEquals("late rays' groups, for a tracer that keeps none", rig.only("trace/late").buffers().get(0));

			GpuBuffer groups = rig.fake.createBuffer(new BufferDesc("tracer late groups", 256, BufferUsage.GPU_ONLY, MemoryCategory.FRAME));
			Tracer keeping = new Tracer(rig.fake) {
				@Override
				public GpuBuffer lateGroups() {
					return groups;
				}
			};
			rig.renderer.setSunTracer(keeping);
			rig.frame();
			assertEquals("tracer late groups", rig.only("trace/late").buffers().get(0));
			assertEquals(1, keeping.lateTraces);
		}
	}

	/**
	 * A tracer may give its first image for the late rays: the frame's own answers in it have been read by the lighting pass
	 * before the late rays' starts are stored over them, and the late answers are what is read after.
	 */
	@Test
	void theLateRaysMayGoInTheFramesOwnImageOnceItsAnswersAreRead() throws InterruptedException {
		try (Rig rig = new Rig()) {
			Tracer tracer = new Tracer(rig.fake) {
				@Override
				public GpuTexture lateImage() {
					return rays;
				}

				@Override
				public GpuTexture traceLate() {
					super.traceLate();
					return rays;
				}
			};
			rig.section(HERE, false);
			rig.section(AHEAD, true);
			rig.renderer.setSunTracer(tracer);
			rig.frame();
			int resolve = indexOf(rig.calls, "terrain/resolve"), denoise = indexOf(rig.calls, "trace/denoise"), late = indexOf(rig.calls, "trace/late");
			assertEquals("tracer rays", rig.calls.get(resolve).textures().get(12), "the lighting pass reads the frame's answers");
			assertTrue(denoise >= 0 && denoise < late && resolve < late, "both readers of the frame's answers come before the late starts are stored over them");
			assertEquals(List.of("tracer rays"), rig.only("trace/late").images());
			for (int i = late + 1; i < rig.calls.size(); i++)
				assertFalse("terrain/resolve".equals(rig.calls.get(i).program()) || "trace/denoise".equals(rig.calls.get(i).program()),
					"nothing reads the frame's own answers after the late starts: " + rig.calls.get(i));
			assertEquals("tracer rays", rig.only("foreign/light").textures().get(12));
			assertEquals("tracer rays", rig.only("terrain/forward").textures().get(13));
			assertEquals(1, rig.lateFlag());
		}
	}

	/**
	 * A tracer that leaves OpenGL's wait for its rays to awaitRays (SunTracer.answersLater), or not, and marks among the
	 * rig's calls where it was handed the rays ("trace") and where OpenGL was told to wait for them ("awaitRays").
	 */
	private static final class LateTracer extends Tracer {
		final Rig rig;
		final boolean later;
		int owed;

		LateTracer(Rig rig, boolean later) {
			super(rig.fake);
			this.rig = rig;
			this.later = later;
		}

		@Override
		public GpuTexture trace(double cameraX, double cameraY, double cameraZ, int cameraBlockX, int cameraBlockY, int cameraBlockZ, float cameraFractionX,
			float cameraFractionY, float cameraFractionZ, float towardsLightX, float towardsLightY, float towardsLightZ, float[] lightPlaces, int lightCount,
			float[] mirrorLight) {
			assertEquals(0, owed, "the last frame's rays were taken back before these are handed over");
			GpuTexture answer = super.trace(cameraX, cameraY, cameraZ, cameraBlockX, cameraBlockY, cameraBlockZ, cameraFractionX, cameraFractionY, cameraFractionZ,
				towardsLightX, towardsLightY, towardsLightZ, lightPlaces, lightCount, mirrorLight);
			rig.mark("trace");
			owed++;
			return answer;
		}

		@Override
		public void awaitRays() {
			if (owed == 0)
				return;
			owed--;
			rig.mark("awaitRays");
		}

		@Override
		public boolean answersLater() {
			return later;
		}

		@Override
		public GpuTexture traceLate() {
			assertEquals(0, owed, "the frame's rays were taken back before the late rays are handed over");
			return super.traceLate();
		}
	}

	/** The tracer's images, which it reads starts from and answers in. */
	private static final List<String> TRACER_IMAGES = List.of("tracer rays", "tracer mirror", "tracer lamps' colours");

	/** Whether a call reads or writes anything the tracer answers in or reads from: its images, the lamps' colours, the sun's maps. */
	private static boolean touchesRays(Call call) {
		return call.textures().values().stream().anyMatch(TRACER_IMAGES::contains) || call.images().stream().anyMatch(TRACER_IMAGES::contains)
			|| call.buffers().containsValue("tracer maps");
	}

	/**
	 * The parts of the frame's numbers the rays' own passes read (the shaders in trace/, and terrain/forward.vert for the
	 * water): the view, fog, the debug view and the camera, the culling pass's number, the time, the steadying's last view
	 * and the reflections' number, and the motion; each {from, bytes}. And those the lamps' steadying reads besides: the
	 * lights, the lamps' four numbers (which it sends itself), the grid and the far lamps. And those the shadow pictures
	 * are drawn with: the view and the culling planes, the culling pass's number, the pyramid, the sun's maps' views and the
	 * light's face.
	 */
	private static final int[][] RAYS_READ = {{FrameUniforms.VIEW_PROJECTION, FrameUniforms.FRUSTUM}, {FrameUniforms.CULL, 16}, {FrameUniforms.TIME, 16},
		{FrameUniforms.PREVIOUS_VIEW_PROJECTION, 64 + 16}, {FrameUniforms.MOTION_PREVIOUS, 64 + 16}};
	private static final int[][] LAMPS_READ = {{FrameUniforms.LIGHT_INFO, FrameUniforms.LIGHT_FACE - FrameUniforms.LIGHT_INFO}, {FrameUniforms.LAMPS, 16},
		{FrameUniforms.LIGHT_GRID, 16}, {FrameUniforms.FAR_LAMPS, FrameUniforms.BYTES - FrameUniforms.FAR_LAMPS}};
	private static final int[][] PICTURES_READ = {{FrameUniforms.VIEW_PROJECTION, FrameUniforms.CULL + 16}, {FrameUniforms.PYRAMID, 16},
		{FrameUniforms.SHADOW_VIEW_PROJECTION, 128}, {FrameUniforms.LIGHT_FACE, 64}};

	private static void assertSameNumbers(ByteBuffer expected, ByteBuffer actual, int[][] read, String what) {
		for (int[] range : read)
			for (int at = range[0]; at < range[0] + range[1]; at += 4)
				assertEquals(expected.getInt(at), actual.getInt(at), what + ": the frame's numbers at " + at);
	}

	/**
	 * Two frames with a lamp, water and glass, and the light in the air, through a tracer that answers later or at once,
	 * each checked for the order of the hand-over and the wait: what was drawn in each, in order, with the frame's numbers
	 * each call was given put in {@code numbers}.
	 */
	private static List<List<Call>> twoFrames(boolean later, List<List<ByteBuffer>> numbers) throws InterruptedException {
		try (Rig rig = new Rig()) {
			LateTracer tracer = new LateTracer(rig, later);
			rig.section(HERE, false);
			rig.section(AHEAD, true);
			rig.renderer.setSunTracer(tracer);
			rig.renderer.setExtraLights(TORCH);
			TestSettings.set(rig.renderer, "volumetric", 1);
			List<List<Call>> frames = new ArrayList<>();
			for (int frame = 0; frame < 2; frame++) {
				rig.frame();
				int handed = rig.indexOfMethod("trace"), taken = rig.indexOfMethod("awaitRays");
				assertTrue(handed >= 0 && taken > handed, "the rays handed over, then taken back: " + rig.calls);
				assertEquals(1, rig.calls.stream().filter(call -> call.method().equals("awaitRays")).count(), "taken back once");
				assertEquals(0, tracer.owed);
				List<Call> between = rig.calls.subList(handed + 1, taken);
				for (Call call : between)
					assertFalse(touchesRays(call), "nothing between the hand-over and the wait reads what the rays answer or writes what they read: " + call);
				for (int i = 0; i < handed; i++)
					assertFalse(rig.calls.get(i).textures().values().stream().anyMatch(TRACER_IMAGES::contains), "nothing before the hand-over reads the tracer's images: "
						+ rig.calls.get(i));
				for (String reader : new String[] {"trace/denoise", "trace/lamps", "trace/sun map", "terrain/resolve", "trace/late", "terrain/forward", "sky/volumetric"})
					assertTrue(indexOf(rig.calls, reader) > taken, reader + " reads what the rays made, after the wait");
				if (!later)
					assertEquals(handed + 1, taken, "at once, as before: nothing between");
				else if (frame == 0)
					assertTrue(between.stream().anyMatch(call -> "terrain/shadow".equals(call.program())), "the lamp's pictures drawn while the rays are traced");
				frames.add(new ArrayList<>(rig.calls));
				numbers.add(new ArrayList<>(rig.uniformsAt));
			}
			return frames;
		}
	}

	/**
	 * With a tracer that answers later (review VK5), the lamps' shadow pictures are drawn between the rays' hand-over and
	 * OpenGL's wait for them, and nothing there reads what the rays answer or writes what they read; every pass that reads
	 * them comes after the wait. The same passes are drawn as with a tracer that answers at once, given the same, and the
	 * rays' own passes and the lighting pass read the same frame's numbers.
	 */
	@Test
	void whileTheRaysAreTracedOpenGlDrawsTheLampsPicturesAndNothingThatReadsTheRays() throws InterruptedException {
		List<List<ByteBuffer>> laterNumbers = new ArrayList<>(), onceNumbers = new ArrayList<>();
		List<List<Call>> later = twoFrames(true, laterNumbers), once = twoFrames(false, onceNumbers);
		for (int frame = 0; frame < 2; frame++) {
			List<String> a = later.get(frame).stream().map(Call::toString).sorted().toList(), b = once.get(frame).stream().map(Call::toString).sorted().toList();
			assertEquals(b, a, "frame " + frame + ": the same calls, given the same");
			for (String pass : new String[] {"trace/depth", "trace/mirror", "trace/water", "trace/denoise", "trace/lamps", "trace/sun map"}) {
				ByteBuffer x = numbersAt(later.get(frame), laterNumbers.get(frame), pass), y = numbersAt(once.get(frame), onceNumbers.get(frame), pass);
				assertNotNull(x, pass + " drawn");
				assertSameNumbers(y, x, RAYS_READ, "frame " + frame + ", " + pass);
				if (pass.equals("trace/lamps"))
					assertSameNumbers(y, x, LAMPS_READ, "frame " + frame + ", " + pass);
			}
			// the shadow pictures, each drawn with the same numbers wherever it is drawn
			for (String pictures : new String[] {"terrain/shadow", "structure/shadow", "cull/sections"}) {
				List<Integer> a1 = indicesOf(later.get(frame), pictures), b1 = indicesOf(once.get(frame), pictures);
				assertEquals(b1.size(), a1.size(), pictures);
				for (int k = 0; k < a1.size(); k++)
					assertSameNumbers(onceNumbers.get(frame).get(b1.get(k)), laterNumbers.get(frame).get(a1.get(k)), PICTURES_READ, "frame " + frame + ", " + pictures + " " + k);
			}
			// the lighting pass reads the whole block, as before
			ByteBuffer x = numbersAt(later.get(frame), laterNumbers.get(frame), "terrain/resolve"), y = numbersAt(once.get(frame), onceNumbers.get(frame), "terrain/resolve");
			for (int at = 0; at < FrameUniforms.BYTES; at += 4)
				assertEquals(y.getInt(at), x.getInt(at), "frame " + frame + ", the lighting pass's numbers at " + at);
		}
	}

	/** Where each call of {@code program} is among the calls, in order. */
	private static List<Integer> indicesOf(List<Call> calls, String program) {
		List<Integer> found = new ArrayList<>();
		for (int i = 0; i < calls.size(); i++)
			if (program.equals(calls.get(i).program()))
				found.add(i);
		return found;
	}

	/** The frame's numbers the last call of {@code program} was given, among calls and the numbers beside them; null for none. */
	private static ByteBuffer numbersAt(List<Call> calls, List<ByteBuffer> numbers, String program) {
		for (int i = calls.size() - 1; i >= 0; i--)
			if (program.equals(calls.get(i).program()))
				return numbers.get(i);
		return null;
	}
}
