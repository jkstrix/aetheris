package com.comedymonkey.aetheris.integration.far.server;

/**
 * What a server allows each player of far terrain, as plain numbers: read from the server's config when the server
 * starts ({@link FarServerConfig#limits}) and again whenever the config is reloaded (see {@link #reloaded}), and made by
 * hand in tests.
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
 * @param generationRadius       how far round each player who asked for generation, in chunks, the server walks outward
 *                               making ground nobody has visited, as singleplayer does round its player; 0 for none
 */
public record FarServerLimits(boolean enabled, int maxDistance, int bytesPerSecond, int maxQueue, int maxSubscriptions, int maxInFlight,
	int requestsPerSecond, boolean generation, int generationLevel, int generationQueue, int generationInFlight, int pushIntervalTicks,
	boolean sendUnderground, int undergroundDepth, long cacheBytes, int totalBytesPerSecond, int generationRadius) {

	/**
	 * The settings a server has until its owner changes them. The ceiling on subscriptions, 16,384, holds what one client
	 * wants at a reach of 128 chunks (some 9,000 to 10,000 tiles) below the seven eighths of it at which the client begins
	 * to let the farthest go (review FAR15: at 8,192 a client sat at that point at the default reach of 96 chunks, and the
	 * farthest quarter of far terrain went stale and was asked for again). It costs the server a set of that many numbers
	 * a player.
	 */
	public static final FarServerLimits DEFAULTS = new FarServerLimits(true, 8192, 512_000, 1024, 16384, 8, 20, true, 2, 256, 32, 40, false,
		16, 32L << 20, 0, 0);

	/**
	 * The limits to serve by after the config has been reloaded while the server runs (review FS4): the new figures,
	 * except for those that were acted on once at the start and cannot change under a running server, which keep the
	 * figures it started with. Those are whether far terrain is on at all (the stores are opened or not), whether
	 * underground runs are sent and how deep (each dimension was set up stripping or not, and the tiles encoded since are
	 * cached), and the size of the cache of encoded tiles.
	 *
	 * @param read the config as it now stands
	 */
	public FarServerLimits reloaded(FarServerLimits read) {
		return new FarServerLimits(enabled, read.maxDistance, read.bytesPerSecond, read.maxQueue, read.maxSubscriptions, read.maxInFlight,
			read.requestsPerSecond, read.generation, read.generationLevel, read.generationQueue, read.generationInFlight, read.pushIntervalTicks,
			sendUnderground, undergroundDepth, cacheBytes, read.totalBytesPerSecond, read.generationRadius);
	}

	/**
	 * Whether far terrain is kept for the dimensions with no sky, one switch for each: the Nether's (and any other's without
	 * a sky), and the End's. Off: the client draws far terrain only under a sky, so there it was captured, written and reduced
	 * through every level, with a store of its own threads and cache, for a record nothing read (review FAR9). The End's is on
	 * (work list O6, the owner's decision 2 of 2026-12-03): far terrain kept in the End, so its outer islands are seen far
	 * off for its atmosphere's haze to hide, the client drawing it there while End Atmosphere is on (AetherisConfig). The
	 * Nether's is decided on its own, and stays off as before.
	 */
	public static final boolean KEEP_WITHOUT_SKY = false, KEEP_IN_THE_END = true;

	/**
	 * Whether a dimension's far terrain is captured, stored and served, by the test the client makes before drawing it
	 * (whether the dimension has light from a sky; and the End, which has its own switch).
	 */
	public static boolean keeps(boolean hasSky, boolean theEnd) {
		return hasSky || (theEnd ? KEEP_IN_THE_END : KEEP_WITHOUT_SKY);
	}
}
