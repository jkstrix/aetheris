package com.comedymonkey.aetheris.terrain;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.joml.Matrix4f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.gfx.api.FramebufferDesc;
import com.comedymonkey.aetheris.gfx.api.GpuBuffer;
import com.comedymonkey.aetheris.gfx.api.GpuFramebuffer;
import com.comedymonkey.aetheris.gfx.api.GpuTexture;
import com.comedymonkey.aetheris.gfx.api.GpuVertexLayout;
import com.comedymonkey.aetheris.gfx.api.TextureDesc;
import com.comedymonkey.aetheris.gfx.api.TextureFormat;
import com.comedymonkey.aetheris.gfx.api.VertexLayoutDesc;
import com.comedymonkey.aetheris.gfx.buffers.GeometryArena;
import com.comedymonkey.aetheris.memory.MemoryBudget;
import com.comedymonkey.aetheris.memory.MemoryCategory;
import com.comedymonkey.aetheris.mesh.SectionMesh;
import com.comedymonkey.aetheris.mesh.TerrainVertex;
import com.comedymonkey.aetheris.scene.StructurePlacement;
import com.comedymonkey.aetheris.shader.GlslPreprocessor;
import com.comedymonkey.aetheris.testing.FakeDevice;

/**
 * The engine's moving structures (Sable's sub-levels, Create's contraptions): what is drawn, where, into which pass, what
 * the ray tracer is told, and which parts of the world the shadow pictures are told have changed.
 */
class MovingStructuresTest {
	private final MemoryBudget budget = new MemoryBudget(1L << 30);
	private final FakeDevice device = new FakeDevice(budget);
	private final GpuVertexLayout layout = device.createVertexLayout(new VertexLayoutDesc("terrain vertex", TerrainVertex.BYTES, List.of()));
	private final GlslPreprocessor.SourceLoader shaders = path -> Optional.of("#version 460 core\nvoid main() {}\n");
	private final MovingStructures structures = new MovingStructures(device, layout, shaders);
	private final GpuTexture depth = device.createTexture(TextureDesc.of("depth", 16, 16, TextureFormat.DEPTH32F, MemoryCategory.FRAME));
	private final GpuFramebuffer target = device.createFramebuffer(new FramebufferDesc("target", List.of(), depth));
	private final RecordingTracer tracer = new RecordingTracer();
	/** A view straight down the world's -z axis, wide enough to see everything near the camera. */
	private final Matrix4f view = new Matrix4f().perspective((float) Math.toRadians(90), 1, 0.05f, 1000);

	@AfterEach
	void close() {
		structures.close();
		target.close();
		depth.close();
		layout.close();
		assertTrue(device.leaked().isEmpty(), "nothing left behind: " + device.leaked());
	}

	/** A mesh of {@code quads} quads, each a unit square at height {@code y} of the part, with these flags. */
	private static ByteBuffer quads(int quads, float y, int flags) {
		ByteBuffer mesh = ByteBuffer.allocateDirect(quads * TerrainVertex.MESH_QUAD_BYTES).order(ByteOrder.nativeOrder());
		for (int quad = 0; quad < quads; quad++)
			for (int corner = 0; corner < 4; corner++) {
				float x = quad + (corner == 1 || corner == 2 ? 1 : 0), z = corner >= 2 ? 1 : 0;
				TerrainVertex.put(mesh, (quad * 4 + corner) * TerrainVertex.BYTES, x, y, z, 0, 0, 0, 255, 255, 255, 255, 0, 240, 1, flags);
			}
		return mesh;
	}

	private static SectionMesh solid(int quads) {
		return new SectionMesh(quads(quads, 1, 0), null, 0);
	}

	/** Where something stands, turned by nothing, at (x, y, z). */
	private static double[] at(double x, double y, double z) {
		return new double[] {1, 0, 0, x, 0, 1, 0, y, 0, 0, 1, z};
	}

	private void update(Runnable said) {
		structures.beginUpdate();
		said.run();
		structures.endUpdate(0, 0, 0);
	}

