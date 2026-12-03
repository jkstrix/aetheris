package com.comedymonkey.aetheris.integration.far.capture;

import com.comedymonkey.aetheris.far.FarTile;
import com.comedymonkey.aetheris.far.FarTileKey;

import io.netty.buffer.Unpooled;
import it.unimi.dsi.fastutil.objects.Reference2IntOpenHashMap;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerRO;

/**
 * Makes a chunk's level-0 tile from a {@link ChunkSnapshot}. Runs on a worker thread; everything it needs between
 * chunks is in a {@link Scratch} that the thread keeps.
 * <p>
 * The cost is one look at each block of each section that is not all air, and the look is kept cheap. Asking the
 * game's block container for one block at a time checks the position, finds the block's bits and looks its state up in
 * the section's palette, 4096 times over. Instead the container is written out once in the form the game sends it to
 * clients in (its palette as a short list of block state numbers, then its packed bits), and read back here: each
 * palette entry is turned into a token once, and the bits are unpacked straight into tokens. The container read is the
 * snapshot's own copy, so writing it out disturbs nothing.
 */
public final class ChunkTiles {
	private ChunkTiles() {}

	/** One worker thread's working space. */
	public static final class Scratch implements TileBuilder.Biomes {
		final TileBuilder builder = new TileBuilder();
		final int[] tokens = new int[4096];
		private final int[] paletteTokens = new int[256];
		private final FriendlyByteBuf written = new FriendlyByteBuf(Unpooled.buffer(8192));
		private final Reference2IntOpenHashMap<BlockState> known = new Reference2IntOpenHashMap<>();
		private FarMaterials materials;
		private ChunkSnapshot snapshot;
		private Holder<Biome> lastBiome;
		private int lastBiomeIndex;

		public Scratch() {
			known.defaultReturnValue(-1);
		}

		/** The tables are one set of materials' tokens; another set starts them again. */
		private void use(FarMaterials materials, ChunkSnapshot snapshot) {
			if (this.materials != materials) {
				this.materials = materials;
				known.clear();
				lastBiome = null;
			}
			this.snapshot = snapshot;
		}

		@Override
		public int biome(int x, int y, int z) {
			int section = Math.max(0, Math.min(snapshot.sectionCount - 1, (y >> 4) - snapshot.minSection));
			PalettedContainerRO<Holder<Biome>> cells = snapshot.biomes[section];
			// (beside the chunk only while tints are blended: the neighbour's, or the nearest column of this chunk's)
			if ((x | z) >>> 4 != 0) {
				int dx = x >> 4, dz = z >> 4;
				PalettedContainerRO<Holder<Biome>>[] beside = dx < -1 || dx > 1 || dz < -1 || dz > 1 ? null : snapshot.around[(dz + 1) * 3 + dx + 1];
				if (beside != null) {
					cells = beside[section];
					x &= 15;
					z &= 15;
				} else {
					x = Math.max(0, Math.min(15, x));
					z = Math.max(0, Math.min(15, z));
				}
			}
			Holder<Biome> biome = cells.get(x >> 2, (y & 15) >> 2, z >> 2);
			if (biome != lastBiome) {
				lastBiome = biome;
				lastBiomeIndex = materials.biomeIndex(biome);
			}
			return lastBiomeIndex;
		}

		private int token(BlockState state) {
			int token = known.getInt(state);
			if (token < 0) {
				token = materials.token(state);
				known.put(state, token);
			}
			return token;
		}
	}

