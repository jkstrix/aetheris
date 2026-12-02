package com.comedymonkey.aetheris.far.store;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.BitSet;
import java.util.concurrent.atomic.AtomicLongArray;
import java.util.zip.CRC32;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.comedymonkey.aetheris.far.FarTile;
import com.comedymonkey.aetheris.far.FarTileKey;

/**
 * One file of the store: the tiles of one level in a square of {@link #SIDE} by SIDE tiles, so that a world is a few
 * thousand files and not a few million.
 *
 * <h2>The file</h2>
 * All numbers little-endian.
 * <pre>
 * bytes 0-63       the header: "WRFT", the format (2 bytes), the level (1 byte), a spare byte, the region's x and z
 *                  (4 bytes each), the rest zero
 * bytes 64-32831   one slot of 32 bytes for each tile, tile (x, z) of the region at index z * 32 + x:
 *                    where its record is, in sectors from the start of the file (4 bytes; 0 means no tile)
 *                    the length of the encoded tile in bytes (4)
 *                    the store's sequence number for the tile (8): what order tiles were taken in
 *                    the tile's stamp (8) and kind (1), 3 spare bytes
 *                    the CRC-32 of the 28 bytes before (4)
 * bytes 32832-     records, each starting on a sector of 64 bytes: the tile's x and z (4 bytes each), the CRC-32 of
 *                  the encoded tile (4), then the tile as {@link FarTileCodec} encodes it
 * </pre>
 *
 * <h2>Surviving a crash</h2>
 * A tile is never written over. Its new record goes into free sectors, and only when that is written is the tile's slot
 * pointed at it, in one write of 32 bytes; then the old record's sectors are free. A game killed at any moment leaves
 * each slot pointing at a whole old record or a whole new one. Nothing is forced to the disk except on closing, so a
 * power cut can do worse: lose a slot's update but not the record written over the old one's sectors later, or tear
 * the file anywhere. So nothing read is trusted. A slot must pass its checksum and point inside the file at sectors no
 * earlier slot claims, and a record must carry the tile's own coordinates and pass its checksum; whatever fails is
 * treated as a tile the store does not have, the slot is cleared, and whoever fills the store supplies it again. A file
 * whose header is not ours is moved aside and begun again. Opening never fails on what a file contains.
 *
 * <h2>Threads</h2>
 * The slots and the map of free sectors are guarded by this object's lock, which is held only to look a slot up, to
 * claim sectors or to point slots somewhere else (and write them), never while a record is read or written; records are read and
 * written at explicit positions, so any number of threads can be in the same file at once. A reader that loses a race
 * with a tile being replaced finds a record that fails its checks and looks the slot up again.
 * <p>
 * The file is opened and its slots read when first needed, and can be let go again ({@link #unloadIfIdle}); which
 * tiles the file has ({@link #has}) and of what kind ({@link #kind}) stays in memory throughout and takes no lock.
 *
 * <h2>Compaction (review FT1)</h2>
 * Replacing a tile frees its old sectors, and the next record that fits goes there, but what is left is holes. Closing
 * gives back the free end (FAR12); a file let go idle with enough of the rest in holes ({@link #wasteful}) is written
 * again whole, its live records one after another, into a file beside it, which is forced to the disk and then moved
 * over the old one in one step. Until that move the old file is untouched, and after it the new one is whole, so a game
 * killed or a power cut at any moment leaves one or the other. A record that fails its checks is left out, its tile
 * treated as one the file does not have, as a read would.
 */
final class RegionFile {
	private static final Logger LOGGER = LoggerFactory.getLogger("Aetheris");

	/** A region is 2^SHIFT tiles along each side. */
	static final int SHIFT = 5, SIDE = 1 << SHIFT, TILES = SIDE * SIDE;
	static final int FILE_HEADER = 64, SLOT = 32, SECTOR = 64, DATA_START = FILE_HEADER + TILES * SLOT, RECORD_HEADER = 12;
	private static final int MAGIC = 'W' | 'R' << 8 | 'F' << 16 | 'T' << 24;
	private static final short FORMAT = 1;
	private static final String PREFIX = "r.", SUFFIX = ".wrfar", COMPACTING = ".compacting";
	/** A file is compacted when it is let go with at least this many bytes of holes, and a quarter of its length or more. */
	static final int COMPACT_BYTES = 64 << 10;

