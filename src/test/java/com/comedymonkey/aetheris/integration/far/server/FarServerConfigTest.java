package com.comedymonkey.aetheris.integration.far.server;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.far.store.FarStore;
import com.comedymonkey.aetheris.integration.far.gen.FarGeneration;

/** The server owner's far terrain settings, as far as they can be looked at without a server. */
class FarServerConfigTest {
	/**
	 * Review FT5: the store's cache was always the store's own default, and `cacheMegabytes` (serving's cache of encoded
	 * tiles) read as if it set it. Its own setting starts where the store's default is, so a server that does not touch it
	 * behaves as before.
	 */
	@Test
	void theStoresCacheHasASettingOfItsOwnThatStartsAtTheStoresDefault() {
		assertEquals(FarStore.DEFAULT_CACHE_BYTES >> 20, (long) FarServerConfig.STORE_CACHE_MEGABYTES.getDefault());
	}

	/** Review FG4: generation's settings are the owner's, and a server that leaves them alone generates exactly as before. */
	@Test
	void generationSettingsLeftAloneAreGenerationsOwnDefaults() {
		FarGeneration.Settings untouched = FarServerConfig.generationSettings(FarServerConfig.GENERATION_WAITING.getDefault(),
			FarServerConfig.GENERATION_READS.getDefault(), FarServerConfig.GENERATION_CHUNKS_AT_ONCE.getDefault(),
			FarServerConfig.GENERATION_TICK_MICROS.getDefault(), FarServerConfig.GENERATION_NEW_CHUNKS.getDefault(),
			FarServerConfig.GENERATION_FURTHEST_CHUNKS.getDefault(), FarServerConfig.GENERATION_TIMEOUT_TICKS.getDefault(),
			FarServerConfig.GENERATION_ROUGH_FIRST.getDefault());
		assertEquals(FarGeneration.Settings.defaults(), untouched);
	}

	@Test
	void generationSettingsAreTakenAsGiven() {
		FarGeneration.Settings chosen = FarServerConfig.generationSettings(100, 7, 3, 2500, false, 64, 600, false);
		assertEquals(new FarGeneration.Settings(100, 7, 3, 2_500_000, false, 64, 600, false), chosen);
	}
}
