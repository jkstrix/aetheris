package com.comedymonkey.aetheris.integration.far.server;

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
 * @param totalBytesPerSecond    what all players together are sent of tiles, at most; 0 for no limit beyond each player's
 */
public record FarServerLimits(boolean enabled, int maxDistance, int bytesPerSecond, int maxQueue, int maxSubscriptions, int maxInFlight,
	int requestsPerSecond, boolean generation, int generationLevel, int generationQueue, int generationInFlight, int pushIntervalTicks,
	boolean sendUnderground, int undergroundDepth, long cacheBytes, int totalBytesPerSecond) {

	/**
	 * The settings a server has until its owner changes them. The ceiling on subscriptions, 16,384, holds what one client
	 * wants at a reach of 128 chunks (some 9,000 to 10,000 tiles) below the seven eighths of it at which the client begins
	 * to let the farthest go (review FAR15: at 8,192 a client sat at that point at the default reach of 96 chunks, and the
	 * farthest quarter of far terrain went stale and was asked for again). It costs the server a set of that many numbers
	 * a player.
	 */
	public static final FarServerLimits DEFAULTS = new FarServerLimits(true, 8192, 512_000, 1024, 16384, 8, 20, true, 2, 256, 32, 40, false,
		16, 32L << 20, 0);

	/**
	 * Whether far terrain is kept for dimensions with no sky (the Nether, the End). Off: the client draws far terrain only
	 * under a sky, so there it was captured, written and reduced through every level, with a store of its own threads and
	 * cache, for a record nothing read (review FAR9). Kept as a switch for when the Nether and the End are given far
	 * terrain of their own look (open items O4 and O6): turned on, everything there works as it did.
	 */
	public static final boolean KEEP_WITHOUT_SKY = false;

	/**
	 * Whether a dimension's far terrain is captured, stored and served, by the test the client makes before drawing it
	 * (whether the dimension has light from a sky).
	 */
	public static boolean keeps(boolean hasSky) {
		return hasSky || KEEP_WITHOUT_SKY;
	}
}
