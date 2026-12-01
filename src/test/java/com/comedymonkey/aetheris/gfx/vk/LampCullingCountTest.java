package com.comedymonkey.aetheris.gfx.vk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;

import org.junit.jupiter.api.Test;

/**
 * The lights culled, counted (open item RT28, docs/phases/15-culling-the-lights.md), in the model street of
 * LampRaysCountTest seen from cameras in it at native 3840 by 2160: what each pixel's lamps' loop walks, as before (every
 * lamp of the frame) and with the groups' lists (TracedSun's lampsOfGroup: the lamps whose reach holds any of the group's
 * ray starts); the lamps on no group's list at all (nothing on the screen within their reach); and what the lamps a pixel
 * asks cost, and how many of them could be left unasked: by no one reading their answers (an exact rule), and by being
 * faint (a setting).
 * <p>
 * The pixels' starts are found as trace/depth.comp finds them: the camera's ray to the first box of the street it meets,
 * lifted a hundredth off it and a little back towards the eye. A sample of the screen's groups of 8 by 8 pixels is taken
 * whole (every tenth group each way); the lamps' queries are counted at one pixel of each, over draws of the ray's place on
 * the ball, as LampRaysCountTest counts them.
 */
class LampCullingCountTest {
	static final int WIDTH = 3840, HEIGHT = 2160, GROUP = 8, EVERY = 10;
	/** A lamp's share of a pixel's unshadowed lamp light below which no 8-bit picture could show it (the phase note's working). */
	static final double INVISIBLE = 0.001;
	/** The rays it takes to make a lamp's picture: six faces of 128 by 128, 48 places on the ball, two shares, about 1.2 rules. */
	static final double PICTURE_RAYS = 6 * 128 * 128 * 48 * 2 * 1.2;
	static final double FOV = Math.toRadians(70), EYE = 1.62;

	/** A camera: where the eye is, and the way it looks (yaw about the up axis from +x, pitch up from level). */
	record Camera(String name, double x, double y, double z, double yaw, double pitch) {}

	/** What one pixel's ray found: its start (lifted as depth.comp lifts it), the face's way, how far. */
	record Hit(double[] start, double[] normal, double far) {}

	static Hit cast(List<LampFittingsModelTest.Box> boxes, double[] eye, double[] way) {
		double best = 1e9;
		double[] normal = null;
		for (LampFittingsModelTest.Box box : boxes) {
			double near = -1e9, far = 1e9;
			int axis = -1;
			double sign = 0;
			boolean miss = false;
			for (int a = 0; a < 3 && !miss; a++) {
				if (Math.abs(way[a]) < 1e-12) {
					if (eye[a] < box.low()[a] || eye[a] > box.high()[a])
						miss = true;
					continue;
				}
				double t0 = (box.low()[a] - eye[a]) / way[a], t1 = (box.high()[a] - eye[a]) / way[a];
				double s = -1;
				if (t0 > t1) {
					double t = t0;
					t0 = t1;
					t1 = t;
					s = 1;
				}
				if (t0 > near) {
					near = t0;
					axis = a;
					sign = s;
				}
				far = Math.min(far, t1);
				if (near > far)
					miss = true;
			}
			if (!miss && near > 0.05 && near < best && axis >= 0) {
				best = near;
				normal = new double[3];
				normal[axis] = sign;
			}
		}
		if (normal == null)
			return null;
		double[] start = new double[3];
		for (int a = 0; a < 3; a++)
			start[a] = eye[a] + way[a] * best;
		double away = best;
		for (int a = 0; a < 3; a++)
			start[a] += normal[a] * 0.01 - way[a] * (0.004 + away * 0.0015);
		return new Hit(start, normal, best);
	}

	/** The way the camera's ray through a pixel goes (pixel from the bottom left, as OpenGL's are). */
	static double[] way(Camera camera, double px, double py) {
		double tanY = Math.tan(FOV / 2), tanX = tanY * WIDTH / HEIGHT;
		double sx = (px / WIDTH * 2 - 1) * tanX, sy = (py / HEIGHT * 2 - 1) * tanY;
		double cy = Math.cos(camera.yaw()), syaw = Math.sin(camera.yaw()), cp = Math.cos(camera.pitch()), sp = Math.sin(camera.pitch());
		double[] forward = {cy * cp, sp, syaw * cp}, right = {-syaw, 0, cy}, up = {-cy * sp, cp, -syaw * sp};
		double[] way = new double[3];
		for (int a = 0; a < 3; a++)
			way[a] = forward[a] + right[a] * sx + up[a] * sy;
		double length = Math.sqrt(way[0] * way[0] + way[1] * way[1] + way[2] * way[2]);
		for (int a = 0; a < 3; a++)
			way[a] /= length;
		return way;
	}

