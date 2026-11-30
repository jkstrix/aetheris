package com.comedymonkey.aetheris.terrain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.joml.Matrix4f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.gfx.api.BufferBinding;
import com.comedymonkey.aetheris.gfx.api.GfxDevice;
import com.comedymonkey.aetheris.gfx.api.GpuBuffer;
import com.comedymonkey.aetheris.gfx.api.GpuSampler;
import com.comedymonkey.aetheris.gfx.api.GpuTexture;
import com.comedymonkey.aetheris.gfx.api.SamplerDesc;
import com.comedymonkey.aetheris.gfx.api.TextureBinding;
import com.comedymonkey.aetheris.gfx.api.TextureDesc;
import com.comedymonkey.aetheris.gfx.api.TextureFormat;
import com.comedymonkey.aetheris.memory.MemoryBudget;
import com.comedymonkey.aetheris.memory.MemoryCategory;
import com.comedymonkey.aetheris.shader.GlslPreprocessor;
import com.comedymonkey.aetheris.testing.FakeDevice;

/**
 * The GPU's side of choosing which of Flywheel's parts are drawn (PartOcclusion), on the fake device: the entries go to
 * the buffer the vertex shader reads, the test against the pyramid is run only when there is a pyramid and something in
 * view to test, with what cull/parts.comp binds where it binds it, and how many it hid comes back for the report without
 * anything waiting for it. The shader's own writing is stood in for.
 */
