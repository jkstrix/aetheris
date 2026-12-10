package com.comedymonkey.aetheris.terrain;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayDeque;
import java.util.Optional;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.comedymonkey.aetheris.gfx.api.GfxDevice;
import com.comedymonkey.aetheris.gfx.api.GpuBuffer;
import com.comedymonkey.aetheris.gfx.buffers.GeometryArena;
import com.comedymonkey.aetheris.gfx.buffers.UploadRing;
import com.comedymonkey.aetheris.mesh.MeshMemory;
import com.comedymonkey.aetheris.mesh.SectionMesh;
import com.comedymonkey.aetheris.mesh.TerrainVertex;
import com.comedymonkey.aetheris.scene.SectionKey;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;

/**
 * Keeps the GPU's copy of the terrain in step with the world: it learns which sections exist and which have changed,
 * has them meshed on worker threads nearest the camera first, and uploads the results a bounded amount per frame
 * (docs/architecture/02-resource-management.md, section 5).
 * <p>
 * A section is identified by one number packing its three section coordinates ({@link SectionKey}). Everything here
 * is called from the render thread; only the meshing jobs run elsewhere.
 */
public final class TerrainStreamer implements AutoCloseable {
	private static final Logger LOGGER = LoggerFactory.getLogger("Aetheris");

	/** The world, as the streamer sees it. */
	public interface Source {
		/** How ready a section is to be meshed. */
		enum State {
			/** It has blocks to draw, and so do the neighbours its mesh depends on. */
			READY,
			/** It exists but its neighbours aren't all loaded yet: ask again later. */
			WAITING,
			/** There is nothing to draw in it. */
			EMPTY
		}

		/**
		 * Takes what is needed from the world to mesh one section, on the render thread.
		 *
		 * @return the state, and when {@link State#READY} a job that builds the mesh, safe to run on another thread
		 */
		Snapshot snapshot(long section);

		/**
		 * The copies asked for from here to {@link #endBatch} are taken one after another on the same thread, with nothing
		 * of the world changing between them: whatever a source has to gather to make one may be kept for the next.
		 */
		default void beginBatch() {}

		default void endBatch() {}

		record Snapshot(State state, Supplier<SectionMesh> job) {
			public static final Snapshot WAITING = new Snapshot(State.WAITING, null), EMPTY = new Snapshot(State.EMPTY, null);
		}
	}

	/** A section's mesh on the GPU. */
	private static final class Stored {
		final GeometryArena.Range opaque, translucent;
		final int opaqueVertices, translucentVertices;
		/** How many of the opaque vertices, from the first, are of quads with no holes (SectionMesh.opaqueSolidVertices). */
		int opaqueSolidVertices;
		/**
		 * How many of them, from the first, are of quads no fragment of which the G-buffer's shader may throw away
		 * (SectionMesh.opaquePlainVertices).
		 */
		int opaquePlainVertices;
		/** Where the groups of its quads by the way they face end (SectionMesh.opaqueGroupEnds). */
		int[] opaqueGroupEnds;
		/** The translucent quads as meshed, kept so they can be put in a new order as the camera moves. */
		final ByteBuffer translucentQuads;
		/** Each translucent quad's centre in the section, three numbers a quad. */
		final float[] translucentCentres;
		/** Where the camera was, in blocks, when the translucent quads were last put in order. */
		double sortedX, sortedY, sortedZ;
		/**
		 * Whether the translucent quads are all level tops of one height, a block square each (levelTopsOnly), whose order
		 * no move of the camera can change: they are never sorted again (review TR4).
		 */
		boolean levelTops;

		Stored(GeometryArena.Range opaque, int opaqueVertices, GeometryArena.Range translucent, int translucentVertices,
			ByteBuffer translucentQuads, float[] translucentCentres) {
			this.opaque = opaque;
			this.opaqueVertices = opaqueVertices;
			this.translucent = translucent;
			this.translucentVertices = translucentVertices;
			this.translucentQuads = translucentQuads;
			this.translucentCentres = translucentCentres;
		}
	}

	/** @param ticket the number given to the copy of the section's blocks this mesh was built from ({@link #scheduled}) */
	/**
	 * A mesh back from a worker, with what the render thread needs from scanning its quads worked out there too (review
	 * TR5): how many solid vertices come before the first with holes, and before the first the G-buffer's shader may throw
	 * a fragment of away, where the groups of quads by the way they face end, the portal and lava marks, the blended quads'
	 * centres and whether they are level tops only (levelTopsOnly), and the solid mesh's shape (shapeOf).
	 */
	private record Finished(long section, int ticket, SectionMesh mesh, int solidVertices, int plainVertices, int[] groupEnds, float[] marks,
		float[] centres, boolean levelTops, long shape) {
		static Finished of(long section, int ticket, SectionMesh mesh) {
			return new Finished(section, ticket, mesh, mesh.opaque() == null ? 0 : mesh.opaqueSolidVertices(),
				mesh.opaque() == null ? 0 : mesh.opaquePlainVertices(), mesh.opaqueGroupEnds(),
				mesh.opaque() == null ? null : Bending.marks(mesh.opaque(), mesh.opaqueVertices()),
				mesh.translucent() == null ? null : quadCentres(mesh.translucent()), mesh.translucent() != null && levelTopsOnly(mesh.translucent()),
				mesh.opaque() == null ? 0 : shapeOf(mesh.opaque(), mesh.opaqueVertices()));
		}
	}

