package com.comedymonkey.aetheris.integration.far.server;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;

/**
 * What the server captures when, without a game: a stand-in for it says which chunks are loaded (a chunk is its
 * number here) and records each capture.
 */
class ServerCapturePendingTest {
	private static final long A = ChunkPos.asLong(1, 2), B = ChunkPos.asLong(3, 4);

	/** The game as the helper sees it. */
	private static class Game implements ServerCapturePending.Captures<Long> {
		final Set<Long> loaded = new HashSet<>();
		final List<Long> captured = new ArrayList<>();
		boolean refuse;

		@Override
		public Long loaded(ResourceKey<Level> dimension, long chunk) {
			return loaded.contains(chunk) ? chunk : null;
		}

		@Override
		public boolean capture(ResourceKey<Level> dimension, long chunk, Long chunkLoaded, boolean onlyIfMissing) {
			if (refuse)
				return false;
			assertEquals(chunk, (long) chunkLoaded, "captured from the chunk the game handed over");
			captured.add(chunk);
			return true;
		}

		@Override
		public boolean saturated() {
			return refuse;
		}
	}

	private static void ticks(ServerCapturePending<Long> pending, Game game, int ticks) {
		for (int i = 0; i < ticks; i++)
			pending.tick(game);
	}

	@Test
	void refusedChunksAreRememberedPerDimension() {
		ServerCapturePending<Long> pending = new ServerCapturePending<>();
		pending.mark(Level.OVERWORLD, A);
		pending.mark(Level.NETHER, B);
		assertEquals(2, pending.size());
		pending.clear();
		assertEquals(0, pending.size());
	}

	/** Review FG5: a chunk saved again and again while it changes is captured once, when it has gone quiet. */
	@Test
	void aChunkSavedManyTimesIsCapturedOnceWhenItHasGoneQuiet() {
		ServerCapturePending<Long> pending = new ServerCapturePending<>();
		Game game = new Game();
		game.loaded.add(A);
		// saved every ten seconds, as the game does with a chunk that keeps changing, for a minute
		for (int save = 0; save < 6; save++) {
			pending.saved(Level.OVERWORLD, A);
			ticks(pending, game, 200);
			assertEquals(List.of(), game.captured, "not while it is still being saved");
		}
		ticks(pending, game, ServerCapturePending.QUIET_TICKS);
		assertEquals(List.of(A), game.captured, "once, after the quiet period");
		ticks(pending, game, ServerCapturePending.LONGEST_TICKS);
		assertEquals(List.of(A), game.captured, "and not again");
	}

	@Test
	void aChunkThatNeverGoesQuietIsCapturedAfterTheLongestWait() {
		ServerCapturePending<Long> pending = new ServerCapturePending<>();
		Game game = new Game();
		game.loaded.add(A);
		int ticks = 0;
		while (game.captured.isEmpty() && ticks < 2 * ServerCapturePending.LONGEST_TICKS) {
			pending.saved(Level.OVERWORLD, A);
			ticks(pending, game, 200);
			ticks += 200;
		}
		assertEquals(List.of(A), game.captured);
		assertEquals(ServerCapturePending.LONGEST_TICKS, ticks, 200, "captured at the longest wait, not put off for ever");
	}

	/** A chunk unloaded while it waits is captured from the chunk being let go of, so the wait never loses a change. */
	@Test
	void aWaitingChunkThatUnloadsIsCapturedThereAndThen() {
		ServerCapturePending<Long> pending = new ServerCapturePending<>();
		Game game = new Game();
		pending.saved(Level.OVERWORLD, A);
		ticks(pending, game, 20);
		pending.unloaded(game, Level.OVERWORLD, A, A);
		assertEquals(List.of(A), game.captured);
		assertEquals(0, pending.size());
		// a chunk that was not waiting is not captured as it unloads: nothing changed since it was last captured
		pending.unloaded(game, Level.OVERWORLD, B, B);
		assertEquals(List.of(A), game.captured);
	}

	@Test
	void anUnloadedChunkWhoseCaptureIsRefusedIsOfferedAgain() {
		ServerCapturePending<Long> pending = new ServerCapturePending<>();
		Game game = new Game();
		pending.saved(Level.OVERWORLD, A);
		game.refuse = true;
		pending.unloaded(game, Level.OVERWORLD, A, A);
		ticks(pending, game, 5);
		assertEquals(List.of(), game.captured);
		assertEquals(1, pending.size(), "kept, with the chunk itself, though the game has let it go");
		game.refuse = false;
		ticks(pending, game, 1);
		assertEquals(List.of(A), game.captured);
		assertEquals(0, pending.size());
	}

	/** Before the workers stop, everything waiting is captured, however recently it was saved. */
	@Test
	void flushingCapturesWhatHasNotGoneQuietYet() {
		ServerCapturePending<Long> pending = new ServerCapturePending<>();
		Game game = new Game();
		game.loaded.add(A);
		game.loaded.add(B);
		pending.saved(Level.OVERWORLD, A);
		pending.mark(Level.NETHER, B);
		pending.flush(game);
		assertEquals(Set.of(A, B), new HashSet<>(game.captured));
		assertEquals(0, pending.size());
	}

	/** A refused capture is offered again on the next tick, not after a quiet period. */
	@Test
	void aRefusedCaptureIsOfferedAgainAtOnce() {
		ServerCapturePending<Long> pending = new ServerCapturePending<>();
		Game game = new Game();
		game.loaded.add(A);
		game.refuse = true;
		pending.offer(game, Level.OVERWORLD, A, A, true);
		assertEquals(1, pending.size());
		game.refuse = false;
		ticks(pending, game, 1);
		assertEquals(List.of(A), game.captured);
	}