	/** The snapshot's chunk as a tile, with the snapshot's stamp and kind. */
	public static FarTile build(ChunkSnapshot snapshot, FarMaterials materials, Scratch scratch) {
		scratch.use(materials, snapshot);
		TileBuilder builder = scratch.builder;
		int minY = snapshot.minSection << 4;
		builder.begin(minY, minY + (snapshot.sectionCount << 4), snapshot.light, scratch);
		int[] tokens = scratch.tokens;
		for (int section = snapshot.sectionCount - 1; section >= 0; section--) {
			PalettedContainer<BlockState> states = snapshot.states[section];
			if (states == null) {
				builder.emptySection();
				continue;
			}
			int all = read(states, scratch);
			if (all == 0) {
				// blocks, but none that far terrain keeps
				builder.emptySection();
				continue;
			}
			if (all > 0)
				java.util.Arrays.fill(tokens, all);
			builder.section(tokens);
		}
		FarTile tile = builder.finish(new FarTileKey(0, snapshot.chunkX, snapshot.chunkZ), snapshot.stamp, snapshot.kind, snapshot.hasSky, materials::material);
		scratch.snapshot = null;
		return tile;
	}

	/**
	 * Turns a section's blocks into tokens, in the game's order (index {@code y << 8 | z << 4 | x}).
	 * <p>
	 * The form read is the one PalettedContainer.write produces: a byte saying how many bits a block takes; then, by
	 * that number, one block state number (0 bits: the whole section is that state), a counted list of block state
	 * numbers that the bits index (1 to 8 bits), or nothing (more: the bits are block state numbers themselves); then a
	 * counted list of 64-bit words, each holding as many whole blocks as fit, lowest bits first.
	 *
	 * @return -1 when the scratch's tokens were filled in; otherwise the one token every block of the section has
	 */
	static int read(PalettedContainer<BlockState> states, Scratch scratch) {
		FriendlyByteBuf written = scratch.written;
		written.clear();
		states.write(written);
		int bits = written.readByte();
		if (bits == 0)
			return scratch.token(Block.stateById(written.readVarInt()));
		int[] tokens = scratch.tokens;
		int perWord = 64 / bits;
		long mask = (1L << bits) - 1;
		int i = 0;
		if (bits <= 8) {
			int[] palette = scratch.paletteTokens;
			int count = written.readVarInt();
			for (int entry = 0; entry < count; entry++)
				palette[entry] = scratch.token(Block.stateById(written.readVarInt()));
			java.util.Arrays.fill(palette, count, 1 << bits, 0);
			for (int words = written.readVarInt(); words > 0 && i < 4096; words--) {
				long word = written.readLong();
				for (int n = Math.min(perWord, 4096 - i); n > 0; n--) {
					tokens[i++] = palette[(int) (word & mask)];
					word >>>= bits;
				}
			}
		} else {
			int lastId = -1, lastToken = 0;
			for (int words = written.readVarInt(); words > 0 && i < 4096; words--) {
				long word = written.readLong();
				for (int n = Math.min(perWord, 4096 - i); n > 0; n--) {
					int id = (int) (word & mask);
					if (id != lastId) {
						lastId = id;
						lastToken = scratch.token(Block.stateById(id));
					}
					tokens[i++] = lastToken;
					word >>>= bits;
				}
			}
		}
		// a container that wrote fewer blocks than a section holds is not one this knows how to read
		if (i != 4096)
			throw new IllegalStateException("a section of " + i + " blocks at " + bits + " bits a block");
		return -1;
	}

	/**
	 * What each palette entry of the tile just built stands for, in a form another side of a connection can colour
	 * again (see {@link TileRecolour}): the block state's and the biome's numbers in the game's registries, which a
	 * server and the clients joined to it share.
	 */
	public static long[] identities(Scratch scratch, FarMaterials materials, Registry<Biome> biomeRegistry) {
		long[] keys = scratch.builder.lastPaletteKeys();
		for (int i = 0; i < keys.length; i++) {
			int biome = (int) (keys[i] >>> 32) - 1;
			int biomeId = biome < 0 ? -1 : biomeRegistry.getId(materials.biome(biome).value());
			keys[i] = TileRecolour.identity(Block.getId(materials.state((int) keys[i])), biomeId);
		}
		return keys;
	}
}
