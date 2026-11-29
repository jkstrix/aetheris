package com.comedymonkey.worldrender.integration;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.util.Mth;

/**
 * Where the sun or moon is and how strongly it shines, worked out from the game's time of day and weather. The game
 * has no direction for the sun as such: it draws the sun by turning the sky about the east-west axis by the time of
 * day, and the same turn is made here (docs/analysis/01-minecraft-neoforge-rendering.md, section 6).
 */
final class SkyLight {
	/**
	 * The sun's strength at its height, on the scale the lighting uses (the exposure does not depend on it). It was 3;
	 * the project owner found daylight too bright and its shadows too harsh, and with the light from all round at 1.5
	 * this makes sunlit to shaded about two and a half to one.
	 */
	static final float SUN = 0.95f;

	/**
	 * The moon's strength on the same scale. Small, because the game's own light at night is small: measured against
	 * vanilla, a moon of 0.15 was two to four times all the rest of the night's light and made the ground a third
	 * brighter than vanilla's.
	 */
	static final float MOON = 0.03f;

	private SkyLight() {}

	/** A kind of eclipse to hold every day, for looking at one: "sun" or "moon" ({@code -Dworldrender.devEclipse}), or null. */
	private static final String FORCED = System.getProperty("worldrender.devEclipse");

	/**
	 * Whether there is an eclipse now, and how far it has got: 0 for none; 1 to 2 for one of the sun (1 as the moon first
	 * touches it, 1.5 with the sun covered, 2 as it leaves), 3 to 4 likewise for one of the moon.
	 * <p>
	 * An eclipse of the sun comes about one day in thirty, for the hundred seconds round noon. One of the moon comes on
	 * about one full moon in three, for the hundred seconds round midnight. Which days is fixed by the day's number, as
	 * for the northern lights.
	 */
	static float eclipse(ClientLevel level) {
		long time = level.getDayTime();
		long day = time / 24000, ofDay = Math.floorMod(time, 24000L);
		float chance = (((day + 77) * 0x9E3779B97F4A7C15L >>> 40) & 0xFFFF) / 65535f;
		boolean sun = "sun".equals(FORCED) || FORCED == null && chance < 1 / 30f;
		boolean moon = "moon".equals(FORCED) || FORCED == null && level.getMoonPhase() == 0 && chance > 0.66f;
		if (sun && ofDay >= 5000 && ofDay <= 7000)
			return 1 + (ofDay - 5000) / 2000f;
		if (moon && ofDay >= 17000 && ofDay <= 19000)
			return 3 + (ofDay - 17000) / 2000f;
		return 0;
	}

	/** How much of the sun an eclipse covers, 0 to 1 (the same sum as skySunCovered in shaders/lib/sky.glsl). */
	static float sunCovered(float eclipse) {
		if (eclipse < 1 || eclipse > 2)
			return 0;
		// the moon holds over the sun for the middle eighth of the eclipse (skyEclipseOffset)
		float across = Math.max(Math.abs((eclipse - 1) * 2 - 1) - 0.12f, 0) / 0.88f;
		return Mth.clamp(1 - across * 1.1f, 0, 1);
	}

	/** The direction towards the sun, wherever it is, above the horizon or below: the same turn as {@link #of}, not flipped to the moon. */
	static float[] sun(ClientLevel level, float partialTick) {
		float angle = level.getSunAngle(partialTick);
		float x = -Mth.sin(angle), y = Mth.cos(angle), z = 0.25f;
		float length = Mth.sqrt(x * x + y * y + z * z);
		return new float[] {x / length, y / length, z / length};
	}

	/**
	 * How strong the northern lights are: nothing by day, in rain, or on most nights; on about one night in four they are
	 * out, some nights more strongly than others. Which nights is fixed by the day's number, so everyone on a server and
	 * every recording of the same night sees the same.
	 */
	static float aurora(ClientLevel level, float partialTick, float daylight) {
		long night = (level.getDayTime() + 6000) / 24000;
		long mixed = night * 0x9E3779B97F4A7C15L;
		float chance = ((mixed >>> 40) & 0xFFFF) / 65535f;
		if (chance > 0.25f)
			return 0;
		return (0.55f + 0.45f * (chance / 0.25f)) * (1 - daylight) * (1 - level.getRainLevel(partialTick));
	}

	/**
	 * @return the direction towards the light (x, y, z), then its colour and strength (red, green, blue). The light is
	 *         the sun while it is above the horizon and the moon otherwise; in a dimension with no sky it has no strength
	 */
	static float[] of(ClientLevel level, float partialTick) {
		if (!level.dimensionType().hasSkyLight() || level.effects().constantAmbientLight())
			return new float[] {0, 1, 0, 0, 0, 0};
		// the angle the sky has turned: 0 at noon, a quarter turn at sunset
		float angle = level.getSunAngle(partialTick);
		float x = -Mth.sin(angle), y = Mth.cos(angle);
		boolean day = y > 0;
		if (!day) {
			x = -x;
			y = -y;
		}
		// how high the light is, 0 at the horizon to 1 overhead; it fades out as it sets so day and night meet at dusk
		float height = Mth.clamp(y, 0, 1);
		// Gradually: full strength only once the light is well up (about 37 degrees). The project owner found daylight
		// "starts too bright" when it reached full strength at 10 degrees.
		float fade = Mth.clamp(height / 0.6f, 0, 1);
		fade = fade * fade * (3 - 2 * fade);
		// rain and thunder dim it
		float weather = 1 - 0.75f * level.getRainLevel(partialTick) - 0.15f * level.getThunderLevel(partialTick);
		float strength = (day ? SUN : MOON) * fade * Math.max(0.05f, weather);
		// low sun is warmer; moonlight is cool
		float warmth = 1 - Mth.clamp(height * 2.5f, 0, 1);
		float red = day ? 1.0f : 0.7f, green = day ? 1.0f - 0.25f * warmth : 0.8f, blue = day ? 0.95f - 0.55f * warmth : 1.0f;
		// a little off the east-west line, so faces looking north and south are not lit exactly alike
		float z = 0.25f;
		float length = Mth.sqrt(x * x + y * y + z * z);
		return new float[] {x / length, y / length, z / length, red * strength, green * strength, blue * strength};
	}
}
