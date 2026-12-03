package com.comedymonkey.aetheris.terrain;

import java.nio.ByteBuffer;

/**
 * Each light of the frame (uLightPlace, uLightColor in lib/terrain_frame.glsl) taken apart once, here, for the lighting
 * passes (review SH9 and LMP14): its marks out of its colour's blue, lava's wavering for this frame, its colour made
 * strong, the way it throws its light and how far it is handed over to the far rule. lib/lighting.glsl's directBlockLight
 * did all of it again at every pixel the light might reach, some tens of millions of times a frame in a street of lamps,
 * for numbers that depend on the light and the frame alone. It reads them now from uLampHue, uLampWay and uLampOwn, which
 * this writes after everything else in the block.
 * <p>
 * The rules are lib/lamp_marks.glsl's and lib/lamps.glsl's lampAt (which the light in the air and the steadying of the
 * lamps' rays still use, and which farLampsLight copies for the far lamps), followed step for step in float: the marks
 * are whole numbers and come out the same to the bit. The card's sine, square root and division are close approximations
 * where Java's are rounded exactly, so the wavering, an added light's way and spread, the colour made strong and the
 * hand-over may differ from what a pixel worked out in a float's last bit or two (the wavering's sines, of numbers of some
 * thousands, by a few parts in a hundred thousand of its flicker). None of that can be seen.
 */
final class LampRecords {
	/** What a light is, in uLampOwn's fourth number: lib/terrain_frame.glsl's LAMP_RECORD_*. */
	static final int ADDED = 1, SHADOWLESS = 2, ALSO_DRAWN = 4, PORTAL = 8, AIMED = 16;
	/** How many lights the block has room for (uLightPlace's length). */
	static final int LIGHTS = 64;
	/** How many bytes the three arrays take. */
	static final int BYTES = 3 * LIGHTS * 16;
	/** lib/lamps.glsl's lampOwnColour's weights for brightness. */
	private static final float LUMA_R = 0.299f, LUMA_G = 0.587f, LUMA_B = 0.114f;

	private LampRecords() {}

	/** Takes apart the lights in {@code u}, whose lights, camera, clock and far lamps' numbers must be written already, into it. */
	static void put(ByteBuffer u) {
		int count = (int) u.getFloat(FrameUniforms.LIGHT_INFO);
		int cameraX = u.getInt(FrameUniforms.CAMERA_BLOCK), cameraY = u.getInt(FrameUniforms.CAMERA_BLOCK + 4), cameraZ = u.getInt(FrameUniforms.CAMERA_BLOCK + 8);
		float fractionX = u.getFloat(FrameUniforms.CAMERA_FRACTION), fractionY = u.getFloat(FrameUniforms.CAMERA_FRACTION + 4),
			fractionZ = u.getFloat(FrameUniforms.CAMERA_FRACTION + 8), seconds = u.getFloat(FrameUniforms.TIME);
		float farLamps = u.getFloat(FrameUniforms.FAR_LAMPS), farRange = u.getFloat(FrameUniforms.FAR_LAMPS + 4), farEdge = u.getFloat(FrameUniforms.FAR_LAMPS + 8);
		float[] record = new float[12];
		for (int i = 0; i < LIGHTS; i++) {
			if (i < count) {
				int place = FrameUniforms.LIGHT_PLACE + i * 16, colour = FrameUniforms.LIGHT_COLOR + i * 16;
				float x = u.getFloat(place), y = u.getFloat(place + 4), z = u.getFloat(place + 8), reach = u.getFloat(place + 12);
				decode(x, y, z, u.getFloat(colour), u.getFloat(colour + 4), u.getFloat(colour + 8), u.getFloat(colour + 12), cameraX, cameraY, cameraZ, fractionX,
					fractionY, fractionZ, seconds, record);
				record[7] = handOver(x, y, z, reach, farLamps, farRange, farEdge, u.getFloat(FrameUniforms.LIGHT_FADE + i * 4));
			} else {
				java.util.Arrays.fill(record, 0);
			}
			for (int k = 0; k < 4; k++) {
				u.putFloat(FrameUniforms.LAMP_HUE + i * 16 + k * 4, record[k]);
				u.putFloat(FrameUniforms.LAMP_WAY + i * 16 + k * 4, record[4 + k]);
				u.putFloat(FrameUniforms.LAMP_OWN + i * 16 + k * 4, record[8 + k]);
			}
		}
	}

