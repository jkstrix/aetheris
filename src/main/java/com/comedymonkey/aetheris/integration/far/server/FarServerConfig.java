package com.comedymonkey.aetheris.integration.far.server;

import com.comedymonkey.aetheris.far.store.FarStore;

import net.neoforged.neoforge.common.ModConfigSpec;

/**
 * The server owner's settings for far terrain: a config of NeoForge's SERVER type, so it is kept with the world (in
 * its serverconfig folder), and exists on a dedicated server and in a singleplayer world alike.
 * <p>
 * The values are read once, when a server starts ({@link #limits}); changing the file takes effect at the next start.
 * Serving holds counts and allowances worked out from them, and swapping the limits under players mid-session is not
 * worth what it would take to make safe.
 * <p>
 * Every setting names its own translation key. NeoForge's settings screen would otherwise look each up by its bare
 * name, and "enabled" here would be shown with the words of the client config's "enabled".
 */
public final class FarServerConfig {
	public static final ModConfigSpec SPEC;

	public static final ModConfigSpec.BooleanValue ENABLED;
	public static final ModConfigSpec.IntValue MAX_DISTANCE;
	public static final ModConfigSpec.IntValue BYTES_PER_SECOND;
	public static final ModConfigSpec.IntValue MAX_QUEUE;
	public static final ModConfigSpec.IntValue MAX_SUBSCRIPTIONS;
	public static final ModConfigSpec.IntValue MAX_IN_FLIGHT;
	public static final ModConfigSpec.IntValue REQUESTS_PER_SECOND;
	public static final ModConfigSpec.BooleanValue GENERATION;
	public static final ModConfigSpec.IntValue GENERATION_LEVEL;
	public static final ModConfigSpec.IntValue GENERATION_QUEUE;
	public static final ModConfigSpec.IntValue GENERATION_IN_FLIGHT;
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
			"Changes take effect the next time the server starts.").translation("aetheris.configuration.far").push("farTerrain");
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
			(long) CACHE_MEGABYTES.get() << 20);
	}

	/** The budget of each dimension's store's cache, in bytes (review FT5: it was always the store's default). */
	public static long storeCacheBytes() {
		return (long) STORE_CACHE_MEGABYTES.get() << 20;
	}
}
