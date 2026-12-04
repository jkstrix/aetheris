package com.comedymonkey.aetheris.far.store;

import java.util.Arrays;

import com.comedymonkey.aetheris.far.FarTile;
import com.comedymonkey.aetheris.far.FarTileKey;

/**
 * Makes a tile from the four tiles of the level below: each of its columns stands for two by two of theirs.
 * <p>
 * This is where far terrain is kept from looking melted, so the rule is written out in full. The thought behind it is
 * that a column of the coarser tile is a cell twice as wide, and should be solid where the cell is mostly solid and
 * open where it is mostly open, at every height separately. Taking the highest of the four columns instead would grow
 * every tree and tower into a block the width of the cell, level after level, until the horizon was pillars; taking a
 * mean height would turn a cliff into a ramp and fill the air under a tree's crown.
 *
 * <h2>The rule</h2>
 * For one column of the new tile, with the four columns under it:
 * <ol>
 * <li><b>Cut the height into slabs</b> at every top and bottom of every run of the four. Within a slab each of the four
 * is solid throughout or open throughout.</li>
 * <li><b>Count.</b> A slab solid in three or four of the columns stays solid. A slab solid in one or none becomes open:
 * something that fills a quarter of the cell or less is not the cell. So a lone tower, a tree trunk and a single tall
 * column do not become a pillar the width of the cell; they go, and what is around them stays as it was.</li>
 * <li><b>Two of four is a tie</b>, settled in this order:
 * <ul>
 * <li>if either solid column is made of something built ({@link FarTile#MATERIAL_BUILT}) there, the slab stays: a wall
 * along the cell, or half a house, is kept;</li>
 * <li>if either solid column is water there, the slab stays, and if either open column has water as the next thing
 * below the slab, the slab goes: either way the water wins, so a river two blocks wide and a shoreline through the
 * middle of a cell stay water, and water is never lifted or buried by the land beside it;</li>
 * <li>otherwise the slab stays when the new tile's level is odd and goes when it is even. Always keeping ties would
 * push every slope up by half a column at each level, and always dropping them would push it down; alternating keeps
 * the ground where it is over many levels, and keeps the step between one level of detail and the next small.</li>
 * </ul></li>
 * <li><b>Gaps are kept.</b> The slabs that stay form bodies with open air between them: a crown above the ground, an
 * overhang above a beach, the roof of a cave mouth. A gap is closed only when it is shorter than a sixteenth of the
 * column's width (so never below level 5, and a 16-block gap survives to the coarsest level): by then it is thinner
 * than a line in a cell that is itself a few pixels wide. A closed gap is filled by whatever is above it.</li>
 * <li><b>What each body is made of.</b> Seen from above, each of the four columns shows one run to the sky through the
 * gap over this body: its highest run below the body above. Those four vote on the material of the body's top, the
 * most common winning; a tie goes to something built, then to water, then to the run whose top is nearest the body's
 * top. So grass with one tree on it stays grass, and a cell that is three parts lake is lake.
 * The rest of the body is copied, not blended, from one of the four columns: one that is solid at the body's top and,
 * if there is one, has the winning material there. Its runs are taken as they are, cut to the body, and any hole in it
 * that the count filled is filled by the run above the hole. Copying one real column keeps the layers a viewer sees in
 * a cliff face (a block of grass, three of earth, then stone) at their true thickness, and makes no new materials.
 * Light comes with the runs copied; the top run's comes from the column that won the vote.</li>
 * </ol>
 * Four identical columns give that column back unchanged, so flat ground, open sea and anything already as coarse as
 * its level come through every level exactly.
 * <p>
 * <b>Over a void</b> (a dimension with no sky and no ceiling: the End; {@code voidBelow}), islands float over nothing, and
 * the count wore every island's edge away at each level until the small ones were gone (the owner, 2026-12-04). There a
 * slab solid in one of the four stays unless what is solid there is foliage, and a tie always stays: an island keeps at
 * least its footprint, rounded up to the coarser cells, and comes through every level; it does not grow beyond that, as
 * a column is solid only where its own four have something. Foliage (chorus plants) is counted as everywhere else, so a
 * thin stalk does not become a pillar the width of the cell.
 *
 * <h2>What follows from it</h2>
 * A tree's crown, five blocks across, covers whole cells at level 1 and is kept with the air under it; at level 2 it is
 * one cell at most, and by level 3 a lone tree is gone while a forest's canopy, being everywhere, stays as a layer of
 * leaves above the ground with the gap between. A cliff stays a cliff: a column of the new tile is at the height of
 * the top or of the bottom, never between, with the top's own material on it. A beach keeps its water at the water's
 * height. Detail narrower than half a cell is lost, which is the price of the cell; it is lost by vanishing, not by
 * smearing.
 */
