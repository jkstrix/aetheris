package com.comedymonkey.aetheris.integration.far.server;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.far.store.FarStore;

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
}
