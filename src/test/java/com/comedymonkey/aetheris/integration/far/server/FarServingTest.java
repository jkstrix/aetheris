package com.comedymonkey.aetheris.integration.far.server;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;

import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.far.FarTile;
import com.comedymonkey.aetheris.far.FarTileKey;
import com.comedymonkey.aetheris.far.store.FarTileCodec;
import com.comedymonkey.aetheris.integration.far.net.FarClientLink;
import com.comedymonkey.aetheris.integration.far.net.FarPayloads;
import com.comedymonkey.aetheris.integration.far.net.FarProtocol;
import com.comedymonkey.aetheris.integration.far.net.FarTesting;
import com.comedymonkey.aetheris.integration.far.net.FarTesting.Inbox;
import com.comedymonkey.aetheris.integration.far.net.FarTesting.MapStore;

/**
 * Serving, without a game: what a player may ask for, what they are sent and how fast, what a hostile client can and
 * cannot make the server do, and that players are treated alike. Every message goes through its real encoding.
 */
class FarServingTest {
	private static final UUID WORLD = UUID.randomUUID(), ANN = UUID.randomUUID(), BOB = UUID.randomUUID();

	private final MapStore store = new MapStore();
	private final MapStore netherStore = new MapStore();
	private final FarServing.Dimension overworld = dimension("minecraft:overworld", store, false);
	private final FarServing.Dimension nether = dimension("minecraft:the_nether", netherStore, false);
	private final Inbox ann = new Inbox(), bob = new Inbox();

	/** Reach 1000 blocks, queue 8, 16 subscriptions, 4 in flight, 20 messages a second, generation to level 1, pushes every 10 ticks. */
	private static FarServerLimits limits(int bytesPerSecond, int maxQueue) {
		return new FarServerLimits(true, 1000, bytesPerSecond, maxQueue, 16, 4, 20, true, 1, 8, 4, 10, false, 16, 1 << 20, 0, 0);
	}

	private static FarServing.Dimension dimension(String id, MapStore store, boolean strip) {
		return new FarServing.Dimension(id, new FarServing.Tiles() {
			@Override
			public CompletableFuture<FarTile> request(FarTileKey key) {
				return store.request(key);
			}

			@Override
			public int kind(FarTileKey key) {
				return store.kind(key);
			}
		}, strip, 1 << 20);
	}

	private static FarServing serving(FarServerLimits limits) {
		return new FarServing(limits, WORLD, Runnable::run, Runnable::run);
	}

	private FarServing serving() {
		return serving(limits(10_000_000, 8));
	}

	/** Joins a player at the origin of the overworld and says hello; returns the session they were given. */
	private int enter(FarServing serving, UUID player, Inbox inbox, int helloFlags) {
		serving.join(player, inbox, overworld, 0, 0);
		serving.hello(player, new FarPayloads.Hello(1, 1, helloFlags));
		return inbox.last(FarPayloads.Welcome.class).session();
	}

	private static void request(FarServing serving, UUID player, int session, long... keys) {
		long[] haves = new long[keys.length];
		java.util.Arrays.fill(haves, FarProtocol.HAVE_NOTHING);
		serving.request(player, FarTesting.wire(new FarPayloads.Request(session, keys, haves, keys.length)));
		// what is ready is sent on the tick; a test has none, so it says when
		serving.flush();
	}

	private static long[] row(int level, int firstX, int count) {
		long[] keys = new long[count];
		for (int i = 0; i < count; i++)
			keys[i] = FarProtocol.pack(level, firstX + i, 0);
		return keys;
	}

	private static void ticks(FarServing serving, int count) {
		for (int i = 0; i < count; i++)
			serving.tick();
	}

	// ---- the handshake

	@Test
	void nothingIsServedBeforeHello() {
		FarServing serving = serving();
		store.accept(FarTesting.tile(0, 1, 1, 5));
		serving.join(ANN, ann, overworld, 0, 0);
		request(serving, ANN, 0, FarProtocol.pack(0, 1, 1));
		request(serving, ANN, 1, FarProtocol.pack(0, 1, 1));
		ticks(serving, 20);
		assertTrue(ann.messages.isEmpty());
		assertTrue(store.reads.isEmpty());
		// and somebody who never joined is nobody
		serving.hello(BOB, new FarPayloads.Hello(1, 1, 0));
		request(serving, BOB, 1, FarProtocol.pack(0, 1, 1));
		assertTrue(bob.messages.isEmpty());
	}

	@Test
	void theWelcomeStatesTheVersionTheWorldTheDimensionAndTheLimits() {
		FarServing serving = serving();
		int session = enter(serving, ANN, ann, 0);
		FarPayloads.Welcome welcome = ann.last(FarPayloads.Welcome.class);
		assertEquals(FarProtocol.VERSION, welcome.version());
		assertNotEquals(0, session);
		assertEquals(WORLD, welcome.world());
		assertEquals("minecraft:overworld", welcome.dimension());
		assertEquals(1000, welcome.maxDistance());
		assertEquals(8, welcome.maxQueue());
		assertEquals(16, welcome.maxSubscriptions());
		assertEquals(20, welcome.requestsPerSecond());
		assertTrue(welcome.has(FarProtocol.FLAG_SERVING));
		// no generator has been given, so the server does not claim to generate
		assertFalse(welcome.has(FarProtocol.FLAG_GENERATES));
		assertEquals(-1, welcome.generationLevel());
	}

	@Test
	void aClientThatSpeaksNoCommonVersionIsToldSoAndServedNothing() {
		FarServing serving = serving();
		store.accept(FarTesting.tile(0, 1, 1, 5));
		serving.join(ANN, ann, overworld, 0, 0);
		serving.hello(ANN, new FarPayloads.Hello(FarProtocol.VERSION + 1, FarProtocol.VERSION + 5, 0));
		FarPayloads.Welcome welcome = ann.last(FarPayloads.Welcome.class);
		assertEquals(0, welcome.version());
		assertEquals(0, welcome.session());
		assertFalse(welcome.has(FarProtocol.FLAG_SERVING));
		request(serving, ANN, 0, FarProtocol.pack(0, 1, 1));
		request(serving, ANN, 1, FarProtocol.pack(0, 1, 1));
		assertTrue(store.reads.isEmpty());

		// a newer client that still speaks ours is given ours
		serving.hello(ANN, new FarPayloads.Hello(0, FarProtocol.VERSION + 5, 0));
		assertEquals(FarProtocol.VERSION, ann.last(FarPayloads.Welcome.class).version());
		// and nonsense (oldest above newest) is no version at all
		serving.hello(ANN, new FarPayloads.Hello(5, 1, 0));
		assertEquals(0, ann.last(FarPayloads.Welcome.class).version());
	}

	@Test
	void aServerWithFarTerrainOffOrADimensionNotServedSaysSo() {
		FarServerLimits off = new FarServerLimits(false, 1000, 100_000, 8, 16, 4, 20, true, 1, 8, 4, 10, false, 16, 1 << 20, 0, 0);
		FarServing serving = serving(off);
		assertEquals(0, enter(serving, ANN, ann, 0));
		assertFalse(ann.last(FarPayloads.Welcome.class).has(FarProtocol.FLAG_SERVING));

		FarServing on = serving();
		on.join(BOB, bob, null, 0, 0);
		on.hello(BOB, new FarPayloads.Hello(1, 1, 0));
		assertFalse(bob.last(FarPayloads.Welcome.class).has(FarProtocol.FLAG_SERVING));
		assertEquals(0, bob.last(FarPayloads.Welcome.class).session());
	}

	// ---- serving