	/**
	 * One light taken apart, as lib/lamps.glsl's lampAt and lampOwnColour take it apart.
	 *
	 * @param x       where it is, relative to the camera (uLightPlace's xyz)
	 * @param red     its colour and marks as uLightColor carries them, and kind its fourth number
	 * @param cameraX the camera's block (uCameraBlock) and fractionX where it is within it (uCameraFraction)
	 * @param seconds the game's clock (uTime.x)
	 * @param into    twelve numbers, uLampHue's four, uLampWay's and uLampOwn's (the eighth, the hand-over, nought: see handOver)
	 */
	static void decode(float x, float y, float z, float red, float green, float blue, float kind, int cameraX, int cameraY, int cameraZ, float fractionX,
		float fractionY, float fractionZ, float seconds, float[] into) {
		java.util.Arrays.fill(into, 0);
		// a carried light: its colour as it is
		if (kind > 0.5f && kind < 1.5f) {
			into[0] = red;
			into[1] = green;
			into[2] = blue;
			return;
		}
		float marks = (float) Math.floor(blue / 8.0f);
		if (marks > 127.5f) {
			// an added light: its marks are 128 and up, and for one that shines one way its way rides in red and green
			float foldedX = (float) Math.floor(red / 8.0f), foldedY = (float) Math.floor(green / 8.0f);
			into[0] = red - foldedX * 8.0f;
			into[1] = green - foldedY * 8.0f;
			into[2] = blue - marks * 8.0f;
			marks -= 128.0f;
			int what = ADDED;
			if (mod(marks, 2.0f) > 0.5f)
				what |= SHADOWLESS;
			if (mod((float) Math.floor(marks / 2.0f), 2.0f) > 0.5f)
				what |= ALSO_DRAWN;
			float cone = (float) Math.floor(marks / 4.0f);
			if (cone > 0.5f) {
				addedWay(foldedX, foldedY, into, 4);
				into[3] = cone / 255.0f * 6.2831853f;
			}
			into[11] = what;
			return;
		}
		// a light-giving block: the way it throws its light (1 to 6), 8 more for one that wavers, 16 more a Nether portal's,
		// 32 more a beacon's, 64 more an End portal's
		float aim = marks;
		float hueR = red, hueG = green, hueB = blue - aim * 8.0f;
		float wavers = 1.0f;
		int what = 0;
		if (aim > 63.5f)
			aim -= 64.0f;
		if (aim > 31.5f)
			aim -= 32.0f;
		if (aim > 15.5f) {
			aim -= 16.0f;
			what |= PORTAL;
		}
		if (aim > 7.5f) {
			aim -= 8.0f;
			wavers = wavers(x, y, z, cameraX, cameraY, cameraZ, fractionX, fractionY, fractionZ, seconds);
			hueR *= wavers;
			hueG *= wavers;
			hueB *= wavers;
		}
		if (aim > 0.5f) {
			what |= AIMED;
			aimWay(aim, into, 4);
		}
		into[0] = hueR;
		into[1] = hueG;
		into[2] = hueB;
		into[3] = wavers;
		// lampOwnColour: the hue at plain light's brightness, made strong
		float bright = Math.max(hueR * LUMA_R + hueG * LUMA_G + hueB * LUMA_B, 0.3f);
		float ownR = hueR / bright, ownG = hueG / bright, ownB = hueB / bright;
		float grey = ownR * LUMA_R + ownG * LUMA_G + ownB * LUMA_B;
		into[8] = Math.max(mix(grey, ownR, 2.2f), 0.0f);
		into[9] = Math.max(mix(grey, ownG, 2.2f), 0.0f);
		into[10] = Math.max(mix(grey, ownB, 2.2f), 0.0f);
		into[11] = what;
	}

	/** lib/lamp_marks.glsl's lampWavers: how a light that wavers wavers this frame, at its place relative to the camera. */
	static float wavers(float x, float y, float z, int cameraX, int cameraY, int cameraZ, float fractionX, float fractionY, float fractionZ, float seconds) {
		float atX = (float) (cameraX & 1023) + fractionX + x, atY = (float) (cameraY & 1023) + fractionY + y, atZ = (float) (cameraZ & 1023) + fractionZ + z;
		float own = atX * 1.7f + atZ * 2.3f + atY * 0.9f, turn = 6.2831853f * seconds / 180.0f;
		return 0.8f + 0.2f * (0.6f * (float) Math.sin(turn * 67.0f + own) + 0.4f * (float) Math.sin(turn * 151.0f + own * 1.9f));
	}

	/** lib/lamp_marks.glsl's lampAimWay: the way a block throws its light, from its aim (1 to 6). */
	private static void aimWay(float aim, float[] into, int at) {
		into[at] = into[at + 1] = into[at + 2] = 0;
		if (aim < 1.5f)
			into[at] = 1;
		else if (aim < 2.5f)
			into[at] = -1;
		else if (aim < 3.5f)
			into[at + 1] = 1;
		else if (aim < 4.5f)
			into[at + 1] = -1;
		else if (aim < 5.5f)
			into[at + 2] = 1;
		else
			into[at + 2] = -1;
	}

	/** lib/lamp_marks.glsl's lampAddedWay: an added light's way, unfolded from the octahedron its two numbers were folded onto. */
	private static void addedWay(float foldedX, float foldedY, float[] into, int at) {
		float fx = foldedX / 255.0f * 2.0f - 1.0f, fy = foldedY / 255.0f * 2.0f - 1.0f;
		float wx = fx, wy = fy, wz = 1.0f - Math.abs(fx) - Math.abs(fy);
		float under = Math.max(-wz, 0.0f);
		wx += wx >= 0.0f ? -under : under;
		wy += wy >= 0.0f ? -under : under;
		float length = (float) Math.sqrt(wx * wx + wy * wy + wz * wz);
		into[at] = wx / length;
		into[at + 1] = wy / length;
		into[at + 2] = wz / length;
	}

	/**
	 * lib/terrain_frame.glsl's lampHandOver as it was worked out there: how far a light is handed over from the near rule
	 * to the far rule, 0 to 1.
	 *
	 * @param farLamps uFarLamps.x, and farRange and farEdge its y and z
	 * @param fade     the light's uLightFade
	 */
	static float handOver(float x, float y, float z, float reach, float farLamps, float farRange, float farEdge, float fade) {
		if (farLamps < 0.5f)
			return 0.0f;
		float edge = Math.min(farRange + reach, farEdge);
		float band = Math.max((float) FarLamps.HAND_OVER_LEAST_BAND, Math.min((float) FarLamps.HAND_OVER_BAND, edge * 0.4f));
		float away = (float) Math.sqrt(x * x + y * y + z * z);
		return Math.max(FrameTerms.smoothstep(edge - band, edge - (float) FarLamps.HAND_OVER_SLACK, away), fade);
	}

	/** GLSL's mod, in float. */
	private static float mod(float x, float y) {
		return x - y * (float) Math.floor(x / y);
	}

	/** GLSL's mix, as its specification writes it. */
	private static float mix(float from, float to, float share) {
		return from * (1.0f - share) + to * share;
	}
}
