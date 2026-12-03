package com.comedymonkey.aetheris.integration.far.server;

import com.comedymonkey.aetheris.far.store.FarStore;
import com.comedymonkey.aetheris.integration.far.gen.FarGeneration;

import net.neoforged.neoforge.common.ModConfigSpec;

/**
 * The server owner's settings for far terrain: a config of NeoForge's SERVER type, so it exists on a dedicated server and
 * in a singleplayer world alike. NeoForge 21.1 keeps it in the game's config folder (config/aetheris-server.toml); a copy
 * in a world's serverconfig folder overrides it for that world (seen on the dedicated server, 2026-12-03).
 * <p>
 * The values are read when a server starts ({@link #limits}), and serving's limits again whenever NeoForge reloads the
 * file because it was changed while the server runs (review FS4; FarServerLimits.reloaded says which). Whether far
 * terrain is on, what is sent of the underground, the caches, the threads and generation's own settings take effect at
 * the next start.
 * <p>
 * Every setting names its own translation key. NeoForge's settings screen would otherwise look each up by its bare
 * name, and "enabled" here would be shown with the words of the client config's "enabled".
 */
public final class FarServerConfig {
	public static final ModConfigSpec SPEC;

	public static final ModConfigSpec.BooleanValue ENABLED;
	public static final ModConfigSpec.IntValue MAX_DISTANCE;
	public static final ModConfigSpec.IntValue BYTES_PER_SECOND;
	public static final ModConfigSpec.IntValue TOTAL_BYTES_PER_SECOND;
	public static final ModConfigSpec.IntValue MAX_QUEUE;
	public static final ModConfigSpec.IntValue MAX_SUBSCRIPTIONS;
	public static final ModConfigSpec.IntValue MAX_IN_FLIGHT;
	public static final ModConfigSpec.IntValue REQUESTS_PER_SECOND;
	public static final ModConfigSpec.BooleanValue GENERATION;
	public static final ModConfigSpec.IntValue GENERATION_LEVEL;
	public static final ModConfigSpec.IntValue GENERATION_PERMISSION_LEVEL;
	public static final ModConfigSpec.IntValue GENERATION_RADIUS;
	public static final ModConfigSpec.IntValue GENERATION_QUEUE;
	public static final ModConfigSpec.IntValue GENERATION_IN_FLIGHT;
	public static final ModConfigSpec.IntValue GENERATION_WAITING;
	public static final ModConfigSpec.IntValue GENERATION_READS;
	public static final ModConfigSpec.IntValue GENERATION_CHUNKS_AT_ONCE;
	public static final ModConfigSpec.IntValue GENERATION_TICK_MICROS;
	public static final ModConfigSpec.BooleanValue GENERATION_NEW_CHUNKS;
	public static final ModConfigSpec.IntValue GENERATION_FURTHEST_CHUNKS;
	public static final ModConfigSpec.IntValue GENERATION_TIMEOUT_TICKS;
	public static final ModConfigSpec.BooleanValue GENERATION_ROUGH_FIRST;
	public static final ModConfigSpec.IntValue PUSH_INTERVAL_TICKS;
	public static final ModConfigSpec.BooleanValue SEND_UNDERGROUND;
	public static final ModConfigSpec.IntValue UNDERGROUND_DEPTH;
	public static final ModConfigSpec.IntValue CACHE_MEGABYTES;
	public static final ModConfigSpec.IntValue SERVE_THREADS;
	public static final ModConfigSpec.IntValue STORE_THREADS;
	public static final ModConfigSpec.IntValue STORE_CACHE_MEGABYTES;