	@Test
	void aTileIsReadEncodedAndSentAndTheSecondAskerCostsNoRead() {
		FarServing serving = serving();
		FarTile tile = FarTesting.tile(0, 1, 1, 5);
		store.accept(tile);
		int session = enter(serving, ANN, ann, 0);
		request(serving, ANN, session, FarProtocol.pack(0, 1, 1));
		List<FarTile> received = ann.tiles();
		assertEquals(1, received.size());
		assertEquals(tile.key(), received.get(0).key());
		assertEquals(5, received.get(0).stamp());
		assertEquals(session, ann.last(FarPayloads.Tiles.class).session());
		assertEquals(List.of(tile.key()), store.reads);

		int bobSession = enter(serving, BOB, bob, 0);
		request(serving, BOB, bobSession, FarProtocol.pack(0, 1, 1));
		assertEquals(1, bob.tiles().size());
		assertEquals(1, store.reads.size(), "served from the encoded cache");
	}

	@Test
	void aClientThatHoldsTheTileIsToldUnchangedAndOneThatHoldsAnOlderIsSentIt() {
		FarServing serving = serving();
		FarTile tile = FarTesting.tile(0, 1, 1, 50);
		store.accept(tile);
		int session = enter(serving, ANN, ann, 0);
		long key = FarProtocol.pack(0, 1, 1);
		serving.request(ANN, new FarPayloads.Request(session, new long[] { key }, new long[] { FarProtocol.have(tile) }, 1));
		serving.flush();
		assertEquals(List.of(FarProtocol.STATUS_UNCHANGED), ann.statuses(key));
		assertTrue(ann.tiles().isEmpty());
		// again, now from the cache, with the same answer
		serving.request(ANN, new FarPayloads.Request(session, new long[] { key }, new long[] { FarProtocol.have(tile) }, 1));
		serving.flush();
		assertTrue(ann.tiles().isEmpty());
		assertEquals(1, store.reads.size());
		serving.request(ANN, new FarPayloads.Request(session, new long[] { key }, new long[] { FarProtocol.have(FarTile.KIND_SEEN, 49) }, 1));
		serving.flush();
		assertEquals(1, ann.tiles().size());
	}

	@Test
	void aTileStoredButTooLargeToSendIsAnsweredSoAndNotSent() {
		// (review FAR18, which replaced FS7: the protocol's limit is under the most the codec can produce, so this can happen)
		FarServing serving = serving();
		FarTile huge = incompressible(new FarTileKey(0, 3, 3));
		store.accept(huge);
		int session = enter(serving, ANN, ann, 0);
		long key = FarProtocol.pack(0, 3, 3);
		request(serving, ANN, session, key);
		assertTrue(ann.tiles().isEmpty(), "not sent");
		assertEquals(List.of(FarProtocol.STATUS_TOO_LARGE), ann.statuses(key));
		// a tile of an ordinary size beside it is sent as ever
		store.accept(FarTesting.tile(0, 1, 1, 5));
		request(serving, ANN, session, FarProtocol.pack(0, 1, 1));
		assertEquals(1, ann.tiles().size());
	}

	/**
	 * A tile the codec stores and that is larger, encoded, than the protocol sends: as many materials as it takes, each of
	 * random colours, which deflate cannot shrink.
	 */
	private static FarTile incompressible(FarTileKey key) {
		java.util.Random random = new java.util.Random(18);
		int perColumn = 250;
		int[] starts = new int[FarTile.COLUMNS + 1];
		long[] runs = new long[FarTile.COLUMNS * perColumn];
		long[] palette = new long[runs.length];
		for (int column = 0; column < FarTile.COLUMNS; column++) {
			starts[column] = column * perColumn;
			for (int i = 0; i < perColumn; i++) {
				int at = column * perColumn + i, bottom = 300 - 2 * i;
				runs[at] = FarTile.run(bottom, bottom + 1, at, 15, 0);
				palette[at] = FarTile.material(random.nextInt(), random.nextInt(), 0, 0);
			}
		}
		starts[FarTile.COLUMNS] = runs.length;
		return new FarTile(key, starts, runs, palette, 9, FarTile.KIND_SEEN);
	}

	@Test
	void aLargeTileArrivesWholeHoweverItIsSliced() {
		FarServing serving = serving();
		FarTile big = FarTesting.tile(new FarTileKey(0, 2, 2), 3, FarTile.KIND_SEEN, 30, 5);
		store.accept(big);
		int session = enter(serving, ANN, ann, 0);
		request(serving, ANN, session, FarProtocol.pack(0, 2, 2));
		List<FarTile> received = ann.tiles();
		assertEquals(1, received.size());
		assertEquals(big.runCount(), received.get(0).runCount());
		assertArrayEquals(big.runs(), received.get(0).runs());
	}

	@Test
	void playersWhoWantTheSameTileAtTheSameMomentShareOneReadAndOneEncoding() {
		FarServing serving = serving();
		store.accept(FarTesting.tile(0, 1, 1, 5));
		store.held = new ArrayList<>();
		int annSession = enter(serving, ANN, ann, 0), bobSession = enter(serving, BOB, bob, 0);
		request(serving, ANN, annSession, FarProtocol.pack(0, 1, 1));
		request(serving, BOB, bobSession, FarProtocol.pack(0, 1, 1));
		assertEquals(1, store.held.size());
		store.held.get(0).complete(store.tiles.get(new FarTileKey(0, 1, 1)));
		serving.flush();
		assertEquals(1, ann.tiles().size());
		assertEquals(1, bob.tiles().size());
	}

	@Test
	void smallTilesWaitForTheTickAndGoInOneMessage() {
		FarServing serving = serving();
		for (int i = 0; i < 8; i++)
			store.accept(FarTesting.tile(0, i, 0, 5));
		int session = enter(serving, ANN, ann, 0);
		long[] keys = row(0, 0, 8), haves = new long[8];
		java.util.Arrays.fill(haves, FarProtocol.HAVE_NOTHING);
		serving.request(ANN, new FarPayloads.Request(session, keys, haves, 8));
		assertEquals(8, store.reads.size(), "read at once");
		assertTrue(ann.tiles().isEmpty(), "but a few kilobytes are not worth eight packets");
		serving.tick();
		assertEquals(8, ann.tiles().size());
		assertEquals(1, ann.all(FarPayloads.Tiles.class).size());
	}

	// ---- what a player may ask for

	@Test
	void tilesOutOfReachAndKeysThatAreNotKeysAreRefusedAndCostNothing() {
		FarServing serving = serving();
		int session = enter(serving, ANN, ann, 0);
		long far = FarProtocol.pack(0, 100, 0), wrongLevel = FarProtocol.pack(12, 0, 0), farCoarse = FarProtocol.pack(8, 5, 5);
		long justInside = FarProtocol.pack(0, 62, 0), justOutside = FarProtocol.pack(0, 63, 0);
		request(serving, ANN, session, far, wrongLevel, farCoarse, justInside, justOutside);
		assertEquals(List.of(FarProtocol.STATUS_REFUSED), ann.statuses(far));
		assertEquals(List.of(FarProtocol.STATUS_REFUSED), ann.statuses(wrongLevel));
		assertEquals(List.of(FarProtocol.STATUS_REFUSED), ann.statuses(farCoarse));
		assertEquals(List.of(FarProtocol.STATUS_REFUSED), ann.statuses(justOutside));
		// block 992 is within 1000 of the origin; the tile exists nowhere, which is another matter
		assertEquals(List.of(FarProtocol.STATUS_NOT_AVAILABLE), ann.statuses(justInside));
		assertEquals(List.of(new FarTileKey(0, 62, 0)), store.reads);
		assertEquals(1, serving.counts(ANN)[1]);
	}

	@Test
	void reachIsMeasuredFromWhereTheServerKnowsThePlayerToBe() {
		FarServing serving = serving();
		int session = enter(serving, ANN, ann, 0);
		long key = FarProtocol.pack(0, 300, 0);
		request(serving, ANN, session, key);
		assertEquals(List.of(FarProtocol.STATUS_REFUSED), ann.statuses(key));
		serving.position(ANN, overworld, 4800, 0);
		request(serving, ANN, session, key);
		assertEquals(List.of(FarProtocol.STATUS_REFUSED, FarProtocol.STATUS_NOT_AVAILABLE), ann.statuses(key));
	}

