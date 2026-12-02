package com.comedymonkey.aetheris.far.render;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import org.joml.FrustumIntersection;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.comedymonkey.aetheris.far.FarTile;
import com.comedymonkey.aetheris.far.FarTileKey;
import com.comedymonkey.aetheris.far.FarTileSource;
import com.comedymonkey.aetheris.gfx.api.BufferBinding;
import com.comedymonkey.aetheris.gfx.api.BufferDesc;
import com.comedymonkey.aetheris.gfx.api.BufferUsage;
import com.comedymonkey.aetheris.gfx.api.DrawState;
import com.comedymonkey.aetheris.gfx.api.FramebufferDesc;
import com.comedymonkey.aetheris.gfx.api.GfxDevice;
import com.comedymonkey.aetheris.gfx.api.GpuBuffer;
import com.comedymonkey.aetheris.gfx.api.GpuFramebuffer;
import com.comedymonkey.aetheris.gfx.api.GpuProgram;
import com.comedymonkey.aetheris.gfx.api.GpuTexture;
import com.comedymonkey.aetheris.gfx.api.GpuVertexLayout;
import com.comedymonkey.aetheris.gfx.api.ProgramDesc;
import com.comedymonkey.aetheris.gfx.api.TextureDesc;
import com.comedymonkey.aetheris.gfx.api.TextureFormat;
import com.comedymonkey.aetheris.gfx.api.VertexLayoutDesc;
import com.comedymonkey.aetheris.memory.MemoryCategory;
import com.comedymonkey.aetheris.shader.GlslPreprocessor;
import com.comedymonkey.aetheris.terrain.GeometryArena;
import com.comedymonkey.aetheris.terrain.UploadRing;

/**
 * Draws the world beyond the game's loaded chunks, from the tiles a {@link FarTileSource} hands out
 * (docs/architecture/14-own-far-terrain.md, docs/phases/05-own-far-terrain-rendering.md).
 * <p>
 * <b>Patches and levels.</b> The ground is drawn in patches of four tiles by four, each patch one mesh
 * ({@link FarMesher}). Round the camera the patches are of level 0 (a column a block); beyond a first distance of level
 * 1 (two blocks), and so on, each level reaching twice as far as the one before. See {@link FarRings}. Where two levels
 * meet, both are drawn through a band of distance and the shader dissolves one into the other pixel by pixel
 * (far/terrain.frag): there is no edge between them to crack and nothing changes at once. A patch whose tiles have not
 * all arrived has the patch of the next coarser level asked for under it, which is drawn wherever the finer one has no
 * ground; so the picture fills in from coarse to fine and is never holed where anything is known.
 * <p>
 * <b>The join with the game's own terrain.</b> The renderer is told which chunks the game's terrain is drawn for
 * ({@link #nearChunk}); far terrain is left out of exactly those chunks, in the shader. A chunk the game has not built
 * yet is still drawn from far terrain.
 * <p>
 * <b>Threads.</b> Tiles are asked for and patches meshed on a pool of worker threads, nearest first within a level,
 * a bounded number at a time; work for a patch the camera has left is dropped when its turn comes. The render thread
 * only chooses patches, copies finished meshes to the GPU within a budget of bytes and time a frame, and draws. Every
 * patch has its own range of a shared buffer, so moving sends only the patches that are new.
 * <p>
 * <b>Shadows.</b> See {@link #updateShadow}.
 * <p>
 * Apart from what the workers do, everything here is for the render thread.
 */
public final class FarTerrainRenderer implements AutoCloseable {
	private static final Logger LOGGER = LoggerFactory.getLogger("Aetheris");
	private static final int COMMAND_BYTES = 20, PATCH_BYTES = 48;
	/** Where curtains end: the bottom of all that far terrain can hold, 4,095 blocks down. */
	private static final int CURTAIN_FOOT = -FarTile.Y_BIAS;
	/** A patch fades in over this long when there is coarser ground under it to fade in over. */
	private static final long FADE_NANOS = 400_000_000L;
	/** A patch no longer wanted is kept this long, in case the camera turns back. */
	private static final long KEEP_NANOS = 2_000_000_000L;
	/**
	 * How many chunks of the game's own terrain must lie round a level-0 patch on every side, beyond its own, for it not to
	 * be wanted (review FAR11): two patches' worth. Such a patch is wholly hidden, so it is not drawn and not in the rays'
	 * world, but it was asked for, meshed, held, and meshed again whenever a chunk under it changed. The patch one level
	 * coarser under it is held in its place, not drawn (Patch.standby), to be drawn the frame the game's terrain over it
	 * goes; the margin keeps the finer patches near the edge of the game's terrain, where its chunks come and go.
	 */
	private static final int DEEP_CHUNKS = 2 * (FarMesher.COLUMNS >> 4);
	/** {@code -Daetheris.farKeepCovered=true} keeps every level-0 patch under the game's terrain, as before FAR11, to compare. */
	private static final boolean KEEP_COVERED = Boolean.getBoolean("aetheris.farKeepCovered");
	/**
	 * A patch that has something drawn already waits this long after the last of its tiles changed before it is meshed
	 * again, so that tiles arriving one after another (36 make a patch; rough, then generated, then seen; the coarser
	 * levels rebuilt as their children come) make one new mesh, one upload and one ray structure and not one each (review
	 * FAR14). A patch with nothing drawn is meshed at once.
	 */
	private static final long SETTLE_NANOS = 300_000_000L;
	/** However often its tiles keep changing, a drawn patch waits no longer than this. */
	private static final long MOST_SETTLE_NANOS = 2_000_000_000L;
	/** The most bytes of mesh sent to the GPU in one frame, and the longest the sending may take. */
	private static final int UPLOAD_BYTES = 3 << 19;
	private static final long UPLOAD_NANOS = 400_000L;
	/** A chunk of the game's terrain counts as drawn this long after its first section arrived: the rest of it follows at once. */
	private static final long COVER_NANOS = 300_000_000L;
	/** The cover's bits: 128 chunks by 128. */
	private static final int COVER_CHUNKS = 128;
	/** The far shadow map's width and height in texels. */
	private static final int SHADOW_SIZE = 4096;
	/** The most triangles drawn into the far shadow map in one frame. */
	private static final int SHADOW_TRIANGLES = 700_000;
	/** The sun must have moved this far (as the difference of unit vectors) before the far shadow map is drawn again. */
	private static final float SHADOW_SUN_MOVED = 0.0025f;

	private static final class Patch {
		final int level, x, z;
		final long key;
		/** Read by the workers: the patch has been dropped, and work for it is to be thrown away. */
		volatile boolean cancelled;
		/** Wanted for its own ring; wanted at all (for its ring, or to lie under a finer patch that is not whole yet). */
		boolean ring, wanted;
		/**
		 * Wanted only to stand in for finer patches let go of under the game's own terrain (DEEP_CHUNKS): meshed and held,
		 * but not drawn and not in the rays' world (drawable) until the game's terrain over it goes and it is wanted otherwise.
		 */
		boolean standby;
		boolean dirty = true, inFlight, meshed;
		int version;
		/** The version its drawn mesh was made from: quads for the tracer made from an older one are not given (review FAR4). */
		int drawnVersion;
		/** When it was first marked dirty since it was last handed out, and when a tile of it last changed (FAR14). */
		long dirtySince, lastChange;
		GeometryArena.Range range;
		int quads, minY, maxY, tileMask;
		/** The highest block its curtains reach (FarFaces.curtainTop). */
		int curtainTop;
		/** Where each plane of each face begins among its quads (FarFaces.table), so that what is turned away is not sent. */
		int[] faceLines;
		// this frame, as it is drawn into the G-buffer (choose): which faces, how near, whether it can leave nothing out; and
		// its numbers for the shaders (fading)
		int seen;
		boolean whole;
		double nearestNow;
		float finerFrom, coarserFrom, arrived;
		long cells;
		int cellsArrived;
		/** Where each face's quads begin in the mesh (FarMesher.Mesh.faceStarts). */
		int[] faceStarts;
		/** The box of its quads that may be drawn as lava (FarQuads.hottest), null for none. */
		int[] hottest;
		// in the rays' world (setTracer): whether it is wanted there now, whether the tracer holds its quads, how it was last
		// said to be shown there (SunTracer.FAR_*, -1 for not yet), whether a job for its quads alone is out, whether it has
		// none the tracer would hold, and since when it has not been wanted there
		boolean rayWanted, inRays, rayAsked, rayEmpty;
		int rayHow = -1;
		long rayUnwantedNanos;
		long readyNanos, unwantedNanos;
		double distance;
		/**
		 * The patch one level coarser that lies under this one, and the four one level finer that lie over it (by
		 * {@link #quarter}), each while it is held, null while it is not. Kept as patches are made and let go of (patch,
		 * select), so that the frame's work asks a patch's neighbours in levels without a look-up in the map, each of which
		 * boxed a key (review FAR8).
		 */
		Patch parent;
		final Patch[] children = new Patch[4];

		Patch(int level, int x, int z) {
			this.level = level;
			this.x = x;
			this.z = z;
			this.key = key(level, x, z);
		}

		boolean whole() {
			return meshed && tileMask == 0xFFFF;
		}

		boolean drawable() {
			return wanted && !standby && range != null;
		}

		int blocks() {
			return FarMesher.COLUMNS << level;
		}

		/** Which of its parent's four children it is: 1 for the east half, 2 for the south. */
		int quarter() {
			return (x & 1) | (z & 1) << 1;
		}
	}

	/**
	 * A patch meshed on a worker: its mesh and the box of what may be lava; and, while far terrain is in the rays' world,
	 * its quads as the tracer holds them, made for the tracer of that number (rayLink). A job for those alone (rayOnly) has
	 * no mesh to draw.
	 */
	private record Result(Patch patch, int version, FarMesher.Mesh mesh, int[] hottest, int[] faceLines, int curtainTop, FarRayMesh.Mesh rays, int link, boolean rayOnly,
		long nanos) {}

	/** The commands and per-patch numbers of one pass, and the buffers they are sent in. */
	private final class DrawList implements AutoCloseable {
		final String name;
		GpuBuffer commands, patches;
		ByteBuffer commandBytes, patchBytes;
		int capacity, commandCapacity, commandCount;
		final List<Patch> chosen = new ArrayList<>();
		/** The draw calls: first command, how many, which group of the arena's buffers, and 1 to draw with the shader that leaves nothing out. */
		final List<int[]> calls = new ArrayList<>();

		DrawList(String name) {
			this.name = name;
		}

		/**
		 * Makes the buffers hold this many patches and commands. The first call always makes them, whatever it asks for (a
		 * frame with nothing in view writes the list's header all the same).
		 */
		void reserve(int count, int commandsWanted) {
			if (commands == null || count > capacity || commandsWanted > commandCapacity) {
				close();
				capacity = Math.max(count + 64, capacity * 2);
				commandCapacity = Math.max(commandsWanted + 256, commandCapacity * 2);
				commands = device.createBuffer(new BufferDesc("far terrain/" + name + " commands", (long) commandCapacity * COMMAND_BYTES, BufferUsage.DYNAMIC, MemoryCategory.FRAME));
				patches = device.createBuffer(new BufferDesc("far terrain/" + name + " patches", (long) capacity * PATCH_BYTES, BufferUsage.DYNAMIC, MemoryCategory.FRAME));
				commandBytes = ByteBuffer.allocateDirect(commandCapacity * COMMAND_BYTES).order(ByteOrder.nativeOrder());
				patchBytes = ByteBuffer.allocateDirect(capacity * PATCH_BYTES).order(ByteOrder.nativeOrder());
			}
		}

