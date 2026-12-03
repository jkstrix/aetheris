package com.comedymonkey.aetheris.integration.far.capture;

import java.util.Optional;

import com.mojang.serialization.Codec;

import net.minecraft.SharedConstants;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerRO;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.chunk.storage.ChunkStorage;
import net.minecraft.world.level.lighting.LayerLightEventListener;
import net.minecraft.world.level.lighting.LevelLightEngine;

/**
 * A copy of what far terrain needs of one chunk, which a worker thread can read while the game carries on changing the
 * chunk: the block states of each section that is not all air, each section's biomes, and the light.
 * <p>
 * This is how the game itself lets its chunk meshing threads read a chunk (RenderChunk): the thread that owns the
 * chunk copies each section's block container, which is a copy of a few kilobytes, and only the copy crosses to the
 * worker. The light is copied the same way the game copies it to save a chunk or send it to a client. Biome
 * containers are not copied: the game never changes one once a section holds it, it puts a new one in its place.
 * <p>
 * A copy is filled either from a chunk in the world ({@link #fill}, on the thread that owns the chunk) or from a
 * chunk's saved data ({@link #fillSaved}, on any thread: nothing in the world is touched). Copies are reused.
 */
public final class ChunkSnapshot {
	private static final Codec<PalettedContainer<BlockState>> STATES = PalettedContainer.codecRW(Block.BLOCK_STATE_REGISTRY, BlockState.CODEC,
		PalettedContainer.Strategy.SECTION_STATES, Blocks.AIR.defaultBlockState());
	private static final int COMPOUND = Tag.TAG_COMPOUND, BYTE_ARRAY = Tag.TAG_BYTE_ARRAY;

	int chunkX, chunkZ;
	/** The world's lowest section's y, and how many sections it has. */
	int minSection, sectionCount;
	boolean hasSky;
	long stamp;
	byte kind;
	/** Per section from the lowest: its blocks, or null where it is all air. */
	PalettedContainer<BlockState>[] states = stateArray(0);
	PalettedContainerRO<Holder<Biome>>[] biomes = biomeArray(0);
	Registry<Biome> biomeRegistry;
	/**
	 * While far terrain's tints are blended (TileBuilder.BLEND_TINTS): the biomes of the eight chunks round this one, per
	 * section, by (dz + 1) * 3 + dx + 1, with null for a chunk that was not loaded (and always for a saved chunk, whose
	 * neighbours are not read). Their containers, like this chunk's, are never changed once a section holds them.
	 */
	final PalettedContainerRO<Holder<Biome>>[][] around = biomeRows(9);
	final LightColumns light = new LightColumns();

	// the biome codec is made from a world's registry; kept for as long as the same registry comes back
	private Registry<Biome> codecRegistry;
	private Codec<PalettedContainerRO<Holder<Biome>>> biomeCodec;

	@SuppressWarnings("unchecked")
	private static PalettedContainer<BlockState>[] stateArray(int count) {
		return (PalettedContainer<BlockState>[]) new PalettedContainer<?>[count];
	}

	@SuppressWarnings("unchecked")
	private static PalettedContainerRO<Holder<Biome>>[][] biomeRows(int count) {
		return (PalettedContainerRO<Holder<Biome>>[][]) new PalettedContainerRO<?>[count][];
	}

	@SuppressWarnings("unchecked")
	private static PalettedContainerRO<Holder<Biome>>[] biomeArray(int count) {
		return (PalettedContainerRO<Holder<Biome>>[]) new PalettedContainerRO<?>[count];
	}

	private void size(int chunkX, int chunkZ, int minSection, int sectionCount, boolean hasSky, Registry<Biome> biomeRegistry, long stamp, byte kind) {
		this.chunkX = chunkX;
		this.chunkZ = chunkZ;
		this.minSection = minSection;
		this.sectionCount = sectionCount;
		this.hasSky = hasSky;
		this.biomeRegistry = biomeRegistry;
		this.stamp = stamp;
		this.kind = kind;
		if (states.length != sectionCount) {
			states = stateArray(sectionCount);
			biomes = biomeArray(sectionCount);
		}
		java.util.Arrays.fill(around, null);
		light.reset(minSection, sectionCount + 1, hasSky);
	}