	@Test
	void aPartIsGivenToTheTracerAndPlacedWhereItsStructureIs() {
		structures.setTracer(tracer);
		update(() -> {
			structures.structure(7, true);
			structures.setPart(7, 1, 0, -1, solid(3));
			structures.place(7, at(100, 64, -50), 1);
		});
		assertEquals(1, structures.meshedParts());
		assertEquals(1, tracer.stored.size(), "the tracer has the part's mesh");
		assertEquals(12, tracer.stored.get(0)[1], "all twelve of its vertices");
		// the part's corner, sixteen blocks along x and back along z in the structure's own space, in the world
		double[] placed = tracer.placed.get(tracer.placed.size() - 1);
		assertArrayEquals(new double[] {100 + 16, 64, -50 - 16}, new double[] {placed[1], placed[2], placed[3]}, 1e-9);
	}

	@Test
	void aStructureNotToldOfInAnUpdateIsLetGoOf() {
		structures.setTracer(tracer);
		update(() -> {
			structures.structure(7, true);
			structures.setPart(7, 0, 0, 0, solid(1));
			structures.place(7, at(0, 0, -10), 1);
		});
		long key = tracer.stored.get(0)[0];
		update(() -> {});
		assertEquals(0, structures.structureCount());
		assertEquals(List.of(key), tracer.released, "the tracer lets go of its part");
		assertEquals(0, budgetOfArenas(), "its mesh is gone from the GPU");
	}

	@Test
	void theTracerIsToldOfAPlaceOnlyWhenItChanges() {
		structures.setTracer(tracer);
		update(() -> {
			structures.structure(7, true);
			structures.setPart(7, 0, 0, 0, solid(1));
			structures.place(7, at(0, 0, -10), 1);
		});
		int placings = tracer.placed.size();
		update(() -> {
			structures.structure(7, true);
			structures.place(7, at(0, 0, -10), 1);
		});
		assertEquals(placings, tracer.placed.size(), "standing still, it is not placed again");
		update(() -> {
			structures.structure(7, true);
			structures.place(7, at(0, 1, -10), 1);
		});
		assertEquals(placings + 1, tracer.placed.size(), "moved, it is");
	}

	@Test
	void aNewTracerIsGivenEveryPartAlreadyMeshed() {
		update(() -> {
			structures.structure(1, true);
			structures.setPart(1, 0, 0, 0, solid(1));
			structures.setPart(1, 0, 1, 0, solid(2));
			structures.place(1, at(0, 0, -10), 1);
		});
		assertTrue(tracer.stored.isEmpty());
		structures.setTracer(tracer);
		assertEquals(2, tracer.stored.size(), "both parts, given at once");
		assertEquals(2, tracer.placed.size(), "and placed");
	}

	@Test
	void theShadowsAreToldWhereAStructureWasAndWhereItHasGone() {
		update(() -> {
			structures.structure(1, true);
			structures.setPart(1, 0, 0, 0, solid(1));
			structures.place(1, at(0, 0, 0), 1);
		});
		List<double[]> boxes = new ArrayList<>();
		MovingStructures.BoxVisitor collect = (lx, ly, lz, hx, hy, hz) -> boxes.add(new double[] {lx, ly, lz, hx, hy, hz});
		structures.takeMovedBoxes(collect);
		assertEquals(1, boxes.size(), "a new structure: where it is");
		assertArrayEquals(new double[] {-2, -2, -2, 18, 18, 18}, boxes.get(0), 1e-9, "its part, with the reach a section's geometry may have");
		boxes.clear();
		structures.takeMovedBoxes(collect);
		assertTrue(boxes.isEmpty(), "standing still: nothing");
		update(() -> {
			structures.structure(1, true);
			structures.place(1, at(100, 0, 0), 1);
		});
		structures.takeMovedBoxes(collect);
		assertEquals(2, boxes.size(), "moved: where it was, and where it is");
		assertEquals(98, boxes.get(1)[0], 1e-9);
		boxes.clear();
		update(() -> {});
		structures.takeMovedBoxes(collect);
		assertEquals(1, boxes.size(), "let go of: where it was");
		assertEquals(98, boxes.get(0)[0], 1e-9);
	}

