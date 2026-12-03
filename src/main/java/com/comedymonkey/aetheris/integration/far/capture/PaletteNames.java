package com.comedymonkey.aetheris.integration.far.capture;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

import javax.annotation.Nullable;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.comedymonkey.aetheris.far.FarTile;

import it.unimi.dsi.fastutil.longs.Long2LongMap;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;

/**
 * What the palette entries a client's textures have made stand for, by name, kept on disk, so that far terrain already
 * stored can be coloured again after the textures change (the rest of open item FG1).
 * <p>
 * A tile holds colours, not the blocks they were taken from, and the store holds tiles; a tile made with one resource
 * pack's textures cannot by itself be given another's. But every palette entry a client's capture makes is made from a
 * block state and a biome by its materials (FarMaterials), and a coarser tile's entries are its children's, so, as a
 * server does for its clients (PaletteIdentities, review FS1), this answers for an entry instead of for a tile: it keeps,
 * for each entry seen made, the block state and biome it was made from. Unlike a server's, these are kept by name (the
 * block's registry name with its state's properties, the biome's key), which mean the same from one game to the next,
 * and kept in one file for the whole game directory, since entries are a property of the textures and not of a world.
 * <p>
 * When the materials change (textures read for a world, or read again after a resource reload) {@link #recolourWith}
 * works out, for every entry known, the entry the same block and biome make now, and keeps those that differ;
 * {@link #recolour} then gives any tile read from a store those entries in place of the old. While nothing differs (the
 * textures are the ones the stored tiles were made with) a tile is handed on untouched, at the cost of one look at an
 * empty table.
 * <p>
 * What is not coloured again: tiles stored before this was kept (their entries were never named; they take the new
 * colours when captured again), tiles a server sent without saying what their entries stand for, and entries that are
 * a blend of several biomes' tints (FG2's blending, off by default), which no one block and biome make. Where two blocks
 * made the same entry (planks and the stairs and slabs of the same wood, drawn with one texture), the first seen is
 * kept for it, so a resource pack that gives them different textures colours both as the first.
 * <p>
 * Safe from any thread. Bounded: at most {@link #MOST_ENTRIES} entries. Uses only the game's common classes, so it may
 * run inside a singleplayer game's server; a dedicated server makes none.
 */
public final class PaletteNames {
	private static final Logger LOGGER = LoggerFactory.getLogger("Aetheris");
	static final int MOST_ENTRIES = 1 << 16;
	/** The file's first four bytes, and the version of what follows. */
	private static final int MAGIC = 0x41455046, VERSION = 1;

	private final Path file;
	/** Held while writing the file, so that two saves do not write it at once. */
	private final Object saving = new Object();
	// guarded by this
	private final Long2LongOpenHashMap byEntry = new Long2LongOpenHashMap();
	private final List<String> stateNames = new ArrayList<>(), biomeNames = new ArrayList<>();
	private final Object2IntOpenHashMap<String> stateNumbers = new Object2IntOpenHashMap<>(), biomeNumbers = new Object2IntOpenHashMap<>();
	private boolean dirty;
	/** Each old entry that the materials in use now make otherwise, with what they make. Never changed once published. */
	private volatile Long2LongOpenHashMap changed = new Long2LongOpenHashMap();

	/** @param file where the names are kept; null for nowhere (tests) */
	public PaletteNames(@Nullable Path file) {
		this.file = file;
		stateNumbers.defaultReturnValue(-1);
		biomeNumbers.defaultReturnValue(-1);
		byEntry.defaultReturnValue(0);
	}

	// ---- what an entry stands for

	/** An identity as kept: the state's number in the low half, the biome's number plus one (0 for none) in the high half. */
	private static long identity(int state, int biome) {
		return (long) (biome + 1) << 32 | state & 0xFFFFFFFFL;
	}

