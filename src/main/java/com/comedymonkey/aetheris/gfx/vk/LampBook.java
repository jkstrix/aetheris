package com.comedymonkey.aetheris.gfx.vk;

import static com.comedymonkey.aetheris.gfx.vk.LampArithmetic.placeOf;
import static com.comedymonkey.aetheris.gfx.vk.LampKeeping.APART_AFTER;
import static com.comedymonkey.aetheris.gfx.vk.LampKeeping.FACES_A_FRAME;
import static com.comedymonkey.aetheris.gfx.vk.LampKeeping.NEAR_MARGIN;
import static com.comedymonkey.aetheris.gfx.vk.LampKeeping.NEAR_REACH;
import static com.comedymonkey.aetheris.gfx.vk.LampKeeping.NO_SLOT;
import static com.comedymonkey.aetheris.gfx.vk.LampKeeping.PLACES;
import static com.comedymonkey.aetheris.gfx.vk.LampKeeping.SLOTS;
import static com.comedymonkey.aetheris.gfx.vk.LampKeeping.WHY_MAKING;
import static com.comedymonkey.aetheris.gfx.vk.LampKeeping.WHY_NO_SLOT;
import static com.comedymonkey.aetheris.gfx.vk.LampKeeping.WHY_READY;
import static com.comedymonkey.aetheris.gfx.vk.LampKeeping.WHY_WAITING;
import static com.comedymonkey.aetheris.gfx.vk.LampKeeping.WINDOW_REACH;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.comedymonkey.aetheris.mesh.TerrainVertex;
import com.comedymonkey.aetheris.scene.SectionKey;

/**
 * What the lamps' keeping keeps account of on the CPU (LampKeeping): which sections' bits in the grids of blocks can be
 * believed (the window), and which lamps have pictures and which are to be made (the slots). Plain Java, no Vulkan, and
 * what the model tests exercise; LampKeeping tells it what each frame brings and fills the GPU's buffers from what it
 * says. Its numbers are the shaders' own, LampKeeping's (which puts them into the shaders' text by name), so it stays
 * beside it.
 */
final class LampBook {
	private LampBook() {
	}

	// ---- which sections' bits are known (the window)

	/**
	 * The window of sections round the camera's, and which of them have bits that can be believed. A section's bits are
	 * made again (cleared, and its own quads and its neighbours' marked) when it comes into the window, is built anew or is
	 * let go of; until that is done it and every section beside it are not known (a quad reaches up to two blocks out of its
	 * section: mesh.TerrainVertex's -2 to 18), and nor is a section on the window's edge, whose neighbours beyond it are
	 * not marked.
	 */
	static final class Window {
		static final long NONE = Long.MIN_VALUE;
		/** The section whose bits each place holds, NONE for none yet; and whether they are to be made again. */
		final long[] held = new long[PLACES];
		final boolean[] pending = new boolean[PLACES];
		int centreX, centreY, centreZ;
		boolean placed;

		Window() {
			java.util.Arrays.fill(held, NONE);
		}

		/** The window is round this section now: the places that now stand for other sections are to be made again. */
		void moveTo(int x, int y, int z) {
			if (placed && x == centreX && y == centreY && z == centreZ)
				return;
			placed = true;
			centreX = x;
			centreY = y;
			centreZ = z;
			for (int dx = -WINDOW_REACH; dx <= WINDOW_REACH; dx++)
				for (int dy = -WINDOW_REACH; dy <= WINDOW_REACH; dy++)
					for (int dz = -WINDOW_REACH; dz <= WINDOW_REACH; dz++) {
						long key = SectionKey.pack(x + dx, y + dy, z + dz);
						int place = placeOf(x + dx, y + dy, z + dz);
						if (held[place] != key) {
							held[place] = key;
							pending[place] = true;
						}
					}
		}

		/** Whether a section is in the window. */
		boolean holds(long key) {
			return placed && Math.abs(SectionKey.x(key) - centreX) <= WINDOW_REACH && Math.abs(SectionKey.y(key) - centreY) <= WINDOW_REACH
				&& Math.abs(SectionKey.z(key) - centreZ) <= WINDOW_REACH;
		}