	@Test
	void aRequestForAnotherSessionIsIgnored() {
		FarServing serving = serving();
		store.accept(FarTesting.tile(0, 1, 1, 5));
		int session = enter(serving, ANN, ann, 0);
		request(serving, ANN, session + 1, FarProtocol.pack(0, 1, 1));
		serving.cancel(ANN, new FarPayloads.Cancel(session + 1, new long[0], 0));
		assertTrue(store.reads.isEmpty());
		assertTrue(ann.all(FarPayloads.Status.class).isEmpty());
	}

	@Test
	void aPlayerWhoChangesDimensionLosesTheirSessionAndCanOnlyBeServedTheNewOne() {
		FarServing serving = serving();
		store.accept(FarTesting.tile(0, 1, 1, 5));
		netherStore.accept(FarTesting.tile(0, 1, 1, 77));
		store.held = new ArrayList<>();
		int session = enter(serving, ANN, ann, 0);
		request(serving, ANN, session, FarProtocol.pack(0, 1, 1), FarProtocol.pack(0, 2, 2));
		assertEquals(2, store.held.size());

		serving.position(ANN, nether, 0, 0);
		// the reads begun for the overworld finish, and come to nothing
		for (CompletableFuture<FarTile> read : store.held)
			read.complete(store.tiles.get(new FarTileKey(0, 1, 1)));
		serving.flush();
		assertTrue(ann.tiles().isEmpty());
		assertArrayEquals(new int[] { 0, 0, 0, 0, 0 }, serving.counts(ANN));
		// the old session is dead: there is no way left to name the overworld
		request(serving, ANN, session, FarProtocol.pack(0, 1, 1));
		assertEquals(2, store.reads.size());
		assertTrue(netherStore.reads.isEmpty());

		serving.hello(ANN, new FarPayloads.Hello(1, 1, 0));
		FarPayloads.Welcome welcome = ann.last(FarPayloads.Welcome.class);
		assertEquals("minecraft:the_nether", welcome.dimension());
		assertNotEquals(session, welcome.session());
		request(serving, ANN, welcome.session(), FarProtocol.pack(0, 1, 1));
		assertEquals(77, ann.tiles().get(0).stamp());
	}

	// ---- limits

	@Test
	void theQueueHasAHardCapAndWhatDoesNotFitIsAnsweredBusy() {
		FarServing serving = serving();
		store.held = new ArrayList<>();
		int session = enter(serving, ANN, ann, 0);
		request(serving, ANN, session, row(0, 0, 20));
		assertEquals(12, ann.statusCount(FarProtocol.STATUS_BUSY));
		// eight taken: four being read, four waiting
		assertArrayEquals(new int[] { 4, 8, 0, 0, 4 }, serving.counts(ANN));
		assertEquals(4, store.held.size());
		// asking again for those still waiting changes nothing
		request(serving, ANN, session, row(0, 4, 4));
		assertArrayEquals(new int[] { 4, 8, 0, 0, 4 }, serving.counts(ANN));

		for (CompletableFuture<FarTile> read : List.copyOf(store.held))
			read.complete(null);
		assertEquals(8, store.held.size(), "the next four were started as the first four finished");
	}

	@Test
	void subscriptionsHaveACeiling() {
		FarServing serving = serving();
		int session = enter(serving, ANN, ann, 0);
		request(serving, ANN, session, row(0, 0, 8));
		request(serving, ANN, session, row(0, 8, 8));
		assertEquals(16, serving.counts(ANN)[1]);
		assertEquals(0, ann.statusCount(FarProtocol.STATUS_BUSY));
		request(serving, ANN, session, row(0, 16, 3));
		assertEquals(3, ann.statusCount(FarProtocol.STATUS_BUSY));
		assertEquals(16, serving.counts(ANN)[1]);
		// one of those already subscribed may still be asked for again
		request(serving, ANN, session, FarProtocol.pack(0, 3, 0));
		assertEquals(3, ann.statusCount(FarProtocol.STATUS_BUSY));
	}

	@Test
	void aThousandKeysFromNowhereAllocateNothingAndGetOneAnswer() {
		FarServing serving = serving();
		int session = enter(serving, ANN, ann, 0);
		long[] keys = new long[FarProtocol.MAX_KEYS];
		for (int i = 0; i < keys.length; i++)
			keys[i] = FarProtocol.pack(i % 16, 100_000 + i, -100_000 - i);
		request(serving, ANN, session, keys);
		assertEquals(1, ann.all(FarPayloads.Status.class).size());
		assertEquals(FarProtocol.MAX_KEYS, ann.statusCount(FarProtocol.STATUS_REFUSED));
		assertArrayEquals(new int[] { 0, 0, 0, 0, 0 }, serving.counts(ANN));
		assertTrue(store.reads.isEmpty());
	}

	@Test
	void aFloodOfMessagesIsReadOnlyAtTheAllowedRate() {
		FarServing serving = serving();
		int session = enter(serving, ANN, ann, 0);
		long far = FarProtocol.pack(0, 5000, 0);
		for (int i = 0; i < 100; i++)
			request(serving, ANN, session, far);
		// twenty a second, and the hello was one of them
		assertEquals(19, ann.statusCount(FarProtocol.STATUS_REFUSED));
		ticks(serving, 20);
		for (int i = 0; i < 100; i++)
			request(serving, ANN, session, far);
		assertEquals(39, ann.statusCount(FarProtocol.STATUS_REFUSED));
		assertTrue(serving.stats().contains("161 dropped as flood"), serving.stats());
		// hellos are counted the same, so a client cannot spin sessions either
		int welcomes = ann.all(FarPayloads.Welcome.class).size();
		for (int i = 0; i < 100; i++)
			serving.hello(ANN, new FarPayloads.Hello(1, 1, 0));
		assertEquals(welcomes, ann.all(FarPayloads.Welcome.class).size());
	}

	@Test
	void whatIsSentKeepsToTheBandwidthLimit() {
		List<FarTile> tiles = new ArrayList<>();
		long total = 0;
		for (int i = 0; i < 16; i++) {
			FarTile tile = FarTesting.tile(new FarTileKey(0, i, 0), 1, FarTile.KIND_SEEN, 8, i);
			tiles.add(tile);
			store.accept(tile);
			total += FarTileCodec.encode(tile).length;
		}
		// a rate at which the lot takes about four seconds, whatever size the codec makes a tile
		int rate = (int) Math.max(1000, total / 4);
		FarServing serving = serving(limits(rate, 32));
		int session = enter(serving, ANN, ann, 0);
		request(serving, ANN, session, row(0, 0, 16));
		// at most one message over, because the last one sent may straddle the limit
		assertTrue(ann.bytes() <= rate + FarProtocol.MAX_BODY, ann.bytes() + " bytes at once, rate " + rate);
		int elapsed = 0;
		while (ann.tiles().size() < 16 && elapsed < 400) {
			serving.tick();
			elapsed++;
			long allowed = rate + (long) elapsed * (rate / 20) + FarProtocol.MAX_BODY;
			assertTrue(ann.bytes() <= allowed, ann.bytes() + " bytes after " + elapsed + " ticks, allowed " + allowed);
		}
		assertEquals(16, ann.tiles().size(), "all arrived in the end");
		if (total > rate + 2L * FarProtocol.MAX_BODY)
			assertTrue(elapsed >= 20, "took " + elapsed + " ticks for " + total + " bytes at " + rate + " a second");
	}

