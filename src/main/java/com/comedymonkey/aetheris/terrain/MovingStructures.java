package com.comedymonkey.aetheris.terrain;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import org.joml.FrustumIntersection;
import org.joml.Matrix4fc;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.comedymonkey.aetheris.gfx.api.BufferBinding;
import com.comedymonkey.aetheris.gfx.api.BufferDesc;
import com.comedymonkey.aetheris.gfx.api.BufferUsage;
import com.comedymonkey.aetheris.gfx.api.DrawState;
import com.comedymonkey.aetheris.gfx.api.GfxDevice;
import com.comedymonkey.aetheris.gfx.api.GpuBuffer;
import com.comedymonkey.aetheris.gfx.api.GpuFramebuffer;
import com.comedymonkey.aetheris.gfx.api.GpuProgram;
import com.comedymonkey.aetheris.gfx.api.GpuVertexLayout;
import com.comedymonkey.aetheris.gfx.api.ProgramDesc;
import com.comedymonkey.aetheris.gfx.api.TextureBinding;
import com.comedymonkey.aetheris.gfx.buffers.GeometryArena;
import com.comedymonkey.aetheris.gfx.buffers.UploadRing;
import com.comedymonkey.aetheris.memory.MemoryCategory;
import com.comedymonkey.aetheris.mesh.SectionMesh;
import com.comedymonkey.aetheris.mesh.TerrainVertex;
import com.comedymonkey.aetheris.scene.SectionKey;
import com.comedymonkey.aetheris.scene.StructurePlacement;
import com.comedymonkey.aetheris.shader.GlslPreprocessor;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;

/**
 * The world's moving structures, as the engine draws them: Sable's sub-levels (the airships and the like of Create
 * Aeronautics) and Create's contraptions. Each is a "renderable world" of the architecture (docs/architecture/
 * 00-rendering-architecture.md, section 6): blocks of its own, meshed by the engine's own mesher in pieces of sixteen
 * blocks cubed ("parts", meshed exactly as terrain sections are), and placed in the world each frame by a matrix of its
 * own (scene.StructurePlacement).
 * <p>
 * What it does with them:
 * <ul>
 * <li>draws the parts of those that are to be seen into the G-buffer with the terrain, so they are lit as the terrain is
 * ({@link #drawGbuffer}), and their glass and water into the frame with the terrain's ({@link #drawBlended});</li>
 * <li>draws all of them into the sun's shadow maps and the light sources' shadow pictures ({@link #drawShadow}), and says
 * which parts of the world they have moved through, so that only the pictures they are in are drawn again
 * ({@link #takeMovedBoxes});</li>
 * <li>gives all of them to the ray tracer as its moving structures (SunTracer.structureStored, structurePlaced,
 * structureReleased), so they cast traced shadows from the sun, the moon and every light, and are mirrored.</li>
 * </ul>
 * A structure that is not to be seen (a Create contraption, which Create itself draws, through Flywheel) still casts
 * shadows and is in the ray tracer: the engine's mesh of it stands in the light's way where Create's drawing of it is.
 * <p>
 * Whoever knows the structures (integration code that reads Sable and Create) tells this of them once a frame, between
 * {@link #beginUpdate} and {@link #endUpdate}; a structure not told of in an update is let go of. Parts are meshed on a
 * worker thread of this class's own ({@link #meshPart}) or given already meshed ({@link #setPart}). Everything else is
 * called on the render thread.
 */
public final class MovingStructures implements AutoCloseable {
	private static final Logger LOGGER = LoggerFactory.getLogger("Aetheris");
	/** One draw's numbers in the storage buffer lib/structure_draw.glsl reads: a mat4 and a vec4. */
	static final int DRAW_BYTES = 80;
	private static final int COMMAND_BYTES = 20;
	/** Moving structures are small beside the terrain: buffers of this size hold dozens of airships. */
	private static final long ARENA_BLOCK_BYTES = 16L << 20, BLENDED_ARENA_BLOCK_BYTES = 4L << 20, UPLOAD_RING_BYTES = 16L << 20;
	/** How many parts may have their blended quads put in a new order in one frame, and how far the eye must move first. */
	private static final int RESORTS_PER_FRAME = 16;
	private static final double RESORT_DISTANCE = 1.0;
	/** How far a part's geometry may reach outside its own cube, as a terrain section's may. */
	private static final float REACH_LOW = TerrainVertex.POSITION_MIN, REACH_HIGH = TerrainVertex.POSITION_MAX;

	/** A finished mesh, with the number of the job that made it: only the latest job's mesh for a part is kept. */
	private record Finished(Part part, int ticket, SectionMesh mesh) {}

	/** One structure: its parts, where it is, and what has been said of it since the shadows last asked. */
	private static final class Structure {
		final long id;
		final Long2ObjectOpenHashMap<Part> parts = new Long2ObjectOpenHashMap<>();
		/** Whether it is drawn by the engine where it is seen; it casts shadows whether or not. */
		boolean visible;
		/** How much of its sky light it keeps, 0 to 1. */
		float skyLight = 1;
		final double[] placement = new double[12];
		/** Goes up whenever its placement changes, so that boxes worked out for the placement before are known to be stale. */
		int placementVersion;
		/**
		 * The box in the world all its parts take up as it is placed now (six numbers), tested before any part's own box so
		 * that a structure wholly out of a pass's view costs one test; valid while {@link #boundsValid}.
		 */
		final double[] bounds = new double[6];
		/** Cleared when it is placed somewhere else or gains or loses a part. */
		boolean boundsValid;
		boolean placed, seen;
		/** Its place or its meshes have changed since its box was last given to the shadows. */
		boolean changed;
		/** Its place has changed since the ray tracer was last told where its parts are. */
		boolean moved;
		/** The box in the world it took up when the shadows were last told of it (six numbers), or null if never. */
		double[] reportedBox;

