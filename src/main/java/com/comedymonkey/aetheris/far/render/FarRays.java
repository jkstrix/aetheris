package com.comedymonkey.aetheris.far.render;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Far terrain in the rays' world (docs/phases/14-far-terrain-in-the-ray-scene.md): which of far terrain's patches the
 * tracer holds, and how each is shown there; the patches' quads given to it as the workers make them, and let go of
 * when a patch leaves; and the cover the tracer is told every frame. The patches themselves, the workers and the cover
 * are far terrain's (FarTerrainRenderer), which this reads as it stands and asks for the quads of the patches it wants.
 */
final class FarRays {
	private final FarTerrainRenderer far;
	/** clearBlocks as it was last worked out, and from what. */
	private float clearKnown;
	private int clearCoverVersion = -1;
	private float clearCovers = Float.NaN;
	// far terrain in the rays' world (setTracer): the tracer it is given to, null for none; a number that goes up each time
	// that changes, so that quads made for one tracer are not given to the next; what the patches' place there was last
	// worked out from, the highest block of what is shown there, and how near the camera there is none (farCover)
	private com.comedymonkey.aetheris.terrain.SunTracer rays;
	private int rayLink, rayMeshVersion = -1, rayCoverVersion = -1, raySelectVersion = -1, rayLinkSeen = -1;
	private boolean raysHeldBack;
	private float rayTop = Float.NEGATIVE_INFINITY, rayClear;
	private final List<FarTerrainRenderer.Patch> rayCandidates = new ArrayList<>();

	FarRays(FarTerrainRenderer far) {
		this.far = far;
	}

	/**
	 * Sets, or with null takes away, the ray tracer far terrain is given to, so that it casts traced shadows and is mirrored
	 * by traced reflections. The patches in the rays' world are those drawn, less those a finer patch has wholly taken
	 * over and those the game's own terrain is drawn over entirely; each is given as far.render.FarRayMesh makes it, from a
	 * worker, and let go of when it leaves (after the same while a patch no longer wanted is kept). Everything given to the
	 * old tracer is let go of there first: a tracer about to be closed is still open when this is called.
	 */
	void setTracer(com.comedymonkey.aetheris.terrain.SunTracer tracer) {
		if (tracer == rays)
			return;
		for (FarTerrainRenderer.Patch patch : far.patches.values()) {
			release(patch);
			patch.rayAsked = false;
			patch.rayHow = -1;
		}
		if (rays != null)
			rays.farCover(null, 0, 0, 0);
		rays = tracer;
		rayLink++;
		rayTop = Float.NEGATIVE_INFINITY;
	}

	/** The tracer far terrain is given to, or null for none. */
	com.comedymonkey.aetheris.terrain.SunTracer tracer() {
		return rays;
	}

	/** The number of the tracer quads are made for now, given with each job so that quads made for one are not given to the next. */
	int link() {
		return rayLink;
	}

	/** Patches waiting to be meshed only for the rays' world. */
	int waiting() {
		return rayCandidates.size();
	}

	/** Every patch has been let go of: the tracer is told there is no cover. */
	void dropCover() {
		if (rays != null)
			rays.farCover(null, 0, 0, 0);
	}

	void release(FarTerrainRenderer.Patch patch) {
		if (patch.inRays && rays != null)
			rays.farReleased(patch.key);
		patch.inRays = false;
		patch.rayHow = -1;
		patch.rayUnwantedNanos = 0;
	}

