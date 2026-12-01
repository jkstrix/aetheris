package com.comedymonkey.aetheris.integration;

import com.comedymonkey.aetheris.core.Engine;
import com.comedymonkey.aetheris.core.EngineController;
import com.comedymonkey.aetheris.far.render.FarTerrainRenderer;
import com.comedymonkey.aetheris.integration.far.gen.FarGenServer;

/** Whether far terrain has finished loading and meshing, for development benchmarks. */
public final class FarSettle {
	/** How long resident counts must stay still while no work is pending. */
	public static final double STABLE_SECONDS = 3;

	private FarSettle() {}

	public record Snapshot(FarTerrainRenderer.Settlement mesh, int genPending, int tilesWaiting, int tilesUnanswered) {
		static final Snapshot NONE = new Snapshot(new FarTerrainRenderer.Settlement(false, 0, 0, 0, 0, 0, 0), 0, 0, 0);

		public boolean workClear() {
			return mesh.workPending() == 0 && genPending == 0 && tilesWaiting == 0 && tilesUnanswered == 0;
		}

		public boolean sameResident(Snapshot other) {
			return mesh.sameResident(other.mesh);
		}
	}

	public static Snapshot read(EngineController controller) {
		Engine engine = controller == null ? null : controller.engine();
		if (engine == null)
			return Snapshot.NONE;
		return new Snapshot(engine.terrainRenderer().farTerrainSettlement(), FarGenServer.pending(), AetherisClient.farTilesWaiting(),
			AetherisClient.farTilesUnanswered());
	}
}