		Structure(long id) {
			this.id = id;
		}
	}

	/** One part of a structure: sixteen blocks cubed of its own space, from (x, y, z) times sixteen. */
	private static final class Part {
		final Structure owner;
		final int x, y, z;
		/** The number the ray tracer knows it by. */
		final long tracerKey;
		/** The number of the latest job asked for, and of the mesh in use. */
		int ticket;
		SectionMesh mesh;
		GeometryArena.Range opaque, blended;
		int opaqueVertices, blendedVertices;
		float[] centres;
		/** Where the eye was, in the part's own blocks, when its blended quads were last put in order. */
		double sortedX = Double.NaN, sortedY, sortedZ;
		boolean inTracer;
		/** Which marks its solid quads can leave in the G-buffer (terrain.Bending's kinds as bits), 0 for none. */
		int bends;
		/**
		 * The box in the world it takes up (its cube, with the reach its geometry may have) for its structure's placement
		 * numbered {@link #boxVersion}: kept from pass to pass and frame to frame while the structure stays where it is.
		 */
		final double[] box = new double[6];
		int boxVersion = -1;

		Part(Structure owner, int x, int y, int z, long tracerKey) {
			this.owner = owner;
			this.x = x;
			this.y = y;
			this.z = z;
			this.tracerKey = tracerKey;
		}
	}

	/** Told of a box of the world (its least and greatest corner) that a structure was in or has come into. */
	@FunctionalInterface
	public interface BoxVisitor {
		void accept(double lowX, double lowY, double lowZ, double highX, double highY, double highZ);
	}

	private final GfxDevice device;
	private final GpuVertexLayout layout;
	private final GpuProgram gbufferProgram, shadowProgram, forwardProgram, seeThroughProgram;
	/** The blended pass built for the float scene, as the terrain's is (TerrainRenderer.SCENE_FLOAT); null while it is off. */
	private final GpuProgram forwardSceneProgram;
	private final GeometryArena opaqueArena, blendedArena;
	/** Made when there is first something to upload: with no moving structure in the world the engine holds none of this. */
	private UploadRing uploads;
	private final ExecutorService workers;
	private final ConcurrentLinkedQueue<Finished> finished = new ConcurrentLinkedQueue<>();
	/** Finished meshes the upload ring had no room for. */
	private final ArrayDeque<Finished> awaitingUpload = new ArrayDeque<>();
	private final Long2ObjectOpenHashMap<Structure> structures = new Long2ObjectOpenHashMap<>();
	private final QuadOrder order = new QuadOrder();
	private final FrustumIntersection frustum = new FrustumIntersection();
	private SunTracer tracer;
	private long nextTracerKey = 1;
	private boolean updating, closed;
	private GpuBuffer commands, draws, indices;
	private ByteBuffer commandBytes, drawBytes;
	private List<BufferBinding> drawStorage;
	private int drawCapacity, indexedQuads;
	/** The parts of this pass, in drawing order, reused from pass to pass. */
	private final ArrayList<Part> passParts = new ArrayList<>();
	/** For putting a blended pass's parts farthest first without allocating: their distances, their order, and room to sort in. */
	private double[] passDistance = new double[0];
	private int[] passOrder = new int[0], passScratch = new int[0];
	private final ArrayList<Part> orderedParts = new ArrayList<>();
	private final double[] corner = new double[3], eye = new double[3];
	private int drawnLastPass, partsDrawn, partsDrawnThisFrame;

	/**
	 * @param layout  the terrain's vertex layout (mesh.TerrainVertex), which the parts' meshes share
	 * @param shaders where the engine's shader files are read from
	 */
	public MovingStructures(GfxDevice device, GpuVertexLayout layout, GlslPreprocessor.SourceLoader shaders) {
		this.device = device;
		this.layout = layout;
		this.gbufferProgram = program(shaders, "structure/gbuffer", "structure/gbuffer.vert", "terrain/gbuffer.frag");
		this.shadowProgram = program(shaders, "structure/shadow", "structure/shadow.vert", "terrain/shadow.frag");
		// (built as the terrain's blended pass is: TerrainRenderer.forwardDefines)
		this.forwardProgram = device.createProgram(ProgramDesc.graphics("structure/forward", GlslPreprocessor.process("structure/forward.vert", shaders, Map.of()).source(),
			GlslPreprocessor.process("terrain/forward.frag", shaders, TerrainRenderer.forwardDefines()).source()));
		this.forwardSceneProgram = !TerrainRenderer.SCENE_FLOAT ? null
			: device.createProgram(ProgramDesc.graphics("structure/forward, float scene", GlslPreprocessor.process("structure/forward.vert", shaders, Map.of()).source(),
				GlslPreprocessor.process("terrain/forward.frag", shaders, TerrainRenderer.forwardSceneDefines(TerrainRenderer.forwardDefines(), device.profile())).source()));
		// (where the glass and water are, for the tracer's late rays: drawn with the same vertex shader, so they lie exactly
		// where they are drawn for the picture)
		this.seeThroughProgram = program(shaders, "structure/see-through", "structure/forward.vert", "trace/seethrough.frag");
		// (ranges of whole quads, each with its record beside it, as the terrain's: mesh.TerrainVertex)
		this.opaqueArena = new GeometryArena(device, ARENA_BLOCK_BYTES, TerrainVertex.QUAD_VERTEX_BYTES, "structures/arena ", TerrainVertex.RECORD_BYTES);
		this.blendedArena = new GeometryArena(device, BLENDED_ARENA_BLOCK_BYTES, TerrainVertex.QUAD_VERTEX_BYTES, "structures/blended arena ",
			TerrainVertex.RECORD_BYTES);
		AtomicInteger number = new AtomicInteger();
		// (two: a structure's parts come all at once when it is first seen, and are few beside the terrain's sections)
		this.workers = Executors.newFixedThreadPool(2, job -> {
			Thread thread = new Thread(job, "Aetheris Structure Mesher " + number.incrementAndGet());
			thread.setDaemon(true);
			thread.setPriority(Thread.NORM_PRIORITY - 1);
			return thread;
		});
	}