	/** What the store knows of a tile without reading it. */
	record Meta(long seq, long stamp, byte kind) {}

	final int level, x, z;
	private final Path path;
	/** One bit a tile: whether the file has it. Set from the slots when they are read, and kept after they are let go. */
	private final AtomicLongArray present = new AtomicLongArray(TILES / 64);
	/**
	 * Two bits a tile: its kind (FarTile.KIND_*), kept beside {@link #present} and like it after the slots are let go, so
	 * that a tile's kind is known without reading the file (review FAR5): 256 bytes a region. Set before the tile's bit in
	 * present, so that whoever sees the tile there sees its kind.
	 */
	private final AtomicLongArray kinds2 = new AtomicLongArray(TILES * 2 / 64);

	// everything below is guarded by this object's lock
	private FileChannel channel;
	private int[] offsets, lengths;
	private long[] seqs, stamps;
	private byte[] kinds;
	private BitSet taken;
	/** How many reads and writes are in the file now; it is not let go while there are any. */
	private int users;
	private long lastUsedNanos;

	RegionFile(Path directory, int level, int x, int z) {
		this.level = level;
		this.x = x;
		this.z = z;
		path = directory.resolve(PREFIX + level + "." + x + "." + z + SUFFIX);
	}

	/** One number for a region, to look it up by. */
	static long id(int level, int regionX, int regionZ) {
		return (long) level << 54 | (regionX & 0x7FFFFFFL) << 27 | regionZ & 0x7FFFFFFL;
	}

	static long id(FarTileKey key) {
		return id(key.level(), key.x() >> SHIFT, key.z() >> SHIFT);
	}

	static int index(FarTileKey key) {
		return (key.z() & SIDE - 1) << SHIFT | key.x() & SIDE - 1;
	}

	/** The region a file's name says it is, as {level, x, z}, or null when the name is not a region file's. */
	static int[] parse(String name) {
		if (!name.startsWith(PREFIX) || !name.endsWith(SUFFIX))
			return null;
		String[] parts = name.substring(PREFIX.length(), name.length() - SUFFIX.length()).split("\\.");
		if (parts.length != 3)
			return null;
		try {
			int[] region = {Integer.parseInt(parts[0]), Integer.parseInt(parts[1]), Integer.parseInt(parts[2])};
			return region[0] < 0 || region[0] > FarTileKey.MAX_LEVEL ? null : region;
		} catch (NumberFormatException e) {
			return null;
		}
	}

	/** Whether the file has a tile at this index. Takes no lock and reads nothing; right once the slots have been read once. */
	boolean has(int index) {
		return (present.get(index >> 6) & 1L << index) != 0;
	}

	/**
	 * The kind of the tile at this index, or -1 when the file has none. Takes no lock and reads nothing; right once the
	 * slots have been read once.
	 */
	int kind(int index) {
		if (!has(index))
			return -1;
		return (int) (kinds2.get(index >> 5) >>> ((index & 31) << 1) & 3);
	}

	private void setKind(int index, byte kind) {
		int shift = (index & 31) << 1;
		long mask = 3L << shift, bits = (long) (kind & 3) << shift;
		for (;;) {
			long now = kinds2.get(index >> 5), next = now & ~mask | bits;
			if (now == next || kinds2.compareAndSet(index >> 5, now, next))
				return;
		}
	}

	private void setPresent(int index, boolean there) {
		long bit = 1L << index;
		for (;;) {
			long now = present.get(index >> 6), next = there ? now | bit : now & ~bit;
			if (now == next || present.compareAndSet(index >> 6, now, next))
				return;
		}
	}

	/** Each tile's sequence number, zero where there is none: for finding, on opening, which coarser tiles are out of date. */
	synchronized long[] sequences() throws IOException {
		load();
		long[] copy = new long[TILES];
		for (int i = 0; i < TILES; i++)
			if (offsets[i] != 0)
				copy[i] = seqs[i];
		return copy;
	}

