package com.comedymonkey.aetheris.terrain;

/**
 * The colour of the engine's sky at the horizon, worked out on the CPU, for the one thing that needs it there: the fog
 * colour given to the game, so that what the game itself draws (and what other mods draw with the game's fog) fades into
 * the same horizon the engine's sky has.
 * <p>
 * These are the same sums as {@code skyAtmosphere} in {@code shaders/lib/sky.glsl}; the two must be changed together.
 */
public final class SkyModel {
	private static final float[] AIR = {0.0487f, 0.1134f, 0.2780f};
	private static final float HAZE = 0.025f, SUN = 4.6f, MOON = 0.02f;
	/** What the ozone high up takes from low sunlight, by colour. */
	private static final float[] OZONE = {0.010f, 0.045f, 0.003f};
	private static final float[] NIGHT = {0.0030f, 0.0045f, 0.0090f};
	/** How high above the level the horizon is taken to be looked at: a little, as fog is seen against distant ground. */
	private static final float HORIZON = 0.04f;

	private SkyModel() {}

	static float airmass(float up) {
		up = Math.max(0, Math.min(1, up));
		return (float) (1 / (up + 0.15 * Math.pow(93.885 - Math.toDegrees(Math.acos(up)), -1.253)));
	}

	private static float smoothstep(float from, float to, float x) {
		float t = Math.max(0, Math.min(1, (x - from) / (to - from)));
		return t * t * (3 - 2 * t);
	}

	/** The light of a sun or moon in one direction, scattered towards the eye from another, for a light of strength 1. */
	private static void scatter(float dx, float dy, float dz, float lx, float ly, float lz, float strength, float[] into) {
		float towards = dx * lx + dy * ly + dz * lz;
		float byAir = 0.75f * (1 + towards * towards);
		// (as in the shader, but for dry air: the fog's colour does not follow the weather's share of the sun's glow)
		float byHaze = (float) (0.4224 / Math.pow(1.5776 - 1.52 * towards, 1.5) * 0.55 + 0.1351 / Math.pow(1.8649 - 1.86 * towards, 1.5) * 0.020);
		float sightAirmass = Math.min(airmass(dy), 12), lightAirmass = airmass(ly);
		float twilight = smoothstep(-0.2f, 0.03f, ly);
		for (int c = 0; c < 3; c++) {
			float air = AIR[c] + HAZE;
			float share = (AIR[c] * byAir + HAZE * byHaze) / air;
			float scattered = (float) (1 - Math.exp(-air * sightAirmass));
			float once = share * (float) Math.exp(-air * lightAirmass * 1.25) * (float) Math.exp(-OZONE[c] * lightAirmass);
			float twice = AIR[c] / air * (float) Math.exp(-air * Math.min(lightAirmass, 6) * 0.6) * 0.28f;
			into[c] += (once + twice) * scattered * twilight * strength;
		}
	}

	/**
	 * The parts of the sky's sums that are the same for every pixel of a frame, for the shaders (lib/sky.glsl,
	 * skyScatter, which does only what differs from pixel to pixel). Twenty numbers: for the sun, how much of its light
	 * arrives (three colours) and its twilight fade; its light scattered twice (three colours) and how much more the
	 * haze scatters in wet weather; the same eight for the moon; and the colour of the air straight overhead with a
	 * spare.
	 *
	 * @param cloudCover how much of the sky is cloud, 0 to 1, which is how the weather is known
	 */
	public static void frameTerms(float sunX, float sunY, float sunZ, float cloudCover, float[] into) {
		float wetter = 1 + 1.8f * smoothstep(0.52f, 0.85f, cloudCover);
		for (int c = 0; c < 3; c++)
			into[16 + c] = NIGHT[c];
		into[19] = 0;
		for (int which = 0; which < 2; which++) {
			int at = which * 8;
			float ly = which == 0 ? sunY : -sunY, strength = which == 0 ? SUN : MOON;
			// (a light well below the horizon gives the sky nothing)
			float twilight = ly <= -0.2f ? 0 : smoothstep(-0.2f, 0.03f, ly);
			float lightAirmass = airmass(ly);
			// straight up: the light is as far from the line of sight as it is from overhead
			float towards = ly, byAir = 0.75f * (1 + towards * towards);
			float byHaze = (float) (0.4224 / Math.pow(1.5776 - 1.52 * towards, 1.5) * 0.55 + 0.1351 / Math.pow(1.8649 - 1.86 * towards, 1.5) * 0.020) * wetter;
			float sightAirmass = Math.min(airmass(1), 12);
			for (int c = 0; c < 3; c++) {
				float air = AIR[c] + HAZE;
				float arriving = (float) Math.exp(-air * lightAirmass * 1.25) * (float) Math.exp(-OZONE[c] * lightAirmass) * twilight;
				float again = AIR[c] / air * (float) Math.exp(-air * Math.min(lightAirmass, 6) * 0.6) * 0.28f * twilight;
				into[at + c] = arriving;
				into[at + 4 + c] = again;
				float share = (AIR[c] * byAir + HAZE * byHaze) / air;
				into[16 + c] += (share * arriving + again) * (float) (1 - Math.exp(-air * sightAirmass)) * strength;
			}
			into[at + 3] = twilight;
			into[at + 7] = wetter;
		}
	}

