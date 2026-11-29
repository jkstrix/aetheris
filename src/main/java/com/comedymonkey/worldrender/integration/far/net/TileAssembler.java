package com.comedymonkey.worldrender.integration.far.net;

/**
 * Puts a sliced tile back together on the client. It holds one tile at a time, because the server sends one at a time,
 * and so never more than {@link FarProtocol#MAX_TILE_BYTES}: a server cannot make a client allocate without bound.
 * A slice that does not follow the one before it (a gap, another tile's slice, a length that does not fit) throws
 * away what was gathered; that tile is then simply not received, and is asked for again in the ordinary way.
 * <p>
 * Not safe to share between threads.
 */
public final class TileAssembler {
	private byte[] gathering;
	private int transfer, session, next;
	private long discarded;

	/** @return the whole tile's bytes when this slice completes it, otherwise null */
	public byte[] accept(FarPayloads.Part part) {
		int end = part.offset() + part.length();
		boolean first = part.offset() == 0;
		if (first) {
			if (gathering != null)
				discarded++;
			gathering = null;
			if (part.total() <= 0 || part.total() > FarProtocol.MAX_TILE_BYTES || part.length() <= 0 || end > part.total()) {
				discarded++;
				return null;
			}
			gathering = new byte[part.total()];
			transfer = part.transfer();
			session = part.session();
			next = 0;
		}
		if (gathering == null)
			return null;
		// end < 0 is an offset and a length that overflow together
		if (part.transfer() != transfer || part.session() != session || part.offset() != next || part.total() != gathering.length
			|| part.length() <= 0 || end < 0 || end > gathering.length) {
			gathering = null;
			discarded++;
			return null;
		}
		System.arraycopy(part.data(), part.from(), gathering, next, part.length());
		next = end;
		if (next < gathering.length)
			return null;
		byte[] whole = gathering;
		gathering = null;
		return whole;
	}

	/** Forgets a tile being gathered: the session it belonged to is over. */
	public void reset() {
		gathering = null;
	}

	/** How many tiles were given up on because their slices did not fit together. */
	public long discarded() {
		return discarded;
	}
}
