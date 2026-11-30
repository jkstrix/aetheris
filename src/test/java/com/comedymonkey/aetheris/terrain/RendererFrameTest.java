package com.comedymonkey.aetheris.terrain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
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
import com.comedymonkey.aetheris.gfx.api.GfxDevice;
import com.comedymonkey.aetheris.gfx.api.GpuBuffer;
import com.comedymonkey.aetheris.gfx.api.GpuProgram;
import com.comedymonkey.aetheris.material.PbrAtlases;
import com.comedymonkey.aetheris.memory.MemoryBudget;
import com.comedymonkey.aetheris.mesh.QuadWriter;
import com.comedymonkey.aetheris.mesh.SectionMesh;
import com.comedymonkey.aetheris.scene.SectionKey;
import com.comedymonkey.aetheris.shader.GlslPreprocessor;
import com.comedymonkey.aetheris.testing.FakeDevice;

/**
 * What the terrain renderer does in a frame that it need not do in every frame: which shadow pictures it draws again
 * when terrain changes, how often it sends the frame's numbers to the shaders, when it makes the light grid and the
 * full-frame copies, and when the entity shadow map is read.
 * <p>
 * Seen from outside: the draws, clears and uploads the fake device counts, and the block of numbers the renderer sends
 * the shaders, read at the places lib/terrain_frame.glsl declares.
 */
class RendererFrameTest {
	/** Lists of draw commands for each mesh buffer (TerrainRenderer.LISTS); the culling statistics come after them all. */
	private static final int LISTS = 5;
	private static final int UNIFORM_BYTES = 3168, SLOTS = 304, BLOCKS = 308, LIST_CAPACITY = 312, PASS = 316, RELIEF = 168, LIGHT_INFO = 544, LIGHT_KIND = 1584 + 12, ENTITY_MAP = 2816;
	private static final double CAMERA_X = 100.5, CAMERA_Y = 64, CAMERA_Z = -200.5;
	/** The section the camera is in (its corner is at 96, 64, -208), and the one in front of it, which is in view. */
	private static final long HERE = SectionKey.pack(6, 4, -13), AHEAD = SectionKey.pack(6, 4, -14);

	/** A renderer over a fake device, with a look at each write to the frame's uniform buffer on the way through. */
	private static final class Rig implements AutoCloseable {
		final Map<Long, SectionMesh> meshes = new HashMap<>();
		final FakeDevice fake = new FakeDevice(new MemoryBudget(1L << 31));
		final TerrainStreamer streamer;
		final TerrainRenderer renderer;
		/** The whole block as the shaders have it now: the last whole sending, with the part sendings since laid over it. */
		ByteBuffer uniforms;
		int wholeSendings;
		/** Each sending of a part of the block since the count was last emptied: where it began and how long it was. */
		final List<int[]> partSendings = new ArrayList<>();
		/** Each dispatch of the culling shader: which pass, the buffers it was given, and how many work groups. */
		final List<CullDispatch> cullDispatches = new ArrayList<>();
		/**
		 * What the culling shader's statistics come to in each of the view's two passes, written where the shader writes them
		 * as each pass is dispatched (the fake device runs no shader); null to write nothing.
		 */
		int[][] statistics;
		boolean sun;

		record CullDispatch(int pass, List<BufferBinding> buffers, int groups) {}