	/** Gives the tracer a patch's quads as a worker made them, if they were made for this tracer and the patch is wanted there. */
	void give(FarTerrainRenderer.Result result) {
		FarTerrainRenderer.Patch patch = result.patch();
		if (rays == null || result.link() != rayLink || patch.cancelled || !raysCurrent(result.version(), patch.drawnVersion))
			return;
		if (result.rays() == null) {
			// (nothing of it is what the tracer holds: tops and water only)
			release(patch);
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
	void update() {
		if (rays == null)
			return;
		if (far.meshVersion != rayMeshVersion || far.coverVersion != rayCoverVersion || far.selectVersion != raySelectVersion || rayLink != rayLinkSeen || raysHeldBack) {
			rayMeshVersion = far.meshVersion;
			rayCoverVersion = far.coverVersion;
			raySelectVersion = far.selectVersion;
			rayLinkSeen = rayLink;
			raysHeldBack = false;
			long now = System.nanoTime();
			float top = Float.NEGATIVE_INFINITY;
			rayCandidates.clear();
			for (FarTerrainRenderer.Patch patch : far.patches.values()) {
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
					if (now - patch.rayUnwantedNanos >= FarTerrainRenderer.KEEP_NANOS)
						release(patch);
					else
						raysHeldBack = true;
				}
			}
			rayTop = top;
			rayClear = clearBlocks();
			rayCandidates.sort(Comparator.comparingDouble(patch -> patch.distance));
		}
		// the quads of those the tracer has not got, nearest first, as the workers have room
		for (int i = 0; i < rayCandidates.size() && far.inFlight < far.workerCount * 3; i++) {
			FarTerrainRenderer.Patch patch = rayCandidates.get(i);
			if (patch.cancelled || patch.inRays || patch.rayAsked || patch.inFlight || patch.dirty)
				continue;
			patch.rayAsked = true;
			far.inFlight++;
			far.ask(patch, patch.version, far.source, true);
		}
		rayCandidates.removeIf(patch -> patch.rayAsked || patch.inRays || patch.cancelled);
		rays.farCover(far.coverBytes, far.coverBlocks(), rayClear, rayTop);
	}

	/**
	 * Whether a patch is to be in the rays' world: it is drawn, and neither wholly taken over by finer patches (it would
	 * only cast their shadows again, coarser) nor wholly under the game's own terrain.
	 */
	private boolean wantedInRays(FarTerrainRenderer.Patch patch) {
		return patch.drawable() && patch.quads > 0 && patch.distance <= far.rings.reach() && !(patch.level > 0 && far.replaced(patch)) && !far.hidden(patch);
	}

	/** Whether the game's own terrain is drawn over some of a patch, near enough that rays must ask where (SunTracer.FAR_PARTLY_COVERED). */
	private boolean partlyCovered(FarTerrainRenderer.Patch patch) {
		if (patch.distance >= far.coverBlocks())
			return false;
		int half = FarTerrainRenderer.COVER_CHUNKS / 2 - 1;
		long chunks = Math.max(1, patch.blocks() >> 4), fromX = patch.x * chunks, fromZ = patch.z * chunks;
		long x0 = Math.max(fromX, far.coverChunkX - half), x1 = Math.min(fromX + chunks - 1, far.coverChunkX + half);
		long z0 = Math.max(fromZ, far.coverChunkZ - half), z1 = Math.min(fromZ + chunks - 1, far.coverChunkZ + half);
		for (long z = z0; z <= z1; z++)
			if (far.coverBits.anyInRow(z, x0, x1))
				return true;
		return false;
	}

	/**
	 * How near the camera, over the ground, there can be no far terrain for a ray to meet: as near as the nearest chunk the
	 * game does not draw, from anywhere in the chunk the camera is in (the cover is worked out again when it moves to
	 * another), and no farther than the cover is asked about.
	 */
	private float clearBlocks() {
		float covers = far.coverBlocks();
		// (it is asked whenever the patches are looked over for the rays, which is most frames while far terrain arrives; it
		// changes only with the cover)
		if (clearCoverVersion == far.coverVersion && Float.compare(clearCovers, covers) == 0)
			return clearKnown;
		clearCoverVersion = far.coverVersion;
		clearCovers = covers;
		double nearest = covers;
		int half = FarTerrainRenderer.COVER_CHUNKS / 2 - 1, most = (int) Math.ceil(covers / 16) + 1;
		for (int dz = -most; dz <= most; dz++)
			for (int dx = -most; dx <= most; dx++) {
				double gapX = Math.max(Math.abs(dx) - 1, 0) * 16.0, gapZ = Math.max(Math.abs(dz) - 1, 0) * 16.0, gap = Math.sqrt(gapX * gapX + gapZ * gapZ);
				if (gap >= nearest)
					continue;
				if (Math.abs(dx) > half || Math.abs(dz) > half || !far.coverBits.covered(far.coverChunkX + dx, far.coverChunkZ + dz))
					nearest = gap;
			}
		clearKnown = (float) nearest;
		return clearKnown;
	}

	/** Far terrain in the rays' world in words, for far terrain's own (FarTerrainRenderer.describe); empty without a tracer. */
	String describe() {
		if (rays == null)
			return "";
		int given = 0, shown = 0, partly = 0;
		for (FarTerrainRenderer.Patch patch : far.patches.values()) {
			given += patch.inRays ? 1 : 0;
			shown += patch.inRays && patch.rayHow > com.comedymonkey.aetheris.terrain.SunTracer.FAR_HIDDEN ? 1 : 0;
			partly += patch.inRays && patch.rayHow == com.comedymonkey.aetheris.terrain.SunTracer.FAR_PARTLY_COVERED ? 1 : 0;
		}
		return String.format(Locale.ROOT, "; in the rays' world: %d patches given, %d shown (%d with the game's terrain in part of them), %d asked for, none to meet within %.0f blocks",
			given, shown, partly, rayCandidates.size(), rayClear);
	}
}