		@Override
		public void close() {
			if (commands != null) {
				commands.close();
				patches.close();
				commands = null;
			}
		}
	}

	private final GfxDevice device;
	/**
	 * The patches' shaders: the one that may leave fragments out, the one that cannot (FAR_WHOLE), both with the lean
	 * hand-over from the vertex shader to the fragment shader (docs/phases/15-far-terrain-culling-and-shader.md); the
	 * shadow map's.
	 */
	private final GpuProgram program, wholeProgram, shadowProgram;
	private final GpuVertexLayout layout;
	private final GeometryArena arena;
	// made when far terrain is first wanted: an engine that never draws far terrain holds none of this
	private UploadRing uploads;
	private GpuBuffer coverBuffer;
	/**
	 * For tests only: every face and every line of curtains sent, as the shadow map's are, so that what the view leaves
	 * out can be checked against all of it.
	 */
	boolean everyFaceForTests;
	private final DrawList viewList = new DrawList("view"), shadowList = new DrawList("shadow");
	private final ByteBuffer coverBytes = ByteBuffer.allocateDirect(COVER_CHUNKS * COVER_CHUNKS / 8).order(ByteOrder.nativeOrder());
	private final FrustumIntersection frustum = new FrustumIntersection();

	private final Map<Long, Patch> patches = new HashMap<>();
	private final ConcurrentLinkedQueue<Result> finished = new ConcurrentLinkedQueue<>();
	private final ArrayDeque<Result> waiting = new ArrayDeque<>();
	private final ConcurrentLinkedQueue<FarTileKey> changed = new ConcurrentLinkedQueue<>();
	private final List<Patch> candidates = new ArrayList<>();
	private ExecutorService workers;
	private int workerCount, inFlight;

	// what is wanted
	private FarTileSource source;
	private AutoCloseable listening;
	private boolean on;
	private int world, nearChunks;
	private FarRings rings = new FarRings(384, 96 * 16);
	private double cameraX, cameraY, cameraZ, selectedX = Double.NaN, selectedZ;
	private boolean selectAgain;
	private int frame;

	// the game's own terrain: how many sections of each chunk it has drawn, since when, and the chunk (as the map's key)
	private final Map<Long, long[]> nearChunksDrawn = new HashMap<>();
	/**
	 * The cover is brought up to date by what has changed since it last was (review FAR8): the chunks told of since
	 * (coverTouched, as the map's keys), and those newly arrived, oldest first, as each waits out COVER_NANOS
	 * (coverPending). It is worked out afresh from every chunk when the camera enters another chunk, when far terrain is
	 * first wanted, and when either list has grown past {@link #COVER_LISTED} (far terrain off: no frame brings it up to
	 * date), which coverAll asks for.
	 */
	private boolean coverAll = true;
	private long[] coverTouched = new long[256];
	private int coverTouchedCount;
	private final ArrayDeque<long[]> coverPending = new ArrayDeque<>();
	private final List<long[]> coverWaiting = new ArrayList<>();
	private static final int COVER_LISTED = 8192;
	/** The cover's bits, and a copy of them for telling whether working them out afresh changed any. */
	private final FarCover coverBits = new FarCover(), coverBefore = new FarCover();
	/** The coarser patches standing in for level-0 patches let go of under the game's terrain, as select finds them. */
	private final List<Patch> standing = new ArrayList<>();
	private int coverChunkX = Integer.MIN_VALUE, coverChunkZ;
	/** When the cover was last looked at, for the tests. */
	private long coverCheckedNanos;
	/** clearBlocks as it was last worked out, and from what. */
	private float clearKnown;
	private int clearCoverVersion = -1;
	private float clearCovers = Float.NaN;

	// far terrain in the rays' world (setTracer): the tracer it is given to, null for none; a number that goes up each time
	// that changes, so that quads made for one tracer are not given to the next; what the patches' place there was last
	// worked out from, the highest block of what is shown there, and how near the camera there is none (farCover)
	private com.comedymonkey.aetheris.terrain.SunTracer rays;
	private int rayLink, rayMeshVersion = -1, rayCoverVersion = -1, raySelectVersion = -1, rayLinkSeen = -1, coverVersion, selectVersion;
	private boolean raysHeldBack;
	private float rayTop = Float.NEGATIVE_INFINITY, rayClear;
	private final List<Patch> rayCandidates = new ArrayList<>();

	// for the overlay and the logs
	private int patchesDrawn, drawCalls, mostQuads, quadsHeld, patchesHeld, patchesWhole;
	private long trianglesDrawn, trianglesTurned, curtainsLeft, uploadedThisFrame, uploadedLastFrame, uploadedMost;
	private double uploadMillis, uploadMillisMost, meshMillis;
	private long meshed;
	private int meshVersion;

	// the far shadow map: see updateShadow
	private final GpuTexture[] shadowDepth = new GpuTexture[2];
	private final GpuFramebuffer[] shadowTarget = new GpuFramebuffer[2];
	/** Which of the two pictures is read; the other is the one being drawn. */
	private int shadowShown;
	private boolean shadowValid, shadowBuilding;
	private final ShadowView shown = new ShadowView(), building = new ShadowView();
	private int shadowNext;
	private long shadowBuilt, shadowBuilds;
	private final Matrix4f shadowMatrix = new Matrix4f(), buildMatrix = new Matrix4f();

	/** How the sun saw the world for one picture of the far shadow map. */
	private static final class ShadowView {
		double centreX, centreY, centreZ;
		float lightX, lightY, lightZ, radius, depth;
		int meshVersion;

		void set(ShadowView other) {
			centreX = other.centreX;
			centreY = other.centreY;
			centreZ = other.centreZ;
			lightX = other.lightX;
			lightY = other.lightY;
			lightZ = other.lightZ;
			radius = other.radius;
			depth = other.depth;
			meshVersion = other.meshVersion;
		}
	}

	public FarTerrainRenderer(GfxDevice device, GlslPreprocessor.SourceLoader shaders) {
		this.device = device;
		this.program = device.createProgram(ProgramDesc.graphics("far/terrain", GlslPreprocessor.process("far/terrain.vert", shaders, Map.of()).source(),
			GlslPreprocessor.process("far/terrain.frag", shaders, Map.of()).source()));
		this.wholeProgram = device.createProgram(ProgramDesc.graphics("far/terrain, whole", GlslPreprocessor.process("far/terrain.vert", shaders, Map.of()).source(),
			GlslPreprocessor.process("far/terrain.frag", shaders, Map.of("FAR_WHOLE", "")).source()));
		this.shadowProgram = device.createProgram(ProgramDesc.graphics("far/shadow", GlslPreprocessor.process("far/shadow.vert", shaders, Map.of()).source(),
			GlslPreprocessor.process("far/shadow.frag", shaders, Map.of()).source()));
		// the shaders fetch quads by number; nothing comes to them as a vertex's own
		this.layout = device.createVertexLayout(new VertexLayoutDesc("far terrain quads", FarMesher.QUAD_BYTES, List.of()));
		this.arena = new GeometryArena(device, 32L << 20, FarMesher.QUAD_BYTES);
	}

	static long key(int level, int x, int z) {
		return (long) level << 56 | (x & 0xFFFFFFFL) << 28 | z & 0xFFFFFFFL;
	}

	/**
	 * What is wanted from now on.
	 *
	 * @param source       where tiles come from, or null for none
	 * @param world        a number that is different for a different world or dimension; everything held is dropped when it changes
	 * @param nearChunks   how far the game's own terrain reaches, in chunks
	 * @param reachChunks  how far out far terrain is drawn, in chunks
	 * @param detailBlocks how far from the camera columns are a block wide; each coarser level reaches twice as far
	 */
	public void want(FarTileSource source, boolean on, int world, int nearChunks, int reachChunks, int detailBlocks) {
		boolean wants = on && source != null && reachChunks > 0;
		if (source != this.source || world != this.world) {
			drop();
			stopListening();
			this.source = source;
			this.world = world;
			if (source != null)
				listening = source.onChanged(changed::add);
		}
		if (wants != this.on || reachChunks * 16 != rings.reach() || detailBlocks != rings.detail()) {
			rings = new FarRings(detailBlocks, reachChunks * 16);
			selectAgain = true;
		}
		this.on = wants;
		this.nearChunks = nearChunks;
		if (wants && workers == null) {
			uploads = new UploadRing(device, 12L << 20);
			coverBuffer = device.createBuffer(new BufferDesc("far terrain/cover", coverBytes.capacity(), BufferUsage.DYNAMIC, MemoryCategory.FRAME));
			coverAll = true;
			// the game, its own chunk meshing and the store all want processors too
			workerCount = Math.max(2, Math.min(8, Runtime.getRuntime().availableProcessors() / 3));
			AtomicInteger named = new AtomicInteger();
			workers = Executors.newFixedThreadPool(workerCount, task -> {
				Thread thread = new Thread(task, "Aetheris far terrain mesher " + named.incrementAndGet());
				thread.setDaemon(true);
				thread.setPriority(Thread.NORM_PRIORITY - 1);
				return thread;
			});
		}
	}

	private void stopListening() {
		if (listening == null)
			return;
		try {
			listening.close();
		} catch (Exception e) {
			LOGGER.warn("Far terrain: the source would not stop announcing changes", e);
		}
		listening = null;
	}

	/** Forgets every patch. */
	private void drop() {
		for (Patch patch : patches.values()) {
			patch.cancelled = true;
			if (patch.range != null)
				arena.free(patch.range);
			releaseRays(patch);
		}
		if (rays != null)
			rays.farCover(null, 0, 0, 0);
		patches.clear();
		viewList.chosen.clear();
		patchesDrawn = 0;
		waiting.clear();
		changed.clear();
		quadsHeld = 0;
		meshVersion++;
		shadowValid = shadowBuilding = false;
		selectAgain = true;
	}

	/**
	 * The game's own terrain has begun or stopped drawing a section of a chunk. Far terrain keeps out of a chunk while
	 * the game's terrain has any section of it.
	 *
	 * @param change 1 for a section stored, -1 for one released
	 */
	public void nearChunk(int chunkX, int chunkZ, int change) {
		// (a chunk left with no sections is forgotten only at the end of the frame: a section being replaced is released
		// and stored again within one, and the chunk must not count as newly arrived for that)
		long key = (long) chunkX << 32 | chunkZ & 0xFFFFFFFFL;
		long[] drawn = nearChunksDrawn.get(key);
		if (drawn == null) {
			drawn = new long[] {0, System.nanoTime(), key};
			nearChunksDrawn.put(key, drawn);
			if (!coverAll)
				coverPending.add(drawn);
		}
		drawn[0] += change;
		if (coverAll)
			return;
		if (coverTouchedCount == coverTouched.length)
			coverTouched = Arrays.copyOf(coverTouched, coverTouched.length * 2);
		coverTouched[coverTouchedCount++] = key;
		if (coverTouchedCount > COVER_LISTED || coverPending.size() > COVER_LISTED) {
			coverAll = true;
			coverTouchedCount = 0;
			coverPending.clear();
		}
	}

