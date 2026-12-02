package com.comedymonkey.aetheris.integration.far.net;

import com.comedymonkey.aetheris.far.FarTile;
import com.comedymonkey.aetheris.far.FarTileKey;

/**
 * The numbers both ends of the far terrain protocol agree on, and how a tile's key travels. The protocol itself is
 * written out in docs/phases/05-own-far-terrain-server.md; the messages are in {@link FarPayloads}.
 * <p>
 * Nothing here uses the game, so the server's and the client's logic can be tested without it.
 */
public final class FarProtocol {
	/** The mod's id, written here so that nothing shared with a dedicated server has to name a client class to get it. */
	public static final String MOD_ID = "aetheris";

	/** The version of the protocol this code speaks, and the oldest it still can. Stated in the hello, not in the channel. */
	public static final int VERSION = 1;
	public static final int OLDEST_VERSION = 1;

	/**
	 * The version NeoForge is told for every channel. It never changes: NeoForge refuses a connection outright when the
	 * two sides name different versions for a channel both have, and a newer client must still be able to join an older
	 * server. What the two ends can speak is settled by the hello instead.
	 */
	public static final String CHANNEL_VERSION = "1";

	/**
	 * The most bytes one message's body may be, either way. The game's own ceiling for a custom payload it does not
	 * know is 32767 bytes towards the server and 1 MiB towards the client; one figure under both keeps every message
	 * small enough to pace against a bandwidth limit, and small enough not to hold up the game's own packets behind it.
	 */
	public static final int MAX_BODY = 32_000;

	/**
	 * The largest tile, as bytes, that is sent at all; a client refuses to put a larger one together. Under the most the
	 * tile codec can produce (FarTileCodec.MAX_ENCODED, about 1.05 MB), so that {@link #STATUS_TOO_LARGE} can be said of
	 * a tile that is stored and cannot be sent: at 2 MiB, as it was, nothing could reach it, and a server could have a
	 * client set aside 2 MiB for a tile. A real tile is a few hundred bytes, and one with caves under every column some
	 * tens of thousands (review FAR18).
	 */
	public static final int MAX_TILE_BYTES = 256 << 10;

	/** The most keys one request, cancel or status message may carry. */
	public static final int MAX_KEYS = 1024;

	/** The client says it holds nothing for a key. */
	public static final long HAVE_NOTHING = Long.MIN_VALUE;

	// What the server says about a key it sends no tile for. The first three leave the key subscribed; the rest do not.
	/** The client's copy is as new as the server's. */
	public static final byte STATUS_UNCHANGED = 0;
	/** The server has no such tile yet and is not making one; it is sent if it ever appears while subscribed. */
	public static final byte STATUS_NOT_AVAILABLE = 1;
	/** The server has no such tile yet and has queued its terrain to be generated; it is sent when made. */
	public static final byte STATUS_WILL_GENERATE = 2;
	/** The server's queue for this player is full. Nothing was recorded; ask again later. */
	public static final byte STATUS_BUSY = 3;
	/** The key is not one this player may ask for (too far away, or not a key at all). Nothing was recorded. */
	public static final byte STATUS_REFUSED = 4;
	/** The tile is larger than {@link #MAX_TILE_BYTES} and is not sent. Nothing was recorded. */
	public static final byte STATUS_TOO_LARGE = 5;
	/**
	 * The player has gone out of reach of a tile they were subscribed to, and the server has dropped the subscription
	 * (review FS6). Nothing is recorded; ask again when near. Sent only to a client whose hello said
	 * {@link #HELLO_KNOWS_PRUNED}; any other finds out by its own distance rule, or by its request timing out.
	 */
	public static final byte STATUS_PRUNED = 6;

	// Bits of the welcome's flags
	/** The server will generate terrain nobody has visited when asked. */
	public static final int FLAG_GENERATES = 1;
	/** What is sent has had its underground runs taken out. */
	public static final int FLAG_STRIPS_UNDERGROUND = 2;
	/** The server serves far terrain for the dimension the player is in. Without it no request is answered. */
	public static final int FLAG_SERVING = 4;

