package com.comedymonkey.aetheris.terrain;

import java.nio.ByteBuffer;

/**
 * Numbers the shaders worked out at every pixel that are the same for the whole frame, worked out here once (review
 * SH6) and put in the frame's uniform block after everything else (lib/terrain_frame.glsl, from uLookTerms on). Each is
 * worked out from the block's own numbers as they stand in it, by the sums the shaders did, in float and in the order
 * they took them; each shader says beside where it reads one what it was.
 * <p>
 * The card's own exp, pow, sin, cos, acos, square root and division are close approximations, where Java's are
 * rounded exactly, so a number here may differ from what a pixel worked out in its last bit or two. All of them colour
 * or scale light and none decides anything (where one of them is nought, as lookDay is by night, it is exactly nought
 * on both), so the picture is the same to far within a step of the screen.
 */
final class FrameTerms {
	/** How many bytes they take: ten four-part vectors. */
	static final int BYTES = 10 * 16;

	private FrameTerms() {}

	/** Works them out from the block's numbers in {@code u}, which must be written already, and writes them into it. */
	static void put(ByteBuffer u) {
		float sunY = u.getFloat(FrameUniforms.SKY + 4);
		float sunR = u.getFloat(FrameUniforms.SUN_COLOR), sunG = u.getFloat(FrameUniforms.SUN_COLOR + 4), sunB = u.getFloat(FrameUniforms.SUN_COLOR + 8);
		float[] look = new float[4];
		look(sunY, sunR, sunG, sunB, look);
		put(u, FrameUniforms.LOOK_TERMS, look[0], look[1], look[2], look[3]);
		float[] air = new float[9];
		SkyModel.throughAir(sunY, u.getFloat(FrameUniforms.LOOK), air);
		put(u, FrameUniforms.SUN_THROUGH_AIR, air[0], air[1], air[2], 0);
		put(u, FrameUniforms.MOON_THROUGH_AIR, air[3], air[4], air[5], 0);
		put(u, FrameUniforms.CLOUD_LIGHT, air[6], air[7], air[8], 0);
		float[] drift = new float[2];
		hazeDrift(u.getFloat(FrameUniforms.TIME), drift);
		put(u, FrameUniforms.HAZE_DRIFT, drift[0], drift[1], 0, 0);
		// (the matrix is kept a column at a time: row r of column c at (c * 4 + r) * 4)
		int view = FrameUniforms.VIEW_PROJECTION;
		put(u, FrameUniforms.VIEW_SCALE, length(u.getFloat(view), u.getFloat(view + 16), u.getFloat(view + 32)),
			length(u.getFloat(view + 4), u.getFloat(view + 20), u.getFloat(view + 36)), 0, 0);
		float[] hue = new float[3];
		shaftColour(sunR, sunG, sunB, hue);
		put(u, FrameUniforms.SHAFT_COLOUR, hue[0], hue[1], hue[2], 0);
		float[] around = new float[9];
		surroundings(u.getFloat(FrameUniforms.FOG_COLOR), u.getFloat(FrameUniforms.FOG_COLOR + 4), u.getFloat(FrameUniforms.FOG_COLOR + 8),
			u.getFloat(FrameUniforms.SKY_COLOR), u.getFloat(FrameUniforms.SKY_COLOR + 4), u.getFloat(FrameUniforms.SKY_COLOR + 8), sunR, sunG, sunB, around);
		put(u, FrameUniforms.SURROUND_HORIZON, around[0], around[1], around[2], 0);
		put(u, FrameUniforms.SURROUND_OVERHEAD, around[3], around[4], around[5], 0);
		put(u, FrameUniforms.SURROUND_GROUND, around[6], around[7], around[8], 0);
	}

	/**
	 * Writes again the measures {@link #put} wrote from the sun's colour, as they are with no sun at all: the look's measures
	 * (no sky with a sun in it, so none of the look's palette) and the surroundings mirrored. For the End's storm, whose flash
	 * is given to the passes as the sun's light (EndAtmosphere, E5) in a dimension that has no sun, and must not bring the
	 * Overworld's look and sky in with it.
	 */
	static void putWithoutSun(ByteBuffer u) {
		float[] look = new float[4];
		look(u.getFloat(FrameUniforms.SKY + 4), 0, 0, 0, look);
		put(u, FrameUniforms.LOOK_TERMS, look[0], look[1], look[2], look[3]);
		float[] around = new float[9];
		surroundings(u.getFloat(FrameUniforms.FOG_COLOR), u.getFloat(FrameUniforms.FOG_COLOR + 4), u.getFloat(FrameUniforms.FOG_COLOR + 8),
			u.getFloat(FrameUniforms.SKY_COLOR), u.getFloat(FrameUniforms.SKY_COLOR + 4), u.getFloat(FrameUniforms.SKY_COLOR + 8), 0, 0, 0, around);
		put(u, FrameUniforms.SURROUND_HORIZON, around[0], around[1], around[2], 0);
		put(u, FrameUniforms.SURROUND_OVERHEAD, around[3], around[4], around[5], 0);
		put(u, FrameUniforms.SURROUND_GROUND, around[6], around[7], around[8], 0);
	}