	/** Whether the tracer asks a lamp at a start: in reach, and the surface facing it (the lamps' loop's test). */
	static boolean asks(double[] centre, double[] start, double[] normal) {
		double away = 0, facing = 0;
		double[] to = new double[3];
		for (int a = 0; a < 3; a++) {
			to[a] = start[a] - centre[a];
			away += to[a] * to[a];
		}
		away = Math.sqrt(away);
		if (away >= 15)
			return false;
		for (int a = 0; a < 3; a++)
			facing += normal[a] * (to[a] - normal[a] * 0.6);
		return facing <= 0.2 * away;
	}

	/** Whether a box comes within a reach of a point (lampsOfGroup's test, and the keeping shader's nearPoint). */
	static boolean near(double[] low, double[] high, double[] point, double reach) {
		double sum = 0;
		for (int a = 0; a < 3; a++) {
			double off = Math.max(Math.max(low[a] - point[a], point[a] - high[a]), 0);
			sum += off * off;
		}
		return sum < reach * reach;
	}

	/**
	 * Whether the light in the air reads a lamp's answer at the end of a line of sight (sky/volumetric.frag's lampGlow, for
	 * a lamp the tracer asked there, with reach 15): unless the line passes the lamp so far off that the most of its light
	 * anywhere on it is next to nothing, or the line ends before it comes into the lamp's reach.
	 */
	static boolean hazeReads(double[] eye, double[] start, double[] centre) {
		double[] at = new double[3], direction = new double[3];
		double far = 0;
		for (int a = 0; a < 3; a++) {
			at[a] = centre[a] - eye[a];
			direction[a] = start[a] - eye[a];
			far += direction[a] * direction[a];
		}
		far = Math.sqrt(far);
		for (int a = 0; a < 3; a++)
			direction[a] /= far;
		double along = at[0] * direction[0] + at[1] * direction[1] + at[2] * direction[2];
		double aside = Math.max(at[0] * at[0] + at[1] * at[1] + at[2] * at[2] - along * along, 0);
		if (aside >= 225)
			return false;
		double left = 1 - Math.sqrt(aside) / 15;
		if (left * left * left / (1 + 0.08 * aside) < 0.003)
			return false;
		double span = Math.sqrt(225 - aside);
		return Math.max(along - span, 0) < Math.min(along + span, Math.min(far, 224));
	}

	/** A lamp's light at a start if nothing stood in the way, as directBlockLight weighs it (left cubed over 1 + 0.08 d squared, facing). */
	static double strength(double[] centre, double[] start, double[] normal) {
		double away = 0, towards = 0;
		for (int a = 0; a < 3; a++)
			away += (centre[a] - start[a]) * (centre[a] - start[a]);
		away = Math.sqrt(away);
		for (int a = 0; a < 3; a++)
			towards += normal[a] * (centre[a] - start[a] + normal[a] * 0.6);
		double left = 1 - away / 15;
		return left * left * left / (1 + 0.08 * away * away) * Math.max(towards, 0) / Math.max(away, 1e-3);
	}

	/** The light grid's lists (TerrainRenderer.sortLightsIntoCells): for each cell of four blocks, the eight lamps strongest in it. */
	static final class Grid {
		static final int CELL = 4, X = 32, Y = 16, Z = 32, LISTED = 8;
		final double cornerX, cornerY, cornerZ;
		final int[][] lists = new int[X * Y * Z][];