	/**
	 * A hash of what a solid mesh's shadow depends on: every vertex's place, material, atlas coordinates and flags, and
	 * every quad's record (its normals, tangent and texture bounds), and not its tint, light or ambient occlusion. A
	 * section is stored again with the same blocks whenever the light changes in or beside it (a lamp's light update marks
	 * 27 sections), and only its light has changed: with the same shape, the shadow pictures it is in are still right
	 * (review LMP3).
	 *
	 * @param vertices how many vertices the mesh has: all of them, so that its records follow them
	 */
	static long shapeOf(ByteBuffer quads, int vertices) {
		long h = 0x9E3779B97F4A7C15L ^ vertices;
		for (int v = 0; v < vertices; v++) {
			int at = v * TerrainVertex.BYTES;
			h = mixShape(h, quads.getLong(at));
			h = mixShape(h, quads.getInt(at + 8) & 0xFFFFFFFFL | (long) (quads.get(at + 19) & 0xFF) << 32);
		}
		int count = vertices / 4;
		for (int quad = 0; quad < count; quad++) {
			int at = TerrainVertex.recordAt(count, quad);
			h = mixShape(h, quads.getLong(at));
			h = mixShape(h, quads.getLong(at + 8));
		}
		return h;
	}

	private static long mixShape(long h, long value) {
		h = (h ^ value) * 0xBF58476D1CE4E5B9L;
		return h ^ h >>> 31;
	}

	/** Meshes that may be on their way to or waiting for upload at once, per worker. */
	private static final int IN_FLIGHT_PER_WORKER = 3;
	/**
	 * How long one frame may spend on streaming on the render thread: storing finished meshes first, then taking snapshots
	 * for new ones with what is left. (Storing had no limit, and a frame in which many meshes finished paid for all of them
	 * on top of a fixed 1.5 ms of snapshots: review TR5.)
	 */
	private static final long STREAMING_BUDGET_NANOS = 1_500_000;
	/** Snapshots get at least this much of a frame, however long storing took, so that new meshes are always started. */
	private static final long SNAPSHOT_FLOOR_NANOS = 250_000;
	/** When this frame's streaming began, for its budget. */
	private long streamingStart;
	/** How many of the nearest dirty sections are considered each frame. */
	private static final int CANDIDATES = 64;
	static final long ARENA_BLOCK_BYTES = 64L << 20, BLENDED_ARENA_BLOCK_BYTES = 32L << 20, UPLOAD_RING_BYTES = 64L << 20;
	/** How many sections may have their translucent quads re-sorted in one frame (the game's own limit is 15). */
	private static final int RESORTS_PER_FRAME = 16;
	/** The camera must move this far, in blocks, before a section's translucent quads are sorted again (as in the game). */
	private static final double RESORT_DISTANCE = 1.0;
	private final long[] resortDue = new long[RESORTS_PER_FRAME], resortDueDistance = new long[RESORTS_PER_FRAME];
	/** Where the camera was when the blended sections were last looked over, and whether that left nothing waiting. */
	private double resortScanX, resortScanY, resortScanZ;
	private boolean resortsSettled;

	private final Source source;
	private final GeometryArena arena;
	/**
	 * Blended meshes are kept apart from solid ones, in buffers of their own. They are drawn in order of distance, and
	 * consecutive sections can share a draw call only when they are in the same buffer; being small, blended meshes
	 * normally all fit in one, so the whole blended pass is one call.
	 */
	private final GeometryArena blendedArena;
	private final UploadRing uploads;
	private final ExecutorService workers;
	private final int workerCount;

	/** Sections that exist, with a number that goes up each time one changes. */
	private final Long2IntOpenHashMap versions = new Long2IntOpenHashMap();
	/** Sections whose mesh is out of date and not being rebuilt yet. */
	private final DirtyQueue dirty = new DirtyQueue();
	/**
	 * The number of the latest copy taken of each section's blocks for meshing; only that copy's mesh is stored. The
	 * numbers never repeat, so a mesh begun for a section that has since been removed and announced again, or begun in
	 * a world since left, matches nothing.
	 */
	private final Long2IntOpenHashMap scheduled = new Long2IntOpenHashMap();
	private int tickets;
	/**
	 * Sections found to be waiting for a neighbouring chunk. They are kept out of {@link #dirty} so they can't crowd
	 * ready sections out of each frame's candidates, and go back into it when a new section is announced, since only a
	 * chunk arriving can make them ready.
	 */
	private final WaitingSections blocked = new WaitingSections();
	private final Long2ObjectOpenHashMap<Stored> stored = new Long2ObjectOpenHashMap<>();
	/** Those of {@link #stored} that have blended geometry: far fewer, and gone through every frame to be drawn in order. */
	private final Long2ObjectOpenHashMap<Stored> blended = new Long2ObjectOpenHashMap<>();
	/** The same, by regions, for finding those in view without testing every one (forEachTranslucentIn). */
	private final SectionRegions<Stored> blendedRegions = new SectionRegions<>();
	/** Each section's light sources, as its mesh gave them (SectionMesh.lights). */
	private final Long2ObjectOpenHashMap<float[]> lights = new Long2ObjectOpenHashMap<>();
	/**
	 * The sections whose solid mesh has quads that can bend the picture (a portal's, lava's: terrain.Bending.marks), with
	 * where in the section those quads are. Few: most sections have none, and are not here.
	 */
	private final Long2ObjectOpenHashMap<float[]> bending = new Long2ObjectOpenHashMap<>();
	private int lightsVersion;
	private final ConcurrentLinkedQueue<Finished> finished = new ConcurrentLinkedQueue<>();
	/** Finished meshes the upload ring had no room for last frame. */
	private final ArrayDeque<Finished> awaitingUpload = new ArrayDeque<>();
	private final AtomicInteger inFlight = new AtomicInteger();

