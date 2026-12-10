package com.comedymonkey.aetheris.blur;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.gfx.api.FramebufferDesc;
import com.comedymonkey.aetheris.gfx.api.GfxDevice;
import com.comedymonkey.aetheris.gfx.api.GpuBuffer;
import com.comedymonkey.aetheris.gfx.api.GpuFramebuffer;
import com.comedymonkey.aetheris.gfx.api.GpuTexture;
import com.comedymonkey.aetheris.gfx.api.TextureDesc;
import com.comedymonkey.aetheris.gfx.api.TextureFormat;
import com.comedymonkey.aetheris.memory.MemoryBudget;
import com.comedymonkey.aetheris.memory.MemoryCategory;
import com.comedymonkey.aetheris.shader.GlslPreprocessor;
import com.comedymonkey.aetheris.testing.FakeDevice;

/**
 * What motion blur costs in passes and memory, and what its shaders are told (docs/phases/13-motion-blur.md): nothing at
 * all until it is asked for and after it is let go of; three passes in three places of a frame; tiles sized from the
 * window; the shutter halved for frame generation.
 */
class MotionBlurTest {
	private static final GlslPreprocessor.SourceLoader SHADERS = path -> Optional.of("#version 460 core\nvoid main() {}\n");

	/** A fake device with a look at each write to the blur's uniform buffer. */
	private static final class Rig implements AutoCloseable {
		final FakeDevice fake = new FakeDevice(new MemoryBudget(1L << 30));
		final ByteBuffer uniforms = ByteBuffer.allocateDirect(MotionBlur.UNIFORM_BYTES).order(ByteOrder.nativeOrder());
		final GfxDevice device;
		final MotionBlur blur;

		Rig() {
			device = (GfxDevice) Proxy.newProxyInstance(GfxDevice.class.getClassLoader(), new Class<?>[] {GfxDevice.class}, (proxy, method, arguments) -> {
				if (method.getName().equals("writeBuffer") && "blur/frame uniforms".equals(((GpuBuffer) arguments[0]).label())) {
					ByteBuffer data = (ByteBuffer) arguments[2];
					uniforms.put((int) (long) arguments[1], data, data.position(), data.remaining());
				}
				try {
					return method.invoke(fake, arguments);
				} catch (InvocationTargetException e) {
					throw e.getCause();
				}
			});
			blur = new MotionBlur(device, SHADERS);
		}

		/** A frame drawn at 320 by 240 for a window of 640 by 480, with a reference unless told otherwise. */
		MotionBlur.Frame frame(long frame, boolean reference, float halfShutter) {
			Matrix4f view = new Matrix4f().perspective(1.2f, 4f / 3f, 0.05f, 1000);
			return new MotionBlur.Frame(7, 320, 240, 640, 480, view, 0.001f, -0.002f, reference ? new Matrix4f(view).rotateY(0.01f) : null, 0.25f, 0, -0.5f,
				halfShutter, frame);
		}

		long blurObjects() {
			return fake.leaked().stream().filter(label -> label.contains("blur/")).count();
		}

		@Override
		public void close() {
			blur.close();
		}
	}

	/** Made and never asked for, it holds nothing on the device and draws nothing. */
	@Test
	void nothingIsMadeUntilItIsAskedFor() {
		try (Rig rig = new Rig()) {
			assertFalse(rig.blur.made());
			rig.blur.frameStarted();
			rig.blur.targetsRemade();
			rig.blur.release();
			assertEquals(0, rig.fake.fullscreenDraws);
			assertEquals(0, rig.fake.scopes);
			assertTrue(rig.fake.leaked().isEmpty(), "nothing on the device: " + rig.fake.leaked());
		}
	}

	/**
	 * A frame is one pass at the end of the world (the streaks, at the render size), one for the hand, and five once the
	 * world is at the window's size (tiles across, tiles, neighbourhoods, the copy, the gather).
	 */
	@Test
	void aFrameIsOnePassThenOneThenFive() {
		try (Rig rig = new Rig()) {
			rig.blur.velocity(rig.frame(10, true, 0.25f));
			assertTrue(rig.blur.made());
			assertEquals(1, rig.fake.fullscreenDraws);
			// (the fake device's imported textures are 320 by 240: the render size here)
			assertTrue(rig.blur.hand(rig.fake.importTexture("hand depth", 9), 10));
			assertEquals(2, rig.fake.fullscreenDraws);
			assertTrue(rig.blur.handMarked());
			assertTrue(rig.blur.gather(6, 640, 480, 10));
			assertEquals(7, rig.fake.fullscreenDraws);
			assertTrue(rig.blur.gathered());
			assertTrue(rig.fake.leaked().contains("texture blur/streaks"));
		}
	}

