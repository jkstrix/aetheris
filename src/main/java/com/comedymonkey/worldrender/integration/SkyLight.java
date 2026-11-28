package com.comedymonkey.worldrender.integration;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.util.Mth;

/**
 * Where the sun or moon is and how strongly it shines, worked out from the game's time of day and weather. The game
 * has no direction for the sun as such: it draws the sun by turning the sky about the east-west axis by the time of
 * day, and the same turn is made here (docs/analysis/01-minecraft-neoforge-rendering.md, section 6).
 */
final class SkyLight {
	private SkyLight() {}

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
		float fade = Mth.clamp(height * 6, 0, 1);
		// rain and thunder dim it
		float weather = 1 - 0.75f * level.getRainLevel(partialTick) - 0.15f * level.getThunderLevel(partialTick);
		float strength = (day ? 3.0f : 0.12f) * fade * Math.max(0.05f, weather);
		// low sun is warmer; moonlight is cool
		float warmth = 1 - Mth.clamp(height * 2.5f, 0, 1);
		float red = day ? 1.0f : 0.55f, green = day ? 1.0f - 0.25f * warmth : 0.65f, blue = day ? 0.95f - 0.55f * warmth : 1.0f;
		// a little off the east-west line, so faces looking north and south are not lit exactly alike
		float z = 0.25f;
		float length = Mth.sqrt(x * x + y * y + z * z);
		return new float[] {x / length, y / length, z / length, red * strength, green * strength, blue * strength};
	}
}
