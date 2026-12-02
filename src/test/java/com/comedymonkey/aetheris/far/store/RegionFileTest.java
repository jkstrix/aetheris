package com.comedymonkey.aetheris.far.store;

import static com.comedymonkey.aetheris.far.store.Terrains.assertSameTile;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.comedymonkey.aetheris.far.FarTile;

/** A region file gives back its free end when it is closed (review FAR12), and loses nothing by it. */
class RegionFileTest {
	@TempDir
	Path directory;

	@Test
	void theLengthKeptIsToTheEndOfTheLastTakenSectorAndNeverShorterThanTheSlots() {
		BitSet taken = new BitSet();
		taken.set(0, RegionFile.DATA_START / RegionFile.SECTOR);
		assertEquals(RegionFile.DATA_START, RegionFile.keptLength(taken), "no record: the header and the slots");
		int first = RegionFile.DATA_START / RegionFile.SECTOR;
		taken.set(first + 10, first + 13);
		assertEquals((long) (first + 13) * RegionFile.SECTOR, RegionFile.keptLength(taken), "to the last record's last sector");
		taken.clear(first + 10, first + 13);
		taken.set(first, first + 2);
		assertEquals((long) (first + 2) * RegionFile.SECTOR, RegionFile.keptLength(taken), "a hole after it is the free end");
		assertEquals(RegionFile.DATA_START, RegionFile.keptLength(new BitSet()), "never shorter than the slots");
	}

	@Test
	void closingGivesBackTheFreeSectorsAtTheEndAndEveryTileIsStillThere() throws Exception {
		FarTile a = Terrains.chunk(3, 4), b = Terrains.chunk(5, 6);
		byte[] aBytes = FarTileCodec.encode(a), bBytes = FarTileCodec.encode(b);
		FarTileCodec.Scratch scratch = FarTileCodec.Scratch.get();
		RegionFile region = new RegionFile(directory, 0, 0, 0);
		Path file = directory.resolve("r.0.0.0.wrfar");
		// a, then b after it; a again goes after b (no hole before), leaving its first place free; and a once more goes back
		// into that place, the first hole large enough, so that the sectors after b are free: the file's free end
		region.write(a.key(), aBytes, aBytes.length, 1, a.stamp(), a.kind(), scratch);
		region.write(b.key(), bBytes, bBytes.length, 2, b.stamp(), b.kind(), scratch);
		region.write(a.key(), aBytes, aBytes.length, 3, a.stamp(), a.kind(), scratch);
		region.write(a.key(), aBytes, aBytes.length, 4, a.stamp(), a.kind(), scratch);
		int aSectors = sectors(aBytes.length), bSectors = sectors(bBytes.length);
		long end = (long) (RegionFile.DATA_START / RegionFile.SECTOR + aSectors + bSectors) * RegionFile.SECTOR;
		assertTrue(Files.size(file) > end, "a's third record is past b, and the file with it: " + Files.size(file) + " against " + end);
		region.close(false);
		assertEquals(end, Files.size(file), "given back to the end of b's last sector");

		RegionFile again = new RegionFile(directory, 0, 0, 0);
		// (its slots read, as the store does when it opens: a slot pointing past the file's end would be taken as damaged)
		again.sequences();
		assertEquals(4, again.meta(RegionFile.index(a.key())).seq());
		assertEquals(2, again.meta(RegionFile.index(b.key())).seq());
		long[] seq = new long[1];
		assertSameTile(a, again.read(a.key(), seq, scratch));
		assertEquals(4, seq[0], "a's last record");
		assertSameTile(b, again.read(b.key(), seq, scratch));
		assertEquals(2, seq[0]);
		// closed with nothing more to give back, it is left as it is
		again.close(true);
		assertEquals(end, Files.size(file));
	}

