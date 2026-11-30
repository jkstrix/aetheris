package com.comedymonkey.aetheris.terrain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.gfx.api.GfxDevice;
import com.comedymonkey.aetheris.gfx.api.GpuBuffer;
import com.comedymonkey.aetheris.gfx.api.GpuTexture;
import com.comedymonkey.aetheris.memory.MemoryBudget;
import com.comedymonkey.aetheris.testing.FakeDevice;

/**
 * Bringing back from the GPU where Flywheel's vertices ended up, and giving the tracer the quads they make. The fake
 * device's fences have always signalled, so what is sent back is there by the next poll; the vertex shaders' writing is
 * stood in for by writing into the buffer the draws are given.
 */
class ShapeCaptureTest {
	private final FakeDevice device = new FakeDevice(new MemoryBudget(1L << 30));
	private final ShapeCapture capture = new ShapeCapture(device, 7);
	private final PartsTracer tracer = new PartsTracer();

	@AfterEach
	void close() {
		capture.close();
		assertTrue(device.leaked().isEmpty(), "nothing left behind: " + device.leaked());
	}

	/** What the vertex shaders would write: {@code count} vertices from {@code base}, each at (n, n, n). */
	private void written(int base, int count) {
		GpuBuffer buffer = capture.buffer().get(0).buffer();
		ByteBuffer vertices = ByteBuffer.allocateDirect(count * CapturedShapes.VERTEX_BYTES).order(ByteOrder.nativeOrder());
		for (int i = 0; i < count; i++)
			vertices.putFloat(i * 16, base + i).putFloat(i * 16 + 4, base + i).putFloat(i * 16 + 8, base + i).putFloat(i * 16 + 12, 1);
		device.writeBuffer(buffer, (long) base * CapturedShapes.VERTEX_BYTES, vertices);
	}

	@Test
	void whatTheDrawsWroteComesBackAsQuadsRelativeToTheirOrigin() {
		assertEquals(7, capture.buffer().get(0).index(), "bound where the shaders write");
		assertTrue(capture.beginFrame(256, 64, -512));
		int first = capture.reserve(4, 3, null), second = capture.reserve(8, 1, null);
		assertEquals(0, first);
		assertEquals(12, second);
		written(0, 20);
		capture.endFrame();
		assertTrue(capture.poll(tracer));
		assertEquals(5, tracer.quads, "three quads, then two");
		assertEquals(256, tracer.anchorX);
		assertEquals(-512, tracer.anchorZ);
		assertEquals(13, tracer.corners.getFloat(13 * CapturedShapes.CORNER_BYTES), 0, "the second draw's second corner");
		assertFalse(capture.poll(tracer), "nothing more has come");
	}

	@Test
	void aDrawThereIsNoRoomForIsNotWrittenDown() {
		capture.beginFrame(0, 0, 0);
		assertEquals(-1, capture.reserve(4, ShapeCapture.MOST_VERTICES, null));
		assertEquals(0, capture.reserve(4, 1, null), "a smaller one still is");
		assertEquals(-1, capture.reserve(0, 5, null), "nor is an empty one");
	}

	@Test
	void nothingIsWrittenDownOutsideAFrameAndWhenTheShapesGoTheTracerIsToldOnce() {
		assertEquals(-1, capture.reserve(4, 1, null), "no frame begun");
		capture.beginFrame(0, 0, 0);
		capture.reserve(4, 1, null);
		written(0, 4);
		capture.endFrame();
		capture.poll(tracer);
		assertEquals(1, tracer.quads);
		int given = tracer.given;
		capture.beginFrame(0, 0, 0);
		capture.endFrame();
		capture.poll(tracer);
		assertEquals(0, tracer.quads, "none drawn: the tracer is told there are none");
		assertEquals(given + 1, tracer.given);
		capture.beginFrame(0, 0, 0);
		capture.endFrame();
		capture.poll(tracer);
		assertEquals(given + 1, tracer.given, "and not told again");
	}

	/** A frame with a draw of {@code count} vertices at (n, n, n) from {@code first}, written down from (0, 0, 0). */
	private void frameOf(int first, int count) {
		capture.beginFrame(0, 0, 0);
		capture.reserve(count, 1, null);
		GpuBuffer buffer = capture.buffer().get(0).buffer();
		ByteBuffer vertices = ByteBuffer.allocateDirect(count * CapturedShapes.VERTEX_BYTES).order(ByteOrder.nativeOrder());
		for (int i = 0; i < count; i++)
			vertices.putFloat(i * 16, first + i).putFloat(i * 16 + 4, first + i).putFloat(i * 16 + 8, first + i).putFloat(i * 16 + 12, 1);
		device.writeBuffer(buffer, 0, vertices);
		capture.endFrame();
	}