		Rig() {
			GfxDevice device = (GfxDevice) Proxy.newProxyInstance(GfxDevice.class.getClassLoader(), new Class<?>[] {GfxDevice.class},
				(proxy, method, arguments) -> {
					if (method.getName().equals("dispatchCompute") && arguments.length == 8 && ((GpuProgram) arguments[0]).label().equals("cull/sections")) {
						@SuppressWarnings("unchecked")
						List<BufferBinding> buffers = (List<BufferBinding>) arguments[1];
						int pass = uniforms.getInt(PASS);
						cullDispatches.add(new CullDispatch(pass, buffers, (int) arguments[5]));
						if (statistics != null && pass <= 1) {
							// four numbers a pass, after every list's count (cull/sections.comp, statistic)
							GpuBuffer counts = buffers.stream().filter(binding -> binding.index() == 4).findFirst().orElseThrow().buffer();
							ByteBuffer values = ByteBuffer.allocateDirect(16).order(ByteOrder.nativeOrder());
							for (int value : statistics[pass])
								values.putInt(value);
							values.flip();
							fake.writeBuffer(counts, (LISTS * (long) uniforms.getInt(BLOCKS) + 4 * pass) * Integer.BYTES, values);
						}
					}
					if (method.getName().equals("writeBuffer") && "terrain/frame uniforms".equals(((GpuBuffer) arguments[0]).label())) {
						ByteBuffer data = (ByteBuffer) arguments[2];
						int offset = (int) (long) arguments[1];
						if (offset == 0 && data.remaining() == UNIFORM_BYTES) {
							wholeSendings++;
							uniforms = ByteBuffer.allocateDirect(UNIFORM_BYTES).order(ByteOrder.nativeOrder());
						} else {
							partSendings.add(new int[] {offset, data.remaining()});
						}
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

		private static ByteBuffer quad() {
			QuadWriter writer = new QuadWriter(4);
			for (float[] corner : new float[][] {{0, 0}, {0, 1}, {1, 1}, {1, 0}})
				writer.vertex(corner[0], 1, corner[1], 0, corner[0], corner[1], 255, 255, 255, 255, 240, 240, 1, 0, 0, 1, 0);
			return writer.take();
		}

		/** Gives a section a mesh of one solid quad (and one blended quad, if asked) and these lights, and waits for it to be on the GPU. */
		void section(long section, boolean blended, float... lights) throws InterruptedException {
			meshes.put(section, new SectionMesh(quad(), blended ? quad() : null, 0, lights.length == 0 ? null : lights));
			streamer.markDirty(section);
			waitForStreamer();
		}

		/** Gives each of these sections a mesh of one solid quad, and waits for them all to be on the GPU. */
		void sections(long... sections) throws InterruptedException {
			for (long section : sections) {
				meshes.put(section, new SectionMesh(quad(), null, 0, null));
				streamer.markDirty(section);
			}
			waitForStreamer();
		}

		private void waitForStreamer() throws InterruptedException {
			for (int i = 0; i < 2000; i++) {
				streamer.frame();
				TerrainStreamer.Stats stats = streamer.stats();
				if (stats.building() == 0 && stats.waiting() == 0 && i > 2)
					return;
				Thread.sleep(1);
			}
			throw new AssertionError("the streamer never went idle: " + streamer.stats());
		}

		TerrainRenderer.View view(double x, double y, double z) {
			Matrix4f viewProjection = new Matrix4f().setPerspective((float) Math.toRadians(70), 320f / 240f, 0.05f, 512);
			float light = sun ? 1 : 0;
			return new TerrainRenderer.View(viewProjection, x, y, z, 320, 240, 1, 2, 3, 4, 0.5f, 0.6f, 0.7f, 1, 100, 200, false, false, 0.6f, 0.8f, 0, light,
				light, light, 0, 0.4f, 0.6f, 1, 0, 1, 0, 0.6f, 0.8f, 0, 0, 0, 0, Float.NaN, 0, 0.4f, 0);
		}

		/** Draws one frame's solid pass with the camera at a place. */
		void draw(double x, double y, double z) {
			renderer.beginFrame();
			renderer.draw(TerrainRenderer.Pass.OPAQUE, view(x, y, z));
		}

		void draw() {
			draw(CAMERA_X, CAMERA_Y, CAMERA_Z);
		}

		/** Draws a frame's solid pass and says how many of the sun's two shadow maps were drawn in it. */
		int sunMapsDrawn() {
			draw();
			renderer.beginFrame();
			return renderer.shadowRedraws();
		}

		/** Draws a frame's solid pass and says how many of the light sources' shadow pictures were drawn in it. */
		int lightPicturesDrawn() {
			draw();
			renderer.beginFrame();
			return renderer.lightShadowRedraws();
		}

		/** What the shaders were last told of a chosen light: 0 for one without shadow pictures, 2 and up for one with, in place n - 2. */
		float kind(int light) {
			assertNotNull(uniforms, "the renderer sent the frame's numbers to the shaders");
			assertTrue(light < Math.round(uniforms.getFloat(LIGHT_INFO)), "there is no light " + light);
			return uniforms.getFloat(LIGHT_KIND + light * 16);
		}

		@Override
		public void close() {
			renderer.close();
			streamer.close();
		}
	}

	/** Two lights from outside the engine, three and six blocks east of the camera. */
	private static double[] twoLights() {
		return new double[] {CAMERA_X + 3, CAMERA_Y, CAMERA_Z, 10, 1, 1, 1, CAMERA_X + 6, CAMERA_Y, CAMERA_Z, 10, 1, 1, 1};
	}

	/** The number of lights that cast shadows takes effect in the next frame, with the lights and the camera as they were. */
	@Test
	void shadowedLightsTakesEffectAtOnce() throws InterruptedException {
		try (Rig rig = new Rig()) {
			rig.section(HERE, false);
			rig.renderer.setExtraLights(twoLights());
			rig.renderer.setShadowedLights(1);
			rig.draw();
			assertEquals(2, rig.kind(0), "the nearest light has shadow pictures, in the first place");
			assertEquals(0, rig.kind(1), "the second has none");

			rig.renderer.setShadowedLights(2);
			assertEquals(6, rig.lightPicturesDrawn(), "the second light's six pictures are drawn in the next frame");
			assertEquals(2, rig.kind(0), "the first keeps its place and its pictures");
			assertEquals(3, rig.kind(1), "the second has the next place");

			rig.renderer.setShadowedLights(0);
			assertEquals(0, rig.lightPicturesDrawn());
			assertEquals(0, rig.kind(0), "no light reads shadow pictures it is no longer to have");
			assertEquals(0, rig.kind(1));

			rig.renderer.setShadowedLights(2);
			rig.draw();
			rig.draw();
			assertEquals(2, rig.kind(0));
			assertEquals(3, rig.kind(1));
		}
	}

	/** A shadow map is drawn again for terrain that changes inside its picture, and not for terrain that changes outside it. */
	@Test
	void aSunMapIsDrawnAgainOnlyForTerrainItCanSee() throws InterruptedException {
		try (Rig rig = new Rig()) {
			rig.sun = true;
			rig.section(HERE, false);
			assertEquals(2, rig.sunMapsDrawn(), "both maps, the first time");
			assertEquals(0, rig.sunMapsDrawn(), "and neither while nothing changes");

			// forty chunks east: far outside the wide map, which reaches 96 blocks
			long distant = SectionKey.pack(46, 4, -13);
			rig.section(distant, false);
			assertEquals(0, rig.sunMapsDrawn(), "a section arriving far away is in neither picture");
			rig.streamer.remove(distant);
			assertEquals(0, rig.sunMapsDrawn(), "nor is one leaving");

			// five chunks east: outside the near map (24 blocks), inside the wide one
			rig.section(SectionKey.pack(11, 4, -13), false);
			assertEquals(1, rig.sunMapsDrawn(), "a section in the wide map's picture alone");
			assertEquals(0, rig.sunMapsDrawn());

			rig.section(HERE, false);
			assertEquals(2, rig.sunMapsDrawn(), "the camera's own section is in both");
			assertEquals(0, rig.sunMapsDrawn());
		}
	}

	/** Far enough along the sun's line a section is out of a map's picture too: the picture reaches 256 blocks either way. */
	@Test
	void aSectionFarAboveOrBelowTheMapsIsOutOfTheirPictures() throws InterruptedException {
		try (Rig rig = new Rig()) {
			rig.sun = true;
			rig.section(HERE, false);
			assertEquals(2, rig.sunMapsDrawn());
			// straight towards the sun from the camera (0.6 east and 0.8 up for each block), 200 blocks along: over the camera
			// as the sun sees it, and within the picture's depth
			rig.section(SectionKey.pack(13, 14, -13), false);
			assertEquals(2, rig.sunMapsDrawn(), "between the sun and the camera, a section is in both pictures");
			// and 400 blocks along: still over the camera as the sun sees it, but beyond the picture's depth
			rig.section(SectionKey.pack(21, 24, -13), false);
			assertEquals(0, rig.sunMapsDrawn(), "beyond the picture's depth it is in neither");
		}
	}

	/** A light's shadow pictures are drawn again for terrain that changes within its reach, and not for terrain beyond it. */
	@Test
	void aLightsPicturesAreDrawnAgainOnlyForTerrainWithinItsReach() throws InterruptedException {
		try (Rig rig = new Rig()) {
			rig.section(HERE, false);
			rig.renderer.setExtraLights(new double[] {CAMERA_X + 3, CAMERA_Y, CAMERA_Z, 10, 1, 1, 1});
			assertEquals(6, rig.lightPicturesDrawn(), "its six pictures, the first time");
			assertEquals(0, rig.lightPicturesDrawn());

			rig.section(SectionKey.pack(46, 4, -13), false);
			assertEquals(0, rig.lightPicturesDrawn(), "a section arriving far away is beyond the light's reach");
			// three chunks east: its nearest geometry is more than the light's ten blocks (and one over) away
			rig.section(SectionKey.pack(9, 4, -13), false);
			assertEquals(0, rig.lightPicturesDrawn());

			rig.section(HERE, false);
			assertEquals(6, rig.lightPicturesDrawn(), "the section the light is in is within its reach");
			assertEquals(2, rig.kind(0), "and it has its pictures still");
		}
	}

	/** A carried light's pictures likewise. */
	@Test
	void aCarriedLightsPicturesAreDrawnAgainOnlyForTerrainWithinItsReach() throws InterruptedException {
		try (Rig rig = new Rig()) {
			rig.section(HERE, false);
			rig.renderer.setHeldLight(14, 1, 1, 1);
			assertEquals(6, rig.lightPicturesDrawn());
			assertEquals(0, rig.lightPicturesDrawn(), "standing still, they are kept");
			rig.section(SectionKey.pack(46, 4, -13), false);
			assertEquals(0, rig.lightPicturesDrawn());
			rig.section(HERE, false);
			assertEquals(6, rig.lightPicturesDrawn());
		}
	}

	/**
	 * The frame's numbers are sent whole twice in a solid pass (before culling, and before lighting, by when the shadow
	 * pictures have changed some of them); in between only the culling pass's number is sent, four bytes at a time.
	 */
	@Test
	void theFramesNumbersAreSentWholeTwiceInASolidPass() throws InterruptedException {
		try (Rig rig = new Rig()) {
			rig.section(HERE, false);
			rig.draw();
			rig.wholeSendings = 0;
			rig.partSendings.clear();
			int dispatches = rig.fake.computeDispatches;
			rig.draw();
			assertEquals(2, rig.wholeSendings);
			// a frame of 320 by 240 has a pyramid of 8 levels: two culling passes and eight levels
			assertEquals(10, rig.fake.computeDispatches - dispatches);
			for (int[] part : rig.partSendings) {
				assertEquals(PASS, part[0], "only the culling pass's number is sent by itself");
				assertEquals(4, part[1]);
			}
			// the number changes seven times: levels 2 to 7 are built from levels 1 to 6, and the second culling pass is 1
			assertEquals(7, rig.partSendings.size(), "and only when it differs from what the shaders already have");
			assertEquals(0, rig.uniforms.getInt(PASS), "the lighting pass is sent the whole block afresh");
		}
	}

	/** With no section at all there is nothing to cull: the block is still sent, for far terrain and the lighting pass. */
	@Test
	void theFramesNumbersAreSentWithNoSectionsToo() {
		try (Rig rig = new Rig()) {
			rig.draw();
			assertEquals(2, rig.wholeSendings);
			assertEquals(List.of(), rig.partSendings);
		}
	}

	/** The light grid is made and sent only when the lights chosen, or the grid's place, have changed. */
	@Test
	void theLightGridIsSentOnlyWhenItChanges() throws InterruptedException {
		try (Rig rig = new Rig()) {
			rig.section(HERE, false);
			double[] lights = twoLights();
			rig.renderer.setExtraLights(lights);
			rig.draw();
			int sent = rig.fake.textureWrites;

			// the lights are chosen again (the renderer cannot know they are the same), and come out as they were
			rig.renderer.setExtraLights(lights.clone());
			rig.draw();
			assertEquals(sent, rig.fake.textureWrites, "the same lights: the grid stands");

			// a section with a light of its own arrives, far out of range: every light is chosen again
			rig.section(SectionKey.pack(46, 4, -13), false, 8, 8, 8, 15, 1, 1, 1);
			rig.draw();
			assertEquals(2, rig.renderer.lightsInUse());
			assertEquals(sent, rig.fake.textureWrites, "a light far away changes nothing near");

			// two and a half blocks east: far enough for the lights to be chosen again, within the same cell of four blocks
			rig.draw(CAMERA_X + 2.5, CAMERA_Y, CAMERA_Z);
			assertEquals(sent, rig.fake.textureWrites, "the grid's corner has not moved");

			// and on into the next cell: the grid is laid out from a new corner
			rig.draw(CAMERA_X + 5, CAMERA_Y, CAMERA_Z);
			assertEquals(sent + 1, rig.fake.textureWrites);

			// a light moves
			lights[0] += 1;
			rig.renderer.setExtraLights(lights);
			rig.draw(CAMERA_X + 5, CAMERA_Y, CAMERA_Z);
			assertEquals(sent + 2, rig.fake.textureWrites);

			// lights off and on again: the grid is made again, whatever was there before
			rig.renderer.setLightSources(false);
			rig.draw(CAMERA_X + 5, CAMERA_Y, CAMERA_Z);
			rig.renderer.setLightSources(true);
			rig.draw(CAMERA_X + 5, CAMERA_Y, CAMERA_Z);
			assertEquals(sent + 3, rig.fake.textureWrites);
		}
	}

	/** The copy of the frame that water looks through is made only when blended terrain is in view. */
	@Test
	void theCopyBehindWaterIsMadeOnlyWithBlendedTerrainInView() throws InterruptedException {
		try (Rig rig = new Rig()) {
			// (bloom's own passes are not what is counted here)
			rig.renderer.setBloom(0);
			rig.section(HERE, false);
			rig.draw();
			int before = rig.fake.fullscreenDraws;
			rig.renderer.draw(TerrainRenderer.Pass.TRANSLUCENT, rig.view(CAMERA_X, CAMERA_Y, CAMERA_Z));
			// (at night with no clouds: no light in the air and no clouds are drawn)
			assertEquals(2, rig.fake.fullscreenDraws - before, "the relight of what the game drew, and the picture kept for reflections");
			assertEquals(0, rig.fake.draws.size());

			rig.section(AHEAD, true);
			rig.draw();
			before = rig.fake.fullscreenDraws;
			rig.renderer.draw(TerrainRenderer.Pass.TRANSLUCENT, rig.view(CAMERA_X, CAMERA_Y, CAMERA_Z));
			assertEquals(1, rig.fake.draws.size(), "the blended section is drawn");
			assertEquals(3, rig.fake.fullscreenDraws - before, "and the copy behind it was made first");

			// behind the camera, the same section is not in view
			rig.draw(CAMERA_X, CAMERA_Y, CAMERA_Z - 200);
			before = rig.fake.fullscreenDraws;
			rig.renderer.draw(TerrainRenderer.Pass.TRANSLUCENT, rig.view(CAMERA_X, CAMERA_Y, CAMERA_Z - 200));
			assertEquals(1, rig.fake.draws.size());
			assertEquals(2, rig.fake.fullscreenDraws - before);
		}
	}

	/** The entity shadow map is read only while it has something in it, and an empty one is not emptied again. */
	@Test
	void theEntityMapIsReadOnlyWhenSomethingWasDrawnIntoIt() throws InterruptedException {
		try (Rig rig = new Rig()) {
			rig.sun = true;
			rig.section(HERE, false);
			TerrainRenderer.View view = rig.view(CAMERA_X, CAMERA_Y, CAMERA_Z);

			assertNotNull(rig.renderer.beginEntityShadows(view));
			int clears = rig.fake.clears;
			rig.renderer.noEntityShadows();
			assertEquals(clears, rig.fake.clears, "a new map has nothing in it to empty");
			rig.draw();
			assertEquals(0, rig.uniforms.getFloat(ENTITY_MAP), "nothing was drawn into the map: it is not read");

			rig.renderer.beginEntityShadows(view);
			rig.renderer.clearEntityShadows();
			rig.renderer.entityShadowsDrawn(3);
			rig.draw();
			assertEquals(1, rig.uniforms.getFloat(ENTITY_MAP));

			// the next frame's picture is unchanged and nothing is drawn: the map still holds the last
			rig.renderer.beginEntityShadows(view);
			rig.draw();
			assertEquals(1, rig.uniforms.getFloat(ENTITY_MAP));

			// the entities leave: the map is emptied once, and not read
			rig.renderer.beginEntityShadows(view);
			clears = rig.fake.clears;
			rig.renderer.noEntityShadows();
			assertEquals(clears + 1, rig.fake.clears);
			rig.renderer.noEntityShadows();
			assertEquals(clears + 1, rig.fake.clears, "already empty");
			rig.draw();
			assertEquals(0, rig.uniforms.getFloat(ENTITY_MAP));

			// a draw that fails part-way never says what it drew: the map, emptied for it, is not read
			rig.renderer.beginEntityShadows(view);
			rig.renderer.clearEntityShadows();
			rig.draw();
			assertEquals(0, rig.uniforms.getFloat(ENTITY_MAP));
		}
	}

	/** With no normal map in the whole atlas no texture has relief, and the shaders are told to draw none. */
	@Test
	void reliefIsOffWhileNoTextureHasANormalMap() {
		try (Rig rig = new Rig()) {
			rig.renderer.setRelief(0.75f, true);
			rig.draw();
			assertEquals(0, rig.uniforms.getFloat(RELIEF), "no pack: no relief, whatever the setting");

			PbrAtlases none = PbrAtlases.none();
			rig.renderer.setPbrAtlases(new PbrAtlases(none.normal(), none.specular(), 7, 40, 3, 0));
			rig.draw();
			assertEquals(0.75f, rig.uniforms.getFloat(RELIEF), "a pack with normal maps: relief as set");

			rig.renderer.setRelief(0, true);
			rig.draw();
			assertEquals(0, rig.uniforms.getFloat(RELIEF));
		}
	}

	/**
	 * The culling shader goes through the section table a region at a time: one work group for each region's page of
	 * slots, with the list of region entries bound beside the table, saying where each region is.
	 */
	@Test
	void cullingGoesThroughTheTableARegionAtATime() throws InterruptedException {
		try (Rig rig = new Rig()) {
			// the camera's section and the one ahead share a region (sections 4 to 7 along x and y, -16 to -13 along z); a
			// section forty chunks east is in another
			rig.sections(HERE, AHEAD, SectionKey.pack(46, 4, -13));
			rig.draw();
			rig.cullDispatches.clear();
			rig.draw();
			assertEquals(2 * SectionTable.REGION_SECTIONS, rig.uniforms.getInt(SLOTS), "two pages of slots");
			assertEquals(List.of(0, 1), rig.cullDispatches.stream().map(Rig.CullDispatch::pass).toList(), "the view's two passes");
			for (Rig.CullDispatch dispatch : rig.cullDispatches) {
				assertEquals(2, dispatch.groups(), "one work group for each page");
				GpuBuffer regions = dispatch.buffers().stream().filter(binding -> binding.index() == 6).findFirst().orElseThrow().buffer();
				assertEquals("terrain/section regions", regions.label());
				ByteBuffer entries = ByteBuffer.allocateDirect(2 * SectionTable.REGION_BYTES).order(ByteOrder.nativeOrder());
				rig.fake.readBuffer(regions, 0, entries);
				// (the pages are given out in the order the sections reach the GPU, which the streamer's workers decide)
				int near = entries.getInt(0) == 4 ? 0 : SectionTable.REGION_BYTES, far = SectionTable.REGION_BYTES - near;
				assertEquals(List.of(4, 4, -16), List.of(entries.getInt(near), entries.getInt(near + 4), entries.getInt(near + 8)));
				assertEquals(2 | 2 << 4 | 2 << 6 | 3 << 10 | 2 << 12, entries.getInt(near + 12), "two sections, at places 2, 0, 2 and 2, 0, 3");
				assertEquals(List.of(44, 4, -16), List.of(entries.getInt(far), entries.getInt(far + 4), entries.getInt(far + 8)));
				assertEquals(2 | 3 << 4 | 2 << 6 | 3 << 10 | 1 << 12, entries.getInt(far + 12));
			}
		}
	}

	/**
	 * Slots come in whole pages, mostly empty when sections are spread out, so each list of commands is sized by the number
	 * of sections: a list never holds more commands than there are sections.
	 */
	@Test
	void commandListsAreSizedBySectionsNotBySlots() throws InterruptedException {
		try (Rig rig = new Rig()) {
			// seventy sections, each in a region of its own: seventy pages, more slots than the table first has room for
			long[] spread = new long[70];
			for (int i = 0; i < spread.length; i++)
				spread[i] = SectionKey.pack(6 + 4 * (i % 10), 4, -13 - 4 * (i / 10));
			rig.sections(spread);
			rig.draw();
			rig.fake.countedDraws.clear();
			rig.draw();
			assertEquals(70 * SectionTable.REGION_SECTIONS, rig.uniforms.getInt(SLOTS));
			assertEquals(4096, rig.uniforms.getInt(LIST_CAPACITY), "room for 4,096 commands a list, though the table has 8,192 slots");
			List<FakeDevice.CountedDraw> draws = rig.fake.countedDraws.stream().filter(draw -> draw.vertices().startsWith("terrain/arena")).toList();
			assertEquals(2, draws.size(), "one mesh buffer, drawn once for each pass");
			assertEquals((long) rig.uniforms.getInt(BLOCKS) * 4096 * 20, draws.get(1).commandOffset(), "the second pass's list begins where the shader writes it");
			assertEquals(70, draws.get(1).maxCount());
		}
	}

	/** What the culling shader counts for the overlay (regions passed over, sections tested one by one) is read back a frame later. */
	@Test
	void theCullingStatisticsAreReadBack() throws InterruptedException {
		try (Rig rig = new Rig()) {
			rig.sections(HERE, AHEAD, SectionKey.pack(46, 4, -13));
			// as the shader would write them: outside the view, hidden, sections tested, and a fourth number not used
			rig.statistics = new int[][] {{7, 0, 11, 0}, {13, 17, 19, 23}};
			rig.draw();
			assertEquals(new TerrainRenderer.CullingCounts(0, 0, 0, 0, 0, 0, 0), rig.renderer.cullingCounts(), "nothing has come back yet");
			rig.draw();
			assertEquals(new TerrainRenderer.CullingCounts(2, 3, 7, 11, 13, 17, 19), rig.renderer.cullingCounts());
		}
	}
}