	/**
	 * A snapshot of work still in progress and resident mesh, for benchmarks ({@code waitfarsettled} in integration.DevRemote).
	 *
	 * @param meshInFlight   patch mesh jobs on worker threads
	 * @param patchesWaiting patches wanted but not meshed yet
	 * @param rayMeshes      patches waiting to be meshed only for the ray scene
	 * @param patchesHeld    patches kept for drawing
	 * @param quadsHeld      quads in the arenas
	 * @param arenaBytes     bytes used in the geometry arenas
	 */
	public record Settlement(boolean enabled, int meshInFlight, int patchesWaiting, int rayMeshes, int patchesHeld, long quadsHeld, long arenaBytes) {
		public int workPending() {
			return enabled ? meshInFlight + patchesWaiting + rayMeshes : 0;
		}

		public boolean sameResident(Settlement other) {
			return patchesHeld == other.patchesHeld && quadsHeld == other.quadsHeld && arenaBytes == other.arenaBytes;
		}
	}

	public Settlement settlement() {
		if (!on)
			return new Settlement(false, 0, 0, 0, 0, 0, 0);
		int waiting = 0;
		for (Patch patch : patches.values()) {
			if (patch.wanted && (patch.dirty || patch.inFlight))
				waiting++;
		}
		return new Settlement(true, inFlight, waiting, rayCandidates.size(), patchesHeld, quadsHeld, arena.usedBytes());
	}

	/** Whether there is far terrain to draw. */
	public boolean drawing() {
		return on && quadsHeld > 0;
	}

	public float reachBlocks() {
		return rings.reach();
	}

	/** Nearer the camera than this many blocks the shader asks, chunk by chunk, whether the game's terrain is drawn there. */
	public float coverBlocks() {
		return on ? Math.min(nearChunks + 3, COVER_CHUNKS / 2 - 2) * 16f : 0;
	}

	/** Where far terrain begins to thin out into the sky behind it. */
	public float dissolveBlocks() {
		return rings.reach() * 0.9f;
	}

	/** The width of the band in which two levels are both drawn, as a share of the distance it begins at. */
	public float bandShare() {
		return (float) FarRings.BAND;
	}

	/** The most quads in any one patch: how long the index buffer shared by all quads has to be. */
	public int mostQuads() {
		return mostQuads;
	}

	/**
	 * The frame's housekeeping: takes meshes the workers have finished, sends them to the GPU within the frame's
	 * allowance, chooses which patches are wanted now, and hands out work.
	 */
	public void frame(double cameraX, double cameraY, double cameraZ) {
		this.cameraX = cameraX;
		this.cameraY = cameraY;
		this.cameraZ = cameraZ;
		frame++;
		if (uploads == null)
			return;
		uploads.beginFrame();
		uploadedThisFrame = 0;
		if (on) {
			for (FarTileKey key; (key = changed.poll()) != null;)
				tileChanged(key);
			upload();
			double movedX = cameraX - selectedX, movedZ = cameraZ - selectedZ;
			if (selectAgain || Double.isNaN(selectedX) || movedX * movedX + movedZ * movedZ > 64 || frame % 32 == 0)
				select();
			schedule();
		} else if (!patches.isEmpty()) {
			drop();
		}
		// (a result for a patch since dropped still has to be counted off)
		if (!on)
			for (Result result; (result = finished.poll()) != null;)
				inFlight--;
		cover();
		if (on)
			updateRays();
		uploads.endFrame();
		uploadedLastFrame = uploadedThisFrame;
		uploadedMost = Math.max(uploadedMost, uploadedThisFrame);
	}

	/** A tile has new content: every patch that was meshed from it is meshed again. */
	private void tileChanged(FarTileKey tile) {
		int patchX = tile.x() >> 2, patchZ = tile.z() >> 2;
		// a tile on a patch's edge is also the ring round the patch beside it
		int fromX = (tile.x() & 3) == 0 ? patchX - 1 : patchX, toX = (tile.x() & 3) == 3 ? patchX + 1 : patchX;
		int fromZ = (tile.z() & 3) == 0 ? patchZ - 1 : patchZ, toZ = (tile.z() & 3) == 3 ? patchZ + 1 : patchZ;
		for (int z = fromZ; z <= toZ; z++)
			for (int x = fromX; x <= toX; x++) {
				Patch patch = patches.get(key(tile.level(), x, z));
				if (patch == null)
					continue;
				long now = System.nanoTime();
				patch.lastChange = now;
				if (!patch.dirty) {
					patch.dirty = true;
					patch.dirtySince = now;
					patch.version++;
				}
			}
	}

	/** Sends finished meshes to the GPU, as many as the frame's allowance of bytes and time lets through. */
	private void upload() {
		for (Result result; (result = finished.poll()) != null;) {
			inFlight--;
			// (a job for a patch's quads in the rays' world alone has nothing to draw: they are given at once)
			if (result.rayOnly) {
				result.patch.rayAsked = false;
				giveRays(result);
				continue;
			}
			result.patch.inFlight = false;
			if (result.mesh != null && !result.patch.cancelled)
				waiting.add(result);
		}
		if (waiting.isEmpty())
			return;
		long began = System.nanoTime();
		long sent = 0;
		while (!waiting.isEmpty()) {
			Result result = waiting.peekFirst();
			Patch patch = result.patch;
			FarMesher.Mesh mesh = result.mesh;
			if (patch.cancelled) {
				waiting.pollFirst();
				continue;
			}
			int bytes = mesh.count() * FarMesher.QUAD_BYTES;
			// (always one, or a mesh larger than the allowance would never go)
			if (sent > 0 && (sent + bytes > UPLOAD_BYTES || System.nanoTime() - began > UPLOAD_NANOS))
				break;
			GeometryArena.Range range = null;
			if (bytes > 0) {
				range = arena.allocate(bytes);
				if (!uploads.upload(mesh.quads(), bytes, arena.buffer(range), range.offset())) {
					// the staging buffer is full until the GPU has caught up
					arena.free(range);
					break;
				}
			}
			waiting.pollFirst();
			if (patch.range != null)
				arena.free(patch.range);
			quadsHeld += mesh.count() - patch.quads;
			patch.range = range;
			patch.quads = mesh.count();
			patch.faceStarts = mesh.faceStarts();
			patch.hottest = result.hottest;
			patch.faceLines = result.faceLines;
			patch.curtainTop = result.curtainTop;
			patch.minY = mesh.minY();
			patch.maxY = mesh.maxY();
			patch.tileMask = mesh.tileMask();
			patch.drawnVersion = result.version;
			if (!patch.meshed)
				patch.readyNanos = System.nanoTime();
			patch.meshed = true;
			// (made without the rays' world, it is not known whether it has quads the tracer would hold)
			patch.rayEmpty = false;
			giveRays(result);
			mostQuads = Math.max(mostQuads, mesh.count());
			meshVersion++;
			sent += bytes;
			meshed++;
			meshMillis += (result.nanos / 1.0e6 - meshMillis) * 0.05;
			// a patch that has become whole may let the coarser one under it go
			selectAgain = true;
		}
		uploadedThisFrame = sent;
		double millis = (System.nanoTime() - began) / 1.0e6;
		uploadMillis += (millis - uploadMillis) * 0.1;
		uploadMillisMost = Math.max(uploadMillisMost, millis);
	}

	/** Chooses the patches wanted from where the camera is now, makes those that are new, and lets go of the rest. */
	private void select() {
		selectAgain = false;
		selectedX = cameraX;
		selectedZ = cameraZ;
		for (Patch patch : patches.values())
			patch.ring = patch.wanted = patch.standby = false;
		standing.clear();
		for (int level = 0; level <= rings.top(); level++) {
			int blocks = FarMesher.COLUMNS << level;
			double outer = rings.loadOuter(level);
			int fromX = (int) Math.floor((cameraX - outer) / blocks), toX = (int) Math.floor((cameraX + outer) / blocks);
			int fromZ = (int) Math.floor((cameraZ - outer) / blocks), toZ = (int) Math.floor((cameraZ + outer) / blocks);
			for (int z = fromZ; z <= toZ; z++)
				for (int x = fromX; x <= toX; x++) {
					if (!rings.wants(level, cameraX, cameraZ, (double) x * blocks, (double) z * blocks))
						continue;
					// (deep under the game's own terrain: not wanted, the coarser patch under it standing in: DEEP_CHUNKS)
					if (level == 0 && !KEEP_COVERED && deepUnder(x, z)) {
						standing.add(patch(1, x >> 1, z >> 1));
						continue;
					}
					Patch patch = patch(level, x, z);
					patch.ring = patch.wanted = true;
				}
		}
		// Under a patch that is not whole, the next coarser one, and under that if it is not whole either, and so on up.
		// (A copy, because patches are made while it is gone through.)
		List<Patch> rung = new ArrayList<>(patches.size());
		for (Patch patch : patches.values())
			if (patch.ring)
				rung.add(patch);
		for (Patch patch : rung)
			for (Patch under = patch; !under.whole() && under.level < rings.fallbackTop();) {
				under = patch(under.level + 1, under.x >> 1, under.z >> 1);
				if (under.wanted && !under.ring)
					break;
				under.wanted = true;
			}
		// (one wanted for its own ring, or under a finer patch not yet whole, is drawn as it would be: it stands in for nothing)
		for (Patch under : standing)
			if (!under.wanted)
				under.wanted = under.standby = true;
		long now = System.nanoTime();
		patchesHeld = 0;
		for (Iterator<Patch> each = patches.values().iterator(); each.hasNext();) {
			Patch patch = each.next();
			double size = patch.blocks();
			patch.distance = FarRings.nearest(cameraX, cameraZ, patch.x * size, patch.z * size, size);
			if (patch.wanted) {
				patch.unwantedNanos = 0;
				patchesHeld++;
				continue;
			}
			if (patch.unwantedNanos == 0)
				patch.unwantedNanos = now;
			if (now - patch.unwantedNanos < KEEP_NANOS)
				continue;
			patch.cancelled = true;
			if (patch.range != null) {
				arena.free(patch.range);
				quadsHeld -= patch.quads;
				meshVersion++;
			}
			releaseRays(patch);
			unlink(patch);
			each.remove();
		}
		selectVersion++;
	}

	private Patch patch(int level, int x, int z) {
		long key = key(level, x, z);
		Patch patch = patches.get(key);
		if (patch != null)
			return patch;
		patch = new Patch(level, x, z);
		patches.put(key, patch);
		// its neighbours in levels, those of them held, and it theirs
		Patch parent = patches.get(key(level + 1, x >> 1, z >> 1));
		if (parent != null) {
			patch.parent = parent;
			parent.children[patch.quarter()] = patch;
		}
		if (level > 0)
			for (int quarter = 0; quarter < 4; quarter++) {
				Patch child = patches.get(key(level - 1, x * 2 + (quarter & 1), z * 2 + (quarter >> 1)));
				if (child != null) {
					patch.children[quarter] = child;
					child.parent = patch;
				}
			}
		return patch;
	}