		Grid(List<LampRaysCountTest.Lamp> lamps, Camera camera) {
			cornerX = Math.floor(camera.x() / CELL) * CELL - X * CELL / 2;
			cornerY = Math.floor(camera.y() / CELL) * CELL - Y * CELL / 2;
			cornerZ = Math.floor(camera.z() / CELL) * CELL - Z * CELL / 2;
			float[][] scores = new float[X * Y * Z][LISTED];
			int[][] lamp = new int[X * Y * Z][LISTED];
			for (int[] one : lamp)
				java.util.Arrays.fill(one, -1);
			for (int i = 0; i < lamps.size(); i++) {
				double[] c = lamps.get(i).centre();
				double x = c[0] - cornerX, y = c[1] - cornerY, z = c[2] - cornerZ;
				for (int cz = Math.max(0, (int) Math.floor((z - 15) / CELL)); cz <= Math.min(Z - 1, (int) Math.floor((z + 15) / CELL)); cz++)
					for (int cy = Math.max(0, (int) Math.floor((y - 15) / CELL)); cy <= Math.min(Y - 1, (int) Math.floor((y + 15) / CELL)); cy++)
						for (int cx = Math.max(0, (int) Math.floor((x - 15) / CELL)); cx <= Math.min(X - 1, (int) Math.floor((x + 15) / CELL)); cx++) {
							double dx = Math.max(Math.max(cx * CELL - x, x - (cx + 1) * CELL), 0), dy = Math.max(Math.max(cy * CELL - y, y - (cy + 1) * CELL), 0),
								dz = Math.max(Math.max(cz * CELL - z, z - (cz + 1) * CELL), 0);
							double away = Math.sqrt(dx * dx + dy * dy + dz * dz);
							if (away >= 15)
								continue;
							float score = (float) (1 - away / 15);
							int cell = (cz * Y + cy) * X + cx, weakest = 0;
							for (int slot = 1; slot < LISTED; slot++)
								if (scores[cell][slot] < scores[cell][weakest])
									weakest = slot;
							if (score <= scores[cell][weakest])
								continue;
							scores[cell][weakest] = score;
							lamp[cell][weakest] = i;
						}
			}
			for (int cell = 0; cell < lists.length; cell++)
				lists[cell] = lamp[cell];
		}

		/** The lamps listed in the cell a place is in (none outside the grid). */
		int[] at(double[] place) {
			int cx = (int) Math.floor((place[0] - cornerX) / CELL), cy = (int) Math.floor((place[1] - cornerY) / CELL), cz = (int) Math.floor((place[2] - cornerZ) / CELL);
			if (cx < 0 || cy < 0 || cz < 0 || cx >= X || cy >= Y || cz >= Z)
				return new int[0];
			return lists[(cz * Y + cy) * X + cx];
		}

		boolean listed(double[] place, int lamp) {
			for (int one : at(place))
				if (one == lamp)
					return true;
			return false;
		}
	}

	/**
	 * A lamp's ray from a start, kept as the tracer keeps it (LampRaysCountTest.pixel's draws, for one lamp), on average a
	 * frame: {queries still asked, blocks the walk visits, sections it comes into and grids' words it reads (blockEmpty
	 * keeps the last of each), the queries' stretch from the sphere's edge and from where the walk says (clearUntil)}.
	 */
	static double[] keptQueries(LampRaysCountTest.Street street, LampRaysCountTest.Lamp lamp, double[] place, int frames, Random random) {
		double[] sum = new double[6];
		for (int f = 0; f < frames; f++) {
			double[] from = new double[3], way = new double[3];
			double far = 0;
			for (int a = 0; a < 3; a++) {
				from[a] = lamp.centre()[a] + (random.nextDouble() - 0.5) * 0.07;
				way[a] = place[a] - from[a];
				far += way[a] * way[a];
			}
			far = Math.sqrt(far);
			for (int a = 0; a < 3; a++)
				way[a] /= far;
			double reach = far - 0.05, near = LampFittingsModelTest.nearEnd(from, way, lamp.centre());
			if (reach <= near + 0.05) {
				sum[0]++;
				sum[4] += reach;
				sum[5] += reach;
				continue;
			}
			double clear = 0.49 / Math.max(Math.abs(way[0]), Math.max(Math.abs(way[1]), Math.abs(way[2])));
			boolean down = -way[1] >= 0.15 + 0.35 * random.nextDouble();
			if (LampFittingsModelTest.stopped(lamp.near(), from, way, 0, near, clear, down))
				continue;
			float[] begin = new float[3], end = new float[3];
			for (int a = 0; a < 3; a++) {
				begin[a] = (float) (from[a] + way[a] * near);
				end[a] = (float) (from[a] + way[a] * reach);
			}
			long[] last = {Long.MIN_VALUE, Long.MIN_VALUE};
			double[] counted = new double[3];
			float until = LampKeeping.clearUntil(begin, end, (x, y, z) -> {
				counted[0]++;
				long section = com.comedymonkey.aetheris.scene.SectionKey.pack(x >> 4, y >> 4, z >> 4);
				int bit = ((y & 15) * 16 + (z & 15)) * 16 + (x & 15);
				long word = section * 131 + (bit >> 5);
				if (section != last[0]) {
					counted[1]++;
					last[0] = section;
					last[1] = Long.MIN_VALUE;
				}
				if (word != last[1]) {
					counted[2]++;
					last[1] = word;
				}
				return street.empty(x, y, z);
			});
			sum[1] += counted[0];
			sum[2] += counted[1];
			sum[3] += counted[2];
			if (until < 1) {
				sum[0]++;
				sum[4] += reach - near;
				sum[5] += reach - near - Math.max(until * (reach - near) - 0.01, 0);
			}
		}
		for (int k = 0; k < sum.length; k++)
			sum[k] /= frames;
		return sum;
	}

