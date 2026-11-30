package com.comedymonkey.aetheris.terrain;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Locale;

import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * What choosing Flywheel's parts costs on the CPU (PartCulling; docs/phases/15-flywheel-parts-out-of-sight.md): listing a
 * made-up base's instances against the view and the reach every frame, working an instance's sphere out again when it
 * changes, and writing the entries and tests as they are sent. The best of 25 trials each. It asserts nothing, so it is
 * left out of the normal test run. From Git Bash:
 * <pre>
 * AETHERIS_MEASURE=1 ./gradlew test --tests "com.comedymonkey.aetheris.terrain.PartCullingMeasurements"
 * </pre>
 */
@EnabledIfEnvironmentVariable(named = "AETHERIS_MEASURE", matches = "1")
class PartCullingMeasurements {
	private static double best(Runnable work, int rounds) {
		double best = Double.MAX_VALUE;
		for (int trial = 0; trial < 25; trial++) {
			long began = System.nanoTime();
			for (int r = 0; r < rounds; r++)
				work.run();
			best = Math.min(best, (System.nanoTime() - began) / 1.0e3 / rounds);
		}
		return best;
	}

	/**
	 * A base of {@code count} parts spread over a square {@code across} blocks wide round the camera, in instancers of a
	 * hundred, a cog's sphere each: listed against a view of seventy degrees looking along one side, with the reach of 256.
	 */
	@Test
	void listingABase() {
		Matrix4f view = new Matrix4f().perspective((float) Math.toRadians(70), 16 / 9f, 0.05f, 512).rotateY(0.3f).translate(0, -70, 0);
		for (int[] base : new int[][] {{2_000, 128}, {2_000, 512}, {20_000, 512}}) {
			int count = base[0], across = base[1], per = 100, instancers = count / per;
			java.util.Random random = new java.util.Random(7);
			float[][] spheres = new float[instancers][per * 4];
			for (float[] instancer : spheres)
				for (int i = 0; i < per; i++) {
					PartCulling.aboutBlockMiddle(0.5f, 0.5f, 0.5f, 0.9f, random.nextFloat() * across - across / 2f, 60 + random.nextFloat() * 20,
						random.nextFloat() * across - across / 2f, instancer, i * 4);
				}
			PartCulling.Lists lists = new PartCulling.Lists();
			ByteBuffer entries = ByteBuffer.allocateDirect(count * 4).order(ByteOrder.nativeOrder());
			ByteBuffer tests = ByteBuffer.allocateDirect(count * PartCulling.TEST_BYTES).order(ByteOrder.nativeOrder());
			Runnable listing = () -> {
				lists.begin(view, 0, 70, 0, 256);
				for (float[] instancer : spheres)
					lists.add(instancer, per);
			};
			double list = best(listing, 200);
			listing.run();
			double written = best(() -> {
				lists.putEntries(entries);
				lists.putTests(tests);
			}, 200);
			System.out.println(String.format(Locale.ROOT, "%,d parts over %d blocks: listed in %.1f us, written as sent in %.1f us; %,d in view, %,d for the tracer, %,d entries, %,d tests",
				count, across, list, written, lists.inView(), lists.captured(), lists.size(), lists.testCount()));
		}
	}

	private double sink;

	/** Working a changed instance's sphere out again, for each kind there is (InstanceBounds reads the bytes first, not counted here). */
	@Test
	void workingASphereOut() {
		float[] out = new float[4];
		float[] matrix = new float[16];
		new Matrix4f().translate(10, 70, 10).rotateY(0.7f).scale(1.2f).get(matrix);
		double turning = best(() -> {
			for (int i = 0; i < 1000; i++)
				PartCulling.aboutBlockMiddle(0.5f + i * 1e-4f, 0.5f, 0.5f, 0.9f, i, 70, i, out, 0);
			sink += out[3];
		}, 200) / 1000;
		double placed = best(() -> {
			for (int i = 0; i < 1000; i++)
				PartCulling.placedBy(matrix, 0.5f + i * 1e-4f, 0.5f, 0.5f, 0.9f, out, 0);
			sink += out[3];
		}, 200) / 1000;
		double oriented = best(() -> {
			for (int i = 0; i < 1000; i++)
				PartCulling.oriented(i, 70, i, 0.5f, 0.5f, 0.5f, 0, 0.38f + i * 1e-5f, 0, 0.92f, 0.5f, 0.5f, 0.5f, 0.9f, out, 0);
			sink += out[3];
		}, 200) / 1000;
		// (the results summed, so that none of the work can be left out as unused)
		System.out.println(String.format(Locale.ROOT, "(sum %.0f) ", sink) + String.format(Locale.ROOT, "a sphere worked out: turning %.1f ns, by a matrix %.1f ns, oriented %.1f ns", turning * 1000, placed * 1000, oriented * 1000));
	}
}
