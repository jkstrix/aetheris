package com.comedymonkey.aetheris.terrain;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.junit.jupiter.api.Test;

/**
 * The lights chosen by the view (open item RT28, docs/phases/15-culling-the-lights.md; LampsInView): over random cameras
 * and lights, no light left out by the view has its reach met by any line of sight on the screen, so nothing reads it (the
 * tracer, the lighting pass and the steadying read lamps only at surfaces on the screen within their reach, the light in
 * the air only along lines of sight); and turning at 200 degrees a second and moving, the lights are chosen again before
 * one left out can be seen. Whatever stands in the way only shortens the lines of sight, so occluders are left out: a
 * light no line meets is met by none that ends sooner.
 */
class LampsInViewTest {
	private static final Path SOURCES = Path.of(System.getProperty("aetheris.mainSources"));
	static final float FOV = (float) Math.toRadians(70), ASPECT = 16f / 9f;

	static Matrix4f view(double yaw, double pitch, float fov) {
		Vector3f way = new Vector3f((float) (Math.cos(yaw) * Math.cos(pitch)), (float) Math.sin(pitch), (float) (Math.sin(yaw) * Math.cos(pitch)));
		return new Matrix4f().perspective(fov, ASPECT, 0.05f, 1024f).lookAlong(way, new Vector3f(0, 1, 0));
	}

	/** The ways of a grid of lines of sight over the whole screen, its edges and corners among them. */
	static List<Vector3f> sights(Matrix4f viewProjection) {
		Matrix4f inverse = viewProjection.invert(new Matrix4f());
		List<Vector3f> ways = new ArrayList<>();
		for (int y = 0; y <= 54; y++)
			for (int x = 0; x <= 96; x++) {
				Vector4f far = inverse.transform(new Vector4f(x / 48f - 1, y / 27f - 1, 1, 1));
				ways.add(new Vector3f(far.x / far.w, far.y / far.w, far.z / far.w).normalize());
			}
		return ways;
	}

	/** Whether any line of sight from the eye meets a sphere. */
	static boolean anySightMeets(List<Vector3f> ways, double x, double y, double z, double reach) {
		for (Vector3f way : ways) {
			double along = Math.max(way.x * x + way.y * y + way.z * z, 0);
			double dx = x - way.x * along, dy = y - way.y * along, dz = z - way.z * along;
			if (dx * dx + dy * dy + dz * dz < reach * reach)
				return true;
		}
		return false;
	}

	@Test
	void noLightLeftOutByTheViewHasItsReachMetByAnyLineOfSight() {
		Random random = new Random(28);
		int left = 0, kept = 0;
		for (int round = 0; round < 200; round++) {
			Matrix4f viewProjection = view(random.nextDouble() * Math.PI * 2, (random.nextDouble() - 0.5) * 2.8, FOV * (0.8f + random.nextFloat() * 0.5f));
			LampsInView inView = new LampsInView();
			inView.gather(viewProjection);
			List<Vector3f> ways = sights(viewProjection);
			for (int i = 0; i < 60; i++) {
				double x = (random.nextDouble() - 0.5) * 120, y = (random.nextDouble() - 0.5) * 60, z = (random.nextDouble() - 0.5) * 120, reach = 1 + random.nextDouble() * 14;
				if (inView.holds(x, y, z, reach)) {
					kept++;
					continue;
				}
				left++;
				assertFalse(anySightMeets(ways, x, y, z, reach + LampsInView.SLACK), "a light left out is met by a line of sight");
			}
		}
		assertTrue(left > 2000 && kept > 2000, "left out " + left + ", kept " + kept);
	}