	@Test
	void onlyStructuresToBeSeenAreDrawnIntoTheGbufferAndAllIntoTheShadows() {
		update(() -> {
			structures.structure(1, true);
			structures.setPart(1, 0, 0, 0, solid(1));
			structures.place(1, at(-8, -8, -40), 1);
			// a contraption: drawn by Create, so only in the shadows
			structures.structure(2, false);
			structures.setPart(2, 0, 0, 0, solid(1));
			structures.place(2, at(8, -8, -40), 1);
		});
		structures.drawGbuffer(target, List.of(), null, view, 0, 0, 0);
		assertEquals(1, structures.drawnLastPass());
		structures.drawShadow(target, List.of(), null, view, 0, 0, 0);
		assertEquals(2, structures.drawnLastPass());
		assertEquals("structures/arena 0", device.draws.get(device.draws.size() - 1).vertices());
	}

	@Test
	void aStructureOutsideTheViewIsNotDrawn() {
		update(() -> {
			structures.structure(1, true);
			structures.setPart(1, 0, 0, 0, solid(1));
			// behind the camera, which looks down -z
			structures.place(1, at(-8, -8, 200), 1);
		});
		structures.drawGbuffer(target, List.of(), null, view, 0, 0, 0);
		assertEquals(0, structures.drawnLastPass());
	}

	@Test
	void eachPartsMatrixTakesItsOwnBlocksToWhereTheyAreRelativeToTheCamera() {
		double[] turned = StructurePlacement.ofPose(1000, 70, 2000, 0, Math.sin(Math.PI / 4), 0, Math.cos(Math.PI / 4), 0, 0, 0, 1, 1, 1, new double[12]);
		update(() -> {
			structures.structure(1, true);
			structures.setPart(1, 2, 0, 0, solid(1));
			structures.place(1, turned, 1);
		});
		structures.drawShadow(target, List.of(), null, new Matrix4f().ortho(-5000, 5000, -5000, 5000, -5000, 5000), 990, 60, 1990);
		ByteBuffer read = ByteBuffer.allocateDirect(MovingStructures.DRAW_BYTES).order(ByteOrder.nativeOrder());
		device.readBuffer(structures.drawMatrices(), 0, read);
		Matrix4f model = new Matrix4f().set(read);
		// a quarter turn about y takes the part's corner, 32 blocks along x, to 32 blocks along -z
		org.joml.Vector3f corner = model.transformPosition(new org.joml.Vector3f(0, 0, 0));
		assertEquals(1000 - 990, corner.x, 1e-3);
		assertEquals(70 - 60, corner.y, 1e-3);
		assertEquals(2000 - 32 - 1990, corner.z, 1e-3);
		org.joml.Vector3f along = model.transformPosition(new org.joml.Vector3f(1, 0, 0)).sub(corner);
		assertEquals(-1, along.z, 1e-5, "and its own x runs along the world's -z");
		assertEquals(1, read.getFloat(64), 1e-6, "with all its sky light");
	}

	@Test
	void blendedPartsAreDrawnFarthestFirstAfterBeingPutInOrder() {
		update(() -> {
			structures.structure(1, true);
			structures.setPart(1, 0, 0, 0, new SectionMesh(null, quads(2, 1, 0), 0));
			structures.place(1, at(-8, -8, -20), 1);
			structures.structure(2, true);
			structures.setPart(2, 0, 0, 0, new SectionMesh(null, quads(2, 1, 0), 0));
			structures.place(2, at(-8, -8, -80), 1);
		});
		assertTrue(structures.anyBlended());
		structures.drawBlended(target, List.of(), null, view, 0, 0, 0, false);
		assertEquals(2, structures.drawnLastPass());
		FakeDevice.Draw drawn = device.draws.get(device.draws.size() - 1);
		assertTrue(drawn.blend(), "mixed over what is there");
		assertEquals("structures/blended arena 0", drawn.vertices());
		assertEquals(2, drawn.commands().length, "the two parts share a buffer and a call");
	}