	/**
	 * From a picture that must not be drawn into (the temporal upscaler's history) into another: the tiles and the gather,
	 * which writes every pixel, and no copy first; and nothing in a still frame.
	 */
	@Test
	void fromAPictureIntoAnotherIsFourPassesAndNoCopy() {
		try (Rig rig = new Rig()) {
			// (the fake device's framebuffers are 320 by 240: the window's size here)
			Matrix4f view = new Matrix4f().perspective(1.2f, 4f / 3f, 0.05f, 1000);
			GpuTexture picture = rig.fake.createTexture(TextureDesc.of("history", 320, 240, TextureFormat.RGBA16F, MemoryCategory.FRAME));
			GpuTexture finished = rig.fake.createTexture(TextureDesc.of("finished", 320, 240, TextureFormat.RGBA16F, MemoryCategory.FRAME));
			GpuFramebuffer into = rig.fake.createFramebuffer(new FramebufferDesc("finished", List.of(finished), null));
			rig.blur.velocity(new MotionBlur.Frame(7, 160, 120, 320, 240, view, 0, 0, new Matrix4f(view).rotateY(0.01f), 0, 0, 0, 0.25f, 10));
			assertTrue(rig.blur.willGather(320, 240, 10));
			assertFalse(rig.blur.willGather(640, 480, 10), "another size");
			int drawn = rig.fake.fullscreenDraws;
			assertTrue(rig.blur.gather(picture, into, 10));
			assertEquals(drawn + 4, rig.fake.fullscreenDraws);
			assertTrue(rig.blur.gathered());
			assertFalse(rig.fake.leaked().stream().anyMatch(label -> label.contains("copied")), "no copy: " + rig.fake.leaked());
			rig.blur.velocity(new MotionBlur.Frame(7, 160, 120, 320, 240, view, 0, 0, null, 0, 0, 0, 0.25f, 11));
			assertFalse(rig.blur.willGather(320, 240, 11), "a still frame");
			assertFalse(rig.blur.gather(picture, into, 11));
			assertEquals(drawn + 4, rig.fake.fullscreenDraws);
			into.close();
			finished.close();
			picture.close();
		}
	}

	/** The later passes run only in the frame the streaks were made in, for the size they were made for. */
	@Test
	void theLaterPassesNeedThisFramesStreaks() {
		try (Rig rig = new Rig()) {
			rig.blur.velocity(rig.frame(10, true, 0.25f));
			int drawn = rig.fake.fullscreenDraws;
			assertFalse(rig.blur.hand(rig.fake.importTexture("hand depth", 9), 11), "another frame");
			assertFalse(rig.blur.gather(6, 640, 480, 11), "another frame");
			assertFalse(rig.blur.gather(6, 800, 600, 10), "the window changed size since the streaks were made");
			assertFalse(rig.blur.gathered());
			GpuTexture small = rig.fake.createTexture(TextureDesc.of("a depth of another size", 160, 120, TextureFormat.DEPTH32F, MemoryCategory.FRAME));
			assertFalse(rig.blur.hand(small, 10), "a depth not at the render size cannot be the hand's");
			small.close();
			assertEquals(drawn, rig.fake.fullscreenDraws, "nothing drawn");
		}
	}

	/** Let go of, everything goes, the programs too; asked for again, it is all made again. */
	@Test
	void releasingLetsGoOfEverything() {
		try (Rig rig = new Rig()) {
			rig.blur.velocity(rig.frame(10, true, 0.25f));
			rig.blur.gather(6, 640, 480, 10);
			assertTrue(rig.blurObjects() > 0);
			rig.blur.release();
			assertFalse(rig.blur.made());
			assertEquals(0, rig.blurObjects(), "left behind: " + rig.fake.leaked());
			assertTrue(rig.fake.leaked().isEmpty(), "left behind: " + rig.fake.leaked());
			rig.blur.velocity(rig.frame(20, true, 0.25f));
			assertTrue(rig.blur.gather(6, 640, 480, 20));
		}
	}

