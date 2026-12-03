package com.comedymonkey.aetheris.integration.far.net;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;

import com.comedymonkey.aetheris.far.FarTile;
import com.comedymonkey.aetheris.far.FarTileKey;
import com.comedymonkey.aetheris.far.FarTileSink;
import com.comedymonkey.aetheris.far.FarTileSource;
import com.comedymonkey.aetheris.far.store.FarTileCodec;

import it.unimi.dsi.fastutil.longs.Long2LongLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2LongMap;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.objects.ObjectIterator;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * The client's end of far terrain: the one {@link FarTileSource} the renderer asks, whatever is behind it.
 * <ul>
 * <li>{@link Mode#SHARED}: singleplayer. The source is the integrated server's own store, in this process; nothing is
 * sent anywhere.</li>
 * <li>{@link Mode#REMOTE}: a server with the mod. The source is the client's cache of that world; every tile asked of
 * it is also asked of the server, saying what the cache already holds, and what the server sends is put in the cache,
 * which announces it like any other change.</li>
 * <li>{@link Mode#LOCAL}: a server without the mod (or one not serving this dimension). The source is the client's
 * cache and only the client's own capture fills it, through {@link #sink}.</li>
 * </ul>
 * The renderer does not see the difference, or the change from one store to another when the player changes
 * dimension: listeners registered here stay registered ({@link #onSwitched} tells it to forget what it holds).
 * <p>
 * It uses no client class and little of the game (only the message types), so it is tested without one;
 * {@code client/FarClientNet} joins it to the real client.
 *
 * <h2>Threads</h2>
 * {@link #request} and {@link #release} from any thread; {@link #tick} and the attach methods from the client's
 * thread; {@link #receive} from the network thread. Decoding and handing tiles to the cache run on the executor given
 * at construction, so the network thread only passes arrays along. One lock guards the bookkeeping.
 *
 * <h2>Bounds</h2>
 * What is waiting to be asked is capped; what is asked and unanswered is capped by the server's stated queue; what
 * is subscribed by its stated ceiling. A sliced tile being put together is at most
 * {@link FarProtocol#MAX_TILE_BYTES}. Nothing a server sends is trusted to be well formed.
 */
public final class FarClientLink implements FarTileSource {
	public enum Mode {
		/** Not in a world, or waiting to hear from the server. Requests answer null. */
		NONE, SHARED, REMOTE, LOCAL
	}

	/** The most palette entries remembered from the server in a session; more are not taken. */
	static final int MOST_MATERIALS = 1 << 16;
	/** The most keys waiting to be asked of the server; more are dropped and must be requested again. */
	static final int MAX_WAITING = 4096;
	/** A request is not sent for a tile this close to the edge of what the server allows: the player may step back. */
	private static final int REACH_MARGIN = 32;
	/** Ticks after which an unanswered request is taken to be lost and made again. */
	private static final int ANSWER_TIMEOUT = 600;
	/** A network tile's stamp is held to at most the client's world time plus this. */
	static final int STAMP_MARGIN = 1200;
	private static final int RETRY_BUSY = 40, RETRY_REFUSED = 200;

	private final Executor decoder;
	private final List<Consumer<FarTileKey>> listeners = new CopyOnWriteArrayList<>();
	private final List<Runnable> switchListeners = new CopyOnWriteArrayList<>();
	private final Object lock = new Object();

	private volatile Mode mode = Mode.NONE;
	private volatile FarTileSource source;
	private volatile FarTileSink sink;
	/** Moves on at every attach and detach; work begun under an older number is thrown away when it lands. */
	private volatile int epoch;
	private volatile int session;
	private AutoCloseable listening, owned;

	// REMOTE only, all under the lock
	private FarPayloads.Welcome welcome;
	private Consumer<CustomPacketPayload> out;
	/** Keys to ask the server for, with what the cache holds of each. */
	private final Long2LongLinkedOpenHashMap waiting = new Long2LongLinkedOpenHashMap();
	/** Keys asked and not yet answered, with the tick they were asked at. */
	private final Long2LongOpenHashMap unanswered = new Long2LongOpenHashMap();
	private final LongOpenHashSet subscribed = new LongOpenHashSet();
	/** Keys to request again, with the tick from which that may be done. */
	private final Long2LongOpenHashMap retry = new Long2LongOpenHashMap();
	private final LongArrayList cancels = new LongArrayList();
	private final TileAssembler assembler = new TileAssembler();
	/** What the server has said palette entries stand for this session (review FS1). */
	private final Long2LongOpenHashMap materials = new Long2LongOpenHashMap();
	/** Colours a tile from the server again from this client's textures, given what its entries stand for; null for not at all. */
	private volatile BiFunction<FarTile, long[], FarTile> recolour;
	/** Gives a tile read from the source the colours of the textures in use now; null for not at all. */
	private volatile UnaryOperator<FarTile> recolourStored;
	private long ticks;
	private long worldTime;
	private int blockX, blockZ;

	private final AtomicLong bytesReceived = new AtomicLong(), tilesReceived = new AtomicLong(), badTiles = new AtomicLong(),
		droppedMessages = new AtomicLong(), droppedWants = new AtomicLong(), requestsSent = new AtomicLong(), recoloured = new AtomicLong();

	/**
	 * @param decoder runs decoding and the hand-off to the cache; may refuse work when it is behind
	 *                (RejectedExecutionException), and what it refuses is asked for again later
	 */
	public FarClientLink(Executor decoder) {
		this.decoder = decoder;
	}

	// ---- what the renderer and capture use

	@Override
	public CompletableFuture<FarTile> request(FarTileKey key) {
		FarTileSource source = this.source;
		if (source == null)
			return CompletableFuture.completedFuture(null);
		CompletableFuture<FarTile> answer = source.request(key);
		if (mode == Mode.REMOTE && FarProtocol.packs(key)) {
			int asked = epoch;
			long packed = FarProtocol.pack(key);
			// the cache's answer says what to tell the server we already hold
			answer.thenAccept(tile -> want(asked, packed, FarProtocol.have(tile)));
		}
		UnaryOperator<FarTile> recolourStored = this.recolourStored;
		return recolourStored == null ? answer : answer.thenApply(recolourStored);
	}

	@Override
	public AutoCloseable onChanged(Consumer<FarTileKey> listener) {
		listeners.add(listener);
		return () -> listeners.remove(listener);
	}

	/**
	 * Asks to be told when what is behind this source has been swapped for something else (another dimension, another
	 * server, nothing): every tile held from it is then of the wrong world. Called on the client's thread.
	 */
	public AutoCloseable onSwitched(Runnable listener) {
		switchListeners.add(listener);
		return () -> switchListeners.remove(listener);
	}

	/**
	 * The renderer no longer shows a tile: the server is told to stop sending its changes. Without this a subscription
	 * lasts until the player is out of reach of the tile, or until the furthest are dropped to make room.
	 */
	public void release(FarTileKey key) {
		if (mode != Mode.REMOTE || !FarProtocol.packs(key))
			return;
		long packed = FarProtocol.pack(key);
		synchronized (lock) {
			waiting.remove(packed);
			retry.remove(packed);
			unanswered.remove(packed);
			if (subscribed.remove(packed))
				cancels.add(packed);
		}
	}

	/**
	 * Where the client's own capture hands its tiles: the cache in {@link Mode#LOCAL} and {@link Mode#REMOTE}. In
	 * {@link Mode#SHARED} the server captures and nothing should be handed in; in {@link Mode#NONE} it is dropped.
	 */
	public FarTileSink sink() {
		return tile -> {
			FarTileSink sink = this.sink;
			if (sink != null && mode != Mode.SHARED)
				sink.accept(tile);
		};
	}

	public Mode mode() {
		return mode;
	}

	/**
	 * How tiles from a server are coloured again from this client's own textures, given what their palette entries stand
	 * for (review FS1): ClientFarCapture.recolour on the client. A server that says nothing of its entries leaves its
	 * tiles as they come.
	 */
	public void recolourWith(BiFunction<FarTile, long[], FarTile> recolour) {
		this.recolour = recolour;
	}

	/**
	 * How a tile read from the source, which may have been stored with the colours of other textures, is given those of
	 * the textures in use now (the rest of FG1): ClientFarCapture.recolourStored on the client. It is handed every tile
	 * {@link #request} answers with, and must give back the tile itself when it has nothing to change, as it does by far
	 * the most often. The source keeps its tiles as they are.
	 */
	public void recolourStoredWith(UnaryOperator<FarTile> recolourStored) {
		this.recolourStored = recolourStored;
	}

	/** The server's welcome while in {@link Mode#REMOTE}, for showing its limits; otherwise null. */
	public FarPayloads.Welcome welcome() {
		synchronized (lock) {
			return welcome;
		}
	}

	// ---- attaching, on the client's thread

	/** Singleplayer: read the integrated server's store. It is not ours and is not closed here. */
	public void attachShared(FarTileSource store) {
		attach(Mode.SHARED, store, null, null, null, null);
	}

	/**
	 * No server to ask: the cache alone.
	 *
	 * @param owned closed when this is detached; the cache itself
	 */
	public void attachLocal(FarTileSource cache, FarTileSink sink, AutoCloseable owned) {
		attach(Mode.LOCAL, cache, sink, owned, null, null);
	}

	/**
	 * A server that answered the hello and serves this dimension.
	 *
	 * @param out sends a message to the server
	 */
	public void attachRemote(FarTileSource cache, FarTileSink sink, AutoCloseable owned, FarPayloads.Welcome welcome, Consumer<CustomPacketPayload> out) {
		attach(Mode.REMOTE, cache, sink, owned, welcome, out);
	}

	private void attach(Mode mode, FarTileSource source, FarTileSink sink, AutoCloseable owned, FarPayloads.Welcome welcome, Consumer<CustomPacketPayload> out) {
		detach();
		synchronized (lock) {
			this.welcome = welcome;
			this.out = out;
			this.session = welcome != null ? welcome.session() : 0;
			this.owned = owned;
			materials.clear();
			this.listening = source.onChanged(this::announce);
			this.source = source;
			this.sink = sink;
			this.mode = mode;
			epoch++;
		}
		switchListeners.forEach(Runnable::run);
	}

	/**
	 * The server has started a new session for the same world and dimension (it answered a second hello). Everything
	 * it held for the old session is gone, so everything asked of it is asked again; the cache stays as it is.
	 */
	public void rewelcome(FarPayloads.Welcome welcome) {
		synchronized (lock) {
			if (mode != Mode.REMOTE)
				return;
			for (LongIterator keys = subscribed.iterator(); keys.hasNext();)
				retryLater(keys.nextLong(), 0);
			for (LongIterator keys = waiting.keySet().iterator(); keys.hasNext();)
				retryLater(keys.nextLong(), 0);
			waiting.clear();
			unanswered.clear();
			subscribed.clear();
			cancels.clear();
			assembler.reset();
			materials.clear();
			this.welcome = welcome;
			this.session = welcome.session();
		}
	}

	/** Lets go of whatever is attached; requests answer null until something is attached again. */
	public void detach() {
		AutoCloseable listening, owned;
		synchronized (lock) {
			if (mode == Mode.NONE)
				return;
			mode = Mode.NONE;
			epoch++;
			session = 0;
			source = null;
			sink = null;
			welcome = null;
			out = null;
			waiting.clear();
			unanswered.clear();
			subscribed.clear();
			retry.clear();
			cancels.clear();
			assembler.reset();
			materials.clear();
			listening = this.listening;
			owned = this.owned;
			this.listening = this.owned = null;
		}
		close(listening);
		close(owned);
		switchListeners.forEach(Runnable::run);
	}

	private static void close(AutoCloseable closeable) {
		try {
			if (closeable != null)
				closeable.close();
		} catch (Exception e) {
			org.slf4j.LoggerFactory.getLogger("Aetheris/FarClient").warn("Far terrain: closing the cache failed", e);
		}
	}

	private void announce(FarTileKey key) {
		for (Consumer<FarTileKey> listener : listeners)
			listener.accept(key);
	}

	// ---- asking

	private void want(int asked, long key, long have) {
		synchronized (lock) {
			if (asked != epoch || mode != Mode.REMOTE || subscribed.contains(key) || unanswered.containsKey(key))
				// subscribed already: the server sends it whenever it changes, and asking again would only cost both ends
				return;
			if (waiting.size() >= MAX_WAITING && !waiting.containsKey(key)) {
				droppedWants.incrementAndGet();
				return;
			}
			retry.remove(key);
			waiting.put(key, have);
		}
	}

	/**
	 * Once a client tick, with where the player is: sends what is due. Requests go nearest first, as many as the
	 * server has said it will hold, at half the rate it has said it will read (cancels need the rest).
	 */
	public void tick(int blockX, int blockZ, long worldTime) {
		CustomPacketPayload request = null, cancel = null;
		Consumer<CustomPacketPayload> out;
		long[] again = null;
		int againCount = 0;
		synchronized (lock) {
			if (mode != Mode.REMOTE)
				return;
			ticks++;
			this.blockX = blockX;
			this.blockZ = blockZ;
			this.worldTime = worldTime;
			out = this.out;
			if (ticks % 20 == 0) {
				tidy();
				if (!cancels.isEmpty()) {
					int count = Math.min(cancels.size(), FarProtocol.MAX_KEYS);
					long[] keys = new long[count];
					cancels.getElements(cancels.size() - count, keys, 0, count);
					cancels.size(cancels.size() - count);
					cancel = new FarPayloads.Cancel(session, keys, count);
				}
				for (ObjectIterator<Long2LongMap.Entry> due = retry.long2LongEntrySet().fastIterator(); due.hasNext();) {
					Long2LongMap.Entry entry = due.next();
					if (entry.getLongValue() > ticks)
						continue;
					if (again == null)
						again = new long[retry.size()];
					again[againCount++] = entry.getLongKey();
					due.remove();
				}
			}
			int interval = Math.max(1, 2 * 20 / Math.max(1, welcome.requestsPerSecond()));
			if (ticks % interval == 0)
				request = nextRequest();
		}
		if (cancel != null)
			out.accept(cancel);
		if (request != null) {
			out.accept(request);
			requestsSent.incrementAndGet();
		}
		// through the front door, so that the cache is read again for what it holds now
		for (int i = 0; i < againCount; i++)
			if (FarProtocol.valid(again[i]))
				request(FarProtocol.unpack(again[i]));
	}

	/** Once a second, under the lock: drops what is out of reach or was never answered, and makes room when nearly full. */
	private void tidy() {
		long reach = welcome.maxDistance();
		for (LongIterator keys = subscribed.iterator(); keys.hasNext();) {
			long key = keys.nextLong();
			if (FarProtocol.distance(key, blockX, blockZ) > reach) {
				keys.remove();
				unanswered.remove(key);
				cancels.add(key);
			}
		}
		// something asked for from far outside the server's reach is not worth holding on to
		for (LongIterator keys = waiting.keySet().iterator(); keys.hasNext();)
			if (FarProtocol.distance(keys.nextLong(), blockX, blockZ) > 2 * reach)
				keys.remove();
		for (ObjectIterator<Long2LongMap.Entry> asked = unanswered.long2LongEntrySet().fastIterator(); asked.hasNext();) {
			Long2LongMap.Entry entry = asked.next();
			if (ticks - entry.getLongValue() > ANSWER_TIMEOUT) {
				subscribed.remove(entry.getLongKey());
				retryLater(entry.getLongKey(), 0);
				asked.remove();
			}
		}
		int ceiling = Math.max(1, welcome.maxSubscriptions());
		if (subscribed.size() > ceiling - ceiling / 8) {
			// nearly full, and the renderer has not said what it no longer shows: let the furthest go
			long[] byDistance = new long[subscribed.size()];
			long[] keys = subscribed.toLongArray();
			for (int i = 0; i < keys.length; i++)
				byDistance[i] = Math.min(FarProtocol.distance(keys[i], blockX, blockZ), Integer.MAX_VALUE) << 32 | i;
			Arrays.sort(byDistance);
			for (int i = keys.length - 1; i >= ceiling - ceiling / 4 && i >= 0; i--) {
				long key = keys[(int) byDistance[i]];
				subscribed.remove(key);
				unanswered.remove(key);
				cancels.add(key);
			}
		}
	}

	private void retryLater(long key, int after) {
		if (retry.size() < MAX_WAITING)
			retry.put(key, ticks + after);
	}

	/** Under the lock: the nearest waiting keys the server has room for, as one request; null when there are none. */
	private FarPayloads.Request nextRequest() {
		int room = Math.min(FarProtocol.MAX_KEYS, Math.min(welcome.maxQueue() - unanswered.size(), welcome.maxSubscriptions() - subscribed.size()));
		if (room <= 0 || waiting.isEmpty())
			return null;
		// the ceiling keeps a distance within the 31 bits it is sorted by, whatever a server claims its reach is
		long reach = Math.min(welcome.maxDistance(), 1 << 30) - REACH_MARGIN;
		long[] keys = new long[waiting.size()];
		long[] byDistance = new long[keys.length];
		int candidates = 0;
		for (LongIterator each = waiting.keySet().iterator(); each.hasNext();) {
			long key = each.nextLong();
			long distance = FarProtocol.distance(key, blockX, blockZ);
			if (distance > reach)
				continue;
			keys[candidates] = key;
			byDistance[candidates] = distance << 32 | candidates;
			candidates++;
		}
		if (candidates == 0)
			return null;
		Arrays.sort(byDistance, 0, candidates);
		int count = Math.min(room, candidates);
		long[] asked = new long[count], haves = new long[count];
		for (int i = 0; i < count; i++) {
			long key = keys[(int) byDistance[i]];
			asked[i] = key;
			haves[i] = waiting.remove(key);
			subscribed.add(key);
			unanswered.put(key, ticks);
		}
		return new FarPayloads.Request(session, asked, haves, count);
	}

	// ---- what the server sends, on the network thread

	public void receive(CustomPacketPayload message) {
		if (message instanceof FarPayloads.Tiles tiles)
			onTiles(tiles);
		else if (message instanceof FarPayloads.Status status)
			onStatus(status);
		else if (message instanceof FarPayloads.Part part)
			onPart(part);
		else if (message instanceof FarPayloads.Materials told)
			onMaterials(told);
	}

	/** What palette entries stand for. On the network thread, ahead of the tiles that have them, so they are here when those are decoded. */
	private void onMaterials(FarPayloads.Materials told) {
		synchronized (lock) {
			if (told.session() != session || mode != Mode.REMOTE)
				return;
			for (int i = 0; i < told.count(); i++)
				if (materials.size() < MOST_MATERIALS || materials.containsKey(told.entries()[i]))
					materials.put(told.entries()[i], told.identities()[i]);
		}
	}

	private void onTiles(FarPayloads.Tiles tiles) {
		if (tiles.session() != session || mode != Mode.REMOTE)
			return;
		bytesReceived.addAndGet(tiles.bytes());
		int received = epoch;
		decode(() -> {
			for (int i = 0; i < tiles.count(); i++)
				take(received, tiles.tiles()[i]);
		});
	}

	private void onPart(FarPayloads.Part part) {
		if (part.session() != session || mode != Mode.REMOTE)
			return;
		bytesReceived.addAndGet(part.bytes());
		byte[] whole;
		synchronized (lock) {
			whole = assembler.accept(part);
		}
		if (whole != null) {
			int received = epoch;
			decode(() -> take(received, whole));
		}
	}

	private void decode(Runnable work) {
		try {
			decoder.execute(work);
		} catch (RejectedExecutionException e) {
			// decoding is behind; these tiles stay unanswered and are asked for again when that times out
			droppedMessages.incrementAndGet();
		}
	}

	/** On the decoding thread: one tile's bytes into the cache. */
	private void take(int received, byte[] bytes) {
		FarTile tile;
		try {
			tile = FarTileCodec.decode(bytes);
		} catch (RuntimeException e) {
			badTiles.incrementAndGet();
			return;
		}
		FarTileSink sink = this.sink;
		if (received != epoch || sink == null || !FarProtocol.packs(tile.key()))
			return;
		long packed = FarProtocol.pack(tile.key());
		long stampCap;
		BiFunction<FarTile, long[], FarTile> recolour = this.recolour;
		long[] identities = null;
		synchronized (lock) {
			if (!subscribed.contains(packed) && !unanswered.containsKey(packed)) {
				badTiles.incrementAndGet();
				return;
			}
			unanswered.remove(packed);
			stampCap = worldTime + STAMP_MARGIN;
			if (recolour != null && !materials.isEmpty()) {
				boolean any = false;
				identities = new long[tile.materialCount()];
				for (int i = 0; i < identities.length; i++)
					any |= (identities[i] = materials.get(tile.material(i))) != 0;
				if (!any)
					identities = null;
			}
		}
		if (identities != null)
			try {
				tile = recolour.apply(tile, identities);
				recoloured.incrementAndGet();
			} catch (RuntimeException e) {
				// kept with the server's colours: a block or biome this game does not know
			}
		if (tile.stamp() > stampCap)
			tile = new FarTile(tile.key(), tile.columnStarts(), tile.runs(), tile.palette(), stampCap, tile.kind());
		try {
			sink.accept(tile);
			tilesReceived.incrementAndGet();
		} catch (RuntimeException e) {
			// the cache checks a tile more closely than decoding does, and says no by throwing
			badTiles.incrementAndGet();
		}
	}

	private void onStatus(FarPayloads.Status status) {
		synchronized (lock) {
			if (status.session() != session || mode != Mode.REMOTE)
				return;
			for (int i = 0; i < status.count(); i++) {
				long key = status.keys()[i];
				unanswered.remove(key);
				switch (status.statuses()[i]) {
					case FarProtocol.STATUS_UNCHANGED, FarProtocol.STATUS_NOT_AVAILABLE, FarProtocol.STATUS_WILL_GENERATE -> {
						// still subscribed: the tile comes by itself when the server has it or it changes
					}
					case FarProtocol.STATUS_BUSY -> {
						if (subscribed.remove(key))
							retryLater(key, RETRY_BUSY);
					}
					case FarProtocol.STATUS_REFUSED, FarProtocol.STATUS_PRUNED -> {
						// Usually the player moved between asking and the server looking, or has gone out of the server's reach
						// of a tile it still shows: try again while it is anywhere near. Asking waits until it is within reach.
						if (subscribed.remove(key) && FarProtocol.distance(key, blockX, blockZ) <= 2L * welcome.maxDistance())
							retryLater(key, RETRY_REFUSED);
					}
					default -> subscribed.remove(key);
				}
			}
		}
	}

	// ---- looking in

	/** One line for a debug screen. */
	public String stats() {
		synchronized (lock) {
			return mode + ", " + waiting.size() + " to ask, " + unanswered.size() + " unanswered, " + subscribed.size() + " subscribed, "
				+ retry.size() + " to retry, " + tilesReceived.get() + " tiles and " + bytesReceived.get() / 1024 + " KiB received, "
				+ requestsSent.get() + " requests, " + badTiles.get() + " bad, " + (droppedMessages.get() + assembler.discarded())
				+ " dropped, " + droppedWants.get() + " not asked, " + recoloured.get() + " recoloured";
		}
	}

	/** Tiles this client still means to ask the server for. */
	public int tilesWaiting() {
		synchronized (lock) {
			return waiting.size();
		}
	}

	/** Tiles asked for that have not arrived yet. */
	public int tilesUnanswered() {
		synchronized (lock) {
			return unanswered.size();
		}
	}

	/** For tests: how many keys are waiting, unanswered, subscribed and due to be retried. */
	int[] counts() {
		synchronized (lock) {
			return new int[] { waiting.size(), unanswered.size(), subscribed.size(), retry.size() };
		}
	}
}
