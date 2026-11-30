package com.comedymonkey.aetheris.scene;

/**
 * Where Sable keeps the blocks of its moving structures: a square grid of plots far out from the world's origin, each
 * plot a square of chunks. Chunks in it are real chunks of the client's world, but they are not terrain: each plot is
 * a sub-level, drawn somewhere else entirely, turned and moved as the sub-level is (docs/architecture/08-create-and-
 * aeronautics.md, section 3).
 * <p>
 * Plain numbers, so that the question "is this chunk in the grid" can be answered on any thread, the game's chunk
 * builders among them: the same sum as Sable's own {@code SubLevelContainer.inBounds(int, int)} (read in Sable 2.0.6).
 *
 * @param originX       the grid's first plot, in plots (each {@code 1 << logPlotSize} chunks wide)
 * @param logPlotSize   a plot is two to this power chunks wide
 * @param logSideLength the grid is two to this power plots wide
 */
public record PlotGrid(int originX, int originZ, int logPlotSize, int logSideLength) {
	/** Whether a chunk, by its chunk coordinates, is one of the grid's. */
	public boolean contains(int chunkX, int chunkZ) {
		int plotX = (chunkX >> logPlotSize) - originX, plotZ = (chunkZ >> logPlotSize) - originZ;
		int side = 1 << logSideLength;
		return plotX >= 0 && plotX < side && plotZ >= 0 && plotZ < side;
	}
}