		/** A section built anew or let go of: its bits are to be made again, if it is in the window. */
		void changed(long key) {
			if (holds(key))
				pending[placeOf(SectionKey.x(key), SectionKey.y(key), SectionKey.z(key))] = true;
		}

		/** The sections whose bits are to be made again, nearest the window's middle first, at most {@code most}. */
		long[] chosen(int most) {
			List<long[]> all = new ArrayList<>();
			for (int place = 0; place < PLACES; place++)
				if (pending[place] && held[place] != NONE) {
					long key = held[place];
					long dx = SectionKey.x(key) - centreX, dy = SectionKey.y(key) - centreY, dz = SectionKey.z(key) - centreZ;
					all.add(new long[] {dx * dx + dy * dy + dz * dz, key});
				}
			all.sort((a, b) -> a[0] != b[0] ? Long.compare(a[0], b[0]) : Long.compare(a[1], b[1]));
			long[] chosen = new long[Math.min(most, all.size())];
			for (int i = 0; i < chosen.length; i++)
				chosen[i] = all.get(i)[1];
			return chosen;
		}

		/**
		 * Every section's bits are to be made again: the grids were not fed for a while (LampKeeping.gridsRead), and are
		 * believed again only once made afresh.
		 */
		void redoAll() {
			for (int place = 0; place < PLACES; place++)
				if (held[place] != NONE)
					pending[place] = true;
		}

		/** A section's bits have been made again in this frame's work. */
		void made(long key) {
			if (holds(key))
				pending[placeOf(SectionKey.x(key), SectionKey.y(key), SectionKey.z(key))] = false;
		}

		/**
		 * Which places' bits can be believed, one a place: in the window and not on its edge, made since its section came in
		 * or changed, and none beside it waiting to be made.
		 */
		boolean[] known() {
			boolean[] known = new boolean[PLACES];
			for (int place = 0; place < PLACES; place++) {
				long key = held[place];
				known[place] = key != NONE && !pending[place] && Math.abs(SectionKey.x(key) - centreX) < WINDOW_REACH
					&& Math.abs(SectionKey.y(key) - centreY) < WINDOW_REACH && Math.abs(SectionKey.z(key) - centreZ) < WINDOW_REACH;
			}
			for (int place = 0; place < PLACES; place++)
				if (pending[place] && held[place] != NONE) {
					long key = held[place];
					for (int dx = -1; dx <= 1; dx++)
						for (int dy = -1; dy <= 1; dy++)
							for (int dz = -1; dz <= 1; dz++)
								known[placeOf(SectionKey.x(key) + dx, SectionKey.y(key) + dy, SectionKey.z(key) + dz)] = false;
				}
			return known;
		}
	}

	// ---- which lamps have pictures (the slots)

	/** A lamp, known by where it is (to a sixteenth of a block) and how far its light reaches. */
	record LampKey(long x, long y, long z, int reach) {
		static LampKey of(double x, double y, double z, float reach) {
			return new LampKey(sixteenths(x), sixteenths(y), sixteenths(z), Float.floatToIntBits(reach));
		}

		/**
		 * A place, given as the camera's plus the light's single-precision offset from it, in sixteenths of a block,
		 * rounded half up. The place is first taken to the nearest 4096th of a block: the offset's rounding (a few
		 * millionths of a block, and another few every frame the camera moves) is far less than half of that, so a light
		 * on a 4096th, every place a block's model or a lens offset of so many sixteenths gives, comes out the same every
		 * frame. Rounded straight to sixteenths, a light on an odd number of 32nds (6.5 sixteenths, say) sat on the
		 * rounding's edge, and its key flipped from frame to frame while the camera moved: a new slot and a new picture,
		 * and its rays sent whole as for a moving light (review LMP1). Elsewhere the key is the place rounded to sixteenths,
		 * as before.
		 */
		static long sixteenths(double place) {
			long fine = Math.round(place * 4096);
			return Math.floorDiv(fine + 128, 256);
		}
	}

	/** Why a picture was begun (counted for the report, and by the lamp most often begun again). */
	static final int CAUSE_NEW = 0, CAUSE_SHAPES = 1, CAUSE_TERRAIN = 2, CAUSES = 3;
	/**
	 * For how many frames since the rays last found a surface within its reach a lamp's picture is still worth making
	 * (the GPU tells it three frames late; a lamp turned from for a moment keeps its turn).
	 */
	static final int SEEN_FRAMES = 120;