	/**
	 * Review FS3: with a limit over all players, what all of them are sent together keeps to it, however generous each
	 * one's own allowance, and they share it rather than the first taking it all.
	 */
	@Test
	void whatAllPlayersAreSentTogetherKeepsToTheLimitOverAllAndIsShared() {
		long total = 0;
		for (int i = 0; i < 16; i++) {
			FarTile tile = FarTesting.tile(new FarTileKey(0, i, 0), 1, FarTile.KIND_SEEN, 8, i);
			store.accept(tile);
			total += FarTileCodec.encode(tile).length;
		}
		// over all players, a rate at which both players' copies of the lot take about four seconds
		int rate = (int) Math.max(1000, 2 * total / 4);
		FarServerLimits generous = new FarServerLimits(true, 1000, 10_000_000, 32, 16, 4, 20, true, 1, 8, 4, 10, false, 16, 1 << 20, rate, 0);
		FarServing serving = serving(generous);
		int annSession = enter(serving, ANN, ann, 0);
		int bobSession = enter(serving, BOB, bob, 0);
		request(serving, ANN, annSession, row(0, 0, 16));
		request(serving, BOB, bobSession, row(0, 0, 16));
		int elapsed = 0;
		while ((ann.tiles().size() < 16 || bob.tiles().size() < 16) && elapsed < 400) {
			serving.tick();
			elapsed++;
			long both = ann.bytes() + bob.bytes(), allowed = rate + (long) elapsed * (rate / 20) + 2L * FarProtocol.MAX_BODY;
			assertTrue(both <= allowed, both + " bytes after " + elapsed + " ticks, allowed " + allowed);
			if (elapsed == 20)
				// shared in turn: neither is more than a message or two ahead of the other
				assertTrue(Math.abs(ann.bytes() - bob.bytes()) <= 2L * FarProtocol.MAX_BODY, ann.bytes() + " and " + bob.bytes());
		}
		assertEquals(16, ann.tiles().size(), "all arrived in the end");
		assertEquals(16, bob.tiles().size());
		if (2 * total > rate + 4L * FarProtocol.MAX_BODY)
			assertTrue(elapsed >= 20, "took " + elapsed + " ticks for " + 2 * total + " bytes at " + rate + " a second");
	}

	/**
	 * Review FS4: limits reloaded while the server runs. What a client was told in its welcome has changed, so each player
	 * in a session is welcomed again, with a new session that tells the new figures; the old session's messages are then
	 * those of a session that is over.
	 */
	@Test
	void reloadedLimitsThatClientsWereToldWelcomeEachPlayerAgain() {
		FarServing serving = serving();
		int session = enter(serving, ANN, ann, FarProtocol.HELLO_WANTS_GENERATION);
		serving.join(BOB, bob, overworld, 0, 0);
		request(serving, ANN, session, FarProtocol.pack(0, 1, 1));
		assertEquals(1, serving.counts(ANN)[1]);
		FarServerLimits smaller = new FarServerLimits(true, 500, 200_000, 8, 16, 4, 20, true, 1, 8, 4, 10, false, 16, 1 << 20, 0, 0);
		serving.limits(smaller);
		FarPayloads.Welcome again = ann.last(FarPayloads.Welcome.class);
		assertEquals(2, ann.all(FarPayloads.Welcome.class).size());
		assertNotEquals(session, again.session());
		assertEquals(500, again.maxDistance());
		assertEquals(200_000, again.bytesPerSecond());
		assertTrue(again.has(FarProtocol.FLAG_SERVING));
		assertEquals(0, serving.counts(ANN)[1], "the old session's subscriptions went with it");
		assertTrue(bob.all(FarPayloads.Welcome.class).isEmpty(), "a player who never said hello is not welcomed");
		// the new reach holds at once
		long between = FarProtocol.pack(0, 40, 0);
		request(serving, ANN, again.session(), between);
		assertEquals(List.of(FarProtocol.STATUS_REFUSED), ann.statuses(between));
		// and the old session's requests are ignored
		request(serving, ANN, session, FarProtocol.pack(0, 2, 2));
		assertEquals(0, serving.counts(ANN)[1]);
	}

	@Test
	void reloadedLimitsThatClientsWereNotToldKeepTheSession() {
		FarServing serving = serving();
		int session = enter(serving, ANN, ann, 0);
		request(serving, ANN, session, FarProtocol.pack(0, 1, 1));
		FarServerLimits before = limits(10_000_000, 8);
		FarServerLimits slowerPushes = new FarServerLimits(true, 1000, 10_000_000, 8, 16, 2, 20, true, 1, 8, 4, 80, false, 16, 1 << 20, 0, 0);
		assertTrue(FarServing.sameAsTold(before, slowerPushes));
		serving.limits(slowerPushes);
		assertEquals(1, ann.all(FarPayloads.Welcome.class).size());
		assertEquals(1, serving.counts(ANN)[1], "still subscribed");
	}

	/** What cannot change under a running server keeps what it started with: on or off, the underground, the cache. */
	@Test
	void reloadingKeepsWhatWasSetUpAtTheStart() {
		FarServerLimits started = FarServerLimits.DEFAULTS;
		FarServerLimits read = new FarServerLimits(false, 4000, 100_000, 64, 512, 2, 10, false, 0, 32, 8, 100, true, 64, 1 << 10, 5_000_000, 32);
		FarServerLimits live = started.reloaded(read);
		assertEquals(started.enabled(), live.enabled());
		assertEquals(started.sendUnderground(), live.sendUnderground());
		assertEquals(started.undergroundDepth(), live.undergroundDepth());
		assertEquals(started.cacheBytes(), live.cacheBytes());
		assertEquals(new FarServerLimits(started.enabled(), 4000, 100_000, 64, 512, 2, 10, false, 0, 32, 8, 100, started.sendUnderground(),
			started.undergroundDepth(), started.cacheBytes(), 5_000_000, 32), live);
	}

	/**
	 * Review FS1: a client that asked is told what the palette entries of its tiles stand for, ahead of the first tile
	 * that has each, once a session, and only for entries the server knows; one that did not ask is told nothing.
	 */
	@Test
	void aClientThatAskedIsToldWhatPaletteEntriesStandForAheadOfTheTiles() {
		FarServing serving = serving();
		FarTile sample = FarTesting.tile(0, 0, 0, 1);
		// the server knows three of the four entries the made-up tiles have
		java.util.Map<Long, Long> known = java.util.Map.of(sample.material(0), 11L, sample.material(1), 12L, sample.material(2), 13L);
		serving.identities(entry -> known.getOrDefault(entry, 0L));
		for (int i = 0; i < 3; i++)
			store.accept(FarTesting.tile(new FarTileKey(0, i, 0), 1, FarTile.KIND_SEEN, 2, i));
		int session = enter(serving, ANN, ann, FarProtocol.HELLO_TAKES_MATERIALS);
		int bobSession = enter(serving, BOB, bob, 0);
		request(serving, ANN, session, FarProtocol.pack(0, 0, 0), FarProtocol.pack(0, 1, 0));
		request(serving, BOB, bobSession, FarProtocol.pack(0, 0, 0));

		List<FarPayloads.Materials> told = ann.all(FarPayloads.Materials.class);
		assertEquals(1, told.size(), "one message for both tiles");
		assertEquals(session, told.get(0).session());
		java.util.Map<Long, Long> pairs = new java.util.HashMap<>();
		for (int i = 0; i < told.get(0).count(); i++)
			pairs.put(told.get(0).entries()[i], told.get(0).identities()[i]);
		assertEquals(known, pairs, "each known entry once; the unknown one left out");
		int materialsAt = ann.messages.indexOf(told.get(0)), tilesAt = ann.messages.indexOf(ann.all(FarPayloads.Tiles.class).get(0));
		assertTrue(materialsAt < tilesAt, "ahead of the tiles");
		assertTrue(bob.all(FarPayloads.Materials.class).isEmpty(), "not asked for");
		assertEquals(1, bob.tiles().size());

		// told once a session: a third tile with the same entries brings nothing more
		request(serving, ANN, session, FarProtocol.pack(0, 2, 0));
		assertEquals(1, ann.all(FarPayloads.Materials.class).size());
		assertEquals(3, ann.tiles().size());
		// a new session starts again
		serving.hello(ANN, new FarPayloads.Hello(1, 1, FarProtocol.HELLO_TAKES_MATERIALS));
		int again = ann.last(FarPayloads.Welcome.class).session();
		request(serving, ANN, again, FarProtocol.pack(0, 2, 0));
		assertEquals(2, ann.all(FarPayloads.Materials.class).size());
		assertEquals(again, ann.last(FarPayloads.Materials.class).session());
	}