	synchronized Meta meta(int index) throws IOException {
		if (!has(index))
			return null;
		load();
		return offsets[index] == 0 ? null : new Meta(seqs[index], stamps[index], kinds[index]);
	}

	/**
	 * Reads a tile.
	 *
	 * @param seqOut receives the tile's sequence number in its first place
	 * @return null when the file has no such tile, or what it has is damaged (and then it no longer has it)
	 */
	FarTile read(FarTileKey key, long[] seqOut, FarTileCodec.Scratch scratch) throws IOException {
		int index = index(key);
		if (!has(index))
			return null;
		for (int attempt = 0;; attempt++) {
			int offset, length;
			long seq;
			FileChannel file;
			synchronized (this) {
				load();
				offset = offsets[index];
				if (offset == 0)
					return null;
				length = lengths[index];
				seq = seqs[index];
				file = channel;
				users++;
			}
			String wrong;
			try {
				byte[] bytes = scratch.io(RECORD_HEADER + length);
				ByteBuffer record = ByteBuffer.wrap(bytes, 0, RECORD_HEADER + length).order(ByteOrder.LITTLE_ENDIAN);
				long position = (long) offset * SECTOR;
				while (record.hasRemaining()) {
					int read = file.read(record, position + record.position());
					if (read < 0)
						break;
				}
				scratch.crc.reset();
				scratch.crc.update(bytes, RECORD_HEADER, length);
				if (record.hasRemaining())
					wrong = "ends early";
				else if (record.getInt(0) != key.x() || record.getInt(4) != key.z())
					wrong = "is another tile's";
				else if (record.getInt(8) != (int) scratch.crc.getValue())
					wrong = "fails its checksum";
				else
					try {
						FarTile tile = FarTileCodec.decode(bytes, RECORD_HEADER, length, scratch);
						if (tile.key().equals(key)) {
							seqOut[0] = seq;
							return tile;
						}
						wrong = "decodes to another tile";
					} catch (IllegalArgumentException e) {
						wrong = "does not decode (" + e.getMessage() + ")";
					}
			} finally {
				synchronized (this) {
					users--;
					lastUsedNanos = System.nanoTime();
				}
			}
			synchronized (this) {
				// the tile was replaced while it was being read, and its old sectors given to another: read the new one
				load();
				if ((offsets[index] != offset || seqs[index] != seq) && attempt < 8)
					continue;
				LOGGER.warn("Far terrain tile {} in {} {}; it will be made again", key, path.getFileName(), wrong);
				if (offsets[index] == offset)
					clear(index);
				return null;
			}
		}
	}

	/**
	 * Tiles to be written to one region file in one go (review FAR6): their records laid out one after another, each
	 * from the start of a sector, so that they go to the file as one write. Reused by the thread that fills it.
	 */
	static final class Batch {
		byte[] records = new byte[64 << 10];
		/** Sectors the records take, all told. */
		int sectors;
		int count;
		FarTileKey[] keys = new FarTileKey[32];
		/** For each tile: its encoded length, and its record's first sector counted from the batch's start. */
		int[] lengths = new int[32], starts = new int[32];
		long[] seqs = new long[32], stamps = new long[32];
		byte[] kinds = new byte[32];
		/**
		 * Whether the tile at a place in the batch is still the one to keep, asked under the file's lock as its slot is about
		 * to be pointed at it; null for all of them. The store's answer is whether the tile is still the one it holds, so
		 * that a tile removed (review FT2) or replaced while its record was being written is not pointed at after it.
		 */
		java.util.function.IntPredicate current;

		void clear() {
			sectors = 0;
			count = 0;
			current = null;
			java.util.Arrays.fill(keys, null);
		}

