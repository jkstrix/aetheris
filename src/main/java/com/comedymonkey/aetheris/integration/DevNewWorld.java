package com.comedymonkey.aetheris.integration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.DisconnectedScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.neoforged.neoforge.client.event.ScreenEvent;

/**
 * A world made for a dev run on a machine that has none ({@code -Daetheris.devNewWorld=<name>}, from {@code -PdevNewWorld}
 * beside {@code -Pworld}): the first time the game shows its title, or says that the world it was started for is not
 * there, a creative world of that name is made with a fixed seed and opened. Where the world is there already, nothing
 * is done. The seed is fixed so that two machines stand in the same place.
 */
final class DevNewWorld {
	private static final Logger LOGGER = LoggerFactory.getLogger("Aetheris/DevNewWorld");
	private static final String NAME = System.getProperty("aetheris.devNewWorld", "");
	private static final long SEED = 20261209L;
	private static boolean done;

	private DevNewWorld() {}

	static boolean wanted() {
		return !NAME.isBlank();
	}

	static void screenOpened(ScreenEvent.Init.Post event) {
		if (done || !(event.getScreen() instanceof TitleScreen || event.getScreen() instanceof DisconnectedScreen))
			return;
		Minecraft mc = Minecraft.getInstance();
		if (mc.level != null)
			return;
		done = true;
		if (mc.getLevelSource().levelExists(NAME))
			return;
		LOGGER.info("Dev new world: making '{}' with seed {}", NAME, SEED);
		LevelSettings settings = new LevelSettings(NAME, GameType.CREATIVE, false, Difficulty.PEACEFUL, true, new GameRules(), WorldDataConfiguration.DEFAULT);
		// (after this screen has finished being set up: the game is in the middle of showing it)
		mc.tell(() -> mc.createWorldOpenFlows().createFreshLevel(NAME, settings, new WorldOptions(SEED, true, false), WorldPresets::createNormalWorldDimensions,
			new TitleScreen()));
	}
}