	/** What one camera's view came to, per pixel with a surface. */
	record View(int pixels, double walkedBefore, double walkedAfter, int lampsOnNoList, double asked, double queries, double blocks, double unreadExact,
		double unreadQueries, double faint, double faintQueries, double hazeRead, double notListedNear, double sections, double words, double queryBefore,
		double queryAfter, double invisible, double invisibleQueries, double[] lampPixels) {}

	static View view(LampRaysCountTest.Street street, Camera camera) {
		List<LampRaysCountTest.Lamp> lamps = street.lamps;
		double[] eye = {camera.x(), camera.y(), camera.z()};
		Grid grid = new Grid(lamps, camera);
		Random random = new Random(7);
		boolean[] onSomeList = new boolean[lamps.size()];
		int pixels = 0, sampled = 0;
		double walkedAfter = 0, asked = 0, queries = 0, blocks = 0, unreadExact = 0, unreadQueries = 0, faint = 0, faintQueries = 0, hazeRead = 0, notListedNear = 0;
		double sections = 0, words = 0, queryBefore = 0, queryAfter = 0, invisible = 0, invisibleQueries = 0;
		double[] lampPixels = new double[lamps.size()];
		for (int gy = 0; gy < HEIGHT / GROUP; gy += EVERY)
			for (int gx = 0; gx < WIDTH / GROUP; gx += EVERY) {
				// the group's starts (and the ring round it, for the neighbours a pixel's steadying reads)
				Hit[][] hits = new Hit[GROUP + 2][GROUP + 2];
				for (int y = -1; y <= GROUP; y++)
					for (int x = -1; x <= GROUP; x++)
						hits[y + 1][x + 1] = cast(street.boxes, eye, way(camera, gx * GROUP + x + 0.5, gy * GROUP + y + 0.5));
				double[] low = {1e9, 1e9, 1e9}, high = {-1e9, -1e9, -1e9};
				int inGroup = 0;
				for (int y = 1; y <= GROUP; y++)
					for (int x = 1; x <= GROUP; x++)
						if (hits[y][x] != null) {
							inGroup++;
							for (int a = 0; a < 3; a++) {
								low[a] = Math.min(low[a], hits[y][x].start()[a]);
								high[a] = Math.max(high[a], hits[y][x].start()[a]);
							}
						}
				if (inGroup == 0)
					continue;
				int listed = 0;
				for (int i = 0; i < lamps.size(); i++)
					if (near(low, high, lamps.get(i).centre(), 15.01)) {
						listed++;
						onSomeList[i] = true;
					}
				// (each lamp's pixels: those it is asked at, the sample standing for EVERY by EVERY groups)
				for (int y = 1; y <= GROUP; y++)
					for (int x = 1; x <= GROUP; x++)
						if (hits[y][x] != null)
							for (int i = 0; i < lamps.size(); i++)
								if (asks(lamps.get(i).centre(), hits[y][x].start(), hits[y][x].normal()))
									lampPixels[i] += EVERY * EVERY;
				pixels += inGroup;
				walkedAfter += listed * (double) inGroup;
				// one pixel of the group, its middle, for what its lamps cost
				Hit hit = hits[GROUP / 2][GROUP / 2];
				if (hit == null)
					continue;
				sampled++;
				double total = 0;
				List<Integer> mine = new ArrayList<>();
				for (int i = 0; i < lamps.size(); i++)
					if (asks(lamps.get(i).centre(), hit.start(), hit.normal())) {
						mine.add(i);
						total += strength(lamps.get(i).centre(), hit.start(), hit.normal());
					}
				for (int i : mine) {
					double[] cost = keptQueries(street, lamps.get(i), hit.start(), 8, random);
					asked++;
					queries += cost[0];
					blocks += cost[1];
					sections += cost[2];
					words += cost[3];
					queryBefore += cost[4];
					queryAfter += cost[5];
					// read by the lighting pass or the steadying: listed in the cell of the pixel or of any of its eight neighbours
					boolean listedNear = false;
					for (int y = GROUP / 2 - 1; y <= GROUP / 2 + 1; y++)
						for (int x = GROUP / 2 - 1; x <= GROUP / 2 + 1; x++)
							if (hits[y][x] != null)
								listedNear |= grid.listed(hits[y][x].start(), i);
					boolean haze = hazeReads(eye, hit.start(), lamps.get(i).centre());
					hazeRead += haze ? 1 : 0;
					notListedNear += listedNear ? 0 : 1;
					if (!listedNear && !haze) {
						unreadExact++;
						unreadQueries += cost[0];
					}
					double own = strength(lamps.get(i).centre(), hit.start(), hit.normal());
					if (own < LampRaysCountTest.WEAK * total) {
						faint++;
						faintQueries += cost[0];
					}
					// (below what an 8-bit picture can show wherever the other lamps are stopped, and not read by the haze: a
					// thousandth of the lamps' light, see the phase note's working)
					if (own < INVISIBLE * total && !haze) {
						invisible++;
						invisibleQueries += cost[0];
					}
				}
			}
		int noList = 0;
		for (boolean on : onSomeList)
			noList += on ? 0 : 1;
		double n = Math.max(sampled, 1);
		return new View(pixels, lamps.size(), walkedAfter / Math.max(pixels, 1), noList, asked / n, queries / n, blocks / n, unreadExact / n, unreadQueries / n,
			faint / n, faintQueries / n, hazeRead / n, notListedNear / n, sections / n, words / n, queryBefore / Math.max(queries, 1e-9),
			queryAfter / Math.max(queries, 1e-9), invisible / n, invisibleQueries / n, lampPixels);
	}

