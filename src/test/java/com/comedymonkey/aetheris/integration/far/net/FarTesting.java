package com.comedymonkey.aetheris.integration.far.net;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

import com.comedymonkey.aetheris.far.FarTile;
import com.comedymonkey.aetheris.far.FarTileKey;
import com.comedymonkey.aetheris.far.FarTileSink;
import com.comedymonkey.aetheris.far.FarTileSource;
import com.comedymonkey.aetheris.far.store.FarTileCodec;

import io.netty.buffer.Unpooled;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/** What the far terrain network tests share: tiles to send, a store that is a map, and a wire that really encodes. */
public final class FarTesting {
	private FarTesting() {}

	/**
	 * A tile with made-up terrain: in every column a top run the sky reaches, and {@code deepRuns} more below it in the
	 * dark. The heights come from the seed, so that no encoding can squeeze the tile to nothing.
	 */
	public static FarTile tile(FarTileKey key, long stamp, byte kind, int deepRuns, long seed) {
		Random random = new Random(seed);
		int perColumn = 1 + deepRuns;
		int[] starts = new int[FarTile.COLUMNS + 1];
		long[] runs = new long[FarTile.COLUMNS * perColumn];
		for (int column = 0; column < FarTile.COLUMNS; column++) {
			starts[column] = column * perColumn;
			int top = 60 + random.nextInt(40);
			runs[column * perColumn] = FarTile.run(top - 3, top, random.nextInt(2), 15, 0);
			int y = top - 3;
			for (int deep = 0; deep < deepRuns; deep++) {
				int runTop = y - 20 - random.nextInt(20), bottom = runTop - 1 - random.nextInt(5);
				runs[column * perColumn + 1 + deep] = FarTile.run(bottom, runTop, 2 + random.nextInt(2), 0, 0);
				y = bottom;
			}
		}
		starts[FarTile.COLUMNS] = runs.length;
		long[] palette = { FarTile.material(0x40A040, 0x806040, 0, 0), FarTile.material(0x808080, 0x808080, 0, 0),
			FarTile.material(0x303030, 0x303030, 0, 0), FarTile.material(0x40E0E0, 0x40E0E0, 0, 0) };
		return new FarTile(key, starts, runs, palette, stamp, kind);
	}

	public static FarTile tile(int level, int x, int z, long stamp) {
		return tile(new FarTileKey(level, x, z), stamp, FarTile.KIND_SEEN, 0, x * 31L + z);
	}

	/**
	 * A message as it comes out of the other end of a connection: written by its own codec and read back. Also holds
	 * every message to the protocol's size limit.
	 */
	@SuppressWarnings("unchecked")
	public static <T extends CustomPacketPayload> T wire(T message) {
		StreamCodec<FriendlyByteBuf, T> codec = (StreamCodec<FriendlyByteBuf, T>) switch (message) {
			case FarPayloads.Hello hello -> FarPayloads.Hello.CODEC;
			case FarPayloads.Welcome welcome -> FarPayloads.Welcome.CODEC;
			case FarPayloads.Request request -> FarPayloads.Request.CODEC;
			case FarPayloads.Cancel cancel -> FarPayloads.Cancel.CODEC;
			case FarPayloads.Tiles tiles -> FarPayloads.Tiles.CODEC;
			case FarPayloads.Part part -> FarPayloads.Part.CODEC;
			case FarPayloads.Status status -> FarPayloads.Status.CODEC;
			case FarPayloads.Materials materials -> FarPayloads.Materials.CODEC;
			default -> throw new IllegalArgumentException(message.getClass().getName());
		};
		FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
		codec.encode(buffer, message);
		assertTrue(buffer.readableBytes() <= FarProtocol.MAX_BODY, "a " + message.getClass().getSimpleName() + " of " + buffer.readableBytes() + " bytes");
		T read = codec.decode(buffer);
		assertEquals(0, buffer.readableBytes(), "the whole message was read");
		return read;
	}

