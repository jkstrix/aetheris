package com.comedymonkey.aetheris.integration.far.net;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.RejectedExecutionException;

import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.far.FarTile;
import com.comedymonkey.aetheris.far.FarTileKey;
import com.comedymonkey.aetheris.far.store.FarTileCodec;
import com.comedymonkey.aetheris.integration.far.net.FarTesting.Inbox;
import com.comedymonkey.aetheris.integration.far.net.FarTesting.MapStore;

/** The client's requester, against a made-up server: what it asks, in what order, and what it does with the answers. */
class FarClientLinkTest {
	private static final int SESSION = 7;

	private final MapStore cache = new MapStore();
	private final Inbox toServer = new Inbox();
	private final FarClientLink link = new FarClientLink(Runnable::run);

	private static FarPayloads.Welcome welcome(int maxQueue, int maxSubscriptions) {
		return new FarPayloads.Welcome(1, SESSION, UUID.randomUUID(), "minecraft:overworld", 1000, maxQueue, maxSubscriptions, 20, 512_000, 2,
			FarProtocol.FLAG_SERVING);
	}

	private void remote(int maxQueue, int maxSubscriptions) {
		link.attachRemote(cache, cache, null, welcome(maxQueue, maxSubscriptions), toServer);
	}

	private static final long TICK_TIME = 1000;

	private void ticks(int count) {
		for (int i = 0; i < count; i++)
			link.tick(0, 0, TICK_TIME);
	}

	private static FarPayloads.Tiles tiles(int session, FarTile... tiles) {
		byte[][] bytes = new byte[tiles.length][];
		for (int i = 0; i < tiles.length; i++)
			bytes[i] = FarTileCodec.encode(tiles[i]);
		return new FarPayloads.Tiles(session, bytes, tiles.length);
	}

	@Test
	void withNothingAttachedRequestsAnswerNull() throws Exception {
		assertEquals(FarClientLink.Mode.NONE, link.mode());
		assertNull(link.request(new FarTileKey(0, 0, 0)).get());
		link.sink().accept(FarTesting.tile(0, 0, 0, 1));
		link.tick(0, 0, TICK_TIME);
		assertTrue(toServer.messages.isEmpty());
	}

	@Test
	void asksTheServerNearestFirstAndOnlyForWhatItHasRoomFor() {
		remote(4, 100);
		// asked in an order that is not by distance
		int[] xs = { 30, 2, 50, 1, 20, 3 };
		for (int x : xs)
			link.request(new FarTileKey(0, x, 0));
		ticks(2);
		FarPayloads.Request request = toServer.last(FarPayloads.Request.class);
		assertNotNull(request);
		assertEquals(SESSION, request.session());
		assertArrayEquals(new long[] { FarProtocol.pack(0, 1, 0), FarProtocol.pack(0, 2, 0), FarProtocol.pack(0, 3, 0), FarProtocol.pack(0, 20, 0) },
			request.keys());
		// the server's queue is full by its own account: nothing more until something is answered
		ticks(10);
		assertEquals(1, toServer.all(FarPayloads.Request.class).size());
		assertArrayEquals(new int[] { 2, 4, 4, 0 }, link.counts());

		link.receive(tiles(SESSION, FarTesting.tile(0, 1, 0, 5), FarTesting.tile(0, 2, 0, 5)));
		ticks(2);
		assertEquals(2, toServer.all(FarPayloads.Request.class).size());
		assertArrayEquals(new long[] { FarProtocol.pack(0, 30, 0), FarProtocol.pack(0, 50, 0) }, toServer.last(FarPayloads.Request.class).keys());
	}

	@Test
	void saysWhatTheCacheAlreadyHolds() {
		FarTile held = FarTesting.tile(0, 4, 4, 900);
		cache.accept(held);
		remote(16, 100);
		link.request(held.key());
		link.request(new FarTileKey(0, 5, 5));
		ticks(2);
		FarPayloads.Request request = toServer.last(FarPayloads.Request.class);
		assertArrayEquals(new long[] { FarProtocol.have(held), FarProtocol.HAVE_NOTHING }, request.haves());
	}