	/**
	 * What does not move comes back the same each time: it is not given to the tracer again (which would build its
	 * structure of it again), until it changes, or another tracer is to have it.
	 */
	@Test
	void whatComesBackUnchangedIsNotGivenAgainButANewTracerIsGivenIt() {
		frameOf(0, 8);
		assertTrue(capture.poll(tracer));
		assertEquals(1, tracer.given);
		assertEquals(2, tracer.quads);
		for (int frame = 0; frame < 3; frame++) {
			frameOf(0, 8);
			assertTrue(capture.poll(tracer), "it came back");
			assertEquals(1, tracer.given, "and was the same: not given again");
		}
		assertEquals(2, capture.quadsGiven());
		PartsTracer another = new PartsTracer();
		frameOf(0, 8);
		capture.poll(another);
		assertEquals(1, another.given, "a tracer that has not had them is given them, unchanged as they are");
		assertEquals(2, another.quads);
		assertEquals(5, another.corners.getFloat(5 * CapturedShapes.CORNER_BYTES), 0, "the quads made the first time, still there");
		frameOf(0, 8);
		capture.poll(another);
		assertEquals(1, another.given);

		// one vertex moved (a cog turning), and the tracer has the new quads
		frameOf(1, 8);
		capture.poll(another);
		assertEquals(2, another.given);
		assertEquals(6, another.corners.getFloat(5 * CapturedShapes.CORNER_BYTES), 0);
		// the same vertices from another place are other quads in the world
		capture.beginFrame(16, 0, 0);
		capture.reserve(8, 1, null);
		capture.endFrame();
		capture.poll(another);
		assertEquals(3, another.given);
		assertEquals(16, another.anchorX);
		// and the same bytes drawn as other draws are other quads too
		capture.beginFrame(16, 0, 0);
		capture.reserve(4, 2, null);
		capture.endFrame();
		capture.poll(another);
		assertEquals(4, another.given);
	}

	/**
	 * A frame with nothing written down asks nothing of the GPU, neither a copy nor a fence, and its empty result is there
	 * at the next poll: the tracer loses the parts it had, once; after that, the same empty plan does nothing at all.
	 */
	@Test
	void aFrameWithNothingWrittenDownAsksNothingOfTheGpu() {
		int[] fences = new int[1], copies = new int[1];
		GfxDevice counting = (GfxDevice) Proxy.newProxyInstance(GfxDevice.class.getClassLoader(), new Class<?>[] {GfxDevice.class}, (proxy, method, arguments) -> {
			if (method.getName().equals("createFence"))
				fences[0]++;
			if (method.getName().equals("copyBuffer"))
				copies[0]++;
			try {
				return method.invoke(device, arguments);
			} catch (InvocationTargetException e) {
				throw e.getCause();
			}
		});
		try (ShapeCapture counted = new ShapeCapture(counting, 7)) {
			counted.beginFrame(0, 0, 0);
			counted.reserve(4, 1, null);
			counted.endFrame();
			assertEquals(1, fences[0]);
			assertEquals(1, copies[0]);
			counted.poll(tracer);
			assertEquals(1, tracer.quads);
			assertTrue(counted.beginFrame(0, 0, 0));
			counted.endFrame();
			assertTrue(counted.poll(tracer), "the empty result is there at once");
			for (int frame = 0; frame < 3; frame++) {
				assertTrue(counted.beginFrame(0, 0, 0));
				counted.endFrame();
				assertFalse(counted.poll(tracer), "and an empty plan again is nothing at all: no result");
			}
			assertEquals(1, fences[0], "no fence for a frame with nothing written down");
			assertEquals(1, copies[0], "nor a copy");
			assertEquals(0, tracer.quads);
			assertEquals(2, tracer.given, "told once that there are none");
		}
	}