	/**
	 * A tile just built from these materials, with what each of its palette entries was made from (the builder's
	 * lastPaletteKeys: the material's number, and the biome's number plus one). An entry the materials would not make
	 * from that material and biome alone (a blend of tints) is not taken.
	 */
	public void record(FarTile tile, long[] keys, FarMaterials materials) {
		int count = Math.min(keys.length, tile.materialCount());
		for (int i = 0; i < count; i++) {
			long entry = tile.material(i);
			if (known(entry))
				continue;
			int material = (int) keys[i], biome = (int) (keys[i] >>> 32) - 1;
			try {
				if (materials.material(material, biome) == entry)
					record(entry, materials.state(material), biome < 0 ? null : materials.biome(biome));
			} catch (RuntimeException e) {
				// a material these materials do not have: nothing to name
			}
		}
	}

	/** One entry and the block state and biome it was made from (the biome null for a material no biome colours). */
	public void record(long entry, BlockState state, @Nullable Holder<Biome> biome) {
		if (state == null || state.isAir() || known(entry))
			return;
		String biomeName = null;
		if (biome != null) {
			Optional<ResourceKey<Biome>> key = biome.unwrapKey();
			// a biome without a name cannot be found again
			if (key.isEmpty())
				return;
			biomeName = key.get().location().toString();
		}
		String stateName = stateName(state);
		synchronized (this) {
			if (byEntry.containsKey(entry) || byEntry.size() >= MOST_ENTRIES)
				return;
			byEntry.put(entry, identity(number(stateName, stateNames, stateNumbers), biomeName == null ? -1 : number(biomeName, biomeNames, biomeNumbers)));
			dirty = true;
		}
	}

	private synchronized boolean known(long entry) {
		return byEntry.containsKey(entry);
	}

	private static int number(String name, List<String> names, Object2IntOpenHashMap<String> numbers) {
		int number = numbers.getInt(name);
		if (number < 0) {
			number = names.size();
			names.add(name);
			numbers.put(name, number);
		}
		return number;
	}

	public synchronized int size() {
		return byEntry.size();
	}

	/** The block state and biome names an entry was made from, or null for an entry not known. For tests and the overlay. */
	synchronized String[] names(long entry) {
		if (!byEntry.containsKey(entry))
			return null;
		long identity = byEntry.get(entry);
		int biome = (int) (identity >>> 32) - 1;
		return new String[] { stateNames.get((int) identity), biome < 0 ? null : biomeNames.get(biome) };
	}

	// ---- colouring again

	/**
	 * Works out, for every entry known, what the same block state and biome make with these materials, and from now on
	 * gives tiles the entries that differ ({@link #recolour}). A block or biome these materials or this world do not know
	 * leaves its entry as it is. Every block state is looked at once, so this is for a thread that can wait.
	 *
	 * @param biomes the world's biomes, to find biomes by name in
	 * @return whether what tiles are given has changed
	 */
	public boolean recolourWith(FarMaterials materials, Registry<Biome> biomes) {
		long[] entries, identities;
		String[] states, biomeList;
		synchronized (this) {
			entries = byEntry.keySet().toLongArray();
			identities = new long[entries.length];
			for (int i = 0; i < entries.length; i++)
				identities[i] = byEntry.get(entries[i]);
			states = stateNames.toArray(String[]::new);
			biomeList = biomeNames.toArray(String[]::new);
		}
		BlockState[] stateOf = new BlockState[states.length];
		boolean[] stateTried = new boolean[states.length];
		@SuppressWarnings("unchecked")
		Holder<Biome>[] biomeOf = (Holder<Biome>[]) new Holder<?>[biomeList.length];
		boolean[] biomeTried = new boolean[biomeList.length];
		Long2LongOpenHashMap now = new Long2LongOpenHashMap();
		for (int i = 0; i < entries.length; i++) {
			int state = (int) identities[i], biome = (int) (identities[i] >>> 32) - 1;
			if (!stateTried[state]) {
				stateTried[state] = true;
				stateOf[state] = parseState(states[state]);
			}
			if (stateOf[state] == null)
				continue;
			Holder<Biome> holder = null;
			if (biome >= 0) {
				if (!biomeTried[biome]) {
					biomeTried[biome] = true;
					ResourceLocation name = ResourceLocation.tryParse(biomeList[biome]);
					biomeOf[biome] = name == null ? null : biomes.getHolder(ResourceKey.create(Registries.BIOME, name)).orElse(null);
				}
				holder = biomeOf[biome];
				if (holder == null)
					continue;
			}
			try {
				long made = materials.material(stateOf[state], holder);
				if (made != entries[i])
					now.put(entries[i], made);
			} catch (RuntimeException e) {
				// a mod's colour code that will not answer for this block: its tiles keep their colours
			}
		}
		boolean differs = !now.equals(changed);
		changed = now;
		return differs;
	}

