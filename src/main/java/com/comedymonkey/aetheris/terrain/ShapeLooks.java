package com.comedymonkey.aetheris.terrain;

import java.nio.ByteBuffer;

/**
 * How each quad of a shape given to the ray tracer looks (SunTracer.setEntities and its like, with looks): what a mirrored
 * ray brings back from it when it meets it. Two 32-bit words a quad, in the order the quads are given:
 * <ol>
 * <li>its colour, red, green and blue a byte each as the texture has them (not made linear), and in the top byte the
 * light it is drawn in, the block light in the low four bits and the sky light in the high four (0 to 15 each);</li>
 * <li>which way it faces, as two numbers of sixteen bits, the engine's octahedral packing (lib/terrain_frame.glsl's
 * packNormal) from -1 to 1 spread over 0 to 65535, the first in the low half.</li>
 * </ol>
 * The ray shader takes them apart (TracedSun.SHADER, meet); TraceShaderTest holds the two sides together. Plain
 * arithmetic, kept apart so that it can be tested without a graphics card.
 */
public final class ShapeLooks {
	/** Bytes a quad's look takes: two words. */
	public static final int BYTES = 8;

	private ShapeLooks() {}

	/**
	 * The first word: a colour (each 0 to 1, as the texture has it) and the light it is drawn in.
	 *
	 * @param blockLight 0 to 15
	 * @param skyLight   0 to 15
	 */
	public static int colour(float red, float green, float blue, int blockLight, int skyLight) {
		return channel(red) | channel(green) << 8 | channel(blue) << 16 | (clamp(blockLight, 0, 15) | clamp(skyLight, 0, 15) << 4) << 24;
	}

	/** The second word: which way a quad faces. The direction need not be of length one; none at all is taken as up. */
	public static int facing(float x, float y, float z) {
		float sum = Math.abs(x) + Math.abs(y) + Math.abs(z);
		if (!(sum > 1.0e-12f)) {
			x = 0;
			y = 1;
			z = 0;
			sum = 1;
		}
		float u = x / sum, v = y / sum;
		if (z < 0) {
			float turnedU = (1 - Math.abs(v)) * (u >= 0 ? 1 : -1), turnedV = (1 - Math.abs(u)) * (v >= 0 ? 1 : -1);
			u = turnedU;
			v = turnedV;
		}
		return half(u) | half(v) << 16;
	}

	/** Writes a quad's look where the {@code quad}th belongs. */
	public static void put(ByteBuffer looks, int quad, int colour, int facing) {
		looks.putInt(quad * BYTES, colour).putInt(quad * BYTES + 4, facing);
	}

	/** The direction a facing word stands for, as the ray shader takes it apart (its unpackNormal), of length one. */
	public static float[] unpackFacing(int facing) {
		float u = (facing & 0xFFFF) / 65535f * 2 - 1, v = (facing >>> 16) / 65535f * 2 - 1;
		float x = u, y = v, z = 1 - Math.abs(u) - Math.abs(v);
		if (z < 0) {
			x = (1 - Math.abs(v)) * (u >= 0 ? 1 : -1);
			y = (1 - Math.abs(u)) * (v >= 0 ? 1 : -1);
		}
		float length = (float) Math.sqrt(x * x + y * y + z * z);
		return new float[] {x / length, y / length, z / length};
	}

	private static int channel(float value) {
		return clamp(Math.round(value * 255f), 0, 255);
	}

	private static int half(float value) {
		return clamp(Math.round((value * 0.5f + 0.5f) * 65535f), 0, 65535);
	}

	private static int clamp(int value, int low, int high) {
		return Math.max(low, Math.min(high, value));
	}
}
