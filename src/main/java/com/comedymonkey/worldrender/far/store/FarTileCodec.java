package com.comedymonkey.worldrender.far.store;

import java.util.Arrays;
import java.util.zip.CRC32;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

import com.comedymonkey.worldrender.far.FarTile;
import com.comedymonkey.worldrender.far.FarTileKey;

/**
 * A tile as bytes and back: what is written to disk and sent over the network. The two public methods' signatures are
 * part of the contract (docs/architecture/14-own-far-terrain.md); what the bytes are is storage's business.
 *
 * <h2>The bytes</h2>
 * <pre>
 * byte 0   the version, {@link #VERSION}
 * byte 1   flags: bit 0 set when the body is deflated (raw deflate, no zlib wrapper)
 * then     when deflated: the body's length once inflated (varint), then the deflated body
 *          otherwise: the body
 * </pre>
 * The body, where a varint is 7 bits a byte, low bits first, and a signed number is zigzagged first:
 * <pre>
 * level (byte), x, z (signed varints), stamp (signed varint, 64 bits), kind (byte)
 * how many materials (varint), then each: flags (byte); emission in bits 0-3 and bit 4 set when the side colour is the
 *     top colour (byte); the top colour (3 bytes); the side colour (3 bytes) unless it is the same
 * the lengths of the bottoms, heights and materials streams (three varints)
 * counts stream:    each column's number of runs (varint), columns in the tile's order
 * bottoms stream:   for each run, its bottom less the predicted bottom (signed varint)
 * heights stream:   for each run, its height less the predicted height (signed varint)
 * materials stream: for each run, 0 when the material is the predicted one, else its index plus one (varint)
 * lights stream:    for each run, one byte, sky light in the high half, xor the predicted byte
 * </pre>
 * Runs are written column by column and, within a column, from the lowest up, because it is the ground that a column
 * shares with its neighbour: a tree's crown is then one extra run at the end instead of a shift of every run. A run is
 * predicted from the run at the same place, counting from the bottom, in the column to the west (for the first column
 * of a row, the column to the north): same bottom, same height, same material, same light. Where that column has no
 * such run the prediction is a run one block high sitting on the run below, with no material and no light. On rolling
 * ground nearly every number written is then zero or one, each kind of number sits together in its own stream, and
 * deflate does the rest.
 * <p>
 * Measured on made-up terrain with hills, water and trees (FarStoreMeasurements; a little over four runs a column):
 * 329 bytes a tile against 9,468 for the plain arrays and 4,493 for the streams before deflate, 64 microseconds to
 * encode and 17 to decode. Deflate's level 6 was chosen on those measurements: level 1 is 456 bytes in 27 microseconds,
 * level 4 is 362 in 36, level 9 is 319 in 358. Tiles are encoded once, off the caller's thread, and every byte is paid
 * for again on disk and on the network, so a tenth off the size is worth 27 microseconds; level 9's last 3% is not
 * worth six times the work. Decoding costs the same whichever was used.
 * <p>
 * Bits the contract calls spare (in a run and in a material) are not kept.
 *
 * <h2>Bytes from strangers</h2>
 * {@link #decode} is handed bytes from a network, so it believes nothing: every length is checked against the bytes
 * that are actually there before anything is allocated, the inflated size is capped at {@link #MAX_BODY} and at what
 * deflate could possibly have produced from the bytes given, and every run is checked to lie inside the world, above
 * the run below it and to name a material the tile has. Anything else is an IllegalArgumentException. The stamp cannot
 * be checked here: whoever takes tiles from a network must not let a sender claim a time in the future.
 */
