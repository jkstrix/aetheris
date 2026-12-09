package com.comedymonkey.aetheris.blur;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;

import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.junit.jupiter.api.Test;

/**
 * Motion blur's arithmetic, done here in Java step for step as its shaders do it (docs/phases/13-motion-blur.md):
 * shaders/blur/velocity.frag's streaks, against what a shutter open for a share of each step of game time must give; and
 * shaders/blur/gather.frag's reconstruction along one row, against what a proper gather must do at the edges of moving
 * and still things.
 */
class MotionBlurArithmeticTest {
	private static final float ASPECT = 16f / 9f, WIDTH = 1920, HEIGHT = 1080;

	/** A view looking along -z turned by a yaw (radians), from camera-relative positions to clip space. */
	static Matrix4f view(float yaw) {
		return new Matrix4f().perspective((float) Math.toRadians(70), ASPECT, 0.05f, 2000).rotateY(yaw);
	}

	/**
	 * velocity.frag, line for line: the half-streak in pixels of the shown picture for a place on the screen (0 to 1) and
	 * the depth there.
	 */
	static float[] streak(Matrix4f drawn, Matrix4f reference, Vector3f moved, float jitterX, float jitterY, float screenX, float screenY, float depth,
		float halfShutter, float longest) {
		Vector4f clip = new Matrix4f(drawn).invert().transform(new Vector4f(screenX * 2 - 1, screenY * 2 - 1, depth * 2 - 1, 1));
		Vector3f position = new Vector3f(clip.x / clip.w, clip.y / clip.w, clip.z / clip.w);
		float x = 0, y = 0;
		if (reference != null) {
			float nowX = screenX - jitterX * 0.5f, nowY = screenY - jitterY * 0.5f;
			Vector4f before = reference.transform(new Vector4f(position.x + moved.x, position.y + moved.y, position.z + moved.z, 1));
			if (before.w > 1.0e-4f) {
				x = (before.x / before.w * 0.5f + 0.5f - nowX) * WIDTH * halfShutter;
				y = (before.y / before.w * 0.5f + 0.5f - nowY) * HEIGHT * halfShutter;
				float reach = (float) Math.hypot(x, y);
				if (reach > longest) {
					x *= longest / reach;
					y *= longest / reach;
				}
			}
		}
		return new float[] {x, y, position.length()};
	}

	/** Where a camera-relative point lands under a view: x and y on the screen (0 to 1) and its stored depth. */
	static float[] screen(Matrix4f view, Vector3f point) {
		Vector4f clip = view.transform(new Vector4f(point, 1));
		return new float[] {clip.x / clip.w * 0.5f + 0.5f, clip.y / clip.w * 0.5f + 0.5f, clip.z / clip.w * 0.5f + 0.5f};
	}

	/** The half-streak of a point seen now through {@code now}, with the reference {@code reference}, no jitter. */
	static float[] streakOf(Matrix4f now, Matrix4f reference, Vector3f point, float halfShutter) {
		float[] at = screen(now, point);
		return streak(now, reference, new Vector3f(), 0, 0, at[0], at[1], at[2], halfShutter, 1000);
	}

	/** Turning at the same speed in game time, the streak is the shutter's share of each frame's step: shorter at a higher frame rate. */
	@Test
	void theStreakIsTheShuttersShareOfTheStep() {
		float radiansPerSecond = 3.0f;
		Vector3f point = new Vector3f(2, 1, -20);
		float half = MotionBlur.halfShutter(50, false);
		float[] at60 = streakOf(view(radiansPerSecond / 60), view(0), point, half);
		float[] at200 = streakOf(view(radiansPerSecond / 200), view(0), point, half);
		assertTrue(Math.abs(at60[0]) > 5, "a visible streak at 60 frames a second: " + at60[0]);
		assertEquals(200.0 / 60.0, at60[0] / at200[0], 0.02, "a third as long at 200 frames a second");
		// and it is exactly half the shutter of the movement over the step, centred on where the surface is drawn
		float[] whole = streakOf(view(radiansPerSecond / 60), view(0), point, 1);
		assertEquals(whole[0] * half, at60[0], 1e-3);
		assertEquals(0.25f, half, "a 180-degree shutter: half the step, half of that each way");
	}