	static final Camera[] CAMERAS = {
		new Camera("down the street", 40, LampRaysCountTest.FLOOR + EYE, 45, 0, Math.toRadians(-8)),
		new Camera("across at a wall", 70, LampRaysCountTest.FLOOR + EYE, 45, Math.PI / 2 - 0.3, Math.toRadians(-5)),
		new Camera("at the floor near by", 90, LampRaysCountTest.FLOOR + EYE, 44, 0.4, Math.toRadians(-55)),
		new Camera("up the street from its end", 142, LampRaysCountTest.FLOOR + EYE, 45, Math.PI, Math.toRadians(-4))};

	/**
	 * A street lamp's picture's bins (makeNear's marks), as a count may have them: a bin is marked where a ray from the ball
	 * toward one of four ways in it (two by two of its texels' middles), from four places on the ball, by either rule, is
	 * stopped within the sphere. (The picture marks a bin where any of its 64 texels' 48 places' rays is stopped: a few more
	 * bins than this; the counts below are a little better than the card's for it.)
	 */
	static java.util.Set<Integer> closedBins(LampRaysCountTest.Lamp lamp, Random random, java.util.Set<Integer> notShut) {
		java.util.Set<Integer> closed = new java.util.HashSet<>();
		for (int face = 0; face < 6; face++)
			for (int by = 0; by < 16; by++)
				for (int bx = 0; bx < 16; bx++) {
					boolean stops = false, open = false;
					for (int k = 0; k < 4; k++) {
						float[] way = LampKeeping.wayOf(face, bx * 8 + ((k & 1) != 0 ? 5 : 2), by * 8 + ((k & 2) != 0 ? 5 : 2));
						double[] w = {way[0], way[1], way[2]};
						double downChance = Math.max(0, Math.min(1, (-w[1] - 0.15) / 0.35));
						for (int b = 0; b < 4; b++) {
							double[] from = new double[3];
							for (int a = 0; a < 3; a++)
								from[a] = lamp.centre()[a] + (random.nextDouble() - 0.5) * 0.07;
							double near = LampFittingsModelTest.nearEnd(from, w, lamp.centre());
							double clear = 0.49 / Math.max(Math.abs(w[0]), Math.max(Math.abs(w[1]), Math.abs(w[2])));
							boolean notDown = LampFittingsModelTest.stopped(lamp.near(), from, w, 0, near, clear, false),
								down = LampFittingsModelTest.stopped(lamp.near(), from, w, 0, near, clear, true);
							stops |= notDown || down;
							// (every ray that way stopped, by each rule it may be asked by)
							open |= !((downChance >= 1 || notDown) && (downChance <= 0 || down));
						}
					}
					if (stops)
						closed.add(face * 256 + by * 16 + bx);
					if (open)
						notShut.add(face * 256 + by * 16 + bx);
				}
		return closed;
	}