	/**
	 * Fills the copy from block and biome containers that nothing else will change, lowest section first, with null for a
	 * section that is all air. The light starts absent throughout and is written through {@link #light}. For tools and
	 * tests that have a chunk's data from somewhere other than a world or a save.
	 */
	void fillFrom(int chunkX, int chunkZ, int minSection, java.util.List<PalettedContainer<BlockState>> states,
		java.util.List<? extends PalettedContainerRO<Holder<Biome>>> biomes, boolean hasSky, Registry<Biome> biomeRegistry, long stamp, byte kind) {
		size(chunkX, chunkZ, minSection, states.size(), hasSky, biomeRegistry, stamp, kind);
		for (int i = 0; i < sectionCount; i++) {
			this.states[i] = states.get(i);
			this.biomes[i] = biomes.get(i);
		}
	}

	/** Lets go of the chunk's data, so that a copy waiting to be used again does not keep a chunk's worth of memory alive. */
	void clear() {
		java.util.Arrays.fill(states, null);
		java.util.Arrays.fill(biomes, null);
		java.util.Arrays.fill(around, null);
		biomeRegistry = null;
	}

	/**
	 * Copies a chunk that is in the world. Must be called on the thread that owns the chunk: the client's main thread
	 * for a client chunk, the server's for a server chunk.
	 *
	 * @param stamp the world's game time
	 * @return false if the chunk's light has not been worked out yet, when nothing was copied
	 */
	public boolean fill(Level level, ChunkAccess chunk, long stamp, byte kind) {
		ChunkPos pos = chunk.getPos();
		LevelLightEngine engine = level.getLightEngine();
		// A client is told when a chunk's light has arrived through its light engine, which it runs on its main thread. A
		// server's light engine runs on a thread of its own, and the chunk carries the word instead.
		boolean lit = level.isClientSide() ? engine.lightOnInSection(SectionPos.of(pos, chunk.getMinSection())) : chunk.isLightCorrect();
		if (!lit)
			return false;
		size(pos.x, pos.z, chunk.getMinSection(), chunk.getSectionsCount(), level.dimensionType().hasSkyLight(),
			level.registryAccess().registryOrThrow(Registries.BIOME), stamp, kind);
		LevelChunkSection[] sections = chunk.getSections();
		for (int i = 0; i < sectionCount; i++) {
			LevelChunkSection section = sections[i];
			states[i] = section.hasOnlyAir() ? null : section.getStates().copy();
			biomes[i] = section.getBiomes();
		}
		if (TileBuilder.BLEND_TINTS)
			for (int dz = -1; dz <= 1; dz++)
				for (int dx = -1; dx <= 1; dx++) {
					ChunkAccess beside = dx == 0 && dz == 0 ? null : level.getChunkSource().getChunkNow(pos.x + dx, pos.z + dz);
					if (beside == null || beside.getSectionsCount() != sectionCount)
						continue;
					PalettedContainerRO<Holder<Biome>>[] row = biomeArray(sectionCount);
					LevelChunkSection[] theirs = beside.getSections();
					for (int i = 0; i < sectionCount; i++)
						row[i] = theirs[i].getBiomes();
					around[(dz + 1) * 3 + dx + 1] = row;
				}
		LayerLightEventListener sky = hasSky ? engine.getLayerListener(LightLayer.SKY) : null;
		LayerLightEventListener block = engine.getLayerListener(LightLayer.BLOCK);
		for (int i = 0; i <= sectionCount; i++) {
			SectionPos at = SectionPos.of(pos, minSection + i);
			if (sky != null)
				copy(sky.getDataLayerData(at), LightColumns.SKY, i);
			copy(block.getDataLayerData(at), LightColumns.BLOCK, i);
		}
		return true;
	}

	private void copy(DataLayer from, int layer, int section) {
		if (from == null)
			return;
		if (from.isDefinitelyHomogenous()) {
			light.setUniform(layer, section, from.get(0, 0, 0));
			return;
		}
		System.arraycopy(from.getData(), 0, light.data(), light.offset(layer, section), LightColumns.SECTION_BYTES);
		light.setArray(layer, section);
	}