	/**
	 * With nothing of Flywheel's that can be drawn (E14), a frame does nothing at all: no frame begun, no result, no copy,
	 * no fence; only when the tracer still has parts is one empty frame written down, to take them away.
	 */
	@Test
	void anIdleFrameDoesNothingUnlessTheTracerHasPartsToLose() {
		int[] fences = new int[1], copies = new int[1];
		GfxDevice counting = (GfxDevice) Proxy.newProxyInstance(GfxDevice.class.getClassLoader(), new Class<?>[] {GfxDevice.class}, (proxy, method, arguments) -> {
			if (method.getName().equals("createFence"))
				fences[0]++;
			if (method.getName().equals("copyBuffer"))
				copies[0]++;
			try {
				return method.invoke(device, arguments);
			} catch (InvocationTargetException e) {
				throw e.getCause();
			}
		});
		try (ShapeCapture counted = new ShapeCapture(counting, 7)) {
			for (int frame = 0; frame < 3; frame++) {
				counted.idle(0, 0, 0);
				assertFalse(counted.poll(tracer), "no result");
			}
			assertTrue(counted.describe().contains("0 of 0 results"), counted.describe());
			assertEquals(0, tracer.given, "the tracer is told nothing");
			// parts given, then nothing to draw: told once, and nothing after
			counted.beginFrame(0, 0, 0);
			counted.reserve(4, 1, null);
			counted.endFrame();
			// (on its way back: the idle frame waits for it)
			counted.idle(0, 0, 0);
			assertTrue(counted.poll(tracer));
			assertEquals(1, tracer.quads);
			counted.idle(0, 0, 0);
			assertTrue(counted.poll(tracer), "the empty result");
			assertEquals(0, tracer.quads);
			assertEquals(2, tracer.given, "told once that there are none");
			for (int frame = 0; frame < 3; frame++) {
				counted.idle(0, 0, 0);
				assertFalse(counted.poll(tracer), "and then nothing at all");
			}
			assertEquals(1, fences[0], "the one frame with something written down had a fence; no other");
			assertEquals(1, copies[0]);
			assertEquals(2, tracer.given);
		}
	}

	/** A frame with a draw written down under a key: {@code count} vertices at (n, n, n) from {@code first}, from (0, 0, 0). */
	private void written(Object key, int at, int first, int count) {
		int base = capture.reserve(key, count, 1, null);
		assertEquals(at, base);
		GpuBuffer buffer = capture.buffer().get(0).buffer();
		ByteBuffer vertices = ByteBuffer.allocateDirect(count * CapturedShapes.VERTEX_BYTES).order(ByteOrder.nativeOrder());
		for (int i = 0; i < count; i++)
			vertices.putFloat(i * 16, first + i).putFloat(i * 16 + 4, first + i).putFloat(i * 16 + 8, first + i).putFloat(i * 16 + 12, 1);
		device.writeBuffer(buffer, (long) base * CapturedShapes.VERTEX_BYTES, vertices);
	}

	/**
	 * Only what changed is written down: a draw kept from before is given to the tracer as it was last written down, beside
	 * one written down again; a frame that only keeps what it kept before asks nothing of the GPU and gives no result; a
	 * draw let go of is taken out without anything written down; and what is held is held only for the place it was drawn
	 * from.
	 */
	@Test
	void whatIsKeptIsGivenAsItWasAndAFrameThatOnlyKeepsWhatItKeptDoesNothing() {
		int[] fences = new int[1], copies = new int[1];
		GfxDevice counting = (GfxDevice) Proxy.newProxyInstance(GfxDevice.class.getClassLoader(), new Class<?>[] {GfxDevice.class}, (proxy, method, arguments) -> {
			if (method.getName().equals("createFence"))
				fences[0]++;
			if (method.getName().equals("copyBuffer"))
				copies[0]++;
			try {
				return method.invoke(device, arguments);
			} catch (InvocationTargetException e) {
				throw e.getCause();
			}
		});
		Object lamp = new Object(), cog = new Object();
		try (ShapeCapture counted = new ShapeCapture(counting, 7)) {
			counted.beginFrame(0, 0, 0);
			int lampAt = counted.reserve(lamp, 4, 1, null), cogAt = counted.reserve(cog, 4, 1, null);
			writeInto(counted, lampAt, 100, 4);
			writeInto(counted, cogAt, 200, 4);
			counted.endFrame();
			assertTrue(counted.poll(tracer));
			assertEquals(2, tracer.quads);
			assertTrue(counted.holds(lamp, 0, 0, 0) && counted.holds(cog, 0, 0, 0));
			assertFalse(counted.holds(lamp, 64, 0, 0), "held only for where it was drawn from");
			// the cog turns: written down again; the lamp kept
			assertTrue(counted.beginFrame(0, 0, 0));
			assertTrue(counted.keep(lamp));
			cogAt = counted.reserve(cog, 4, 1, null);
			assertEquals(0, cogAt, "only the cog takes room");
			writeInto(counted, cogAt, 300, 4);
			counted.endFrame();
			assertTrue(counted.poll(tracer));
			assertEquals(2, tracer.quads);
			assertEquals(100, tracer.corners.getFloat(0), 0, "the lamp as it was first written down");
			assertEquals(300, tracer.corners.getFloat(4 * CapturedShapes.CORNER_BYTES), 0, "the cog as it is now");
			assertEquals(2, tracer.given);
			assertEquals(2, fences[0]);
			// both still: kept, kept; nothing at all happens, frame after frame
			for (int frame = 0; frame < 3; frame++) {
				assertTrue(counted.beginFrame(0, 0, 0));
				counted.keep(lamp);
				counted.keep(cog);
				counted.endFrame();
				assertFalse(counted.poll(tracer), "no result");
			}
			assertEquals(2, fences[0], "no fence");
			assertEquals(2, copies[0], "no copy");
			assertEquals(2, tracer.given, "the tracer is told nothing");
			// a tracer made since is given what is held, with no result to give it
			PartsTracer another = new PartsTracer();
			counted.offer(another);
			assertEquals(2, another.quads);
			assertEquals(1, another.given);
			counted.offer(another);
			assertEquals(1, another.given, "once");
			// the cog goes out of reach: let go of, with nothing written down
			assertTrue(counted.beginFrame(0, 0, 0));
			counted.keep(lamp);
			counted.endFrame();
			assertTrue(counted.poll(another));
			assertEquals(1, another.quads);
			assertEquals(100, another.corners.getFloat(0), 0);
			assertEquals(2, fences[0], "still no fence");
			assertFalse(counted.holds(cog, 0, 0, 0), "what is let go of is no longer held");
			// written down again from the same bytes: not made into quads again, the plan is the same as before
			assertTrue(counted.beginFrame(0, 0, 0));
			lampAt = counted.reserve(lamp, 4, 1, null);
			writeInto(counted, lampAt, 100, 4);
			counted.endFrame();
			assertTrue(counted.poll(another));
			assertEquals(2, another.given, "the same as the tracer has: not given again");
			assertTrue(counted.describe().contains("written down in 3 frames"), counted.describe());
		}
	}