	@Test
	void whatTheServerSendsGoesIntoTheCacheAndIsAnnounced() throws Exception {
		remote(16, 100);
		List<FarTileKey> announced = new ArrayList<>();
		link.onChanged(announced::add);
		FarTileKey key = new FarTileKey(0, 1, 1);
		assertNull(link.request(key).get());
		ticks(2);
		FarTile sent = FarTesting.tile(0, 1, 1, 10);
		link.receive(FarTesting.wire(tiles(SESSION, sent)));
		assertEquals(List.of(key), announced);
		assertEquals(10, link.request(key).get().stamp());
		// subscribed now: asking again sends nothing more, the server will push changes by itself
		ticks(4);
		assertEquals(1, toServer.all(FarPayloads.Request.class).size());

		// a pushed change, never asked for, is taken too
		link.receive(tiles(SESSION, FarTesting.tile(0, 1, 1, 11)));
		assertEquals(11, cache.tiles.get(key).stamp());
	}

	@Test
	void aSlicedTileIsPutTogether() {
		remote(16, 100);
		FarTile big = FarTesting.tile(new FarTileKey(0, 2, 2), 3, FarTile.KIND_SEEN, 40, 99);
		link.request(big.key());
		ticks(2);
		byte[] bytes = FarTileCodec.encode(big);
		// sliced by hand, so that this holds however small the codec makes the tile
		int half = bytes.length / 2;
		link.receive(new FarPayloads.Part(SESSION, 1, bytes.length, 0, bytes, 0, half));
		assertNull(cache.tiles.get(big.key()));
		link.receive(new FarPayloads.Part(SESSION, 1, bytes.length, half, bytes, half, bytes.length - half));
		assertEquals(big.runCount(), cache.tiles.get(big.key()).runCount());
	}

	@Test
	void messagesOfAnotherSessionAndBrokenTilesAreIgnored() {
		remote(16, 100);
		link.receive(tiles(SESSION + 1, FarTesting.tile(0, 1, 1, 10)));
		assertTrue(cache.tiles.isEmpty());
		link.receive(new FarPayloads.Tiles(SESSION, new byte[][] { { 1, 2, 3 }, new byte[0], new byte[500] }, 3));
		assertTrue(cache.tiles.isEmpty());
		assertTrue(link.stats().contains("3 bad"), link.stats());
		// and a good one after them is still taken once it has been asked for
		link.request(new FarTileKey(0, 1, 1));
		ticks(2);
		link.receive(tiles(SESSION, FarTesting.tile(0, 1, 1, 10)));
		assertEquals(1, cache.tiles.size());
	}

	@Test
	void busyIsAskedAgainLaterAndRefusedLeavesTheSubscription() {
		remote(16, 100);
		long busy = FarProtocol.pack(0, 1, 0), unchanged = FarProtocol.pack(0, 2, 0), refused = FarProtocol.pack(0, 3, 0);
		for (long key : new long[] { busy, unchanged, refused })
			link.request(FarProtocol.unpack(key));
		ticks(2);
		assertArrayEquals(new int[] { 0, 3, 3, 0 }, link.counts());
		link.receive(new FarPayloads.Status(SESSION, new long[] { busy, unchanged, refused },
			new byte[] { FarProtocol.STATUS_BUSY, FarProtocol.STATUS_UNCHANGED, FarProtocol.STATUS_REFUSED }, 3));
		// answered: one stays subscribed, two are to be tried again
		assertArrayEquals(new int[] { 0, 0, 1, 2 }, link.counts());
		ticks(60);
		assertEquals(2, toServer.all(FarPayloads.Request.class).size());
		assertArrayEquals(new long[] { busy }, toServer.last(FarPayloads.Request.class).keys());
		ticks(200);
		assertArrayEquals(new long[] { refused }, toServer.last(FarPayloads.Request.class).keys());
	}