		/**
		 * Lays out one tile's record after the others.
		 *
		 * @param bytes the encoded tile, in its first {@code length} bytes
		 */
		void add(FarTileKey key, byte[] bytes, int length, long seq, long stamp, byte kind, CRC32 crc) {
			if (count == keys.length) {
				int more = count * 2;
				keys = java.util.Arrays.copyOf(keys, more);
				lengths = java.util.Arrays.copyOf(lengths, more);
				starts = java.util.Arrays.copyOf(starts, more);
				seqs = java.util.Arrays.copyOf(seqs, more);
				stamps = java.util.Arrays.copyOf(stamps, more);
				kinds = java.util.Arrays.copyOf(kinds, more);
			}
			int recordSectors = (RECORD_HEADER + length + SECTOR - 1) / SECTOR, at = sectors * SECTOR, end = (sectors + recordSectors) * SECTOR;
			if (records.length < end)
				records = java.util.Arrays.copyOf(records, Math.max(end, records.length * 2));
			crc.reset();
			crc.update(bytes, 0, length);
			ByteBuffer.wrap(records, at, RECORD_HEADER).order(ByteOrder.LITTLE_ENDIAN).putInt(key.x()).putInt(key.z()).putInt((int) crc.getValue());
			System.arraycopy(bytes, 0, records, at + RECORD_HEADER, length);
			// the rest of the last sector is zero, not what an earlier batch left there
			java.util.Arrays.fill(records, at + RECORD_HEADER + length, end, (byte) 0);
			keys[count] = key;
			lengths[count] = length;
			starts[count] = sectors;
			seqs[count] = seq;
			stamps[count] = stamp;
			kinds[count] = kind;
			count++;
			sectors += recordSectors;
		}
	}

	/** For tests: run between a batch's records reaching the file and its slots, as a game killed there would be. */
	static volatile Runnable killedAfterRecords;

	/**
	 * Writes a tile, unless the file already has one for the key with a later sequence number. A batch of one.
	 *
	 * @param bytes the encoded tile, in its first {@code length} bytes
	 */
	void write(FarTileKey key, byte[] bytes, int length, long seq, long stamp, byte kind, FarTileCodec.Scratch scratch) throws IOException {
		Batch batch = new Batch();
		batch.add(key, bytes, length, seq, stamp, kind, scratch.crc);
		write(batch);
	}

	/**
	 * Writes a batch of tiles of this region (review FAR6), each unless the file already has one for its key with a later
	 * sequence number. The sectors for all of them are claimed in one go, so their records go to the file in one write;
	 * then the slots are pointed at them, the slots between the first and the last of them written in one write from
	 * the slots held in memory, which are what the file has; then the old records' sectors are free. Records first and
	 * slots after, as for one tile: a game killed at any moment leaves each slot pointing at a whole old record or a
	 * whole new one.
	 */
	void write(Batch batch) throws IOException {
		if (batch.count == 0)
			return;
		int start;
		FileChannel file;
		synchronized (this) {
			load();
			start = claim(batch.sectors);
			file = channel;
			users++;
		}
		boolean written = false;
		try {
			// to the end of the last record, not of its last sector: the file is never longer than what it holds needs
			int last = batch.count - 1, bytes = batch.starts[last] * SECTOR + RECORD_HEADER + batch.lengths[last];
			writeFully(file, ByteBuffer.wrap(batch.records, 0, bytes), (long) start * SECTOR);
			Runnable killed = killedAfterRecords;
			if (killed != null)
				killed.run();
			written = true;
		} finally {
			synchronized (this) {
				users--;
				lastUsedNanos = System.nanoTime();
				if (!written)
					taken.clear(start, start + batch.sectors);
				else
					point(batch, start);
			}
		}
	}

	/** Points the slots of a batch whose records are written from {@code start} at them. Called with the lock held. */
	private void point(Batch batch, int start) throws IOException {
		int first = TILES, last = -1, freed = 0;
		int[] olds = new int[batch.count], oldSectors = new int[batch.count];
		for (int i = 0; i < batch.count; i++) {
			int index = index(batch.keys[i]), recordStart = start + batch.starts[i];
			int recordSectors = (RECORD_HEADER + batch.lengths[i] + SECTOR - 1) / SECTOR;
			if (offsets[index] != 0 && seqs[index] > batch.seqs[i] || batch.current != null && !batch.current.test(i)) {
				// the file had, or has since been given, a later tile for this key; or the store has let this one go meanwhile
				taken.clear(recordStart, recordStart + recordSectors);
				continue;
			}
			if (offsets[index] != 0) {
				olds[freed] = offsets[index];
				oldSectors[freed++] = (RECORD_HEADER + lengths[index] + SECTOR - 1) / SECTOR;
			}
			offsets[index] = recordStart;
			lengths[index] = batch.lengths[i];
			seqs[index] = batch.seqs[i];
			stamps[index] = batch.stamps[i];
			kinds[index] = batch.kinds[i];
			first = Math.min(first, index);
			last = Math.max(last, index);
		}
		try {
			if (last >= first)
				writeSlots(first, last);
		} finally {
			// free the old records even if the slots could not be written: in memory the slots have moved on
			for (int i = 0; i < freed; i++)
				taken.clear(olds[i], olds[i] + oldSectors[i]);
			for (int i = 0; i < batch.count; i++) {
				int index = index(batch.keys[i]);
				if (offsets[index] == start + batch.starts[i]) {
					setKind(index, batch.kinds[i]);
					setPresent(index, true);
				}
			}
		}
	}