public final class FarTileCodec {
	/** Version 1 was the plain arrays of the first stand-in; nothing was ever stored in it. */
	static final byte VERSION = 2;
	/** The most runs and materials a tile may have to be stored: far above anything real, and a bound on what decoding can be made to allocate. */
	static final int MAX_RUNS = 1 << 16, MAX_MATERIALS = 1 << 16;
	/** The longest a body can be: the header, every material at 8 bytes, every count at 3, every run at 2 + 2 + 3 + 1. */
	static final int MAX_BODY = 64 + MAX_MATERIALS * 8 + FarTile.COLUMNS * 3 + MAX_RUNS * 8;
	/** The longest an encoded tile can be. */
	static final int MAX_ENCODED = MAX_BODY + 8;
	/** Chosen by measurement; see the class comment. */
	static final int DEFLATE_LEVEL = 6;
	/** Passed as the level to store the body as it is. */
	static final int NOT_DEFLATED = -1;

	private static final int FLAG_DEFLATED = 1;
	/** Below this a body is not worth deflating. */
	private static final int SMALLEST_DEFLATED = 32;
	/** Deflate cannot shrink anything by more than this factor, so a body claiming more is a lie. */
	private static final long DEFLATE_BEST_RATIO = 1032;
	private static final int Y_MASK = 0x1FFF;

	/**
	 * What one thread reuses from tile to tile, so that encoding and decoding allocate only what they return. The store
	 * keeps its file buffers here too, one set a thread.
	 */
	static final class Scratch {
		byte[] counts = new byte[FarTile.COLUMNS * 3];
		byte[] bottoms = new byte[4096], heights = new byte[4096], materials = new byte[4096], lights = new byte[2048];
		byte[] body = new byte[8192];
		/** Where {@link #encode(FarTile, Scratch, int)} leaves its result. */
		byte[] packed = new byte[8192];
		/** For reading and writing a record of a region file. */
		byte[] io = new byte[8192];
		/** For writing one slot of a region file. */
		final byte[] slot = new byte[RegionFile.SLOT];
		final CRC32 crc = new CRC32();
		private final Deflater[] deflaters = new Deflater[10];
		private final Inflater inflater = new Inflater(true);
		private final Cursor header = new Cursor(), bottomsIn = new Cursor(), heightsIn = new Cursor(), materialsIn = new Cursor();

		static Scratch get() {
			return SCRATCH.get();
		}

		byte[] io(int size) {
			if (io.length < size)
				io = new byte[Math.max(size, io.length * 2)];
			return io;
		}

		private Deflater deflater(int level) {
			if (deflaters[level] == null)
				deflaters[level] = new Deflater(level, true);
			return deflaters[level];
		}

		private void room(int runs) {
			if (bottoms.length < runs * 2) {
				bottoms = new byte[runs * 2];
				heights = new byte[runs * 2];
			}
			if (materials.length < runs * 3)
				materials = new byte[runs * 3];
			if (lights.length < runs)
				lights = new byte[runs];
		}
	}

	private static final ThreadLocal<Scratch> SCRATCH = ThreadLocal.withInitial(Scratch::new);

	/** Reads varints out of part of an array, and refuses to read past its end. */
	private static final class Cursor {
		byte[] bytes;
		int at, end;

		void over(byte[] bytes, int from, int to) {
			this.bytes = bytes;
			at = from;
			end = to;
		}

		int one() {
			if (at >= end)
				throw new IllegalArgumentException("a far terrain tile's bytes end early");
			return bytes[at++] & 0xFF;
		}

		int varint() {
			int value = 0;
			for (int shift = 0; shift < 35; shift += 7) {
				int b = one();
				value |= (b & 0x7F) << shift;
				if (b < 0x80)
					return value;
			}
			throw new IllegalArgumentException("a number in a far terrain tile is too long");
		}

		long varlong() {
			long value = 0;
			for (int shift = 0; shift < 70; shift += 7) {
				int b = one();
				value |= (long) (b & 0x7F) << shift;
				if (b < 0x80)
					return value;
			}
			throw new IllegalArgumentException("a number in a far terrain tile is too long");
		}
	}

	private FarTileCodec() {}