	/**
	 * Review FS6: a subscription the server says it has dropped, because the player went out of its reach, is no longer
	 * counted as one, and is asked for again later, once the player is within reach of it.
	 */
	@Test
	void aPrunedSubscriptionIsAskedForAgainWhenBackInReach() {
		remote(16, 100);
		long key = FarProtocol.pack(0, 10, 0);
		link.request(FarProtocol.unpack(key));
		ticks(2);
		assertArrayEquals(new int[] { 0, 1, 1, 0 }, link.counts());
		link.receive(FarTesting.wire(new FarPayloads.Status(SESSION, new long[] { key }, new byte[] { FarProtocol.STATUS_PRUNED }, 1)));
		assertArrayEquals(new int[] { 0, 0, 0, 1 }, link.counts(), "not subscribed, and to be asked again");
		// the player is out of reach (1500 blocks from it): it waits to be asked, and is not asked
		for (int i = 0; i < 300; i++)
			link.tick(1660, 0, TICK_TIME);
		assertEquals(1, toServer.all(FarPayloads.Request.class).size());
		assertArrayEquals(new int[] { 1, 0, 0, 0 }, link.counts());
		// back in reach: asked again
		ticks(2);
		assertEquals(2, toServer.all(FarPayloads.Request.class).size());
		assertArrayEquals(new long[] { key }, toServer.last(FarPayloads.Request.class).keys());
	}

	/**
	 * Review FS1: what the server says its palette entries stand for is used to colour its tiles again as they arrive,
	 * before they go into the cache; entries it said nothing of are 0, and a tile with none known is left as it came.
	 */
	@Test
	void tilesAreColouredAgainFromWhatTheServerSaysTheirEntriesStandFor() throws Exception {
		remote(16, 100);
		List<long[]> asked = new ArrayList<>();
		long brighter = FarTile.material(0xFFFFFF, 0xFFFFFF, 0, 0);
		link.recolourWith((tile, identities) -> {
			asked.add(identities);
			long[] palette = new long[tile.materialCount()];
			for (int i = 0; i < palette.length; i++)
				palette[i] = identities[i] != 0 ? brighter : tile.material(i);
			return new FarTile(tile.key(), tile.columnStarts(), tile.runs(), palette, tile.stamp(), tile.kind());
		});
		FarTileKey plain = new FarTileKey(0, 1, 1), coloured = new FarTileKey(0, 2, 2);
		link.request(plain);
		link.request(coloured);
		ticks(2);
		FarTile first = FarTesting.tile(0, 1, 1, 10);
		link.receive(FarTesting.wire(tiles(SESSION, first)));
		assertTrue(asked.isEmpty(), "nothing said of the entries yet: left as it came");
		assertEquals(first.material(0), link.request(plain).get().material(0));

		FarTile second = FarTesting.tile(0, 2, 2, 10);
		link.receive(FarTesting.wire(new FarPayloads.Materials(SESSION, new long[] { second.material(1) }, new long[] { 77 }, 1)));
		// another session's word is not taken
		link.receive(FarTesting.wire(new FarPayloads.Materials(SESSION + 1, new long[] { second.material(0) }, new long[] { 78 }, 1)));
		link.receive(FarTesting.wire(tiles(SESSION, second)));
		assertEquals(1, asked.size());
		assertArrayEquals(new long[] { 0, 77, 0, 0 }, asked.get(0));
		FarTile stored = link.request(coloured).get();
		assertEquals(second.material(0), stored.material(0));
		assertEquals(brighter, stored.material(1));

		// a new session forgets what the old one said
		link.rewelcome(new FarPayloads.Welcome(1, SESSION + 2, UUID.randomUUID(), "minecraft:overworld", 1000, 16, 100, 20, 512_000, 2,
			FarProtocol.FLAG_SERVING));
		ticks(20);
		link.receive(FarTesting.wire(tiles(SESSION + 2, FarTesting.tile(0, 2, 2, 20))));
		assertEquals(1, asked.size());
	}