	/** The streaks are at the render size; the tiles are counted on the window's size; and both follow a change of size. */
	@Test
	void picturesFollowTheSizes() {
		try (Rig rig = new Rig()) {
			rig.blur.velocity(rig.frame(10, true, 0.25f));
			assertEquals(MotionBlur.tileSide(480), rig.blur.tileSide());
			assertEquals(MotionBlur.tiles(640, rig.blur.tileSide()), rig.blur.tilesAcross());
			assertEquals(MotionBlur.tiles(480, rig.blur.tileSide()), rig.blur.tilesUp());
			long before = rig.blurObjects();
			rig.blur.velocity(new MotionBlur.Frame(7, 400, 300, 800, 600, new Matrix4f(), 0, 0, new Matrix4f().rotateY(0.1f), 0.5f, 0, 0, 0.25f, 11));
			assertEquals(MotionBlur.tileSide(600), rig.blur.tileSide());
			assertEquals(before, rig.blurObjects(), "made again at the new size, the old ones let go of");
		}
	}

	/** What the shaders are told: the inverted view, the reference, how far the camera moved, the sizes, the shutter, the tiles. */
	@Test
	void theShadersAreToldTheFrame() {
		try (Rig rig = new Rig()) {
			MotionBlur.Frame frame = rig.frame(10, true, 0.125f);
			rig.blur.velocity(frame);
			Matrix4f inverse = new Matrix4f().set(0, rig.uniforms);
			assertTrue(inverse.equals(new Matrix4f(frame.drawn()).invert(), 1e-4f), "this frame's view as drawn, inverted");
			assertTrue(new Matrix4f().set(64, rig.uniforms).equals(new Matrix4f(frame.reference()), 1e-6f), "the reference without its jitter");
			assertEquals(0.25f, rig.uniforms.getFloat(128));
			assertEquals(-0.5f, rig.uniforms.getFloat(136));
			assertEquals(1, rig.uniforms.getFloat(140), "there is a reference");
			assertEquals(320, rig.uniforms.getFloat(144));
			assertEquals(240, rig.uniforms.getFloat(148));
			assertEquals(640, rig.uniforms.getFloat(152));
			assertEquals(480, rig.uniforms.getFloat(156));
			assertEquals(0.125f, rig.uniforms.getFloat(160), "half the shutter");
			assertEquals(rig.blur.tileSide(), rig.uniforms.getFloat(164), "the longest half-streak is a tile");
			assertEquals(rig.blur.tileSide(), rig.uniforms.getFloat(168));
			assertEquals(0.001f, rig.uniforms.getFloat(176));
			assertEquals(-0.002f, rig.uniforms.getFloat(180));
			assertEquals(rig.blur.tilesAcross(), rig.uniforms.getFloat(184));
			assertEquals(rig.blur.tilesUp(), rig.uniforms.getFloat(188));
		}
	}

	/** With no reference every streak is nought: no pass runs, the hand is not marked and nothing is gathered. */
	@Test
	void aFrameWithNoReferenceRunsNoPass() {
		try (Rig rig = new Rig()) {
			rig.blur.velocity(rig.frame(10, true, 0.25f));
			rig.blur.gather(6, 640, 480, 10);
			int drawn = rig.fake.fullscreenDraws;
			rig.blur.velocity(rig.frame(11, false, 0.25f));
			assertTrue(rig.blur.wasStill());
			assertFalse(rig.blur.hand(rig.fake.importTexture("hand depth", 9), 11));
			assertFalse(rig.blur.gather(6, 640, 480, 11));
			assertFalse(rig.blur.handMarked());
			assertFalse(rig.blur.gathered());
			assertEquals(drawn, rig.fake.fullscreenDraws, "nothing drawn");
			rig.blur.velocity(rig.frame(12, true, 0.25f));
			assertFalse(rig.blur.wasStill());
			assertTrue(rig.blur.gather(6, 640, 480, 12), "the next frame with a reference is blurred again");
		}
	}