final class FarReducer {
	private static final int Y_MASK = 0x1FFF;
	/** Above any run's top. */
	private static final int SKY = Y_MASK + 1;
	private static final long LIGHT_BITS = 0xFFL << 42, BOTTOM_BITS = Y_MASK;
	private static final int HALF = FarTile.SIZE / 2;
	/** A slab's cover is one bit for each of the four columns that is solid in it, and this bit when the slab stays. */
	private static final int KEPT = 16;

	/** What one thread reuses from tile to tile. */
	private static final class Scratch {
		/** Whether the tile being made is over a void (see the class comment). */
		boolean voidBelow;
		long[] runs = new long[4096];
		int runCount;
		final int[] starts = new int[FarTile.COLUMNS + 1];
		long[] palette = new long[64];
		int paletteCount;
		/** The palette's index: a material in tableKeys[i] has the index tableValues[i] - 1. Open addressing; zero is an empty place. */
		long[] tableKeys = new long[256];
		int[] tableValues = new int[256];
		/** For each source tile (the four children, then the tile being replaced): its material index to the new index plus one. */
		final int[][] remap = new int[5][64];
		int[] edges = new int[128];
		byte[] cover = new byte[128];
		/** The four columns' runs: where each starts and ends, and three places that move down them as the slabs are gone through. */
		final int[] first = new int[4], end = new int[4], counting = new int[4], voting = new int[4], copying = new int[4];

		void reset(FarTile[] children, FarTile previous) {
			runCount = 0;
			paletteCount = 0;
			Arrays.fill(tableValues, 0);
			for (int i = 0; i < 5; i++) {
				FarTile source = i < 4 ? children[i] : previous;
				if (source == null)
					continue;
				if (remap[i].length < source.materialCount())
					remap[i] = new int[source.materialCount()];
				else
					Arrays.fill(remap[i], 0, source.materialCount(), 0);
			}
		}

		/** The new tile's index for a material of one of the sources. */
		int material(int source, FarTile tile, int index) {
			int known = remap[source][index];
			if (known == 0)
				remap[source][index] = known = intern(tile.material(index)) + 1;
			return known - 1;
		}

		private int intern(long material) {
			int mask = tableKeys.length - 1;
			int at = (int) (material * 0x9E3779B97F4A7C15L >>> 40) & mask;
			while (tableValues[at] != 0) {
				if (tableKeys[at] == material)
					return tableValues[at] - 1;
				at = at + 1 & mask;
			}
			if (paletteCount > 0xFFFF)
				throw new IllegalStateException("more materials than a far terrain tile can hold");
			if (paletteCount == palette.length)
				palette = Arrays.copyOf(palette, paletteCount * 2);
			palette[paletteCount] = material;
			tableKeys[at] = material;
			tableValues[at] = ++paletteCount;
			if (paletteCount * 2 > tableKeys.length)
				growTable();
			return paletteCount - 1;
		}

		private void growTable() {
			tableKeys = new long[tableKeys.length * 2];
			tableValues = new int[tableKeys.length];
			int mask = tableKeys.length - 1;
			for (int i = 0; i < paletteCount; i++) {
				int at = (int) (palette[i] * 0x9E3779B97F4A7C15L >>> 40) & mask;
				while (tableValues[at] != 0)
					at = at + 1 & mask;
				tableKeys[at] = palette[i];
				tableValues[at] = i + 1;
			}
		}