	private long storedVertices;
	private int cameraX, cameraY, cameraZ;
	private double cameraBlockX, cameraBlockY, cameraBlockZ;
	/** Reused while sorting: one number per quad, its distance and its index together. */
	private long[] sortKeys = new long[256];
	private ByteBuffer sortScratch = ByteBuffer.allocateDirect(256 * TerrainVertex.MESH_QUAD_BYTES).order(ByteOrder.nativeOrder());
	private long resortsTotal;
	private long meshedTotal;
	private double meshMillisSmoothed;
	private boolean oversizeLogged;

	public TerrainStreamer(GfxDevice device, Source source) {
		this.source = source;
		// (ranges of whole quads, each with its record beside it: mesh.TerrainVertex; and on OpenGL 4.1 with its section's
		// slot beside that, for the solid sections drawn many to a call: meshSlots)
		this.arena = new GeometryArena(device, ARENA_BLOCK_BYTES, TerrainVertex.QUAD_VERTEX_BYTES, "terrain/arena ", TerrainVertex.RECORD_BYTES,
			device.profile() == com.comedymonkey.aetheris.gfx.api.CapabilityRequirements.Profile.GL41);
		this.blendedArena = new GeometryArena(device, BLENDED_ARENA_BLOCK_BYTES, TerrainVertex.QUAD_VERTEX_BYTES, "terrain/arena ", TerrainVertex.RECORD_BYTES);
		this.uploads = new UploadRing(device, UPLOAD_RING_BYTES);
		this.workerCount = Math.max(1, Runtime.getRuntime().availableProcessors() - 2);
		AtomicInteger number = new AtomicInteger();
		this.workers = Executors.newFixedThreadPool(workerCount, job -> {
			Thread thread = new Thread(job, "Aetheris Mesher " + number.incrementAndGet());
			thread.setDaemon(true);
			thread.setPriority(Thread.NORM_PRIORITY - 1);
			return thread;
		});
		versions.defaultReturnValue(-1);
		scheduled.defaultReturnValue(0);
	}

	/** A section exists, or has changed: its mesh must be (re)built. */
	public void markDirty(long section) {
		// an unknown section reads as -1, so its first version is 0
		int version = versions.get(section) + 1;
		versions.put(section, version);
		// A new section may be the neighbour some waiting section was waiting for: but only one beside it. (All of them
		// used to be sent round again at every arrival; the sections at the edge of the loaded world wait for good, in
		// their thousands, and each arrival had them copied and turned away once more.)
		if (version == 0)
			blocked.takeAround(SectionKey.x(section), SectionKey.z(section), dirty::add);
		blocked.remove(section);
		dirty.add(section);
	}

	/** A section has changed, if it is one the streamer knows. Changes to sections never announced are ignored. */
	public void markDirtyIfKnown(long section) {
		if (versions.containsKey(section))
			markDirty(section);
	}

	/** A section is gone: its mesh is released. */
	public void remove(long section) {
		versions.remove(section);
		scheduled.remove(section);
		dirty.remove(section);
		blocked.remove(section);
		release(section);
	}

	/** Every known section must be rebuilt (the game reloaded its models or settings). Old meshes stay until replaced. */
	public void markAllDirty() {
		for (long section : versions.keySet().toLongArray())
			markDirty(section);
	}

	/** The world is gone: forget every section and release every mesh. */
	public void clear() {
		versions.clear();
		scheduled.clear();
		dirty.clear();
		blocked.clear();
		for (long section : stored.keySet().toLongArray())
			release(section);
		// a section can have light sources and no geometry (an invisible light block): it is not among the stored meshes
		if (!lights.isEmpty()) {
			lights.clear();
			lightsVersion++;
		}
	}

	/**
	 * Where the camera is, in blocks. Sections nearest it are meshed first, and translucent quads are drawn in order of
	 * their distance from it.
	 */
	public void setCamera(double x, double y, double z) {
		cameraBlockX = x;
		cameraBlockY = y;
		cameraBlockZ = z;
		cameraX = (int) Math.floor(x / 16);
		cameraY = (int) Math.floor(y / 16);
		cameraZ = (int) Math.floor(z / 16);
	}

	/** Told of each light source near a place. */
	@FunctionalInterface
	public interface LightVisitor {
		/** @param reach how far the light reaches, in blocks */
		void accept(double x, double y, double z, float reach, float red, float green, float blue);
	}

	/** Goes up whenever any section's light sources change. */
	public int lightsVersion() {
		return lightsVersion;
	}

