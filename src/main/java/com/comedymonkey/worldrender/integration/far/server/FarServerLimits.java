package com.comedymonkey.worldrender.integration.far.server;

/**
 * What a server allows each player of far terrain, as plain numbers: read from the server's config once when the
 * server starts ({@link FarServerConfig#limits}), and made by hand in tests.
 *
 * @param enabled                whether far terrain is served at all
 * @param maxDistance            the furthest a tile's nearest edge may be from the player who asks for it, in blocks
 * @param bytesPerSecond         what one player is sent, at most
 * @param maxQueue               the most keys held waiting for one player; more are answered "busy"
 * @param maxSubscriptions       the most keys one player may be told the changes of
 * @param maxInFlight            how many of one player's tiles may be being read, encoded or waiting to go at once
 * @param requestsPerSecond      how many request and cancel messages a second are read from one player
 * @param generation             whether asking for terrain nobody has visited makes the server generate it
 * @param generationLevel        the coarsest level of tile whose missing chunks are generated on request
 * @param generationQueue        the most chunks one player may have waiting to be generated
 * @param generationInFlight     the most chunks handed to the generator at once, over all players
 * @param pushIntervalTicks      how often the changes to subscribed tiles are gathered up and sent
 * @param sendUnderground        whether runs below the surface are sent; off keeps far terrain from being an X-ray
 * @param undergroundDepth       with sendUnderground off, how far below the surface a run may begin and still be sent
 * @param cacheBytes             how many bytes of encoded tiles each dimension keeps ready to send again
 */
public record FarServerLimits(boolean enabled, int maxDistance, int bytesPerSecond, int maxQueue, int maxSubscriptions, int maxInFlight,
	int requestsPerSecond, boolean generation, int generationLevel, int generationQueue, int generationInFlight, int pushIntervalTicks,
	boolean sendUnderground, int undergroundDepth, long cacheBytes) {

	/** The settings a server has until its owner changes them. */
	public static final FarServerLimits DEFAULTS = new FarServerLimits(true, 8192, 512_000, 1024, 8192, 8, 20, true, 2, 256, 32, 40, false,
		16, 32L << 20);
}