	/** For the tests: whether every patch's parent and children are exactly the patches held at their places. */
	boolean levelsLinked() {
		for (Patch patch : patches.values()) {
			if (patch.parent != patches.get(key(patch.level + 1, patch.x >> 1, patch.z >> 1)))
				return false;
			for (int quarter = 0; quarter < 4; quarter++) {
				Patch child = patch.level == 0 ? null : patches.get(key(patch.level - 1, patch.x * 2 + (quarter & 1), patch.z * 2 + (quarter >> 1)));
				if (patch.children[quarter] != child)
					return false;
			}
		}
		return true;
	}

	/** A patch is let go of: its neighbours in levels no longer have it. */
	private static void unlink(Patch patch) {
		if (patch.parent != null)
			patch.parent.children[patch.quarter()] = null;
		for (Patch child : patch.children)
			if (child != null)
				child.parent = null;
	}

	/** Coarser first, so that there is something to see everywhere before anything is refined; then nearest first. */
	private static final Comparator<Patch> FIRST = Comparator.<Patch>comparingInt(patch -> -patch.level).thenComparingDouble(patch -> patch.distance);

	/** Hands the workers as many patches as they have room for. */
	private void schedule() {
		int room = workerCount * 3 - inFlight;
		if (room <= 0)
			return;
		candidates.clear();
		long now = System.nanoTime();
		for (Patch patch : patches.values())
			if (patch.wanted && patch.dirty && !patch.inFlight && settled(patch, now))
				candidates.add(patch);
		if (candidates.isEmpty())
			return;
		candidates.sort(FIRST);
		for (int i = 0; i < candidates.size() && room > 0; i++, room--) {
			Patch patch = candidates.get(i);
			patch.dirty = false;
			patch.inFlight = true;
			inFlight++;
			ask(patch, patch.version, source, false);
		}
	}

	/** Whether a dirty patch is to be meshed now: at once with nothing drawn, else once its tiles are quiet (FAR14). */
	private static boolean settled(Patch patch, long now) {
		return !patch.meshed || patch.dirtySince == 0 || now - patch.lastChange >= SETTLE_NANOS || now - patch.dirtySince >= MOST_SETTLE_NANOS;
	}

	/**
	 * Asks for a patch's tiles and, when they have all been answered, meshes it on a worker. Never waits.
	 * <p>
	 * The 36 requests are made on a worker as well, not here: a frame may hand out {@code workerCount * 3} patches, and after
	 * a teleport or in fast flight that was as many as 864 requests on the render thread, each a few allocations and a
	 * look-up in the store (review FAR8). A source may be asked from any thread (FarTileSource).
	 *
	 * @param rayOnly for its quads in the rays' world alone (it is drawn already, and the tracer has not got them)
	 */
	private void ask(Patch patch, int version, FarTileSource from, boolean rayOnly) {
		// (made into what the tracer holds on the worker too, while there is a tracer to give it to)
		boolean forRays = rays != null;
		int link = rayLink;
		workers.execute(() -> request(patch, version, from, rayOnly, forRays, link));
	}

	/** On a worker: asks for a patch's tiles, and meshes it on a worker once they have all been answered (ask). */
	private void request(Patch patch, int version, FarTileSource from, boolean rayOnly, boolean forRays, int link) {
		@SuppressWarnings({"unchecked", "rawtypes"})
		CompletableFuture<FarTile>[] asked = new CompletableFuture[FarMesher.INPUT_TILES * FarMesher.INPUT_TILES];
		for (int z = 0; z < FarMesher.INPUT_TILES; z++)
			for (int x = 0; x < FarMesher.INPUT_TILES; x++) {
				int tileX = patch.x * FarMesher.TILES + x - 1, tileZ = patch.z * FarMesher.TILES + z - 1;
				CompletableFuture<FarTile> answer;
				try {
					answer = from.request(new FarTileKey(patch.level, tileX, tileZ));
				} catch (RuntimeException e) {
					answer = CompletableFuture.failedFuture(e);
				}
				// a tile the source failed over is a tile there is none of
				asked[z * FarMesher.INPUT_TILES + x] = answer.exceptionally(error -> null);
			}
		CompletableFuture.allOf(asked).whenCompleteAsync((nothing, error) -> {
			FarMesher.Mesh mesh = null;
			FarRayMesh.Mesh rayMesh = null;
			int[] hottest = null, faceLines = null;
			int curtainTop = -FarTile.Y_BIAS;
			long began = System.nanoTime();
			try {
				if (!patch.cancelled) {
					FarTile[] tiles = new FarTile[asked.length];
					for (int i = 0; i < asked.length; i++)
						tiles[i] = asked[i].getNow(null);
					mesh = FarMesher.mesh(tiles);
					hottest = FarQuads.hottest(mesh);
					faceLines = FarFaces.table(mesh);
					curtainTop = FarFaces.curtainTop(mesh);
					if (forRays)
						rayMesh = FarRayMesh.of(mesh);
				}
			} catch (RuntimeException e) {
				LOGGER.warn("Far terrain: a patch could not be meshed (level {}, {} {})", patch.level, patch.x, patch.z, e);
			}
			finished.add(new Result(patch, version, rayOnly ? null : mesh, hottest, faceLines, curtainTop, rayMesh, link, rayOnly, System.nanoTime() - began));
		}, workers);
	}

	/**
	 * Brings the cover's bits up to date: which chunks the game's own terrain is drawn for. A chunk is covered once it has
	 * had a section drawn for COVER_NANOS, while it has any, and while it is near enough the camera's chunk not to be told
	 * from another by the bits (they wrap round every 128 chunks). Only what has changed since it was last brought up to date
	 * is looked at, but where the camera's chunk changes (see coverAll); the bits are sent only when they change.
	 */
	private void cover() {
		int chunkX = (int) Math.floor(cameraX / 16), chunkZ = (int) Math.floor(cameraZ / 16);
		boolean moved = chunkX != coverChunkX || chunkZ != coverChunkZ;
		long now = System.nanoTime();
		coverCheckedNanos = now;
		if (!coverAll && !moved && coverTouchedCount == 0 && (coverPending.isEmpty() || now - coverPending.peekFirst()[1] < COVER_NANOS))
			return;
		coverChunkX = chunkX;
		coverChunkZ = chunkZ;
		boolean changed, send = coverAll, cleared = false;
		if (coverAll || moved) {
			coverAll = false;
			coverTouchedCount = 0;
			coverPending.clear();
			coverWaiting.clear();
			coverBefore.copyFrom(coverBits);
			coverBits.clear();
			for (Iterator<long[]> each = nearChunksDrawn.values().iterator(); each.hasNext();) {
				long[] drawn = each.next();
				if (drawn[0] <= 0) {
					each.remove();
					continue;
				}
				if (now - drawn[1] < COVER_NANOS) {
					// not yet: looked at again when its while is over
					coverWaiting.add(drawn);
					continue;
				}
				int x = (int) (drawn[2] >> 32), z = (int) drawn[2];
				if (inCover(x, z))
					coverBits.set(x, z, true);
			}
			coverWaiting.sort(Comparator.comparingLong(drawn -> drawn[1]));
			coverPending.addAll(coverWaiting);
			changed = cleared = !coverBits.same(coverBefore);
		} else {
			changed = false;
			for (int i = 0; i < coverTouchedCount; i++) {
				long key = coverTouched[i];
				long[] drawn = nearChunksDrawn.get(key);
				// (told of more than once, and let go of already)
				if (drawn == null)
					continue;
				int x = (int) (key >> 32), z = (int) key;
				if (drawn[0] <= 0) {
					nearChunksDrawn.remove(key);
					if (inCover(x, z) && coverBits.set(x, z, false))
						changed = cleared = true;
				} else if (now - drawn[1] >= COVER_NANOS && inCover(x, z)) {
					changed |= coverBits.set(x, z, true);
				}
			}
			coverTouchedCount = 0;
			while (!coverPending.isEmpty() && now - coverPending.peekFirst()[1] >= COVER_NANOS) {
				long[] drawn = coverPending.pollFirst();
				// (one let go of has a count of 0 or less and is never counted again: a chunk drawn again is a new one)
				int x = (int) (drawn[2] >> 32), z = (int) drawn[2];
				if (drawn[0] > 0 && inCover(x, z))
					changed |= coverBits.set(x, z, true);
			}
		}
		if (changed || send) {
			coverBits.write(coverBytes);
			device.writeBuffer(coverBuffer, 0, coverBytes.slice(0, coverBytes.capacity()));
		}
		// (what is asked of the bits is asked relative to the camera's chunk, so a move changes the answers too)
		if (changed || moved)
			coverVersion++;
		// The game's terrain gone from a chunk: the patches chosen at once, this frame, so that a coarser patch standing in
		// under it is drawn the frame the chunk goes (as the finer one held under it was) and the finer ones are asked for.
		if (cleared && on && !KEEP_COVERED)
			select();
	}

	/** Whether a chunk is near enough the camera's to be told apart by the cover's bits (which wrap round every 128 chunks). */
	private boolean inCover(int chunkX, int chunkZ) {
		int half = COVER_CHUNKS / 2 - 1;
		return Math.abs(chunkX - coverChunkX) <= half && Math.abs(chunkZ - coverChunkZ) <= half;
	}

	/**
	 * For the tests: whether the cover's bits are those that working them out afresh from every chunk gives, as it was done
	 * before they were brought up to date by what changed, at the moment they were last looked at.
	 */
	boolean coverAsWorkedOutAfresh() {
		FarCover afresh = new FarCover();
		for (long[] drawn : nearChunksDrawn.values()) {
			int x = (int) (drawn[2] >> 32), z = (int) drawn[2];
			if (drawn[0] > 0 && inCover(x, z) && coverCheckedNanos - drawn[1] >= COVER_NANOS)
				afresh.set(x, z, true);
		}
		return afresh.same(coverBits);
	}

	// ---- far terrain in the rays' world (docs/phases/14-far-terrain-in-the-ray-scene.md)

	/**
	 * Sets, or with null takes away, the ray tracer far terrain is given to, so that it casts traced shadows and is mirrored
	 * by traced reflections. The patches in the rays' world are those drawn, less those a finer patch has wholly taken
	 * over and those the game's own terrain is drawn over entirely; each is given as far.render.FarRayMesh makes it, from a
	 * worker, and let go of when it leaves (after the same while a patch no longer wanted is kept). Everything given to the
	 * old tracer is let go of there first: a tracer about to be closed is still open when this is called.
	 */
	public void setTracer(com.comedymonkey.aetheris.terrain.SunTracer tracer) {
		if (tracer == rays)
			return;
		for (Patch patch : patches.values()) {
			releaseRays(patch);
			patch.rayAsked = false;
			patch.rayHow = -1;
		}
		if (rays != null)
			rays.farCover(null, 0, 0, 0);
		rays = tracer;
		rayLink++;
		rayTop = Float.NEGATIVE_INFINITY;
	}

	/** Whether far terrain is given to a tracer (setTracer). */
	public boolean inRays() {
		return rays != null;
	}