	/** Writes the slots from {@code first} to {@code last} as they are in memory, in one write. Called with the lock held. */
	private void writeSlots(int first, int last) throws IOException {
		if (first == last) {
			writeSlot(first);
			return;
		}
		FarTileCodec.Scratch scratch = FarTileCodec.Scratch.get();
		byte[] bytes = scratch.io((last - first + 1) * SLOT);
		java.util.Arrays.fill(bytes, 0, (last - first + 1) * SLOT, (byte) 0);
		ByteBuffer slots = ByteBuffer.wrap(bytes, 0, (last - first + 1) * SLOT).order(ByteOrder.LITTLE_ENDIAN);
		for (int index = first; index <= last; index++) {
			int at = (index - first) * SLOT;
			if (offsets[index] == 0)
				continue;
			slots.putInt(at, offsets[index]).putInt(at + 4, lengths[index]).putLong(at + 8, seqs[index]).putLong(at + 16, stamps[index]).put(at + 24, kinds[index]);
			slots.putInt(at + SLOT - 4, slotChecksum(bytes, at, scratch.crc));
		}
		writeFully(channel, slots, FILE_HEADER + (long) first * SLOT);
	}

	/**
	 * Removes tiles (review FT2): each at these indexes that the file has, unless it has a later one than {@code seq}.
	 * Their sectors are free, and the slots between the first and the last are written in one write.
	 *
	 * @return how many of them the file had
	 */
	synchronized int remove(int[] indexes, int count, long seq) throws IOException {
		load();
		int first = TILES, last = -1, gone = 0;
		for (int i = 0; i < count; i++) {
			int index = indexes[i];
			if (offsets[index] == 0 || seqs[index] > seq)
				continue;
			taken.clear(offsets[index], offsets[index] + (RECORD_HEADER + lengths[index] + SECTOR - 1) / SECTOR);
			offsets[index] = 0;
			lengths[index] = 0;
			seqs[index] = 0;
			setPresent(index, false);
			first = Math.min(first, index);
			last = Math.max(last, index);
			gone++;
		}
		if (last >= first)
			writeSlots(first, last);
		lastUsedNanos = System.nanoTime();
		return gone;
	}

	/** Each tile's stamp, and Long.MIN_VALUE where there is none: for finding the tiles to age out. */
	synchronized long[] stamps() throws IOException {
		load();
		long[] copy = new long[TILES];
		for (int i = 0; i < TILES; i++)
			copy[i] = offsets[i] != 0 ? stamps[i] : Long.MIN_VALUE;
		return copy;
	}

	/** Forgets a tile whose slot or record is damaged. Called with the lock held and the slots read. */
	private void clear(int index) {
		if (offsets[index] != 0)
			taken.clear(offsets[index], offsets[index] + (RECORD_HEADER + lengths[index] + SECTOR - 1) / SECTOR);
		offsets[index] = 0;
		lengths[index] = 0;
		seqs[index] = 0;
		setPresent(index, false);
		try {
			writeSlot(index);
		} catch (IOException e) {
			LOGGER.warn("Could not clear a damaged far terrain slot in {}", path.getFileName(), e);
		}
	}

	/** Finds free sectors and takes them: the first hole large enough, so that the file grows only when it has to. */
	private int claim(int sectors) {
		int from = taken.nextClearBit(DATA_START / SECTOR);
		for (;;) {
			int next = taken.nextSetBit(from);
			if (next < 0 || next - from >= sectors) {
				taken.set(from, from + sectors);
				return from;
			}
			from = taken.nextClearBit(next);
		}
	}