	static {
		FarServerLimits defaults = FarServerLimits.DEFAULTS;
		ModConfigSpec.Builder builder = new ModConfigSpec.Builder();
		builder.comment("Far terrain: what this server keeps of its world beyond view distance, and sends to players who have Aetheris.",
			"Serving's limits take effect when this file is saved, also while the server runs; enabled, sendUnderground, undergroundDepth,",
			"the caches, the threads and generation's own settings take effect the next time the server starts.").translation("aetheris.configuration.far").push("farTerrain");
		ENABLED = builder
			.comment("Keep and serve far terrain. Off: nothing is stored, and players see only what their own game has seen.")
			.translation("aetheris.configuration.far.enabled")
			.define("enabled", defaults.enabled());
		MAX_DISTANCE = builder
			.comment("How far from a player, in blocks, the terrain they may ask for can be. Requests beyond it are refused.")
			.translation("aetheris.configuration.far.maxDistance")
			.defineInRange("maxDistance", defaults.maxDistance(), 256, 65536);
		BYTES_PER_SECOND = builder
			.comment("The most far terrain data sent to one player, in bytes a second.")
			.translation("aetheris.configuration.far.bytesPerSecond")
			.defineInRange("bytesPerSecond", defaults.bytesPerSecond(), 16_000, 16_000_000);
		TOTAL_BYTES_PER_SECOND = builder
			.comment("The most far terrain data sent to all players together, in bytes a second, shared among them in turn.",
				"0 sets no limit beyond bytesPerSecond for each player.")
			.translation("aetheris.configuration.far.totalBytesPerSecond")
			.defineInRange("totalBytesPerSecond", defaults.totalBytesPerSecond(), 0, 1_000_000_000);
		MAX_QUEUE = builder
			.comment("The most tiles held waiting for one player. Requests beyond it are answered \"busy\".")
			.translation("aetheris.configuration.far.maxQueue")
			.defineInRange("maxQueue", defaults.maxQueue(), 64, 8192);
		MAX_SUBSCRIPTIONS = builder
			.comment("The most tiles one player may be kept up to date on as the world changes.")
			.translation("aetheris.configuration.far.maxSubscriptions")
			.defineInRange("maxSubscriptions", defaults.maxSubscriptions(), 256, 65536);
		MAX_IN_FLIGHT = builder
			.comment("How many of one player's tiles may be being read and encoded at once.")
			.translation("aetheris.configuration.far.maxInFlight")
			.defineInRange("maxInFlight", defaults.maxInFlight(), 1, 64);
		REQUESTS_PER_SECOND = builder
			.comment("How many request messages a second are read from one player. More are thrown away unread.")
			.translation("aetheris.configuration.far.requestsPerSecond")
			.defineInRange("requestsPerSecond", defaults.requestsPerSecond(), 1, 100);
		GENERATION = builder
			.comment("Generate terrain nobody has visited when a player asks to see it. Off: only terrain that has been loaded is served.")
			.translation("aetheris.configuration.far.generation")
			.define("generation", defaults.generation());
		GENERATION_PERMISSION_LEVEL = builder
			.comment("The operator level a player needs for their requests to generate terrain: 0 is everyone, 2 is operators who may use",
				"commands, 4 is the server's owners. A permissions mod can decide instead, through the node aetheris.far.generate.")
			.translation("aetheris.configuration.far.generationPermissionLevel")
			.defineInRange("generationPermissionLevel", 0, 0, 4);
		GENERATION_RADIUS = builder
			.comment("How far round each player, in chunks, the server makes the ground nobody has visited, nearest first, for players whose",
				"game asks for generation: what lets far terrain reach out beyond where anyone has been, as in singleplayer. It makes real",
				"chunks in the world's save round every such player, so it is off (0) unless set; an operator can generate an area instead",
				"with /aetheris far generate. 0: only what players ask for tile by tile, up to generationLevel.")
			.translation("aetheris.configuration.far.generationRadius")
			.defineInRange("generationRadius", defaults.generationRadius(), 0, 256);
		GENERATION_LEVEL = builder
			.comment("The coarsest level of tile a request for which generates what is missing under it.",
				"0 is one chunk a request, 1 four chunks, 2 sixteen, 3 sixty-four, 4 two hundred and fifty-six.")
			.translation("aetheris.configuration.far.generationLevel")
			.defineInRange("generationLevel", defaults.generationLevel(), 0, 4);
		GENERATION_QUEUE = builder
			.comment("The most chunks one player may have waiting to be generated.")
			.translation("aetheris.configuration.far.generationQueue")
			.defineInRange("generationQueue", defaults.generationQueue(), 16, 4096);
		GENERATION_IN_FLIGHT = builder
			.comment("The most chunks being generated for far terrain at once, over all players.")
			.translation("aetheris.configuration.far.generationInFlight")
			.defineInRange("generationInFlight", defaults.generationInFlight(), 1, 1024);
		// How generation itself works (review FG4): FarGeneration.Settings, which were always its defaults.
		FarGeneration.Settings generation = FarGeneration.Settings.defaults();
		GENERATION_WAITING = builder
			.comment("The most chunks asked for far terrain that may wait to be made, over all players. More are turned away and asked for again later.")
			.translation("aetheris.configuration.far.generationWaiting")
			.defineInRange("generationWaiting", generation.queueCapacity(), 64, 65536);
		GENERATION_READS = builder
			.comment("The most saved chunks read from the world's files at once to be made into far terrain. Reading costs the server's thread nothing.")
			.translation("aetheris.configuration.far.generationReads")
			.defineInRange("generationReads", generation.reads(), 1, 4096);
		GENERATION_CHUNKS_AT_ONCE = builder
			.comment("The most chunks the game may be generating for far terrain at once, while the server's ticks are short;",
				"fewer, down to none, while they are long. 0 is half the machine's processors, and at least 2.")
			.translation("aetheris.configuration.far.generationChunksAtOnce")
			.defineInRange("generationChunksAtOnce", 0, 0, 256);
		GENERATION_TICK_MICROS = builder
			.comment("The most time far terrain generation may take of each server tick on the server's own thread, in microseconds.")
			.translation("aetheris.configuration.far.generationTickMicros")
			.defineInRange("generationTickMicros", (int) (generation.tickNanos() / 1000), 100, 50_000);
		GENERATION_NEW_CHUNKS = builder
			.comment("Let the game generate chunks that do not exist yet, for far terrain. They are real chunks, and the world's save grows.",
				"Off: only chunks that are loaded or saved already are made into far terrain (and, with generationRoughFirst, a rough guess at the rest).")
			.translation("aetheris.configuration.far.generationNewChunks")
			.define("generationNewChunks", generation.generate());
		GENERATION_FURTHEST_CHUNKS = builder
			.comment("Chunks waiting to be made that are further than this from every player, in chunks, are dropped.")
			.translation("aetheris.configuration.far.generationFurthestChunks")
			.defineInRange("generationFurthestChunks", generation.furthestChunks(), 16, 65536);
		GENERATION_TIMEOUT_TICKS = builder
			.comment("How long the game is given to generate a chunk for far terrain before it is given up on, in ticks.")
			.translation("aetheris.configuration.far.generationTimeoutTicks")
			.defineInRange("generationTimeoutTicks", generation.timeoutTicks(), 100, 72_000);
		GENERATION_ROUGH_FIRST = builder
			.comment("Give a chunk that does not exist a rough guess from the world's terrain noise at once, on far terrain's own threads,",
				"before the real chunk is made (if generationNewChunks lets it be).")
			.translation("aetheris.configuration.far.generationRoughFirst")
			.define("generationRoughFirst", generation.rough());
		PUSH_INTERVAL_TICKS = builder
			.comment("How often, in ticks, changes to the terrain players are watching are gathered up and sent to them.")
			.translation("aetheris.configuration.far.pushIntervalTicks")
			.defineInRange("pushIntervalTicks", defaults.pushIntervalTicks(), 1, 1200);
		SEND_UNDERGROUND = builder
			.comment("Send what is underground as well. Off: only what is open to the sky is sent, plus undergroundDepth blocks below it,",
				"so that far terrain cannot be used to find caves and ores. Dimensions with no sky (the Nether) are always sent whole.")
			.translation("aetheris.configuration.far.sendUnderground")
			.define("sendUnderground", defaults.sendUnderground());
		UNDERGROUND_DEPTH = builder
			.comment("With sendUnderground off: how many blocks below the surface terrain may begin and still be sent.")
			.translation("aetheris.configuration.far.undergroundDepth")
			.defineInRange("undergroundDepth", defaults.undergroundDepth(), 0, 512);
		CACHE_MEGABYTES = builder
			.comment("How many megabytes of encoded tiles each dimension keeps ready to send again. 0 keeps none.",
				"This is serving's own cache of what it sends; storeCacheMegabytes is the store's cache of whole tiles.")
			.translation("aetheris.configuration.far.cacheMegabytes")
			.defineInRange("cacheMegabytes", (int) (defaults.cacheBytes() >> 20), 0, 1024);
		SERVE_THREADS = builder
			.comment("How many threads encode tiles for sending.")
			.translation("aetheris.configuration.far.serveThreads")
			.defineInRange("serveThreads", 2, 1, 16);
		STORE_THREADS = builder
			.comment("How many threads each dimension's far terrain store may use.")
			.translation("aetheris.configuration.far.storeThreads")
			.defineInRange("storeThreads", 2, 1, 16);
		STORE_CACHE_MEGABYTES = builder
			.comment("How many megabytes of decoded tiles each dimension's far terrain store keeps in memory, so that what is asked for",
				"again is not read from disk again. Tiles waiting to be written are kept whatever this says.")
			.translation("aetheris.configuration.far.storeCacheMegabytes")
			.defineInRange("storeCacheMegabytes", (int) (FarStore.DEFAULT_CACHE_BYTES >> 20), 8, 4096);
		builder.pop();
		SPEC = builder.build();
	}