	@Test
	void answersThatSendNoTileAreChargedSoTheyCannotBeUsedToWorkTheServerForNothing() {
		FarServing serving = serving(limits(4000, 8));
		for (int i = 0; i < 8; i++)
			store.accept(FarTesting.tile(0, i, 0, 5));
		int session = enter(serving, ANN, ann, 0);
		long[] keys = row(0, 0, 8), haves = new long[8];
		java.util.Arrays.fill(haves, FarProtocol.have(FarTile.KIND_SEEN, Long.MAX_VALUE >>> 8));
		serving.request(ANN, new FarPayloads.Request(session, keys, haves, 8));
		serving.flush();
		// 4000 bytes of allowance buy four answers at 1024 each; the rest wait for the allowance to come back
		assertEquals(4, store.reads.size());
		assertEquals(4, ann.statusCount(FarProtocol.STATUS_UNCHANGED));
		ticks(serving, 40);
		assertEquals(8, ann.statusCount(FarProtocol.STATUS_UNCHANGED));
	}

	// ---- fairness

	@Test
	void playersTakeTurnsHoweverMuchEachHasAsked() {
		ArrayDeque<Runnable> pump = new ArrayDeque<>();
		Executor later = pump::add;
		FarServing serving = new FarServing(limits(10_000_000, 8), WORLD, later, Runnable::run);
		for (int i = 0; i < 20; i++) {
			store.accept(FarTesting.tile(0, i, 0, 5));
		}
		int annSession = enter(serving, ANN, ann, 0), bobSession = enter(serving, BOB, bob, 0);
		// Ann asks first and asks for four times as much
		request(serving, ANN, annSession, row(0, 0, 8));
		request(serving, BOB, bobSession, row(0, 10, 2));
		assertTrue(store.reads.isEmpty(), "nothing is read on the thread that brought the request");
		while (!pump.isEmpty())
			pump.poll().run();
		assertEquals(10, store.reads.size());
		// Bob's two are among the first four reads, not after Ann's eight
		List<FarTileKey> firstFour = store.reads.subList(0, 4);
		assertTrue(firstFour.contains(new FarTileKey(0, 10, 0)) && firstFour.contains(new FarTileKey(0, 11, 0)), firstFour.toString());
		assertEquals(8, ann.tiles().size());
		assertEquals(2, bob.tiles().size());
	}

	@Test
	void twoPlayersWithFullQueuesAreReadForAlternately() {
		ArrayDeque<Runnable> pump = new ArrayDeque<>();
		FarServing serving = new FarServing(limits(10_000_000, 8), WORLD, pump::add, Runnable::run);
		for (int i = 0; i < 20; i++)
			store.accept(FarTesting.tile(0, i, 0, 5));
		int annSession = enter(serving, ANN, ann, 0), bobSession = enter(serving, BOB, bob, 0);
		request(serving, ANN, annSession, row(0, 0, 8));
		request(serving, BOB, bobSession, row(0, 10, 8));
		while (!pump.isEmpty())
			pump.poll().run();
		assertEquals(16, store.reads.size());
		for (int pair = 0; pair < 8; pair++) {
			boolean firstIsAnns = store.reads.get(pair * 2).x() < 10, secondIsAnns = store.reads.get(pair * 2 + 1).x() < 10;
			assertNotEquals(firstIsAnns, secondIsAnns, "reads " + store.reads);
		}
	}

	// ---- changes, cancelling, leaving

	@Test
	void changesToSubscribedTilesArePushedOnceAnIntervalHoweverOftenTheyChange() {
		FarServing serving = serving();
		int session = enter(serving, ANN, ann, 0);
		FarTileKey key = new FarTileKey(0, 1, 1);
		request(serving, ANN, session, FarProtocol.pack(key));
		assertEquals(List.of(FarProtocol.STATUS_NOT_AVAILABLE), ann.statuses(FarProtocol.pack(key)));

		for (int stamp = 1; stamp <= 5; stamp++) {
			store.accept(FarTesting.tile(0, 1, 1, stamp));
			serving.changed(overworld, key);
		}
		// a tile nobody subscribed to changes too
		store.accept(FarTesting.tile(0, 9, 9, 1));
		serving.changed(overworld, new FarTileKey(0, 9, 9));
		ticks(serving, 9);
		assertTrue(ann.tiles().isEmpty(), "held back until the interval is up");
		ticks(serving, 1);
		assertEquals(1, ann.tiles().size());
		assertEquals(5, ann.tiles().get(0).stamp());

		// changes in the next interval make one more push, of the newest
		store.accept(FarTesting.tile(0, 1, 1, 6));
		serving.changed(overworld, key);
		store.accept(FarTesting.tile(0, 1, 1, 7));
		serving.changed(overworld, key);
		ticks(serving, 10);
		assertEquals(2, ann.tiles().size());
		assertEquals(7, ann.tiles().get(1).stamp());
	}

	@Test
	void aChangeDoesNotLeaveStaleBytesInTheCache() {
		FarServing serving = serving();
		store.accept(FarTesting.tile(0, 1, 1, 1));
		int session = enter(serving, ANN, ann, 0);
		request(serving, ANN, session, FarProtocol.pack(0, 1, 1));
		store.accept(FarTesting.tile(0, 1, 1, 2));
		serving.changed(overworld, new FarTileKey(0, 1, 1));
		int bobSession = enter(serving, BOB, bob, 0);
		request(serving, BOB, bobSession, FarProtocol.pack(0, 1, 1));
		assertEquals(2, bob.tiles().get(0).stamp());
	}

	@Test
	void walkingAwayEndsASubscription() {
		FarServing serving = serving();
		int session = enter(serving, ANN, ann, 0);
		FarTileKey key = new FarTileKey(0, 1, 1);
		request(serving, ANN, session, FarProtocol.pack(key));
		assertEquals(1, serving.counts(ANN)[1]);
		serving.position(ANN, overworld, 50_000, 0);
		ticks(serving, 20);
		assertEquals(0, serving.counts(ANN)[1]);
		store.accept(FarTesting.tile(0, 1, 1, 9));
		serving.changed(overworld, key);
		ticks(serving, 20);
		assertTrue(ann.tiles().isEmpty());
	}

	/**
	 * Review FS6: a client that asked to be told hears of each subscription dropped because the player went out of reach,
	 * so that it can ask again when it comes back; one that did not ask is sent nothing it would not understand.
	 */
	@Test
	void aPrunedSubscriptionIsToldToAClientThatAskedToBeTold() {
		FarServing serving = serving();
		int annSession = enter(serving, ANN, ann, FarProtocol.HELLO_KNOWS_PRUNED);
		int bobSession = enter(serving, BOB, bob, 0);
		long near = FarProtocol.pack(0, 1, 1), far = FarProtocol.pack(0, 60, 0);
		request(serving, ANN, annSession, near, far);
		request(serving, BOB, bobSession, near, far);
		ann.clear();
		bob.clear();
		// a little over a thousand blocks plus the slack away from the near tile; the far one, at 960 to 975, is still in reach
		serving.position(ANN, overworld, 1100, 0);
		serving.position(BOB, overworld, 1100, 0);
		ticks(serving, 20);
		assertEquals(List.of(FarProtocol.STATUS_PRUNED), ann.statuses(near));
		assertEquals(List.of(), ann.statuses(far));
		assertEquals(1, serving.counts(ANN)[1]);
		assertEquals(0, bob.statusCount(FarProtocol.STATUS_PRUNED));
		assertEquals(1, serving.counts(BOB)[1], "dropped all the same");
		// told once: it is no longer subscribed, so there is nothing to drop again
		ticks(serving, 40);
		assertEquals(1, ann.statusCount(FarProtocol.STATUS_PRUNED));
	}