	/**
	 * Copies a chunk from its saved data, as read from a region file, without loading it into the world. May be called
	 * on any thread.
	 * <p>
	 * Only a chunk saved by this version of the game, generated at least as far as its light, with its light worked
	 * out, is taken. Anything else (a chunk from an older version, which the game would first have to convert; a chunk
	 * still being generated) is refused, and is the game's own chunk system's business.
	 *
	 * @return false if the saved chunk cannot be used as it is
	 */
	public boolean fillSaved(CompoundTag saved, int chunkX, int chunkZ, int minSection, int sectionCount, boolean hasSky, Registry<Biome> biomeRegistry,
		long stamp, byte kind) {
		if (ChunkStorage.getVersion(saved) != SharedConstants.getCurrentVersion().getDataVersion().getVersion())
			return false;
		if (saved.getInt("xPos") != chunkX || saved.getInt("zPos") != chunkZ || !saved.getBoolean("isLightOn"))
			return false;
		ChunkStatus status = ChunkStatus.byName(saved.getString("Status"));
		if (status == null || !status.isOrAfter(ChunkStatus.LIGHT))
			return false;
		size(chunkX, chunkZ, minSection, sectionCount, hasSky, biomeRegistry, stamp, kind);
		if (codecRegistry != biomeRegistry) {
			codecRegistry = biomeRegistry;
			biomeCodec = PalettedContainer.codecRO(biomeRegistry.asHolderIdMap(), biomeRegistry.holderByNameCodec(), PalettedContainer.Strategy.SECTION_BIOMES,
				biomeRegistry.getHolderOrThrow(Biomes.PLAINS));
		}
		PalettedContainerRO<Holder<Biome>> plains = null;
		java.util.Arrays.fill(states, null);
		java.util.Arrays.fill(biomes, null);
		ListTag sections = saved.getList("sections", COMPOUND);
		for (int n = 0; n < sections.size(); n++) {
			CompoundTag section = sections.getCompound(n);
			int i = section.getByte("Y") - minSection;
			if (i >= 0 && i < sectionCount) {
				if (section.contains("block_states", COMPOUND)) {
					CompoundTag blocks = section.getCompound("block_states");
					if (!onlyAir(blocks)) {
						Optional<PalettedContainer<BlockState>> read = STATES.parse(NbtOps.INSTANCE, blocks).result();
						if (read.isEmpty())
							return false;
						states[i] = read.get();
					}
				}
				if (section.contains("biomes", COMPOUND)) {
					Optional<PalettedContainerRO<Holder<Biome>>> read = biomeCodec.parse(NbtOps.INSTANCE, section.getCompound("biomes")).result();
					if (read.isEmpty())
						return false;
					biomes[i] = read.get();
				}
			}
			if (i >= 0 && i <= sectionCount) {
				if (hasSky && section.contains("SkyLight", BYTE_ARRAY))
					copy(section.getByteArray("SkyLight"), LightColumns.SKY, i);
				if (section.contains("BlockLight", BYTE_ARRAY))
					copy(section.getByteArray("BlockLight"), LightColumns.BLOCK, i);
			}
		}
		// a section the save leaves out is all air in plains, as it is to the game
		for (int i = 0; i < sectionCount; i++)
			if (biomes[i] == null) {
				if (plains == null)
					plains = new PalettedContainer<>(biomeRegistry.asHolderIdMap(), biomeRegistry.getHolderOrThrow(Biomes.PLAINS),
						PalettedContainer.Strategy.SECTION_BIOMES);
				biomes[i] = plains;
			}
		return true;
	}

	private void copy(byte[] from, int layer, int section) {
		if (from.length != LightColumns.SECTION_BYTES)
			return;
		System.arraycopy(from, 0, light.data(), light.offset(layer, section), LightColumns.SECTION_BYTES);
		light.setArray(layer, section);
	}

	/** Whether a saved section's blocks are nothing but air, told from its list of block states without reading the blocks. */
	private static boolean onlyAir(CompoundTag blocks) {
		ListTag palette = blocks.getList("palette", COMPOUND);
		return palette.size() == 1 && "minecraft:air".equals(palette.getCompound(0).getString("Name"));
	}
}
