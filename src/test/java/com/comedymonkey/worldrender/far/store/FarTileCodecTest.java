package com.comedymonkey.worldrender.far.store;

import static com.comedymonkey.worldrender.far.store.Terrains.assertSameTile;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.time.Duration;
import java.util.Arrays;
import java.util.Random;
import java.util.zip.Deflater;

import org.junit.jupiter.api.Test;

import com.comedymonkey.worldrender.far.FarTile;
import com.comedymonkey.worldrender.far.FarTileKey;

class FarTileCodecTest {
	@Test
	void terrainComesBackAsItWent() {
		for (int chunkX = -6; chunkX < 6; chunkX++)
			for (int chunkZ = -6; chunkZ < 6; chunkZ++) {
				FarTile tile = Terrains.chunk(chunkX, chunkZ, 123_456_789L * chunkX, FarTile.KIND_GENERATED);
				assertSameTile(tile, FarTileCodec.decode(FarTileCodec.encode(tile)));
			}
	}

	@Test
	void everyWayOfStoringABodyComesBack() {
		FarTile tile = Terrains.chunk(3, -7);
		FarTileCodec.Scratch scratch = FarTileCodec.Scratch.get();
		for (int level = FarTileCodec.NOT_DEFLATED; level <= Deflater.BEST_COMPRESSION; level++) {
			int length = FarTileCodec.encode(tile, scratch, level);
			assertSameTile(tile, FarTileCodec.decode(Arrays.copyOf(scratch.packed, length)));
		}
	}

	@Test
	void aTypicalChunkIsWellUnderAKilobyte() {
		long bytes = 0;
		int tiles = 0;
		for (int chunkX = 0; chunkX < 24; chunkX++)
			for (int chunkZ = 0; chunkZ < 24; chunkZ++, tiles++)
				bytes += FarTileCodec.encode(Terrains.chunk(chunkX, chunkZ)).length;
		assertTrue(bytes / tiles < 600, "bytes a tile: " + bytes / tiles);
	}

	@Test
	void emptyAndExtremeTilesComeBack() {
		FarTile empty = new FarTile(new FarTileKey(8, Integer.MIN_VALUE, Integer.MAX_VALUE), new int[FarTile.COLUMNS + 1], new long[0], new long[0], Long.MIN_VALUE,
			FarTile.KIND_ROUGH);
		assertSameTile(empty, FarTileCodec.decode(FarTileCodec.encode(empty)));

		// the whole height of the world, the last material of the largest palette, every light, and a negative stamp
		long[] palette = new long[65536];
		for (int i = 0; i < palette.length; i++)
			palette[i] = FarTile.material(i * 251, i * 7919, i & 0xFF, i & 15);
		int[] starts = new int[FarTile.COLUMNS + 1];
		long[] runs = new long[FarTile.COLUMNS * 3];
		for (int column = 0; column < FarTile.COLUMNS; column++) {
			starts[column] = column * 3;
			runs[column * 3] = FarTile.run(4000, 4095, 65535 - column, column & 15, column >> 4);
			runs[column * 3 + 1] = FarTile.run(-column, 4000, column, 15, 15);
			runs[column * 3 + 2] = FarTile.run(-4096, -4095 + column, column * 200, 0, 0);
		}
		starts[FarTile.COLUMNS] = runs.length;
		FarTile extreme = new FarTile(new FarTileKey(0, -1, 1), starts, runs, palette, -5, FarTile.KIND_SEEN);
		assertSameTile(extreme, FarTileCodec.decode(FarTileCodec.encode(extreme)));
	}