		void push(long run) {
			if (runCount == runs.length)
				runs = Arrays.copyOf(runs, runCount * 2);
			runs[runCount++] = run;
		}
	}

	private static final ThreadLocal<Scratch> SCRATCH = ThreadLocal.withInitial(Scratch::new);

	private FarReducer() {}

	/**
	 * @param children the four tiles of the level below, in {@link FarTileKey#child} order; null where there is none, or
	 *                 where the quarter is to be kept from {@code previous}
	 * @param previous the tile being replaced, or null: where a child is null, its quarter is copied from this
	 * @return the tile for {@code key}. Its arrays are its own
	 */
	static FarTile reduce(FarTileKey key, FarTile[] children, FarTile previous, long stamp, byte kind) {
		return reduce(key, children, previous, stamp, kind, false);
	}

	/** As {@link #reduce(FarTileKey, FarTile[], FarTile, long, byte)}, over a void or not (see the class comment). */
	static FarTile reduce(FarTileKey key, FarTile[] children, FarTile previous, long stamp, byte kind, boolean voidBelow) {
		Scratch scratch = SCRATCH.get();
		scratch.voidBelow = voidBelow;
		scratch.reset(children, previous);
		int level = key.level();
		for (int z = 0; z < FarTile.SIZE; z++)
			for (int x = 0; x < FarTile.SIZE; x++) {
				scratch.starts[z * FarTile.SIZE + x] = scratch.runCount;
				int quarter = x / HALF | z / HALF << 1;
				FarTile child = children[quarter];
				if (child != null)
					column(scratch, child, quarter, x % HALF * 2, z % HALF * 2, level);
				else if (previous != null)
					for (int i = previous.start(x, z), end = previous.end(x, z); i < end; i++) {
						long run = previous.run(i);
						scratch.push(run & (LIGHT_BITS | 0x3FFFFFFL) | (long) scratch.material(4, previous, FarTile.materialOf(run)) << 26);
					}
			}
		scratch.starts[FarTile.COLUMNS] = scratch.runCount;
		return new FarTile(key, scratch.starts.clone(), Arrays.copyOf(scratch.runs, scratch.runCount), Arrays.copyOf(scratch.palette, scratch.paletteCount),
			stamp, kind);
	}

