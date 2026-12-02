package com.comedymonkey.aetheris.far.store;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

import com.comedymonkey.aetheris.far.FarTile;
import com.comedymonkey.aetheris.far.FarTileKey;

/**
 * Measures the store, and prints what it finds: it asserts nothing, so it is left out of the normal test run. To run it,
 * from Git Bash:
 * <pre>
 * AETHERIS_MEASURE=1 ./gradlew test --tests "com.comedymonkey.aetheris.far.store.FarStoreMeasurements"
 * </pre>
 * The figures are printed and also written to build/reports/far-store-measurements.txt. They are of made-up terrain
 * ({@link Terrains}) and of the machine it runs on; docs/phases/05-own-far-terrain-storage.md records one run.
 */
@EnabledIfEnvironmentVariable(named = "AETHERIS_MEASURE", matches = "1")
class FarStoreMeasurements {
	private static final int SIDE = 64;

	@TempDir
	Path directory;

	private final StringBuilder report = new StringBuilder();

	private void say(String format, Object... values) {
		String line = String.format(Locale.ROOT, format, values);
		System.out.println(line);
		report.append(line).append('\n');
	}

	private interface Work {
		void run() throws Exception;
	}

	/** The best of several timings, in nanoseconds, after a few runs to let the JIT settle. */
	private static long best(int warmUps, int runs, Work work) throws Exception {
		for (int i = 0; i < warmUps; i++)
			work.run();
		long best = Long.MAX_VALUE;
		for (int i = 0; i < runs; i++) {
			long from = System.nanoTime();
			work.run();
			best = Math.min(best, System.nanoTime() - from);
		}
		return best;
	}

	private static long bytesOnDisk(Path directory) throws IOException {
		long bytes = 0;
		try (Stream<Path> files = Files.list(directory)) {
			for (Path file : files.toList())
				bytes += Files.size(file);
		}
		return bytes;
	}

	private static long usedHeap() throws InterruptedException {
		for (int i = 0; i < 4; i++) {
			System.gc();
			Thread.sleep(50);
		}
		return Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory();
	}

	/**
	 * Write throughput by number of workers (review FT6, after FAR6): tiles handed in under level-8 keys, so that nothing
	 * is built and what is timed is taking in, encoding and writing alone, from the first {@code accept} to the last tile
	 * on disk, best of five. "Together" puts 4,096 tiles in 4 region files, as tiles arriving in one place do; "spread"
	 * puts them in 256 files of 16 each. Run alone with
	 * {@code AETHERIS_MEASURE=1 ./gradlew test --tests "com.comedymonkey.aetheris.far.store.FarStoreMeasurements.writes"}.
	 */
	@Test
	void writes() throws Exception {
		List<FarTile> together = new ArrayList<>(), spread = new ArrayList<>();
		for (int z = 0; z < SIDE; z++)
			for (int x = 0; x < SIDE; x++) {
				FarTile tile = Terrains.chunk(x, z);
				together.add(new FarTile(new FarTileKey(FarTileKey.MAX_LEVEL, x, z), tile.columnStarts(), tile.runs(), tile.palette(), tile.stamp(), tile.kind()));
				spread.add(new FarTile(new FarTileKey(FarTileKey.MAX_LEVEL, x * 8, z * 8), tile.columnStarts(), tile.runs(), tile.palette(), tile.stamp(),
					tile.kind()));
			}
		say("Writing %d tiles, by number of workers (%d processors), best of five:", together.size(), Runtime.getRuntime().availableProcessors());
		int round = 0;
		for (int threads : new int[] {1, 2, 4, 8, 16}) {
			double[] rates = new double[2];
			for (int layout = 0; layout < 2; layout++) {
				List<FarTile> tiles = layout == 0 ? together : spread;
				long best = Long.MAX_VALUE;
				for (int run = 0; run < 6; run++) {
					Path writes = directory.resolve("writes-" + round++);
					try (FarStore store = FarStore.open(writes, threads, 1L << 30)) {
						long from = System.nanoTime();
						for (FarTile tile : tiles)
							store.accept(tile);
						store.settle();
						long took = System.nanoTime() - from;
						// the first run of each warms the JIT up
						if (run > 0)
							best = Math.min(best, took);
						if (store.tilesWritten() != tiles.size())
							throw new AssertionError(store.tilesWritten() + " written of " + tiles.size());
					}
				}
				rates[layout] = tiles.size() * 1e9 / best;
			}
			say("  %2d workers: together (4 files) %7.0f tiles/s, spread (256 files) %7.0f tiles/s", threads, rates[0], rates[1]);
		}
		String sources = System.getProperty("aetheris.mainSources");
		Path out = (sources == null ? Path.of("build") : Path.of(sources).resolve("../../../build").normalize()).resolve("reports").resolve("far-store-writes.txt");
		Files.createDirectories(out.getParent());
		Files.writeString(out, report);
	}