	@Test
	void aColumnOfManyRunsComesBack() {
		// a column riddled with caves beside one with nothing in it
		FarTile tile = Terrains.tile(new FarTileKey(0, 0, 0), 1, FarTile.KIND_SEEN, (x, z) -> {
			if ((x + z) % 2 == 0)
				return new long[0][];
			long[][] column = new long[200][];
			for (int i = 0; i < column.length; i++)
				column[i] = Terrains.run(300 - i * 3 - (x & 1), 302 - i * 3, i % 3 == 0 ? Terrains.STONE : Terrains.DIRT);
			return column;
		});
		assertSameTile(tile, FarTileCodec.decode(FarTileCodec.encode(tile)));
	}

	@Test
	void aMalformedTileIsNotEncoded() {
		int[] starts = new int[FarTile.COLUMNS + 1];
		Arrays.fill(starts, 1, starts.length, 2);
		long[] palette = {Terrains.STONE};
		// lowest first
		FarTile upsideDown = new FarTile(new FarTileKey(0, 0, 0), starts, new long[] {FarTile.run(0, 10, 0, 0, 0), FarTile.run(20, 30, 0, 0, 0)}, palette, 0, FarTile.KIND_SEEN);
		assertThrows(IllegalArgumentException.class, () -> FarTileCodec.encode(upsideDown));
		assertThrows(IllegalArgumentException.class, () -> FarTileCodec.check(upsideDown));
		FarTile overlapping = new FarTile(new FarTileKey(0, 0, 0), starts, new long[] {FarTile.run(5, 30, 0, 0, 0), FarTile.run(0, 10, 0, 0, 0)}, palette, 0, FarTile.KIND_SEEN);
		assertThrows(IllegalArgumentException.class, () -> FarTileCodec.encode(overlapping));
		assertThrows(IllegalArgumentException.class, () -> FarTileCodec.check(overlapping));
		FarTile noSuchMaterial = new FarTile(new FarTileKey(0, 0, 0), starts, new long[] {FarTile.run(20, 30, 0, 0, 0), FarTile.run(0, 10, 1, 0, 0)}, palette, 0,
			FarTile.KIND_SEEN);
		assertThrows(IllegalArgumentException.class, () -> FarTileCodec.encode(noSuchMaterial));
		assertThrows(IllegalArgumentException.class, () -> FarTileCodec.check(noSuchMaterial));
	}

	// ---- bytes from strangers: decode either gives a tile that is sound, or throws IllegalArgumentException, and nothing else

	private static void decodesSoundlyOrRefuses(byte[] bytes) {
		FarTile tile;
		try {
			tile = FarTileCodec.decode(bytes);
		} catch (IllegalArgumentException expected) {
			return;
		}
		FarTileCodec.check(tile);
	}

	@Test
	void theStandInsBytesAndOtherVersionsAreRefused() {
		ByteBuffer old = ByteBuffer.allocate(23 + (FarTile.COLUMNS + 1) * 4).order(ByteOrder.LITTLE_ENDIAN);
		old.put((byte) 1);
		assertThrows(IllegalArgumentException.class, () -> FarTileCodec.decode(old.array()));
		assertThrows(IllegalArgumentException.class, () -> FarTileCodec.decode(new byte[0]));
		assertThrows(IllegalArgumentException.class, () -> FarTileCodec.decode(new byte[] {FarTileCodec.VERSION}));
		byte[] unknownFlags = FarTileCodec.encode(Terrains.chunk(0, 0));
		unknownFlags[1] |= 2;
		assertThrows(IllegalArgumentException.class, () -> FarTileCodec.decode(unknownFlags));
	}

	@Test
	void bytesCutShortAreRefused() {
		for (int level : new int[] {FarTileCodec.NOT_DEFLATED, FarTileCodec.DEFLATE_LEVEL}) {
			byte[] whole = FarTileCodec.encode(Terrains.chunk(1, 2), level);
			for (int length = 0; length < whole.length; length++) {
				byte[] cut = Arrays.copyOf(whole, length);
				assertThrows(IllegalArgumentException.class, () -> FarTileCodec.decode(cut), "cut to " + length);
			}
			byte[] longer = Arrays.copyOf(whole, whole.length + 1);
			assertThrows(IllegalArgumentException.class, () -> FarTileCodec.decode(longer));
		}
	}