class PartOcclusionTest {
	private static final Path ROOT = Path.of(System.getProperty("aetheris.mainSources")).resolveSibling("resources").resolve("assets/aetheris/shaders");
	private static final GlslPreprocessor.SourceLoader FILES = path -> {
		Path file = ROOT.resolve(path);
		try {
			return Files.isRegularFile(file) ? Optional.of(Files.readString(file)) : Optional.empty();
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	};

	private final FakeDevice device = new FakeDevice(new MemoryBudget(1L << 30));
	/** Each test dispatch's storage buffers and textures. */
	private final List<List<BufferBinding>> dispatched = new ArrayList<>();
	private final List<List<TextureBinding>> textures = new ArrayList<>();
	private final List<GpuBuffer> uniforms = new ArrayList<>();
	/** What the stand-in for the shader does: how many it says it hid, and that it clears the first test's entry's bit. */
	private int hides = 2;
	private final GfxDevice recording = (GfxDevice) Proxy.newProxyInstance(GfxDevice.class.getClassLoader(), new Class<?>[] {GfxDevice.class},
		(proxy, method, arguments) -> {
			if (method.getName().equals("dispatchCompute") && arguments.length == 8) {
				@SuppressWarnings("unchecked")
				List<BufferBinding> buffers = (List<BufferBinding>) arguments[1];
				@SuppressWarnings("unchecked")
				List<TextureBinding> bound = (List<TextureBinding>) arguments[2];
				dispatched.add(buffers);
				textures.add(bound);
				uniforms.add((GpuBuffer) arguments[4]);
				ByteBuffer test = ByteBuffer.allocateDirect(PartCulling.TEST_BYTES).order(ByteOrder.nativeOrder());
				device.readBuffer(buffers.get(0).buffer(), 0, test);
				int entry = test.getInt(16);
				ByteBuffer word = ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder());
				device.readBuffer(buffers.get(1).buffer(), entry * 4L, word);
				word.putInt(0, word.getInt(0) & ~PartCulling.IN_VIEW);
				device.writeBuffer(buffers.get(1).buffer(), entry * 4L, word);
				device.writeBuffer(buffers.get(2).buffer(), 0, ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder()).putInt(0, hides));
			}
			try {
				return method.invoke(device, arguments);
			} catch (InvocationTargetException e) {
				throw e.getCause();
			}
		});
	private final PartOcclusion occlusion = new PartOcclusion(recording, FILES);
	private final Matrix4f view = new Matrix4f().perspective((float) Math.toRadians(90), 1, 0.05f, 512);

	@AfterEach
	void close() {
		occlusion.close();
		assertTrue(device.leaked().isEmpty(), "nothing left behind: " + device.leaked());
	}

	private PartCulling.Lists lists() {
		PartCulling.Lists lists = new PartCulling.Lists();
		lists.begin(view, 0, 0, 0, 20);
		// in view and near; behind and near; in view and far
		lists.add(new float[] {0, 0, -5, 1, 0, 0, 5, 1, 0, 0, -100, 1}, 3);
		return lists;
	}

	private int[] entriesSent() {
		GpuBuffer buffer = occlusion.entries(6).get(0).buffer();
		ByteBuffer read = ByteBuffer.allocateDirect(12).order(ByteOrder.nativeOrder());
		device.readBuffer(buffer, 0, read);
		return new int[] {read.getInt(0), read.getInt(4), read.getInt(8)};
	}

	@Test
	void nothingIsMadeBeforeAnythingIsSent() {
		assertTrue(occlusion.entries(6).isEmpty());
		PartCulling.Lists empty = new PartCulling.Lists();
		empty.begin(view, 0, 0, 0, 20);
		occlusion.send(view, empty);
		assertEquals(0, device.computeDispatches);
	}

	@Test
	void withNoPyramidTheEntriesAreSentAndNothingIsTested() {
		occlusion.frame(null, null);
		occlusion.send(view, lists());
		assertEquals(6, occlusion.entries(6).get(0).index(), "bound where the vertex shader reads them");
		assertEquals(List.of(0 | PartCulling.IN_VIEW, 1, 2 | PartCulling.IN_VIEW), List.of(entriesSent()[0], entriesSent()[1], entriesSent()[2]));
		assertEquals(0, device.computeDispatches, "no pyramid: everything in view is drawn");
		assertEquals(-1, occlusion.lastHidden());
	}

	@Test
	void withAPyramidThoseInViewAreTestedAndWhatItHidComesBackLater() {
		GpuTexture pyramid = device.createTexture(new TextureDesc("pyramid", 960, 540, TextureFormat.R32F, 10, MemoryCategory.FRAME));
		GpuSampler sampler = device.createSampler(new SamplerDesc("layer", false, SamplerDesc.Mips.NONE));
		try {
			occlusion.frame(pyramid, sampler);
			occlusion.send(view, lists());
			assertEquals(1, device.computeDispatches);
			List<BufferBinding> buffers = dispatched.get(0);
			assertEquals(List.of(0, 1, 2), buffers.stream().map(BufferBinding::index).toList(), "tests, entries, the count");
			assertEquals(occlusion.entries(6).get(0).buffer(), buffers.get(1).buffer(), "the entries the vertex shader reads are the ones tested");
			assertEquals(pyramid, textures.get(0).get(0).texture());
			assertEquals(0, textures.get(0).get(0).unit());
			// the two in view were sent as tests, the first for entry 0
			ByteBuffer tests = ByteBuffer.allocateDirect(2 * PartCulling.TEST_BYTES).order(ByteOrder.nativeOrder());
			device.readBuffer(buffers.get(0).buffer(), 0, tests);
			assertEquals(-5, tests.getFloat(8));
			assertEquals(0, tests.getInt(16));
			assertEquals(-100, tests.getFloat(PartCulling.TEST_BYTES + 8));
			assertEquals(2, tests.getInt(PartCulling.TEST_BYTES + 16));
			// the numbers: the matrix, the pyramid's size and levels, how many tests
			ByteBuffer numbers = ByteBuffer.allocateDirect(96).order(ByteOrder.nativeOrder());
			device.readBuffer(uniforms.get(0), 0, numbers);
			assertEquals(view.m00(), numbers.getFloat(0));
			assertEquals(view.m23(), numbers.getFloat(4 * (2 * 4 + 3)));
			assertEquals(960, numbers.getFloat(64));
			assertEquals(540, numbers.getFloat(68));
			assertEquals(10, numbers.getFloat(72), "levels down to one texel: 960 halves ten times");
			assertEquals(2, numbers.getInt(80));
			// what the shader hid is what the vertex shader reads
			assertEquals(0, entriesSent()[0] & PartCulling.IN_VIEW, "the first, hidden, is left out of the drawing");
			assertEquals(1, entriesSent()[1], "the one for the tracer alone untouched");
			// the count, a few frames later (its fence is not asked about before: asking can make a threaded driver catch up)
			assertEquals(-1, occlusion.lastHidden(), "not yet back");
			hides = 1;
			occlusion.send(view, lists());
			occlusion.send(view, lists());
			assertEquals(-1, occlusion.lastHidden(), "not asked about yet");
			occlusion.send(view, lists());
			assertEquals(2, occlusion.lastHidden());
			assertEquals(2, occlusion.lastTested());
			// and the next count only once in 32 tests run
			for (int i = 0; i < 31; i++)
				occlusion.send(view, lists());
			assertEquals(2, occlusion.lastHidden(), "not counted again yet");
			for (int i = 0; i < 3; i++)
				occlusion.send(view, lists());
			assertEquals(1, occlusion.lastHidden(), "the next count");
		} finally {
			pyramid.close();
			sampler.close();
		}
	}

	@Test
	void entriesBeyondTheBuffersRoomMakeALargerOne() {
		occlusion.frame(null, null);
		occlusion.send(view, lists());
		GpuBuffer first = occlusion.entries(6).get(0).buffer();
		PartCulling.Lists many = new PartCulling.Lists();
		many.begin(view, 0, 0, 0, 20);
		float[] spheres = new float[4000 * 4];
		for (int i = 0; i < 4000; i++) {
			spheres[i * 4 + 2] = -2 - i;
			spheres[i * 4 + 3] = 0.5f;
		}
		many.add(spheres, 4000);
		occlusion.send(view, many);
		GpuBuffer second = occlusion.entries(6).get(0).buffer();
		assertTrue(second != first && second.sizeBytes() >= 4000 * 4, "a larger buffer");
	}
}