	@Test
	void aNewSessionFromTheServerAsksForEverythingAgain() {
		remote(16, 100);
		link.request(new FarTileKey(0, 1, 0));
		link.request(new FarTileKey(0, 2, 0));
		ticks(2);
		link.receive(tiles(SESSION, FarTesting.tile(0, 1, 0, 5)));
		assertArrayEquals(new int[] { 0, 1, 2, 0 }, link.counts());

		FarPayloads.Welcome again = new FarPayloads.Welcome(1, SESSION + 1, UUID.randomUUID(), "minecraft:overworld", 1000, 16, 100, 20, 512_000, 2,
			FarProtocol.FLAG_SERVING);
		link.rewelcome(again);
		assertArrayEquals(new int[] { 0, 0, 0, 2 }, link.counts());
		ticks(40);
		FarPayloads.Request request = toServer.last(FarPayloads.Request.class);
		assertEquals(SESSION + 1, request.session());
		assertEquals(2, request.count());
		// the one the cache holds is asked for with what it holds, so the server need not send it again
		assertEquals(FarProtocol.have(FarTile.KIND_SEEN, 5), request.haves()[0]);
		assertEquals(FarProtocol.HAVE_NOTHING, request.haves()[1]);
		// and tiles of the old session are no longer taken
		link.receive(tiles(SESSION, FarTesting.tile(0, 2, 0, 9)));
		assertNull(cache.tiles.get(new FarTileKey(0, 2, 0)));
	}

	@Test
	void anUnansweredRequestIsMadeAgain() {
		remote(16, 100);
		link.request(new FarTileKey(0, 1, 0));
		ticks(2);
		assertEquals(1, toServer.all(FarPayloads.Request.class).size());
		ticks(700);
		assertEquals(2, toServer.all(FarPayloads.Request.class).size());
	}

	@Test
	void tilesOutOfTheServersReachAreNotAskedForAndSubscriptionsLeftBehindAreCancelled() {
		remote(16, 100);
		link.request(new FarTileKey(0, 200, 0));
		link.request(new FarTileKey(0, 10, 0));
		ticks(2);
		assertArrayEquals(new long[] { FarProtocol.pack(0, 10, 0) }, toServer.last(FarPayloads.Request.class).keys());

		// the player walks five thousand blocks away
		for (int i = 0; i < 20; i++)
			link.tick(5000, 0, TICK_TIME);
		FarPayloads.Cancel cancel = toServer.last(FarPayloads.Cancel.class);
		assertNotNull(cancel);
		assertArrayEquals(new long[] { FarProtocol.pack(0, 10, 0) }, cancel.keys());
		assertEquals(0, link.counts()[2]);
	}

	@Test
	void releasingATileCancelsItsSubscription() {
		remote(16, 100);
		FarTileKey key = new FarTileKey(1, 1, 1);
		link.request(key);
		ticks(2);
		link.release(key);
		ticks(20);
		assertArrayEquals(new long[] { FarProtocol.pack(key) }, toServer.last(FarPayloads.Cancel.class).keys());
	}

	@Test
	void theFurthestSubscriptionsAreLetGoWhenNearlyFull() {
		remote(64, 16);
		for (int x = 0; x < 16; x++)
			link.request(new FarTileKey(0, x, 0));
		ticks(2);
		assertEquals(16, link.counts()[2]);
		ticks(20);
		// down to three quarters, and it is the far end that went
		assertEquals(12, link.counts()[2]);
		long[] cancelled = toServer.last(FarPayloads.Cancel.class).keys();
		assertEquals(4, cancelled.length);
		for (long key : cancelled)
			assertTrue(FarProtocol.x(key) >= 12, "cancelled " + FarProtocol.x(key));
	}

	@Test
	void whatIsWaitingToBeAskedIsBounded() {
		remote(1, 100_000);
		for (int i = 0; i < FarClientLink.MAX_WAITING + 500; i++)
			link.request(new FarTileKey(0, i % 60, i / 60));
		assertEquals(FarClientLink.MAX_WAITING, link.counts()[0]);
	}

