package com.comedymonkey.aetheris.integration.far.capture.client;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Function;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.comedymonkey.aetheris.far.FarTile;
import com.comedymonkey.aetheris.far.FarTileSink;
import com.comedymonkey.aetheris.integration.far.capture.ChunkCapture;
import com.comedymonkey.aetheris.integration.far.capture.DirtyChunks;
import com.comedymonkey.aetheris.integration.far.capture.FarMaterials;
import com.comedymonkey.aetheris.integration.far.capture.PaletteNames;
import com.comedymonkey.aetheris.integration.far.capture.SablePlots;
import com.comedymonkey.aetheris.integration.far.capture.TileRecolour;

import it.unimi.dsi.fastutil.longs.LongArrayList;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.level.ChunkEvent;
import net.neoforged.neoforge.event.level.LevelEvent;

/**
 * Captures the chunks the client has loaded as far terrain: everything the player has seen stays visible after it
 * unloads, on any server. Tiles are handed on as {@link FarTile#KIND_SEEN}, stamped with the world's game time.
 * <p>
 * Everything here runs on the client's main thread except the building of the tiles, which {@link ChunkCapture}'s
 * workers do. What the main thread does is small and bounded: note that a chunk changed; once a tick, copy at most
 * {@link #CHUNKS_A_TICK} chunks that have gone quiet.
 * <p>
 * A chunk is captured a second after it was last changed, not when it arrives: a chunk's light reaches the client a
 * moment after its blocks, and a newly arrived chunk goes on changing as its neighbours arrive. A chunk that is
 * unloaded while waiting is captured there and then, as the player last saw it. Sable's plot chunks are left out.
 */
public final class ClientFarCapture {
	/** Ticks a chunk must go unchanged before it is captured, and the longest a chunk that keeps changing waits. */
	private static final int QUIET_TICKS = 20, LONGEST_TICKS = 200;
	/** Chunks copied on the main thread in one tick at most. */
	private static final int CHUNKS_A_TICK = 6;
	/** Chunks waiting for a worker before the main thread stops copying more. */
	private static final int WAITING_LIMIT = 48;
	private static final Logger LOGGER = LoggerFactory.getLogger("Aetheris");
	/**
	 * Whether a resource reload that changes the textures has the chunks loaded round the player captured again with the
	 * new colours (open item FG1), where before their tiles kept the old colours until each chunk next changed. Tiles of
	 * chunks not loaded are given the new colours as they are read instead (RECOLOUR_STORED). On by default;
	 * {@code -Daetheris.farRecaptureOnReload=false} turns it off. Read once.
	 */
	private static final boolean RECAPTURE_ON_RELOAD = Boolean.parseBoolean(System.getProperty("aetheris.farRecaptureOnReload", "true"));
	/**
	 * Whether what the palette entries of tiles stand for is kept by name (PaletteNames), and far terrain already stored
	 * is given the colours of the textures in use when it is read: after a resource pack is changed, the land far away
	 * that is not captured again takes the new colours too (the rest of FG1). On by default;
	 * {@code -Daetheris.farRecolourStored=false} keeps nothing and leaves stored tiles in the colours they were made with.
	 * Read once.
	 */
	private static final boolean RECOLOUR_STORED = Boolean.parseBoolean(System.getProperty("aetheris.farRecolourStored", "true"));
	/** Ticks between writes of what has been learnt of the palette's names, when something has. */
	private static final int SAVE_NAMES_TICKS = 1200;

	private static Function<ClientLevel, FarTileSink> sinks;
	// read by other threads through materials() and recolour()
	private static volatile ChunkCapture capture;
	private static volatile Registry<Biome> biomes;
	private static ClientLevel biomesOf;
	private static TextureColours colours;
	/** The water texture's average opacity from the textures last read, or -1 before any (TextureColours.waterOpacity). */
	private static float waterOpacity = -1;
	private static final DirtyChunks dirty = new DirtyChunks(QUIET_TICKS, LONGEST_TICKS);
	private static final LongArrayList again = new LongArrayList();
	/** The world the waiting chunks are in. */
	private static ClientLevel dirtyLevel;
	private static long tick;
	/** What palette entries stand for, by name; null when stored tiles are not coloured again (RECOLOUR_STORED). */
	private static PaletteNames names;
	/** Loads, saves and works out the colouring again of stored tiles, one thing at a time, off the main thread. */
	private static ExecutorService namesWork;
	/** The materials and biomes stored tiles were last set to be coloured again with. */
	private static volatile FarMaterials recolouredFor;
	private static volatile Registry<Biome> recolouredIn;
	private static final List<Runnable> recolouredListeners = new CopyOnWriteArrayList<>();