	private GpuProgram program(GlslPreprocessor.SourceLoader shaders, String name, String vertex, String fragment) {
		return device.createProgram(ProgramDesc.graphics(name, GlslPreprocessor.process(vertex, shaders, Map.of()).source(),
			GlslPreprocessor.process(fragment, shaders, Map.of()).source()));
	}

	/** An update of what structures there are begins: each one still there is to be told of before {@link #endUpdate}. */
	public void beginUpdate() {
		updating = true;
		for (Structure structure : structures.values())
			structure.seen = false;
	}

	/**
	 * A structure is there this frame, new or not.
	 *
	 * @param id      a number of the caller's choosing that it keeps from frame to frame
	 * @param visible whether the engine draws it where it is seen (otherwise someone else does, and it only casts shadows)
	 */
	public void structure(long id, boolean visible) {
		Structure structure = structures.get(id);
		if (structure == null)
			structures.put(id, structure = new Structure(id));
		if (structure.visible != visible)
			structure.changed = true;
		structure.visible = visible;
		structure.seen = true;
	}

	/** Whether a structure is known (told of in this update or an earlier one, and not yet let go of). */
	public boolean has(long id) {
		return structures.containsKey(id);
	}

	/** Whether a structure has a part at (x, y, z), meshed or waiting to be. */
	public boolean hasPart(long id, int x, int y, int z) {
		Structure structure = structures.get(id);
		return structure != null && structure.parts.containsKey(SectionKey.pack(x, y, z));
	}

	/**
	 * A part of a structure is to be meshed, new or again: the job runs on one of this class's workers, and the mesh it
	 * makes is used from the frame after it finishes, unless the part has been meshed again or let go of meanwhile.
	 * Until then the part's last mesh, if it had one, goes on being used.
	 *
	 * @param job safe to run on another thread (a copy of the blocks, taken on the render thread, and what to mesh them with)
	 */
	public void meshPart(long id, int x, int y, int z, Supplier<SectionMesh> job) {
		Part part = part(id, x, y, z);
		if (part == null)
			return;
		int ticket = ++part.ticket;
		workers.execute(() -> {
			SectionMesh mesh;
			try {
				mesh = job.get();
			} catch (RuntimeException | Error e) {
				LOGGER.warn("A moving structure's part could not be meshed; it is left out", e);
				mesh = new SectionMesh(null, null, 0);
			}
			finished.add(new Finished(part, ticket, mesh));
		});
	}

	/** A part of a structure, already meshed (on the render thread), new or again; used from this frame on. */
	public void setPart(long id, int x, int y, int z, SectionMesh mesh) {
		Part part = part(id, x, y, z);
		if (part != null)
			awaitingUpload.add(new Finished(part, ++part.ticket, mesh));
	}

	private Part part(long id, int x, int y, int z) {
		Structure structure = structures.get(id);
		if (structure == null)
			throw new IllegalStateException("a part was given for a structure that has not been told of: " + id);
		long key = SectionKey.pack(x, y, z);
		Part part = structure.parts.get(key);
		if (part == null) {
			structure.parts.put(key, part = new Part(structure, x, y, z, nextTracerKey++));
			structure.boundsValid = false;
		}
		return part;
	}

	/** A part of a structure is gone (it has no blocks any more, or the structure has shrunk). */
	public void dropPart(long id, int x, int y, int z) {
		Structure structure = structures.get(id);
		if (structure == null)
			return;
		Part part = structure.parts.remove(SectionKey.pack(x, y, z));
		if (part != null) {
			release(part);
			structure.changed = true;
			structure.boundsValid = false;
		}
	}

	/** Every part of a structure that it has, by (x, y, z), as SectionKey numbers; for a caller to tell which are gone. */
	public long[] partKeys(long id) {
		Structure structure = structures.get(id);
		return structure == null ? new long[0] : structure.parts.keySet().toLongArray();
	}

	/**
	 * Where a structure is now (scene.StructurePlacement), until placed again.
	 *
	 * @param skyLight how much of its sky light it keeps, 0 to 1
	 */
	public void place(long id, double[] placement, float skyLight) {
		Structure structure = structures.get(id);
		if (structure == null)
			return;
		if (!structure.placed || !java.util.Arrays.equals(structure.placement, placement)) {
			structure.changed = true;
			structure.moved = true;
			structure.placementVersion++;
			structure.boundsValid = false;
		}
		if (structure.skyLight != skyLight)
			structure.changed = true;
		System.arraycopy(placement, 0, structure.placement, 0, 12);
		structure.skyLight = skyLight;
		structure.placed = true;
	}

	/**
	 * The update is over: structures not told of in it are let go of, finished meshes go to the GPU (within the upload
	 * ring's room), blended quads are put in order for the eye where they need it, and the ray tracer is told where every
	 * structure that has moved now is.
	 */
	public void endUpdate(double cameraX, double cameraY, double cameraZ) {
		updating = false;
		var gone = structures.long2ObjectEntrySet().iterator();
		while (gone.hasNext()) {
			Structure structure = gone.next().getValue();
			if (structure.seen)
				continue;
			for (Part part : structure.parts.values())
				release(part);
			structure.parts.clear();
			// (its box, if it cast shadows anywhere, is still to be given: the pictures it was in are drawn again)
			if (structure.reportedBox != null)
				leftBoxes.add(structure.reportedBox);
			gone.remove();
		}
		if (uploads == null && (!awaitingUpload.isEmpty() || !finished.isEmpty()))
			uploads = new UploadRing(device, UPLOAD_RING_BYTES);
		if (uploads == null) {
			placeChanged();
			return;
		}
		uploads.beginFrame();
		try {
			Finished next;
			while ((next = finished.poll()) != null)
				awaitingUpload.addLast(next);
			while (!awaitingUpload.isEmpty()) {
				Finished result = awaitingUpload.peekFirst();
				Part part = result.part();
				// the part was let go of, or meshed again, while this was being made
				if (result.ticket() != part.ticket || part.owner.parts.get(SectionKey.pack(part.x, part.y, part.z)) != part
					|| structures.get(part.owner.id) != part.owner) {
					awaitingUpload.pollFirst();
					continue;
				}
				if (!store(part, result.mesh(), cameraX, cameraY, cameraZ))
					break;
				awaitingUpload.pollFirst();
			}
			resort(cameraX, cameraY, cameraZ);
		} finally {
			uploads.endFrame();
		}
		placeChanged();
	}

