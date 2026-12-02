package com.comedymonkey.aetheris.far.store;

import static com.comedymonkey.aetheris.far.store.Terrains.assertSameTile;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.comedymonkey.aetheris.far.FarTile;
import com.comedymonkey.aetheris.far.FarTileKey;

/**
 * Review FT1: a region file let go idle with much of it in holes is written again without them, and a game killed or
 * a power cut at any moment of that leaves the old file or the new one, whole.
 */
class RegionCompactionTest {
	@TempDir
	Path directory;

	private final FarTileCodec.Scratch scratch = FarTileCodec.Scratch.get();

	/** Every tile of region (0, 0) at level 0, made from the terrain at an offset, so that two rounds differ. */
	private static List<FarTile> round(int offset) {
		List<FarTile> tiles = new ArrayList<>();
		for (int z = 0; z < RegionFile.SIDE; z++)
			for (int x = 0; x < RegionFile.SIDE; x++) {
				FarTile from = Terrains.chunk(x + offset, z);
				tiles.add(new FarTile(new FarTileKey(0, x, z), from.columnStarts(), from.runs(), from.palette(), from.stamp(), from.kind()));
			}
		return tiles;
	}

	private void write(RegionFile region, List<FarTile> tiles, long seq) throws Exception {
		RegionFile.Batch batch = new RegionFile.Batch();
		for (FarTile tile : tiles) {
			byte[] bytes = FarTileCodec.encode(tile);
			batch.add(tile.key(), bytes, bytes.length, seq, tile.stamp(), tile.kind(), scratch.crc);
		}
		region.write(batch);
	}

	/** A file whose first round of tiles has been written over by a second: the first round's records are holes. */
	private List<FarTile> holedFile(RegionFile region) throws Exception {
		write(region, round(0), 1);
		List<FarTile> latest = round(500);
		write(region, latest, 2);
		assertTrue(region.wasteful(), "the first round's records are holes enough to compact");
		return latest;
	}

	private void assertHolds(List<FarTile> tiles, long seq) throws Exception {
		RegionFile region = new RegionFile(directory, 0, 0, 0);
		region.sequences();
		long[] read = new long[1];
		for (FarTile tile : tiles) {
			assertSameTile(tile, region.read(tile.key(), read, scratch));
			assertEquals(seq, read[0]);
		}
		region.close(false);
	}

	@Test
	void anIdleFileWithManyHolesIsWrittenAgainWithoutThem() throws Exception {
		RegionFile region = new RegionFile(directory, 0, 0, 0);
		List<FarTile> latest = holedFile(region);
		Path file = directory.resolve("r.0.0.0.wrfar");
		long before = Files.size(file);
		assertFalse(region.compactIfIdle(System.nanoTime() - TimeUnit.HOURS.toNanos(1)), "not while it has been used since");
		assertTrue(region.compactIfIdle(System.nanoTime()));
		assertFalse(region.loaded(), "let go");
		long after = Files.size(file);
		assertTrue(after < before * 3 / 4, before + " bytes before, " + after + " after");
		assertFalse(Files.exists(directory.resolve("r.0.0.0.wrfar.compacting")));
		for (FarTile tile : latest)
			assertTrue(region.has(RegionFile.index(tile.key())), "it still knows what it has");
		assertHolds(latest, 2);
		// and it opens again where it was, for more
		assertSameTile(latest.get(7), region.read(latest.get(7).key(), new long[1], scratch));
	}

	@Test
	void aFileWithFewHolesIsLeftAlone() throws Exception {
		RegionFile region = new RegionFile(directory, 0, 0, 0);
		write(region, round(0), 1);
		assertFalse(region.wasteful());
		assertFalse(region.compactIfIdle(System.nanoTime()));
	}