	/**
	 * A lamp's picture: whose it is; how many of its faces are made (it is read only once all six are, and nothing it was
	 * made from has changed since it was begun); when it was begun and finished; whether it is out of date, and by what:
	 * the shapes near the lamp or the terrain near it not what they were when it was begun (the comparison on the GPU, told
	 * three frames late). And whether the terrain's hash near it is to be worked out again (a section near it built again, or a new lamp) and whether it waits
	 * for a section near it to be built; when the rays last found a surface within its reach, and in how many groups of
	 * the frame's pixels; and why it was begun.
	 */
	static final class Slot {
		LampKey lamp;
		double x, y, z;
		int faces;
		boolean made, staleByShapes, staleByContent, rehash, waiting;
		int begunAt = Integer.MIN_VALUE / 2, madeAt = Integer.MIN_VALUE / 2, usedAt = Integer.MIN_VALUE / 2, wait = 1;
		int seenAt = Integer.MIN_VALUE / 2, seenTiles, cause;
		/**
		 * How many times running its shapes were found changed while its picture was made or soon after it was; and whether
		 * its shapes are put apart (APART_AFTER): left out of its picture and asked of by a ray of their own.
		 */
		int strikes;
		boolean apart;
	}

	/**
	 * Which lamps have pictures, and which are to be made: a lamp seen in two frames running at the same place is given a
	 * slot (one that moves never is); the slot least lately used goes to a new lamp when none is free. A picture is to be
	 * made when its slot is new or when the GPU has said that what lies near its lamp is not what lay there when it was
	 * begun; then not again sooner than its wait, which doubles each time the shapes are found changed soon after it was
	 * made (a creature standing by a lamp, its quads moving every frame) and is 1 again once a picture lasts. A section
	 * built again near a lamp has the terrain's hash near it worked out again, and the picture is made again only if that
	 * has changed (open item RT28: in a still street sections were built again several times a frame, their blocks the
	 * same, and every lamp near one had its picture made again and its rays sent whole meanwhile).
	 */
	static final class Slots {
		final Slot[] slots = new Slot[SLOTS];
		final Map<LampKey, Integer> byLamp = new HashMap<>();
		/** The lamps seen last frame, and this frame's so far. */
		java.util.Set<LampKey> seenBefore = new java.util.HashSet<>(), seenNow = new java.util.HashSet<>();
		/** Pictures begun, by why, since the report last asked; and by lamp, for the lamp most often begun again. */
		final int[] begun = new int[CAUSES];
		final Map<LampKey, int[]> begunByLamp = new HashMap<>();

		Slots() {
			for (int i = 0; i < SLOTS; i++)
				slots[i] = new Slot();
		}

		/** The slot for a lamp this frame, or NO_SLOT: one is given only to a lamp seen at the same place the frame before. */
		int slotFor(LampKey lamp, double x, double y, double z, int frame) {
			seenNow.add(lamp);
			Integer found = byLamp.get(lamp);
			if (found != null) {
				slots[found].usedAt = frame;
				return found;
			}
			if (!seenBefore.contains(lamp))
				return NO_SLOT;
			int chosen = NO_SLOT;
			for (int i = 0; i < SLOTS; i++) {
				Slot one = slots[i];
				if (one.usedAt == frame)
					continue;
				if (one.lamp == null) {
					chosen = i;
					break;
				}
				if (chosen == NO_SLOT || one.usedAt < slots[chosen].usedAt)
					chosen = i;
			}
			if (chosen == NO_SLOT)
				return NO_SLOT;
			Slot one = slots[chosen];
			if (one.lamp != null)
				byLamp.remove(one.lamp);
			one.lamp = lamp;
			one.x = x;
			one.y = y;
			one.z = z;
			one.made = false;
			one.faces = 0;
			one.staleByShapes = false;
			one.staleByContent = false;
			one.waiting = false;
			// (what lies near a new lamp is worked out before its picture is begun)
			one.rehash = true;
			one.wait = 1;
			one.begunAt = one.madeAt = Integer.MIN_VALUE / 2;
			one.seenAt = Integer.MIN_VALUE / 2;
			one.seenTiles = 0;
			one.strikes = 0;
			one.apart = false;
			one.usedAt = frame;
			byLamp.put(lamp, chosen);
			return chosen;
		}

