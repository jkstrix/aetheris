package com.comedymonkey.aetheris.upscale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.gfx.api.GfxDevice;
import com.comedymonkey.aetheris.gfx.api.GpuBuffer;
import com.comedymonkey.aetheris.gfx.api.GpuTexture;
import com.comedymonkey.aetheris.gfx.api.TextureDesc;
import com.comedymonkey.aetheris.gfx.api.TextureFormat;
import com.comedymonkey.aetheris.memory.MemoryBudget;
import com.comedymonkey.aetheris.memory.MemoryCategory;
import com.comedymonkey.aetheris.shader.GlslPreprocessor;
import com.comedymonkey.aetheris.testing.FakeDevice;

/**
 * What bringing the world up to the window's size costs in passes and memory with each setting (stages U3 and U4), and
 * what the temporal upscaler's shader is told: the sizes, the jitter, and whether the history may be read.
 */
class UpscalerTest {
	private static final GlslPreprocessor.SourceLoader SHADERS = path -> Optional.of("#version 460 core\nvoid main() {}\n");

	/** A fake device with a look at each write to the upscaler's uniform buffer. */
	private static final class Rig implements AutoCloseable {
		final FakeDevice fake = new FakeDevice(new MemoryBudget(1L << 30));
		final ByteBuffer uniforms = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder());
		final Upscaler upscaler;
		final GpuTexture motion;

		Rig() {
			GfxDevice device = (GfxDevice) Proxy.newProxyInstance(GfxDevice.class.getClassLoader(), new Class<?>[] {GfxDevice.class}, (proxy, method, arguments) -> {
				if (method.getName().equals("writeBuffer") && "upscale/frame uniforms".equals(((GpuBuffer) arguments[0]).label())) {
					ByteBuffer data = (ByteBuffer) arguments[2];
					uniforms.put((int) (long) arguments[1], data, data.position(), data.remaining());
				}
				try {
					return method.invoke(fake, arguments);
				} catch (InvocationTargetException e) {
					throw e.getCause();
				}
			});
			upscaler = new Upscaler(device, SHADERS);
			motion = fake.createTexture(TextureDesc.of("motion vectors", 160, 120, TextureFormat.RGBA16F, MemoryCategory.FRAME));
		}

		Upscaler.Frame frame(int renderWidth, int outputWidth, long frame, boolean reset) {
			return new Upscaler.Frame(5, 7, renderWidth, renderWidth * 3 / 4, 6, outputWidth, outputWidth * 3 / 4, motion, 0.25f, -0.125f, frame, reset);
		}