	/** Visits every light source whose light could reach within {@code radius} blocks of a place. */
	public void forEachLightNear(double x, double y, double z, double radius, LightVisitor visitor) {
		for (var entry : lights.long2ObjectEntrySet()) {
			long section = entry.getLongKey();
			double originX = SectionKey.x(section) * 16.0, originY = SectionKey.y(section) * 16.0, originZ = SectionKey.z(section) * 16.0;
			// the section as a whole first: no light reaches more than 15 blocks
			double reach = radius + 15;
			if (originX + 16 < x - reach || originX > x + reach || originY + 16 < y - reach || originY > y + reach || originZ + 16 < z - reach
				|| originZ > z + reach)
				continue;
			float[] list = entry.getValue();
			for (int i = 0; i + SectionMesh.LIGHT_FLOATS <= list.length; i += SectionMesh.LIGHT_FLOATS)
				visitor.accept(originX + list[i], originY + list[i + 1], originZ + list[i + 2], list[i + 3], list[i + 4], list[i + 5], list[i + 6]);
		}
	}

	/** Told of each section whose solid mesh can bend the picture. */
	@FunctionalInterface
	public interface BendingVisitor {
		/** @param marks as terrain.Bending.marks gives them, in the section's own blocks; not to be changed */
		void accept(long section, float[] marks);
	}

	/** Visits every section whose solid mesh has quads that can bend the picture (terrain.Bending): few, or none. */
	public void forEachBending(BendingVisitor visitor) {
		for (var entry : bending.long2ObjectEntrySet())
			visitor.accept(entry.getLongKey(), entry.getValue());
	}

	/** Told as sections' solid meshes come and go, so a list of them can be kept without going through them all. */
	public interface OpaqueListener {
		/**
		 * A section has a solid mesh, new or replacing its old one.
		 *
		 * @param shape a hash of what its shadow depends on (shapeOf): the same as the mesh it replaces when only its light changed
		 */
		void stored(long section, GeometryArena.Range range, int vertices, long shape);

		/** A section's solid mesh is gone. */
		void released(long section);

		/** A section has blended quads and no solid ones (a roof of stained glass); and it is gone again. */
		default void storedBlendedOnly(long section) {}

		default void releasedBlendedOnly(long section) {}
	}

	private OpaqueListener opaqueListener;

	/** Sets who is told of solid meshes coming and going. Meshes already stored are not announced. */
	public void setOpaqueListener(OpaqueListener listener) {
		opaqueListener = listener;
	}

	/** Told of each stored mesh of one pass. */
	@FunctionalInterface
	public interface MeshVisitor {
		void accept(long section, GeometryArena.Range range, int vertices);
	}

	/**
	 * A section's blended quads as meshed, {@link #blendedVertices} vertices of them and then their records
	 * (mesh.TerrainVertex); null if it has none. Not to be changed.
	 */
	public ByteBuffer blendedQuads(long section) {
		Stored entry = stored.get(section);
		return entry == null ? null : entry.translucentQuads;
	}

	public int blendedVertices(long section) {
		Stored entry = stored.get(section);
		return entry == null || entry.translucentQuads == null ? 0 : entry.translucentVertices;
	}

	/**
	 * How many of a section's solid mesh's vertices, from its first, are of quads with no holes in them; the rest, to the
	 * end of the mesh, have holes (mesh.SectionMesh.opaqueSolidVertices). 0 for a section with no solid mesh.
	 */
	public int opaqueSolidVertices(long section) {
		Stored entry = stored.get(section);
		return entry == null || entry.opaque == null ? 0 : entry.opaqueSolidVertices;
	}

	/**
	 * How many of a section's solid mesh's vertices, from its first, are of quads no fragment of which the G-buffer's
	 * shader may throw away (mesh.SectionMesh.opaquePlainVertices); the rest, to the end of the mesh, are drawn with the
	 * shader that may. 0 for a section with no solid mesh.
	 */
	public int opaquePlainVertices(long section) {
		Stored entry = stored.get(section);
		return entry == null || entry.opaque == null ? 0 : entry.opaquePlainVertices;
	}

	/**
	 * Where the groups of a section's solid quads by the way they face end (mesh.QuadGroups.ends); null for a section with
	 * no solid mesh. Not to be changed.
	 */
	public int[] opaqueGroupEnds(long section) {
		Stored entry = stored.get(section);
		return entry == null || entry.opaque == null ? null : entry.opaqueGroupEnds;
	}

	/**
	 * Sets where the buffers that hold solid meshes come from, null for the device's own, and moves the meshes already
	 * held into buffers from there (GeometryArena.setSource). Blended meshes stay in the device's own buffers: they are
	 * put in a new order as the camera moves, and are not read where they lie by anything else.
	 */
	public void setMeshBufferSource(GeometryArena.BufferSource source) {
		arena.setSource(source);
	}

	public void forEachOpaque(MeshVisitor visitor) {
		for (var entry : stored.long2ObjectEntrySet())
			if (entry.getValue().opaque != null)
				visitor.accept(entry.getLongKey(), entry.getValue().opaque, entry.getValue().opaqueVertices);
	}

	public void forEachTranslucent(MeshVisitor visitor) {
		for (var entry : blended.long2ObjectEntrySet())
			visitor.accept(entry.getLongKey(), entry.getValue().translucent, entry.getValue().translucentVertices);
	}

