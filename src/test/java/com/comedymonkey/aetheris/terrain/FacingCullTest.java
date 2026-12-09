package com.comedymonkey.aetheris.terrain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.mesh.QuadGroups;
import com.comedymonkey.aetheris.mesh.QuadWriter;
import com.comedymonkey.aetheris.mesh.SectionMesh;
import com.comedymonkey.aetheris.mesh.TerrainVertex;

/**
 * Leaving out the groups of quads turned from the camera must never leave out a quad the rasteriser would draw: a wrong
 * test is a missing face. Sections are meshed of quads of every kind, facing every way and at a slant, wound either way,
 * and placed all round the camera; and for an eye a little off the camera's place (as the view bobbing shifts it), every
 * quad one of whose triangles faces the eye is drawn by the commands the culling shader writes (CulledLists.seen and
 * commands, the copies of the shader's), and no quad is drawn twice.
 */
class FacingCullTest {
	private static final int QUAD_BYTES = 4 * TerrainVertex.BYTES;

	/** Writes a random quad: square to an axis, wound either way, or at a slant. */
	private static void randomQuad(QuadWriter writer, Random random, int number) {
		int flags = random.nextInt(3) == 0 ? TerrainVertex.FLAG_CUTOUT : 0;
		int material = random.nextInt(12) == 0 ? TerrainVertex.MATERIAL_END_OCEAN : number % 1000;
		float[][] corners = new float[4][3];
		if (random.nextInt(4) == 0) {
			for (float[] corner : corners)
				for (int i = 0; i < 3; i++)
					corner[i] = -2 + random.nextFloat() * 20;
		} else {
			int axis = random.nextInt(3), a = (axis + 1) % 3, b = (axis + 2) % 3;
			float plane = -2 + random.nextInt(81) * 0.25f;
			float a0 = -2 + random.nextFloat() * 19, a1 = a0 + 0.1f + random.nextFloat() * (18 - a0 - 0.1f);
			float b0 = -2 + random.nextFloat() * 19, b1 = b0 + 0.1f + random.nextFloat() * (18 - b0 - 0.1f);
			float[][] square = {{a0, b0}, {a1, b0}, {a1, b1}, {a0, b1}};
			boolean backwards = random.nextBoolean();
			for (int c = 0; c < 4; c++) {
				float[] at = square[backwards ? 3 - c : c];
				corners[c][axis] = plane;
				corners[c][a] = at[0];
				corners[c][b] = at[1];
			}
		}
		for (float[] c : corners)
			writer.vertex(c[0], c[1], c[2], material, 0, 0, 255, 255, 255, 255, 240, 240, 1, flags, 0, 1, 0);
	}

	/** Whether either of the quad's triangles, as drawn (corners 0, 1, 2 and 2, 3, 0), faces the eye. */
	private static boolean facesEye(ByteBuffer mesh, int quad, double[] origin, double[] eye) {
		double[][] p = new double[4][3];
		for (int c = 0; c < 4; c++)
			for (int i = 0; i < 3; i++)
				p[c][i] = TerrainVertex.unpackPosition(mesh.getShort((quad * 4 + c) * TerrainVertex.BYTES + i * 2)) + origin[i];
		return faces(p[0], p[1], p[2], eye) || faces(p[2], p[3], p[0], eye);
	}

	private static boolean faces(double[] a, double[] b, double[] c, double[] eye) {
		double ux = b[0] - a[0], uy = b[1] - a[1], uz = b[2] - a[2], vx = c[0] - a[0], vy = c[1] - a[1], vz = c[2] - a[2];
		double nx = uy * vz - uz * vy, ny = uz * vx - ux * vz, nz = ux * vy - uy * vx;
		return (eye[0] - a[0]) * nx + (eye[1] - a[1]) * ny + (eye[2] - a[2]) * nz > 0;
	}

