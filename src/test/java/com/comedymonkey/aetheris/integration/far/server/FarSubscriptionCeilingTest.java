package com.comedymonkey.aetheris.integration.far.server;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.far.FarTileKey;
import com.comedymonkey.aetheris.far.render.FarMesher;
import com.comedymonkey.aetheris.far.render.FarRings;

/**
 * The default ceiling on subscriptions holds every tile the renderer asks for at a reach of 128 chunks (review FAR15):
 * each patch of each level's ring with the ring of tiles round it, counted from FarRings as the renderer chooses them at
 * the default detail, below the seven eighths of the ceiling at which the client lets the farthest go
 * (FarClientLink.tidy).
 */
class FarSubscriptionCeilingTest {
	@Test
	void theDefaultCeilingOnSubscriptionsHoldsAReachOf128Chunks() {
		Set<FarTileKey> wanted = new HashSet<>();
		FarRings rings = new FarRings(384, 128 * 16);
		double cameraX = 8.5, cameraZ = 8.5;
		for (int level = 0; level <= rings.top(); level++) {
			int blocks = FarMesher.COLUMNS << level, tiles = FarMesher.TILES;
			double outer = rings.loadOuter(level);
			for (int z = (int) Math.floor((cameraZ - outer) / blocks); z <= (int) Math.floor((cameraZ + outer) / blocks); z++)
				for (int x = (int) Math.floor((cameraX - outer) / blocks); x <= (int) Math.floor((cameraX + outer) / blocks); x++)
					if (rings.wants(level, cameraX, cameraZ, (double) x * blocks, (double) z * blocks))
						for (int tileZ = -1; tileZ <= tiles; tileZ++)
							for (int tileX = -1; tileX <= tiles; tileX++)
								wanted.add(new FarTileKey(level, x * tiles + tileX, z * tiles + tileZ));
		}
		int ceiling = FarServerLimits.DEFAULTS.maxSubscriptions();
		assertTrue(wanted.size() > 8192 - 8192 / 8, "more than the old ceiling held: " + wanted.size());
		assertTrue(wanted.size() < ceiling - ceiling / 8, wanted.size() + " tiles wanted at 128 chunks, against a ceiling of " + ceiling);
	}
}