	@Test
	void measure() throws Exception {
		List<FarTile> tiles = new ArrayList<>();
		for (int z = 0; z < SIDE; z++)
			for (int x = 0; x < SIDE; x++)
				tiles.add(Terrains.chunk(x, z));
		int count = tiles.size();
		long runs = 0, plain = 0;
		for (FarTile tile : tiles) {
			runs += tile.runCount();
			plain += 23 + (FarTile.COLUMNS + 1) * 4 + tile.runCount() * 8L + tile.materialCount() * 8L;
		}
		say("Far terrain storage, measured on %d by %d chunks of made-up terrain, %d processors", SIDE, SIDE, Runtime.getRuntime().availableProcessors());
		say("  runs a column: %.2f; the plain arrays would be %d bytes a tile", runs / (double) (count * FarTile.COLUMNS), plain / count);

		say("Codec, one thread:");
		FarTileCodec.Scratch scratch = FarTileCodec.Scratch.get();
		for (int level : new int[] {FarTileCodec.NOT_DEFLATED, 1, 4, 6, 9}) {
			long bytes = 0;
			byte[][] encoded = new byte[count][];
			for (int i = 0; i < count; i++) {
				encoded[i] = FarTileCodec.encode(tiles.get(i), level);
				bytes += encoded[i].length;
			}
			long encode = best(5, 7, () -> {
				for (FarTile tile : tiles)
					FarTileCodec.encode(tile, scratch, level);
			});
			long decode = best(5, 7, () -> {
				for (byte[] one : encoded)
					FarTileCodec.decode(one, 0, one.length, scratch);
			});
			say("  %-22s %5d bytes a tile, encode %6d ns, decode %6d ns", level < 0 ? "not deflated" : "deflate level " + level + (level == FarTileCodec.DEFLATE_LEVEL ? " (used)" : ""),
				bytes / count, encode / count, decode / count);
		}

		say("Reduction, one thread:");
		List<FarTile> level = tiles;
		long reduceTotal = 0;
		int reducedTiles = 0;
		for (int n = 1, side = SIDE; side > 1; n++, side /= 2) {
			List<FarTile> below = level, above = new ArrayList<>();
			int half = side / 2, levelNow = n, sideNow = side;
			Work work = () -> {
				above.clear();
				for (int z = 0; z < half; z++)
					for (int x = 0; x < half; x++)
						above.add(FarReducer.reduce(new FarTileKey(levelNow, x, z), new FarTile[] {below.get(z * 2 * sideNow + x * 2), below.get(z * 2 * sideNow + x * 2 + 1),
							below.get((z * 2 + 1) * sideNow + x * 2), below.get((z * 2 + 1) * sideNow + x * 2 + 1)}, null, 0, FarTile.KIND_SEEN));
			};
			long time = best(n < 4 ? 5 : 50, 7, work);
			long aboveRuns = 0, aboveBytes = 0;
			for (FarTile tile : above) {
				aboveRuns += tile.runCount();
				aboveBytes += FarTileCodec.encode(tile).length;
			}
			// how far the ground (the first run that is not leaves) is from the mean height of the blocks its column covers
			double drift = 0, apart = 0;
			int columns = 0, width = 1 << n;
			for (FarTile tile : above)
				for (int z = 0; z < FarTile.SIZE; z++)
					for (int x = 0; x < FarTile.SIZE; x++) {
						double mean = 0;
						for (int dz = 0; dz < width; dz++)
							for (int dx = 0; dx < width; dx++)
								mean += Math.max(Terrains.height(tile.key().blockX() + x * width + dx, tile.key().blockZ() + z * width + dz), Terrains.SEA);
						mean /= width * width;
						for (int i = tile.start(x, z); i < tile.end(x, z); i++)
							if (tile.material(FarTile.materialOf(tile.run(i))) != Terrains.LEAVES) {
								drift += FarTile.top(tile.run(i)) - mean;
								apart += Math.abs(FarTile.top(tile.run(i)) - mean);
								columns++;
								break;
							}
					}
			say("  level %d: %6d ns a tile, %.2f runs a column, %4d bytes a tile encoded; ground %+.2f blocks from the mean of what a column covers, %.2f apart on average", n,
				time / above.size(), aboveRuns / (double) (above.size() * FarTile.COLUMNS), aboveBytes / above.size(), drift / columns, apart / columns);
			reduceTotal += time;
			reducedTiles += above.size();
			level = new ArrayList<>(above);
		}
		say("  every level above %d by %d chunks: %d tiles in %.1f ms", SIDE, SIDE, reducedTiles, reduceTotal / 1e6);

		say("Store, by number of worker threads (cache large enough for everything):");
		// the same terrain under level-8 keys has no levels above it to build, so this is taking in, encoding and writing alone
		List<FarTile> topLevel = new ArrayList<>();
		for (FarTile tile : tiles)
			topLevel.add(new FarTile(new FarTileKey(FarTileKey.MAX_LEVEL, tile.key().x(), tile.key().z()), tile.columnStarts(), tile.runs(), tile.palette(), tile.stamp(),
				tile.kind()));
		for (int threads : new int[] {1, 2, 4, 8}) {
			long acceptNanos = 0, writeNanos = Long.MAX_VALUE, readNanos = Long.MAX_VALUE, buildNanos = Long.MAX_VALUE, openNanos = Long.MAX_VALUE;
			long disk = 0, built = 0;
			for (int round = 0; round < 4; round++) {
				Path writes = directory.resolve("w" + threads + "-" + round);
				try (FarStore store = FarStore.open(writes, threads, 1L << 30)) {
					long from = System.nanoTime();
					for (FarTile tile : topLevel)
						store.accept(tile);
					acceptNanos = System.nanoTime() - from;
					store.settle();
					writeNanos = Math.min(writeNanos, System.nanoTime() - from);
				}
				long from = System.nanoTime();
				try (FarStore store = FarStore.open(writes, threads, 1L << 30)) {
					openNanos = Math.min(openNanos, System.nanoTime() - from);
					from = System.nanoTime();
					List<CompletableFuture<FarTile>> answers = new ArrayList<>(count);
					for (FarTile tile : topLevel)
						answers.add(store.request(tile.key()));
					for (CompletableFuture<FarTile> answer : answers)
						if (answer.get() == null)
							throw new AssertionError("a tile was not read back");
					readNanos = Math.min(readNanos, System.nanoTime() - from);
				}
				Path builds = directory.resolve("b" + threads + "-" + round);
				try (FarStore store = FarStore.open(builds, threads, 1L << 30)) {
					from = System.nanoTime();
					for (FarTile tile : tiles)
						store.accept(tile);
					store.settle();
					buildNanos = Math.min(buildNanos, System.nanoTime() - from);
					built = store.tilesBuilt();
				}
				disk = bytesOnDisk(builds);
			}
			say("  %d: written %7.0f tiles/s, read %7.0f tiles/s, accept %4d ns a tile on the caller; %d chunks in with all %d coarser tiles built and written: %4.0f ms; "
				+ "reopening: %.1f ms; on disk with every level: %d KB", threads, count * 1e9 / writeNanos, count * 1e9 / readNanos, acceptNanos / count, count, built,
				buildNanos / 1e6, openNanos / 1e6, disk >> 10);
		}

		say("Cache and the calls that must not wait:");
		Path cached = directory.resolve("cached");
		try (FarStore store = FarStore.open(cached, 4, 1L << 30)) {
			for (FarTile tile : topLevel)
				store.accept(tile);
			store.settle();
			// the tiles themselves are held by this test too, so reopen and let the store decode its own copies
		}
		tiles.clear();
		try (FarStore store = FarStore.open(cached, 4, 1L << 30)) {
			List<FarTileKey> keys = new ArrayList<>();
			for (FarTile tile : topLevel)
				keys.add(tile.key());
			topLevel.clear();
			long before = usedHeap();
			for (FarTileKey key : keys)
				store.request(key).get();
			long held = usedHeap() - before;
			say("  heap held for a cached tile: %d bytes measured, %d bytes by the cache's own count", held / store.cachedTiles(), store.cacheBytes() / store.cachedTiles());
			FarTileKey[] present = keys.toArray(FarTileKey[]::new), absent = new FarTileKey[present.length];
			for (int i = 0; i < absent.length; i++)
				absent[i] = new FarTileKey(3, present[i].x() + 5000, present[i].z());
			boolean[] sink = new boolean[1];
			long hasCached = best(20, 7, () -> {
				for (FarTileKey key : present)
					sink[0] ^= store.has(key);
			});
			long hasAbsent = best(20, 7, () -> {
				for (FarTileKey key : absent)
					sink[0] ^= store.has(key);
			});
			long request = best(20, 7, () -> {
				for (FarTileKey key : present)
					sink[0] ^= store.request(key).getNow(null) == null;
			});
			say("  has() of a cached tile %d ns, of one the store lacks %d ns; request() of a cached tile %d ns", hasCached / present.length, hasAbsent / absent.length,
				request / present.length);
		}
		try (FarStore store = FarStore.open(cached, 4, 0)) {
			FarTileKey[] present = new FarTileKey[count];
			for (int i = 0; i < count; i++)
				present[i] = new FarTileKey(FarTileKey.MAX_LEVEL, i % SIDE, i / SIDE);
			boolean[] sink = new boolean[1];
			long hasOnDisk = best(20, 7, () -> {
				for (FarTileKey key : present)
					sink[0] ^= store.has(key);
			});
			say("  has() of a tile that is only on disk %d ns", hasOnDisk / count);
		}

		say("Opening a store of many files:");
		Path wide = directory.resolve("wide");
		try (FarStore store = FarStore.open(wide, 8)) {
			FarTile one = Terrains.chunk(0, 0);
			for (int z = 0; z < 32; z++)
				for (int x = 0; x < 32; x++)
					store.accept(new FarTile(new FarTileKey(0, x * 32, z * 32), one.columnStarts(), one.runs(), one.palette(), 1, FarTile.KIND_SEEN));
			store.settle();
		}
		long files;
		try (Stream<Path> list = Files.list(wide)) {
			files = list.count();
		}
		for (int threads : new int[] {1, 4, 8}) {
			long open = best(1, 5, () -> FarStore.open(wide, threads).close());
			say("  %d region files, %d threads: opened and closed in %.1f ms", files, threads, open / 1e6);
		}

		// tests run in a directory of their own under build; the build passes the main sources' place, which fixes the project's
		String sources = System.getProperty("aetheris.mainSources");
		Path out = (sources == null ? Path.of("build") : Path.of(sources).resolve("../../../build").normalize()).resolve("reports").resolve("far-store-measurements.txt");
		Files.createDirectories(out.getParent());
		Files.writeString(out, report);
	}
}
