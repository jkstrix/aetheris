package com.comedymonkey.worldrender.far;

import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/**
 * Where far terrain's tiles are asked for: by the renderer of the store, by the store of whatever fills it.
 * Every method may be called from any thread and none of them waits.
 */
public interface FarTileSource {
	/**
	 * Asks for a tile. The answer comes later, on some other thread: the tile, or null when there is none for that key
	 * (yet). A source that can make the tile (by reducing finer tiles, by asking a server, by generating) starts doing so
	 * and answers null in the meantime; when the tile exists, those listening through {@link #onChanged} are told.
	 */
	CompletableFuture<FarTile> request(FarTileKey key);

	/**
	 * Asks to be told whenever a tile has new content: it was made, or replaced by a newer or better one. The listener is
	 * called on whatever thread made the change and must be quick.
	 *
	 * @return closes the listening
	 */
	AutoCloseable onChanged(Consumer<FarTileKey> listener);
}