	/**
	 * Each stored blended mesh in a region of {@link #BLENDED_REGION_SIDE} sections a side that the test says may hold one
	 * wanted, given the section coordinates of the region's lowest corner; those of the other regions are not looked at.
	 */
	public void forEachTranslucentIn(SectionRegions.RegionTest regions, MeshVisitor visitor) {
		blendedRegions.forEachIn(regions, (section, mesh) -> visitor.accept(section, mesh.translucent, mesh.translucentVertices));
	}

	/** Sections a side of the regions forEachTranslucentIn tests. */
	public static final int BLENDED_REGION_SIDE = SectionRegions.SIDE;

	/** The GPU buffer that solid mesh ranges with this block number are in. */
	public GpuBuffer meshBuffer(int block) {
		return arena.buffer(new GeometryArena.Range(block, 0, 0));
	}

	/** The records (mesh.TerrainVertex) of the quads in {@link #meshBuffer}, where the vertex shaders read them. */
	public GpuBuffer meshRecords(int block) {
		return arena.records(new GeometryArena.Range(block, 0, 0));
	}

	/**
	 * On OpenGL 4.1, the slot in the section table of each quad's section in {@link #meshBuffer}, a 32-bit number a quad,
	 * as TerrainRenderer writes them when a section is stored (GeometryArena.tags); null on any other device.
	 */
	public GpuBuffer meshSlots(int block) {
		return arena.tags(new GeometryArena.Range(block, 0, 0));
	}

	/** The GPU buffer that blended mesh ranges with this block number are in. */
	public GpuBuffer blendedMeshBuffer(int block) {
		return blendedArena.buffer(new GeometryArena.Range(block, 0, 0));
	}

	/** The records of the quads in {@link #blendedMeshBuffer}. */
	public GpuBuffer blendedMeshRecords(int block) {
		return blendedArena.records(new GeometryArena.Range(block, 0, 0));
	}

	private long distanceSquared(long section) {
		long dx = SectionKey.x(section) - cameraX, dy = SectionKey.y(section) - cameraY, dz = SectionKey.z(section) - cameraZ;
		return dx * dx + dy * dy + dz * dz;
	}

	/** One frame's work: take in finished meshes, then start new ones. */
	public void frame() {
		uploads.beginFrame();
		streamingStart = System.nanoTime();
		upload();
		resortTranslucent();
		schedule();
		uploads.endFrame();
	}

	private void upload() {
		Finished next;
		while ((next = finished.poll()) != null)
			awaitingUpload.addLast(next);
		while (!awaitingUpload.isEmpty()) {
			Finished result = awaitingUpload.peekFirst();
			// the section went away while its mesh was being built (perhaps with its whole world); or it was copied again
			// after this mesh's copy was taken, and that later mesh is on its way or already here. Two jobs for one section
			// can finish in either order, and the older must never land on top of the newer.
			if (!versions.containsKey(result.section) || result.ticket != scheduled.get(result.section)) {
				awaitingUpload.pollFirst();
				inFlight.decrementAndGet();
				MeshMemory.free(result.mesh.opaque());
				MeshMemory.free(result.mesh.translucent());
				continue;
			}
			if (!store(result))
				break;
			awaitingUpload.pollFirst();
			inFlight.decrementAndGet();
			// at least one a frame, then within the budget; the rest wait for the next frame
			if (System.nanoTime() - streamingStart > STREAMING_BUDGET_NANOS)
				break;
		}
	}