	/** The ray tracer is told where every structure that has moved now is (a part new to it was placed as it was given). */
	private void placeChanged() {
		for (Structure structure : structures.values()) {
			if (tracer != null && structure.moved && structure.placed)
				placeInTracer(structure);
			structure.moved = false;
		}
	}

	/** Boxes of structures let go of whose shadows are yet to be taken out of the pictures they were in. */
	private final ArrayList<double[]> leftBoxes = new ArrayList<>();

	/**
	 * Puts a part's new mesh on the GPU in place of its old one, and gives it to the ray tracer.
	 *
	 * @return false, with nothing changed, when the upload ring has no room left this frame
	 */
	private boolean store(Part part, SectionMesh mesh, double cameraX, double cameraY, double cameraZ) {
		long bytes = (long) (TerrainVertex.quads(mesh.opaque()) + TerrainVertex.quads(mesh.translucent())) * TerrainVertex.MESH_QUAD_BYTES;
		if (bytes > uploads.capacity() / 2) {
			LOGGER.warn("A moving structure's part has {} MB of mesh, more than can be uploaded at once; it is left out", bytes >> 20);
			mesh = new SectionMesh(null, null, 0);
		}
		GeometryArena.Range opaque = null, blended = null;
		if (mesh.opaque() != null && mesh.opaqueVertices() >= 4) {
			int quads = TerrainVertex.quads(mesh.opaque());
			opaque = opaqueArena.allocate((long) quads * TerrainVertex.QUAD_VERTEX_BYTES);
			if (!uploads.uploadMesh(mesh.opaque(), quads, opaqueArena, opaque)) {
				opaqueArena.free(opaque);
				return false;
			}
		}
		float[] centres = null;
		if (mesh.translucent() != null && mesh.translucentVertices() >= 4) {
			int quads = TerrainVertex.quads(mesh.translucent());
			blended = blendedArena.allocate((long) quads * TerrainVertex.QUAD_VERTEX_BYTES);
			centres = QuadOrder.centres(mesh.translucent(), mesh.translucentVertices());
			// put in order for where the eye is now, as the terrain's blended quads go up
			double[] eye = eyeIn(part, cameraX, cameraY, cameraZ);
			ByteBuffer sorted = order.farthestFirst(mesh.translucent(), centres, (float) eye[0], (float) eye[1], (float) eye[2]);
			if (!uploads.uploadMesh(sorted, quads, blendedArena, blended)) {
				// (the solid half's copy is already on its way into a range now given back: harmless, nothing reads it)
				blendedArena.free(blended);
				if (opaque != null)
					opaqueArena.free(opaque);
				return false;
			}
			part.sortedX = eye[0];
			part.sortedY = eye[1];
			part.sortedZ = eye[2];
		}
		freeRanges(part);
		part.mesh = mesh;
		part.opaque = opaque;
		part.blended = blended;
		part.opaqueVertices = opaque == null ? 0 : mesh.opaqueVertices() & ~3;
		part.blendedVertices = blended == null ? 0 : mesh.translucentVertices() & ~3;
		part.centres = centres;
		float[] marks = opaque == null ? null : Bending.marks(mesh.opaque(), part.opaqueVertices);
		part.bends = marks == null ? 0 : (Bending.has(marks, 0) ? Bending.PORTAL : 0) | (Bending.has(marks, 6) ? Bending.HEAT : 0);
		reserveIndices(Math.max(part.opaqueVertices, part.blendedVertices) / 4);
		part.owner.changed = true;
		if (tracer != null)
			storeInTracer(part);
		return true;
	}

	/**
	 * Where the eye is in a part's own blocks, given where it is in the world: written into one array kept for the purpose
	 * (it is asked for every part with glass or water, every frame), so its numbers last only until the next call.
	 */
	private double[] eyeIn(Part part, double cameraX, double cameraY, double cameraZ) {
		StructurePlacement.unapply(part.owner.placement, cameraX, cameraY, cameraZ, eye);
		eye[0] -= part.x * 16.0;
		eye[1] -= part.y * 16.0;
		eye[2] -= part.z * 16.0;
		return eye;
	}

	/**
	 * Puts blended quads back in order in the parts whose eye has moved far enough since they were last put in order,
	 * nearest first and a few a frame, as the terrain's are.
	 */
	private void resort(double cameraX, double cameraY, double cameraZ) {
		int budget = RESORTS_PER_FRAME;
		for (Structure structure : structures.values()) {
			if (!structure.visible || !structure.placed)
				continue;
			for (Part part : structure.parts.values()) {
				if (budget == 0)
					return;
				if (part.blended == null || part.blendedVertices <= 4)
					continue;
				double[] eye = eyeIn(part, cameraX, cameraY, cameraZ);
				double dx = eye[0] - part.sortedX, dy = eye[1] - part.sortedY, dz = eye[2] - part.sortedZ;
				if (!Double.isNaN(part.sortedX) && dx * dx + dy * dy + dz * dz < RESORT_DISTANCE * RESORT_DISTANCE)
					continue;
				ByteBuffer sorted = order.farthestFirst(part.mesh.translucent(), part.centres, (float) eye[0], (float) eye[1], (float) eye[2]);
				if (!uploads.uploadMesh(sorted, part.blendedVertices / 4, blendedArena, part.blended))
					return;
				part.sortedX = eye[0];
				part.sortedY = eye[1];
				part.sortedZ = eye[2];
				budget--;
			}
		}
	}