	/** How many entries tiles are given anew at present. */
	public int changedCount() {
		return changed.size();
	}

	/**
	 * The tile with the entries the materials in use make now in place of those they made when it was stored; the tile
	 * itself when none differs (the usual case by far), or null for null.
	 */
	public FarTile recolour(FarTile tile) {
		Long2LongOpenHashMap changed = this.changed;
		if (tile == null || changed.isEmpty())
			return tile;
		long[] palette = null;
		for (int i = 0; i < tile.materialCount(); i++) {
			long was = tile.material(i), now = changed.getOrDefault(was, was);
			if (now != was) {
				if (palette == null)
					palette = tile.palette().clone();
				palette[i] = now;
			}
		}
		return palette == null ? tile : new FarTile(tile.key(), tile.columnStarts(), tile.runs(), palette, tile.stamp(), tile.kind());
	}

	// ---- names

	/** A block state as a name that means the same in another game: the block's registry name, and its properties where it is not the block's usual state. */
	static String stateName(BlockState state) {
		Block block = state.getBlock();
		StringBuilder name = new StringBuilder(BuiltInRegistries.BLOCK.getKey(block).toString());
		if (state != block.defaultBlockState()) {
			char before = '[';
			for (Property<?> property : state.getProperties()) {
				name.append(before).append(property.getName()).append('=').append(valueName(state, property));
				before = ',';
			}
			name.append(']');
		}
		return name.toString();
	}

	private static <T extends Comparable<T>> String valueName(BlockState state, Property<T> property) {
		return property.getName(state.getValue(property));
	}

	/** The block state a name from {@link #stateName} stands for, or null for a block this game does not have. */
	static BlockState parseState(String name) {
		int bracket = name.indexOf('[');
		ResourceLocation id = ResourceLocation.tryParse(bracket < 0 ? name : name.substring(0, bracket));
		if (id == null)
			return null;
		Optional<Block> block = BuiltInRegistries.BLOCK.getOptional(id);
		if (block.isEmpty())
			return null;
		BlockState state = block.get().defaultBlockState();
		if (state.isAir())
			return null;
		if (bracket >= 0 && name.endsWith("]"))
			for (String pair : name.substring(bracket + 1, name.length() - 1).split(",")) {
				int equals = pair.indexOf('=');
				Property<?> property = equals < 0 ? null : block.get().getStateDefinition().getProperty(pair.substring(0, equals));
				// a property the block no longer has, or a value it no longer takes: the rest of the state still holds
				if (property != null)
					state = with(state, property, pair.substring(equals + 1));
			}
		return state;
	}

	private static <T extends Comparable<T>> BlockState with(BlockState state, Property<T> property, String value) {
		return property.getValue(value).map(v -> state.setValue(property, v)).orElse(state);
	}

	// ---- the file