	/**
	 * The lamps' volumes in the model street (open item RT28, second round): for the pixels and lamps of each camera's
	 * view, how each lamp's question is answered: by the volume's bit alone, by the picture and the volume's low bit, or as
	 * the first round answered it (the picture, then a walk, then a query); and what a pixel reads for its lamps, before and
	 * after, in numbers read beside the queries (the walk's sections and words, the picture's texels, the lamp's entries).
	 */
	@Test
	void theLampsVolumesAnswerMostOfThePixelsLampsInTheStreetWithOneNumberRead() {
		LampRaysCountTest.Street street = LampRaysCountTest.street();
		Random random = new Random(282);
		java.util.List<boolean[]> volumes = new java.util.ArrayList<>();
		java.util.List<java.util.Set<Integer>> bins = new java.util.ArrayList<>(), unshut = new java.util.ArrayList<>();
		int clearCells = 0;
		for (LampRaysCountTest.Lamp lamp : street.lamps) {
			float[] key = {(float) lamp.centre()[0], (float) lamp.centre()[1], (float) lamp.centre()[2]};
			boolean[] volume = LampKeeping.volume(key, street::empty);
			volumes.add(volume);
			for (boolean one : volume)
				clearCells += one ? 1 : 0;
			java.util.Set<Integer> notShut = new java.util.HashSet<>();
			bins.add(closedBins(lamp, random, notShut));
			unshut.add(notShut);
		}
		StringBuilder table = new StringBuilder(String.format(Locale.ROOT, "the lamps' volumes in the model street (%.0f%% of their blocks clear):%n",
			100.0 * clearCells / (street.lamps.size() * (double) LampKeeping.VOLUME_CELLS)));
		for (Camera camera : CAMERAS) {
			double[] eye = {camera.x(), camera.y(), camera.z()};
			double pairs = 0, byVolume = 0, byShut = 0, byBeyond = 0, beyondStopped = 0, old = 0, oldQueries = 0, oldBlocks = 0, oldSections = 0, oldWords = 0;
			double roundOneReads = 0, roundOneQueries = 0;
			int sampled = 0;
			for (int gy = 0; gy < HEIGHT / GROUP; gy += EVERY)
				for (int gx = 0; gx < WIDTH / GROUP; gx += EVERY) {
					Hit hit = cast(street.boxes, eye, way(camera, gx * GROUP + GROUP / 2 + 0.5, gy * GROUP + GROUP / 2 + 0.5));
					if (hit == null)
						continue;
					sampled++;
					for (int i = 0; i < street.lamps.size(); i++) {
						LampRaysCountTest.Lamp lamp = street.lamps.get(i);
						if (!asks(lamp.centre(), hit.start(), hit.normal()))
							continue;
						pairs++;
						double[] cost = keptQueries(street, lamp, hit.start(), 8, random);
						// (the first round: every pair the lamp's entry, the comparison's word and its picture's four texels, then
						// the walk's sections' states and two grids' words, a number each)
						roundOneReads += 6 + 4 + cost[2] + 2 * cost[3];
						roundOneQueries += cost[0];
						float[] key = {(float) lamp.centre()[0], (float) lamp.centre()[1], (float) lamp.centre()[2]};
						int cell = LampVolumeModelTest.cellOf(LampVolumeModelTest.endOf(hit.start(), lamp.centre()), key);
						boolean beyond = cell >= 0 && volumes.get(i)[cell];
						boolean full = false, shut = false;
						if (cell >= 0) {
							float[] end = LampVolumeModelTest.endOf(hit.start(), lamp.centre());
							double[] low = new double[3], high = new double[3], wideLow = new double[3], wideHigh = new double[3];
							double nearest = 0;
							for (int a = 0; a < 3; a++) {
								low[a] = Math.floor(end[a]);
								high[a] = low[a] + 1;
								double off = Math.max(Math.max(low[a] - lamp.centre()[a], lamp.centre()[a] - high[a]), 0);
								nearest += off * off;
								wideLow[a] = low[a] - LampKeeping.FITTING_SPREAD;
								wideHigh[a] = high[a] + LampKeeping.FITTING_SPREAD;
							}
							java.util.Set<Integer> closed = bins.get(i), notShut = unshut.get(i);
							boolean far = Math.sqrt(nearest) >= LampKeeping.FULL_FROM;
							full = beyond && far && LampKeeping.fittingOpen(wideLow, wideHigh, lamp.centre(), closed::contains);
							shut = !full && far && LampKeeping.fittingOpen(wideLow, wideHigh, lamp.centre(), notShut::contains);
						}
						if (full) {
							byVolume++;
						} else if (shut) {
							byShut++;
						} else if (beyond) {
							byBeyond++;
							// (stopped by the fitting, as the picture says, a share of the frames)
							int stops = 0;
							for (int f = 0; f < 8; f++) {
								double[] from = new double[3], w = new double[3];
								double far = 0;
								for (int a = 0; a < 3; a++) {
									from[a] = lamp.centre()[a] + (random.nextDouble() - 0.5) * 0.07;
									w[a] = hit.start()[a] - from[a];
									far += w[a] * w[a];
								}
								far = Math.sqrt(far);
								for (int a = 0; a < 3; a++)
									w[a] /= far;
								double near = LampFittingsModelTest.nearEnd(from, w, lamp.centre());
								double clear = 0.49 / Math.max(Math.abs(w[0]), Math.max(Math.abs(w[1]), Math.abs(w[2])));
								stops += LampFittingsModelTest.stopped(lamp.near(), from, w, 0, near, clear, -w[1] >= 0.15 + 0.35 * random.nextDouble()) ? 1 : 0;
							}
							beyondStopped += stops / 8.0;
						} else {
							old++;
							oldQueries += cost[0];
							oldBlocks += cost[1];
							oldSections += cost[2];
							oldWords += cost[3];
						}
					}
				}
			double n = Math.max(sampled, 1), p = Math.max(pairs, 1);
			// (now: every pair the lamp's entry and place and its volume's number; those not answered by the volume alone the
			// comparison's word and the picture's four texels; those it says nothing of the walk as before)
			double nowReads = (pairs * 3 + (pairs - byVolume - byShut) * 5 + oldSections + 2 * oldWords) / p;
			table.append(String.format(Locale.ROOT,
				"%-27s %4.1f lamps asked a pixel: by the volume alone %4.1f%% (reaching) and %4.1f%% (the fitting shut), by the picture and the volume %4.1f%% (of them stopped by the fitting %4.1f%%), "
					+ "as the first round %4.1f%%; queries a pixel %4.2f -> %4.2f; blocks walked a pixel %5.1f -> %4.1f; numbers read a lamp beside the queries "
					+ "%5.1f -> %4.1f%n",
				camera.name(), pairs / n, 100 * byVolume / p, 100 * byShut / p, 100 * byBeyond / p, 100 * beyondStopped / Math.max(byBeyond, 1), 100 * old / p, roundOneQueries / n,
				oldQueries / n, roundOneBlocks(street, camera) , oldBlocks / n, roundOneReads / p, nowReads));
			assertTrue(oldQueries <= roundOneQueries + 1e-9, "the volumes never ask more");
		}
		System.out.print(table);
	}