	@Test
	void cancellingDropsWhatIsQueuedAndSubscribed() {
		FarServing serving = serving();
		store.held = new ArrayList<>();
		int session = enter(serving, ANN, ann, 0);
		request(serving, ANN, session, row(0, 0, 6));
		assertArrayEquals(new int[] { 2, 6, 0, 0, 4 }, serving.counts(ANN));
		serving.cancel(ANN, FarTesting.wire(new FarPayloads.Cancel(session, new long[] { FarProtocol.pack(0, 5, 0), FarProtocol.pack(0, 0, 0) }, 2)));
		assertArrayEquals(new int[] { 1, 4, 0, 0, 4 }, serving.counts(ANN));
		serving.cancel(ANN, FarTesting.wire(new FarPayloads.Cancel(session, new long[0], 0)));
		assertArrayEquals(new int[] { 0, 0, 0, 0, 4 }, serving.counts(ANN));
		assertEquals(4, store.held.size(), "what was cancelled while waiting is never read");
	}

	@Test
	void aPlayerWhoLeavesIsForgottenAndReadsUnderWayForThemComeToNothing() {
		FarServing serving = serving();
		store.accept(FarTesting.tile(0, 1, 1, 5));
		store.held = new ArrayList<>();
		int session = enter(serving, ANN, ann, 0);
		request(serving, ANN, session, FarProtocol.pack(0, 1, 1));
		serving.leave(ANN);
		ann.clear();
		store.held.get(0).complete(store.tiles.get(new FarTileKey(0, 1, 1)));
		ticks(serving, 20);
		assertTrue(ann.messages.isEmpty());
		assertNull(serving.counts(ANN));
		request(serving, ANN, session, FarProtocol.pack(0, 1, 1));
		assertTrue(ann.messages.isEmpty());
	}

	@Test
	void aStoreThatFailsCostsThePlayerAnAnswerNotTheServerItsPump() {
		FarServing serving = serving();
		store.held = new ArrayList<>();
		int session = enter(serving, ANN, ann, 0);
		request(serving, ANN, session, FarProtocol.pack(0, 1, 1));
		store.held.get(0).completeExceptionally(new IllegalStateException("disk"));
		serving.flush();
		assertEquals(List.of(FarProtocol.STATUS_NOT_AVAILABLE), ann.statuses(FarProtocol.pack(0, 1, 1)));
		store.held = null;
		store.accept(FarTesting.tile(0, 2, 2, 5));
		request(serving, ANN, session, FarProtocol.pack(0, 2, 2));
		assertEquals(1, ann.tiles().size());
	}

	// ---- underground

	@Test
	void undergroundRunsAreTakenOutOfWhatIsSentWhereTheDimensionSaysSo() {
		FarServing serving = serving();
		FarTile tile = FarTesting.tile(new FarTileKey(0, 1, 1), 5, FarTile.KIND_SEEN, 5, 3);
		store.accept(tile);
		FarServing.Dimension stripped = dimension("minecraft:overworld", store, true);
		serving.join(ANN, ann, stripped, 0, 0);
		serving.hello(ANN, new FarPayloads.Hello(1, 1, 0));
		assertTrue(ann.last(FarPayloads.Welcome.class).has(FarProtocol.FLAG_STRIPS_UNDERGROUND));
		request(serving, ANN, ann.last(FarPayloads.Welcome.class).session(), FarProtocol.pack(0, 1, 1));
		FarTile sent = ann.tiles().get(0);
		assertEquals(FarTile.COLUMNS, sent.runCount(), "one run a column: the surface");
		assertTrue(sent.materialCount() <= 2, "the materials only the caves used are gone");

		// the same store through a dimension that sends everything
		int session = enter(serving, BOB, bob, 0);
		assertFalse(bob.last(FarPayloads.Welcome.class).has(FarProtocol.FLAG_STRIPS_UNDERGROUND));
		request(serving, BOB, session, FarProtocol.pack(0, 1, 1));
		assertEquals(FarTile.COLUMNS * 6, bob.tiles().get(0).runCount());
	}

	// ---- generation

	/** A generator that takes what it is given and finishes nothing until the test says so. */
	private static final class FakeGenerator implements FarServing.Generator {
		final List<FarTileKey> asked = new ArrayList<>();
		int done;
		boolean full;

		@Override
		public boolean request(FarServing.Dimension dimension, int chunkX, int chunkZ) {
			if (full)
				return false;
			asked.add(new FarTileKey(0, chunkX, chunkZ));
			return true;
		}

		@Override
		public int pending() {
			return asked.size() - done;
		}
	}

	@Test
	void aMissingTileQueuesItsMissingChunksForGenerationWithinLimits() {
		FarServing serving = serving();
		FakeGenerator generator = new FakeGenerator();
		serving.generator(generator);
		int session = enter(serving, ANN, ann, FarProtocol.HELLO_WANTS_GENERATION);
		FarPayloads.Welcome welcome = ann.last(FarPayloads.Welcome.class);
		assertTrue(welcome.has(FarProtocol.FLAG_GENERATES));
		assertEquals(1, welcome.generationLevel());

		// a level-1 tile covers four chunks; one of them is already there
		store.accept(FarTesting.tile(0, 0, 0, 1));
		long first = FarProtocol.pack(1, 0, 0);
		request(serving, ANN, session, first);
		assertEquals(List.of(FarProtocol.STATUS_WILL_GENERATE), ann.statuses(first));
		assertEquals(3, serving.counts(ANN)[2]);
		assertTrue(generator.asked.isEmpty(), "the generator is only fed from the server's tick");
		serving.tick();
		assertEquals(List.of(new FarTileKey(0, 1, 0), new FarTileKey(0, 0, 1), new FarTileKey(0, 1, 1)), generator.asked);

		// two more tiles fill the player's queue of eight chunks; a third gets nothing in and is told to come back
		long second = FarProtocol.pack(1, 1, 0), third = FarProtocol.pack(1, 2, 0), fourth = FarProtocol.pack(1, 3, 0);
		request(serving, ANN, session, second, third, fourth);
		assertEquals(List.of(FarProtocol.STATUS_WILL_GENERATE), ann.statuses(second));
		assertEquals(List.of(FarProtocol.STATUS_WILL_GENERATE), ann.statuses(third));
		assertEquals(List.of(FarProtocol.STATUS_BUSY), ann.statuses(fourth));
		assertEquals(8, serving.counts(ANN)[2]);
		assertEquals(3, serving.counts(ANN)[1], "busy is not subscribed");

		// four at a time over the whole server: three are out, so one more goes
		serving.tick();
		assertEquals(4, generator.asked.size());
		generator.done = 4;
		serving.tick();
		assertEquals(8, generator.asked.size());

		// the generated tile arrives through the store and is pushed like any change
		store.accept(FarTesting.tile(1, 0, 0, 3));
		serving.changed(overworld, new FarTileKey(1, 0, 0));
		ticks(serving, 10);
		assertEquals(1, ann.tiles().size());
		assertEquals(new FarTileKey(1, 0, 0), ann.tiles().get(0).key());
	}