	/** @return false when the upload ring is full for this frame, having changed nothing */
	private boolean store(Finished result) {
		SectionMesh mesh = result.mesh;
		long bytes = (long) (TerrainVertex.quads(mesh.opaque()) + TerrainVertex.quads(mesh.translucent())) * TerrainVertex.MESH_QUAD_BYTES;
		// (half the ring: an upload that does not fit before the ring's end costs the skipped tail as well as itself, and
		// one larger than half could be refused for ever, with every mesh behind it)
		if (bytes > uploads.capacity() / 2) {
			if (!oversizeLogged) {
				oversizeLogged = true;
				LOGGER.warn("A section's mesh is {} MB, more than can be uploaded at once; it is left out. Logged once.", bytes >> 20);
			}
			release(result.section);
			MeshMemory.free(mesh.opaque());
			MeshMemory.free(mesh.translucent());
			return true;
		}
		GeometryArena.Range opaque = null, translucent = null;
		if (mesh.opaque() != null) {
			int quads = TerrainVertex.quads(mesh.opaque());
			opaque = arena.allocate((long) quads * TerrainVertex.QUAD_VERTEX_BYTES);
			if (!uploads.uploadMesh(mesh.opaque(), quads, arena, opaque)) {
				arena.free(opaque);
				return false;
			}
		}
		float[] centres = null;
		if (mesh.translucent() != null) {
			int quads = TerrainVertex.quads(mesh.translucent());
			translucent = blendedArena.allocate((long) quads * TerrainVertex.QUAD_VERTEX_BYTES);
			// blended quads must be drawn farthest first, so they go up already in order for where the camera is now
			centres = result.centres;
			ByteBuffer sorted = sortedFarthestFirst(result.section, mesh.translucent(), centres);
			if (!uploads.uploadMesh(sorted, quads, blendedArena, translucent)) {
				// the opaque half's copy is already issued into a range that is now given back: harmless, nothing reads it
				blendedArena.free(translucent);
				if (opaque != null)
					arena.free(opaque);
				return false;
			}
		}
		// (a section meshed again with the lights it had, as each of the 27 round a changed block is, is no change to
		// the lights: the version stays, and nothing that follows it walks or sorts them again)
		float[] lightsBefore = lights.get(result.section);
		int versionBefore = lightsVersion;
		release(result.section);
		if (mesh.lights() != null) {
			lights.put(result.section, mesh.lights());
			lightsVersion++;
		}
		if (java.util.Arrays.equals(lightsBefore, mesh.lights()))
			lightsVersion = versionBefore;
		float[] marks = opaque == null ? null : result.marks;
		if (marks != null)
			bending.put(result.section, marks);
		if (opaque != null || translucent != null) {
			Stored entry = new Stored(opaque, mesh.opaqueVertices(), translucent, mesh.translucentVertices(), mesh.translucent(), centres);
			entry.opaqueSolidVertices = result.solidVertices;
			entry.opaquePlainVertices = result.plainVertices;
			entry.opaqueGroupEnds = result.groupEnds;
			entry.sortedX = cameraBlockX;
			entry.sortedY = cameraBlockY;
			entry.sortedZ = cameraBlockZ;
			entry.levelTops = result.levelTops;
			stored.put(result.section, entry);
			if (translucent != null) {
				blended.put(result.section, entry);
				blendedRegions.put(result.section, entry);
			}
			if (opaque != null && opaqueListener != null)
				opaqueListener.stored(result.section, opaque, mesh.opaqueVertices(), result.shape);
			if (opaque == null && opaqueListener != null)
				opaqueListener.storedBlendedOnly(result.section);
			storedVertices += mesh.opaqueVertices() + mesh.translucentVertices();
		}
		meshedTotal++;
		meshMillisSmoothed += (mesh.nanos() / 1.0e6 - meshMillisSmoothed) * 0.05;
		// the opaque mesh is in the upload ring now and nothing keeps it: its memory goes back at once, not when the
		// collector gets to it (review TR11). The blended mesh is kept, for sorting again as the camera moves.
		MeshMemory.free(mesh.opaque());
		return true;
	}

	/** The centre of each quad of a mesh, in the section's own coordinates. */
	private static float[] quadCentres(ByteBuffer quads) {
		int count = TerrainVertex.quads(quads);
		float[] centres = new float[count * 3];
		for (int quad = 0; quad < count; quad++)
			for (int axis = 0; axis < 3; axis++) {
				float sum = 0;
				for (int corner = 0; corner < 4; corner++)
					sum += TerrainVertex.unpackPosition(quads.getShort((quad * 4 + corner) * TerrainVertex.BYTES + axis * 2));
				centres[quad * 3 + axis] = sum / 4;
			}
		return centres;
	}

	/**
	 * Whether a section's translucent quads are all level tops of one height, as the still surface of a lake or the sea
	 * is: every corner at the same height, every quad a square of one block on the grid of blocks, and no two facing the
	 * same way on one square. Such quads cannot cover one pixel twice: those on different squares meet only along edges,
	 * which the rasteriser gives to one or the other, and of the two on one square (vanilla gives a level top its back face
	 * as well, for being seen from below) one faces away and is dropped, as every blended draw drops back faces. So the
	 * order they are drawn in changes nothing, and the order made when the mesh was stored stands wherever the camera goes
	 * (review TR4: they were sorted again like any other). Worked out by the worker that meshed them.
	 */
	static boolean levelTopsOnly(ByteBuffer quads) {
		int count = TerrainVertex.quads(quads);
		if (count == 0)
			return false;
		int sides = Math.round(TerrainVertex.POSITION_MAX - TerrainVertex.POSITION_MIN);
		boolean[] taken = new boolean[sides * sides * 2];
		short height = quads.getShort(2);
		int[] x = new int[4], z = new int[4];
		for (int quad = 0; quad < count; quad++) {
			int minX = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, minZ = Integer.MAX_VALUE, maxZ = Integer.MIN_VALUE;
			for (int corner = 0; corner < 4; corner++) {
				int at = (quad * 4 + corner) * TerrainVertex.BYTES;
				if (quads.getShort(at + 2) != height)
					return false;
				x[corner] = quads.getShort(at) & 0xFFFF;
				z[corner] = quads.getShort(at + 4) & 0xFFFF;
				minX = Math.min(minX, x[corner]);
				maxX = Math.max(maxX, x[corner]);
				minZ = Math.min(minZ, z[corner]);
				maxZ = Math.max(maxZ, z[corner]);
			}
			// a square of one block on the grid: its least corner on a whole block, its greatest on the next
			int cellX = Math.round(TerrainVertex.unpackPosition((short) minX)), cellZ = Math.round(TerrainVertex.unpackPosition((short) minZ));
			if ((TerrainVertex.packPosition(cellX) & 0xFFFF) != minX || (TerrainVertex.packPosition(cellX + 1) & 0xFFFF) != maxX
				|| (TerrainVertex.packPosition(cellZ) & 0xFFFF) != minZ || (TerrainVertex.packPosition(cellZ + 1) & 0xFFFF) != maxZ)
				return false;
			// with its four corners the square's four (none twice, none between)
			int seen = 0;
			for (int corner = 0; corner < 4; corner++) {
				if ((x[corner] != minX && x[corner] != maxX) || (z[corner] != minZ && z[corner] != maxZ))
					return false;
				seen |= 1 << ((x[corner] == maxX ? 1 : 0) | (z[corner] == maxZ ? 2 : 0));
			}
			if (seen != 0xF)
				return false;
			// which way it faces, by its winding; the same way twice on one square is two quads over the same pixels
			long turn = (long) (z[1] - z[0]) * (x[2] - x[0]) - (long) (x[1] - x[0]) * (z[2] - z[0]);
			int at = ((cellX - Math.round(TerrainVertex.POSITION_MIN)) * sides + cellZ - Math.round(TerrainVertex.POSITION_MIN)) * 2 + (turn > 0 ? 1 : 0);
			if (cellX < TerrainVertex.POSITION_MIN || cellZ < TerrainVertex.POSITION_MIN || cellX + 1 > TerrainVertex.POSITION_MAX || cellZ + 1 > TerrainVertex.POSITION_MAX
				|| taken[at])
				return false;
			taken[at] = true;
		}
		return true;
	}