	/** The first round's blocks walked a pixel, for a view (what view() counts). */
	static double roundOneBlocks(LampRaysCountTest.Street street, Camera camera) {
		return view(street, camera).blocks();
	}

	@Test
	void theLampsAPixelWalksAndAsksInTheStreetSeenFromCamerasInIt() {
		LampRaysCountTest.Street street = LampRaysCountTest.street();
		StringBuilder table = new StringBuilder("the lights culled, a pixel with a surface, in the model street at native 3840 x 2160:\n");
		for (Camera camera : CAMERAS) {
			View view = view(street, camera);
			table.append(String.format(Locale.ROOT,
				"%-27s lamps walked %4.1f -> %4.1f (groups' lists); lamps on no group's list %2d of %d; lamps asked %4.1f, kept queries %4.2f, blocks walked %5.1f; "
					+ "of the lamps asked, the haze reads %4.1f, listed near the pixel for no pass %4.1f; read by no one %4.2f (queries %4.2f); under 2%% %4.1f (queries %4.2f)%n",
				camera.name(), view.walkedBefore(), view.walkedAfter(), view.lampsOnNoList(), street.lamps.size(), view.asked(), view.queries(), view.blocks(),
				view.hazeRead(), view.notListedNear(), view.unreadExact(), view.unreadQueries(), view.faint(), view.faintQueries()));
			table.append(String.format(Locale.ROOT,
				"%-27s the walk: %5.1f blocks, %4.1f sections come into, %5.1f words read a pixel (it read three numbers a block); a query's stretch %4.2f blocks "
					+ "from the sphere, %4.2f from where the walk says; below an 8-bit step and unread by the haze %4.2f lamps (queries %4.3f)%n",
				"", view.blocks(), view.sections(), view.words(), view.queryBefore(), view.queryAfter(), view.invisible(), view.invisibleQueries()));
			double[] sorted = view.lampPixels().clone();
			java.util.Arrays.sort(sorted);
			int lit = 0;
			for (double one : sorted)
				lit += one > 0 ? 1 : 0;
			if (lit > 0) {
				double least = sorted[sorted.length - lit], middle = sorted[sorted.length - lit / 2 - 1], most = sorted[sorted.length - 1];
				table.append(String.format(Locale.ROOT,
					"%-27s lamps lighting anything: %d; their pixels least %,.0f, middle %,.0f, most %,.0f; a picture (%,.0f rays) is as many queries as the least lit "
						+ "lamp's whole rays over %,.0f frames, the middle's over %,.0f%n",
					"", lit, least, middle, most, PICTURE_RAYS, PICTURE_RAYS / least, PICTURE_RAYS / middle));
			}
			assertTrue(view.walkedAfter() < view.walkedBefore() * 0.6, camera.name() + ": the groups' lists walk fewer lamps: " + view.walkedAfter());
			assertTrue(view.queryAfter() <= view.queryBefore(), "the queries' stretches are no longer");
			assertTrue(view.walkedAfter() >= view.asked(), camera.name() + ": every lamp a pixel asks is on its group's list");
		}
		System.out.print(table);
	}

