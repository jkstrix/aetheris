package com.comedymonkey.aetheris.mixin;

import java.nio.file.Path;
import java.util.function.Consumer;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

import com.mojang.datafixers.util.Pair;

import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.server.packs.repository.PackRepository;
import net.minecraft.world.level.WorldDataConfiguration;

/**
 * The game's own steps for making a world, for the Create world screen shown in place of the game's
 * (integration.menus.AetherisCreateWorldScreen): making it, the data packs' folder and list for the world, and putting a
 * new choice of data packs into effect. Each is the game's code, run as the game runs it; nothing is changed. Not
 * depended on: without this mixin the game's own Create world screen is shown.
 */
@Mixin(CreateWorldScreen.class)
public interface CreateWorldScreenAccessor {
	@Invoker("onCreate")
	void aetheris$create();

	@Invoker("getDataPackSelectionSettings")
	Pair<Path, PackRepository> aetheris$packSettings(WorldDataConfiguration configuration);

	@Invoker("tryApplyNewDataPacks")
	void aetheris$applyPacks(PackRepository repository, boolean dataPacks, Consumer<WorldDataConfiguration> back);
}