	private void releaseRays(Patch patch) {
		if (patch.inRays && rays != null)
			rays.farReleased(patch.key);
		patch.inRays = false;
		patch.rayHow = -1;
		patch.rayUnwantedNanos = 0;
	}

	/** Gives the tracer a patch's quads as a worker made them, if they were made for this tracer and the patch is wanted there. */
	private void giveRays(Result result) {
		Patch patch = result.patch;
		if (rays == null || result.link != rayLink || patch.cancelled || !raysCurrent(result.version, patch.drawnVersion))
			return;
		if (result.rays() == null) {
			// (nothing of it is what the tracer holds: tops and water only)
			releaseRays(patch);
			patch.rayEmpty = true;
			return;
		}
		patch.rayWanted = wantedInRays(patch);
		if (!patch.rayWanted && !patch.inRays)
			return;
		rays.farStored(patch.key, result.rays().vertices(), result.rays().quads(), patch.level, (long) patch.x * patch.blocks(), (long) patch.z * patch.blocks());
		if (!patch.inRays)
			patch.rayHow = -1;
		patch.inRays = true;
		// (how it is shown is said, and the highest block reckoned, when the patches are next looked over)
		rayMeshVersion = -1;
	}

	/**
	 * Whether quads for the tracer made from a patch at {@code version} may be given, its drawn mesh being made from
	 * {@code drawnVersion}: not when they are older than what is drawn. A job for a patch's quads in the rays' world
	 * alone is started for a patch that is drawn; a tile of it may then change and an ordinary job start beside it, and
	 * whichever finished last was what the tracer kept, so a slow job for the rays alone left far terrain's traced shadow
	 * and reflection made from the older tiles while the newer were drawn, until the patch was next meshed (review FAR4).
	 * Newer quads than what is drawn may be given: their mesh is drawn as soon as it is sent. (Versions only ever count up;
	 * compared by their difference, they stay right past the counter's wrapping.)
	 */
	static boolean raysCurrent(int version, int drawnVersion) {
		return version - drawnVersion >= 0;
	}

	/**
	 * Looks the patches over for the rays' world when anything they depend on has changed (what is meshed, which chunks
	 * the game draws, which patches are wanted, the tracer), and every frame while one is waiting out its while before it
	 * is let go of: says how each is shown, asks for the quads of those wanted that the tracer has not got, lets go of those
	 * no longer wanted; and every frame tells the tracer the cover and the numbers that go with it.
	 */
	private void updateRays() {
		if (rays == null)
			return;
		if (meshVersion != rayMeshVersion || coverVersion != rayCoverVersion || selectVersion != raySelectVersion || rayLink != rayLinkSeen || raysHeldBack) {
			rayMeshVersion = meshVersion;
			rayCoverVersion = coverVersion;
			raySelectVersion = selectVersion;
			rayLinkSeen = rayLink;
			raysHeldBack = false;
			long now = System.nanoTime();
			float top = Float.NEGATIVE_INFINITY;
			rayCandidates.clear();
			for (Patch patch : patches.values()) {
				boolean wanted = wantedInRays(patch);
				patch.rayWanted = wanted;
				if (wanted) {
					patch.rayUnwantedNanos = 0;
					if (patch.inRays) {
						int how = partlyCovered(patch) ? com.comedymonkey.aetheris.terrain.SunTracer.FAR_PARTLY_COVERED : com.comedymonkey.aetheris.terrain.SunTracer.FAR_WHOLE;
						if (how != patch.rayHow) {
							rays.farShown(patch.key, how);
							patch.rayHow = how;
						}
						top = Math.max(top, patch.maxY);
					} else if (!patch.rayAsked && !patch.rayEmpty && !patch.inFlight && !patch.dirty) {
						rayCandidates.add(patch);
					}
				} else if (patch.inRays) {
					if (patch.rayHow != com.comedymonkey.aetheris.terrain.SunTracer.FAR_HIDDEN) {
						rays.farShown(patch.key, com.comedymonkey.aetheris.terrain.SunTracer.FAR_HIDDEN);
						patch.rayHow = com.comedymonkey.aetheris.terrain.SunTracer.FAR_HIDDEN;
					}
					if (patch.rayUnwantedNanos == 0)
						patch.rayUnwantedNanos = now;
					if (now - patch.rayUnwantedNanos >= KEEP_NANOS)
						releaseRays(patch);
					else
						raysHeldBack = true;
				}
			}
			rayTop = top;
			rayClear = clearBlocks();
			rayCandidates.sort(Comparator.comparingDouble(patch -> patch.distance));
		}
		// the quads of those the tracer has not got, nearest first, as the workers have room
		for (int i = 0; i < rayCandidates.size() && inFlight < workerCount * 3; i++) {
			Patch patch = rayCandidates.get(i);
			if (patch.cancelled || patch.inRays || patch.rayAsked || patch.inFlight || patch.dirty)
				continue;
			patch.rayAsked = true;
			inFlight++;
			ask(patch, patch.version, source, true);
		}
		rayCandidates.removeIf(patch -> patch.rayAsked || patch.inRays || patch.cancelled);
		rays.farCover(coverBytes, coverBlocks(), rayClear, rayTop);
	}

	/**
	 * Whether a patch is to be in the rays' world: it is drawn, and neither wholly taken over by finer patches (it would
	 * only cast their shadows again, coarser) nor wholly under the game's own terrain.
	 */
	private boolean wantedInRays(Patch patch) {
		return patch.drawable() && patch.quads > 0 && patch.distance <= rings.reach() && !(patch.level > 0 && replaced(patch)) && !hidden(patch);
	}

	/** How many patches have been meshed and sent to be drawn since far terrain started (a job for the rays' world alone is not one). */
	long patchesMeshed() {
		return meshed;
	}

	/** Whether the game's own terrain is drawn over some of a patch, near enough that rays must ask where (SunTracer.FAR_PARTLY_COVERED). */
	private boolean partlyCovered(Patch patch) {
		if (patch.distance >= coverBlocks())
			return false;
		int half = COVER_CHUNKS / 2 - 1;
		long chunks = Math.max(1, patch.blocks() >> 4), fromX = patch.x * chunks, fromZ = patch.z * chunks;
		long x0 = Math.max(fromX, coverChunkX - half), x1 = Math.min(fromX + chunks - 1, coverChunkX + half);
		long z0 = Math.max(fromZ, coverChunkZ - half), z1 = Math.min(fromZ + chunks - 1, coverChunkZ + half);
		for (long z = z0; z <= z1; z++)
			if (coverBits.anyInRow(z, x0, x1))
				return true;
		return false;
	}

	/**
	 * How near the camera, over the ground, there can be no far terrain for a ray to meet: as near as the nearest chunk the
	 * game does not draw, from anywhere in the chunk the camera is in (the cover is worked out again when it moves to
	 * another), and no farther than the cover is asked about.
	 */
	private float clearBlocks() {
		float covers = coverBlocks();
		// (it is asked whenever the patches are looked over for the rays, which is most frames while far terrain arrives; it
		// changes only with the cover)
		if (clearCoverVersion == coverVersion && Float.compare(clearCovers, covers) == 0)
			return clearKnown;
		clearCoverVersion = coverVersion;
		clearCovers = covers;
		double nearest = covers;
		int half = COVER_CHUNKS / 2 - 1, most = (int) Math.ceil(covers / 16) + 1;
		for (int dz = -most; dz <= most; dz++)
			for (int dx = -most; dx <= most; dx++) {
				double gapX = Math.max(Math.abs(dx) - 1, 0) * 16.0, gapZ = Math.max(Math.abs(dz) - 1, 0) * 16.0, gap = Math.sqrt(gapX * gapX + gapZ * gapZ);
				if (gap >= nearest)
					continue;
				if (Math.abs(dx) > half || Math.abs(dz) > half || !covered(coverChunkX + dx, coverChunkZ + dz))
					nearest = gap;
			}
		clearKnown = (float) nearest;
		return clearKnown;
	}

	private boolean covered(int chunkX, int chunkZ) {
		return coverBits.covered(chunkX, chunkZ);
	}

	/** Whether the game's own terrain is drawn over the whole of a patch, so that none of the patch would show. */
	private boolean hidden(Patch patch) {
		if (patch.level > 2)
			return false;
		int chunks = patch.blocks() >> 4, fromX = patch.x * chunks, fromZ = patch.z * chunks;
		int half = COVER_CHUNKS / 2 - 1;
		if (Math.abs(fromX - coverChunkX) > half - chunks || Math.abs(fromZ - coverChunkZ) > half - chunks)
			return false;
		double reach = coverBlocks() - patch.blocks() * 1.5;
		if (patch.distance > reach)
			return false;
		for (int z = fromZ; z < fromZ + chunks; z++)
			if (!coverBits.allInRow(z, fromX, fromX + chunks - 1))
				return false;
		return true;
	}

	/**
	 * Whether the level-0 patch at a place lies under chunks the game draws, with DEEP_CHUNKS more of them round it on every
	 * side, near enough for the cover to tell (as hidden asks it of the patch itself), so that it is not wanted (FAR11).
	 */
	private boolean deepUnder(int patchX, int patchZ) {
		int chunks = FarMesher.COLUMNS >> 4, across = chunks + 2 * DEEP_CHUNKS;
		int fromX = patchX * chunks - DEEP_CHUNKS, fromZ = patchZ * chunks - DEEP_CHUNKS;
		int half = COVER_CHUNKS / 2 - 1;
		if (Math.abs(fromX - coverChunkX) > half - across || Math.abs(fromZ - coverChunkZ) > half - across)
			return false;
		if (FarRings.nearest(cameraX, cameraZ, (double) patchX * FarMesher.COLUMNS, (double) patchZ * FarMesher.COLUMNS, FarMesher.COLUMNS) > coverBlocks()
			- FarMesher.COLUMNS * 1.5)
			return false;
		for (int z = fromZ; z < fromZ + across; z++)
			if (!coverBits.allInRow(z, fromX, fromX + across - 1))
				return false;
		return true;
	}

	/** For the tests: whether a patch is held, and whether it is held only to stand in (Patch.standby). */
	boolean holds(int level, int x, int z) {
		return patches.containsKey(key(level, x, z));
	}

	boolean standingIn(int level, int x, int z) {
		Patch patch = patches.get(key(level, x, z));
		return patch != null && patch.standby;
	}

	/** Whether the patch one level coarser has ground under the whole of this one, and so can take over from it. */
	private boolean parentCovers(Patch patch) {
		Patch parent = patch.parent;
		if (parent == null || !parent.drawable())
			return false;
		int tileX = (patch.x & 1) * 2, tileZ = (patch.z & 1) * 2;
		int needed = (3 << tileX) << tileZ * 4 | (3 << tileX) << (tileZ + 1) * 4;
		return (parent.tileMask & needed) == needed;
	}

	private float arrived(Patch patch, long now, boolean parentCovers) {
		return parentCovers ? Math.min(1f, (now - patch.readyNanos) / (float) FADE_NANOS) : 1;
	}