	private void freeRanges(Part part) {
		if (part.opaque != null)
			opaqueArena.free(part.opaque);
		if (part.blended != null)
			blendedArena.free(part.blended);
		part.opaque = part.blended = null;
		part.opaqueVertices = part.blendedVertices = 0;
		part.bends = 0;
	}

	/** Told of a box of the world a part that can bend the picture takes up, and which marks it can leave. */
	@FunctionalInterface
	public interface BendingVisitor {
		void accept(int kinds, double lowX, double lowY, double lowZ, double highX, double highY, double highZ);
	}

	/**
	 * Visits every part drawn into the G-buffer (of a structure that is to be seen, and placed) whose solid quads can leave
	 * a mark that bends the picture (terrain.Bending): its whole box as it is placed now.
	 */
	public void forEachBending(BendingVisitor visitor) {
		for (Structure structure : structures.values()) {
			if (!structure.visible || !structure.placed)
				continue;
			for (Part part : structure.parts.values()) {
				if (part.bends == 0 || part.opaque == null)
					continue;
				double[] box = partBox(part);
				visitor.accept(part.bends, box[0], box[1], box[2], box[3], box[4], box[5]);
			}
		}
	}

	private void release(Part part) {
		// (a job still running for it finds its ticket out of date, and its mesh is dropped)
		part.ticket++;
		freeRanges(part);
		part.mesh = null;
		if (part.inTracer && tracer != null)
			tracer.structureReleased(part.tracerKey);
		part.inTracer = false;
	}

	/**
	 * Sets, or with null takes away, the ray tracer to give the structures to; every part already meshed is given to a
	 * new one. The structures are not taken out of a tracer that is being closed: it lets go of everything as it closes.
	 */
	public void setTracer(SunTracer tracer) {
		if (tracer == this.tracer)
			return;
		this.tracer = tracer;
		for (Structure structure : structures.values()) {
			// (each part is placed as it is given, where its structure is)
			for (Part part : structure.parts.values()) {
				part.inTracer = false;
				if (tracer != null && part.mesh != null)
					storeInTracer(part);
			}
		}
	}

	private void storeInTracer(Part part) {
		SectionMesh mesh = part.mesh;
		if (part.opaqueVertices == 0 && part.blendedVertices == 0) {
			if (part.inTracer)
				tracer.structureReleased(part.tracerKey);
			part.inTracer = false;
			return;
		}
		tracer.structureStored(part.tracerKey, part.opaqueVertices == 0 ? null : mesh.opaque(), part.opaqueVertices,
			part.blendedVertices == 0 ? null : mesh.translucent(), part.blendedVertices);
		part.inTracer = true;
		if (part.owner.placed)
			placeInTracer(part);
	}

	private void placeInTracer(Structure structure) {
		for (Part part : structure.parts.values())
			if (part.inTracer)
				placeInTracer(part);
	}

	private void placeInTracer(Part part) {
		double[] placement = part.owner.placement;
		float[] rotation = new float[9];
		for (int row = 0; row < 3; row++)
			for (int column = 0; column < 3; column++)
				rotation[row * 3 + column] = (float) placement[row * 4 + column];
		StructurePlacement.apply(placement, part.x * 16.0, part.y * 16.0, part.z * 16.0, corner);
		tracer.structurePlaced(part.tracerKey, rotation, corner[0], corner[1], corner[2]);
	}

	/**
	 * Gives the shadows every box of the world a structure has left or come into since they last asked: where a
	 * structure was when they last asked, and where it is now, for each one whose place or meshes have changed, and for
	 * each one let go of. The pictures those boxes are in are drawn again; the rest are left as they are.
	 */
	public void takeMovedBoxes(BoxVisitor visitor) {
		for (double[] box : leftBoxes)
			visitor.accept(box[0], box[1], box[2], box[3], box[4], box[5]);
		leftBoxes.clear();
		for (Structure structure : structures.values()) {
			if (!structure.changed)
				continue;
			structure.changed = false;
			if (structure.reportedBox != null)
				visitor.accept(structure.reportedBox[0], structure.reportedBox[1], structure.reportedBox[2], structure.reportedBox[3], structure.reportedBox[4],
					structure.reportedBox[5]);
			double[] box = structure.placed ? box(structure) : null;
			if (box != null)
				visitor.accept(box[0], box[1], box[2], box[3], box[4], box[5]);
			structure.reportedBox = box;
		}
	}

	/**
	 * The box in the world a structure's meshed parts take up as it is placed now; null if it has none. A new array, since
	 * the caller keeps it.
	 */
	private double[] box(Structure structure) {
		double[] box = null;
		for (Part part : structure.parts.values()) {
			if (part.opaqueVertices == 0 && part.blendedVertices == 0)
				continue;
			if (box == null)
				box = emptyBox(new double[6]);
			join(box, partBox(part));
		}
		return box;
	}

	/**
	 * The box in the world one part takes up (its cube, with the reach its geometry may have), as its structure is placed
	 * now. It is the part's own array, worked out again only when the structure has been placed somewhere else since it
	 * was last worked out; the caller must not change it.
	 */
	private double[] partBox(Part part) {
		Structure owner = part.owner;
		if (part.boxVersion != owner.placementVersion) {
			double[] box = emptyBox(part.box);
			for (int c = 0; c < 8; c++) {
				StructurePlacement.apply(owner.placement, part.x * 16.0 + ((c & 1) == 0 ? REACH_LOW : REACH_HIGH),
					part.y * 16.0 + ((c & 2) == 0 ? REACH_LOW : REACH_HIGH), part.z * 16.0 + ((c & 4) == 0 ? REACH_LOW : REACH_HIGH), corner);
				for (int axis = 0; axis < 3; axis++) {
					box[axis] = Math.min(box[axis], corner[axis]);
					box[axis + 3] = Math.max(box[axis + 3], corner[axis]);
				}
			}
			part.boxVersion = owner.placementVersion;
		}
		return part.box;
	}