	@Test
	void detachingForgetsEverythingAndTellsTheRenderer() throws Exception {
		int[] switched = { 0 }, closed = { 0 };
		link.onSwitched(() -> switched[0]++);
		link.attachRemote(cache, cache, () -> closed[0]++, welcome(16, 100), toServer);
		assertEquals(1, switched[0]);
		link.request(new FarTileKey(0, 1, 0));
		ticks(2);
		link.detach();
		assertEquals(2, switched[0]);
		assertEquals(1, closed[0]);
		assertEquals(FarClientLink.Mode.NONE, link.mode());
		assertArrayEquals(new int[] { 0, 0, 0, 0 }, link.counts());
		// a tile that arrives late for the old session is dropped
		link.receive(tiles(SESSION, FarTesting.tile(0, 1, 0, 10)));
		assertTrue(cache.tiles.isEmpty());
		assertNull(link.request(new FarTileKey(0, 1, 0)).get());
	}

	@Test
	void withoutAServerTheCacheIsFilledByCaptureAndNothingIsSent() throws Exception {
		link.attachLocal(cache, cache, null);
		assertEquals(FarClientLink.Mode.LOCAL, link.mode());
		List<FarTileKey> announced = new ArrayList<>();
		link.onChanged(announced::add);
		FarTile captured = FarTesting.tile(0, 3, 3, 1);
		link.sink().accept(captured);
		assertEquals(List.of(captured.key()), announced);
		assertEquals(captured, link.request(captured.key()).get());
		ticks(40);
		assertTrue(toServer.messages.isEmpty());
	}

	@Test
	void theSharedStoreIsReadDirectlyAndNotWrittenByTheClient() throws Exception {
		FarTile held = FarTesting.tile(0, 3, 3, 1);
		cache.accept(held);
		link.attachShared(cache);
		assertEquals(held, link.request(held.key()).get());
		link.sink().accept(FarTesting.tile(0, 9, 9, 1));
		assertEquals(1, cache.tiles.size());
		ticks(40);
		assertTrue(toServer.messages.isEmpty());
	}

	/** A tile read from the store is handed through what gives stored tiles the colours in use now; the store keeps its own. */
	@Test
	void tilesReadAreGivenTheColoursInUseNow() throws Exception {
		FarTile held = FarTesting.tile(0, 3, 3, 1);
		cache.accept(held);
		link.attachLocal(cache, cache, null);
		long[] palette = held.palette().clone();
		palette[0] = FarTile.material(0x123456, 0x654321, 0, 0);
		FarTile recoloured = new FarTile(held.key(), held.columnStarts(), held.runs(), palette, held.stamp(), held.kind());
		link.recolourStoredWith(tile -> tile == held ? recoloured : tile);
		assertEquals(recoloured, link.request(held.key()).get());
		assertEquals(held, cache.tiles.get(held.key()), "the store keeps the tile as it was stored");
		assertNull(link.request(new FarTileKey(0, 50, 50)).get(), "no tile is still no tile");
	}

	@Test
	void unsolicitedTilesAreNotStored() {
		remote(16, 100);
		link.receive(tiles(SESSION, FarTesting.tile(0, 99, 99, 5)));
		assertTrue(cache.tiles.isEmpty());
		assertTrue(link.stats().contains("1 bad"), link.stats());
	}

	@Test
	void stampsFarInTheFutureAreHeldDown() throws Exception {
		remote(16, 100);
		FarTileKey key = new FarTileKey(0, 1, 1);
		link.request(key);
		ticks(2);
		long pinned = TICK_TIME + FarClientLink.STAMP_MARGIN + 99_999;
		link.receive(tiles(SESSION, FarTesting.tile(0, 1, 1, pinned)));
		assertEquals(TICK_TIME + FarClientLink.STAMP_MARGIN, link.request(key).get().stamp());
	}

	@Test
	void whenDecodingIsBehindTilesAreDroppedNotQueuedWithoutBound() {
		FarClientLink behind = new FarClientLink(work -> {
			throw new RejectedExecutionException();
		});
		behind.attachRemote(cache, cache, null, welcome(16, 100), toServer);
		behind.receive(tiles(SESSION, FarTesting.tile(0, 1, 1, 10)));
		assertTrue(cache.tiles.isEmpty());
		assertTrue(behind.stats().contains("1 dropped"), behind.stats());
	}
}