	/**
	 * Works out a patch's numbers for the shaders but its place (far/quad.glsl, FarPatch: fade and cells) into the patch's
	 * own fields for this frame.
	 *
	 * @param fades whether the patch is drawn into the G-buffer, where levels dissolve into one another (for a shadow map,
	 *              each is drawn whole)
	 */
	private void fading(Patch patch, long now, boolean fades) {
		long cells = 0;
		int theirs = 0;
		boolean parentCovers = fades && parentCovers(patch);
		if (fades && patch.level > 0)
			for (int quarter = 0; quarter < 4; quarter++) {
				Patch child = patch.children[quarter];
				if (child == null || !child.drawable() || child.quads == 0)
					continue;
				for (int tile = 0; tile < 16; tile++)
					if ((child.tileMask >> tile & 1) != 0)
						cells |= 1L << ((quarter >> 1) * 4 + (tile >> 2)) * 8 + (quarter & 1) * 4 + (tile & 3);
				// (this patch has ground under that one if it has those tiles; it is asked the same way the finer patch asks)
				theirs |= Math.round(arrived(child, now, parentCovers(child)) * 255) << quarter * 8;
			}
		patch.finerFrom = fades && patch.level > 0 ? rings.takeover(patch.level - 1) : 0;
		patch.coarserFrom = parentCovers ? rings.takeover(patch.level) : 1.0e9f;
		patch.arrived = fades ? arrived(patch, now, parentCovers) : 1;
		patch.cells = cells;
		patch.cellsArrived = theirs;
	}

	/** Writes one patch's numbers for the shaders (far/quad.glsl, FarPatch), as {@link #fading} worked them out. */
	private void describe(ByteBuffer into, int at, Patch patch) {
		int blocks = patch.blocks();
		into.putInt(at, (int) ((long) patch.x * blocks - (long) Math.floor(cameraX))).putInt(at + 4, -(int) Math.floor(cameraY))
			.putInt(at + 8, (int) ((long) patch.z * blocks - (long) Math.floor(cameraZ))).putInt(at + 12, patch.level);
		// (the fourth number of fade: where curtains end)
		into.putFloat(at + 16, patch.finerFrom).putFloat(at + 20, patch.coarserFrom).putFloat(at + 24, patch.arrived).putFloat(at + 28, CURTAIN_FOOT);
		into.putInt(at + 32, (int) patch.cells).putInt(at + 36, (int) (patch.cells >>> 32)).putInt(at + 40, patch.cellsArrived).putInt(at + 44, 0);
	}

	/**
	 * Whether far/terrain.frag may leave out any fragment of a patch: then it is drawn with the shader that can, and
	 * otherwise with the one that cannot (FAR_WHOLE), whose depth test is made before it runs. The shader leaves a fragment
	 * out in the game's chunks and wherever a curtain is not wanted (nearer than the cover reaches), in the band where a
	 * coarser patch takes over from this one and while it fades in, in the band where finer patches take over from it
	 * (where they have ground), and where far terrain dissolves into the sky at its end. A patch clear of all of those, by
	 * a margin (its quads are drawn a fifth of a pixel larger, and distance in the shader is from the exact camera), can
	 * leave nothing out.
	 *
	 * @param nearest     how far the nearest point of the patch's square is over the ground from the camera, in blocks
	 * @param farthest    and its farthest corner
	 * @param curtains    whether its curtains are drawn
	 * @param finerFrom   nearer than this a finer patch takes over where it has ground (FarPatch.fade.x; 0 for none)
	 * @param coarserFrom farther than this a coarser patch takes over (fade.y)
	 * @param arrived     how far the patch has faded in (fade.z)
	 * @param finerCells  whether any finer patch has ground in it (FarPatch.cells.xy not both 0)
	 */
	static boolean mayDiscard(double nearest, double farthest, boolean curtains, float coverBlocks, float finerFrom, float coarserFrom, float arrived,
		boolean finerCells, double band, float dissolveBlocks) {
		double margin = 2 + 0.01 * farthest;
		nearest -= margin;
		farthest += margin;
		return curtains || nearest < coverBlocks || arrived < 1 || farthest >= coarserFrom || finerFrom > 0 && finerCells && nearest <= finerFrom * (1 + band)
			|| farthest >= dissolveBlocks;
	}

	/**
	 * The order patches are drawn into the G-buffer: those that may leave fragments out first, then those that cannot;
	 * within each, 192 blocks of distance at a time, a buffer of the arena's at a time within that, each with that one
	 * buffer of quads bound (the card showed a vertex shader that chose among four buffers costing more than the calls it
	 * saved), and nearest first within that, so that what is in front is drawn first and what it hides is thrown out
	 * before it is shaded; a call for each buffer in each 192 blocks. Measured on the card on 2026-11-30 at native
	 * 3840x2160 over the lake, with the lean hand-over: 0.316 ms of the GPU, against 0.363 to 0.369 nearest first within
	 * each buffer over all distances with one call a buffer, the CPU the same. That other order was kept behind a switch to
	 * compare, and is gone with the switches (review FAR19).
	 */
	private static final Comparator<Patch> ORDER = Comparator.<Patch>comparingInt(patch -> patch.whole ? 1 : 0)
		.thenComparingInt(patch -> (int) (patch.nearestNow / 192)).thenComparingInt(patch -> patch.range.block()).thenComparingDouble(patch -> patch.nearestNow);

	/** For a shadow map: a buffer at a time, nearest first within it. */
	private static final Comparator<Patch> BY_BUFFER = Comparator.<Patch>comparingInt(patch -> patch.range.block()).thenComparingDouble(patch -> patch.distance);

	/**
	 * Which of a patch's faces can be seen from a point: the six bits of FarMesher.FACE_*. A face that points away from
	 * every place the point could see it from is not sent at all.
	 */
	private int facesSeen(Patch patch, double x, double y, double z) {
		double size = patch.blocks(), fromX = patch.x * size, fromZ = patch.z * size;
		// (its curtains only where the game's own terrain may be drawn beside it)
		return (patch.distance < coverBlocks() ? 1 << FarMesher.CURTAINS : 0) | (y > patch.minY ? 1 << FarMesher.FACE_UP : 0) | (y < patch.maxY ? 1 << FarMesher.FACE_DOWN : 0) | (x > fromX ? 1 << FarMesher.FACE_EAST : 0)
			| (x < fromX + size ? 1 << FarMesher.FACE_WEST : 0) | (z > fromZ ? 1 << FarMesher.FACE_SOUTH : 0) | (z < fromZ + size ? 1 << FarMesher.FACE_NORTH : 0);
	}

	/**
	 * Writes one patch's commands into a list: a command for each run of its quads to draw, its own faces first (runs that
	 * meet are one), then its curtains, apart (they hang to the bottom of the world).
	 *
	 * @param seen     which faces to draw (FarMesher.FACE_* as bits, and CURTAINS)
	 * @param trimmed  whether to leave out, within each face, the quads turned away from the camera (FarFaces)
	 * @param counts   given back: how many commands of its own faces, how many of curtains, the triangles in all,
	 *                 and the triangles left out as turned away
	 * @return how many commands were written
	 */
	private int commands(DrawList list, int command, Patch patch, int index, int seen, boolean trimmed, long[] counts) {
		int first = (int) (patch.range.offset() / FarMesher.QUAD_BYTES), written = 0, own = 0;
		long triangles = 0, turned = 0;
		int runFrom = -1, runTo = -1;
		double originX = (double) patch.x * patch.blocks(), originZ = (double) patch.z * patch.blocks();
		for (int face = 0; face <= FarMesher.CURTAINS; face++) {
			int faceFrom = patch.faceStarts[face], count = patch.faceStarts[face + 1] - faceFrom;
			int from = faceFrom, to = faceFrom + count;
			if ((seen >> face & 1) == 0 || count == 0) {
				from = to = -1;
			} else if (trimmed && face < FarMesher.CURTAINS) {
				long run = FarFaces.front(patch.faceLines, face, count, originX, originZ, 1 << patch.level, cameraX, cameraY, cameraZ);
				from = faceFrom + (int) (run >>> 32);
				to = faceFrom + (int) run;
				turned += (long) (count - (to - from)) * 2;
				if (from == to)
					from = to = -1;
			}
			// a run that carries on from the one before is one with it; the curtains are always apart
			if (from >= 0 && from == runTo && face < FarMesher.CURTAINS) {
				runTo = to;
				continue;
			}
			if (runFrom >= 0) {
				put(list, command + written++, first + runFrom, runTo - runFrom, index);
				triangles += (long) (runTo - runFrom) * 2;
				own++;
			}
			runFrom = from;
			runTo = to;
			if (face == FarMesher.CURTAINS && from >= 0) {
				int lines = trimmed ? FarFaces.curtainLines(patch.faceLines) : 0;
				if (lines == 0) {
					put(list, command + written++, first + from, to - from, index);
					triangles += (long) (to - from) * 2;
				} else {
					// only the lines along which a chunk is cut: the rest would show nothing (cutAlong); lines that meet are one run
					int cutFrom = -1, cutTo = -1;
					for (int line = 0; line < lines; line++) {
						int lineFrom = from + FarFaces.curtainLineStart(patch.faceLines, line);
						int lineTo = line + 1 < lines ? from + FarFaces.curtainLineStart(patch.faceLines, line + 1) : to;
						if (!cutAlong(patch, FarFaces.curtainLine(patch.faceLines, line))) {
							curtainsLeft += (long) (lineTo - lineFrom) * 2;
							continue;
						}
						if (lineFrom != cutTo) {
							if (cutFrom >= 0) {
								put(list, command + written++, first + cutFrom, cutTo - cutFrom, index);
								triangles += (long) (cutTo - cutFrom) * 2;
							}
							cutFrom = lineFrom;
						}
						cutTo = lineTo;
					}
					if (cutFrom >= 0) {
						put(list, command + written++, first + cutFrom, cutTo - cutFrom, index);
						triangles += (long) (cutTo - cutFrom) * 2;
					}
				}
				runFrom = runTo = -1;
			}
		}
		counts[0] = own;
		counts[1] = written - own;
		counts[2] = triangles;
		counts[3] = turned;
		return written;
	}

	/**
	 * Whether far/terrain.frag could show any fragment of a line of a patch's curtains: whether, somewhere along it, the
	 * chunk the curtains stand in is not the game's and the chunk they face is (the shader's own test, of the same bits).
	 * The chunks along the line are taken one more at each end, for the fraction of a pixel quads are drawn larger.
	 *
	 * @param line which way the curtains face in the high half, their column or row within the patch in the low
	 *             (FarFaces.curtainLine)
	 */
	private boolean cutAlong(Patch patch, int line) {
		int face = line >>> 16, at = line & 0xFFFF;
		long blocks = patch.blocks(), originX = patch.x * blocks, originZ = patch.z * blocks;
		boolean alongZ = face == FarMesher.FACE_EAST || face == FarMesher.FACE_WEST;
		// the chunk the line's columns stand in, across the line, and the one they face
		long across = Math.floorDiv((alongZ ? originX : originZ) + ((long) at << patch.level), 16);
		long facing = across + (face == FarMesher.FACE_EAST || face == FarMesher.FACE_SOUTH ? 1 : -1);
		long from = Math.floorDiv(alongZ ? originZ : originX, 16) - 1, to = Math.floorDiv((alongZ ? originZ : originX) + blocks - 1, 16) + 1;
		// (a word of chunks at a time: along z in the columns of the two, along x in their rows)
		return coverBits.cut(alongZ, across, facing, from, to);
	}