	@Test
	void everyQuadThatFacesTheEyeIsDrawnAndNoneTwice() {
		Random random = new Random(20261201);
		int facing = 0, leftOut = 0;
		for (int section = 0; section < 1500; section++) {
			QuadWriter writer = new QuadWriter(64);
			int count = 1 + random.nextInt(60);
			for (int quad = 0; quad < count; quad++)
				randomQuad(writer, random, quad);
			SectionMesh mesh = new SectionMesh(writer.takeCutoutLast(), null, 0);
			ByteBuffer quads = mesh.opaque();
			int total = mesh.opaqueVertices() / 4, plain = mesh.opaquePlainVertices() / 4;
			int[] ends = mesh.opaqueGroupEnds();

			// the section's corner relative to the camera: around it, beside it, or far off
			double reach = section % 5 == 0 ? 600 : section % 2 == 0 ? 40 : 18;
			double[] origin = {(random.nextDouble() * 2 - 1) * reach, (random.nextDouble() * 2 - 1) * reach, (random.nextDouble() * 2 - 1) * reach};
			if (section % 7 == 0)
				origin = new double[] {-random.nextInt(17), -random.nextInt(17), -random.nextInt(17)};
			// the box the culling shader makes, and an eye up to a fifth of a block off the camera's place
			float lowX = (float) origin[0] - 2, lowY = (float) origin[1] - 2, lowZ = (float) origin[2] - 2;
			int wanted = CulledLists.seen(lowX, lowY, lowZ, lowX + 20, lowY + 20, lowZ + 20);
			double[] eye = {(random.nextDouble() * 2 - 1) * 0.2, (random.nextDouble() * 2 - 1) * 0.2, (random.nextDouble() * 2 - 1) * 0.2};

			List<int[]> commands = new java.util.ArrayList<>(CulledLists.commands(ends, 0, 0, 0, plain, wanted));
			int plainCommands = commands.size();
			commands.addAll(CulledLists.commands(ends, QuadGroups.COUNT, plain, Math.max(plain, Math.min(total, ends[QuadGroups.COUNT - 1])), total, wanted));
			assertTrue(plainCommands <= CulledLists.PER_SECTION && commands.size() - plainCommands <= CulledLists.PER_SECTION, "room enough in the lists");
			int[] drawn = new int[total];
			for (int[] command : commands)
				for (int quad = command[0]; quad < command[0] + command[1]; quad++)
					drawn[quad]++;
			for (int quad = 0; quad < total; quad++) {
				assertTrue(drawn[quad] <= 1, "no quad drawn twice");
				boolean faces = facesEye(quads, quad, origin, eye);
				if (faces) {
					facing++;
					assertEquals(1, drawn[quad], "section " + section + ", quad " + quad + " of group " + QuadGroups.of(quads, quad * QUAD_BYTES) + " faces the eye");
				} else if (drawn[quad] == 0) {
					leftOut++;
				}
			}
		}
		assertTrue(facing > 5_000, "the test saw quads facing the eye: " + facing);
		assertTrue(leftOut > 5_000, "and left out quads turned away: " + leftOut);
	}

	/** Whether either of the quad's triangles, as drawn, is wound to face a light from far off in the direction {@code light}. */
	private static boolean facesLight(ByteBuffer mesh, int quad, double[] light) {
		double[][] p = new double[4][3];
		for (int c = 0; c < 4; c++)
			for (int i = 0; i < 3; i++)
				p[c][i] = TerrainVertex.unpackPosition(mesh.getShort((quad * 4 + c) * TerrainVertex.BYTES + i * 2));
		return facesWay(p[0], p[1], p[2], light) || facesWay(p[2], p[3], p[0], light);
	}

	private static boolean facesWay(double[] a, double[] b, double[] c, double[] way) {
		double ux = b[0] - a[0], uy = b[1] - a[1], uz = b[2] - a[2], vx = c[0] - a[0], vy = c[1] - a[1], vz = c[2] - a[2];
		return way[0] * (uy * vz - uz * vy) + way[1] * (uz * vx - ux * vz) + way[2] * (ux * vy - uy * vx) > 0;
	}