	/** @throws IllegalArgumentException when the tile's runs are out of order, or it has more runs or materials than can be stored */
	public static byte[] encode(FarTile tile) {
		return encode(tile, DEFLATE_LEVEL);
	}

	/** The tile's bytes in an array of their own, at a deflate level of the caller's choosing: for tests and measurements. */
	static byte[] encode(FarTile tile, int level) {
		Scratch scratch = SCRATCH.get();
		// the length first: encoding may replace scratch.packed with a larger array
		int length = encode(tile, scratch, level);
		return Arrays.copyOf(scratch.packed, length);
	}

	/** @throws IllegalArgumentException when the bytes are not a tile this version can read */
	public static FarTile decode(byte[] bytes) {
		return decode(bytes, 0, bytes.length, SCRATCH.get());
	}

	/**
	 * Encodes into {@code scratch.packed}, allocating nothing once the scratch has grown to fit.
	 *
	 * @param level deflate's level, 0 to 9, or {@link #NOT_DEFLATED}
	 * @return how many bytes of scratch.packed are the tile
	 */
	static int encode(FarTile tile, Scratch scratch, int level) {
		int runCount = tile.runCount(), materialCount = tile.materialCount();
		if (runCount > MAX_RUNS || materialCount > MAX_MATERIALS)
			throw new IllegalArgumentException("a far terrain tile with " + runCount + " runs and " + materialCount + " materials is too large to store");
		long[] runs = tile.runs();
		int[] starts = tile.columnStarts();
		scratch.room(runCount);
		byte[] counts = scratch.counts, bottoms = scratch.bottoms, heights = scratch.heights, materials = scratch.materials, lights = scratch.lights;
		int countsEnd = 0, bottomsEnd = 0, heightsEnd = 0, materialsEnd = 0, lightsEnd = 0;

		for (int column = 0; column < FarTile.COLUMNS; column++) {
			int end = starts[column + 1], count = end - starts[column];
			if (count < 0 || end > runCount)
				throw new IllegalArgumentException("a far terrain tile's column starts are out of order");
			countsEnd = putVarint(counts, countsEnd, count);
			int reference = column == 0 ? -1 : (column & FarTile.SIZE - 1) != 0 ? column - 1 : column - FarTile.SIZE;
			int referenceEnd = reference < 0 ? 0 : starts[reference + 1], referenceCount = reference < 0 ? 0 : referenceEnd - starts[reference];
			int below = 0;
			for (int i = 0; i < count; i++) {
				long run = runs[end - 1 - i];
				int bottom = (int) run & Y_MASK, top = (int) (run >> 13) & Y_MASK, material = (int) (run >> 26) & 0xFFFF, light = (int) (run >> 42) & 0xFF;
				if (top <= bottom || bottom < below || material >= materialCount)
					throw new IllegalArgumentException("a far terrain tile's runs are out of order or name a material it lacks (column " + column + ")");
				int predictedBottom = below, predictedHeight = 1, predictedMaterial = -1, predictedLight = 0;
				if (i < referenceCount) {
					long beside = runs[referenceEnd - 1 - i];
					predictedBottom = (int) beside & Y_MASK;
					predictedHeight = ((int) (beside >> 13) & Y_MASK) - predictedBottom;
					predictedMaterial = (int) (beside >> 26) & 0xFFFF;
					predictedLight = (int) (beside >> 42) & 0xFF;
				}
				bottomsEnd = putVarint(bottoms, bottomsEnd, zigzag(bottom - predictedBottom));
				heightsEnd = putVarint(heights, heightsEnd, zigzag(top - bottom - predictedHeight));
				materialsEnd = putVarint(materials, materialsEnd, material == predictedMaterial ? 0 : material + 1);
				lights[lightsEnd++] = (byte) (light ^ predictedLight);
				below = top;
			}
		}

		int streams = countsEnd + bottomsEnd + heightsEnd + materialsEnd + lightsEnd;
		if (scratch.body.length < 64 + materialCount * 8 + streams)
			scratch.body = new byte[64 + materialCount * 8 + streams];
		byte[] body = scratch.body;
		int at = 0;
		body[at++] = (byte) tile.key().level();
		at = putVarint(body, at, zigzag(tile.key().x()));
		at = putVarint(body, at, zigzag(tile.key().z()));
		at = putVarlong(body, at, tile.stamp() << 1 ^ tile.stamp() >> 63);
		body[at++] = tile.kind();
		at = putVarint(body, at, materialCount);
		for (long material : tile.palette()) {
			int top = FarTile.topColour(material), side = FarTile.sideColour(material);
			body[at++] = (byte) FarTile.flags(material);
			body[at++] = (byte) (FarTile.emission(material) | (side == top ? 16 : 0));
			body[at++] = (byte) (top >> 16);
			body[at++] = (byte) (top >> 8);
			body[at++] = (byte) top;
			if (side != top) {
				body[at++] = (byte) (side >> 16);
				body[at++] = (byte) (side >> 8);
				body[at++] = (byte) side;
			}
		}
		at = putVarint(body, at, bottomsEnd);
		at = putVarint(body, at, heightsEnd);
		at = putVarint(body, at, materialsEnd);
		at = append(body, at, counts, countsEnd);
		at = append(body, at, bottoms, bottomsEnd);
		at = append(body, at, heights, heightsEnd);
		at = append(body, at, materials, materialsEnd);
		at = append(body, at, lights, lightsEnd);

		if (scratch.packed.length < at + 8)
			scratch.packed = new byte[at + 8];
		byte[] packed = scratch.packed;
		packed[0] = VERSION;
		if (level >= 0 && at >= SMALLEST_DEFLATED) {
			int head = putVarint(packed, 2, at);
			Deflater deflater = scratch.deflater(level);
			deflater.reset();
			deflater.setInput(body, 0, at);
			deflater.finish();
			// offered only as much room as would make it smaller than the body: if deflate cannot finish in that, it has not helped
			int deflated = deflater.deflate(packed, head, at + 2 - head);
			if (deflater.finished()) {
				packed[1] = FLAG_DEFLATED;
				return head + deflated;
			}
		}
		packed[1] = 0;
		System.arraycopy(body, 0, packed, 2, at);
		return at + 2;
	}

