package com.comedymonkey.aetheris.terrain;

import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * The sums of lib/screen_fit.glsl (review SH15, stage 2; TerrainRenderer.SCENE_LIGHT), written again here in Java to the
 * letter, in single precision as the card works them: the float scene keeps the light a finished colour stands for (the
 * look's grade undone, then the curve), and fits it to the screen where it is read (the curve, then the grade:
 * lib/lighting.glsl's toScreen). A colour the grade can make must come back from the round trip within half a step of the
 * eight bits, at any amount of the look, by day and by night, or the picture with the switch on would not be the picture
 * it was. lib/look.glsl's lookGrade is written again here too; the two must be changed together.
 * <p>
 * The grade cannot make every colour by day (it takes some blue out of the brightest whites, and tints black), and what
 * the round trip does to a colour it cannot make is measured and held to what was found, so that a change to the grade
 * or to the sums that makes it worse is seen.
 */
class ScreenFitTest {
	private static final float[] LUMA = {0.299f, 0.587f, 0.114f};
	/** Any exposure: the curve and its undoing cancel whatever it is. */
	private static final float EXPOSURE = 0.73f;
	private static final float HALF_STEP = 0.5f / 255f;

	/** lib/look.glsl's lookGrade, with amount = uLook.x x lookSky() and day = lookDay(). */
	static float[] lookGrade(float[] s, float amount, float day) {
		if (amount <= 0)
			return s.clone();
		float[] g = lookGradeOpen(s, day);
		float[] out = new float[3];
		for (int i = 0; i < 3; i++)
			out[i] = mix(s[i], clamp(g[i], 0f, 1f), amount);
		return out;
	}

	/** lib/look.glsl's lookGradeOpen: lookGrade's colour before it is held to 0..1 and mixed in by the amount. */
	static float[] lookGradeOpen(float[] s, float day) {
		float bright = dot(s);
		float[] g = new float[3];
		for (int i = 0; i < 3; i++)
			g[i] = mix(s[i], s[i] * s[i] * (3f - 2f * s[i]), 0.15f);
		float dark = (1f - bright) * (1f - bright) * day;
		g[0] += dark * -0.010f;
		g[2] += dark * 0.030f;
		float[] tint = {1.05f, 1.01f, 0.93f};
		for (int i = 0; i < 3; i++)
			g[i] *= mix(1f, tint[i], bright * day);
		float grey = dot(g);
		float[] out = new float[3];
		for (int i = 0; i < 3; i++)
			out[i] = mix(grey, g[i], 1.05f);
		return out;
	}

	static float[] screenCurve(float[] light) {
		float[] c = new float[3];
		for (int i = 0; i < 3; i++)
			c[i] = Math.signum(light[i]) * (float) Math.pow(1f - (float) Math.exp(-Math.abs(light[i]) * EXPOSURE), 1f / 2.2f);
		return c;
	}

	static float[] screenUncurve(float[] curved) {
		float[] l = new float[3];
		for (int i = 0; i < 3; i++)
			l[i] = Math.signum(curved[i]) * -(float) Math.log(Math.max(1f - (float) Math.pow(Math.min(Math.abs(curved[i]), 1f), 2.2f), 1.0e-4f)) / EXPOSURE;
		return l;
	}

	/** screenUncurveAsReflected: lib/reflection.glsl's fromScreen. */
	static float[] screenUncurveAsReflected(float[] finished) {
		float[] l = new float[3];
		for (int i = 0; i < 3; i++)
			l[i] = -(float) Math.log(Math.max(1f - (float) Math.pow(clamp(finished[i], 0f, 1f), 2.2f), 1.0e-3f)) / EXPOSURE;
		return l;
	}

	static float[] lookUngrade(float[] graded, float amount, float day) {
		if (amount <= 0)
			return graded.clone();
		float[] s = graded.clone();
		for (int step = 0; step < 3; step++) {
			float[] g = lookGradeOpen(s, day);
			for (int i = 0; i < 3; i++)
				s[i] = clamp(s[i] + graded[i] - mix(s[i], g[i], amount), -0.25f, 1f);
		}
		float[] g = lookGradeOpen(s, day);
		for (int i = 0; i < 3; i++) {
			float slope = (1f - amount) + (g[i] > 0f && g[i] < 1f ? amount : 0f);
			s[i] = clamp(s[i] + (graded[i] - mix(s[i], clamp(g[i], 0f, 1f), amount)) / Math.max(slope, 0.15f), -0.25f, 1f);
		}
		return s;
	}

	static float[] screenFit(float[] light, float amount, float day) {
		return lookGrade(screenCurve(light), amount, day);
	}

	static float[] screenUnfit(float[] finished, float amount, float day) {
		float[] f = new float[3];
		for (int i = 0; i < 3; i++)
			f[i] = clamp(finished[i], 0f, 1f);
		return screenUncurve(lookUngrade(f, amount, day));
	}

	/** The amounts of the look and of the day the sums are tried at: none, some and all of each. */
	private static final float[] AMOUNTS = {0f, 0.35f, 0.7f, 1f}, DAYS = {0f, 0.5f, 1f};
	private static final int STEPS = 40;

	/** Every colour the grade makes from a curved colour comes back from the float scene within half a step of the eight bits. */
	@Test
	void aColourTheGradeMakesComesBackWithinHalfAStep() {
		float worst = 0;
		String where = "";
		for (float amount : AMOUNTS)
			for (float day : DAYS)
				for (int r = 0; r <= STEPS; r++)
					for (int g = 0; g <= STEPS; g++)
						for (int b = 0; b <= STEPS; b++) {
							float[] curved = {r / (float) STEPS, g / (float) STEPS, b / (float) STEPS};
							float[] finished = lookGrade(curved, amount, day);
							float error = error(finished, screenFit(screenUnfit(finished, amount, day), amount, day));
							if (error > worst) {
								worst = error;
								where = String.format(java.util.Locale.ROOT, "amount %.2f, day %.2f, curved %.3f %.3f %.3f", amount, day, curved[0], curved[1], curved[2]);
							}
						}
		System.out.printf(java.util.Locale.ROOT, "lib/screen_fit.glsl: worst error over the grade's range %.4f of a step (%s)%n", worst * 255f, where);
		assertTrue(worst <= HALF_STEP, "the round trip of a colour the grade makes is within half a step: " + worst * 255f + " of a step at " + where);
	}

	/**
	 * Any colour at all comes back exactly where the look is off or it is night (the grade then makes every colour), and by
	 * day within what was measured: the brightest whites lose some blue, as the grade cannot make them.
	 */
	@Test
	void anyColourComesBackAsNearAsTheGradeCanMakeIt() {
		float worstPlain = 0, worstDay = 0;
		String where = "";
		for (float amount : AMOUNTS)
			for (float day : DAYS)
				for (int r = 0; r <= STEPS; r++)
					for (int g = 0; g <= STEPS; g++)
						for (int b = 0; b <= STEPS; b++) {
							float[] finished = {r / (float) STEPS, g / (float) STEPS, b / (float) STEPS};
							float error = error(finished, screenFit(screenUnfit(finished, amount, day), amount, day));
							if (amount == 0 || day == 0) {
								worstPlain = Math.max(worstPlain, error);
							} else if (error > worstDay) {
								worstDay = error;
								where = String.format(java.util.Locale.ROOT, "amount %.2f, day %.2f, finished %.3f %.3f %.3f", amount, day, finished[0], finished[1], finished[2]);
							}
						}
		System.out.printf(java.util.Locale.ROOT, "lib/screen_fit.glsl: worst error of any colour, look off or night %.4f of a step; by day %.2f steps (%s)%n", worstPlain * 255f,
			worstDay * 255f, where);
		assertTrue(worstPlain <= HALF_STEP, "with the look off or by night every colour comes back: " + worstPlain * 255f + " of a step");
		assertTrue(worstDay * 255f < 20f, "by day no colour comes back further off than measured: " + worstDay * 255f + " steps at " + where);
		// black, by day at the look's full amount, which the grade tints: taken a little below nought, it comes back black
		float[] black = screenFit(screenUnfit(new float[3], 1f, 1f), 1f, 1f);
		assertTrue(error(new float[3], black) <= HALF_STEP, "black comes back black: " + black[0] + " " + black[1] + " " + black[2]);
	}

	/** The picture kept for reflections, the fitted float scene with the curve alone undone, is what the reflections undid of the finished picture before (lib/reflection.glsl, fromScreen). */
	@Test
	void theCopyForReflectionsIsWhatTheReflectionsUndidBefore() {
		for (int r = 0; r <= STEPS; r++) {
			float[] finished = lookGrade(new float[] {r / (float) STEPS, 0.5f, 0.25f}, 1f, 1f);
			float[] kept = screenUncurveAsReflected(screenFit(screenUnfit(finished, 1f, 1f), 1f, 1f));
			for (int i = 0; i < 3; i++) {
				float before = -(float) Math.log(Math.max(1f - (float) Math.pow(finished[i], 2.2f), 1.0e-3f)) / EXPOSURE;
				// (within what half a step of the finished colour is worth in light there)
				float step = Math.abs(-(float) Math.log(Math.max(1f - (float) Math.pow(Math.min(finished[i] + HALF_STEP, 1f), 2.2f), 1.0e-3f)) / EXPOSURE - before);
				assertTrue(Math.abs(kept[i] - before) <= step + 1.0e-5f, "channel " + i + " at " + finished[i] + ": " + kept[i] + " against " + before);
			}
		}
	}

	/** lib/screen_fit.glsl's sceneLight: the finished colour undone, with what of the surface's light was above the curve's white. */
	static float[] sceneLight(float[] finished, float[] core, float amount, float day) {
		float[] light = screenUnfit(finished, amount, day);
		float[] capped = screenUncurve(screenCurve(core));
		float[] above = new float[3];
		for (int i = 0; i < 3; i++)
			above[i] = Math.max(core[i] - capped[i], 0f);
		if (Math.max(above[0], Math.max(above[1], above[2])) <= 0f)
			return light;
		float[] positive = {Math.max(light[0], 0f), Math.max(light[1], 0f), Math.max(light[2], 0f)};
		float survived = clamp(dot(positive) / Math.max(dot(capped), 1.0e-4f), 0f, 1f);
		float[] total = new float[3];
		for (int i = 0; i < 3; i++)
			total[i] = Math.min(light[i] + Math.min(above[i] * survived, 255f * 9.21f / EXPOSURE), 30000f);
		// (as far as it leaves the fitted colour as it was: sceneWithAbove)
		float[] target = {clamp(finished[0], 0f, 1f), clamp(finished[1], 0f, 1f), clamp(finished[2], 0f, 1f)};
		float moved = error(screenFit(total, amount, day), target) - error(screenFit(light, amount, day), target);
		float x = clamp((moved - 0.1f / 255f) / (0.23f / 255f), 0f, 1f);
		float kept = 1f - x * x * (3f - 2f * x);
		for (int i = 0; i < 3; i++)
			total[i] = light[i] + (total[i] - light[i]) * kept;
		return total;
	}

	/**
	 * The light above what the screen can show (part 3): a surface lit many times brighter than the curve's white keeps
	 * that light in the float scene, and fitted again it is the finished colour it was, within half a step; fogged or
	 * darkened, less of it is kept, and none where nothing of the surface is left.
	 */
	@Test
	void theLightAboveTheCurvesWhiteIsKeptAndChangesNothingFitted() {
		float top = screenUncurve(new float[] {1f, 1f, 1f})[0];
		for (float amount : AMOUNTS)
			for (float day : DAYS)
				for (float times : new float[] {0.2f, 0.9f, 1.5f, 4f, 40f, 400f}) {
					float[] core = {top * times, top * times * 0.7f, top * times * 0.4f};
					float[] finished = screenFit(core, amount, day);
					float[] kept = sceneLight(finished, core, amount, day);
					assertTrue(error(finished, screenFit(kept, amount, day)) <= HALF_STEP, "fitted again, as it was: " + times + " times the top, look " + amount + ", day " + day);
					// unfogged, with the look off or by night, as much light as the surface had, but what the cap allows; by day
					// with the look on, where the grade holds a colour at white (it does not move as the colour before it goes
					// on rising), what is kept is held back as far as it would move the other colours fitted, but never less
					// than the finished colour undone
					float[] plain = screenUnfit(finished, amount, day);
					for (int i = 0; i < 3; i++) {
						assertTrue(kept[i] >= plain[i] - 1.0e-4f, "never less than the finished colour undone");
						assertTrue(amount * day > 0f || core[i] < top || kept[i] >= Math.min(core[i], 255f * top) * 0.95f - top * 0.05f,
							"the light kept: " + kept[i] + " of " + core[i] + " at " + times + " times the top, look " + amount + ", day " + day);
					}
					// half fogged towards a grey: less kept, and fitted again the fogged colour
					float[] fogged = new float[3];
					for (int i = 0; i < 3; i++)
						fogged[i] = mix(finished[i], 0.5f, 0.5f);
					float[] hazed = sceneLight(fogged, core, amount, day);
					assertTrue(error(fogged, screenFit(hazed, amount, day)) <= HALF_STEP, "fogged, fitted again as it was");
					assertTrue(dot(hazed) <= dot(kept), "fogged keeps less");
				}
		// (what is kept of a warm lamp forty times the curve's white, unfogged, at noon and at night, the look full on)
		for (float day : new float[] {1f, 0f}) {
			float[] core = {top * 40f, top * 28f, top * 16f};
			float[] kept = sceneLight(screenFit(core, 1f, day), core, 1f, day);
			System.out.printf(java.util.Locale.ROOT, "lib/screen_fit.glsl: a lamp at 40, 28, 16 times the top, day %.0f: kept %.1f, %.1f, %.1f times%n", day, kept[0] / top,
				kept[1] / top, kept[2] / top);
		}
	}

	/**
	 * Bloom laid over in light (part 4; bloom/composite.frag, BLOOM_IN_LIGHT): its strength is what makes the glow of a bulb
	 * just short of white (0.95 of the screen's range) add as much to a middling daylit picture (0.6) as it added laid over
	 * the finished colour, the light a step of the screen stands for there over the bulb's light, times the bulb's colour.
	 */
	@Test
	void bloomsStrengthInLightIsWhatLaysAGlowOverADaylitPictureAsBefore() throws java.io.IOException {
		double bulb = 0.95, ground = 0.6;
		double bulbLight = -Math.log(1 - Math.pow(bulb, 2.2)) / EXPOSURE;
		double perStep = 2.2 * Math.pow(ground, 1.2) / (1 - Math.pow(ground, 2.2)) / EXPOSURE;
		double strength = bulb * perStep / bulbLight;
		String composite = java.nio.file.Files.readString(com.comedymonkey.aetheris.testing.GlslCompiling.ROOT.resolve("bloom/composite.frag"));
		java.util.regex.Matcher chosen = java.util.regex.Pattern.compile("const float BLOOM_IN_LIGHT = ([0-9.]+);").matcher(composite);
		assertTrue(chosen.find(), "bloom/composite.frag says its strength in light");
		assertTrue(Math.abs(Double.parseDouble(chosen.group(1)) - strength) < 0.01, "the strength chosen, " + chosen.group(1) + ", is " + strength);
	}

	private static float error(float[] a, float[] b) {
		return Math.max(Math.abs(a[0] - b[0]), Math.max(Math.abs(a[1] - b[1]), Math.abs(a[2] - b[2])));
	}

	private static float dot(float[] c) {
		return c[0] * LUMA[0] + c[1] * LUMA[1] + c[2] * LUMA[2];
	}

	private static float mix(float a, float b, float t) {
		return a + (b - a) * t;
	}

	private static float clamp(float x, float low, float high) {
		return Math.max(low, Math.min(high, x));
	}
}