	/** Killed when the copy is whole but not yet moved over the file: the file is as it was, and the copy is cleared away. */
	@Test
	void aGameKilledInTheMiddleOfACompactionLosesNothing() throws Exception {
		RegionFile region = new RegionFile(directory, 0, 0, 0);
		List<FarTile> latest = holedFile(region);
		region.close(true);
		Path file = directory.resolve("r.0.0.0.wrfar");
		byte[] before = Files.readAllBytes(file);
		region.sequences();
		RegionFile.killedBeforeSwap = () -> {
			throw new IllegalStateException("killed");
		};
		try {
			assertFalse(region.compactIfIdle(System.nanoTime()));
		} finally {
			RegionFile.killedBeforeSwap = null;
		}
		assertArrayEquals(before, Files.readAllBytes(file), "untouched until the move");
		assertTrue(Files.exists(directory.resolve("r.0.0.0.wrfar.compacting")), "what the killed game left beside it");
		assertHolds(latest, 2);
		assertFalse(Files.exists(directory.resolve("r.0.0.0.wrfar.compacting")), "cleared away when the file is next opened");
	}

	/** A record that fails its checks is left out of the compacted file, as a read would leave it: the tile is missing. */
	@Test
	void aDamagedRecordIsLeftOut() throws Exception {
		RegionFile region = new RegionFile(directory, 0, 0, 0);
		List<FarTile> latest = holedFile(region);
		region.close(true);
		region.sequences();
		FarTile damaged = latest.get(40);
		long position = (long) offset(damaged) * RegionFile.SECTOR + RegionFile.RECORD_HEADER + 3;
		try (FileChannel channel = FileChannel.open(directory.resolve("r.0.0.0.wrfar"), StandardOpenOption.READ, StandardOpenOption.WRITE)) {
			ByteBuffer one = ByteBuffer.allocate(1);
			channel.read(one, position);
			one.put(0, (byte) ~one.get(0)).position(0);
			channel.write(one, position);
		}
		assertTrue(region.compactIfIdle(System.nanoTime()));
		assertFalse(region.has(RegionFile.index(damaged.key())));
		assertNull(region.read(damaged.key(), new long[1], scratch));
		List<FarTile> rest = new ArrayList<>(latest);
		rest.remove(damaged);
		assertHolds(rest, 2);
	}

	/** The first sector of a tile's record, from its slot as the file has it. */
	private int offset(FarTile tile) throws Exception {
		try (FileChannel channel = FileChannel.open(directory.resolve("r.0.0.0.wrfar"), StandardOpenOption.READ)) {
			ByteBuffer slot = ByteBuffer.allocate(4).order(java.nio.ByteOrder.LITTLE_ENDIAN);
			channel.read(slot, RegionFile.FILE_HEADER + (long) RegionFile.index(tile.key()) * RegionFile.SLOT);
			return slot.getInt(0);
		}
	}

	/** The store compacts its idle files with holes, and every tile is still there to be asked for. */
	@Test
	void theStoreCompactsItsFilesAndLosesNoTile() throws Exception {
		Path store = directory.resolve("store");
		try (FarStore far = FarStore.open(store, 2, 1L << 30)) {
			for (FarTile tile : round(0))
				far.accept(new FarTile(new FarTileKey(FarTileKey.MAX_LEVEL, tile.key().x(), tile.key().z()), tile.columnStarts(), tile.runs(), tile.palette(), 1,
					tile.kind()));
			far.settle();
			// every other tile written again: the store reuses a hole a batch fits in, so these leave holes between the others
			List<FarTile> first = round(0), second = round(500);
			for (FarTile tile : second)
				if ((tile.key().x() & 1) != 0)
					far.accept(new FarTile(new FarTileKey(FarTileKey.MAX_LEVEL, tile.key().x(), tile.key().z()), tile.columnStarts(), tile.runs(), tile.palette(), 2,
						tile.kind()));
			far.settle();
			far.compactRegions();
			assertEquals(1, far.regionsCompacted(), Files.size(store.resolve("r.8.0.0.wrfar")) + " bytes");
			far.letRegionsGo();
			for (int i = 0; i < first.size(); i++) {
				boolean again = (first.get(i).key().x() & 1) != 0;
				FarTile tile = again ? second.get(i) : first.get(i);
				FarTile read = far.request(new FarTileKey(FarTileKey.MAX_LEVEL, tile.key().x(), tile.key().z())).get(30, TimeUnit.SECONDS);
				assertEquals(again ? 2 : 1, read.stamp());
				assertArrayEquals(tile.runs(), read.runs());
			}
		}
	}
}
