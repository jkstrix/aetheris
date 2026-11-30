package com.comedymonkey.aetheris.terrain;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import org.junit.jupiter.api.Test;

/** How a shape's quad looks, packed into two words for the ray tracer (ShapeLooks); the shader's side is TraceShaderTest's. */
class ShapeLooksTest {
	@Test
	void aColourAndItsLightGoIntoOneWordAByteEach() {
		int word = ShapeLooks.colour(1, 0.5f, 0, 7, 12);
		assertEquals(255, word & 255, "red");
		assertEquals(128, word >> 8 & 255, "green");
		assertEquals(0, word >> 16 & 255, "blue");
		assertEquals(7, word >>> 24 & 15, "block light, the low four bits of the top byte");
		assertEquals(12, word >>> 28, "sky light, the high four");
		// what is out of range is kept to it
		int over = ShapeLooks.colour(2, -1, Float.NaN, 20, -3);
		assertEquals(255, over & 255);
		assertEquals(0, over >> 8 & 255);
		assertEquals(0, over >> 16 & 255, "no number is none");
		assertEquals(15, over >>> 24 & 15);
		assertEquals(0, over >>> 28);
	}

	@Test
	void everyWayAQuadMayFaceComesBackWithinAThousandth() {
		int tried = 0;
		for (int a = 0; a < 48; a++)
			for (int b = -23; b <= 23; b++) {
				double turn = a * Math.PI / 24, lean = b * Math.PI / 48;
				float x = (float) (Math.cos(lean) * Math.cos(turn)), y = (float) Math.sin(lean), z = (float) (Math.cos(lean) * Math.sin(turn));
				// (not of length one: the length does not matter)
				float[] back = ShapeLooks.unpackFacing(ShapeLooks.facing(x * 3, y * 3, z * 3));
				assertEquals(x, back[0], 1e-3, "x of " + a + ", " + b);
				assertEquals(y, back[1], 1e-3, "y of " + a + ", " + b);
				assertEquals(z, back[2], 1e-3, "z of " + a + ", " + b);
				tried++;
			}
		for (float[] axis : new float[][] {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}}) {
			float[] back = ShapeLooks.unpackFacing(ShapeLooks.facing(axis[0], axis[1], axis[2]));
			for (int i = 0; i < 3; i++)
				assertEquals(axis[i], back[i], 1e-3, "straight along an axis");
		}
		assertEquals(48 * 47, tried);
		float[] none = ShapeLooks.unpackFacing(ShapeLooks.facing(0, 0, 0));
		assertEquals(1, none[1], 1e-3, "no direction at all is up");
	}

	@Test
	void aQuadsLookIsTwoWordsInTheOrderOfTheQuads() {
		ByteBuffer looks = ByteBuffer.allocateDirect(3 * ShapeLooks.BYTES).order(ByteOrder.nativeOrder());
		ShapeLooks.put(looks, 2, 0x12345678, 0x9ABCDEF0);
		assertEquals(8, ShapeLooks.BYTES);
		assertEquals(0x12345678, looks.getInt(16));
		assertEquals(0x9ABCDEF0, looks.getInt(20));
	}
}
