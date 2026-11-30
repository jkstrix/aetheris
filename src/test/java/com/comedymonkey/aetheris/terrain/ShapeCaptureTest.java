package com.comedymonkey.aetheris.terrain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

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
