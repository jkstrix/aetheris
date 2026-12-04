package com.comedymonkey.aetheris.integration.menus;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * What becomes of each of the game's screens under the modern menus (the plan's table, "Every menu and what happens to
 * it"): replaced by Aetheris's (rebuilt, or the game's screen drawn in Aetheris's look), restyled (the game's layout kept,
 * its panel and buttons Aetheris's), or left alone (the game itself, not a menu). Every screen class in the game's jar
 * and NeoForge's is in exactly one of the three (MenuCoverageTest), so a game update that adds a screen is noticed.
 * <p>
 * Replaced is the plan, not yet all built: {@link #BUILT} says which are.
 */
public final class MenuCoverage {
	private static final String SCREENS = "net.minecraft.client.gui.screens.", NEOFORGE = "net.neoforged.neoforge.client.gui.";

	/** Rebuilt as Aetheris's own screens, or drawn in Aetheris's look. */
	public static final Set<String> REPLACED = Set.of(
		// start, and play
		SCREENS + "TitleScreen", SCREENS + "worldselection.SelectWorldScreen", SCREENS + "worldselection.EditWorldScreen", SCREENS + "BackupConfirmScreen",
		SCREENS + "worldselection.OptimizeWorldScreen", SCREENS + "RecoverWorldDataScreen", SCREENS + "worldselection.CreateWorldScreen",
		SCREENS + "worldselection.ExperimentsScreen", NEOFORGE + "ScrollableExperimentsScreen", SCREENS + "worldselection.EditGameRulesScreen",
		SCREENS + "packs.PackSelectionScreen", SCREENS + "CreateFlatWorldScreen", SCREENS + "PresetFlatWorldScreen", SCREENS + "CreateBuffetWorldScreen",
		SCREENS + "multiplayer.JoinMultiplayerScreen", SCREENS + "EditServerScreen", SCREENS + "DirectJoinServerScreen", SCREENS + "multiplayer.SafetyScreen",
		// settings
		SCREENS + "options.OptionsScreen", SCREENS + "options.AccessibilityOptionsScreen", SCREENS + "options.ChatOptionsScreen",
		SCREENS + "options.controls.ControlsScreen", SCREENS + "options.controls.KeyBindsScreen", SCREENS + "options.FontOptionsScreen",
		SCREENS + "options.LanguageSelectScreen", SCREENS + "options.MouseSettingsScreen", SCREENS + "options.OnlineOptionsScreen",
		SCREENS + "options.SkinCustomizationScreen", SCREENS + "options.SoundOptionsScreen", SCREENS + "options.VideoSettingsScreen",
		SCREENS + "options.UnsupportedGraphicsWarningScreen", SCREENS + "telemetry.TelemetryInfoScreen", SCREENS + "CreditsAndAttributionScreen",
		// in game
		SCREENS + "PauseScreen", SCREENS + "ShareToLanScreen", SCREENS + "achievement.StatsScreen", SCREENS + "social.SocialInteractionsScreen",
		SCREENS + "DeathScreen", NEOFORGE + "ModListScreen",
		// rebuilt rather than restyled, by the owner's decision D4
		SCREENS + "advancements.AdvancementsScreen",
		// waiting, and dialogs
		SCREENS + "LevelLoadingScreen", SCREENS + "ReceivingLevelScreen", SCREENS + "ProgressScreen", SCREENS + "GenericMessageScreen",
		SCREENS + "GenericWaitingScreen", SCREENS + "ConfirmScreen", SCREENS + "AlertScreen", SCREENS + "ConfirmLinkScreen", SCREENS + "NoticeWithLinkScreen",
		SCREENS + "ErrorScreen", SCREENS + "OutOfMemoryScreen", SCREENS + "DatapackLoadFailureScreen", SCREENS + "worldselection.ConfirmExperimentalFeaturesScreen");

	/** Of those replaced, the ones built so far. */
	public static final Set<String> BUILT = Set.of(SCREENS + "options.VideoSettingsScreen", SCREENS + "LevelLoadingScreen", SCREENS + "ReceivingLevelScreen",
		SCREENS + "ProgressScreen", SCREENS + "GenericMessageScreen", SCREENS + "GenericWaitingScreen", SCREENS + "ConfirmScreen", SCREENS + "AlertScreen",
		SCREENS + "ConfirmLinkScreen", SCREENS + "NoticeWithLinkScreen", SCREENS + "ErrorScreen", SCREENS + "OutOfMemoryScreen",
		SCREENS + "DatapackLoadFailureScreen", SCREENS + "worldselection.ConfirmExperimentalFeaturesScreen",
		// batch 2
		SCREENS + "TitleScreen", SCREENS + "PauseScreen", SCREENS + "ShareToLanScreen", SCREENS + "DeathScreen",
		// batch 3: the one Settings screen (the pack screen as the resource packs'; as the data packs' it comes with the Play screen)
		SCREENS + "options.OptionsScreen", SCREENS + "options.AccessibilityOptionsScreen", SCREENS + "options.ChatOptionsScreen",
		SCREENS + "options.controls.ControlsScreen", SCREENS + "options.controls.KeyBindsScreen", SCREENS + "options.FontOptionsScreen",
		SCREENS + "options.LanguageSelectScreen", SCREENS + "options.MouseSettingsScreen", SCREENS + "options.OnlineOptionsScreen",
		SCREENS + "options.SkinCustomizationScreen", SCREENS + "options.SoundOptionsScreen", SCREENS + "telemetry.TelemetryInfoScreen",
		SCREENS + "CreditsAndAttributionScreen",
		// batch 4: the one Play screen (Worlds, with the edit form; Servers, with the add, edit and direct join forms) and
		// the Create world screen (with its game rules, data packs and experiments as sections)
		SCREENS + "worldselection.SelectWorldScreen", SCREENS + "worldselection.EditWorldScreen", SCREENS + "multiplayer.JoinMultiplayerScreen",
		SCREENS + "EditServerScreen", SCREENS + "DirectJoinServerScreen", SCREENS + "worldselection.CreateWorldScreen",
		SCREENS + "worldselection.EditGameRulesScreen", SCREENS + "worldselection.ExperimentsScreen", NEOFORGE + "ScrollableExperimentsScreen",
		// batch 5: Statistics, Players and Mods, and the advancements as the Journal (the design the owner chose)
		SCREENS + "achievement.StatsScreen", SCREENS + "social.SocialInteractionsScreen", NEOFORGE + "ModListScreen",
		SCREENS + "advancements.AdvancementsScreen");

	/** The game's layout kept, its panel and buttons in Aetheris's look. */
	public static final Set<String> RESTYLED = Set.of(SCREENS + "AccessibilityOnboardingScreen", SCREENS + "DemoIntroScreen", SCREENS + "ConnectScreen",
		SCREENS + "DisconnectedScreen", SCREENS + "multiplayer.ServerReconfigScreen", SCREENS + "multiplayer.ServerLinksScreen",
		NEOFORGE + "ModMismatchDisconnectedScreen", NEOFORGE + "ConfigurationScreen",
		SCREENS + "reporting.ChatReportScreen", SCREENS + "reporting.ChatSelectionScreen", SCREENS + "reporting.NameReportScreen",
		SCREENS + "reporting.ReportPlayerScreen", SCREENS + "reporting.ReportReasonSelectionScreen", SCREENS + "reporting.SkinReportScreen");
	/** Restyled too: every Realms screen (Mojang's service, with its own account steps). */
	public static final List<String> RESTYLED_PACKAGES = List.of("com.mojang.realmsclient.");

	/** The game itself, not a menu; and NeoForge's loading errors, which must work when mods (Aetheris among them) fail to load. */
	public static final Set<String> LEFT_ALONE = Set.of(NEOFORGE + "LoadingErrorScreen", SCREENS + "ChatScreen", SCREENS + "InBedChatScreen",
		SCREENS + "debug.GameModeSwitcherScreen", SCREENS + "WinScreen");
	/** Left alone too: every inventory and container, and the sign, book and command block editors. */
	public static final List<String> LEFT_ALONE_PACKAGES = List.of(SCREENS + "inventory.");

	private MenuCoverage() {}

	/** The groups a screen class is in, by name: "replaced", "restyled", "left alone"; empty when it is in none. */
	public static List<String> groups(String className) {
		List<String> groups = new ArrayList<>();
		if (REPLACED.contains(className))
			groups.add("replaced");
		if (RESTYLED.contains(className) || RESTYLED_PACKAGES.stream().anyMatch(className::startsWith))
			groups.add("restyled");
		if (LEFT_ALONE.contains(className) || LEFT_ALONE_PACKAGES.stream().anyMatch(className::startsWith))
			groups.add("left alone");
		return groups;
	}
}