	private ClientFarCapture() {}

	/**
	 * Starts capturing. Called once, as the mod is constructed.
	 *
	 * @param sinks where a world's tiles go (its store). Asked on the main thread every tick, so it must be no more than a
	 *              look-up; null from it means this world's chunks are not captured here (far terrain is off for it, or
	 *              the server inside a singleplayer game captures them itself)
	 */
	public static void install(Function<ClientLevel, FarTileSink> sinks) {
		ClientFarCapture.sinks = sinks;
		if (RECOLOUR_STORED) {
			names = new PaletteNames(FMLPaths.GAMEDIR.get().resolve("aetheris").resolve("far").resolve("palette-names.bin"));
			namesWork = Executors.newSingleThreadExecutor(runnable -> {
				Thread thread = new Thread(runnable, "Aetheris far recolour");
				thread.setDaemon(true);
				thread.setPriority(Thread.NORM_PRIORITY - 2);
				return thread;
			});
			namesWork.execute(names::load);
		}
		NeoForge.EVENT_BUS.addListener(ClientFarCapture::chunkLoaded);
		NeoForge.EVENT_BUS.addListener(ClientFarCapture::chunkUnloaded);
		NeoForge.EVENT_BUS.addListener(ClientFarCapture::levelUnloaded);
		NeoForge.EVENT_BUS.addListener(ClientFarCapture::ticked);
	}

	/**
	 * Where what the palette entries of tiles stand for is kept by name, for the client's own server to keep its tiles'
	 * in too; null when stored tiles are not coloured again.
	 */
	public static PaletteNames names() {
		return names;
	}

	/**
	 * A tile read from a store, with the colours of the textures in use now where it was made with others: the tile
	 * itself when nothing differs, or when stored tiles are not coloured again. Any thread.
	 */
	public static FarTile recolourStored(FarTile tile) {
		PaletteNames names = ClientFarCapture.names;
		return names == null ? tile : names.recolour(tile);
	}

	/**
	 * Asks to be told, on a worker thread, when what stored tiles are coloured with has changed, so that whatever has
	 * been drawn from them is drawn again.
	 */
	public static void onStoredRecoloured(Runnable listener) {
		recolouredListeners.add(listener);
	}

	/** How opaque the game's water texture is on average, from the textures last read; -1 before any. Main thread. */
	public static float waterOpacity() {
		return waterOpacity;
	}

	/** What capture has cost so far, or null before the first world. Any thread. */
	public static ChunkCapture.Stats stats() {
		ChunkCapture capture = ClientFarCapture.capture;
		return capture == null ? null : capture.stats();
	}

	/** The colours and flags the client gives materials, from its textures; null before the first world. Any thread. */
	public static FarMaterials materials() {
		ChunkCapture capture = ClientFarCapture.capture;
		return capture == null ? null : capture.materials();
	}

	/**
	 * A section's blocks or light changed. Main thread. The mod's mixin on the game's ViewArea already hears every such
	 * change and tells integration.TerrainChanges.sectionChanged, which is to pass it on to here.
	 */
	public static void sectionChanged(int sectionX, int sectionY, int sectionZ) {
		ClientLevel level = Minecraft.getInstance().level;
		if (sinks != null && level != null)
			mark(level, sectionX, sectionZ);
	}

	private static void chunkLoaded(ChunkEvent.Load event) {
		if (sinks != null && event.getLevel() instanceof ClientLevel level)
			mark(level, event.getChunk().getPos().x, event.getChunk().getPos().z);
	}

	private static void mark(ClientLevel level, int chunkX, int chunkZ) {
		if (level != dirtyLevel) {
			dirty.clear();
			dirtyLevel = level;
		}
		if (!SablePlots.isPlot(level, chunkX, chunkZ))
			dirty.mark(ChunkPos.asLong(chunkX, chunkZ), tick);
	}

	private static void chunkUnloaded(ChunkEvent.Unload event) {
		if (!(event.getLevel() instanceof ClientLevel level) || level != dirtyLevel)
			return;
		ChunkAccess chunk = event.getChunk();
		// captured only if something changed since it was last captured; if the workers are full it is lost until next seen
		ChunkCapture capture = ClientFarCapture.capture;
		if (dirty.remove(chunk.getPos().toLong()) && capture != null) {
			FarTileSink sink = sinks.apply(level);
			if (sink != null)
				capture.capture(level, chunk, FarTile.KIND_SEEN, sink);
		}
	}

	private static void levelUnloaded(LevelEvent.Unload event) {
		// what was learnt in this world is written at once, on this thread: the game may be about to stop
		if (names != null && event.getLevel() instanceof ClientLevel)
			names.save();
		if (event.getLevel() == dirtyLevel) {
			dirty.clear();
			dirtyLevel = null;
		}
	}