	/**
	 * Review FS8: a rough tile (the rough pass's guess) counted as held, so a player who asked for its ground had it sent
	 * and never made real. Now it is sent as it is, and the chunks known only roughly are queued to be made real, while a
	 * chunk that is generated or seen is not made again.
	 */
	@Test
	void aRoughTileIsSentAndItsGroundQueuedToBeMadeReal() {
		FarServing serving = serving();
		FakeGenerator generator = new FakeGenerator();
		serving.generator(generator);
		int session = enter(serving, ANN, ann, FarProtocol.HELLO_WANTS_GENERATION);
		store.accept(FarTesting.tile(new FarTileKey(1, 0, 0), 1, FarTile.KIND_ROUGH, 0, 1));
		store.accept(FarTesting.tile(new FarTileKey(0, 0, 0), 1, FarTile.KIND_ROUGH, 0, 2));
		store.accept(FarTesting.tile(new FarTileKey(0, 1, 0), 1, FarTile.KIND_GENERATED, 0, 3));
		store.accept(FarTesting.tile(new FarTileKey(0, 0, 1), 1, FarTile.KIND_SEEN, 0, 4));
		long key = FarProtocol.pack(1, 0, 0);
		request(serving, ANN, session, key);
		assertEquals(1, ann.tiles().size(), "the rough tile is sent: it is better than nothing");
		assertEquals(List.of(), ann.statuses(key));
		assertEquals(2, serving.counts(ANN)[2], "the rough chunk and the missing one; not the generated or the seen one");
		serving.tick();
		assertEquals(List.of(new FarTileKey(0, 0, 0), new FarTileKey(0, 1, 1)), generator.asked);

		// what is fed to the generator is looked at again then: a chunk made real meanwhile is not asked for
		long other = FarProtocol.pack(0, 5, 5);
		store.accept(FarTesting.tile(new FarTileKey(0, 5, 5), 1, FarTile.KIND_ROUGH, 0, 5));
		generator.full = true;
		request(serving, ANN, session, other);
		serving.tick();
		store.accept(FarTesting.tile(new FarTileKey(0, 5, 5), 2, FarTile.KIND_GENERATED, 0, 6));
		generator.full = false;
		serving.tick();
		assertEquals(2, generator.asked.size());

		// a client that did not ask for generation is sent the rough tile and nothing is made for it
		int bobSession = enter(serving, BOB, bob, 0);
		request(serving, BOB, bobSession, key);
		assertEquals(1, bob.tiles().size());
		assertEquals(0, serving.counts(BOB)[2]);
	}

	@Test
	void generationIsNotStartedForCoarseTilesOrForClientsThatDidNotAskOrWhenSwitchedOff() {
		FarServing serving = serving();
		FakeGenerator generator = new FakeGenerator();
		serving.generator(generator);
		int session = enter(serving, ANN, ann, FarProtocol.HELLO_WANTS_GENERATION);
		long coarse = FarProtocol.pack(2, 0, 0);
		request(serving, ANN, session, coarse);
		assertEquals(List.of(FarProtocol.STATUS_NOT_AVAILABLE), ann.statuses(coarse));

		int bobSession = enter(serving, BOB, bob, 0);
		request(serving, BOB, bobSession, FarProtocol.pack(0, 1, 1));
		assertEquals(List.of(FarProtocol.STATUS_NOT_AVAILABLE), bob.statuses(FarProtocol.pack(0, 1, 1)));
		ticks(serving, 5);
		assertTrue(generator.asked.isEmpty());

		FarServerLimits noGeneration = new FarServerLimits(true, 1000, 100_000, 8, 16, 4, 20, false, 1, 8, 4, 10, false, 16, 1 << 20, 0, 0);
		FarServing off = serving(noGeneration);
		off.generator(generator);
		Inbox inbox = new Inbox();
		int offSession = enter(off, ANN, inbox, FarProtocol.HELLO_WANTS_GENERATION);
		assertFalse(inbox.last(FarPayloads.Welcome.class).has(FarProtocol.FLAG_GENERATES));
		request(off, ANN, offSession, FarProtocol.pack(0, 1, 1));
		assertEquals(List.of(FarProtocol.STATUS_NOT_AVAILABLE), inbox.statuses(FarProtocol.pack(0, 1, 1)));
	}

	/**
	 * Review FS5: a player the server does not let generate (the permission node, or the operator level the config names)
	 * is told it does not generate and queues nothing; one who loses it mid-session loses what was waiting with it, and
	 * one who is given it has it from their next hello.
	 */
	@Test
	void onlyPlayersWhoMayGenerateHaveTerrainGenerated() {
		FarServing serving = serving();
		FakeGenerator generator = new FakeGenerator();
		serving.generator(generator);
		serving.join(ANN, ann, overworld, 0, 0);
		serving.mayGenerate(ANN, false);
		serving.hello(ANN, new FarPayloads.Hello(1, 1, FarProtocol.HELLO_WANTS_GENERATION));
		FarPayloads.Welcome welcome = ann.last(FarPayloads.Welcome.class);
		assertFalse(welcome.has(FarProtocol.FLAG_GENERATES));
		assertEquals(-1, welcome.generationLevel());
		long key = FarProtocol.pack(0, 1, 1);
		request(serving, ANN, welcome.session(), key);
		assertEquals(List.of(FarProtocol.STATUS_NOT_AVAILABLE), ann.statuses(key));
		assertEquals(0, serving.counts(ANN)[2]);

		// given it: from the next hello
		serving.mayGenerate(ANN, true);
		serving.hello(ANN, new FarPayloads.Hello(1, 1, FarProtocol.HELLO_WANTS_GENERATION));
		welcome = ann.last(FarPayloads.Welcome.class);
		assertTrue(welcome.has(FarProtocol.FLAG_GENERATES));
		request(serving, ANN, welcome.session(), FarProtocol.pack(1, 4, 4));
		assertEquals(4, serving.counts(ANN)[2]);

		// taken away mid-session: what was waiting goes, and nothing more is queued
		serving.mayGenerate(ANN, false);
		assertEquals(0, serving.counts(ANN)[2]);
		request(serving, ANN, welcome.session(), FarProtocol.pack(1, 8, 8));
		assertEquals(0, serving.counts(ANN)[2]);
		serving.tick();
		assertTrue(generator.asked.isEmpty());
	}

	/** Reach 1000 blocks, generation in flight 4 over the server, and a walk of this radius round each player. */
	private static FarServerLimits walking(int radius) {
		return new FarServerLimits(true, 1000, 10_000_000, 8, 16, 4, 20, true, 1, 8, 4, 10, false, 16, 1 << 20, 0, radius);
	}

	/**
	 * Review FS2: round a player whose client asked for generation, the server walks outward, nearest chunks first, and
	 * has the ground nobody has visited made, as singleplayer's frontier does: far terrain then reaches beyond where
	 * anyone has been, coarse tiles included, without each fine tile being asked for. Chunks generated or seen are
	 * passed over, rough ones made real.
	 */
	@Test
	void theGroundRoundAPlayerWhoAskedIsMadeNearestFirst() {
		FarServing serving = serving(walking(2));
		FakeGenerator generator = new FakeGenerator();
		serving.generator(generator);
		store.accept(FarTesting.tile(new FarTileKey(0, 0, 0), 1, FarTile.KIND_SEEN, 0, 1));
		store.accept(FarTesting.tile(new FarTileKey(0, 1, 0), 1, FarTile.KIND_ROUGH, 0, 2));
		serving.join(ANN, ann, overworld, 8, 8);
		serving.hello(ANN, new FarPayloads.Hello(1, 1, FarProtocol.HELLO_WANTS_GENERATION));
		serving.tick();
		// four at a time over the server: the nearest four of the twelve chunks round (0, 0) not seen already
		assertEquals(4, generator.asked.size());
		assertFalse(generator.asked.contains(new FarTileKey(0, 0, 0)), "seen: passed over");
		assertTrue(generator.asked.contains(new FarTileKey(0, 1, 0)), "rough: made real");
		for (FarTileKey chunk : generator.asked)
			assertEquals(1, Math.abs(chunk.x()) + Math.abs(chunk.z()), "nearest first: " + chunk);
		generator.done = generator.asked.size();
		serving.tick();
		generator.done = generator.asked.size();
		serving.tick();
		generator.done = generator.asked.size();
		serving.tick();
		assertEquals(12, generator.asked.size(), "every chunk within the radius but the seen one, once");
		assertEquals(12, generator.asked.stream().distinct().count());
		for (FarTileKey chunk : generator.asked)
			assertTrue(chunk.x() * chunk.x() + chunk.z() * chunk.z() <= 4, "within the radius: " + chunk);
	}