	private static void put(DrawList list, int command, int firstQuad, int quads, int patchIndex) {
		int at = command * COMMAND_BYTES;
		// the quad a vertex belongs to is its number over four, so the run's first quad comes in as the base vertex
		list.commandBytes.putInt(at, quads * 6).putInt(at + 4, 1).putInt(at + 8, 0).putInt(at + 12, firstQuad * 4).putInt(at + 16, patchIndex);
	}

	/**
	 * Chooses the patches to draw into the G-buffer this frame (those in view, less those wholly under the game's own
	 * terrain), the order they are drawn in and with which shader, and writes their commands and their numbers for the
	 * shaders.
	 *
	 * @return how many triangles the commands hold
	 */
	private long choose(Matrix4fc viewProjection) {
		drawCalls = 0;
		patchesDrawn = 0;
		trianglesDrawn = 0;
		patchesWhole = 0;
		trianglesTurned = 0;
		curtainsLeft = 0;
		frustum.set(viewProjection);
		DrawList list = viewList;
		list.chosen.clear();
		double reach = rings.reach();
		long now = System.nanoTime();
		float covers = coverBlocks(), dissolve = dissolveBlocks();
		for (Patch patch : patches.values()) {
			if (!patch.drawable() || patch.quads == 0 || patch.distance > reach)
				continue;
			int blocks = patch.blocks();
			float x = (float) ((double) patch.x * blocks - cameraX), z = (float) ((double) patch.z * blocks - cameraZ);
			// (a patch beside the game's own terrain may show its curtains, which hang far below the rest of it)
			float lowest = patch.distance < covers ? Math.min(CURTAIN_FOOT, patch.minY) : patch.minY;
			if (!frustum.testAab(x, (float) (lowest - cameraY), z, x + blocks, (float) (patch.maxY - cameraY), z + blocks) || hidden(patch))
				continue;
			double originX = (double) patch.x * blocks, originZ = (double) patch.z * blocks;
			patch.nearestNow = FarRings.nearest(cameraX, cameraZ, originX, originZ, blocks);
			patch.seen = facesSeen(patch, cameraX, cameraY, cameraZ);
			fading(patch, now, true);
			patch.whole = !mayDiscard(patch.nearestNow, FarRings.farthest(cameraX, cameraZ, originX, originZ, blocks), (patch.seen >> FarMesher.CURTAINS & 1) != 0
				&& patch.faceStarts[FarMesher.CURTAINS + 1] > patch.faceStarts[FarMesher.CURTAINS], covers, patch.finerFrom, patch.coarserFrom, patch.arrived,
				patch.cells != 0, FarRings.BAND, dissolve);
			list.chosen.add(patch);
		}
		list.chosen.sort(ORDER);
		int count = list.chosen.size();
		// (a patch's faces in view are at most six runs of its quads, and its curtains a run for each line at most)
		int commandsAtMost = 0;
		for (Patch patch : list.chosen)
			commandsAtMost += 6 + Math.max(1, FarFaces.curtainLines(patch.faceLines));
		list.reserve(count, commandsAtMost);
		list.calls.clear();
		int command = 0, kept = 0, callFrom = 0;
		boolean callWhole = false;
		int callGroup = -1, callBand = -1;
		long triangles = 0;
		long[] counts = new long[4];
		for (Patch patch : list.chosen) {
			int written = commands(list, command, patch, kept, patch.seen, !everyFaceForTests, counts);
			trianglesTurned += counts[3];
			if (written == 0)
				continue;
			int group = patch.range.block(), band = (int) (patch.nearestNow / 192);
			if (kept > 0 && (group != callGroup || patch.whole != callWhole || band != callBand)) {
				list.calls.add(new int[] {callFrom, command - callFrom, callGroup, callWhole ? 1 : 0});
				callFrom = command;
			}
			callGroup = group;
			callBand = band;
			callWhole = patch.whole;
			describe(list.patchBytes, kept * PATCH_BYTES, patch);
			list.chosen.set(kept++, patch);
			patchesWhole += patch.whole ? 1 : 0;
			command += written;
			triangles += counts[2];
		}
		list.chosen.subList(kept, count).clear();
		if (command > callFrom)
			list.calls.add(new int[] {callFrom, command - callFrom, callGroup, callWhole ? 1 : 0});
		if (command > 0) {
			device.writeBuffer(list.commands, 0, list.commandBytes.slice(0, command * COMMAND_BYTES));
			device.writeBuffer(list.patches, 0, list.patchBytes.slice(0, kept * PATCH_BYTES));
		}
		list.commandCount = command;
		patchesDrawn = kept;
		trianglesDrawn = triangles;
		return triangles;
	}

	/** Draws a list's calls (made by choose or for a shadow map) from a buffer of commands: each call one buffer of quads. */
	private void drawList(DrawList list, GpuBuffer commands, GpuFramebuffer target, GpuProgram discarding, GpuProgram whole, GpuBuffer indices, GpuBuffer uniforms,
		boolean counted) {
		for (int[] call : list.calls) {
			GpuBuffer quads = arena.buffer(new GeometryArena.Range(call[2], 0, 0));
			device.drawIndexedIndirect(target, call[3] != 0 ? whole : discarding, layout, quads, indices, commands, (long) call[0] * COMMAND_BYTES, call[1], List.of(),
				List.of(new BufferBinding(3, quads), new BufferBinding(4, list.patches), new BufferBinding(5, coverBuffer)), uniforms, DrawState.OPAQUE);
			if (counted)
				drawCalls++;
		}
	}

	/**
	 * Draws the patches in view into the G-buffer, every one of them. The frame's uniforms must already hold this frame's
	 * far terrain numbers.
	 * <p>
	 * There was an occlusion test, in two passes about the depth pyramid the game's terrain is culled against
	 * (far/cull.comp): FR1 measured it on the card as costing more than it saved, it was off from then on, and nothing
	 * else used it, so it was taken out (review FAR19). FarCullMeasurements and PyramidMirror, among the tests, keep the
	 * arithmetic that was measured.
	 *
	 * @param indices the index buffer every quad shares, long enough for {@link #mostQuads}
	 * @return how many triangles were sent
	 */
	public int draw(GpuFramebuffer target, Matrix4fc viewProjection, GpuBuffer indices, GpuBuffer uniforms) {
		if (!drawing()) {
			clearDrawn();
			return 0;
		}
		choose(viewProjection);
		drawList(viewList, viewList.commands, target, program, wholeProgram, indices, uniforms, true);
		return (int) trianglesDrawn;
	}

	private void clearDrawn() {
		drawCalls = 0;
		patchesDrawn = 0;
		trianglesDrawn = 0;
		viewList.chosen.clear();
	}

	public int drawCalls() {
		return drawCalls;
	}

	/** How many patches were drawn into the G-buffer last frame. */
	int patchesDrawnLastFrame() {
		return patchesDrawn;
	}

	/** Told of a box of the world, in blocks. */
	@FunctionalInterface
	public interface BoxVisitor {
		void accept(double lowX, double lowY, double lowZ, double highX, double highY, double highZ);
	}

	/**
	 * Visits, for every patch drawn into the G-buffer this frame ({@link #draw}), the box of its quads that may be drawn
	 * as lava (the strongest light: far/terrain.frag), for the heat over lava that bends the picture (terrain.Bending).
	 */
	public void forEachHottest(BoxVisitor visitor) {
		for (int i = 0; i < patchesDrawn; i++) {
			Patch patch = viewList.chosen.get(i);
			int[] box = patch.hottest;
			if (box == null)
				continue;
			double x = (double) patch.x * patch.blocks(), z = (double) patch.z * patch.blocks();
			visitor.accept(x + ((long) box[0] << patch.level), box[1], z + ((long) box[2] << patch.level), x + ((long) box[3] << patch.level), box[4],
				z + ((long) box[5] << patch.level));
		}
	}

	// ---- the far shadow map

	/**
	 * The sun's shadows on far terrain, and on the game's terrain beyond its own shadow maps: one more shadow map, of
	 * everything far terrain holds, out to its whole reach.
	 * <p>
	 * It is not drawn every frame, nor all in one frame. There are two pictures. One is read by the lighting; the other
	 * is drawn a few hundred thousand triangles a frame, and when it is finished the two change places. A new one is
	 * begun when the sun has moved a little, when the camera has gone a good way from the middle of the picture in use, or
	 * when the far mesh has changed. So the cost in any one frame is small and bounded, however much far terrain there
	 * is, and between changes of picture nothing about a shadow moves at all: the picture in use is read with the
	 * matrix it was drawn with, wherever the camera has gone since.
	 * <p>
	 * A map over the whole reach at this size has texels about three quarters of a block across: enough for a tree's
	 * shadow on the ground beside it and a mountain's across a valley, which is what can be seen at these distances.
	 *
	 * @param lightX  the direction towards the sun or moon
	 * @param indices the index buffer every quad shares
	 * @param writeBuilding called with the matrix of the picture being drawn before any of it is drawn, to put it in the
	 *                      frame's uniforms
	 * @return how many triangles were drawn into the picture being made
	 */
	public int updateShadow(boolean wanted, float lightX, float lightY, float lightZ, GpuBuffer indices, GpuBuffer uniforms,
		java.util.function.Consumer<Matrix4fc> writeBuilding) {
		if (!wanted || !drawing()) {
			shadowValid = shadowBuilding = false;
			return 0;
		}
		if (shadowDepth[0] == null)
			for (int i = 0; i < 2; i++) {
				shadowDepth[i] = device.createTexture(TextureDesc.of("far shadow map " + i, SHADOW_SIZE, SHADOW_SIZE, TextureFormat.DEPTH32F, MemoryCategory.FRAME));
				shadowTarget[i] = device.createFramebuffer(new FramebufferDesc("far shadow map " + i, List.of(), shadowDepth[i]));
				if (!shadowTarget[i].isComplete())
					throw new IllegalStateException("a far shadow map could not be built: " + shadowTarget[i].status());
			}
		if (!shadowBuilding && shadowStale(lightX, lightY, lightZ))
			beginShadow(lightX, lightY, lightZ);
		int triangles = 0;
		if (shadowBuilding) {
			matrix(building, buildMatrix);
			writeBuilding.accept(buildMatrix);
			int from = shadowNext, sum = 0;
			// (a patch that has been dropped or meshed again since the list was made is passed over)
			while (shadowNext < shadowList.chosen.size() && (sum == 0 || sum < SHADOW_TRIANGLES)) {
				Patch patch = shadowList.chosen.get(shadowNext);
				if (patch.range == null || patch.cancelled) {
					shadowList.chosen.remove(shadowNext);
					continue;
				}
				sum += patch.quads * 2;
				shadowNext++;
			}
			shadowList.chosen.subList(from, shadowNext).sort(BY_BUFFER);
			// only the faces turned to the light: a solid's other faces are behind them
			int lit = 1 << FarMesher.FACE_UP | (building.lightX > 0 ? 1 << FarMesher.FACE_EAST : 1 << FarMesher.FACE_WEST)
				| (building.lightZ > 0 ? 1 << FarMesher.FACE_SOUTH : 1 << FarMesher.FACE_NORTH);
			triangles = submitShadow(from, shadowNext, shadowTarget[1 - shadowShown], indices, uniforms, lit);
			if (shadowNext >= shadowList.chosen.size()) {
				shadowBuilding = false;
				shadowShown = 1 - shadowShown;
				shown.set(building);
				shadowValid = true;
				shadowBuilds++;
				shadowBuilt = System.nanoTime();
			}
		}
		if (shadowValid)
			matrix(shown, shadowMatrix);
		return triangles;
	}

