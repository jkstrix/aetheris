package com.comedymonkey.aetheris.terrain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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

import com.comedymonkey.aetheris.gfx.api.GfxDevice;
import com.comedymonkey.aetheris.gfx.api.GpuBuffer;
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
	private static final int UNIFORM_BYTES = 3264, PASS = 316, RELIEF = 168, LIGHT_INFO = 544, LIGHT_KIND = 1584 + 12, ENTITY_MAP = 2816;
	/**
	 * Where lib/terrain_frame.glsl has the view, the view's bounds, last frame's view for reflections, the jitter, last
	 * frame's view for motion vectors and the camera's movement since.
	 */
	private static final int VIEW_PROJECTION = 0, FRUSTUM = 208, PREVIOUS_VIEW = 2672, REFLECTION = 2736, JITTER = 3168, MOTION_PREVIOUS = 3184,
		MOTION_FRAME = 3248;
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
		boolean sun;

		Rig() {
			GfxDevice device = (GfxDevice) Proxy.newProxyInstance(GfxDevice.class.getClassLoader(), new Class<?>[] {GfxDevice.class},
				(proxy, method, arguments) -> {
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
			float light = sun ? 1 : 0;
			return new TerrainRenderer.View(plainProjection(), x, y, z, 320, 240, 1, 2, 3, 4, 0.5f, 0.6f, 0.7f, 1, 100, 200, false, false, 0.6f, 0.8f, 0, light,
				light, light, 0, 0.4f, 0.6f, 1, 0, 1, 0, 0.6f, 0.8f, 0, 0, 0, 0, Float.NaN, 0, 0.4f, 0);
		}

		/** A view whose projection is shifted by a jitter, given in clip space for each unit of w, as AetherisClient shifts the game's. */
		TerrainRenderer.View jitteredView(double x, double y, double z, float jitterX, float jitterY) {
			float light = sun ? 1 : 0;
			Matrix4f shifted = plainProjection().translateLocal(jitterX, jitterY, 0);
			return new TerrainRenderer.View(shifted, x, y, z, 320, 240, 1, 2, 3, 4, 0.5f, 0.6f, 0.7f, 1, 100, 200, false, false, 0.6f, 0.8f, 0, light,
				light, light, 0, 0.4f, 0.6f, 1, 0, 1, 0, 0.6f, 0.8f, 0, 0, 0, 0, Float.NaN, 0, 0.4f, 0, jitterX, jitterY, 3, 8);
		}

		static Matrix4f plainProjection() {
			return new Matrix4f().setPerspective((float) Math.toRadians(70), 320f / 240f, 0.05f, 512);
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

	/** Two lights from outside the engine that the game's light levels know nothing of (AddedLights), three and six blocks east. */
	private static double[] twoAddedLights(boolean firstShadowed, double red) {
		double[] lights = new double[2 * AddedLights.NUMBERS];
		AddedLights.point(lights, 0, CAMERA_X + 3, CAMERA_Y, CAMERA_Z, 10, red, 0.25, 0.125, firstShadowed, false);
		AddedLights.point(lights, AddedLights.NUMBERS, CAMERA_X + 6, CAMERA_Y, CAMERA_Z, 10, 0.5, 0.5, 0.5, true, false);
		return lights;
	}

	/** A light from outside whose maker asked for terrain not to stop its light takes no shadow pictures; the next light has them. */
	@Test
	void anAddedLightWithoutShadowsTakesNoShadowPlace() throws InterruptedException {
		try (Rig rig = new Rig()) {
			rig.section(HERE, false);
			rig.renderer.setAddedLights(twoAddedLights(false, 0.5));
			rig.renderer.setShadowedLights(1);
			rig.draw();
			assertEquals(0, rig.kind(0), "the nearest has no shadow pictures");
			assertEquals(2, rig.kind(1), "the place goes to the next, which terrain does stop");

			// with its shadows asked for again, the nearest light takes the place
			rig.renderer.setAddedLights(twoAddedLights(true, 0.5));
			rig.draw();
			rig.draw();
			assertEquals(2, rig.kind(0));
			assertEquals(0, rig.kind(1));
		}
	}

	/**
	 * A light from outside that flickers or warms up changes only its colour, every frame: the new colour reaches the
	 * shaders, and the light grid and the shadow places, which do not depend on it, are not made again.
	 */
	@Test
	void anAddedLightsColourAloneChangingDoesNotRemakeTheGrid() throws InterruptedException {
		try (Rig rig = new Rig()) {
			rig.section(HERE, false);
			rig.renderer.setShadowedLights(2);
			rig.renderer.setAddedLights(twoAddedLights(true, 0.5));
			rig.draw();
			rig.draw();
			int sent = rig.fake.textureWrites;
			float kind = rig.kind(0);
			assertEquals(2, kind);

			rig.renderer.setAddedLights(twoAddedLights(true, 0.0625));
			assertEquals(0, rig.lightPicturesDrawn(), "no shadow pictures drawn again");
			assertEquals(sent, rig.fake.textureWrites, "the grid stands");
			assertEquals(kind, rig.kind(0), "the light keeps its place");
			assertEquals(0.0625, rig.uniforms.getFloat(1584), 1e-6, "the new colour is what the shaders have");
		}
	}

	/** The 16 numbers of a matrix in the uniform block, at a place. */
	private static Matrix4f matrixAt(ByteBuffer uniforms, int at) {
		return new Matrix4f().set(at, uniforms);
	}

	/**
	 * With jitter (stage U1) the view the shaders draw with is the shifted one, as the game's; the view's bounds that
	 * culling tests against, and the view the picture kept for reflections was seen from, are without the shift; and
	 * the shift itself is in the block.
	 */
	@Test
	void jitterShiftsTheDrawingAndNotTheCullingOrTheKeptView() throws InterruptedException {
		try (Rig rig = new Rig()) {
			rig.section(HERE, false);
			float jitterX = 2 * 0.25f / 320, jitterY = 2 * -0.375f / 240;
			TerrainRenderer.View view = rig.jitteredView(CAMERA_X, CAMERA_Y, CAMERA_Z, jitterX, jitterY);
			rig.renderer.beginFrame();
			rig.renderer.draw(TerrainRenderer.Pass.OPAQUE, view);
			assertTrue(matrixAt(rig.uniforms, VIEW_PROJECTION).equals(view.viewProjection(), 0), "the shaders draw with the shifted view");
			Matrix4f plain = Rig.plainProjection();
			org.joml.Vector4f plane = new org.joml.Vector4f();
			for (int i = 0; i < 6; i++) {
				plain.frustumPlane(i, plane);
				for (int c = 0; c < 4; c++)
					assertEquals(plane.get(c), rig.uniforms.getFloat(FRUSTUM + i * 16 + c * 4), 1e-6f, "plane " + i + " is the unshifted view's");
			}
			assertEquals(jitterX, rig.uniforms.getFloat(JITTER));
			assertEquals(jitterY, rig.uniforms.getFloat(JITTER + 4));
			assertEquals(3, rig.uniforms.getFloat(JITTER + 8), "the phase");
			assertEquals(8, rig.uniforms.getFloat(JITTER + 12), "of how many");

			// the blended pass keeps the picture for the next frame's reflections, with the view it was seen from
			rig.renderer.draw(TerrainRenderer.Pass.TRANSLUCENT, view);
			rig.renderer.beginFrame();
			rig.renderer.draw(TerrainRenderer.Pass.OPAQUE, rig.jitteredView(CAMERA_X, CAMERA_Y, CAMERA_Z, -jitterX, jitterY));
			assertEquals(1, rig.uniforms.getFloat(REFLECTION + 12), "there is a kept picture to read");
			assertTrue(matrixAt(rig.uniforms, PREVIOUS_VIEW).equals(plain, 1e-6f), "and the view it was seen from is without the shift");
		}
	}

	/** Without jitter the block says so, and every matrix in it is the view's own, as before there was jitter. */
	@Test
	void withoutJitterTheBlockIsAsBefore() throws InterruptedException {
		try (Rig rig = new Rig()) {
			rig.section(HERE, false);
			TerrainRenderer.View view = rig.view(CAMERA_X, CAMERA_Y, CAMERA_Z);
			assertFalse(view.jittered());
			assertTrue(rig.renderer.steady(view) == view.viewProjection(), "the very same matrix, not a copy worked out again");
			rig.draw();
			for (int i = 0; i < 4; i++)
				assertEquals(0, rig.uniforms.getFloat(JITTER + i * 4));
			assertTrue(matrixAt(rig.uniforms, VIEW_PROJECTION).equals(view.viewProjection(), 0));
		}
	}

	/** One whole frame of the world as the engine sees it: a new frame, the solid pass, the blended pass, the world drawn. */
	private static void frame(Rig rig, TerrainRenderer.View view) {
		rig.renderer.frameStarted();
		rig.renderer.beginFrame();
		rig.renderer.draw(TerrainRenderer.Pass.OPAQUE, view);
		rig.renderer.draw(TerrainRenderer.Pass.TRANSLUCENT, view);
		rig.renderer.levelDrawn();
	}

	/**
	 * Motion vectors (stage U2) cost nothing while they are off: no pass, no texture. On, one full-screen pass once the world
	 * is drawn; with their debug layer, one more to show them. Off again, their texture is let go of.
	 */
	@Test
	void motionVectorsAreMadeOnlyWhenWanted() throws InterruptedException {
		try (Rig rig = new Rig()) {
			rig.section(HERE, false);
			TerrainRenderer.View view = rig.view(CAMERA_X, CAMERA_Y, CAMERA_Z);
			frame(rig, view);
			int before = rig.fake.fullscreenDraws;
			frame(rig, view);
			int plain = rig.fake.fullscreenDraws - before;
			assertEquals(null, rig.renderer.motionVectors(), "off: none");
			assertFalse(rig.fake.leaked().contains("texture g-buffer/motion vectors"));

			rig.renderer.setMotionVectors(true);
			before = rig.fake.fullscreenDraws;
			frame(rig, view);
			assertEquals(plain + 1, rig.fake.fullscreenDraws - before, "one pass makes them");
			assertNotNull(rig.renderer.motionVectors());
			assertEquals(TerrainRenderer.DebugLayer.NONE, rig.renderer.debugLayer());
			// the world drawn a second time in the frame (another mod's view of it) makes them no second time
			before = rig.fake.fullscreenDraws;
			rig.renderer.levelDrawn();
			assertEquals(0, rig.fake.fullscreenDraws - before);

			rig.renderer.setDebugLayer(TerrainRenderer.DebugLayer.MOTION);
			before = rig.fake.fullscreenDraws;
			frame(rig, view);
			assertEquals(plain + 2, rig.fake.fullscreenDraws - before, "and one more shows them; the finished picture is drawn as usual under them");
			assertEquals(0, rig.uniforms.getFloat(160), "to the shaders no G-buffer layer is shown");

			rig.renderer.setMotionVectors(false);
			before = rig.fake.fullscreenDraws;
			frame(rig, view);
			assertEquals(plain + 2, rig.fake.fullscreenDraws - before, "the debug layer makes them whatever the setting says");
			rig.renderer.setDebugLayer(TerrainRenderer.DebugLayer.NONE);
			before = rig.fake.fullscreenDraws;
			frame(rig, view);
			assertEquals(plain, rig.fake.fullscreenDraws - before);
			assertEquals(null, rig.renderer.motionVectors());
			assertFalse(rig.fake.leaked().contains("texture g-buffer/motion vectors"), "the texture is let go of");
		}
	}

	/**
	 * What the motion vectors' pass is given: last frame's main view without its jitter, the camera's movement since, and
	 * this frame's jitter (upscale.MotionArithmeticTest shows what motion.frag makes of these). The first frame, and a
	 * frame after one in which the world was not drawn, have no last frame to be measured against.
	 */
	@Test
	void theMotionPassIsGivenLastFramesUnshiftedView() throws InterruptedException {
		try (Rig rig = new Rig()) {
			rig.section(HERE, false);
			rig.renderer.setMotionVectors(true);
			float jitterX = 2 * 0.25f / 320, jitterY = 2 * 0.125f / 240;
			frame(rig, rig.jitteredView(CAMERA_X, CAMERA_Y, CAMERA_Z, jitterX, jitterY));
			assertEquals(0, rig.uniforms.getFloat(MOTION_FRAME + 12), "the first frame has no last frame");

			frame(rig, rig.jitteredView(CAMERA_X + 0.5, CAMERA_Y - 0.25, CAMERA_Z + 2, -jitterX, jitterY));
			assertEquals(1, rig.uniforms.getFloat(MOTION_FRAME + 12));
			assertTrue(matrixAt(rig.uniforms, MOTION_PREVIOUS).equals(Rig.plainProjection(), 1e-6f), "last frame's view, its jitter taken out");
			assertEquals(0.5f, rig.uniforms.getFloat(MOTION_FRAME), 1e-6f, "this camera less last frame's");
			assertEquals(-0.25f, rig.uniforms.getFloat(MOTION_FRAME + 4), 1e-6f);
			assertEquals(2f, rig.uniforms.getFloat(MOTION_FRAME + 8), 1e-6f);
			assertEquals(-jitterX, rig.uniforms.getFloat(JITTER), "and this frame's jitter");

			// a frame in which the world is not drawn breaks the chain
			rig.renderer.frameStarted();
			frame(rig, rig.view(CAMERA_X, CAMERA_Y, CAMERA_Z));
			assertEquals(0, rig.uniforms.getFloat(MOTION_FRAME + 12));
			frame(rig, rig.view(CAMERA_X, CAMERA_Y, CAMERA_Z));
			assertEquals(1, rig.uniforms.getFloat(MOTION_FRAME + 12));
			assertEquals(0, rig.uniforms.getFloat(MOTION_FRAME), "standing still");
		}
	}

	/** Whether what was drawn over the terrain was relit this frame: only after the blended pass relit it, and only with the relight on. */
	@Test
	void theRendererSaysWhetherItRelitWhatWasDrawnOverTheTerrain() throws InterruptedException {
		try (Rig rig = new Rig()) {
			rig.section(HERE, false);
			rig.draw();
			assertFalse(rig.renderer.foreignRelit(), "not before the blended pass");
			rig.renderer.draw(TerrainRenderer.Pass.TRANSLUCENT, rig.view(CAMERA_X, CAMERA_Y, CAMERA_Z));
			assertTrue(rig.renderer.foreignRelit());
			rig.renderer.beginFrame();
			assertFalse(rig.renderer.foreignRelit(), "a new frame has relit nothing yet");

			rig.renderer.setRelightForeign(false);
			rig.draw();
			rig.renderer.draw(TerrainRenderer.Pass.TRANSLUCENT, rig.view(CAMERA_X, CAMERA_Y, CAMERA_Z));
			assertFalse(rig.renderer.foreignRelit(), "with the relight off");
		}
	}
}
