package com.comedymonkey.aetheris.compat.veil;

/**
 * How a Veil light's numbers become the engine's: the arithmetic of {@link VeilLights}, on plain numbers. It names no
 * class of Veil's, so it can be loaded, and tested, without Veil.
 * <p>
 * Veil adds a light to the finished picture: on a surface of colour {@code A} (as it looks on the screen) a point light
 * of colour {@code C} and brightness {@code B} adds {@code A × C × B × facing × falloff} (most of it; Veil's shader
 * adds a twentieth of the light uncoloured by the surface). The engine adds light before the picture is fitted to the
 * screen, as linear light that the surface's own linear colour then scatters. There is no exact conversion between the
 * two: an amount added on the screen is a little linear light on a dark surface and a great deal on a lit one. The
 * colour is made linear (so that the hue a dark surface takes is the hue Veil gives it), and the brightness is taken as
 * an amount of linear light as it stands, which lands between those two cases; the player's strength setting scales it
 * from there. Veil's falloff and facing are reproduced by lib/lighting.glsl itself.
 */
public final class VeilLightValues {
	/** The power the engine takes a colour as seen on the screen to, to make it linear (lib/lighting.glsl, toLinear). */
	private static final double GAMMA = 2.2;
	/**
	 * The widest an area light's spread reaches Veil's shader: Veil packs the angle into an unsigned 16-bit number as
	 * {@code angle × 10430.219} (AreaLightData.store), which tops out at a full turn.
	 */
	private static final double FULL_TURN = 2 * Math.PI;

	private VeilLightValues() {}

	/**
	 * One channel of a Veil light's colour, as the linear light the engine adds.
	 *
	 * @param channel    the colour's red, green or blue as Veil has it (0 to 1 for an ordinary colour; less than 0 is none)
	 * @param brightness the light's brightness (less than 0 is none)
	 * @param strength   the player's strength setting, 1 for the standard
	 */
	public static double light(double channel, double brightness, double strength) {
		if (!(channel > 0) || !(brightness > 0) || !(strength > 0))
			return 0;
		return Math.pow(channel, GAMMA) * brightness * strength;
	}

	/**
	 * The way an area light shines, as a direction of length 1, from its orientation. Veil's area light lies in its own
	 * plane and shines along that plane's z, and the orientation turns the world into the light's own space (Veil's
	 * area.vsh puts the light's shape into the world with the orientation's inverse), so the way is the orientation's
	 * inverse applied to (0, 0, 1). An orientation of no length is taken as none, leaving (0, 0, 1).
	 */
	public static double[] areaWay(double x, double y, double z, double w) {
		double norm = x * x + y * y + z * z + w * w;
		if (!(norm > 1.0e-12) || !Double.isFinite(norm))
			return new double[] {0, 0, 1};
		// the inverse of a turn by (x, y, z, w) is the turn by (-x, -y, -z, w), divided through by the length squared
		double s = 2 / norm;
		double wayX = s * (x * z - w * y), wayY = s * (y * z + w * x), wayZ = 1 - s * (x * x + y * y);
		double length = Math.sqrt(wayX * wayX + wayY * wayY + wayZ * wayZ);
		return new double[] {wayX / length, wayY / length, wayZ / length};
	}

	/**
	 * How far from the way it shines an area light's light reaches, in radians, as it reaches Veil's shader: its angle,
	 * held to a full turn; 0 (no light at all) for an angle that is not more than 0.
	 */
	public static double areaSpread(double angle) {
		return angle > 0 ? Math.min(angle, FULL_TURN) : 0;
	}
}