	/**
	 * A video export draws the moment of a picture again while terrain loads. Measured against the last frame drawn the
	 * picture would have no blur; measured against the moment before (ShutterClock), it has the blur of a whole step.
	 */
	@Test
	void aMomentDrawnAgainKeepsItsStreak() {
		Vector3f point = new Vector3f(-3, 2, -15);
		float half = MotionBlur.halfShutter(50, false);
		ShutterClock clock = new ShutterClock();
		clock.frame(1, this, 100, 0f, view(0), 0, 0, 0);
		clock.frame(2, this, 101, 0f, view(0.02f), 0, 0, 0);
		float first = streakOf(view(0.02f), new Matrix4f(clock.referenceView()), point, half)[0];
		for (long frame = 3; frame < 8; frame++) {
			clock.frame(frame, this, 101, 0f, view(0.02f), 0, 0, 0);
			assertEquals(first, streakOf(view(0.02f), new Matrix4f(clock.referenceView()), point, half)[0], 1e-4, "the same streak each time it is drawn");
		}
		assertTrue(Math.abs(first) > 3);
		assertEquals(0, streakOf(view(0.02f), view(0.02f), point, half)[0], 1e-4, "(against the last frame drawn there would be none)");
	}

	/** Standing still there is no streak; the streak is held to the longest allowed; the jitter is never in it. */
	@Test
	void stillNothingLongHeldJitterNever() {
		Vector3f point = new Vector3f(1, 0.5f, -8);
		assertEquals(0, streakOf(view(0.3f), view(0.3f), point, 0.5f)[0], 1e-4);
		float[] at = screen(view(0.5f), point);
		float[] held = streak(view(0.5f), view(0), new Vector3f(), 0, 0, at[0], at[1], at[2], 0.5f, 54);
		assertEquals(54, Math.hypot(held[0], held[1]), 1e-3, "a fast turn is held to the tile's side");
		// with this frame's projection shifted, the streak is the same: the shift is taken out of the place now
		float jitterX = 0.6f / WIDTH, jitterY = -0.4f / HEIGHT;
		Matrix4f shifted = new Matrix4f(view(0.01f)).translateLocal(jitterX, jitterY, 0);
		float[] plain = streakOf(view(0.01f), view(0), point, 0.25f);
		float[] seen = screen(shifted, point);
		float[] jittered = streak(shifted, view(0), new Vector3f(), jitterX, jitterY, seen[0], seen[1], seen[2], 0.25f, 1000);
		assertEquals(plain[0], jittered[0], 1e-3);
		assertEquals(plain[1], jittered[1], 1e-3);
	}

	/**
	 * Whenever MotionBlur.still takes a frame for still, velocity.frag gives every place on the screen, at every depth,
	 * a streak under half a pixel, so the gather would have drawn nothing: whether the reference is this view across two
	 * jitters, or turned by a little or by more.
	 */
	@Test
	void aStillFrameHasNoStreakTheGatherWouldDraw() {
		java.util.Random random = new java.util.Random(13);
		int still = 0, moving = 0;
		for (int trial = 0; trial < 60; trial++) {
			Matrix4f base = new Matrix4f().perspective((float) Math.toRadians(30 + random.nextInt(80)), ASPECT, 0.05f, 100 + random.nextInt(60000))
				.rotateX((random.nextFloat() - 0.5f) * 3).rotateY(random.nextFloat() * 6.3f);
			float lastX = (random.nextFloat() - 0.5f) * 2 / WIDTH, lastY = (random.nextFloat() - 0.5f) * 2 / HEIGHT;
			float jitterX = (random.nextFloat() - 0.5f) * 2 / WIDTH, jitterY = (random.nextFloat() - 0.5f) * 2 / HEIGHT;
			Matrix4f reference = new Matrix4f(base).translateLocal(lastX, lastY, 0).translateLocal(-lastX, -lastY, 0);
			// (and, in a third of the trials, turned: by a twenty-thousandth of a radian up to a hundredth)
			if (trial % 3 == 2)
				reference.rotateY((float) Math.pow(10, -4.3 + 2.3 * random.nextFloat()));
			Matrix4f drawn = new Matrix4f(base).translateLocal(jitterX, jitterY, 0);
			float half = 0.5f;
			if (!MotionBlur.still(new MotionBlur.Frame(7, (int) WIDTH, (int) HEIGHT, (int) WIDTH, (int) HEIGHT, drawn, jitterX, jitterY, reference, 0, 0, 0, half, 1))) {
				moving++;
				continue;
			}
			still++;
			for (float depth : new float[] {0, 0.3f, 0.9f, 0.99f, 0.9999f, 1})
				for (int y = 0; y <= 16; y++)
					for (int x = 0; x <= 16; x++) {
						float[] streak = streak(drawn, reference, new Vector3f(), jitterX, jitterY, (x * (WIDTH - 1) / 16 + 0.5f) / WIDTH,
							(y * (HEIGHT - 1) / 16 + 0.5f) / HEIGHT, depth, half, 1000);
						assertTrue(Math.hypot(streak[0], streak[1]) < 0.5, "trial " + trial + ": a streak of " + Math.hypot(streak[0], streak[1]));
					}
		}
		assertTrue(still >= 40, "the reference that is this view is still: " + still);
		assertTrue(moving >= 5, "a turned reference is not: " + moving);
	}