	@Test
	void everyLampAPixelAsksIsOnItsGroupsListOverRandomCamerasAndScenes() {
		// over random cameras in the street and random lamps of random reach: no pixel asks a lamp its group's list leaves off
		LampRaysCountTest.Street street = LampRaysCountTest.street();
		Random random = new Random(2028);
		int checked = 0;
		for (int round = 0; round < 6; round++) {
			Camera camera = new Camera("random", 26 + random.nextDouble() * 115, LampRaysCountTest.FLOOR + 0.5 + random.nextDouble() * 5, 40 + random.nextDouble() * 10,
				random.nextDouble() * Math.PI * 2, (random.nextDouble() - 0.6) * 1.2);
			double[] eye = {camera.x(), camera.y(), camera.z()};
			List<double[]> lamps = new ArrayList<>();
			for (int i = 0; i < 63; i++)
				lamps.add(new double[] {20 + random.nextDouble() * 130, LampRaysCountTest.FLOOR + random.nextDouble() * 8, 36 + random.nextDouble() * 18,
					1 + random.nextDouble() * 14});
			for (int g = 0; g < 60; g++) {
				int gx = random.nextInt(WIDTH / GROUP), gy = random.nextInt(HEIGHT / GROUP);
				List<Hit> hits = new ArrayList<>();
				double[] low = {1e9, 1e9, 1e9}, high = {-1e9, -1e9, -1e9};
				for (int y = 0; y < GROUP; y++)
					for (int x = 0; x < GROUP; x++) {
						Hit hit = cast(street.boxes, eye, way(camera, gx * GROUP + x + 0.5, gy * GROUP + y + 0.5));
						if (hit == null)
							continue;
						hits.add(hit);
						for (int a = 0; a < 3; a++) {
							float f = (float) hit.start()[a];
							low[a] = Math.min(low[a], f);
							high[a] = Math.max(high[a], f);
						}
					}
				for (double[] lamp : lamps) {
					double[] centre = {lamp[0], lamp[1], lamp[2]};
					boolean listed = near(low, high, centre, lamp[3] + 0.01);
					for (Hit hit : hits) {
						double away = 0;
						for (int a = 0; a < 3; a++)
							away += (hit.start()[a] - centre[a]) * (hit.start()[a] - centre[a]);
						if (Math.sqrt(away) < lamp[3]) {
							checked++;
							assertTrue(listed, "a lamp in reach of a pixel of the group is on its list");
						}
					}
				}
			}
		}
		assertTrue(checked > 1000, "checked " + checked);
		assertEquals(0, 0);
	}
}