	/**
	 * A frame measured against this same view is still, across two jitters; a reference that looked another way, or a
	 * camera in another place, is not, however little.
	 */
	@Test
	void aFrameMeasuredAgainstItsOwnViewIsStill() {
		Matrix4f base = new Matrix4f().perspective(1.2f, 16f / 9f, 0.05f, 4000).rotateX(-0.3f).rotateY(2.1f);
		float lastX = 0.37f / 3840, lastY = -0.21f / 2160, jitterX = -0.44f / 3840, jitterY = 0.12f / 2160;
		// (the reference as integration.MotionBlurring keeps it: last frame's view as drawn, its jitter taken out)
		Matrix4f reference = new Matrix4f(base).translateLocal(lastX, lastY, 0).translateLocal(-lastX, -lastY, 0);
		Matrix4f drawn = new Matrix4f(base).translateLocal(jitterX, jitterY, 0);
		assertTrue(MotionBlur.still(new MotionBlur.Frame(7, 3840, 2160, 3840, 2160, drawn, jitterX, jitterY, reference, 0, 0, 0, 0.5f, 1)));
		assertTrue(MotionBlur.still(new MotionBlur.Frame(7, 1920, 1080, 3840, 2160, base, 0, 0, new Matrix4f(base), 0, 0, 0, 0.25f, 1)));
		Matrix4f turned = new Matrix4f(base).rotateY(1.0e-3f);
		assertFalse(MotionBlur.still(new MotionBlur.Frame(7, 3840, 2160, 3840, 2160, drawn, jitterX, jitterY, turned, 0, 0, 0, 0.5f, 1)), "a held reference, turned");
		assertFalse(MotionBlur.still(new MotionBlur.Frame(7, 3840, 2160, 3840, 2160, drawn, jitterX, jitterY, reference, 0, 1.0e-4f, 0, 0.5f, 1)), "moved");
		assertTrue(MotionBlur.still(new MotionBlur.Frame(7, 3840, 2160, 3840, 2160, drawn, jitterX, jitterY, turned, 0, 0, 0, 0, 1)), "a shutter of nought");
	}

	/** A tile is the window's height over forty, held between 8 and 64 pixels; the tiles cover the window. */
	@Test
	void tilesAreSizedFromTheWindow() {
		assertEquals(54, MotionBlur.tileSide(2160));
		assertEquals(36, MotionBlur.tileSide(1440));
		assertEquals(27, MotionBlur.tileSide(1080));
		assertEquals(8, MotionBlur.tileSide(200));
		assertEquals(64, MotionBlur.tileSide(4320));
		assertEquals(72, MotionBlur.tiles(3840, 54));
		assertEquals(40, MotionBlur.tiles(2160, 54));
		assertEquals(1, MotionBlur.tiles(5, 8));
		assertEquals(2, MotionBlur.tiles(9, 8));
	}

	/** Half the shutter (the streak is centred), and half again while frame generation shows each frame for half a step. */
	@Test
	void theShutterIsHalvedAndHalvedAgainForFrameGeneration() {
		assertEquals(0.25f, MotionBlur.halfShutter(50, false));
		assertEquals(0.125f, MotionBlur.halfShutter(50, true));
		assertEquals(0.5f, MotionBlur.halfShutter(100, false));
		assertEquals(0f, MotionBlur.halfShutter(0, false));
		assertEquals(0.5f, MotionBlur.halfShutter(250, false), "held to the whole step");
		assertEquals(0f, MotionBlur.halfShutter(-10, false));
	}

	/** shaders/lib/motion_blur.glsl's block, as std140 lays it out, is the size this writes. */
	@Test
	void theUniformBlockIsTheSizeWritten() throws IOException {
		Path file = Path.of(System.getProperty("aetheris.mainSources")).resolveSibling("resources").resolve("assets/aetheris/shaders/lib/motion_blur.glsl");
		String source = Files.readString(file);
		int start = source.indexOf("uniform MotionBlur {"), end = source.indexOf("};", start);
		assertTrue(start >= 0 && end > start, "the block was not found");
		Matcher member = Pattern.compile("^[ \t]*(mat4|vec4)[ \t]+[A-Za-z0-9_]+;", Pattern.MULTILINE).matcher(source.substring(start, end));
		int bytes = 0, members = 0;
		while (member.find()) {
			bytes += member.group(1).equals("mat4") ? 64 : 16;
			members++;
		}
		long declared = source.substring(start, end).lines().filter(line -> line.strip().endsWith(";") && !line.strip().startsWith("//")).count();
		assertEquals(declared, members, "a member that is not a mat4 or a vec4; this test must learn its size");
		assertEquals(MotionBlur.UNIFORM_BYTES, bytes);
	}
}