	/** A waiting chunk the game has unloaded without this hearing of it is dropped: there is nothing left to capture. */
	@Test
	void aWaitingChunkNoLongerLoadedIsDropped() {
		ServerCapturePending<Long> pending = new ServerCapturePending<>();
		Game game = new Game();
		pending.saved(Level.OVERWORLD, A);
		ticks(pending, game, ServerCapturePending.QUIET_TICKS + 1);
		assertEquals(List.of(), game.captured);
		assertEquals(0, pending.size());
	}

	/**
	 * Open item FG1: after a resource reload every chunk round a player is marked (FarServer.recaptureLoaded); those
	 * loaded are captured again in full, a few a tick, whether or not the store holds them, and the rest are dropped.
	 */
	@Test
	void chunksMarkedAfterAReloadAreCapturedAgainInFullIfLoadedAndDroppedOtherwise() {
		ServerCapturePending<Long> pending = new ServerCapturePending<>();
		List<Boolean> onlyIfMissing = new ArrayList<>();
		Game game = new Game() {
			@Override
			public boolean capture(ResourceKey<Level> dimension, long chunk, Long chunkLoaded, boolean whenMissing) {
				onlyIfMissing.add(whenMissing);
				return super.capture(dimension, chunk, chunkLoaded, whenMissing);
			}
		};
		Set<Long> loaded = new HashSet<>();
		for (int z = -4; z <= 4; z++)
			for (int x = -4; x <= 4; x++) {
				pending.mark(Level.OVERWORLD, ChunkPos.asLong(x, z));
				if (Math.abs(x) <= 2 && Math.abs(z) <= 2)
					loaded.add(ChunkPos.asLong(x, z));
			}
		game.loaded.addAll(loaded);
		ticks(pending, game, 1);
		org.junit.jupiter.api.Assertions.assertTrue(game.captured.size() <= 6, "a few a tick: " + game.captured.size());
		ticks(pending, game, 100);
		assertEquals(loaded, new HashSet<>(game.captured), "every loaded chunk once, none of the others");
		assertEquals(loaded.size(), game.captured.size());
		assertEquals(0, pending.size());
		assertEquals(List.of(false), onlyIfMissing.stream().distinct().toList(), "captured again whether or not the store holds a tile");
	}

	/**
	 * The game says a chunk is being unloaded and then saves it: that save is of a chunk already gone, and is not kept
	 * waiting (a pregeneration lets go of a chunk after every one it makes).
	 */
	@Test
	void theSaveThatFollowsAnUnloadIsNotWaitedOn() {
		ServerCapturePending<Long> pending = new ServerCapturePending<>();
		Game game = new Game();
		for (int i = 0; i < 1000; i++) {
			long chunk = ChunkPos.asLong(i, 0);
			pending.unloaded(game, Level.OVERWORLD, chunk, chunk);
			pending.saved(Level.OVERWORLD, chunk);
		}
		assertEquals(0, pending.size(), "nothing kept for chunks let go of");
		assertEquals(List.of(), game.captured);
	}

	@Test
	void aSaveOfAnotherChunkOrALaterSaveIsStillWaitedOn() {
		ServerCapturePending<Long> pending = new ServerCapturePending<>();
		Game game = new Game();
		game.loaded.add(B);
		pending.unloaded(game, Level.OVERWORLD, A, A);
		pending.saved(Level.OVERWORLD, B);
		assertEquals(1, pending.size(), "another chunk's save waits as before");
		pending.unloaded(game, Level.OVERWORLD, A, A);
		pending.saved(Level.NETHER, A);
		assertEquals(2, pending.size(), "the same place in another dimension waits as before");
		pending.unloaded(game, Level.OVERWORLD, A, A);
		pending.loaded();
		game.loaded.add(A);
		pending.saved(Level.OVERWORLD, A);
		assertEquals(3, pending.size(), "a chunk loaded again since and then saved waits as before");
		ticks(pending, game, ServerCapturePending.QUIET_TICKS + 1);
		assertEquals(Set.of(A, B), new HashSet<>(game.captured), "the loaded ones captured when quiet");
	}

	@Test
	void anUnloadHeardInAnEarlierTickDoesNotSwallowASave() {
		ServerCapturePending<Long> pending = new ServerCapturePending<>();
		Game game = new Game();
		pending.unloaded(game, Level.OVERWORLD, A, A);
		ticks(pending, game, 1);
		game.loaded.add(A);
		pending.saved(Level.OVERWORLD, A);
		assertEquals(1, pending.size());
	}

	/** Chunks let go of while waiting are dropped even while capture is saturated, and quickly, without counting against the few a tick. */
	@Test
	void unloadedWaitingChunksAreDroppedWhileCaptureIsSaturated() {
		ServerCapturePending<Long> pending = new ServerCapturePending<>();
		Game game = new Game();
		for (int i = 0; i < 5000; i++)
			pending.saved(Level.OVERWORLD, ChunkPos.asLong(i, 0));
		game.refuse = true; // saturated throughout
		ticks(pending, game, ServerCapturePending.QUIET_TICKS + 5000 / 256 + 2);
		assertEquals(0, pending.size(), "every chunk that is no longer loaded let go of");
		assertEquals(List.of(), game.captured);
	}

	@Test
	void loadedWaitingChunksWaitWhileCaptureIsSaturated() {
		ServerCapturePending<Long> pending = new ServerCapturePending<>();
		Game game = new Game();
		game.loaded.add(A);
		pending.saved(Level.OVERWORLD, A);
		game.refuse = true;
		ticks(pending, game, ServerCapturePending.QUIET_TICKS + 10);
		assertEquals(1, pending.size(), "kept until capture has room");
		game.refuse = false;
		ticks(pending, game, 1);
		assertEquals(List.of(A), game.captured);
		assertEquals(0, pending.size());
	}
}