		/** The frame is over: its lamps are those seen before, for the next. */
		void endFrame() {
			java.util.Set<LampKey> swap = seenBefore;
			seenBefore = seenNow;
			seenNow = swap;
			seenNow.clear();
		}

		/** Whether a slot's lamp's sphere, and so its picture, may hold quads of a section (its box and two blocks round). */
		static boolean near(Slot one, long key) {
			double fromX = SectionKey.x(key) * 16.0 + TerrainVertex.POSITION_MIN, fromY = SectionKey.y(key) * 16.0 + TerrainVertex.POSITION_MIN,
				fromZ = SectionKey.z(key) * 16.0 + TerrainVertex.POSITION_MIN;
			double toX = SectionKey.x(key) * 16.0 + TerrainVertex.POSITION_MAX, toY = SectionKey.y(key) * 16.0 + TerrainVertex.POSITION_MAX,
				toZ = SectionKey.z(key) * 16.0 + TerrainVertex.POSITION_MAX;
			double r = NEAR_REACH + NEAR_MARGIN;
			return one.lamp != null && one.x + r >= fromX && one.x - r <= toX && one.y + r >= fromY && one.y - r <= toY && one.z + r >= fromZ && one.z - r <= toZ;
		}

		/**
		 * The sections a slot's picture may hold quads of (near): those whose box and two blocks round it come within its
		 * lamp's sphere, at most two each way.
		 */
		long[] sectionsNear(int slot) {
			Slot one = slots[slot];
			double r = NEAR_REACH + NEAR_MARGIN;
			int[] low = new int[3], high = new int[3];
			double[] at = {one.x, one.y, one.z};
			for (int a = 0; a < 3; a++) {
				low[a] = (int) Math.ceil((at[a] - r - TerrainVertex.POSITION_MAX) / 16.0);
				high[a] = (int) Math.floor((at[a] + r - TerrainVertex.POSITION_MIN) / 16.0);
			}
			List<Long> found = new ArrayList<>();
			for (int sx = low[0]; sx <= high[0]; sx++)
				for (int sy = low[1]; sy <= high[1]; sy++)
					for (int sz = low[2]; sz <= high[2]; sz++)
						found.add(SectionKey.pack(sx, sy, sz));
			long[] keys = new long[found.size()];
			for (int i = 0; i < keys.length; i++)
				keys[i] = found.get(i);
			return keys;
		}

		/**
		 * A section has changed (built anew, stored again or let go of): every picture whose lamp's sphere its quads may
		 * reach into has the terrain's hash near it worked out again before it is next read, and is made again only if that
		 * has changed (the comparison, on the GPU).
		 */
		void sectionChanged(long key) {
			for (Slot one : slots)
				if (near(one, key))
					one.rehash = true;
		}

		/**
		 * The GPU has said (of frame {@code told}) that slot {@code slot}'s picture was begun with other shapes near the lamp
		 * than lie there now: it is to be made again, not sooner than its wait (which doubles if it was found out of date soon
		 * after it was finished: a creature standing by a lamp, its quads moving every frame; and is 1 again once one lasts).
		 */
		void shapesChanged(int slot, int told) {
			Slot one = slots[slot];
			// (a picture begun in that frame or after was begun with the shapes as they were then, or later: the comparison
			// that frame came before its first face; and one not yet begun has nothing to be out of date)
			if (one.lamp == null || told <= one.begunAt || !begun(one))
				return;
			one.staleByShapes = true;
			if (one.made)
				one.wait = told - one.madeAt < 32 ? Math.min(one.wait * 2, 256) : 1;
			// (found changed before it was finished, or soon after: its shapes keep moving, and after APART_AFTER times running
			// they are put apart; a picture that lasted puts the count back)
			one.strikes = !one.made || told - one.madeAt < 32 ? one.strikes + 1 : 0;
			if (one.strikes >= APART_AFTER)
				one.apart = true;
		}

		/** Whether a slot's lamp has its shapes apart this frame. */
		boolean apart(int slot) {
			return slots[slot].lamp != null && slots[slot].apart;
		}