	/** Walking forward, near things streak more than far ones. */
	@Test
	void walkingNearStreaksMoreThanFar() {
		float half = 0.25f;
		Vector3f moved = new Vector3f(0, 0, -0.2f);
		float[] near = screen(view(0), new Vector3f(1, 0, -3)), far = screen(view(0), new Vector3f(10, 0, -30));
		float nearStreak = streak(view(0), view(0), moved, 0, 0, near[0], near[1], near[2], half, 1000)[0];
		float farStreak = streak(view(0), view(0), moved, 0, 0, far[0], far[1], far[2], half, 1000)[0];
		assertTrue(Math.abs(nearStreak) > 5 * Math.abs(farStreak), near + " against " + far);
	}

	// --- The gather, along one row ---

	/** One row of the picture: colour (one channel), half-streak along the row, distance, and whether it is the hand. */
	record Row(float[] colour, float[] streak, float[] distance, boolean[] hand) {
		static Row of(int length) {
			return new Row(new float[length], new float[length], new float[length], new boolean[length]);
		}

		int length() {
			return colour.length;
		}
	}

	static final int LEAST_SAMPLES = 4, MOST_SAMPLES = 20;
	static final float PIXELS_PER_SAMPLE = 3, SOFT_DEPTH = 5, TILE = 16;

	static float stay(float half) {
		return 1f / (2f * Math.max(half, 0.5f));
	}

	static int nearest(int length, float at) {
		return Math.max(0, Math.min(length - 1, (int) Math.floor(at)));
	}

	/** The longest streak that can cross the pixel: the longest within a tile of it each way (the tiles and their neighbours, without the dither). */
	static float longest(Row row, int pixel) {
		float longest = 0;
		for (int i = Math.max(0, pixel - 2 * (int) TILE); i <= Math.min(row.length() - 1, pixel + 2 * (int) TILE); i++)
			if (!row.hand()[i] && Math.abs(row.streak()[i]) > Math.abs(longest))
				longest = row.streak()[i];
		return longest;
	}

	/** gather.frag, line for line, along the row, with the pixel's noise given; null where the shader writes nothing. */
	static Float gather(Row row, int pixel, float jitter) {
		float centreAt = pixel + 0.5f;
		float longest = longest(row, pixel), reach = Math.abs(longest);
		if (reach < 0.5f)
			return null;
		int centre = nearest(row.length(), centreAt);
		if (row.hand()[centre])
			return null;
		float ownStreak = row.streak()[centre], own = Math.abs(ownStreak), centreDistance = row.distance()[centre];
		float weight = stay(own), sum = row.colour()[centre] * weight, total = weight;
		float along = own > 1.5f ? ownStreak * (reach / own) : longest;
		int count = Math.max(LEAST_SAMPLES, Math.min(MOST_SAMPLES, 2 * (int) Math.ceil(reach / PIXELS_PER_SAMPLE)));
		float each = 2 * reach / count;
		for (int i = 0; i < count; i++) {
			float t = -1 + 2 * (i + jitter) / count;
			float offset = ((i & 1) == 0 ? longest : along) * t, away = Math.abs(offset);
			int there = nearest(row.length(), centreAt + offset);
			if (row.hand()[there])
				continue;
			float theirs = Math.abs(row.streak()[there]);
			float nearer = Math.max(0, Math.min(1, 0.5f + SOFT_DEPTH * (centreDistance - row.distance()[there]) / Math.max(Math.min(centreDistance, row.distance()[there]), 1e-3f)));
			float covered = nearer * Math.max(0, Math.min(1, theirs - away + 1)) * stay(theirs) + (1 - nearer) * Math.max(0, Math.min(1, own - away + 1)) * stay(own);
			float w = covered * each;
			sum += row.colour()[there] * w;
			total += w;
		}
		return sum / total;
	}

	/** The gathered row, the pixel's own colour where nothing is written. */
	static float[] gathered(Row row) {
		float[] out = new float[row.length()];
		for (int x = 0; x < row.length(); x++) {
			Float value = gather(row, x, noise(x));
			out[x] = value == null ? row.colour()[x] : value;
		}
		return out;
	}

	/** The shader's interleaved gradient noise, along a row. */
	static float noise(int x) {
		double inner = (x + 0.5) * 0.06711056 + 0.5 * 0.00583715;
		return (float) (52.9829189 * (inner - Math.floor(inner)) % 1.0);
	}

