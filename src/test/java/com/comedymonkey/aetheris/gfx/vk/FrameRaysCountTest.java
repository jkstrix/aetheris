package com.comedymonkey.aetheris.gfx.vk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.junit.jupiter.api.Test;

/**
 * The frame's rays counted pixel by pixel, before and after docs/phases/15-cost-of-the-frames-rays.md, for the cases
 * that note's table gives: how many ray queries one pixel's work in the frame's dispatch asks of the acceleration
 * structure, by kind, following TracedSun.SHADER's decisions query by query (main, sunArrives and sunRay, the lamps'
 * loop, mirrored, bounced, meetThroughGlass, sunOn). What a query costs is not counted here: that is the card's to say.
 * <p>
 * The kinds: a sun query (towards the sun or moon, up to 1024 blocks, ends at the first thing that stops it), a far
 * query (far terrain alone, MASK_FAR), a lamp query (from a lamp to the pixel, at most its reach), a meeting (the
 * nearest thing a mirrored or bounced ray meets, 256 or 48 blocks), and a glass query (firstMet: the nearest face of
 * glass or solid thing, face by face through glass). A "short" sun query is one that now stops at the first glass it
 * meets, a few blocks off, where it went on to the end of its reach.
 * <p>
 * Each case states what it assumes; the table is printed (run with --info to see it) and its numbers are asserted, so
 * that the note's table is this one.
 * <p>
 * "Kept" is with the lamps' rays kept (gfx.vk.LampKeeping; docs/phases/15-the-lamps-rays.md): a lamp's ray is asked only
 * where its picture lets it past its fitting and the grid cannot prove the rest of the way clear, the share of the lamps'
 * rays that is so taken from the model street's floor (LampRaysCountTest, which asserts it lies within the bounds here).
 */
class FrameRaysCountTest {
	/** One pixel's queries, by kind. */
	static final class Count {
		double sun, sunShort, far, lamp, meet, glass;

		double total() {
			return sun + sunShort + far + lamp + meet + glass;
		}

		Count plus(Count other) {
			Count sum = new Count();
			sum.sun = sun + other.sun;
			sum.sunShort = sunShort + other.sunShort;
			sum.far = far + other.far;
			sum.lamp = lamp + other.lamp;
			sum.meet = meet + other.meet;
			sum.glass = glass + other.glass;
			return sum;
		}

		@Override
		public String toString() {
			return String.format(Locale.ROOT, "%5.1f (sun %.1f%s, far %.1f, lamp %.1f, meet %.1f, glass %.1f)", total(), sun,
				sunShort > 0 ? String.format(Locale.ROOT, " + %.0f short", sunShort) : "", far, lamp, meet, glass);
		}
	}

	/**
	 * The sun's or moon's rays at a place (sunArrives): two, four on a shadow's edge; far terrain asked for each that
	 * arrives (farBlocked; with far terrain in the rays, and not passed by as rising above it: the most there can be).
	 * Through glass with light to be bent (a roof of glass, the sky beyond): the first ray asked straight, then traced bent
	 * face by face (two faces and the sky beyond: three glass queries, the last to the end of its reach), and every later
	 * ray traced bent at once (viaGlass).
	 */
	static Count sun(boolean edge, boolean throughGlass, boolean after) {
		Count count = new Count();
		int rays = edge ? 4 : 2;
		// (on an edge, half of the four arrive)
		double arriving = edge ? 2 : 2;
		if (!throughGlass) {
			count.sun = rays;
		} else {
			// the first ray straight: before, through the glass to the end of its reach; now, stopped at the glass
			if (after)
				count.sunShort = 1;
			else
				count.sun = 1;
			count.glass = 3 * rays;
		}
		count.far = arriving;
		return count;
	}

	/**
	 * The lamps' rays at a place: one for each lamp in reach that the surface faces. Before, a ray thrown down that got
	 * through was two queries; now one. {@code downShare}: the share of the lamps' rays that are thrown down and get through.
	 * {@code halves}: half the lamps at each pixel (the setting tracedLampRays at 2).
	 */
	static Count lamps(int inReach, double downShare, boolean after, boolean halves) {
		Count count = new Count();
		double asked = halves ? inReach / 2.0 : inReach;
		count.lamp = after ? asked : asked * (1 + downShare);
		return count;
	}