	/** One column of the new tile, from the child's columns (x, z) to (x + 1, z + 1). */
	private static void column(Scratch scratch, FarTile child, int source, int x, int z, int level) {
		long[] runs = child.runs();
		int[] first = scratch.first, end = scratch.end;
		int total = 0;
		for (int k = 0; k < 4; k++) {
			first[k] = child.start(x + (k & 1), z + (k >> 1));
			end[k] = child.end(x + (k & 1), z + (k >> 1));
			total += end[k] - first[k];
		}
		if (total == 0)
			return;
		if (alike(runs, first, end)) {
			for (int i = first[0]; i < end[0]; i++)
				scratch.push(runs[i] & (LIGHT_BITS | 0x3FFFFFFL) | (long) scratch.material(source, child, FarTile.materialOf(runs[i])) << 26);
			return;
		}

		// 1. the slabs: between each two neighbouring heights at which any run starts or ends
		if (scratch.edges.length < total * 2) {
			scratch.edges = new int[total * 4];
			scratch.cover = new byte[total * 4];
		}
		int[] edges = scratch.edges;
		int edgeCount = 0;
		for (int k = 0; k < 4; k++)
			for (int i = first[k]; i < end[k]; i++) {
				edges[edgeCount++] = (int) runs[i] & Y_MASK;
				edges[edgeCount++] = (int) (runs[i] >> 13) & Y_MASK;
			}
		Arrays.sort(edges, 0, edgeCount);
		int unique = 1;
		for (int i = 1; i < edgeCount; i++)
			if (edges[i] != edges[unique - 1])
				edges[unique++] = edges[i];
		int slabs = unique - 1;

		// 2 and 3. which slabs stay, going down, each column's place moving down its runs with the slabs
		byte[] cover = scratch.cover;
		int[] at = scratch.counting;
		System.arraycopy(first, 0, at, 0, 4);
		boolean tiesStay = (level & 1) != 0;
		for (int slab = slabs - 1; slab >= 0; slab--) {
			int top = edges[slab + 1];
			int solid = 0, count = 0;
			for (int k = 0; k < 4; k++) {
				while (at[k] < end[k] && ((int) runs[at[k]] & Y_MASK) >= top)
					at[k]++;
				if (at[k] < end[k] && ((int) (runs[at[k]] >> 13) & Y_MASK) >= top) {
					solid |= 1 << k;
					count++;
				}
			}
			if (count >= 3 || count == 2 && (scratch.voidBelow || tieStays(child, runs, at, end, solid, tiesStay))
				|| count == 1 && scratch.voidBelow && !foliage(child, runs, at, solid))
				solid |= KEPT;
			cover[slab] = (byte) solid;
		}

		// 4. gaps too short to show at this scale are closed
		int shortest = 1 << level >> 4;
		if (shortest > 1)
			for (int slab = slabs - 1; slab >= 0; slab--) {
				if ((cover[slab] & KEPT) != 0 || slab == slabs - 1 || (cover[slab + 1] & KEPT) == 0)
					continue;
				int low = slab;
				while (low >= 0 && (cover[low] & KEPT) == 0)
					low--;
				if (low >= 0 && edges[slab + 1] - edges[low + 1] < shortest)
					for (int i = low + 1; i <= slab; i++)
						cover[i] |= KEPT;
				slab = low + 1;
			}

		// 5. each body, from the top down
		System.arraycopy(first, 0, scratch.voting, 0, 4);
		System.arraycopy(first, 0, scratch.copying, 0, 4);
		int ceiling = SKY;
		for (int slab = slabs - 1; slab >= 0; slab--) {
			if ((cover[slab] & KEPT) == 0)
				continue;
			int low = slab;
			while (low > 0 && (cover[low - 1] & KEPT) != 0)
				low--;
			body(scratch, child, source, runs, edges[low], edges[slab + 1], ceiling);
			ceiling = edges[low];
			slab = low;
		}
	}

	/** Whether the four columns have the same runs, which is most of flat ground and all of open water. */
	private static boolean alike(long[] runs, int[] first, int[] end) {
		int count = end[0] - first[0];
		for (int k = 1; k < 4; k++) {
			if (end[k] - first[k] != count)
				return false;
			for (int i = 0; i < count; i++)
				if (runs[first[k] + i] != runs[first[0] + i])
					return false;
		}
		return true;
	}

	/** Whether the one column solid in a slab is foliage there (over a void, the one solid column of a slab stays unless it is). */
	private static boolean foliage(FarTile child, long[] runs, int[] at, int solid) {
		int k = Integer.numberOfTrailingZeros(solid);
		return (FarTile.flags(child.material(FarTile.materialOf(runs[at[k]]))) & FarTile.MATERIAL_FOLIAGE) != 0;
	}

	/** Settles a slab that two of the four columns are solid in. */
	private static boolean tieStays(FarTile child, long[] runs, int[] at, int[] end, int solid, boolean otherwise) {
		int solidFlags = 0, openFlags = 0;
		for (int k = 0; k < 4; k++) {
			if ((solid & 1 << k) != 0)
				solidFlags |= FarTile.flags(child.material(FarTile.materialOf(runs[at[k]])));
			else if (at[k] < end[k])
				// not solid here, so the run it has reached is the next one below the slab
				openFlags |= FarTile.flags(child.material(FarTile.materialOf(runs[at[k]])));
		}
		if ((solidFlags & (FarTile.MATERIAL_BUILT | FarTile.MATERIAL_WATER)) != 0)
			return true;
		if ((openFlags & FarTile.MATERIAL_WATER) != 0)
			return false;
		return otherwise;
	}