	/**
	 * Draws some of the shadow map's list into the picture being made: these faces of each patch, whole, with no test of
	 * what is turned away or hidden (the light, not the camera, looks at them).
	 *
	 * @return how many triangles were drawn
	 */
	private int submitShadow(int from, int to, GpuFramebuffer target, GpuBuffer indices, GpuBuffer uniforms, int faces) {
		DrawList list = shadowList;
		int count = to - from;
		if (count <= 0)
			return 0;
		list.reserve(count, count * 7);
		list.calls.clear();
		long now = System.nanoTime();
		int command = 0, callFrom = 0, callGroup = -1;
		long triangles = 0;
		long[] counts = new long[4];
		for (int i = 0; i < count; i++) {
			Patch patch = list.chosen.get(from + i);
			int group = patch.range.block();
			if (command > callFrom && group != callGroup) {
				list.calls.add(new int[] {callFrom, command - callFrom, callGroup, 0});
				callFrom = command;
			}
			callGroup = group;
			fading(patch, now, false);
			describe(list.patchBytes, i * PATCH_BYTES, patch);
			command += commands(list, command, patch, i, faces, false, counts);
			triangles += counts[2];
		}
		if (command == 0)
			return 0;
		list.calls.add(new int[] {callFrom, command - callFrom, callGroup, 0});
		device.writeBuffer(list.commands, 0, list.commandBytes.slice(0, command * COMMAND_BYTES));
		device.writeBuffer(list.patches, 0, list.patchBytes.slice(0, count * PATCH_BYTES));
		drawList(list, list.commands, target, shadowProgram, shadowProgram, indices, uniforms, false);
		return (int) triangles;
	}

	private boolean shadowStale(float lightX, float lightY, float lightZ) {
		if (!shadowValid)
			return true;
		float dx = lightX - shown.lightX, dy = lightY - shown.lightY, dz = lightZ - shown.lightZ;
		if (dx * dx + dy * dy + dz * dz > SHADOW_SUN_MOVED * SHADOW_SUN_MOVED)
			return true;
		double movedX = cameraX - shown.centreX, movedZ = cameraZ - shown.centreZ;
		if (movedX * movedX + movedZ * movedZ > 96 * 96 || shown.radius != shadowRadius())
			return true;
		// the mesh changes many times a second while far terrain is arriving; the picture follows a few times a second
		return shown.meshVersion != meshVersion && System.nanoTime() - shadowBuilt > 400_000_000L;
	}

	private float shadowRadius() {
		return rings.reach() + 96 + 64;
	}

	private void beginShadow(float lightX, float lightY, float lightZ) {
		building.lightX = lightX;
		building.lightY = lightY;
		building.lightZ = lightZ;
		building.radius = shadowRadius();
		// Far enough along the light either way for anything standing in the picture: its width over the ground, and the
		// world's height.
		building.depth = building.radius * (float) Math.sqrt(lightX * lightX + lightZ * lightZ) + 520 * Math.abs(lightY) + 64;
		// The middle of the picture sits on a grid of 64 blocks, so that pictures drawn from near the same place lay their
		// texels over the ground the same way.
		building.centreX = Math.floor(cameraX / 64) * 64 + 32;
		building.centreY = 96;
		building.centreZ = Math.floor(cameraZ / 64) * 64 + 32;
		building.meshVersion = meshVersion;
		shadowList.chosen.clear();
		double radius = building.radius;
		for (Patch patch : patches.values()) {
			if (!patch.drawable() || patch.quads == 0)
				continue;
			// a patch with whole finer patches over all of it would only cast their shadows again, more coarsely
			if (patch.level > 0 && replaced(patch))
				continue;
			double size = patch.blocks();
			if (FarRings.nearest(building.centreX, building.centreZ, patch.x * size, patch.z * size, size) > radius)
				continue;
			shadowList.chosen.add(patch);
		}
		shadowNext = 0;
		shadowBuilding = true;
		device.clearDepth(shadowTarget[1 - shadowShown], 1);
	}

	private boolean replaced(Patch patch) {
		for (int quarter = 0; quarter < 4; quarter++) {
			Patch child = patch.children[quarter];
			if (child == null || !child.drawable() || !child.whole())
				return false;
		}
		return true;
	}

	/** From a position relative to the camera, as it is now, to a picture's own square. */
	private void matrix(ShadowView view, Matrix4f into) {
		float lx = view.lightX, ly = view.lightY, lz = view.lightZ;
		// across the picture: level, and square to the light; up it: square to both. Turned about the light by the same
		// 37 degrees as the near maps, so that the edges of blocks' shadows cross the texels at a slant
		// (TerrainRenderer.updateShadow says why).
		float length = (float) Math.sqrt(lx * lx + lz * lz);
		float ax = length < 1.0e-4f ? 1 : -lz / length, ay = 0, az = length < 1.0e-4f ? 0 : lx / length;
		float bx = ly * az - lz * ay, by = lz * ax - lx * az, bz = lx * ay - ly * ax;
		float cos = (float) Math.cos(Math.toRadians(37)), sin = (float) Math.sin(Math.toRadians(37));
		float rx = ax * cos + bx * sin, ry = ay * cos + by * sin, rz = az * cos + bz * sin;
		float ux = bx * cos - ax * sin, uy = by * cos - ay * sin, uz = bz * cos - az * sin;
		float r = view.radius, d = view.depth;
		// where the camera is from the picture's middle
		double fromX = cameraX - view.centreX, fromY = cameraY - view.centreY, fromZ = cameraZ - view.centreZ;
		float shiftX = (float) (fromX * rx + fromY * ry + fromZ * rz), shiftY = (float) (fromX * ux + fromY * uy + fromZ * uz),
			shiftZ = (float) -(fromX * lx + fromY * ly + fromZ * lz);
		// depth grows away from the sun
		into.set(rx / r, ux / r, -lx / d, 0, ry / r, uy / r, -ly / d, 0, rz / r, uz / r, -lz / d, 0, shiftX / r, shiftY / r, shiftZ / d, 1);
	}

	/** Whether there is a far shadow map to read this frame. */
	public boolean shadowReady() {
		return shadowValid;
	}

	/** The far shadow map to read; only while {@link #shadowReady}. */
	public GpuTexture shadowTexture() {
		return shadowDepth[shadowShown];
	}

	/** From a position relative to the camera to the far shadow map being read. */
	public Matrix4fc shadowMatrix() {
		return shadowMatrix;
	}

	public int shadowSize() {
		return SHADOW_SIZE;
	}

	/** How many blocks of ground one texel of the far shadow map covers. */
	public float shadowTexelBlocks() {
		return 2 * shown.radius / SHADOW_SIZE;
	}

	/**
	 * What was drawn into the G-buffer last frame, on one short line for the logs (the dev remote's "report"): patches,
	 * commands and calls, triangles sent and those turned away not sent, and curtains not sent.
	 */
	public String describeDrawn() {
		if (!on)
			return "off";
		return String.format(Locale.ROOT, "%d patches, %d commands in %d calls, %,d triangles sent, %,d turned away not sent, %,d of curtains not cut not sent",
			patchesDrawn, viewList.commandCount, drawCalls, trianglesDrawn, trianglesTurned, curtainsLeft);
	}

	/**
	 * Far terrain's state in words, for the overlay and the logs. The "most" figures are of the time since this was last
	 * asked.
	 */
	public String describe() {
		if (!on)
			return "off";
		long mostBytes = uploadedMost;
		double mostMillis = uploadMillisMost;
		uploadedMost = 0;
		uploadMillisMost = 0;
		int ready = 0, whole = 0, dirty = 0;
		int[] byLevel = new int[FarTileKey.MAX_LEVEL + 1];
		for (Patch patch : patches.values()) {
			if (patch.meshed)
				ready++;
			if (patch.whole())
				whole++;
			if (patch.wanted && (patch.dirty || patch.inFlight))
				dirty++;
			if (patch.drawable() && patch.quads > 0)
				byLevel[patch.level]++;
		}
		StringBuilder levels = new StringBuilder();
		for (int level = 0; level < byLevel.length; level++)
			if (byLevel[level] > 0)
				levels.append(levels.length() > 0 ? ", " : "").append(byLevel[level]).append(" of level ").append(level);
		String inRays = "";
		if (rays != null) {
			int given = 0, shown = 0, partly = 0;
			for (Patch patch : patches.values()) {
				given += patch.inRays ? 1 : 0;
				shown += patch.inRays && patch.rayHow > com.comedymonkey.aetheris.terrain.SunTracer.FAR_HIDDEN ? 1 : 0;
				partly += patch.inRays && patch.rayHow == com.comedymonkey.aetheris.terrain.SunTracer.FAR_PARTLY_COVERED ? 1 : 0;
			}
			inRays = String.format(Locale.ROOT, "; in the rays' world: %d patches given, %d shown (%d with the game's terrain in part of them), %d asked for, none to meet within %.0f blocks",
				given, shown, partly, rayCandidates.size(), rayClear);
		}
		return String.format(Locale.ROOT,
			"%d patches wanted (%d meshed, %d whole, %d waiting; with ground: %s); %d drawn in %d calls, %,d triangles (%d patches with nothing left out of them; "
				+ "%,d triangles turned away not sent); held %,d quads, %.1f MB of %.1f MB in %d buffers; "
				+ "%d threads, %.2f ms a patch to mesh, %d meshed; sent %.1f KB last frame (most %.1f KB), %.3f ms a frame sending (most %.3f); "
				+ "far shadow map %s, drawn %d times; detail to %d blocks, reach %d%s",
			patchesHeld, ready, whole, dirty, levels, patchesDrawn, drawCalls, trianglesDrawn, patchesWhole, trianglesTurned, quadsHeld, arena.usedBytes() / 1048576.0,
			arena.capacityBytes() / 1048576.0,
			arena.blockCount(), workerCount, meshMillis, meshed, uploadedLastFrame / 1024.0, mostBytes / 1024.0, uploadMillis, mostMillis,
			shadowValid ? "in use" : "not ready", shadowBuilds, rings.detail(), rings.reach(), inRays);
	}

	@Override
	public void close() {
		for (Patch patch : patches.values())
			patch.cancelled = true;
		stopListening();
		if (workers != null)
			workers.shutdownNow();
		for (int i = 0; i < 2; i++)
			if (shadowDepth[i] != null) {
				shadowTarget[i].close();
				shadowDepth[i].close();
			}
		viewList.close();
		shadowList.close();
		if (uploads != null) {
			coverBuffer.close();
			uploads.close();
		}
		arena.close();
		layout.close();
		program.close();
		wholeProgram.close();
		shadowProgram.close();
	}
}