	/** Decodes the tile in part of an array. */
	static FarTile decode(byte[] bytes, int offset, int length, Scratch scratch) {
		try {
			return decodeChecked(bytes, offset, length, scratch);
		} catch (IndexOutOfBoundsException | NegativeArraySizeException e) {
			// every index is checked before it is used; this is here so that a mistake in those checks can still only ever be this
			throw new IllegalArgumentException("a far terrain tile's bytes are not what they say", e);
		}
	}

	private static FarTile decodeChecked(byte[] bytes, int offset, int length, Scratch scratch) {
		if (offset < 0 || length < 2 || length > bytes.length - offset || bytes[offset] != VERSION)
			throw new IllegalArgumentException("not a far terrain tile of a known version");
		int flags = bytes[offset + 1];
		if ((flags & ~FLAG_DEFLATED) != 0)
			throw new IllegalArgumentException("a far terrain tile with flags this version does not know");
		Cursor in = scratch.header;
		in.over(bytes, offset + 2, offset + length);
		if ((flags & FLAG_DEFLATED) != 0) {
			int size = in.varint(), deflated = in.end - in.at;
			if (size <= 0 || size > MAX_BODY || size > deflated * DEFLATE_BEST_RATIO)
				throw new IllegalArgumentException("a far terrain tile claims a size it cannot have");
			// one byte more than claimed, so that a body longer than it says is seen to be
			if (scratch.body.length < size + 1)
				scratch.body = new byte[size + 1];
			Inflater inflater = scratch.inflater;
			inflater.reset();
			inflater.setInput(bytes, in.at, deflated);
			int got = 0;
			try {
				while (!inflater.finished() && got <= size) {
					int more = inflater.inflate(scratch.body, got, size + 1 - got);
					if (more == 0 && (inflater.needsInput() || inflater.needsDictionary()))
						break;
					got += more;
				}
			} catch (DataFormatException e) {
				throw new IllegalArgumentException("a far terrain tile does not inflate", e);
			}
			if (!inflater.finished() || got != size || inflater.getRemaining() != 0)
				throw new IllegalArgumentException("a far terrain tile does not inflate to the size it claims (" + size + " claimed, " + got + " got from " + deflated
					+ " bytes, " + inflater.getRemaining() + " of them left over)");
			in.over(scratch.body, 0, size);
		}

		int level = in.one();
		int x = unzigzag(in.varint()), z = unzigzag(in.varint());
		long stampBits = in.varlong(), stamp = stampBits >>> 1 ^ -(stampBits & 1);
		int kind = in.one();
		if (level > FarTileKey.MAX_LEVEL || kind > FarTile.KIND_SEEN)
			throw new IllegalArgumentException("a far terrain tile of level " + level + " and kind " + kind);
		FarTileKey key = new FarTileKey(level, x, z);

		int materialCount = in.varint();
		// a material is at least five bytes
		if (materialCount < 0 || materialCount > MAX_MATERIALS || materialCount > (in.end - in.at) / 5)
			throw new IllegalArgumentException("a far terrain tile claims more materials than it has bytes for");
		long[] palette = new long[materialCount];
		for (int i = 0; i < materialCount; i++) {
			int materialFlags = in.one(), more = in.one();
			if ((more & ~31) != 0)
				throw new IllegalArgumentException("a far terrain tile's material is malformed");
			int top = in.one() << 16 | in.one() << 8 | in.one();
			int side = (more & 16) != 0 ? top : in.one() << 16 | in.one() << 8 | in.one();
			palette[i] = FarTile.material(top, side, materialFlags, more & 15);
		}

		int bottomsLength = in.varint(), heightsLength = in.varint(), materialsLength = in.varint();
		int[] starts = new int[FarTile.COLUMNS + 1];
		int runCount = 0;
		for (int column = 0; column < FarTile.COLUMNS; column++) {
			int count = in.varint();
			if (count < 0 || count > MAX_RUNS - runCount)
				throw new IllegalArgumentException("a far terrain tile claims too many runs");
			starts[column] = runCount;
			runCount += count;
		}
		starts[FarTile.COLUMNS] = runCount;
		// every run has at least a byte in each stream, and the streams are all that is left
		if (bottomsLength < runCount || heightsLength < runCount || materialsLength < runCount
			|| (long) bottomsLength + heightsLength + materialsLength + runCount != in.end - in.at)
			throw new IllegalArgumentException("a far terrain tile's streams do not fit its bytes");
		byte[] body = in.bytes;
		Cursor bottoms = scratch.bottomsIn, heights = scratch.heightsIn, materials = scratch.materialsIn;
		bottoms.over(body, in.at, in.at + bottomsLength);
		heights.over(body, bottoms.end, bottoms.end + heightsLength);
		materials.over(body, heights.end, heights.end + materialsLength);
		int light = materials.end;

		long[] runs = new long[runCount];
		for (int column = 0; column < FarTile.COLUMNS; column++) {
			int end = starts[column + 1], count = end - starts[column];
			int reference = column == 0 ? -1 : (column & FarTile.SIZE - 1) != 0 ? column - 1 : column - FarTile.SIZE;
			int referenceEnd = reference < 0 ? 0 : starts[reference + 1], referenceCount = reference < 0 ? 0 : referenceEnd - starts[reference];
			int below = 0;
			for (int i = 0; i < count; i++) {
				int predictedBottom = below, predictedHeight = 1, predictedMaterial = -1, predictedLight = 0;
				if (i < referenceCount) {
					long beside = runs[referenceEnd - 1 - i];
					predictedBottom = (int) beside & Y_MASK;
					predictedHeight = ((int) (beside >> 13) & Y_MASK) - predictedBottom;
					predictedMaterial = (int) (beside >> 26) & 0xFFFF;
					predictedLight = (int) (beside >> 42) & 0xFF;
				}
				// long, so that a hostile difference cannot wrap round into something that looks sound
				long bottom = (long) predictedBottom + unzigzag(bottoms.varint());
				long top = bottom + predictedHeight + unzigzag(heights.varint());
				int coded = materials.varint(), material = coded == 0 ? predictedMaterial : coded - 1;
				int lit = (body[light++] ^ predictedLight) & 0xFF;
				if (bottom < below || top <= bottom || top > Y_MASK || material < 0 || material >= materialCount)
					throw new IllegalArgumentException("a far terrain tile's runs are out of order, outside the world or name a material it lacks");
				runs[end - 1 - i] = bottom | top << 13 | (long) material << 26 | (long) lit << 42;
				below = (int) top;
			}
		}
		if (bottoms.at != bottoms.end || heights.at != heights.end || materials.at != materials.end)
			throw new IllegalArgumentException("a far terrain tile's streams are longer than its runs");
		return new FarTile(key, starts, runs, palette, stamp, (byte) kind);
	}