	@Test
	void blendedPartsGoFarthestFirstWhateverOrderTheyAreFoundIn() {
		update(() -> {
			// three structures at -20, -80 and -50 along the view: drawn from -80, then -50, then -20
			for (int id = 1; id <= 3; id++) {
				structures.structure(id, true);
				structures.setPart(id, 0, 0, 0, new SectionMesh(null, quads(1, 1, 0), 0));
			}
			structures.place(1, at(-8, -8, -20), 1);
			structures.place(2, at(-8, -8, -80), 1);
			structures.place(3, at(-8, -8, -50), 1);
		});
		structures.drawBlended(target, List.of(), null, view, 0, 0, 0, false);
		assertEquals(3, structures.drawnLastPass());
		ByteBuffer read = ByteBuffer.allocateDirect(3 * MovingStructures.DRAW_BYTES).order(ByteOrder.nativeOrder());
		device.readBuffer(structures.drawMatrices(), 0, read);
		float[] shifts = new float[3];
		for (int i = 0; i < 3; i++)
			shifts[i] = read.getFloat(i * MovingStructures.DRAW_BYTES + 56);
		assertArrayEquals(new float[] {-80, -50, -20}, shifts, 1e-4f);
	}

	@Test
	void farthestFirstIsStableAndNeedsNoRoomOfItsOwn() {
		double[] distance = {4, 9, 4, 1, 9, 0, 4};
		int[] order = new int[7], scratch = new int[7];
		MovingStructures.farthestFirst(distance, 7, order, scratch);
		assertArrayEquals(new int[] {1, 4, 0, 2, 6, 3, 5}, order, "the greatest first, equals in the order they came");
		// against the library's stable sort of boxed numbers, which it replaces, for many counts and many ties
		java.util.Random random = new java.util.Random(7);
		for (int count = 0; count < 70; count++) {
			double[] many = new double[count];
			for (int i = 0; i < count; i++)
				many[i] = random.nextInt(6);
			Integer[] expected = new Integer[count];
			for (int i = 0; i < count; i++)
				expected[i] = i;
			java.util.Arrays.sort(expected, (a, b) -> Double.compare(many[b], many[a]));
			int[] got = new int[count], room = new int[count];
			MovingStructures.farthestFirst(many, count, got, room);
			for (int i = 0; i < count; i++)
				assertEquals(expected[i], got[i], "count " + count + ", place " + i);
		}
	}

	@Test
	void aStructureMovedIntoViewIsDrawnThere() {
		update(() -> {
			structures.structure(1, true);
			structures.setPart(1, 0, 0, 0, solid(1));
			structures.place(1, at(-8, -8, 200), 1);
		});
		structures.drawGbuffer(target, List.of(), null, view, 0, 0, 0);
		assertEquals(0, structures.drawnLastPass(), "behind the camera");
		update(() -> {
			structures.structure(1, true);
			structures.place(1, at(-8, -8, -40), 1);
		});
		structures.drawGbuffer(target, List.of(), null, view, 0, 0, 0);
		assertEquals(1, structures.drawnLastPass(), "the boxes kept for where it was are not used where it is now");
		update(() -> {
			structures.structure(1, true);
			structures.place(1, at(-8, -8, 200), 1);
		});
		structures.drawGbuffer(target, List.of(), null, view, 0, 0, 0);
		assertEquals(0, structures.drawnLastPass(), "and back out of view");
	}

	@Test
	void aPartGivenLaterToAStructureAlreadyInViewIsTestedWithIt() {
		update(() -> {
			structures.structure(1, true);
			// its first part well to the side, out of view
			structures.setPart(1, 10, 0, 0, solid(1));
			structures.place(1, at(-8, -8, -40), 1);
		});
		structures.drawGbuffer(target, List.of(), null, view, 0, 0, 0);
		assertEquals(0, structures.drawnLastPass());
		update(() -> {
			structures.structure(1, true);
			// a second part, in view: the structure's box must take it in though the structure has not moved
			structures.setPart(1, 0, 0, 0, solid(1));
		});
		structures.drawGbuffer(target, List.of(), null, view, 0, 0, 0);
		assertEquals(1, structures.drawnLastPass());
	}

