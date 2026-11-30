package com.comedymonkey.aetheris.far.render;

import java.util.Locale;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import com.comedymonkey.aetheris.far.FarTile;
import com.comedymonkey.aetheris.far.FarTileKey;

/**
 * What far terrain in the ray scene holds (FarRayMesh; docs/phases/14-far-terrain-in-the-ray-scene.md), measured on the made-up
 * world (DevFarSource) at the default reach and detail, from a camera at its middle: how many patches, how many of their
 * quads are drawn and how many the tracer keeps, and what that comes to. It asserts nothing, so it is left out of the
 * normal test run. From Git Bash:
 * <pre>
 * AETHERIS_MEASURE=1 ./gradlew test --tests "com.comedymonkey.aetheris.far.render.FarRayMeasurements"
 * </pre>
 */
@EnabledIfEnvironmentVariable(named = "AETHERIS_MEASURE", matches = "1")
class FarRayMeasurements {
	@Test
	void whatTheRayScenesFarTerrainHolds() {
		FarRings rings = new FarRings(384, 96 * 16);
		for (int nearChunks : new int[] {12, 32}) {
			int patches = 0;
			long drawn = 0, kept = 0, held = 0, tops = 0, curtains = 0, water = 0, began = System.nanoTime();
			long[] byFace = new long[7];
			for (int level = 0; level <= rings.top(); level++) {
				int blocks = FarMesher.COLUMNS << level;
				double outer = rings.loadOuter(level);
				int from = (int) Math.floor(-outer / blocks), to = (int) Math.floor(outer / blocks);
				for (int z = from; z <= to; z++)
					for (int x = from; x <= to; x++) {
						if (!rings.wants(level, 0, 0, (double) x * blocks, (double) z * blocks))
							continue;
						// (a patch wholly inside the game's own terrain is not in the ray scene)
						int near = nearChunks * 16;
						if (x * blocks >= -near && (x + 1) * blocks <= near && z * blocks >= -near && (z + 1) * blocks <= near)
							continue;
						FarTile[] tiles = new FarTile[FarMesher.INPUT_TILES * FarMesher.INPUT_TILES];
						for (int tz = 0; tz < FarMesher.INPUT_TILES; tz++)
							for (int tx = 0; tx < FarMesher.INPUT_TILES; tx++)
								tiles[tz * FarMesher.INPUT_TILES + tx] = DevFarSource.tile(new FarTileKey(level, x * FarMesher.TILES + tx - 1, z * FarMesher.TILES + tz - 1));
						FarMesher.Mesh mesh = FarMesher.mesh(tiles);
						patches++;
						drawn += mesh.count();
						for (int face = 0; face < 7; face++)
							byFace[face] += mesh.faceStarts()[face + 1] - mesh.faceStarts()[face];
						for (int quad = 0; quad < mesh.count(); quad++) {
							int at = quad * FarMesher.QUAD_BYTES;
							int word0 = mesh.quads().getInt(at), word1 = mesh.quads().getInt(at + 4), word2 = mesh.quads().getInt(at + 8);
							if (FarRayMesh.kept(word0, word1, word2))
								kept++;
							else if (FarQuads.curtain(word1))
								curtains++;
							else if (FarQuads.face(word0) == FarMesher.FACE_UP)
								tops++;
							else
								water++;
						}
						FarRayMesh.Mesh rays = FarRayMesh.of(mesh);
						held += rays == null ? 0 : rays.quads();
					}
			}
			System.out.printf(Locale.ROOT, "render distance %d: %d patches in the ray scene; %,d quads drawn, of which %,d kept (%.0f%%): tops %,d, curtains %,d, water %,d left out%n",
				nearChunks, patches, drawn, kept, 100.0 * kept / Math.max(drawn, 1), tops, curtains, water);
			System.out.printf(Locale.ROOT, "  by face: up %,d, down %,d, east %,d, west %,d, south %,d, north %,d, curtains %,d%n", byFace[0], byFace[1], byFace[2], byFace[3],
				byFace[4], byFace[5], byFace[6]);
			System.out.printf(Locale.ROOT, "  held after the sides are merged again: %,d quads (%.0f%% of those drawn), vertices %.1f MB, %,d triangles; meshed and converted in %.0f ms on one thread%n",
				held, 100.0 * held / Math.max(drawn, 1), held * FarRayMesh.QUAD_BYTES / 1048576.0, held * 2,
				(System.nanoTime() - began) / 1.0e6);
		}
	}
}