		@Override
		public void close() {
			upscaler.close();
			motion.close();
		}
	}

	/** At the window's size there is nothing to stretch; drawn smaller, one smooth stretch into the window's colour. */
	@Test
	void aStretchOnlyWhenTheWorldIsDrawnSmaller() {
		try (Rig rig = new Rig()) {
			assertFalse(rig.upscaler.stretch(5, 320, 240, 6, 320, 240));
			assertEquals(0, rig.fake.fullscreenDraws, "the same size: nothing drawn");
			assertTrue(rig.upscaler.stretch(5, 160, 120, 6, 320, 240));
			assertEquals(1, rig.fake.fullscreenDraws);
			assertFalse(rig.fake.leaked().stream().anyMatch(label -> label.contains("upscale/history")), "a stretch keeps no history");
		}
	}

	/**
	 * The temporal upscaler is two passes a frame (mixing into the history, copying into the window's colour), and keeps
	 * two pictures at the window's size; it is told the sizes and the jitter in pixels of the render size.
	 */
	@Test
	void theTemporalUpscalerIsTwoPassesAndTwoPicturesAtTheWindowsSize() {
		try (Rig rig = new Rig()) {
			rig.upscaler.temporal(rig.frame(160, 320, 10, false));
			assertEquals(2, rig.fake.fullscreenDraws);
			assertEquals(2, rig.fake.leaked().stream().filter(label -> label.startsWith("texture upscale/history")).count());
			assertEquals(160, rig.uniforms.getFloat(0));
			assertEquals(120, rig.uniforms.getFloat(4));
			assertEquals(320, rig.uniforms.getFloat(8));
			assertEquals(240, rig.uniforms.getFloat(12));
			assertEquals(0.25f, rig.uniforms.getFloat(16), "the jitter across, in pixels of the render size");
			assertEquals(-0.125f, rig.uniforms.getFloat(20));
			// at the window's size it is temporal anti-aliasing: the same two passes
			rig.upscaler.temporal(rig.frame(320, 320, 11, false));
			assertEquals(4, rig.fake.fullscreenDraws);
			rig.upscaler.releaseHistory();
			assertEquals(0, rig.fake.leaked().stream().filter(label -> label.startsWith("texture upscale/history")).count(), "let go of when not in use");
		}
	}

	/** The history is read only when it is the frame before's, at this size, and no reset was asked for. */
	@Test
	void theHistoryIsReadOnlyStraightAfterTheFrameThatWroteIt() {
		try (Rig rig = new Rig()) {
			rig.upscaler.temporal(rig.frame(160, 320, 10, false));
			assertFalse(rig.upscaler.historyRead(), "the first frame has none");
			assertEquals(0, rig.uniforms.getFloat(24));
			rig.upscaler.temporal(rig.frame(160, 320, 11, false));
			assertTrue(rig.upscaler.historyRead());
			assertEquals(1, rig.uniforms.getFloat(24));
			rig.upscaler.temporal(rig.frame(160, 320, 13, false));
			assertFalse(rig.upscaler.historyRead(), "a frame went by without it");
			rig.upscaler.temporal(rig.frame(160, 320, 14, true));
			assertFalse(rig.upscaler.historyRead(), "a reset (a teleport, another world)");
			rig.upscaler.temporal(rig.frame(160, 320, 15, false));
			assertTrue(rig.upscaler.historyRead());
			rig.upscaler.temporal(rig.frame(160, 400, 16, false));
			assertFalse(rig.upscaler.historyRead(), "the window changed size");
			rig.upscaler.stretch(5, 160, 120, 6, 400, 300);
			rig.upscaler.temporal(rig.frame(160, 400, 18, false));
			rig.upscaler.temporal(rig.frame(160, 400, 19, false));
			assertTrue(rig.upscaler.historyRead());
			rig.upscaler.stretch(5, 160, 120, 6, 400, 300);
			rig.upscaler.temporal(rig.frame(160, 400, 20, false));
			assertFalse(rig.upscaler.historyRead(), "a frame that was only stretched leaves no history to build on");
			rig.upscaler.temporal(rig.frame(160, 400, 21, false));
			rig.upscaler.targetsRemade();
			rig.upscaler.temporal(rig.frame(160, 400, 22, false));
			assertFalse(rig.upscaler.historyRead(), "the game remade its targets");
		}
	}

	/**
	 * From the float scene (review SH15) the temporal upscaler reads the scene and leaves its history as the picture brought
	 * up, one pass and no copy into the window's colour, or copies it into a finished picture of its own when motion blur
	 * is to draw into it; the stretch for motion blur alone and DLSS's output go into that finished picture; and the cut to
	 * the window's colour is one pass more, its program made only then.
	 */
	@Test
	void fromTheFloatSceneThePictureIsBroughtUpInFloatsAndCutOnceAtTheEnd() {
		try (Rig rig = new Rig()) {
			GpuTexture scene = rig.fake.createTexture(TextureDesc.of("the float scene", 160, 120, TextureFormat.RGBA16F, MemoryCategory.FRAME));
			int programs = rig.fake.leaked().size();
			GpuTexture history = rig.upscaler.temporal(rig.frame(160, 320, 10, false), scene, false);
			assertEquals(1, rig.fake.fullscreenDraws, "the history alone: nothing copied");
			assertEquals("upscale/history 1", history.label());
			assertFalse(rig.fake.leaked().stream().anyMatch(label -> label.contains("finished picture")), "no picture of its own where the history will do");
			GpuTexture own = rig.upscaler.temporal(rig.frame(160, 320, 11, false), scene, true);
			assertTrue(rig.upscaler.historyRead());
			assertEquals(3, rig.fake.fullscreenDraws, "the history, and its copy for motion blur to draw into");
			assertEquals("upscale/finished picture in floats", own.label());
			assertEquals(TextureFormat.RGBA16F, own.format());
			assertEquals(320, own.width());
			assertTrue(rig.upscaler.stretchFinished(scene, 320, 240) == own, "the same picture at the same size");
			assertEquals(4, rig.fake.fullscreenDraws);
			assertTrue(rig.upscaler.dlssOutput(history, 6, true) == own);
			assertEquals(5, rig.fake.fullscreenDraws);
			int before = rig.fake.leaked().size();
			rig.upscaler.quantise(own, 6);
			assertEquals(6, rig.fake.fullscreenDraws);
			assertTrue(rig.fake.leaked().size() > before, "the cut's program is made when first asked for");
			rig.upscaler.releaseFinished();
			assertFalse(rig.fake.leaked().stream().anyMatch(label -> label.contains("finished picture")), "let go of when not in use");
			scene.close();
			assertTrue(programs > 0);
		}
	}

	@Test
	void nothingOfItsOwnIsLeftOpen() {
		FakeDevice fake;
		try (Rig rig = new Rig()) {
			fake = rig.fake;
			rig.upscaler.temporal(rig.frame(160, 320, 1, false));
			rig.upscaler.stretch(5, 160, 120, 6, 320, 240);
			GpuTexture scene = fake.createTexture(TextureDesc.of("the float scene", 160, 120, TextureFormat.RGBA16F, MemoryCategory.FRAME));
			rig.upscaler.quantise(rig.upscaler.temporal(rig.frame(160, 320, 2, false), scene, true), 6);
			scene.close();
		}
		assertEquals(List.of(), fake.leaked().stream().filter(label -> !label.startsWith("texture upscale/the ")).toList(),
			"only the game's own textures, which it imported, are not closed by it");
	}
}