	private static void ticked(ClientTickEvent.Post event) {
		tick++;
		Minecraft mc = Minecraft.getInstance();
		ClientLevel level = mc.level;
		if (level == null) {
			dirty.clear();
			biomes = null;
			biomesOf = null;
			return;
		}
		// The textures are read on the first tick in a world, and again whenever the game has reloaded them. This is done
		// whether or not this world's chunks are captured here: the server inside a singleplayer game colours with them too.
		if (colours == null || colours.stale(mc)) {
			// a reload, not the first reading in a world: the chunks loaded round the player are captured again, with the
			// new colours (FG1)
			if (colours != null && RECAPTURE_ON_RELOAD && mc.player != null) {
				ChunkPos at = mc.player.chunkPosition();
				int reach = mc.options.getEffectiveRenderDistance() + 1;
				for (int z = -reach; z <= reach; z++)
					for (int x = -reach; x <= reach; x++)
						mark(level, at.x + x, at.z + z);
			}
			colours = TextureColours.read(mc);
			waterOpacity = colours.waterOpacity();
			FarMaterials materials = new FarMaterials(colours);
			if (capture == null) {
				capture = new ChunkCapture("capture", workerThreads(), WAITING_LIMIT, materials);
				capture.setNames(names);
			} else
				capture.setMaterials(materials);
		}
		if (biomesOf != level) {
			biomesOf = level;
			biomes = level.registryAccess().registryOrThrow(Registries.BIOME);
		}
		recolourStoredWith(capture.materials(), biomes);
		if (names != null && tick % SAVE_NAMES_TICKS == 0 && names.dirty())
			namesWork.execute(names::save);
		FarTileSink sink = sinks.apply(level);
		if (sink == null) {
			dirty.clear();
			return;
		}
		if (level != dirtyLevel || dirty.size() == 0)
			return;
		ChunkCapture capture = ClientFarCapture.capture;
		dirty.drain(tick, CHUNKS_A_TICK, packed -> {
			if (capture.saturated())
				return false;
			ChunkAccess chunk = level.getChunkSource().getChunk(ChunkPos.getX(packed), ChunkPos.getZ(packed), ChunkStatus.FULL, false);
			// gone already: nothing to capture. Not lit yet: wait for it again
			if (chunk != null && !capture.capture(level, chunk, FarTile.KIND_SEEN, sink) && !capture.saturated())
				again.add(packed);
			return true;
		});
		for (int i = 0; i < again.size(); i++)
			dirty.mark(again.getLong(i), tick);
		again.clear();
	}

	/**
	 * A tile that came from a server, coloured again from this client's textures. Any thread.
	 *
	 * @param identities what the tile's palette entries stand for, as the server's capture gave them out beside the tile
	 * @return the tile with this client's colours; the tile as it came if the client is not in a world yet or the
	 *         identities do not fit it
	 */
	public static FarTile recolour(FarTile tile, long[] identities) {
		ChunkCapture capture = ClientFarCapture.capture;
		Registry<Biome> biomes = ClientFarCapture.biomes;
		if (capture == null || biomes == null || identities == null || identities.length != tile.materialCount())
			return tile;
		return TileRecolour.recolour(tile, identities, capture.materials(), biomes, names);
	}

	/**
	 * When the materials or the world's biomes are not those stored tiles were last set to be coloured with (the first
	 * tick in a world, a resource reload, another world), works out again on the worker what stored tiles are to be
	 * given, and tells the listeners if that changed. Main thread.
	 */
	private static void recolourStoredWith(FarMaterials materials, Registry<Biome> biomes) {
		if (names == null || materials == recolouredFor && biomes == recolouredIn)
			return;
		recolouredFor = materials;
		recolouredIn = biomes;
		PaletteNames names = ClientFarCapture.names;
		namesWork.execute(() -> {
			// a newer change is queued behind this one: that one is worked out instead
			if (materials != recolouredFor || biomes != recolouredIn)
				return;
			long began = System.nanoTime();
			if (names.recolourWith(materials, biomes)) {
				LOGGER.info("Far terrain: stored tiles take the colours of the textures in use; {} of {} known colours differ (worked out in {} ms)",
					names.changedCount(), names.size(), (System.nanoTime() - began) / 1_000_000);
				recolouredListeners.forEach(Runnable::run);
			}
		});
	}

	/** A quarter of the machine's threads, at least one and at most four: capture shares the machine with the game's own meshing. */
	private static int workerThreads() {
		return Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors() / 4));
	}
}