	/** Collects what one end is sent, each message having been through the wire, and puts sliced tiles back together. */
	public static final class Inbox implements Consumer<CustomPacketPayload> {
		public final List<CustomPacketPayload> messages = new ArrayList<>();

		@Override
		public synchronized void accept(CustomPacketPayload message) {
			messages.add(wire(message));
		}

		public synchronized <T> List<T> all(Class<T> type) {
			List<T> found = new ArrayList<>();
			for (CustomPacketPayload message : messages)
				if (type.isInstance(message))
					found.add(type.cast(message));
			return found;
		}

		public synchronized <T> T last(Class<T> type) {
			List<T> found = all(type);
			return found.isEmpty() ? null : found.get(found.size() - 1);
		}

		/** Every tile received so far, whole or sliced, decoded, in the order they completed. */
		public synchronized List<FarTile> tiles() {
			List<FarTile> tiles = new ArrayList<>();
			TileAssembler assembler = new TileAssembler();
			for (CustomPacketPayload message : messages) {
				if (message instanceof FarPayloads.Tiles whole)
					for (int i = 0; i < whole.count(); i++)
						tiles.add(FarTileCodec.decode(whole.tiles()[i]));
				else if (message instanceof FarPayloads.Part part) {
					byte[] bytes = assembler.accept(part);
					if (bytes != null)
						tiles.add(FarTileCodec.decode(bytes));
				}
			}
			return tiles;
		}

		/** How many bytes of tile messages have been received. */
		public synchronized long bytes() {
			long bytes = 0;
			for (CustomPacketPayload message : messages)
				if (message instanceof FarPayloads.Tiles || message instanceof FarPayloads.Part)
					bytes += TilePacker.bytes(message);
			return bytes;
		}

		/** The statuses received so far for one key, oldest first. */
		public synchronized List<Byte> statuses(long key) {
			List<Byte> statuses = new ArrayList<>();
			for (FarPayloads.Status status : all(FarPayloads.Status.class))
				for (int i = 0; i < status.count(); i++)
					if (status.keys()[i] == key)
						statuses.add(status.statuses()[i]);
			return statuses;
		}

		public synchronized int statusCount(byte wanted) {
			int count = 0;
			for (FarPayloads.Status status : all(FarPayloads.Status.class))
				for (int i = 0; i < status.count(); i++)
					if (status.statuses()[i] == wanted)
						count++;
			return count;
		}

		public synchronized void clear() {
			messages.clear();
		}
	}

	/** A store that is a map: answers at once, keeps what replaces what it holds, announces changes, and records what was read. */
	public static final class MapStore implements FarTileSource, FarTileSink {
		public final Map<FarTileKey, FarTile> tiles = new ConcurrentHashMap<>();
		public final List<FarTileKey> reads = new CopyOnWriteArrayList<>();
		private final List<Consumer<FarTileKey>> listeners = new CopyOnWriteArrayList<>();
		/** When set, reads are answered only when the test completes the futures gathered here. */
		public List<CompletableFuture<FarTile>> held;

		@Override
		public CompletableFuture<FarTile> request(FarTileKey key) {
			reads.add(key);
			if (held != null) {
				CompletableFuture<FarTile> later = new CompletableFuture<>();
				held.add(later);
				return later;
			}
			return CompletableFuture.completedFuture(tiles.get(key));
		}

		@Override
		public AutoCloseable onChanged(Consumer<FarTileKey> listener) {
			listeners.add(listener);
			return () -> listeners.remove(listener);
		}

		@Override
		public void accept(FarTile tile) {
			FarTile held = tiles.get(tile.key());
			if (!tile.replaces(held))
				return;
			tiles.put(tile.key(), tile);
			listeners.forEach(listener -> listener.accept(tile.key()));
		}

		public boolean has(FarTileKey key) {
			return tiles.containsKey(key);
		}

		/** As FarStore.kind: the kind of tile held, or -1 for none. */
		public int kind(FarTileKey key) {
			FarTile tile = tiles.get(key);
			return tile == null ? -1 : tile.kind();
		}
	}
}