	private void writeSlot(int index) throws IOException {
		FarTileCodec.Scratch scratch = FarTileCodec.Scratch.get();
		ByteBuffer slot = ByteBuffer.wrap(scratch.slot).order(ByteOrder.LITTLE_ENDIAN);
		java.util.Arrays.fill(scratch.slot, (byte) 0);
		if (offsets[index] != 0) {
			slot.putInt(0, offsets[index]).putInt(4, lengths[index]).putLong(8, seqs[index]).putLong(16, stamps[index]).put(24, kinds[index]);
			slot.putInt(SLOT - 4, slotChecksum(scratch.slot, 0, scratch.crc));
		}
		writeFully(channel, slot, FILE_HEADER + (long) index * SLOT);
	}

	private static int slotChecksum(byte[] bytes, int at, CRC32 crc) {
		crc.reset();
		crc.update(bytes, at, SLOT - 4);
		return (int) crc.getValue();
	}

	/** Opens the file and reads its slots, if that has not been done. Called with the lock held. */
	private void load() throws IOException {
		if (offsets != null)
			return;
		// what a compaction that never finished left beside the file; the file itself is as it was before it began
		Files.deleteIfExists(path.resolveSibling(path.getFileName() + COMPACTING));
		FileChannel file = FileChannel.open(path, StandardOpenOption.CREATE, StandardOpenOption.READ, StandardOpenOption.WRITE);
		try {
			ByteBuffer head = ByteBuffer.allocate(DATA_START).order(ByteOrder.LITTLE_ENDIAN);
			long size = file.size();
			while (head.hasRemaining() && file.read(head, head.position()) > 0) {}
			// what the file was too short to give stays zero, which is a slot with no tile
			if (size >= FILE_HEADER && (head.getInt(0) != MAGIC || head.getShort(4) != FORMAT || head.get(6) != level || head.getInt(8) != x || head.getInt(12) != z)) {
				file.close();
				Path aside = path.resolveSibling(path.getFileName() + ".damaged");
				LOGGER.warn("{} is not a far terrain file this version wrote; moving it to {} and starting again", path.getFileName(), aside.getFileName());
				try {
					Files.move(path, aside, StandardCopyOption.REPLACE_EXISTING);
					file = FileChannel.open(path, StandardOpenOption.CREATE, StandardOpenOption.READ, StandardOpenOption.WRITE);
				} catch (IOException e) {
					file = FileChannel.open(path, StandardOpenOption.CREATE, StandardOpenOption.READ, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING);
				}
				size = 0;
				head = ByteBuffer.allocate(DATA_START).order(ByteOrder.LITTLE_ENDIAN);
			}
			if (size < FILE_HEADER) {
				// new, or killed before its header was whole: nothing in it can be trusted to be ours, so it starts empty
				head = ByteBuffer.allocate(DATA_START).order(ByteOrder.LITTLE_ENDIAN);
				head.putInt(0, MAGIC).putShort(4, FORMAT).put(6, (byte) level).putInt(8, x).putInt(12, z);
				head.position(0);
				writeFully(file, head, 0);
				size = DATA_START;
			} else if (size < DATA_START) {
				// cut short inside the slots: make them whole, the lost ones empty
				ByteBuffer rest = ByteBuffer.allocate((int) (DATA_START - size));
				writeFully(file, rest, size);
				size = DATA_START;
			}

			int[] newOffsets = new int[TILES], newLengths = new int[TILES];
			long[] newSeqs = new long[TILES], newStamps = new long[TILES];
			byte[] newKinds = new byte[TILES];
			BitSet newTaken = new BitSet();
			CRC32 crc = FarTileCodec.Scratch.get().crc;
			newTaken.set(0, DATA_START / SECTOR);
			ByteBuffer empty = null;
			for (int i = 0; i < TILES; i++) {
				int at = FILE_HEADER + i * SLOT;
				int offset = head.getInt(at), length = head.getInt(at + 4);
				boolean sound = false;
				if (offset != 0) {
					int sectors = length <= 0 || length > FarTileCodec.MAX_ENCODED ? 0 : (RECORD_HEADER + length + SECTOR - 1) / SECTOR;
					sound = sectors > 0 && head.getInt(at + SLOT - 4) == slotChecksum(head.array(), at, crc) && offset >= DATA_START / SECTOR
						&& (long) offset * SECTOR + RECORD_HEADER + length <= size && newTaken.get(offset, offset + sectors).isEmpty();
					if (sound) {
						newOffsets[i] = offset;
						newLengths[i] = length;
						newSeqs[i] = head.getLong(at + 8);
						newStamps[i] = head.getLong(at + 16);
						newKinds[i] = head.get(at + 24);
						newTaken.set(offset, offset + sectors);
						setKind(i, newKinds[i]);
					} else {
						// cleared on disk too, so that sectors it claims can never be confused with another tile's later
						if (empty == null)
							empty = ByteBuffer.allocate(SLOT);
						empty.position(0);
						writeFully(file, empty, at);
					}
				}
				setPresent(i, sound);
			}
			channel = file;
			offsets = newOffsets;
			lengths = newLengths;
			seqs = newSeqs;
			stamps = newStamps;
			kinds = newKinds;
			taken = newTaken;
			lastUsedNanos = System.nanoTime();
		} catch (IOException | RuntimeException e) {
			try {
				file.close();
			} catch (IOException ignored) {
				// the first failure is the one to report
			}
			throw e;
		}
	}

