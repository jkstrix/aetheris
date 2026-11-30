package com.comedymonkey.aetheris.terrain;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;

import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.junit.jupiter.api.Test;

/**
 * Where on the screen the lamps can light anything (LampReach, docs/phases/15-cost-of-the-lamps-passes.md): every pixel
 * whose surface is within some lamp's reach is inside the rectangle, whatever the view; the rectangle is in whole groups
 * of the pass's pixels; and lamps that cover nothing of the view give nothing.
 */
class LampReachTest {
	private static final int WIDTH = 2560, HEIGHT = 1440;

	/** A view from the camera at (0, 0, 0), turned and tilted, with the jitter of upscaling. */
	private static Matrix4f view(float turn, float tilt, float jitterX, float jitterY) {
		Matrix4f projection = new Matrix4f().translate(jitterX / WIDTH, jitterY / HEIGHT, 0).perspective((float) Math.toRadians(70), (float) WIDTH / HEIGHT, 0.05f, 1024);
		return projection.rotateX(tilt).rotateY(turn);
	}

	@Test
	void everyPixelALampCanLightIsInsideTheRectangle() {
		Random random = new Random(3);
		Vector4f clip = new Vector4f();
		for (int trial = 0; trial < 300; trial++) {
			Matrix4f matrix = view(random.nextFloat() * 6.28f, (random.nextFloat() - 0.5f) * 2.5f, random.nextFloat() - 0.5f, random.nextFloat() - 0.5f);
			LampReach reach = new LampReach();
			reach.begin(WIDTH, HEIGHT);
			int lamps = 1 + random.nextInt(4);
			float[][] placed = new float[lamps][4];
			for (int i = 0; i < lamps; i++) {
				placed[i] = new float[] {(random.nextFloat() - 0.5f) * 80, (random.nextFloat() - 0.5f) * 40, (random.nextFloat() - 0.5f) * 80, 1 + random.nextFloat() * 14};
				reach.add(matrix, placed[i][0], placed[i][1], placed[i][2], placed[i][3]);
			}
			int[] region = reach.region();
			// places within each lamp's reach, on its sphere's edge most of all, and the pixel each falls in where it is in view
			for (float[] lamp : placed)
				for (int n = 0; n < 4000; n++) {
					float x = random.nextFloat() * 2 - 1, y = random.nextFloat() * 2 - 1, z = random.nextFloat() * 2 - 1;
					float length = (float) Math.sqrt(x * x + y * y + z * z);
					if (length > 1 || length < 1.0e-3f)
						continue;
					float out = n % 2 == 0 ? 0.9999f / length : random.nextFloat();
					clip.set(lamp[0] + x * out * lamp[3], lamp[1] + y * out * lamp[3], lamp[2] + z * out * lamp[3], 1);
					matrix.transform(clip);
					// (in front of the near plane and on the screen)
					if (clip.w < 0.05f || Math.abs(clip.x) > clip.w || Math.abs(clip.y) > clip.w)
						continue;
					int px = Math.min((int) ((clip.x / clip.w * 0.5f + 0.5f) * WIDTH), WIDTH - 1), py = Math.min((int) ((clip.y / clip.w * 0.5f + 0.5f) * HEIGHT), HEIGHT - 1);
					assertFalse(LampReach.isEmpty(region), "trial " + trial + ": a lamp lights a pixel and the rectangle is empty");
					assertTrue(px >= region[0] && px <= region[2] && py >= region[1] && py <= region[3],
						"trial " + trial + ": pixel " + px + ", " + py + " outside " + java.util.Arrays.toString(region));
				}
		}
	}

	@Test
	void theRectangleIsInWholeGroupsWithinTheScreen() {
		Matrix4f matrix = view(0, 0, 0, 0);
		LampReach reach = new LampReach();
		reach.begin(WIDTH, HEIGHT);
		reach.add(matrix, 3, 1, -40, 2);
		int[] region = reach.region();
		assertFalse(LampReach.isEmpty(region));
		assertEquals(0, region[0] % LampReach.TILE);
		assertEquals(0, region[1] % LampReach.TILE);
		assertEquals(LampReach.TILE - 1, region[2] % LampReach.TILE);
		assertEquals(LampReach.TILE - 1, region[3] % LampReach.TILE);
		assertTrue(region[2] - region[0] < WIDTH / 4, "a small lamp far off covers a small part: " + java.util.Arrays.toString(region));
		// a lamp the camera is within reach of: the whole screen, its last group cut at the screen's edge (1440 is 90 groups,
		// 2560 is 160; a screen not a whole number of groups ends where the screen does)
		reach.add(matrix, 1, 0, -2, 14);
		assertArrayEquals(new int[] {0, 0, WIDTH - 1, HEIGHT - 1}, reach.region());
		reach.begin(1000, 500);
		reach.add(matrix, 0, 0, 0, 5);
		assertArrayEquals(new int[] {0, 0, 999, 499}, reach.region());
		assertEquals(63, LampReach.groups(0, 999));
		assertEquals(32, LampReach.groups(0, 499));
	}

	@Test
	void lampsThatCoverNothingOfTheViewGiveNothing() {
		Matrix4f matrix = view(0, 0, 0, 0);
		LampReach reach = new LampReach();
		reach.begin(WIDTH, HEIGHT);
		// behind the camera, far to one side, far below: nothing
		reach.add(matrix, 0, 0, 30, 10);
		reach.add(matrix, 200, 0, -20, 10);
		reach.add(matrix, 0, -300, -40, 10);
		// a light that reaches nowhere
		reach.add(matrix, 0, 0, -10, 0);
		assertTrue(LampReach.isEmpty(reach.region()));
		// and a new frame forgets the last
		reach.add(matrix, 0, 0, -10, 3);
		assertFalse(LampReach.isEmpty(reach.region()));
		reach.begin(WIDTH, HEIGHT);
		assertTrue(LampReach.isEmpty(reach.region()));
	}

	@Test
	void rectanglesJoin() {
		int[] one = {16, 32, 47, 63}, other = {64, 0, 79, 15};
		assertArrayEquals(new int[] {16, 0, 79, 63}, LampReach.join(one, other));
		assertArrayEquals(one, LampReach.join(one, LampReach.none()));
		assertArrayEquals(other, LampReach.join(LampReach.none(), other));
		assertTrue(LampReach.isEmpty(LampReach.join(LampReach.none(), LampReach.none())));
		assertEquals(4, LampReach.groups(16, 79));
	}
}