	@Test
	void aPartMeshedOnAWorkerIsUsedOnceItHasCome() throws InterruptedException {
		update(() -> {
			structures.structure(1, true);
			structures.meshPart(1, 0, 0, 0, () -> solid(2));
			structures.place(1, at(0, 0, -10), 1);
		});
		for (int tries = 0; tries < 200 && structures.meshedParts() == 0; tries++) {
			Thread.sleep(5);
			update(() -> structures.structure(1, true));
		}
		assertEquals(1, structures.meshedParts());
	}

	@Test
	void aPartMeshedAgainBeforeItsJobFinishedKeepsOnlyTheNewerMesh() throws InterruptedException {
		structures.setTracer(tracer);
		java.util.concurrent.CountDownLatch slowDone = new java.util.concurrent.CountDownLatch(1);
		update(() -> {
			structures.structure(1, true);
			structures.meshPart(1, 0, 0, 0, () -> {
				try {
					Thread.sleep(50);
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
				}
				slowDone.countDown();
				return solid(5);
			});
			structures.setPart(1, 0, 0, 0, solid(1));
			structures.place(1, at(0, 0, -10), 1);
		});
		// frames go on until the slow job has finished, and a while after for its mesh to be taken in (were it ever to be):
		// counted from the job's end, not from a fixed time the job may not have finished in on a busy machine (TD13)
		long giveUp = System.currentTimeMillis() + 30_000;
		while (slowDone.getCount() > 0 && System.currentTimeMillis() < giveUp)
			update(() -> structures.structure(1, true));
		assertEquals(0, slowDone.getCount(), "the slow job ran");
		long until = System.currentTimeMillis() + 500;
		while (System.currentTimeMillis() < until)
			update(() -> structures.structure(1, true));
		assertEquals(4, tracer.stored.get(tracer.stored.size() - 1)[1], "the slow job's five quads never replace the one given later");
	}

	@Test
	void droppingAPartLetsGoOfItAndClearingLetsGoOfEverything() {
		structures.setTracer(tracer);
		update(() -> {
			structures.structure(1, true);
			structures.setPart(1, 0, 0, 0, solid(1));
			structures.setPart(1, 1, 0, 0, solid(1));
			structures.place(1, at(0, 0, -10), 1);
		});
		update(() -> {
			structures.structure(1, true);
			structures.dropPart(1, 1, 0, 0);
		});
		assertEquals(1, structures.meshedParts());
		assertEquals(1, tracer.released.size());
		assertFalse(structures.hasPart(1, 1, 0, 0));
		structures.clear();
		assertEquals(0, structures.structureCount());
		assertEquals(2, tracer.released.size());
	}

	/** The bytes the moving structures' meshes hold on the GPU, as the budget counts them. */
	private long budgetOfArenas() {
		return budget.used(MemoryCategory.MESH) - indexBytes();
	}

	/** The quad index buffer stays, as the terrain's does; it is counted as mesh too. */
	private long indexBytes() {
		return structures.indexBytes();
	}

	/** A ray tracer that only writes down what it is told of moving structures. */
	private static final class RecordingTracer implements SunTracer {
		/** Each mesh stored: its key and how many solid vertices. */
		final List<long[]> stored = new ArrayList<>();
		/** Each placing: its key and where. */
		final List<double[]> placed = new ArrayList<>();
		final List<Long> released = new ArrayList<>();

		@Override
		public GeometryArena.BufferSource meshBuffers() {
			return null;
		}

		@Override
		public void sectionStored(long section, GpuBuffer meshBuffer, long meshOffset, int solidVertices, int holedVertices, ByteBuffer blended, int blendedCount) {}

		@Override
		public void sectionReleased(long section) {}

		@Override
		public void structureStored(long structure, ByteBuffer vertices, int vertexCount, ByteBuffer blended, int blendedCount) {
			stored.add(new long[] {structure, vertexCount});
		}

		@Override
		public void structurePlaced(long structure, float[] rotation, double x, double y, double z) {
			placed.add(new double[] {structure, x, y, z});
		}

		@Override
		public void structureReleased(long structure) {
			released.add(structure);
		}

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
		public void setParts(ByteBuffer corners, int quadCount, double anchorX, double anchorY, double anchorZ) {}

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