	synchronized boolean loaded() {
		return offsets != null;
	}

	/** Whether the holes in a file with these sectors taken are worth a compaction: enough bytes, and a quarter of it or more. */
	static boolean wasteful(BitSet taken) {
		long holes = (long) (taken.length() - taken.cardinality()) * SECTOR;
		return holes >= COMPACT_BYTES && holes * 4 >= keptLength(taken);
	}

	/** Whether the file is open with enough of it in holes to be compacted when it is let go. */
	synchronized boolean wasteful() {
		return taken != null && wasteful(taken);
	}

	/**
	 * Compacts the file and lets it go, if nothing has used it since the time given (System.nanoTime) and enough of it is
	 * holes; it opens again when needed. A compaction that fails leaves the file as it was.
	 *
	 * @return whether it was compacted
	 */
	synchronized boolean compactIfIdle(long sinceNanos) {
		if (offsets == null || users > 0 || lastUsedNanos - sinceNanos > 0 || !wasteful(taken))
			return false;
		boolean done = false;
		try {
			compact();
			done = true;
		} catch (IOException | RuntimeException e) {
			LOGGER.warn("Could not compact far terrain file {}; it is left as it was", path.getFileName(), e);
		}
		close(false);
		return done;
	}

	/** For tests: run when the compacted copy is whole and forced, before it is moved over the file. */
	static volatile Runnable killedBeforeSwap;