	/**
	 * The same for the sun's maps (CulledLists.sunSeen), which look along the light with no perspective: for suns from
	 * every way, many of them close to an axis or to the plane of two, and for a light a little off the one the culling
	 * shader is given, every quad one of whose triangles faces the light is drawn, and none twice.
	 */
	@Test
	void everyQuadThatFacesTheSunIsDrawnAndNoneTwice() {
		Random random = new Random(20261209);
		int facing = 0, leftOut = 0;
		for (int section = 0; section < 1500; section++) {
			QuadWriter writer = new QuadWriter(64);
			int count = 1 + random.nextInt(60);
			for (int quad = 0; quad < count; quad++)
				randomQuad(writer, random, quad);
			SectionMesh mesh = new SectionMesh(writer.takeCutoutLast(), null, 0);
			ByteBuffer quads = mesh.opaque();
			int total = mesh.opaqueVertices() / 4, plain = mesh.opaquePlainVertices() / 4;
			int[] ends = mesh.opaqueGroupEnds();

			double[] light = {random.nextGaussian(), random.nextGaussian(), random.nextGaussian()};
			// (now and then nearly square to an axis: a low sun, or one at noon over the east-west line)
			if (section % 3 == 0)
				light[random.nextInt(3)] = (random.nextDouble() * 2 - 1) * 0.01;
			double length = Math.sqrt(light[0] * light[0] + light[1] * light[1] + light[2] * light[2]);
			for (int i = 0; i < 3; i++)
				light[i] /= length;
			int wanted = CulledLists.sunSeen((float) light[0], (float) light[1], (float) light[2]);
			double[] drawnBy = new double[3];
			for (int i = 0; i < 3; i++)
				drawnBy[i] = light[i] + (random.nextDouble() * 2 - 1) * 0.005;

			List<int[]> commands = new java.util.ArrayList<>(CulledLists.commands(ends, 0, 0, 0, plain, wanted));
			commands.addAll(CulledLists.commands(ends, QuadGroups.COUNT, plain, Math.max(plain, Math.min(total, ends[QuadGroups.COUNT - 1])), total, wanted));
			int[] drawn = new int[total];
			for (int[] command : commands)
				for (int quad = command[0]; quad < command[0] + command[1]; quad++)
					drawn[quad]++;
			for (int quad = 0; quad < total; quad++) {
				assertTrue(drawn[quad] <= 1, "no quad drawn twice");
				if (facesLight(quads, quad, drawnBy)) {
					facing++;
					assertEquals(1, drawn[quad], "section " + section + ", quad " + quad + " of group " + QuadGroups.of(quads, quad * QUAD_BYTES) + " faces the sun");
				} else if (drawn[quad] == 0) {
					leftOut++;
				}
			}
		}
		assertTrue(facing > 5_000, "the test saw quads facing the sun: " + facing);
		assertTrue(leftOut > 5_000, "and left out quads turned away: " + leftOut);
	}

	@Test
	void theShadowPicturesTakeEveryQuad() {
		Random random = new Random(7);
		QuadWriter writer = new QuadWriter(64);
		for (int quad = 0; quad < 200; quad++)
			randomQuad(writer, random, quad);
		SectionMesh mesh = new SectionMesh(writer.takeCutoutLast(), null, 0);
		int total = mesh.opaqueVertices() / 4, plain = mesh.opaquePlainVertices() / 4;
		int[] ends = mesh.opaqueGroupEnds();
		int all = (1 << QuadGroups.COUNT) - 1;
		List<int[]> first = CulledLists.commands(ends, 0, 0, 0, plain, all);
		List<int[]> rest = CulledLists.commands(ends, QuadGroups.COUNT, plain, ends[QuadGroups.COUNT - 1], total, all);
		assertEquals(1, first.size());
		assertEquals(plain, first.get(0)[1]);
		assertEquals(1, rest.size(), "one command a kind, as before there were groups");
		assertEquals(plain, rest.get(0)[0]);
		assertEquals(total - plain, rest.get(0)[1]);
	}
}
