package com.comedymonkey.aetheris.terrain;

import static org.junit.jupiter.api.Assertions.assertTrue;
import java.util.Random;
import org.joml.FrustumIntersection;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

/**
 * On OpenGL 4.1, TerrainRenderer.drawListed passes over a whole region of sections whose box is outside a pass's bounds
 * before it tests each section. That must never leave out a section its own test would let through, or a section
 * would be missing from the picture: wherever the camera is, near the world's edge too, and whatever the bounds, a
 * view's or a shadow picture's.
 */
class ListedRegionsTest {
	@Test
	void aRegionIsLetThroughWheneverASectionInItIs() {
		Random random = new Random(41);
		FrustumIntersection bounds = new FrustumIntersection();
		int through = 0, passedOver = 0;
		for (int trial = 0; trial < 400; trial++) {
			// (near the origin, and out where a float's last bit is a large part of a block)
			double reach = trial % 2 == 0 ? 2000 : 29_000_000;
			double cameraX = (random.nextDouble() * 2 - 1) * reach, cameraY = random.nextDouble() * 400 - 64, cameraZ = (random.nextDouble() * 2 - 1) * reach;
			Matrix4f matrix = trial % 3 == 0
				// (a shadow picture's: a box turned towards the light)
				? new Matrix4f().ortho(-60 - random.nextFloat() * 200, 60 + random.nextFloat() * 200, -60 - random.nextFloat() * 200, 60 + random.nextFloat() * 200,
					-400, 400)
				: new Matrix4f().perspective((float) Math.toRadians(30 + random.nextFloat() * 80), 0.5f + random.nextFloat() * 2, 0.05f, 100 + random.nextFloat() * 700);
			matrix.rotateX((random.nextFloat() * 2 - 1) * 3.2f).rotateY((random.nextFloat() * 2 - 1) * 3.2f).rotateZ((random.nextFloat() * 2 - 1) * 0.5f);
			bounds.set(matrix);
			int baseX = Math.floorDiv((int) Math.floor(cameraX / 16), SectionRegions.SIDE), baseY = Math.floorDiv((int) Math.floor(cameraY / 16), SectionRegions.SIDE),
				baseZ = Math.floorDiv((int) Math.floor(cameraZ / 16), SectionRegions.SIDE);
			for (int rx = baseX - 4; rx <= baseX + 4; rx++)
				for (int ry = baseY - 1; ry <= baseY + 1; ry++)
					for (int rz = baseZ - 4; rz <= baseZ + 4; rz++) {
						int x0 = rx * SectionRegions.SIDE, y0 = ry * SectionRegions.SIDE, z0 = rz * SectionRegions.SIDE;
						boolean region = TerrainRenderer.regionWithin(bounds, x0, y0, z0, cameraX, cameraY, cameraZ);
						for (int x = x0; x < x0 + SectionRegions.SIDE; x++)
							for (int y = y0; y < y0 + SectionRegions.SIDE; y++)
								for (int z = z0; z < z0 + SectionRegions.SIDE; z++)
									if (TerrainRenderer.sectionWithin(bounds, x, y, z, cameraX, cameraY, cameraZ)) {
										assertTrue(region, "the region at " + x0 + ", " + y0 + ", " + z0 + " was passed over, and its section " + x + ", " + y + ", " + z
											+ " is within the bounds; camera at " + cameraX + ", " + cameraY + ", " + cameraZ);
										through++;
									}
						if (!region)
							passedOver++;
					}
		}
		// (the test means something only if both happen)
		assertTrue(through > 10_000, "only " + through + " sections were within the bounds");
		assertTrue(passedOver > 10_000, "only " + passedOver + " regions were passed over");
	}
}
