package com.comedymonkey.aetheris.far.store;

import static com.comedymonkey.aetheris.far.store.Terrains.assertSameTile;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.BitSet;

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

	private static int sectors(int length) {
		return (RegionFile.RECORD_HEADER + length + RegionFile.SECTOR - 1) / RegionFile.SECTOR;
	}
}