	/**
	 * A mirrored ray (mirrored): its meeting (meetThroughGlass), far terrain (farMeet: asked always, with far terrain in the
	 * rays), and the sun at what it met (sunOn: a sun query and, where that arrives, a far one) where that faces the sun.
	 * Glass before what it met (a roof of glass with the sky beyond): before, the meeting and then firstMet from the start,
	 * face by face, three; now the first face is taken from the meeting, two. Glass beyond what it met: before, firstMet
	 * and the meeting again; now nothing more.
	 */
	static Count mirror(boolean glassBefore, boolean glassBeyond, boolean litBySun, boolean after) {
		Count count = new Count();
		count.meet = 1;
		count.far = 1;
		if (glassBefore) {
			// (the sky beyond the glass: nothing met, no sun at it)
			count.glass = after ? 2 : 3;
			return count;
		}
		if (glassBeyond && !after) {
			count.glass = 1;
			count.meet += 1;
		}
		if (litBySun) {
			count.sun += 1;
			count.far += 1;
		}
		return count;
	}

	/**
	 * A bounced ray (bounced): its meeting (48 blocks, the terrain), and the sun at what it met where that faces the sun
	 * ({@code facing}: the share of bounced rays whose meeting does, and is reached by it). Through glass as a mirrored ray.
	 * {@code share}: one pixel in this many sent one (the setting tracedBounceRays).
	 */
	static Count bounce(double facing, boolean glassBefore, boolean after, int share) {
		Count count = new Count();
		if (glassBefore) {
			// (up through a roof of glass to the sky: nothing met)
			count.meet = 1;
			count.glass = after ? 2 : 3;
		} else {
			count.meet = 1;
			count.sun = facing;
			count.far = facing;
		}
		Count shared = new Count();
		shared.meet = count.meet / share;
		shared.glass = count.glass / share;
		shared.sun = count.sun / share;
		shared.far = count.far / share;
		return shared;
	}

	/**
	 * The share of a lamp's rays to a floor that count as thrown down (the shader's -along.y at least 0.15 + 0.35 x a grain
	 * of 0 to 1), over the floor within its reach, the lamp {@code height} blocks above it: worked out over the floor, each
	 * piece weighed by its area.
	 */
	static double downShare(double height, double reach) {
		double sum = 0, area = 0;
		int steps = 4000;
		double most = Math.sqrt(Math.max(reach * reach - height * height, 0));
		for (int i = 0; i < steps; i++) {
			double x = (i + 0.5) / steps * most, distance = Math.sqrt(x * x + height * height);
			double down = height / distance;
			double share = Math.max(0, Math.min(1, (down - 0.15) / 0.35));
			sum += share * x;
			area += x;
		}
		return sum / area;
	}

	/**
	 * Of the lamps' rays to the floor of the model street, the share still asked with the lamps kept (LampRaysCountTest:
	 * counted 0.187; it asserts its own between KEPT_LEAST and KEPT_MOST).
	 */
	static final double KEPT_SHARE = 0.19, KEPT_LEAST = 0.16, KEPT_MOST = 0.22;

	record Row(String name, Count before, Count after, Count halved, Count kept) {
		Row(String name, Count before, Count after, Count halved) {
			this(name, before, after, halved, after);
		}
	}

