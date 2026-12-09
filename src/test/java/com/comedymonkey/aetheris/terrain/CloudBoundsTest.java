package com.comedymonkey.aetheris.terrain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;

import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.junit.jupiter.api.Test;

/**
 * The part of the screen the clouds are drawn in (CloudBounds) holds every pixel sky/clouds.frag would draw cloud at, as
 * the shader finds its line of sight, in floats; and it is the whole screen with the camera inside the layer, nothing
 * looking away from the layer, and less than the whole looking at its edge.
 */
class CloudBoundsTest {
	private static final int WIDTH = 192, HEIGHT = 108;

	/** sky/clouds.frag's line of sight and its test, in floats as the card works them, at a pixel's middle. */
	static boolean shaderDraws(Matrix4f inverse, int column, int row, float under) {
		float top = under + CloudBounds.CLOUD_THICK;
		float screenX = (column + 0.5f) / WIDTH, screenY = (row + 0.5f) / HEIGHT;
		Vector4f far = inverse.transform(new Vector4f(screenX * 2 - 1, screenY * 2 - 1, 1, 1));
		float fx = far.x / far.w, fy = far.y / far.w, fz = far.z / far.w;
		float length = (float) Math.sqrt(fx * fx + fy * fy + fz * fz);
		float up = fy / length, from = 0, leaves = CloudBounds.CLOUD_END;
		if (Math.abs(up) > 1.0e-5f) {
			float one = under / up, other = top / up;
			from = Math.max(Math.min(one, other), 0);
			leaves = Math.min(Math.max(one, other), leaves);
		} else if (under > 0 || top < 0) {
			return false;
		}
		return leaves > from;
	}

	static Matrix4f view(float fovDegrees, float pitch, float yaw, float roll, float far) {
		return new Matrix4f().perspective((float) Math.toRadians(fovDegrees), (float) WIDTH / HEIGHT, 0.05f, far).rotateZ(roll).rotateX(pitch).rotateY(yaw);
	}

	/** Every pixel the shader draws is in the part found, over many views and cloud heights. */
	@Test
	void everyPixelTheShaderDrawsIsInThePartFound() {
		Random random = new Random(29);
		int bounded = 0, none = 0, whole = 0;
		for (int trial = 0; trial < 400; trial++) {
			float pitch = (random.nextFloat() - 0.5f) * (float) Math.PI;
			float roll = trial % 5 == 0 ? (random.nextFloat() - 0.5f) * 0.6f : 0;
			// (the far limit as far terrain moves it: up to 2,048 chunks; and now and then farther than the box is trusted for)
			Matrix4f view = view(20 + random.nextInt(100), pitch, random.nextFloat() * 6.3f, roll, trial % 10 == 9 ? 200000 : 200 + random.nextInt(33000));
			if (trial % 7 == 0)
				view.translateLocal((random.nextFloat() - 0.5f) / WIDTH, (random.nextFloat() - 0.5f) / HEIGHT, 0);
			float under = switch (trial % 4) {
				case 0 -> random.nextFloat() * 300;
				case 1 -> -random.nextFloat() * 300 - CloudBounds.CLOUD_THICK;
				case 2 -> (random.nextFloat() - 0.5f) * 10;
				default -> (random.nextFloat() - 0.5f) * 12000;
			};
			int[] part = CloudBounds.region(view, under, WIDTH, HEIGHT);
			if (part == null) {
				whole++;
				continue;
			}
			if (part.length == 0)
				none++;
			else
				bounded++;
			Matrix4f inverse = new Matrix4f(view).invert();
			for (int row = 0; row < HEIGHT; row++)
				for (int column = 0; column < WIDTH; column++)
					if (shaderDraws(inverse, column, row, under))
						assertTrue(part.length == 4 && column >= part[0] && column < part[0] + part[2] && row >= part[1] && row < part[1] + part[3],
							"trial " + trial + ": the pixel " + column + ", " + row + " draws cloud outside " + java.util.Arrays.toString(part));
		}
		assertTrue(bounded > 100, "parts of the screen: " + bounded);
		assertTrue(none > 30, "none of it: " + none);
		assertTrue(whole > 30, "all of it: " + whole);
	}

	/** Inside the layer, all of the screen; looking straight down from under the clouds, none of it; at the horizon, the upper part. */
	@Test
	void theWholeNoneOrPartAsTheCameraLooks() {
		assertNull(CloudBounds.region(view(70, 0, 0, 0, 1000), -2, WIDTH, HEIGHT), "inside the layer");
		assertNull(CloudBounds.region(view(70, -1.5f, 0, 0, 1000), 0, WIDTH, HEIGHT), "at the layer's underside");
		assertSame(CloudBounds.NONE, CloudBounds.region(view(70, (float) Math.PI / 2, 0, 0, 1000), 100, WIDTH, HEIGHT), "looking straight down");
		assertSame(CloudBounds.NONE, CloudBounds.region(view(70, (float) -Math.PI / 2, 0, 0, 1000), -100, WIDTH, HEIGHT), "looking straight up from above");
		assertSame(CloudBounds.NONE, CloudBounds.region(view(70, -0.3f, 0, 0, 1000), 12000, WIDTH, HEIGHT), "the layer beyond the clouds' end");
		// level, under clouds 100 blocks up: lines of sight above the horizon by a ninetieth reach them
		int[] part = CloudBounds.region(view(70, 0, 0, 0, 1000), 100, WIDTH, HEIGHT);
		assertNotNull(part);
		assertEquals(4, part.length);
		assertEquals(0, part[0]);
		assertEquals(WIDTH, part[2]);
		assertTrue(part[1] > HEIGHT / 2 - 4 && part[1] < HEIGHT / 2, "from just under the middle: " + part[1]);
		assertEquals(HEIGHT, part[1] + part[3]);
	}
}
