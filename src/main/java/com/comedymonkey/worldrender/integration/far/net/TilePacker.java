package com.comedymonkey.worldrender.integration.far.net;

import java.util.ArrayDeque;

import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Turns encoded tiles waiting for one player into messages no larger than the protocol allows: small tiles are
 * gathered into one message, a tile too large for a message is sliced. Slicing copies nothing; each slice points
 * into the tile's own array.
 * <p>
 * Not safe to share between threads; whoever owns the player's state guards it.
 */
public final class TilePacker {
	/** What a tile costs a {@link FarPayloads.Tiles} message beyond its own bytes: its length, at most three bytes. */
	private static final int TILE_OVERHEAD = 3;
	/** Room left in a message for the numbers in front of the tiles or the slice. */
	private static final int HEADER = 32;
	private static final int ROOM = FarProtocol.MAX_BODY - HEADER;

	private final ArrayDeque<byte[]> waiting = new ArrayDeque<>();
	private byte[] sliced;
	private int slicedOffset, transfer;
	private long bytes;

	public void add(byte[] tile) {
		waiting.add(tile);
		bytes += tile.length;
	}

	/** How many bytes of tiles are waiting to be sent. */
	public long bytes() {
		return bytes;
	}

	/** How many tiles are waiting, counting one that is partly sent. */
	public int size() {
		return waiting.size() + (sliced != null ? 1 : 0);
	}

	public void clear() {
		waiting.clear();
		sliced = null;
		bytes = 0;
	}

	/**
	 * The next message to send, or null when nothing is waiting. Its size is the message's {@code bytes()}.
	 *
	 * @param session goes into the message
	 */
	public CustomPacketPayload next(int session) {
		if (sliced == null) {
			byte[] first = waiting.peek();
			if (first == null)
				return null;
			if (first.length + TILE_OVERHEAD <= ROOM)
				return gather(session);
			sliced = waiting.poll();
			slicedOffset = 0;
			transfer++;
		}
		int length = Math.min(ROOM, sliced.length - slicedOffset);
		FarPayloads.Part part = new FarPayloads.Part(session, transfer, sliced.length, slicedOffset, sliced, slicedOffset, length);
		slicedOffset += length;
		bytes -= length;
		if (slicedOffset == sliced.length)
			sliced = null;
		return part;
	}

	private FarPayloads.Tiles gather(int session) {
		int count = 0, bytes = 0;
		for (byte[] tile : waiting) {
			if (bytes + tile.length + TILE_OVERHEAD > ROOM)
				break;
			bytes += tile.length + TILE_OVERHEAD;
			count++;
		}
		byte[][] tiles = new byte[count][];
		for (int i = 0; i < count; i++)
			tiles[i] = waiting.poll();
		this.bytes -= bytes - (long) count * TILE_OVERHEAD;
		return new FarPayloads.Tiles(session, tiles, count);
	}

	/** How many bytes a message from {@link #next} is. */
	public static int bytes(CustomPacketPayload message) {
		return message instanceof FarPayloads.Tiles tiles ? tiles.bytes() : ((FarPayloads.Part) message).bytes();
	}
}