	/** A surface moving as one, at one distance: an edge in it becomes a ramp the length of the streak, and colour is kept. */
	@Test
	void oneMovingSurfaceSmearsAnEdgeIntoARamp() {
		Row row = Row.of(200);
		for (int x = 0; x < 200; x++) {
			row.colour()[x] = x < 100 ? 0 : 1;
			row.streak()[x] = 8;
			row.distance()[x] = 20;
		}
		float[] out = gathered(row);
		assertEquals(0, out[60], 1e-4, "far from the edge, unchanged");
		assertEquals(1, out[140], 1e-4);
		String seen = Arrays.toString(Arrays.copyOfRange(out, 85, 116));
		// each pixel's samples are placed with its own noise, so single pixels have grain; a few together make the ramp
		float before = mean(out, 94, 99), at = mean(out, 98, 103), after = mean(out, 101, 106);
		assertTrue(before > 0.1 && before < 0.5, "before the edge, some of the far side: " + seen);
		assertTrue(after > 0.5 && after < 0.9, "after it, some of the near side: " + seen);
		assertTrue(before < at && at < after, "a ramp across the edge: " + seen);
		assertTrue(mean(out, 84, 89) < before && mean(out, 111, 116) > after, "rising all the way: " + seen);
		for (float value : out)
			assertTrue(value >= 0 && value <= 1, "only colours that were there are mixed: " + seen);
	}

	/** The mean of a run of pixels, from the first to before the second. */
	static float mean(float[] values, int from, int to) {
		float sum = 0;
		for (int i = from; i < to; i++)
			sum += values[i];
		return sum / (to - from);
	}

	/** A still thing in front of a moving background stays sharp, and the background does not bleed over it, nor it over the background. */
	@Test
	void aStillForegroundStaysSharpOverAMovingBackground() {
		Row row = Row.of(200);
		for (int x = 0; x < 200; x++) {
			boolean post = x >= 90 && x < 110;
			// a striped background far off, moving; a still post in front
			row.colour()[x] = post ? 0.5f : (x / 4) % 2;
			row.streak()[x] = post ? 0 : 12;
			row.distance()[x] = post ? 3 : 40;
		}
		float[] out = gathered(row);
		for (int x = 90; x < 110; x++)
			assertEquals(0.5f, out[x], 1e-4, "the post is untouched at " + x);
		// the background beside the post is blurred from the background only: stripes averaged to about a half, never the
		// post's value pulled in by distance (with stripes of 0 and 1, the post's 0.5 cannot be told apart by colour, so the
		// test is that the weights come only from the background: the average of the stripes it reaches)
		Row plain = Row.of(200);
		for (int x = 0; x < 200; x++) {
			plain.colour()[x] = (x / 4) % 2;
			plain.streak()[x] = 12;
			plain.distance()[x] = 40;
		}
		float[] without = gathered(plain);
		assertEquals(without[60], out[60], 1e-4, "far from the post, as if it were not there");
		for (int x = 70; x < 90; x++)
			assertTrue(Math.abs(out[x] - 0.5f) < 0.3f, "blurred stripes beside the post at " + x + ": " + out[x]);
	}

	/** A moving thing in front of a still background smears over it, and leaves it alone beyond its streak. */
	@Test
	void aMovingForegroundSmearsOverAStillBackground() {
		Row row = Row.of(200);
		for (int x = 0; x < 200; x++) {
			boolean thing = x >= 90 && x < 110;
			row.colour()[x] = thing ? 1 : 0;
			row.streak()[x] = thing ? 10 : 0;
			row.distance()[x] = thing ? 5 : 50;
		}
		float[] out = gathered(row);
		assertTrue(out[86] > 0.05, "the background just beside it is covered for part of the time: " + out[86]);
		assertTrue(out[113] > 0.05, "on both sides: " + out[113]);
		assertEquals(0, out[70], 1e-4, "beyond its streak the background is untouched");
		assertEquals(0, out[130], 1e-4);
		assertTrue(out[100] > 0.5, "its own middle stays mostly itself: " + out[100]);
	}

	/** The hand is never blurred, and never smeared over the world beside it. */
	@Test
	void theHandIsLeftOut() {
		Row row = Row.of(200);
		for (int x = 0; x < 200; x++) {
			boolean hand = x >= 120;
			row.colour()[x] = hand ? 1 : 0;
			row.streak()[x] = hand ? 0 : 10;
			row.distance()[x] = hand ? 0 : 30;
			row.hand()[x] = hand;
		}
		float[] out = gathered(row);
		for (int x = 120; x < 200; x++)
			assertEquals(1, out[x], 0, "the hand untouched at " + x);
		for (int x = 100; x < 120; x++)
			assertEquals(0, out[x], 1e-4, "none of the hand's colour beside it at " + x);
	}
}