	/**
	 * The sun's and the moon's light as the air leaves it, the same for every pixel of a frame, for the shaders that
	 * worked it out at every pixel (review SH6): nine numbers, in float and in the order the shaders take them. The sun's
	 * light through the whole depth of air on its line, as lib/sky.glsl colours its disc ({@code exp(-air *
	 * skyAirmass(sun.y))}, three colours); the moon's through half that, as its face is coloured; and the sun's and the
	 * moon's light together as they reach the clouds (sky/clouds.frag's {@code sunlight + moonlight}).
	 *
	 * @param sunY the height of the direction towards the sun (uSky.y)
	 * @param look how much of the look there is (uLook.x)
	 */
	static void throughAir(float sunY, float look, float[] into) {
		float sunAirmass = airmass(sunY), moonAirmass = airmass(-sunY);
		float sunUp = smoothstep(-0.1f, 0.05f, sunY), moonUp = smoothstep(-0.1f, 0.05f, -sunY);
		float[] moonTint = {0.6f, 0.7f, 1.0f};
		for (int c = 0; c < 3; c++) {
			float air = AIR[c] + HAZE;
			into[c] = (float) Math.exp(-air * sunAirmass);
			into[3 + c] = (float) Math.exp(-air * moonAirmass * 0.5f);
			float sunlight = (float) Math.exp(-air * sunAirmass * 0.9f) * (float) Math.exp(-OZONE[c] * sunAirmass) * SUN * 0.75f * sunUp;
			float moonlight = moonTint[c] * MOON * 3.0f * (1.0f + 3.0f * look) * moonUp;
			into[6 + c] = sunlight + moonlight;
		}
	}

	/**
	 * The sky's colour at the horizon in the direction the camera looks, as a colour for the screen (0 to 1).
	 *
	 * @param sunX     the direction towards the sun, wherever it is, above the horizon or below
	 * @param lookX    the direction the camera looks along the ground (need not be of length 1; the zero vector looks east)
	 * @param exposure how bright the picture is made before it is fitted to the screen (TerrainRenderer.exposure)
	 */
	public static float[] horizon(float sunX, float sunY, float sunZ, float lookX, float lookZ, float exposure) {
		float length = (float) Math.sqrt(lookX * lookX + lookZ * lookZ);
		float dx = length < 1.0e-4f ? 1 : lookX / length, dz = length < 1.0e-4f ? 0 : lookZ / length, dy = HORIZON;
		float norm = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
		dx /= norm;
		dy /= norm;
		dz /= norm;
		float[] light = {NIGHT[0], NIGHT[1], NIGHT[2]};
		scatter(dx, dy, dz, sunX, sunY, sunZ, SUN, light);
		scatter(dx, dy, dz, -sunX, -sunY, -sunZ, MOON, light);
		for (int c = 0; c < 3; c++)
			light[c] = (float) Math.pow(1 - Math.exp(-light[c] * exposure), 1 / 2.2);
		return light;
	}
}