	@Test
	void theFramesRaysPixelByPixelBeforeAndAfter() {
		// the owner's street of lights: lamps on posts some 3.5 blocks above the floor and bollards about one, light level
		// 15 (a reach of 15 blocks); taken here as half and half
		double post = downShare(3.5, 15), bollard = downShare(1, 15), down = (post + bollard) / 2;
		assertTrue(post > 0.25 && post < 0.6, "a lamp on a post throws a third or so of its rays to the floor down: " + post);
		assertTrue(bollard < post);
		List<Row> rows = new ArrayList<>();
		// the sky: nothing
		rows.add(new Row("sky", new Count(), new Count(), new Count()));
		// ground in the open at noon: two sun rays and far terrain for each; its bounced ray, which meets ground or a wall
		// half the time facing the sun and lit
		rows.add(row("ground, open, noon", false, false, 0, 0, false, false, false, 0.5));
		// ground at night, lit by lamps, the moon in the sky (its rays are sent as the sun's are); not a mirror; its
		// bounced ray meets the moonlit half the time
		for (int n : new int[] {1, 8, 20})
			rows.add(row("ground, night, " + n + " lamp" + (n == 1 ? "" : "s"), false, false, n, down, false, false, false, 0.5));
		// the gold floor of the street at night, 8 lamps: a mirror, so no bounced ray; its mirrored ray meets something
		// the moon lights
		rows.add(row("gold floor, night, 8 lamps", false, false, 8, down, true, false, false, 0));
		// and the same under the stained glass roof, its mirrored ray up through the roof to the sky
		rows.add(row("gold floor under glass, 8 lamps", false, true, 8, down, true, true, false, 0));
		// still water by day: the bed's rays (the water is not in the ray scene) and the surface's mirrored ray, which meets
		// the far shore lit by the sun; the surface's own sun rays are the late rays, another dispatch
		rows.add(row("water, day", false, false, 0, 0, true, false, false, 0));
		// a floor seen through stained glass, or lit through a roof of it, by day: its sun rays through the glass, bent;
		// its bounced ray up through the roof
		rows.add(row("floor under stained glass, day", false, true, 0, 0, false, false, true, 0));
		// a mirror that sees a wall with a window somewhere behind it, by day
		rows.add(new Row("mirror, glass beyond what it meets", mirror(false, true, true, false), mirror(false, true, true, true),
			mirror(false, true, true, true)));

		StringBuilder table = new StringBuilder(String.format(Locale.ROOT, "downShare: post %.3f, bollard %.3f, used %.3f%n", post, bollard, down));
		for (Row row : rows) {
			table.append(String.format(Locale.ROOT, "%-36s before %s%n%-36s after  %s%n%-36s halves %s%n%-36s kept   %s%n", row.name(), row.before(), "",
				row.after(), "", row.halved(), "", row.kept()));
			assertTrue(row.after().total() <= row.before().total() + 1e-9, row.name());
			assertTrue(row.kept().total() <= row.after().total() + 1e-9, row.name());
		}
		System.out.println(table);

		// the numbers the note gives
		assertEquals(0, rows.get(0).before().total());
		assertEquals(6.0, rows.get(1).before().total(), 1e-9, "noon: 2 sun, 2 far, a meeting, half a sun and half a far query");
		assertEquals(6.0, rows.get(1).after().total(), 1e-9, "unchanged");
		Row eight = rows.get(3);
		assertEquals(8 * (1 + down), eight.before().lamp, 1e-9);
		assertEquals(8, eight.after().lamp, 1e-9);
		assertEquals(4, eight.halved().lamp, 1e-9);
		Row glassRoof = rows.get(6);
		assertEquals(glassRoof.before().glass - 1, glassRoof.after().glass, 1e-9, "one glass query fewer for the mirrored ray through the roof");
		assertEquals(glassRoof.before().lamp - 8 * down, glassRoof.after().lamp, 1e-9, "and the lamps' rays thrown down one query each");
		Row underGlass = rows.get(8);
		assertEquals(1, underGlass.after().sunShort, 1e-9, "the first sun ray stops at the glass");
		assertEquals(underGlass.before().total() - 1, underGlass.after().total(), 1e-9, "and the bounced ray through the roof asks one glass query fewer");
		Row behind = rows.get(9);
		assertEquals(6, behind.before().total(), 1e-9);
		assertEquals(4, behind.after().total(), 1e-9);
		// kept: the lamps' queries a share of what they were; the rest as after
		assertEquals(8 * KEPT_SHARE, eight.kept().lamp, 1e-9);
		assertEquals(eight.after().total() - eight.after().lamp, eight.kept().total() - eight.kept().lamp, 1e-9);
		assertEquals(20 * KEPT_SHARE, rows.get(4).kept().lamp, 1e-9);
		assertEquals(rows.get(8).after().total(), rows.get(8).kept().total(), 1e-9, "no lamps by day under the glass");
	}

	/** One case's row: before, after, and after with half the lamps and one bounced ray in two. */
	static Row row(String name, boolean edge, boolean sunThroughGlass, int lamps, double down, boolean mirror, boolean mirrorThroughGlass, boolean bounceThroughGlass,
		double bounceFacing) {
		Count[] counts = new Count[4];
		for (int k = 0; k < 4; k++) {
			boolean after = k > 0, traded = k == 2;
			Count lampCount = lamps(lamps, down, after, traded);
			if (k == 3)
				lampCount.lamp *= KEPT_SHARE;
			Count count = sun(edge, sunThroughGlass, after).plus(lampCount);
			if (mirror)
				count = count.plus(mirror(mirrorThroughGlass, false, !mirrorThroughGlass, after));
			else
				count = count.plus(bounce(bounceFacing, bounceThroughGlass, after, traded ? 2 : 1));
			counts[k] = count;
		}
		return new Row(name, counts[0], counts[1], counts[2], counts[3]);
	}
}