	/**
	 * lib/look.glsl's measures of the frame: how far it is day, night and sunrise or sunset, by the sun's height, and
	 * whether there is a sky with a sun or moon in it at all.
	 *
	 * @param sunY the height of the direction towards the sun (uSky.y)
	 * @param into lookDay, lookDark, lookTwilight, lookSky
	 */
	static void look(float sunY, float sunR, float sunG, float sunB, float[] into) {
		float sky = Math.max(sunR, Math.max(sunG, sunB)) > 0 ? 1 : 0;
		into[0] = smoothstep(-0.05f, 0.12f, sunY) * sky;
		into[1] = (1 - smoothstep(-0.12f, 0.05f, sunY)) * sky;
		into[2] = smoothstep(-0.14f, -0.02f, sunY) * (1 - smoothstep(0.12f, 0.38f, sunY)) * sky;
		into[3] = sky;
	}

	/**
	 * The cosine and sine of where the haze's drift is round its circle (sky/volumetric.frag, hazeAt), once round in the
	 * 180 seconds of the game's clock.
	 *
	 * @param seconds the game's clock (uTime.x)
	 */
	static void hazeDrift(float seconds, float[] into) {
		float turn = seconds * (6.2831853f / 180.0f);
		into[0] = (float) Math.cos(turn);
		into[1] = (float) Math.sin(turn);
	}

	/** The light in the air's hue (sky/volumetric.frag): the light's colour with its brightest part at 1, for the screen. */
	static void shaftColour(float sunR, float sunG, float sunB, float[] into) {
		float most = Math.max(Math.max(sunR, sunG), Math.max(sunB, 1.0e-4f));
		into[0] = (float) Math.pow(sunR / most, 1.0f / 2.2f);
		into[1] = (float) Math.pow(sunG / most, 1.0f / 2.2f);
		into[2] = (float) Math.pow(sunB / most, 1.0f / 2.2f);
	}

	/**
	 * lib/lighting.glsl's stand-in for what a polished surface mirrors (surroundings): the horizon in the fog's colour and
	 * the sky overhead in the sky's, as light, at a brightness that goes with the sun's; and open ground, a dull green-grey
	 * lit by the sun and the sky.
	 *
	 * @param into the horizon, the sky overhead and the ground, three colours each
	 */
	static void surroundings(float fogR, float fogG, float fogB, float skyR, float skyG, float skyB, float sunR, float sunG, float sunB, float[] into) {
		float sunStrength = Math.max(sunR, Math.max(sunG, sunB));
		float brightness = 0.25f + sunStrength * 0.3f;
		float[] fog = {fogR, fogG, fogB}, sky = {skyR, skyG, skyB}, ground = {0.16f, 0.17f, 0.11f};
		float lit = sunStrength * 0.8f + 0.35f;
		for (int c = 0; c < 3; c++) {
			into[c] = toLinear(fog[c]) * brightness;
			into[3 + c] = toLinear(sky[c]) * brightness;
			into[6 + c] = ground[c] * lit;
		}
	}

	/** lib/lighting.glsl's toLinear, for one colour. */
	private static float toLinear(float c) {
		return (float) Math.pow(c, 2.2f);
	}

	/** GLSL's smoothstep, in float. */
	static float smoothstep(float from, float to, float x) {
		float t = Math.max(0, Math.min(1, (x - from) / (to - from)));
		return t * t * (3 - 2 * t);
	}

	private static float length(float x, float y, float z) {
		return (float) Math.sqrt(x * x + y * y + z * z);
	}

	private static void put(ByteBuffer u, int at, float x, float y, float z, float w) {
		u.putFloat(at, x).putFloat(at + 4, y).putFloat(at + 8, z).putFloat(at + 12, w);
	}
}