	@Test
	void theWalkTakesTurnsBetweenPlayersStartsAgainWhenTheyMoveAndWaitsForAFullGenerator() {
		FarServing serving = serving(walking(2));
		FakeGenerator generator = new FakeGenerator();
		serving.generator(generator);
		serving.join(ANN, ann, overworld, 8, 8);
		serving.hello(ANN, new FarPayloads.Hello(1, 1, FarProtocol.HELLO_WANTS_GENERATION));
		serving.join(BOB, bob, overworld, 16 * 100 + 8, 8);
		serving.hello(BOB, new FarPayloads.Hello(1, 1, FarProtocol.HELLO_WANTS_GENERATION));
		serving.tick();
		assertEquals(2, generator.asked.stream().filter(chunk -> chunk.x() < 50).count(), "two each");
		assertEquals(2, generator.asked.stream().filter(chunk -> chunk.x() >= 50).count());

		// a full generator is offered the same chunk next time, and nothing is skipped
		generator.done = generator.asked.size();
		generator.full = true;
		serving.tick();
		generator.full = false;
		serving.tick();
		assertEquals(8, generator.asked.size());
		assertEquals(8, generator.asked.stream().distinct().count());

		// Ann moves far: her walk starts again round where she is now
		generator.done = generator.asked.size();
		serving.position(ANN, overworld, -16 * 50 + 8, 8);
		serving.tick();
		assertTrue(generator.asked.subList(8, generator.asked.size()).stream().anyMatch(chunk -> chunk.x() == -50 && chunk.z() == 0),
			"the chunk she is in, first of her new walk: " + generator.asked);
	}

	@Test
	void noWalkForPlayersWhoDidNotAskOrMayNotOrWithNoRadius() {
		FarServing serving = serving(walking(2));
		FakeGenerator generator = new FakeGenerator();
		serving.generator(generator);
		serving.join(ANN, ann, overworld, 8, 8);
		serving.hello(ANN, new FarPayloads.Hello(1, 1, 0));
		serving.tick();
		assertTrue(generator.asked.isEmpty(), "did not ask");

		FarServing none = serving(walking(0));
		none.generator(generator);
		none.join(ANN, new Inbox(), overworld, 8, 8);
		none.hello(ANN, new FarPayloads.Hello(1, 1, FarProtocol.HELLO_WANTS_GENERATION));
		none.tick();
		assertTrue(generator.asked.isEmpty(), "no radius");
	}

	/**
	 * FS9, the owner's decision of 2026-12-02: the server makes no ground round players unless its owner sets a radius
	 * (the default is none), and an operator generates an area instead: every chunk round a centre out to a radius not
	 * generated or seen already, nearest first, within the generator's limits, with generation for players switched off,
	 * and says so when it is done.
	 */
	@Test
	void anOperatorGeneratesAnAreaNearestFirstWithGenerationForPlayersOffAndTheDefaultWalksNobody() {
		assertEquals(0, FarServerLimits.DEFAULTS.generationRadius(), "no ground made round players unless the owner says");
		FarServing serving = serving(new FarServerLimits(true, 1000, 10_000_000, 8, 16, 4, 20, false, 1, 8, 4, 10, false, 16, 1 << 20, 0, 0));
		FakeGenerator generator = new FakeGenerator();
		serving.generator(generator);
		store.accept(FarTesting.tile(new FarTileKey(0, 10, 10), 1, FarTile.KIND_SEEN, 0, 1));
		List<String> told = new ArrayList<>();
		assertEquals(13, serving.generate(overworld, 10, 10, 2, told::add), "the chunks within two of the centre");
		assertEquals(1, serving.generationJobs().size());
		serving.tick();
		assertEquals(4, generator.asked.size(), "four at a time over the server");
		assertFalse(generator.asked.contains(new FarTileKey(0, 10, 10)), "seen: passed over");
		for (FarTileKey chunk : generator.asked)
			assertEquals(1, Math.abs(chunk.x() - 10) + Math.abs(chunk.z() - 10), "nearest first: " + chunk);
		for (int i = 0; i < 4; i++) {
			generator.done = generator.asked.size();
			serving.tick();
		}
		assertEquals(12, generator.asked.size(), "every chunk but the seen one, once");
		assertEquals(12, generator.asked.stream().distinct().count());
		assertTrue(serving.generationJobs().isEmpty(), "done");
		assertEquals(1, told.size());
		assertTrue(told.get(0).startsWith("Far terrain generation done"), told.get(0));

		// given up part way: nothing more is sent
		serving.generate(overworld, 100, 100, 3, told::add);
		generator.done = generator.asked.size();
		serving.tick();
		int sent = generator.asked.size();
		assertEquals(1, serving.stopGeneration());
		generator.done = generator.asked.size();
		serving.tick();
		assertEquals(sent, generator.asked.size());
	}

	@Test
	void theGeneratorIsSharedBetweenPlayersInTurnAndAFullOneIsOfferedTheChunkAgain() {
		FarServing serving = serving();
		FakeGenerator generator = new FakeGenerator();
		serving.generator(generator);
		int annSession = enter(serving, ANN, ann, FarProtocol.HELLO_WANTS_GENERATION);
		int bobSession = enter(serving, BOB, bob, FarProtocol.HELLO_WANTS_GENERATION);
		request(serving, ANN, annSession, FarProtocol.pack(1, 0, 0));
		request(serving, BOB, bobSession, FarProtocol.pack(1, 10, 0));
		generator.full = true;
		serving.tick();
		assertTrue(generator.asked.isEmpty());
		assertEquals(4, serving.counts(ANN)[2]);
		assertEquals(4, serving.counts(BOB)[2]);
		generator.full = false;
		serving.tick();
		// room for four: two of each player's, not four of one
		assertEquals(4, generator.asked.size());
		assertEquals(2, generator.asked.stream().filter(chunk -> chunk.x() < 10).count());
		assertEquals(2, serving.counts(ANN)[2]);
		assertEquals(2, serving.counts(BOB)[2]);

		// cancelling the tile takes its chunks out of the queue
		serving.cancel(ANN, new FarPayloads.Cancel(annSession, new long[] { FarProtocol.pack(1, 0, 0) }, 1));
		assertEquals(0, serving.counts(ANN)[2]);
		assertEquals(2, serving.counts(BOB)[2]);
	}

	// ---- both ends together

	@Test
	void aClientAndAServerSpeakToEachOther() throws Exception {
		FarServing serving = serving();
		store.accept(FarTesting.tile(0, 1, 1, 5));
		MapStore cache = new MapStore();
		FarClientLink link = new FarClientLink(Runnable::run);
		Inbox toClient = new Inbox();
		serving.join(ANN, message -> {
			toClient.accept(message);
			link.receive(toClient.messages.get(toClient.messages.size() - 1));
		}, overworld, 0, 0);
		serving.hello(ANN, FarTesting.wire(new FarPayloads.Hello(FarProtocol.OLDEST_VERSION, FarProtocol.VERSION, 0)));
		FarPayloads.Welcome welcome = toClient.last(FarPayloads.Welcome.class);
		link.attachRemote(cache, cache, null, welcome, message -> {
			if (message instanceof FarPayloads.Request request)
				serving.request(ANN, FarTesting.wire(request));
			else if (message instanceof FarPayloads.Cancel cancel)
				serving.cancel(ANN, FarTesting.wire(cancel));
			serving.flush();
		});

		FarTileKey key = new FarTileKey(0, 1, 1), missing = new FarTileKey(0, 2, 2);
		assertNull(link.request(key).get());
		assertNull(link.request(missing).get());
		link.tick(0, 0, 0);
		link.tick(0, 0, 0);
		assertEquals(5, cache.tiles.get(key).stamp());
		assertEquals(5, link.request(key).get().stamp());

		// the world changes on the server; the client hears without asking
		store.accept(FarTesting.tile(0, 1, 1, 6));
		serving.changed(overworld, key);
		store.accept(FarTesting.tile(0, 2, 2, 1));
		serving.changed(overworld, missing);
		ticks(serving, 10);
		assertEquals(6, cache.tiles.get(key).stamp());
		assertEquals(1, cache.tiles.get(missing).stamp());

		// the client lets one go; its changes stop coming
		link.release(key);
		for (int i = 0; i < 20; i++)
			link.tick(0, 0, 0);
		store.accept(FarTesting.tile(0, 1, 1, 7));
		serving.changed(overworld, key);
		ticks(serving, 10);
		assertEquals(6, cache.tiles.get(key).stamp());
	}
}