	/**
	 * The box in the world every part of a structure takes up, meshed or not, as it is placed now: worked out again only
	 * when it has moved or gained or lost a part. Every part's box lies inside it, so a pass that cannot see it cannot see
	 * any of its parts.
	 */
	private double[] bounds(Structure structure) {
		if (!structure.boundsValid) {
			emptyBox(structure.bounds);
			for (Part part : structure.parts.values())
				join(structure.bounds, partBox(part));
			structure.boundsValid = true;
		}
		return structure.bounds;
	}

	private static double[] emptyBox(double[] box) {
		box[0] = box[1] = box[2] = Double.POSITIVE_INFINITY;
		box[3] = box[4] = box[5] = Double.NEGATIVE_INFINITY;
		return box;
	}

	private static void join(double[] box, double[] other) {
		for (int axis = 0; axis < 3; axis++) {
			box[axis] = Math.min(box[axis], other[axis]);
			box[axis + 3] = Math.max(box[axis + 3], other[axis + 3]);
		}
	}

	/** Whether a box of the world is within the frustum set, tested as every pass has always tested a part's box. */
	private boolean inView(double[] box, double cameraX, double cameraY, double cameraZ) {
		return frustum.testAab((float) (box[0] - cameraX), (float) (box[1] - cameraY), (float) (box[2] - cameraZ), (float) (box[3] - cameraX),
			(float) (box[4] - cameraY), (float) (box[5] - cameraZ));
	}

	/**
	 * Draws the solid and cut-out parts of every structure that is to be seen, and is in view, into the G-buffer.
	 *
	 * @param atlases        the block atlas and its normal and specular maps, as the terrain's G-buffer pass binds them
	 * @param uniforms       the frame's numbers (lib/terrain_frame.glsl), as the terrain's pass has them
	 * @param viewProjection the view's bounds to cull by (the view without its jitter), relative to the camera
	 */
	public void drawGbuffer(GpuFramebuffer target, List<TextureBinding> atlases, GpuBuffer uniforms, Matrix4fc viewProjection, double cameraX, double cameraY,
		double cameraZ) {
		frustum.set(viewProjection);
		gather(true, false, true, cameraX, cameraY, cameraZ);
		submit(target, gbufferProgram, false, atlases, uniforms, DrawState.OPAQUE, cameraX, cameraY, cameraZ);
	}

	/**
	 * Draws the solid and cut-out parts of every structure, seen or not, that is within a picture of shadows: one of the
	 * sun's maps or one face of a light's pictures, whichever the frame's numbers say is being drawn (uCull.w).
	 *
	 * @param cullMatrix that picture's matrix, from camera-relative position to the picture's clip space
	 */
	public void drawShadow(GpuFramebuffer target, List<TextureBinding> atlases, GpuBuffer uniforms, Matrix4fc cullMatrix, double cameraX, double cameraY,
		double cameraZ) {
		frustum.set(cullMatrix);
		gather(false, false, true, cameraX, cameraY, cameraZ);
		submit(target, shadowProgram, false, atlases, uniforms, DrawState.OPAQUE, cameraX, cameraY, cameraZ);
	}

	/** Whether any structure that is to be seen has blended quads (glass, water). */
	public boolean anyBlended() {
		for (Structure structure : structures.values())
			if (structure.visible && structure.placed)
				for (Part part : structure.parts.values())
					if (part.blended != null)
						return true;
		return false;
	}

	/**
	 * Draws the blended quads of every structure that is to be seen, and is in view, into the frame, the parts farthest
	 * from the camera first, after the terrain's own.
	 *
	 * @param textures as the terrain's blended pass binds them
	 * @param scene    whether the terrain's blended pass draws into the float scene this frame (TerrainRenderer.SCENE_FLOAT),
	 *                 and these with the pass built for it
	 */
	public void drawBlended(GpuFramebuffer target, List<TextureBinding> textures, GpuBuffer uniforms, Matrix4fc viewProjection, double cameraX, double cameraY,
		double cameraZ, boolean scene) {
		frustum.set(viewProjection);
		gather(true, true, true, cameraX, cameraY, cameraZ);
		submit(target, scene ? forwardSceneProgram : forwardProgram, true, textures, uniforms, DrawState.TRANSLUCENT, cameraX, cameraY, cameraZ);
	}

	/**
	 * Draws the depth of the blended quads of every structure that is to be seen, and is in view, where the terrain's
	 * nearest see-through surfaces are drawn for the tracer's late rays (shaders/trace/seethrough.frag), so that a ship's
	 * glass and water have rays of their own as the terrain's have.
	 */
	public void drawSeeThrough(GpuFramebuffer target, List<TextureBinding> atlas, GpuBuffer uniforms, Matrix4fc viewProjection, double cameraX, double cameraY,
		double cameraZ) {
		frustum.set(viewProjection);
		gather(true, true, true, cameraX, cameraY, cameraZ);
		submit(target, seeThroughProgram, true, atlas, uniforms, DrawState.OPAQUE, cameraX, cameraY, cameraZ);
	}