	/**
	 * A section's translucent quads in the order they must be drawn for where the camera is: farthest first, so nearer
	 * ones blend over those behind them, each with its record, laid out as the mesh is (mesh.TerrainVertex). The result is
	 * in a buffer reused by the next call.
	 */
	private ByteBuffer sortedFarthestFirst(long section, ByteBuffer quads, float[] centres) {
		int count = centres.length / 3;
		if (sortKeys.length < count)
			sortKeys = new long[count];
		if (sortScratch.capacity() < quads.capacity())
			sortScratch = ByteBuffer.allocateDirect(quads.capacity()).order(ByteOrder.nativeOrder());
		float x = (float) (cameraBlockX - SectionKey.x(section) * 16.0), y = (float) (cameraBlockY - SectionKey.y(section) * 16.0),
			z = (float) (cameraBlockZ - SectionKey.z(section) * 16.0);
		for (int quad = 0; quad < count; quad++) {
			float dx = centres[quad * 3] - x, dy = centres[quad * 3 + 1] - y, dz = centres[quad * 3 + 2] - z;
			// a distance is never negative, so its bits sort as it does; the quad's index rides along below them
			sortKeys[quad] = (long) Float.floatToRawIntBits(dx * dx + dy * dy + dz * dz) << 32 | quad;
		}
		java.util.Arrays.sort(sortKeys, 0, count);
		for (int place = 0; place < count; place++)
			TerrainVertex.copyQuad(quads, count, (int) sortKeys[count - 1 - place], sortScratch, count, place);
		return sortScratch;
	}

	/**
	 * Puts translucent quads back in order in the sections nearest the camera, once it has moved far enough since each
	 * was last sorted. Bounded per frame; the rest follow in later frames.
	 */
	private void resortTranslucent() {
		// with the camera where it was when everything due was last dealt with, nothing can have become due
		if (resortsSettled && cameraBlockX == resortScanX && cameraBlockY == resortScanY && cameraBlockZ == resortScanZ)
			return;
		long[] due = resortDue, dueDistance = resortDueDistance;
		int found = 0;
		for (var entry : blended.long2ObjectEntrySet()) {
			Stored mesh = entry.getValue();
			// (one quad, or level tops only, keeps its order wherever the camera goes)
			if (mesh.translucentVertices <= 4 || mesh.levelTops)
				continue;
			double dx = cameraBlockX - mesh.sortedX, dy = cameraBlockY - mesh.sortedY, dz = cameraBlockZ - mesh.sortedZ;
			double moved = dx * dx + dy * dy + dz * dz;
			if (moved < RESORT_DISTANCE * RESORT_DISTANCE)
				continue;
			long distance = distanceSquared(entry.getLongKey());
			// the farther off a section is, the farther the camera must travel before the order of its quads can change:
			// a sixteenth of the distance to it (which is counted here in sections of sixteen blocks), and never less than
			// the block that serves near by
			if (moved < distance)
				continue;
			if (found == due.length && distance >= dueDistance[found - 1])
				continue;
			int at = found < due.length ? found++ : found - 1;
			while (at > 0 && dueDistance[at - 1] > distance) {
				due[at] = due[at - 1];
				dueDistance[at] = dueDistance[at - 1];
				at--;
			}
			due[at] = entry.getLongKey();
			dueDistance[at] = distance;
		}
		resortScanX = cameraBlockX;
		resortScanY = cameraBlockY;
		resortScanZ = cameraBlockZ;
		// settled only when this frame can deal with all that was found; a full list may have left others out
		resortsSettled = found < due.length;
		for (int i = 0; i < found; i++) {
			Stored mesh = stored.get(due[i]);
			ByteBuffer sorted = sortedFarthestFirst(due[i], mesh.translucentQuads, mesh.translucentCentres);
			if (!uploads.uploadMesh(sorted, mesh.translucentVertices / 4, blendedArena, mesh.translucent)) {
				resortsSettled = false;
				return;
			}
			mesh.sortedX = cameraBlockX;
			mesh.sortedY = cameraBlockY;
			mesh.sortedZ = cameraBlockZ;
			resortsTotal++;
		}
	}

	/** How many times a section's translucent quads have been re-sorted since the engine switched on. */
	public long translucentResorts() {
		return resortsTotal;
	}

