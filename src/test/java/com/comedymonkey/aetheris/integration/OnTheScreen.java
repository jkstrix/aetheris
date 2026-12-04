package com.comedymonkey.aetheris.integration;

import com.comedymonkey.aetheris.integration.settings.Setting;
import com.comedymonkey.aetheris.integration.settings.SettingsModel;

import net.neoforged.neoforge.common.ModConfigSpec;

/** For the tests: whether a config value is set by a row of the video settings screen (integration.settings.SettingsModel). */
final class OnTheScreen {
	private OnTheScreen() {}

	static boolean has(ModConfigSpec.ConfigValue<?> value) {
		return row(value) != null;
	}

	/** The row that sets the value, or null. */
	static Setting row(ModConfigSpec.ConfigValue<?> value) {
		for (Setting setting : new SettingsModel().all())
			if (setting.writes().contains(value))
				return setting;
		return null;
	}
}