	/**
	 * Reads what an earlier game kept, adding it to what is known (an entry known already keeps what it is known as). A
	 * file that is not there is nothing; one that cannot be read is logged and left, to be written over at the next save.
	 */
	public void load() {
		if (file == null)
			return;
		try (InputStream raw = Files.newInputStream(file); DataInputStream in = new DataInputStream(new BufferedInputStream(new GZIPInputStream(raw)))) {
			if (in.readInt() != MAGIC || in.readUnsignedByte() != VERSION)
				throw new IOException("not a file of far terrain's palette names of a known version");
			String[] states = names(in), biomes = names(in);
			int count = in.readInt();
			if (count < 0 || count > MOST_ENTRIES)
				throw new IOException(count + " entries");
			long[] entries = new long[count];
			int[] stateOf = new int[count], biomeOf = new int[count];
			for (int i = 0; i < count; i++) {
				entries[i] = in.readLong();
				stateOf[i] = in.readInt();
				biomeOf[i] = in.readInt();
				if (stateOf[i] < 0 || stateOf[i] >= states.length || biomeOf[i] < -1 || biomeOf[i] >= biomes.length)
					throw new IOException("an entry names what the file does not have");
			}
			synchronized (this) {
				for (int i = 0; i < count && byEntry.size() < MOST_ENTRIES; i++)
					if (!byEntry.containsKey(entries[i]))
						byEntry.put(entries[i], identity(number(states[stateOf[i]], stateNames, stateNumbers),
							biomeOf[i] < 0 ? -1 : number(biomes[biomeOf[i]], biomeNames, biomeNumbers)));
			}
		} catch (NoSuchFileException e) {
			// nothing kept yet
		} catch (IOException | RuntimeException e) {
			LOGGER.warn("Far terrain: could not read what stored colours stand for from {}; tiles stored so far keep their colours", file, e);
		}
	}

	private static String[] names(DataInputStream in) throws IOException {
		int count = in.readInt();
		if (count < 0 || count > MOST_ENTRIES)
			throw new IOException(count + " names");
		String[] names = new String[count];
		for (int i = 0; i < count; i++)
			names[i] = in.readUTF();
		return names;
	}

	/** Whether something has been learnt since the last save. */
	public synchronized boolean dirty() {
		return dirty;
	}

	/**
	 * Writes what is known, if anything has been learnt since it was last written: to a file beside the real one, then
	 * put in its place, so that a game stopped half way leaves the file as it was. Any thread; saves do not overlap.
	 */
	public void save() {
		if (file == null)
			return;
		// (what is written is taken inside the lock too, so that a save that took less never writes after one that took more)
		synchronized (saving) {
			save(file);
		}
	}

	private void save(Path file) {
		String[] states, biomes;
		long[] entries, identities;
		synchronized (this) {
			if (!dirty)
				return;
			dirty = false;
			states = stateNames.toArray(String[]::new);
			biomes = biomeNames.toArray(String[]::new);
			entries = new long[byEntry.size()];
			identities = new long[entries.length];
			int i = 0;
			for (Long2LongMap.Entry entry : byEntry.long2LongEntrySet()) {
				entries[i] = entry.getLongKey();
				identities[i++] = entry.getLongValue();
			}
		}
		Path partial = file.resolveSibling(file.getFileName() + ".partial");
		try {
			Files.createDirectories(file.getParent());
			try (OutputStream raw = Files.newOutputStream(partial);
				DataOutputStream out = new DataOutputStream(new BufferedOutputStream(new GZIPOutputStream(raw)))) {
				out.writeInt(MAGIC);
				out.writeByte(VERSION);
				out.writeInt(states.length);
				for (String name : states)
					out.writeUTF(name);
				out.writeInt(biomes.length);
				for (String name : biomes)
					out.writeUTF(name);
				out.writeInt(entries.length);
				for (int i = 0; i < entries.length; i++) {
					out.writeLong(entries[i]);
					out.writeInt((int) identities[i]);
					out.writeInt((int) (identities[i] >>> 32) - 1);
				}
			}
			try {
				Files.move(partial, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
			} catch (AtomicMoveNotSupportedException e) {
				Files.move(partial, file, StandardCopyOption.REPLACE_EXISTING);
			}
		} catch (IOException e) {
			synchronized (this) {
				dirty = true;
			}
			LOGGER.warn("Far terrain: could not keep what stored colours stand for in {}", file, e);
		}
	}
}
