package com.comedymonkey.aetheris.integration;

import java.util.concurrent.CompletableFuture;

import com.comedymonkey.aetheris.far.FarTileSource;
import com.comedymonkey.aetheris.terrain.RendererSettings;

import net.neoforged.neoforge.common.ModConfigSpec;

/**
 * For the tests: the settings the terrain renderer would be given with one value of the config set, every other at its
 * default, at a moment under a sky with twelve chunks of render distance (AetherisConfig.rendererSettings).
 */
final class SettingsGiven {
	private SettingsGiven() {}

	static <T> RendererSettings of(ModConfigSpec.ConfigValue<T> setting, T to) {
		AetherisConfig.Reading read = new AetherisConfig.Reading() {
			@Override
			@SuppressWarnings("unchecked")
			public <V> V get(ModConfigSpec.ConfigValue<V> value) {
				return value == setting ? (V) to : value.getDefault();
			}
		};
		FarTileSource none = new FarTileSource() {
			@Override
			public CompletableFuture<com.comedymonkey.aetheris.far.FarTile> request(com.comedymonkey.aetheris.far.FarTileKey key) {
				return CompletableFuture.completedFuture(null);
			}

			@Override
			public AutoCloseable onChanged(java.util.function.Consumer<com.comedymonkey.aetheris.far.FarTileKey> listener) {
				return () -> {};
			}
		};
		return AetherisConfig.rendererSettings(read, new AetherisConfig.Moment(false, none, true, 1, 12, 384, 1, false, 0, false, -1, -1, () -> null, false, 0, null, false));
	}
}