	// Bits of the hello's flags
	/** The client would like terrain nobody has visited to be generated for it. */
	public static final int HELLO_WANTS_GENERATION = 1;
	/**
	 * The client would like to be told, with {@link #STATUS_PRUNED}, of subscriptions the server drops because the player
	 * went out of reach. Optional features are asked for by such flags rather than by a new version: a server that does
	 * not know a flag ignores it, and a client that did not set it is never sent what it would not understand, so either
	 * end can be older and nothing else changes.
	 */
	public static final int HELLO_KNOWS_PRUNED = 2;
	/**
	 * The client would like to be told what the palette entries of the tiles it is sent stand for
	 * ({@link FarPayloads.Materials}), to colour them again from its own textures (review FS1).
	 */
	public static final int HELLO_TAKES_MATERIALS = 4;

	private static final int COORDINATE_BITS = 30;
	private static final long COORDINATE_MASK = (1L << COORDINATE_BITS) - 1;
	private static final int COORDINATE_LIMIT = 1 << COORDINATE_BITS - 1;

	private FarProtocol() {}

	/**
	 * A key as the one number it travels as: the level in the top four bits, then x and z as 30-bit signed numbers.
	 * Thirty bits hold every tile of a world sixty million blocks across with room to spare.
	 */
	public static long pack(int level, int x, int z) {
		return (long) level << 60 | (x & COORDINATE_MASK) << COORDINATE_BITS | z & COORDINATE_MASK;
	}

	public static long pack(FarTileKey key) {
		return pack(key.level(), key.x(), key.z());
	}

	/** Whether a key survives {@link #pack}: its x and z fit in thirty bits. */
	public static boolean packs(FarTileKey key) {
		return key.x() >= -COORDINATE_LIMIT && key.x() < COORDINATE_LIMIT && key.z() >= -COORDINATE_LIMIT && key.z() < COORDINATE_LIMIT;
	}

	/** The level a packed key names, 0 to 15: what came off the network may be more than there are levels. */
	public static int level(long packed) {
		return (int) (packed >>> 60);
	}

	public static int x(long packed) {
		return (int) (packed << 4 >> 64 - COORDINATE_BITS);
	}

	public static int z(long packed) {
		return (int) (packed << 64 - COORDINATE_BITS >> 64 - COORDINATE_BITS);
	}

	/** Whether a packed key names a level that exists. Anything off the network is checked with this before use. */
	public static boolean valid(long packed) {
		return level(packed) <= FarTileKey.MAX_LEVEL;
	}

	/** @throws IllegalArgumentException when the level does not exist; check {@link #valid} first for anything received */
	public static FarTileKey unpack(long packed) {
		return new FarTileKey(level(packed), x(packed), z(packed));
	}

	/**
	 * How far a block position is from the nearest edge of a tile, in blocks along the longer axis; 0 when it is inside.
	 * Worked in longs, because a coarse tile's corner times its width does not fit an int.
	 */
	public static long distance(long packed, int blockX, int blockZ) {
		long size = (long) FarTile.SIZE << level(packed);
		long minX = x(packed) * size, minZ = z(packed) * size;
		long dx = Math.max(Math.max(minX - blockX, blockX - (minX + size - 1)), 0);
		long dz = Math.max(Math.max(minZ - blockZ, blockZ - (minZ + size - 1)), 0);
		return Math.max(dx, dz);
	}

	/**
	 * A tile's kind and stamp as one number, for saying "this is what I hold". The stamp is game time in ticks and
	 * leaves the top byte free for the kind.
	 */
	public static long have(byte kind, long stamp) {
		return stamp < 0 || stamp >>> 56 != 0 || kind < 0 ? HAVE_NOTHING : (long) kind << 56 | stamp;
	}

	public static long have(FarTile tile) {
		return tile == null ? HAVE_NOTHING : have(tile.kind(), tile.stamp());
	}

	/** Whether a tile is better than what the other end said it holds: a higher kind, or the same kind and later. */
	public static boolean newer(byte kind, long stamp, long have) {
		if (have == HAVE_NOTHING || have < 0)
			return true;
		int haveKind = (int) (have >>> 56);
		long haveStamp = have & (1L << 56) - 1;
		return kind > haveKind || kind == haveKind && stamp > haveStamp;
	}
}