	private void release(long section) {
		if (lights.remove(section) != null)
			lightsVersion++;
		bending.remove(section);
		Stored old = stored.remove(section);
		if (old == null)
			return;
		blended.remove(section);
		blendedRegions.remove(section);
		if (old.opaque != null) {
			arena.free(old.opaque);
			if (opaqueListener != null)
				opaqueListener.released(section);
		}
		if (old.translucent != null)
			blendedArena.free(old.translucent);
		if (old.opaque == null && opaqueListener != null)
			opaqueListener.releasedBlendedOnly(section);
		storedVertices -= old.opaqueVertices + old.translucentVertices;
	}

	private void schedule() {
		int room = workerCount * IN_FLIGHT_PER_WORKER - inFlight.get();
		if (room <= 0 || dirty.isEmpty())
			return;
		long[] nearest = dirty.nearest(Math.min(CANDIDATES, Math.max(room, 8)), cameraX, cameraY, cameraZ);
		long now = System.nanoTime();
		long deadline = Math.max(streamingStart + STREAMING_BUDGET_NANOS, now + SNAPSHOT_FLOOR_NANOS);
		source.beginBatch();
		try {
			scheduleEach(nearest, room, deadline);
		} finally {
			source.endBatch();
		}
	}

	private void scheduleEach(long[] nearest, int room, long deadline) {
		for (long section : nearest) {
			if (room <= 0 || System.nanoTime() > deadline)
				break;
			Source.Snapshot snapshot = source.snapshot(section);
			dirty.remove(section);
			if (snapshot.state() == Source.State.WAITING) {
				blocked.add(section);
				continue;
			}
			if (snapshot.state() == Source.State.EMPTY) {
				release(section);
				// A job already running for this section still has the old ticket; without a new one it could store after
				// the section became all air (TR1).
				scheduled.put(section, ++tickets);
				continue;
			}
			int ticket = ++tickets;
			scheduled.put(section, ticket);
			Supplier<SectionMesh> job = snapshot.job();
			inFlight.incrementAndGet();
			room--;
			workers.execute(() -> {
				Finished done;
				try {
					done = Finished.of(section, ticket, job.get());
				} catch (RuntimeException | Error e) {
					LOGGER.error("Meshing a section failed; it is left empty", e);
					done = Finished.of(section, ticket, new SectionMesh(null, null, 0));
				}
				finished.add(done);
			});
		}
	}

	/**
	 * Whether every section that can be drawn is drawn as it is now: none out of date waiting its turn, none being built,
	 * none built and waiting to be sent (a mesh counts as being built until it is sent or thrown away). What another mod
	 * asks the game before it takes a picture (E7), answered for the engine's terrain (review TR14).
	 * <p>
	 * Two figures that look like the answer are not. {@code stats().waiting() == 0} counts the sections waiting for a
	 * neighbouring chunk too, and at the edge of what is loaded some wait for neighbours that never come, so it would
	 * hold an export for ever; those are left out here, as the game's own rule leaves out what it cannot build. And
	 * Engine.terrainSettled latches after the first quiet second and never goes back, so it would say all is drawn while
	 * a newly loaded area is still being meshed.
	 */
	public boolean allDrawn() {
		return dirty.isEmpty() && inFlight.get() == 0;
	}

	/** How many sections have something drawn (a solid mesh, a blended one, or both): the count of what is drawn, in view or not. */
	public int drawnSections() {
		return stored.size();
	}

	/** Figures for the overlay and for tests. */
	public Stats stats() {
		return new Stats(versions.size(), stored.size(), dirty.size() + blocked.size(), inFlight.get(), storedVertices, arena.usedBytes() + blendedArena.usedBytes(),
			arena.capacityBytes() + blendedArena.capacityBytes(), arena.blockCount() + blendedArena.blockCount(), meshedTotal, meshMillisSmoothed, uploads.bytesLastFrame(), workerCount);
	}

	/**
	 * @param known            sections the world has announced
	 * @param meshed           sections with a mesh on the GPU (empty sections have none)
	 * @param waiting          sections whose mesh is out of date and not yet being rebuilt
	 * @param building         meshes being built or waiting to be uploaded
	 * @param vertices         vertices stored
	 * @param meshBytes        bytes of mesh stored
	 * @param arenaBytes       bytes of buffer held for meshes
	 * @param arenaBlocks      buffers held for meshes
	 * @param meshesBuilt      meshes built since the engine switched on
	 * @param meshMillis       how long one mesh takes to build, smoothed
	 * @param uploadBytes      bytes uploaded in the last frame
	 * @param workers          meshing threads
	 */
	public record Stats(int known, int meshed, int waiting, int building, long vertices, long meshBytes, long arenaBytes, int arenaBlocks,
		long meshesBuilt, double meshMillis, long uploadBytes, int workers) {}

	/** Whether a section the world announced has a mesh, or was found to have nothing to draw. */
	public Optional<Boolean> hasMesh(long section) {
		if (!versions.containsKey(section))
			return Optional.empty();
		return Optional.of(stored.containsKey(section));
	}

	@Override
	public void close() {
		workers.shutdownNow();
		try {
			workers.awaitTermination(2, TimeUnit.SECONDS);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
		finished.clear();
		awaitingUpload.clear();
		stored.clear();
		blended.clear();
		blendedRegions.clear();
		bending.clear();
		arena.close();
		blendedArena.close();
		uploads.close();
	}
}