	@Test
	void damagedBytesNeverGiveAnUnsoundTile() {
		Random random = new Random(11);
		for (int level : new int[] {FarTileCodec.NOT_DEFLATED, FarTileCodec.DEFLATE_LEVEL}) {
			byte[] whole = FarTileCodec.encode(Terrains.chunk(4, 4), level);
			for (int at = 0; at < whole.length; at++)
				for (int bit = 0; bit < 8; bit++) {
					byte[] flipped = whole.clone();
					flipped[at] ^= (byte) (1 << bit);
					decodesSoundlyOrRefuses(flipped);
				}
			for (int i = 0; i < 20_000; i++) {
				byte[] damaged = whole.clone();
				for (int changes = 1 + random.nextInt(4); changes > 0; changes--)
					damaged[random.nextInt(damaged.length)] = (byte) random.nextInt();
				decodesSoundlyOrRefuses(damaged);
			}
		}
	}

	@Test
	void noiseNeverGivesAnUnsoundTile() {
		Random random = new Random(5);
		for (int i = 0; i < 50_000; i++) {
			byte[] noise = new byte[random.nextInt(400)];
			random.nextBytes(noise);
			if (noise.length > 0)
				noise[0] = FarTileCodec.VERSION;
			if (noise.length > 1)
				noise[1] = (byte) (i & 1);
			decodesSoundlyOrRefuses(noise);
		}
	}

	@Test
	void aBodyClaimingToBeHugeIsRefusedWithoutBeingBelieved() {
		// says it inflates to two gigabytes
		byte[] liar = {FarTileCodec.VERSION, 1, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, 0x07, 1, 2, 3};
		assertThrows(IllegalArgumentException.class, () -> FarTileCodec.decode(liar));

		// a real deflate bomb: a megabyte of zeros in a kilobyte, with a size the checks let through
		byte[] zeros = new byte[FarTileCodec.MAX_BODY];
		Deflater deflater = new Deflater(9, true);
		deflater.setInput(zeros);
		deflater.finish();
		byte[] bomb = new byte[8192];
		bomb[0] = FarTileCodec.VERSION;
		bomb[1] = 1;
		int at = 2, size = zeros.length;
		for (; (size & ~0x7F) != 0; size >>>= 7)
			bomb[at++] = (byte) (size | 0x80);
		bomb[at++] = (byte) size;
		int length = at + deflater.deflate(bomb, at, bomb.length - at);
		assertTrue(deflater.finished());
		deflater.end();
		byte[] exact = Arrays.copyOf(bomb, length);
		assertTimeoutPreemptively(Duration.ofSeconds(5), () -> assertThrows(IllegalArgumentException.class, () -> FarTileCodec.decode(exact)));

		// counts that claim more runs than there are bytes for
		byte[] manyRuns = new byte[2 + 16 + FarTile.COLUMNS * 3];
		manyRuns[0] = FarTileCodec.VERSION;
		Arrays.fill(manyRuns, 12, manyRuns.length, (byte) 0xFF);
		assertThrows(IllegalArgumentException.class, () -> FarTileCodec.decode(manyRuns));
	}

	@Test
	void anUnknownKindOrLevelIsRefused() {
		FarTile tile = Terrains.chunk(0, 0);
		byte[] plain = FarTileCodec.encode(tile, FarTileCodec.NOT_DEFLATED);
		// the body starts with the level; x 0 and z 0 are a byte each, the stamp 1000 two, then the kind
		assertEquals(FarTile.KIND_SEEN, plain[7]);
		byte[] kind = plain.clone();
		kind[7] = 3;
		assertThrows(IllegalArgumentException.class, () -> FarTileCodec.decode(kind));
		byte[] level = plain.clone();
		level[2] = 9;
		assertThrows(IllegalArgumentException.class, () -> FarTileCodec.decode(level));
	}
}