	private void writeInto(ShapeCapture into, int base, int first, int count) {
		GpuBuffer buffer = into.buffer().get(0).buffer();
		ByteBuffer vertices = ByteBuffer.allocateDirect(count * CapturedShapes.VERTEX_BYTES).order(ByteOrder.nativeOrder());
		for (int i = 0; i < count; i++)
			vertices.putFloat(i * 16, first + i).putFloat(i * 16 + 4, first + i).putFloat(i * 16 + 8, first + i).putFloat(i * 16 + 12, 1);
		device.writeBuffer(buffer, (long) base * CapturedShapes.VERTEX_BYTES, vertices);
	}

	@Test
	void aFrameCannotWriteDownWhileAResultIsOnItsWayBack() {
		capture.beginFrame(0, 0, 0);
		written("one", 0, 0, 4);
		capture.endFrame();
		assertFalse(capture.canRecord(), "the result is on its way");
		assertFalse(capture.beginFrame(0, 0, 0));
		assertEquals(-1, capture.reserve("one", 4, 1, null));
		assertFalse(capture.keep("one"));
		capture.endFrame();
		assertTrue(capture.poll(tracer));
		assertTrue(capture.canRecord());
	}

	/** A tracer that keeps only what it is told of parts. */
	private static final class PartsTracer implements SunTracer {
		ByteBuffer corners;
		int quads, given;
		double anchorX, anchorZ;

		@Override
		public void setParts(ByteBuffer corners, int quadCount, double anchorX, double anchorY, double anchorZ) {
			this.corners = corners;
			this.quads = quadCount;
			this.anchorX = anchorX;
			this.anchorZ = anchorZ;
			given++;
		}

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
		public GpuTexture depthImage(int width, int height) {
			return null;
		}

		@Override
		public GpuTexture mirrorImage() {
			return null;
		}

		@Override
		public void setEntities(ByteBuffer corners, int quadCount, double anchorX, double anchorY, double anchorZ) {}

		@Override
		public void setAtlas(ByteBuffer pixels, int width, int height) {}

		@Override
		public GpuTexture trace(double cameraX, double cameraY, double cameraZ, int cameraBlockX, int cameraBlockY, int cameraBlockZ, float cameraFractionX,
			float cameraFractionY, float cameraFractionZ, float towardsLightX, float towardsLightY, float towardsLightZ, float[] lightPlaces, int lightCount,
			float[] mirrorLight) {
			return null;
		}

		@Override
		public String stats() {
			return "";
		}

		@Override
		public void close() {}
	}
}