	/** Finds this pass's parts: those of the structures it is for that are within the frustum set, in drawing order. */
	private void gather(boolean visibleOnly, boolean blended, boolean cull, double cameraX, double cameraY, double cameraZ) {
		passParts.clear();
		for (Structure structure : structures.values()) {
			if (!structure.placed || visibleOnly && !structure.visible)
				continue;
			// (the whole structure first: one out of this view costs one test, not one for each of its parts)
			if (cull && !inView(bounds(structure), cameraX, cameraY, cameraZ))
				continue;
			for (Part part : structure.parts.values()) {
				if ((blended ? part.blended : part.opaque) == null)
					continue;
				if (cull && !inView(partBox(part), cameraX, cameraY, cameraZ))
					continue;
				passParts.add(part);
			}
		}
		int count = passParts.size();
		if (blended && count > 1) {
			// farthest first, by the middle of each part's box
			if (passOrder.length < count) {
				int room = Math.max(count, passOrder.length * 2);
				passDistance = new double[room];
				passOrder = new int[room];
				passScratch = new int[room];
			}
			for (int i = 0; i < count; i++) {
				double[] box = partBox(passParts.get(i));
				double dx = (box[0] + box[3]) / 2 - cameraX, dy = (box[1] + box[4]) / 2 - cameraY, dz = (box[2] + box[5]) / 2 - cameraZ;
				passDistance[i] = dx * dx + dy * dy + dz * dz;
			}
			farthestFirst(passDistance, count, passOrder, passScratch);
			orderedParts.clear();
			for (int i = 0; i < count; i++)
				orderedParts.add(passParts.get(passOrder[i]));
			passParts.clear();
			passParts.addAll(orderedParts);
		}
	}

	/**
	 * Puts the numbers 0 to {@code count - 1} into {@code order} by {@code distance}, the greatest first. Those at the same
	 * distance keep the order they came in (a stable merge sort, as the library's sort of boxed numbers it replaces was,
	 * so the order drawn is the same), and nothing is allocated.
	 *
	 * @param scratch room for {@code count} numbers to sort in
	 */
	static void farthestFirst(double[] distance, int count, int[] order, int[] scratch) {
		for (int i = 0; i < count; i++)
			order[i] = i;
		int[] from = order, to = scratch;
		for (int width = 1; width < count; width *= 2) {
			for (int low = 0; low < count; low += 2 * width) {
				int middle = Math.min(low + width, count), high = Math.min(low + 2 * width, count);
				int left = low, right = middle, at = low;
				while (left < middle && right < high)
					// (the left one goes first unless the right one is strictly farther: that keeps equals in order)
					to[at++] = distance[from[right]] > distance[from[left]] ? from[right++] : from[left++];
				while (left < middle)
					to[at++] = from[left++];
				while (right < high)
					to[at++] = from[right++];
			}
			int[] swap = from;
			from = to;
			to = swap;
		}
		if (from != order)
			System.arraycopy(from, 0, order, 0, count);
	}

	/**
	 * Issues this pass's parts as indirect draws, one draw each, in one call: consecutive parts in one mesh buffer share a
	 * run (GfxDevice.drawIndexedIndirectRuns). On OpenGL 4.1 the structure shaders read the base instance, so each run is
	 * still drawn command by command there (Gl41Device.drawIndexedIndirectRuns).
	 */
	private void submit(GpuFramebuffer target, GpuProgram program, boolean blended, List<TextureBinding> textures, GpuBuffer uniforms, DrawState state,
		double cameraX, double cameraY, double cameraZ) {
		int count = passParts.size();
		drawnLastPass = count;
		if (count == 0)
			return;
		reserveDraws(count);
		reserveIndices(1);
		for (int i = 0; i < count; i++) {
			Part part = passParts.get(i);
			GeometryArena.Range range = blended ? part.blended : part.opaque;
			int vertices = blended ? part.blendedVertices : part.opaqueVertices;
			int at = i * COMMAND_BYTES;
			commandBytes.putInt(at, vertices / 4 * 6).putInt(at + 4, 1).putInt(at + 8, 0).putInt(at + 12, (int) (range.offset() / TerrainVertex.BYTES))
				// the draw's own number, by which the vertex shader finds its part's matrix
				.putInt(at + 16, i);
			writeDraw(i * DRAW_BYTES, part, cameraX, cameraY, cameraZ);
		}
		device.writeBuffer(commands, 0, commandBytes.limit(count * COMMAND_BYTES));
		device.writeBuffer(draws, 0, drawBytes.limit(count * DRAW_BYTES));
		commandBytes.clear();
		drawBytes.clear();
		// (a run for each stretch of consecutive parts in one mesh buffer, in the order gathered, so the draws and their
		// order are as they were when each run was a call of its own; what the runs share is bound once for all of them)
		submitRuns.clear();
		GeometryArena arena = blended ? blendedArena : opaqueArena;
		int start = 0;
		while (start < count) {
			GeometryArena.Range first = blended ? passParts.get(start).blended : passParts.get(start).opaque;
			int end = start + 1;
			while (end < count && (blended ? passParts.get(end).blended : passParts.get(end).opaque).block() == first.block())
				end++;
			// (with the records of the quads in that buffer, which the vertex shaders read: lib/terrain_vertex.glsl)
			submitRuns.add(new GfxDevice.IndirectRun(arena.buffer(first), new BufferBinding(TerrainVertex.RECORDS_BINDING, arena.records(first)),
				(long) start * COMMAND_BYTES, end - start, 0));
			start = end;
		}
		device.drawIndexedIndirectRuns(target, program, layout, indices, commands, null, textures, drawStorage, uniforms, state, submitRuns);
		partsDrawnThisFrame += count;
	}

	/** The runs of one submit, kept from one to the next. */
	private final List<GfxDevice.IndirectRun> submitRuns = new ArrayList<>();

