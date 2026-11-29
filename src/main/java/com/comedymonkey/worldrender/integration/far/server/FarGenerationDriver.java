package com.comedymonkey.worldrender.integration.far.server;

import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

/**
 * What the server component needs of whatever makes terrain nobody has visited exist: the whole of it. Generation
 * lives in {@code integration/far/gen}; an adapter from its service to this interface is given to
 * {@link FarServer#generationDriver}.
 * <p>
 * The result does not come back through here. A chunk that has been generated is captured into a level-0 tile and
 * handed to that dimension's store ({@link FarServer#store}); the store's announcement of it is what tells serving to
 * send it on.
 * <p>
 * Both methods are called on the server's thread, once a tick at most, and must return at once.
 */
public interface FarGenerationDriver {
	/**
	 * Asks for a chunk's terrain to be made and captured. Serving never has more than the configured number of chunks
	 * outstanding ({@link #pending}), so the driver needs no deep queue of its own. A chunk asked for twice before it
	 * is done must count once; serving does not remember what it has already handed over.
	 *
	 * @return false when the driver can take no more just now; the chunk is offered again on a later tick
	 */
	boolean request(ResourceKey<Level> dimension, int chunkX, int chunkZ);

	/** How many chunks have been asked for and are neither done nor given up on. */
	int pending();
}
