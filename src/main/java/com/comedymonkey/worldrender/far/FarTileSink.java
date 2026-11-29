package com.comedymonkey.worldrender.far;

/**
 * Where new level-0 tiles are handed in: by capture from the chunks a player has loaded, by generation, by what a
 * server sent. May be called from any thread and does not wait. A tile is taken only if it {@link FarTile#replaces}
 * what is already held for its key; the coarser levels above it are brought up to date by whoever takes it.
 */
public interface FarTileSink {
	void accept(FarTile tile);
}