	@Test
	void turningAt200DegreesASecondAndMovingTheLightsAreChosenAgainBeforeOneLeftOutCanBeSeen() {
		Random random = new Random(200);
		int frames = 0, gathered = 0;
		for (int run = 0; run < 20; run++) {
			double yaw = random.nextDouble() * Math.PI * 2, pitch = (random.nextDouble() - 0.5) * 1.2;
			double cameraX = 0, cameraY = 0, cameraZ = 0, gatheredX = 0, gatheredY = 0, gatheredZ = 0;
			List<double[]> lights = new ArrayList<>();
			for (int i = 0; i < 150; i++)
				lights.add(new double[] {(random.nextDouble() - 0.5) * 100, (random.nextDouble() - 0.5) * 40, (random.nextDouble() - 0.5) * 100, 1 + random.nextDouble() * 14});
			LampsInView inView = new LampsInView();
			inView.gather(view(yaw, pitch, FOV));
			boolean[] chosen = new boolean[lights.size()];
			for (int i = 0; i < lights.size(); i++)
				chosen[i] = inView.holds(lights.get(i)[0], lights.get(i)[1], lights.get(i)[2], lights.get(i)[3]);
			double turnYaw = (random.nextBoolean() ? 1 : -1) * Math.toRadians(200) / 60, turnPitch = (random.nextDouble() - 0.5) * Math.toRadians(60) / 60;
			for (int frame = 0; frame < 240; frame++) {
				frames++;
				yaw += turnYaw;
				pitch = Math.max(-1.5, Math.min(1.5, pitch + turnPitch));
				// (walking and sprinting, and the camera chosen from again once it has gone two blocks, as gatherLights does)
				cameraX += 0.09;
				cameraZ += 0.04;
				float fov = FOV * (1 + 0.15f * (float) Math.max(0, Math.sin(frame * 0.05)));
				Matrix4f viewProjection = view(yaw, pitch, fov);
				double moved = (cameraX - gatheredX) * (cameraX - gatheredX) + (cameraY - gatheredY) * (cameraY - gatheredY) + (cameraZ - gatheredZ) * (cameraZ - gatheredZ);
				if (!inView.stillCovers(viewProjection) || moved >= 4) {
					gathered++;
					inView.gather(viewProjection);
					gatheredX = cameraX;
					gatheredY = cameraY;
					gatheredZ = cameraZ;
					for (int i = 0; i < lights.size(); i++)
						chosen[i] = inView.holds(lights.get(i)[0] - cameraX, lights.get(i)[1] - cameraY, lights.get(i)[2] - cameraZ, lights.get(i)[3]);
				}
				List<Vector3f> ways = sights(viewProjection);
				for (int i = 0; i < lights.size(); i++)
					if (!chosen[i])
						assertFalse(anySightMeets(ways, lights.get(i)[0] - cameraX, lights.get(i)[1] - cameraY, lights.get(i)[2] - cameraZ, lights.get(i)[3]),
							"a light left out came into sight before the lights were chosen again (run " + run + ", frame " + frame + ")");
			}
		}
		assertTrue(gathered < frames / 3, "chosen again " + gathered + " times in " + frames + " frames");
	}

	@Test
	void theLightsAreChosenByTheViewOnlyWithATracerAndMoreLightsThanPlaces() throws IOException {
		String renderer = Files.readString(SOURCES.resolve("com/comedymonkey/aetheris/terrain/TerrainRenderer.java")).replaceAll("\\s+", " ");
		assertTrue(renderer.contains("lights.choose(view, settings, sunTracer != null && !tracerFailed);"), "a tracer, one that has not failed");
		String lights = Files.readString(SOURCES.resolve("com/comedymonkey/aetheris/terrain/ChosenLights.java")).replaceAll("\\s+", " ");
		assertTrue(lights.contains("lightsByView = candidateCount > count && tracer;"));
		assertTrue(lights.contains("boolean turned = lightsByView && !lampsInView.stillCovers(view.viewProjection());"));
		// (those that hold first, each half kept nearest first as the sort left it)
		assertTrue(lights.contains("if (lampsInView.holds(one[1] - gatheredX, one[2] - gatheredY, one[3] - gatheredZ, one[4])) lightCandidates[seen++] = one; else behind[unseen++] = one;"));
	}
}