	/**
	 * One part's matrix (lib/structure_draw.glsl's StructureDraw): column by column, from the part's own blocks to
	 * camera-relative world position, worked out in doubles and only then made floats; and the structure's sky light.
	 */
	private void writeDraw(int at, Part part, double cameraX, double cameraY, double cameraZ) {
		double[] placement = part.owner.placement;
		StructurePlacement.apply(placement, part.x * 16.0, part.y * 16.0, part.z * 16.0, corner);
		for (int column = 0; column < 3; column++)
			for (int row = 0; row < 4; row++)
				drawBytes.putFloat(at + (column * 4 + row) * 4, row < 3 ? (float) placement[row * 4 + column] : 0);
		// (the shift to the camera straight into the bytes, with no array of its own for each part)
		drawBytes.putFloat(at + 48, (float) (corner[0] - cameraX)).putFloat(at + 52, (float) (corner[1] - cameraY)).putFloat(at + 56, (float) (corner[2] - cameraZ))
			.putFloat(at + 60, 1);
		drawBytes.putFloat(at + 64, part.owner.skyLight).putFloat(at + 68, 0).putFloat(at + 72, 0).putFloat(at + 76, 0);
	}

	private void reserveDraws(int count) {
		if (count <= drawCapacity)
			return;
		if (commands != null) {
			commands.close();
			draws.close();
		}
		drawCapacity = Math.max(Math.max(count, 64), drawCapacity * 2);
		commands = device.createBuffer(new BufferDesc("structures/draw commands", (long) drawCapacity * COMMAND_BYTES, BufferUsage.DYNAMIC, MemoryCategory.FRAME));
		draws = device.createBuffer(new BufferDesc("structures/draw matrices", (long) drawCapacity * DRAW_BYTES, BufferUsage.DYNAMIC, MemoryCategory.FRAME));
		drawStorage = List.of(new BufferBinding(3, draws));
		commandBytes = ByteBuffer.allocateDirect(drawCapacity * COMMAND_BYTES).order(ByteOrder.nativeOrder());
		drawBytes = ByteBuffer.allocateDirect(drawCapacity * DRAW_BYTES).order(ByteOrder.nativeOrder());
	}

	/** Every part's quads use the same pattern of indices (two triangles per four vertices), as the terrain's do. */
	private void reserveIndices(int quads) {
		if (quads <= indexedQuads)
			return;
		if (indices != null)
			indices.close();
		indexedQuads = Math.max(Math.max(quads, 4096), indexedQuads * 2);
		ByteBuffer pattern = ByteBuffer.allocateDirect(indexedQuads * 6 * Integer.BYTES).order(ByteOrder.nativeOrder());
		for (int quad = 0; quad < indexedQuads; quad++) {
			int first = quad * 4, at = quad * 6 * Integer.BYTES;
			pattern.putInt(at, first).putInt(at + 4, first + 1).putInt(at + 8, first + 2);
			pattern.putInt(at + 12, first + 2).putInt(at + 16, first + 3).putInt(at + 20, first);
		}
		indices = device.createBuffer(new BufferDesc("structures/quad indices", pattern.capacity(), BufferUsage.DYNAMIC, MemoryCategory.MESH));
		device.writeBuffer(indices, 0, pattern);
	}

	/** A frame begins: the count of parts drawn in the last one is kept for the overlay. */
	public void beginFrame() {
		partsDrawn = partsDrawnThisFrame;
		partsDrawnThisFrame = 0;
	}

	/** Lets go of every structure at once (the feature was switched off, or the world left). */
	public void clear() {
		for (Structure structure : structures.values()) {
			for (Part part : structure.parts.values())
				release(part);
			if (structure.reportedBox != null)
				leftBoxes.add(structure.reportedBox);
		}
		structures.clear();
		awaitingUpload.clear();
		finished.clear();
	}

	public int structureCount() {
		return structures.size();
	}

	/** Parts with a mesh on the GPU, of every structure. */
	public int meshedParts() {
		int count = 0;
		for (Structure structure : structures.values())
			for (Part part : structure.parts.values())
				if (part.mesh != null)
					count++;
		return count;
	}

	/** Parts drawn by the last pass (of any kind), for tests and the overlay. */
	public int drawnLastPass() {
		return drawnLastPass;
	}

	/** Parts drawn in the last finished frame, every pass counted. */
	public int partsDrawn() {
		return partsDrawn;
	}

	/** The buffer the last pass's matrices were written to, for tests. */
	GpuBuffer drawMatrices() {
		return draws;
	}

	/** The bytes of the quad index buffer, which stays once made, for tests. */
	long indexBytes() {
		return indices == null ? 0 : indices.sizeBytes();
	}

	/** Whether the update between {@link #beginUpdate} and {@link #endUpdate} is under way. */
	public boolean updating() {
		return updating;
	}

	/** What it holds, as a line of text for the log and the overlay. */
	public String describe() {
		int parts = 0, meshed = 0;
		long vertices = 0;
		for (Structure structure : structures.values())
			for (Part part : structure.parts.values()) {
				parts++;
				if (part.mesh != null) {
					meshed++;
					vertices += part.opaqueVertices + part.blendedVertices;
				}
			}
		return String.format(java.util.Locale.ROOT, "%d moving structures, %d of %d parts meshed, %,d vertices, %d MB, %d parts drawn last frame", structures.size(),
			meshed, parts, vertices, (opaqueArena.capacityBytes() + blendedArena.capacityBytes()) >> 20, partsDrawn);
	}

	@Override
	public void close() {
		if (closed)
			return;
		closed = true;
		workers.shutdownNow();
		try {
			workers.awaitTermination(2, TimeUnit.SECONDS);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
		clear();
		leftBoxes.clear();
		opaqueArena.close();
		blendedArena.close();
		if (uploads != null)
			uploads.close();
		if (commands != null) {
			commands.close();
			draws.close();
		}
		if (indices != null)
			indices.close();
		gbufferProgram.close();
		shadowProgram.close();
		forwardProgram.close();
		if (forwardSceneProgram != null)
			forwardSceneProgram.close();
		seeThroughProgram.close();
	}
}