	private FarServerConfig() {}

	/** The settings as they stand. To be called once the server's config has been loaded: from the server's start on. */
	public static FarServerLimits limits() {
		return new FarServerLimits(ENABLED.get(), MAX_DISTANCE.get(), BYTES_PER_SECOND.get(), MAX_QUEUE.get(), MAX_SUBSCRIPTIONS.get(),
			MAX_IN_FLIGHT.get(), REQUESTS_PER_SECOND.get(), GENERATION.get(), GENERATION_LEVEL.get(), GENERATION_QUEUE.get(),
			GENERATION_IN_FLIGHT.get(), PUSH_INTERVAL_TICKS.get(), SEND_UNDERGROUND.get(), UNDERGROUND_DEPTH.get(),
			(long) CACHE_MEGABYTES.get() << 20, TOTAL_BYTES_PER_SECOND.get(), GENERATION_RADIUS.get());
	}

	/** How generation works, as the settings stand. From the server's start on, as for {@link #limits}. */
	public static FarGeneration.Settings generationSettings() {
		return generationSettings(GENERATION_WAITING.get(), GENERATION_READS.get(), GENERATION_CHUNKS_AT_ONCE.get(), GENERATION_TICK_MICROS.get(),
			GENERATION_NEW_CHUNKS.get(), GENERATION_FURTHEST_CHUNKS.get(), GENERATION_TIMEOUT_TICKS.get(), GENERATION_ROUGH_FIRST.get());
	}

	/** The settings' values as FarGeneration takes them: 0 chunks at once is the machine's own default, as before there was a setting. */
	static FarGeneration.Settings generationSettings(int waiting, int reads, int chunksAtOnce, int tickMicros, boolean newChunks, int furthestChunks,
		int timeoutTicks, boolean roughFirst) {
		int atOnce = chunksAtOnce > 0 ? chunksAtOnce : FarGeneration.Settings.defaults().generating();
		return new FarGeneration.Settings(waiting, reads, atOnce, tickMicros * 1000L, newChunks, furthestChunks, timeoutTicks, roughFirst);
	}

	/** The budget of each dimension's store's cache, in bytes (review FT5: it was always the store's default). */
	public static long storeCacheBytes() {
		return (long) STORE_CACHE_MEGABYTES.get() << 20;
	}
}