	/**
	 * Review FAR6: a batch of tiles for one file goes in one write of records and one of slots, and every tile of the
	 * file is there afterwards, those between the batch's first and last slot that were not in it included.
	 */
	@Test
	void aBatchIsWrittenWholeAndLeavesTheOtherTilesAsTheyWere() throws Exception {
		FarTileCodec.Scratch scratch = FarTileCodec.Scratch.get();
		RegionFile region = new RegionFile(directory, 0, 0, 0);
		FarTile between = Terrains.chunk(5, 0);
		byte[] betweenBytes = FarTileCodec.encode(between);
		region.write(between.key(), betweenBytes, betweenBytes.length, 1, between.stamp(), between.kind(), scratch);
		RegionFile.Batch batch = new RegionFile.Batch();
		List<FarTile> tiles = new ArrayList<>();
		for (int x : new int[] { 0, 9, 31 }) {
			FarTile tile = Terrains.chunk(x, 7);
			tiles.add(tile);
			byte[] bytes = FarTileCodec.encode(tile);
			batch.add(tile.key(), bytes, bytes.length, 10 + x, tile.stamp(), tile.kind(), scratch.crc);
		}
		region.write(batch);
		region.close(true);

		RegionFile again = new RegionFile(directory, 0, 0, 0);
		again.sequences();
		long[] seq = new long[1];
		for (FarTile tile : tiles) {
			assertSameTile(tile, again.read(tile.key(), seq, scratch));
			assertEquals(10 + tile.key().x(), seq[0]);
		}
		assertSameTile(between, again.read(between.key(), seq, scratch));
		assertEquals(1, seq[0]);
	}

	/**
	 * What makes a killed game safe, kept by the batches: the records are written before any slot. A game killed between
	 * the two leaves every slot pointing at the old record, whole, and the new records in sectors no slot claims.
	 */
	@Test
	void aGameKilledBetweenABatchsRecordsAndItsSlotsKeepsTheOldTiles() throws Exception {
		FarTileCodec.Scratch scratch = FarTileCodec.Scratch.get();
		RegionFile region = new RegionFile(directory, 0, 0, 0);
		FarTile a = Terrains.chunk(1, 1), b = Terrains.chunk(2, 1);
		byte[] aBytes = FarTileCodec.encode(a), bBytes = FarTileCodec.encode(b);
		region.write(a.key(), aBytes, aBytes.length, 1, a.stamp(), a.kind(), scratch);
		region.write(b.key(), bBytes, bBytes.length, 2, b.stamp(), b.kind(), scratch);
		// newer tiles for both, and a third the file did not have
		FarTile newA = Terrains.chunk(1, 9), newB = Terrains.chunk(2, 9), c = Terrains.chunk(3, 1);
		RegionFile.Batch batch = new RegionFile.Batch();
		for (FarTile tile : new FarTile[] { newA, newB, c }) {
			FarTile keyed = new FarTile(new com.comedymonkey.aetheris.far.FarTileKey(0, tile == newA ? 1 : tile == newB ? 2 : 3, 1), tile.columnStarts(), tile.runs(),
				tile.palette(), tile.stamp(), tile.kind());
			byte[] bytes = FarTileCodec.encode(keyed);
			batch.add(keyed.key(), bytes, bytes.length, 5, keyed.stamp(), keyed.kind(), scratch.crc);
		}
		RegionFile.killedAfterRecords = () -> {
			throw new IllegalStateException("killed");
		};
		try {
			region.write(batch);
		} catch (IllegalStateException expected) {
			// the game is gone from here on
		} finally {
			RegionFile.killedAfterRecords = null;
		}
		region.close(true);

		// what the next game finds on disk: the old tiles whole, and nothing of the third
		RegionFile again = new RegionFile(directory, 0, 0, 0);
		again.sequences();
		long[] seq = new long[1];
		assertSameTile(a, again.read(a.key(), seq, scratch));
		assertEquals(1, seq[0]);
		assertSameTile(b, again.read(b.key(), seq, scratch));
		assertEquals(2, seq[0]);
		assertEquals(null, again.read(new com.comedymonkey.aetheris.far.FarTileKey(0, 3, 1), seq, scratch));
	}

	/** A tile in a batch that the file already has a later one of is not written over it. */
	@Test
	void aBatchDoesNotReplaceALaterTile() throws Exception {
		FarTileCodec.Scratch scratch = FarTileCodec.Scratch.get();
		RegionFile region = new RegionFile(directory, 0, 0, 0);
		FarTile later = Terrains.chunk(4, 4), earlier = Terrains.chunk(4, 4);
		byte[] bytes = FarTileCodec.encode(later);
		region.write(later.key(), bytes, bytes.length, 9, later.stamp(), later.kind(), scratch);
		RegionFile.Batch batch = new RegionFile.Batch();
		batch.add(earlier.key(), bytes, bytes.length, 3, earlier.stamp(), earlier.kind(), scratch.crc);
		region.write(batch);
		assertEquals(9, region.meta(RegionFile.index(later.key())).seq());
	}

	private static int sectors(int length) {
		return (RegionFile.RECORD_HEADER + length + RegionFile.SECTOR - 1) / RegionFile.SECTOR;
	}
}