	/**
	 * Writes the runs of one body, which is solid from bottom to top.
	 *
	 * @param ceiling the bottom of the body above, or the sky
	 */
	private static void body(Scratch scratch, FarTile child, int source, long[] runs, int bottom, int top, int ceiling) {
		int[] end = scratch.end, voting = scratch.voting, copying = scratch.copying;

		// the vote: each column's highest run under the ceiling that reaches down into this body's height or stands on it
		int winner = -1, winnerVotes = 0, winnerRank = 0, winnerDistance = 0;
		long winnerMaterial = 0;
		for (int k = 0; k < 4; k++) {
			while (voting[k] < end[k] && ((int) runs[voting[k]] & Y_MASK) >= ceiling)
				voting[k]++;
			if (voting[k] == end[k] || ((int) (runs[voting[k]] >> 13) & Y_MASK) <= bottom)
				continue;
			long material = child.material(FarTile.materialOf(runs[voting[k]]));
			int votes = 1;
			for (int other = 0; other < 4; other++)
				if (other != k && voting[other] < end[other]) {
					// a column further on has not been moved under the ceiling yet, so look for its run here
					int i = voting[other];
					while (i < end[other] && ((int) runs[i] & Y_MASK) >= ceiling)
						i++;
					if (i < end[other] && ((int) (runs[i] >> 13) & Y_MASK) > bottom && child.material(FarTile.materialOf(runs[i])) == material)
						votes++;
				}
			int flags = FarTile.flags(material);
			int rank = (flags & FarTile.MATERIAL_BUILT) != 0 ? 2 : (flags & FarTile.MATERIAL_WATER) != 0 ? 1 : 0;
			int distance = Math.abs(((int) (runs[voting[k]] >> 13) & Y_MASK) - top);
			if (winner < 0 || votes > winnerVotes || votes == winnerVotes && (rank > winnerRank || rank == winnerRank && distance < winnerDistance)) {
				winner = k;
				winnerVotes = votes;
				winnerRank = rank;
				winnerDistance = distance;
				winnerMaterial = material;
			}
		}

		// the column to copy: solid at the body's top, and of the winning material there if any is
		int from = -1;
		for (int k = 0; k < 4; k++) {
			while (copying[k] < end[k] && ((int) runs[copying[k]] & Y_MASK) >= top)
				copying[k]++;
			if (copying[k] == end[k] || ((int) (runs[copying[k]] >> 13) & Y_MASK) < top)
				continue;
			if (winner >= 0 && child.material(FarTile.materialOf(runs[copying[k]])) == winnerMaterial) {
				from = k;
				break;
			}
			if (from < 0)
				from = k;
		}
		if (from < 0)
			return;

		int began = scratch.runCount, reached = top;
		for (int i = copying[from]; i < end[from]; i++) {
			long run = runs[i];
			int runTop = (int) (run >> 13) & Y_MASK, runBottom = (int) run & Y_MASK;
			if (runTop <= bottom)
				break;
			if (runTop < reached) {
				// a hole in this column that the count filled: the run above the hole comes down through it
				scratch.runs[scratch.runCount - 1] = scratch.runs[scratch.runCount - 1] & ~BOTTOM_BITS | runTop;
				reached = runTop;
			}
			int cutBottom = Math.max(runBottom, bottom);
			int childMaterial = FarTile.materialOf(run);
			long light = run & LIGHT_BITS;
			if (scratch.runCount == began && winner >= 0 && child.material(childMaterial) != winnerMaterial) {
				// the top is what the vote chose, at this column's thickness
				long won = runs[voting[winner]];
				childMaterial = FarTile.materialOf(won);
				light = won & LIGHT_BITS;
			}
			// only now, so that a material no run ends up using is not given a place in the palette
			int material = scratch.material(source, child, childMaterial);
			long last = scratch.runCount > began ? scratch.runs[scratch.runCount - 1] : 0;
			if (scratch.runCount > began && FarTile.materialOf(last) == material)
				scratch.runs[scratch.runCount - 1] = last & ~BOTTOM_BITS | cutBottom;
			else
				scratch.push(cutBottom | (long) reached << 13 | (long) material << 26 | light);
			reached = cutBottom;
		}
		if (reached > bottom && scratch.runCount > began)
			scratch.runs[scratch.runCount - 1] = scratch.runs[scratch.runCount - 1] & ~BOTTOM_BITS | bottom;
	}
}