	/**
	 * Checks that a tile is what the contract says: column starts in order, each column's runs highest first without
	 * overlapping, every material in the palette, and few enough of each to store. The store checks what it is handed,
	 * since a malformed tile would otherwise fail much later, on another thread, when it is reduced or written.
	 *
	 * @throws IllegalArgumentException when it is not
	 */
	static void check(FarTile tile) {
		int runCount = tile.runCount(), materialCount = tile.materialCount();
		if (runCount > MAX_RUNS || materialCount > MAX_MATERIALS)
			throw new IllegalArgumentException("a far terrain tile with " + runCount + " runs and " + materialCount + " materials is too large to store");
		if (tile.kind() < FarTile.KIND_ROUGH || tile.kind() > FarTile.KIND_SEEN)
			throw new IllegalArgumentException("a far terrain tile of kind " + tile.kind());
		long[] runs = tile.runs();
		int[] starts = tile.columnStarts();
		for (int column = 0; column < FarTile.COLUMNS; column++) {
			int start = starts[column], end = starts[column + 1];
			if (end < start || end > runCount)
				throw new IllegalArgumentException("a far terrain tile's column starts are out of order");
			int above = Y_MASK + 1;
			for (int i = start; i < end; i++) {
				long run = runs[i];
				int bottom = (int) run & Y_MASK, top = (int) (run >> 13) & Y_MASK;
				if (top <= bottom || top > above || ((int) (run >> 26) & 0xFFFF) >= materialCount)
					throw new IllegalArgumentException("a far terrain tile's runs are out of order or name a material it lacks (column " + column + ")");
				above = bottom;
			}
		}
	}

	private static int zigzag(int value) {
		return value << 1 ^ value >> 31;
	}

	private static int unzigzag(int value) {
		return value >>> 1 ^ -(value & 1);
	}

	private static int putVarint(byte[] to, int at, int value) {
		while ((value & ~0x7F) != 0) {
			to[at++] = (byte) (value | 0x80);
			value >>>= 7;
		}
		to[at++] = (byte) value;
		return at;
	}

	private static int putVarlong(byte[] to, int at, long value) {
		while ((value & ~0x7FL) != 0) {
			to[at++] = (byte) (value | 0x80);
			value >>>= 7;
		}
		to[at++] = (byte) value;
		return at;
	}

	private static int append(byte[] to, int at, byte[] from, int length) {
		System.arraycopy(from, 0, to, at, length);
		return at + length;
	}
}