		/** How many lamps have their shapes apart. */
		int apartCount() {
			int count = 0;
			for (Slot one : slots)
				count += one.lamp != null && one.apart ? 1 : 0;
			return count;
		}

		/** Where the first few lamps with their shapes apart are, for the report. */
		String apartPlaces() {
			StringBuilder places = new StringBuilder();
			int listed = 0;
			for (Slot one : slots)
				if (one.lamp != null && one.apart && listed++ < 4)
					places.append(listed == 1 ? " (" : ", ").append(String.format(java.util.Locale.ROOT, "%.2f %.2f %.2f", one.x, one.y, one.z));
			return listed == 0 ? "" : places.append(listed > 4 ? ", ...)" : ")").toString();
		}

		/**
		 * The GPU has said (of frame {@code told}) that slot {@code slot}'s picture was begun with other terrain near the lamp
		 * than lies there now (a block placed or broken by it): it is to be made again. (Not waiting longer each time, as for
		 * the shapes: terrain changes when someone changes it, not every frame.)
		 */
		void terrainChanged(int slot, int told) {
			Slot one = slots[slot];
			if (one.lamp == null || told <= one.begunAt || !begun(one))
				return;
			one.staleByContent = true;
		}

		/** Whether a slot's picture has been begun (made, or a face of it made). */
		private static boolean begun(Slot one) {
			return one.made || one.faces > 0;
		}

		/** The rays found a surface within this slot's lamp's reach in so many groups of the frame's pixels, in frame {@code told}. */
		void seen(int slot, int told, int tiles) {
			Slot one = slots[slot];
			if (one.lamp == null || tiles <= 0 || told < one.seenAt)
				return;
			one.seenAt = told;
			one.seenTiles = tiles;
		}

		/** Whether anything on the screen has been within a slot's lamp's reach lately (seen). */
		boolean seenLately(int slot, int frame) {
			return frame - slots[slot].seenAt <= SEEN_FRAMES;
		}

		/**
		 * The pictures of this frame's lights whose terrain near them is to be looked at again (a section near them changed,
		 * or the lamp is new): for each, unless a section near it is waiting to be built (the rays' world does not yet hold
		 * what it will, and the picture is not read meanwhile), {@code list} lists the jobs that hash the terrain near it and
		 * says whether there was room; those looked at are returned, the rest wait.
		 *
		 * @param slotOf  each light's picture this frame, NO_SLOT for none
		 * @param waiting whether a section's new mesh waits to be built
		 */
		List<Integer> lookAt(int[] slotOf, java.util.function.LongPredicate waiting, java.util.function.IntPredicate list) {
			List<Integer> looked = new ArrayList<>();
			java.util.Set<Integer> seen = new java.util.HashSet<>();
			for (int s : slotOf) {
				if (s == NO_SLOT || !seen.add(s))
					continue;
				Slot one = slots[s];
				one.waiting = false;
				if (!one.rehash)
					continue;
				for (long key : sectionsNear(s))
					one.waiting |= waiting.test(key);
				if (one.waiting || !list.test(s)) {
					one.waiting = true;
					continue;
				}
				lookedAt(s);
				looked.add(s);
			}
			return looked;
		}

		/**
		 * The faces of pictures to make this frame, {light, slot, face} each: FACES_A_FRAME at most, each picture finished
		 * before the next is begun. Those whose lamps light the most of the screen first, as the rays last told (groups of
		 * pixels with a surface within the lamp's reach), then the nearest; and a picture is begun only for a lamp something
		 * on the screen has lately been within the reach of: one that lights nothing to be seen has nothing for a picture to
		 * save (open item RT28: over a lake with the street out of sight its pictures were kept and made again).
		 *
		 * @param lightPlaces each light's place relative to the camera and its reach, four numbers a light
		 */
		List<int[]> chooseFaces(int[] slotOf, float[] lightPlaces, int lights, int frame) {
			List<int[]> toMake = new ArrayList<>();
			for (int i = 0; i < lights; i++) {
				int s = slotOf[i];
				if (s == NO_SLOT || !wanted(s, frame))
					continue;
				Slot one = slots[s];
				boolean going = one.faces > 0 && one.faces < 6;
				if (!going && !seenLately(s, frame))
					continue;
				float lx = lightPlaces[i * 4], ly = lightPlaces[i * 4 + 1], lz = lightPlaces[i * 4 + 2];
				toMake.add(new int[] {i, s, (int) Math.min(lx * lx + ly * ly + lz * lz, Integer.MAX_VALUE), going ? Integer.MAX_VALUE : one.seenTiles});
			}
			toMake.sort((a, b) -> a[3] != b[3] ? Integer.compare(b[3], a[3]) : Integer.compare(a[2], b[2]));
			List<int[]> faces = new ArrayList<>();
			for (int[] one : toMake)
				while (faces.size() < FACES_A_FRAME && wanted(one[1], frame))
					faces.add(new int[] {one[0], one[1], nextFace(one[1], frame)});
			return faces;
		}

