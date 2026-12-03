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
import com.comedymonkey.aetheris.gfx.buffers.GeometryArena;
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

	// ---- parts spinning fast (LMP20, SpinningParts)

	/** A box from (x0, y0, z0) to (x1, y1, z1), as six quads of four vertices in order, turned by {@code angle} about z through (cx, cy). */
	private static float[] turnedBox(double x0, double y0, double z0, double x1, double y1, double z1, double cx, double cy, double angle) {
		double[][] c = new double[8][];
		for (int i = 0; i < 8; i++)
			c[i] = new double[] {(i & 1) == 0 ? x0 : x1, (i & 2) == 0 ? y0 : y1, (i & 4) == 0 ? z0 : z1};
		int[][] faces = {{0, 2, 3, 1}, {4, 5, 7, 6}, {0, 1, 5, 4}, {2, 6, 7, 3}, {0, 4, 6, 2}, {1, 3, 7, 5}};
		float[] out = new float[24 * 3];
		double cos = Math.cos(angle), sin = Math.sin(angle);
		for (int f = 0; f < 6; f++)
			for (int k = 0; k < 4; k++) {
				double[] one = c[faces[f][k]];
				double x = one[0] - cx, y = one[1] - cy;
				out[(f * 4 + k) * 3] = (float) (cx + x * cos - y * sin);
				out[(f * 4 + k) * 3 + 1] = (float) (cy + x * sin + y * cos);
				out[(f * 4 + k) * 3 + 2] = (float) one[2];
			}
		return out;
	}

	/** What the vertex shaders would write: these places, from {@code base}. */
	private void writtenAt(ShapeCapture into, int base, float[] places) {
		int count = places.length / 3;
		ByteBuffer vertices = ByteBuffer.allocateDirect(count * CapturedShapes.VERTEX_BYTES).order(ByteOrder.nativeOrder());
		for (int i = 0; i < count; i++)
			vertices.putFloat(i * 16, places[i * 3]).putFloat(i * 16 + 4, places[i * 3 + 1]).putFloat(i * 16 + 8, places[i * 3 + 2]).putInt(i * 16 + 12, 0xF0808080);
		device.writeBuffer(into.buffer().get(0).buffer(), (long) base * CapturedShapes.VERTEX_BYTES, vertices);
	}

	/** One frame of a draw of two instances, a blade turning about z through (8, 8) by {@code angle} and a still box. */
	private void fanFrame(ShapeCapture into, PartsTracer to, double angle) {
		assertTrue(into.beginFrame(0, 64, 0));
		int base = into.reserve("fan", 24, 2, null);
		writtenAt(into, base, turnedBox(8.2, 7.9, 0.4, 9.0, 8.1, 0.6, 8, 8, angle));
		writtenAt(into, base + 24, turnedBox(20, 0, 0, 21, 1, 1, 0, 0, 0));
		into.endFrame();
		assertTrue(into.poll(to));
	}

	/**
	 * With fast parts told apart (LMP20), a part turning more than about 10 degrees a frame since what came back of it
	 * last time is given to a tracer that takes them apart, with its cylinder, and left out of the parts; the still part
	 * of the same draw, a part turning slowly, and a part that has stopped are given as parts.
	 */
	@Test
	void aPartTurningFastIsGivenApartWithItsCylinder() {
		try (ShapeCapture spinning = new ShapeCapture(device, 7, true)) {
			PartsTracer taking = new PartsTracer();
			taking.spinnersTaken = true;
			fanFrame(spinning, taking, 0);
			assertEquals(12, taking.quads, "the first time, nothing to set it against: all are parts");
			assertEquals(0, taking.fastQuads);
			fanFrame(spinning, taking, Math.toRadians(20));
			assertEquals(6, taking.quads, "the still box");
			assertEquals(6, taking.fastQuads, "the blade, apart");
			assertEquals(1, taking.proxyCount);
			// its cylinder: about z (either way), through (8, 8), as wide as its farthest corner from there, from 0.4 to 0.6 high
			ByteBuffer proxy = taking.proxies;
			assertEquals(1, Math.abs(proxy.getFloat(8)), 1.0e-4);
			assertEquals(Math.hypot(1.0, 0.1), proxy.getFloat(12), 1.0e-3);
			assertEquals(8, proxy.getFloat(16), 1.0e-3);
			assertEquals(8, proxy.getFloat(20), 1.0e-3);
			assertEquals(0.2, proxy.getFloat(36) - proxy.getFloat(32), 1.0e-4);
			assertEquals(Math.toRadians(20), proxy.getFloat(40), 1.0e-4);
			// its coverage: a blade 0.8 by 0.2 seen along z, in a disc of that radius
			assertEquals(0.8 * 0.2 / (Math.PI * (1.0 + 0.01)), proxy.getFloat(28), 1.0e-4);
			// and its quads are the blade's as it came back
			assertEquals(8 + 0.2 * Math.cos(Math.toRadians(20)) - (-0.1) * Math.sin(Math.toRadians(20)), taking.fastCorners.getFloat(0), 1.0e-4);
			// slowly (5 degrees a frame): a part
			fanFrame(spinning, taking, Math.toRadians(25));
			assertEquals(12, taking.quads);
			assertEquals(0, taking.fastQuads);
			assertEquals(0, taking.proxyCount);
			// fast again, then stopped (what came back the same as last time): a part again
			fanFrame(spinning, taking, Math.toRadians(45));
			assertEquals(6, taking.fastQuads);
			fanFrame(spinning, taking, Math.toRadians(45));
			assertEquals(12, taking.quads, "stopped");
			assertEquals(0, taking.fastQuads);
			assertTrue(spinning.describe().contains("parts spinning fast"));
		}
	}

	/** A tracer that does not take fast parts apart is given every part as a part, fast or not; and with it off nothing is told apart. */
	@Test
	void aTracerThatDoesNotTakeThemApartIsGivenEveryPart() {
		try (ShapeCapture spinning = new ShapeCapture(device, 7, true)) {
			PartsTracer plain = new PartsTracer();
			fanFrame(spinning, plain, 0);
			fanFrame(spinning, plain, Math.toRadians(20));
			assertEquals(12, plain.quads);
			assertEquals(0, plain.spinnersGiven, "never asked");
		}
		PartsTracer taking = new PartsTracer();
		taking.spinnersTaken = true;
		try (ShapeCapture off = new ShapeCapture(device, 7, false)) {
			fanFrame(off, taking, 0);
			fanFrame(off, taking, Math.toRadians(20));
			assertEquals(12, taking.quads);
			assertEquals(0, taking.spinnersGiven, "nothing told apart with it off");
			assertFalse(off.describe().contains("spinning"));
		}
		assertFalse(SpinningParts.ON, "off unless -Daetheris.blurredSpinners=true");
	}

	/** A tracer that keeps only what it is told of parts (and of parts spinning fast, where it is made to take them). */
	private static final class PartsTracer implements SunTracer {
		ByteBuffer corners;
		int quads, given;
		double anchorX, anchorZ;
		boolean spinnersTaken;
		ByteBuffer fastCorners, proxies;
		int fastQuads, proxyCount, spinnersGiven;

		@Override
		public boolean takesSpinners() {
			return spinnersTaken;
		}

		@Override
		public void setSpinners(ByteBuffer corners, ByteBuffer looks, int quadCount, ByteBuffer proxies, int proxyCount, double anchorX, double anchorY,
			double anchorZ) {
			this.fastCorners = corners;
			this.fastQuads = quadCount;
			this.proxies = proxies;
			this.proxyCount = proxyCount;
			spinnersGiven++;
		}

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
