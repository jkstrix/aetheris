package com.comedymonkey.aetheris.integration;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.far.render.FarTerrainRenderer;

class FarSettleTest {
	@Test
	void workClearWhenMeshGenAndTilesAreIdle() {
		var mesh = new FarTerrainRenderer.Settlement(true, 0, 0, 0, 10, 1000, 1_000_000);
		var s = new FarSettle.Snapshot(mesh, 0, 0, 0);
		assertTrue(s.workClear());
		var busy = new FarSettle.Snapshot(new FarTerrainRenderer.Settlement(true, 1, 0, 0, 10, 1000, 1_000_000), 0, 0, 0);
		assertFalse(busy.workClear());
		assertFalse(new FarSettle.Snapshot(mesh, 2, 0, 0).workClear());
		assertFalse(new FarSettle.Snapshot(mesh, 0, 1, 0).workClear());
	}

	@Test
	void residentComparesHeldCountsAndArena() {
		var a = new FarTerrainRenderer.Settlement(true, 0, 0, 0, 5, 10, 100);
		var b = new FarTerrainRenderer.Settlement(true, 0, 0, 0, 5, 10, 100);
		var c = new FarTerrainRenderer.Settlement(true, 0, 0, 0, 6, 10, 100);
		assertTrue(a.sameResident(b));
		assertFalse(a.sameResident(c));
	}
}