		/**
		 * What lies near a slot's lamp is being looked at again this frame (the terrain's hash near it, worked out before
		 * anything of the frame reads it): its picture may be read and made again as the comparison then says.
		 */
		void lookedAt(int slot) {
			slots[slot].rehash = false;
			slots[slot].waiting = false;
		}

		/** Whether a face of a slot's picture is to be made this frame: one begun and going on, or one to be begun. */
		boolean wanted(int slot, int frame) {
			Slot one = slots[slot];
			if (one.lamp == null || one.waiting || one.rehash)
				return false;
			boolean stale = one.staleByShapes || one.staleByContent;
			if (one.faces > 0 && one.faces < 6 && !stale)
				return true;
			return (!one.made || stale) && frame - one.madeAt >= one.wait;
		}

		/**
		 * The face of a slot's picture to make this frame (wanted must have said so): the next of one going on, or the first
		 * of one begun now (what was out of date is forgotten: it is made from what is there now).
		 */
		int nextFace(int slot, int frame) {
			Slot one = slots[slot];
			if (one.faces >= 6 || one.faces == 0 || one.staleByShapes || one.staleByContent) {
				int cause = one.staleByShapes ? CAUSE_SHAPES : one.staleByContent ? CAUSE_TERRAIN : CAUSE_NEW;
				one.cause = cause;
				begun[cause]++;
				begunByLamp.computeIfAbsent(one.lamp, lamp -> new int[CAUSES])[cause]++;
				one.faces = 0;
				one.made = false;
				one.staleByShapes = false;
				one.staleByContent = false;
				one.begunAt = frame;
			}
			int face = one.faces++;
			if (one.faces == 6) {
				one.made = true;
				one.madeAt = frame;
			}
			return face;
		}

		/** Whether a slot's picture may be read this frame, as far as the CPU can tell (what lies near it is compared on the GPU). */
		boolean ready(int slot) {
			Slot one = slots[slot];
			return one.lamp != null && one.made && !one.waiting && !one.rehash;
		}

		/** Why a slot's picture may not be read this frame (WHY_), as far as the CPU can tell; WHY_READY where it may. */
		int why(int slot) {
			if (slot == NO_SLOT)
				return WHY_NO_SLOT;
			Slot one = slots[slot];
			if (one.lamp == null)
				return WHY_NO_SLOT;
			if (one.waiting || one.rehash)
				return WHY_WAITING;
			return one.made ? WHY_READY : WHY_MAKING;
		}

		/** The lamp most often begun again since last asked, said in a few words, and those counts forgotten; "none" for none. */
		String mostBegun() {
			LampKey worst = null;
			int most = 0;
			for (Map.Entry<LampKey, int[]> entry : begunByLamp.entrySet()) {
				int[] counts = entry.getValue();
				int again = counts[CAUSE_SHAPES] + counts[CAUSE_TERRAIN];
				if (again > most) {
					most = again;
					worst = entry.getKey();
				}
			}
			String said = "none";
			if (worst != null) {
				int[] counts = begunByLamp.get(worst);
				said = String.format(java.util.Locale.ROOT, "the lamp at %.2f %.2f %.2f, %d times (shapes %d, terrain %d)", worst.x() / 16.0, worst.y() / 16.0,
					worst.z() / 16.0, most, counts[CAUSE_SHAPES], counts[CAUSE_TERRAIN]);
			}
			begunByLamp.clear();
			return said;
		}
	}
}