	/**
	 * Writes the file again with no holes: the header, the live records one after another in the order they lay, and
	 * slots pointing at them, into a file beside it, forced to the disk, then moved over it. Called with the lock held,
	 * the slots read and nothing reading or writing; the file is closed afterwards, and the slots held are then dropped.
	 */
	private void compact() throws IOException {
		Path temporary = path.resolveSibling(path.getFileName() + COMPACTING);
		FarTileCodec.Scratch scratch = FarTileCodec.Scratch.get();
		int[] newOffsets = new int[TILES];
		try (FileChannel out = FileChannel.open(temporary, StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
			ByteBuffer head = ByteBuffer.allocate(FILE_HEADER).order(ByteOrder.LITTLE_ENDIAN);
			head.putInt(0, MAGIC).putShort(4, FORMAT).put(6, (byte) level).putInt(8, x).putInt(12, z);
			writeFully(out, head, 0);
			// the records in the order they lie, so that the old file is read forwards
			long[] order = new long[TILES];
			int count = 0;
			for (int index = 0; index < TILES; index++)
				if (offsets[index] != 0)
					order[count++] = (long) offsets[index] << 32 | index;
			java.util.Arrays.sort(order, 0, count);
			int next = DATA_START / SECTOR;
			for (int i = 0; i < count; i++) {
				int index = (int) order[i], length = RECORD_HEADER + lengths[index];
				byte[] bytes = scratch.io(length);
				ByteBuffer record = ByteBuffer.wrap(bytes, 0, length).order(ByteOrder.LITTLE_ENDIAN);
				long position = (long) offsets[index] * SECTOR;
				while (record.hasRemaining() && channel.read(record, position + record.position()) > 0) {}
				scratch.crc.reset();
				scratch.crc.update(bytes, RECORD_HEADER, lengths[index]);
				int tileX = (x << SHIFT) + (index & SIDE - 1), tileZ = (z << SHIFT) + (index >> SHIFT);
				if (record.hasRemaining() || record.getInt(0) != tileX || record.getInt(4) != tileZ || record.getInt(8) != (int) scratch.crc.getValue()) {
					LOGGER.warn("Far terrain tile at {}, {} of level {} in {} is damaged; it is left out and will be made again", tileX, tileZ, level,
						path.getFileName());
					continue;
				}
				record.position(0);
				writeFully(out, record, (long) next * SECTOR);
				newOffsets[index] = next;
				next += (length + SECTOR - 1) / SECTOR;
			}
			byte[] slots = new byte[TILES * SLOT];
			ByteBuffer slot = ByteBuffer.wrap(slots).order(ByteOrder.LITTLE_ENDIAN);
			for (int index = 0; index < TILES; index++) {
				if (newOffsets[index] == 0)
					continue;
				int at = index * SLOT;
				slot.putInt(at, newOffsets[index]).putInt(at + 4, lengths[index]).putLong(at + 8, seqs[index]).putLong(at + 16, stamps[index])
					.put(at + 24, kinds[index]);
				slot.putInt(at + SLOT - 4, slotChecksum(slots, at, scratch.crc));
			}
			writeFully(out, slot, FILE_HEADER);
			out.force(true);
		} catch (IOException | RuntimeException e) {
			Files.deleteIfExists(temporary);
			throw e;
		}
		Runnable killed = killedBeforeSwap;
		if (killed != null)
			killed.run();
		channel.close();
		channel = null;
		try {
			Files.move(temporary, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
		} catch (IOException e) {
			Files.deleteIfExists(temporary);
			throw e;
		}
		// the tiles left out as damaged are tiles the file does not have
		for (int index = 0; index < TILES; index++)
			if (offsets[index] != 0 && newOffsets[index] == 0)
				setPresent(index, false);
	}

	/** Closes the file and drops its slots if nothing has used it since the time given (System.nanoTime). It opens again when needed. */
	synchronized boolean unloadIfIdle(long sinceNanos) {
		if (offsets == null || users > 0 || lastUsedNanos - sinceNanos > 0)
			return false;
		close(false);
		return true;
	}

	/**
	 * How long a file need be for what it holds: to the end of its last taken sector, and never shorter than its header and
	 * slots. The free sectors after that are what a closing gives back (review FAR12).
	 */
	static long keptLength(BitSet taken) {
		return Math.max(DATA_START, (long) taken.length() * SECTOR);
	}

	/**
	 * Closes the file, first giving back its free end: the free sectors after the last record, with one truncate. The lock
	 * is held and no record is moved, so no tile can be lost by it; with a read or write still under way (not the case when
	 * the file is let go idle) the file is left its length. Holes inside the file stay, until a compaction (FT1).
	 *
	 * @param force whether to wait until the disk has what was written
	 */
	synchronized void close(boolean force) {
		if (channel != null && taken != null && users == 0)
			try {
				long kept = keptLength(taken);
				if (channel.size() > kept)
					channel.truncate(kept);
			} catch (IOException e) {
				LOGGER.warn("Could not give back the free end of far terrain file {}", path.getFileName(), e);
			}
		if (channel != null)
			try {
				if (force)
					channel.force(false);
				channel.close();
			} catch (IOException e) {
				LOGGER.warn("Could not close far terrain file {}", path.getFileName(), e);
			}
		channel = null;
		offsets = lengths = null;
		seqs = stamps = null;
		kinds = null;
		taken = null;
	}

	private static void writeFully(FileChannel file, ByteBuffer from, long position) throws IOException {
		while (from.hasRemaining())
			position += file.write(from, position);
	}
}
