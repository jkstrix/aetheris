package com.comedymonkey.aetheris.integration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.comedymonkey.aetheris.core.Engine;
import com.comedymonkey.aetheris.core.EngineController;
import com.comedymonkey.aetheris.terrain.TerrainRenderer;

import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FurnaceBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.server.level.ServerPlayer;

/**
 * A development aid, off unless the game is started with {@code -Daetheris.devScreenshots=true}: once the terrain
 * has been meshed, it saves a screenshot with the engine drawing, one of each G-buffer layer, then switches to vanilla
 * rendering and saves another from the same spot. The files, in the game's screenshots folder, show at a glance whether
 * the engine's picture matches the game's own and whether each layer holds what it should.
 * <p>
 * So that the two pictures can be compared fairly, it first quietens the scene in a single-player world: the player's
 * potion effects are removed (Night Vision would brighten everything and hide how darkness is drawn) and the weather is
 * cleared (raindrops fall in different places in each picture). It changes the world it is run in, which is why it is
 * never on by default.
 */
final class DevScreenshots {
	private static final Logger LOGGER = LoggerFactory.getLogger("Aetheris");
	private static final boolean ENABLED = Boolean.getBoolean("aetheris.devScreenshots");
	/** The time of day to set before the pictures ({@code -Daetheris.devTime}), or -1 to leave it. */
	/** Whether to build the showcase wall and move the player to it ({@code -Daetheris.devShowcase=true}). */
	private static final boolean SHOWCASE = Boolean.getBoolean("aetheris.devShowcase");
	/**
	 * Whether to open the video settings and save a picture of each of its sections, then of the first-launch suggestion
	 * ({@code -Daetheris.devSettings=true}).
	 */
	private static final boolean SETTINGS = Boolean.getBoolean("aetheris.devSettings");
	private static int settingsStage;
	/** The settings screen's sections pictured (the mods' buttons have theirs only with such a mod), and after them a search. */
	private static final com.comedymonkey.aetheris.integration.settings.Section[] SECTIONS = java.util.Arrays.stream(com.comedymonkey.aetheris.integration.settings.Section.values())
		.filter(section -> section != com.comedymonkey.aetheris.integration.settings.Section.MOD_BUTTONS).toArray(com.comedymonkey.aetheris.integration.settings.Section[]::new);
	private static final int SHOTS = SECTIONS.length + 1;
	/**
	 * Whether to open some of the game's dialogs and waiting screens, which the menus draw in Aetheris's look, and save a
	 * picture of each ({@code -Daetheris.devMenus=true}).
	 */
	private static final boolean MENUS = Boolean.getBoolean("aetheris.devMenus");
	private static int menusStage;
	/** The screens pictured, by the picture's name. */
	private static final java.util.List<java.util.Map.Entry<String, java.util.function.Supplier<net.minecraft.client.gui.screens.Screen>>> MENU_SCREENS = java.util.List.of(
		java.util.Map.entry("title", () -> new net.minecraft.client.gui.screens.TitleScreen()),
		java.util.Map.entry("pause", () -> new net.minecraft.client.gui.screens.PauseScreen(true)),
		java.util.Map.entry("lan", () -> new net.minecraft.client.gui.screens.ShareToLanScreen(null)),
		java.util.Map.entry("death", () -> new net.minecraft.client.gui.screens.DeathScreen(
			net.minecraft.network.chat.Component.translatable("death.attack.fall", Minecraft.getInstance().player.getDisplayName()), false)),
		java.util.Map.entry("restyled-options", () -> new net.minecraft.client.gui.screens.options.OptionsScreen(null, Minecraft.getInstance().options)),
		java.util.Map.entry("restyled-config", () -> new net.neoforged.neoforge.client.gui.ConfigurationScreen(
			net.neoforged.fml.ModList.get().getModContainerById("neoforge").orElseThrow(), null)),
		java.util.Map.entry("confirm", () -> new net.minecraft.client.gui.screens.ConfirmScreen(yes -> Minecraft.getInstance().setScreen(null),
			net.minecraft.network.chat.Component.translatable("selectWorld.deleteQuestion"),
			net.minecraft.network.chat.Component.translatable("selectWorld.deleteWarning", "New World"),
			net.minecraft.network.chat.Component.translatable("selectWorld.deleteButton"), net.minecraft.network.chat.CommonComponents.GUI_CANCEL)),
		java.util.Map.entry("alert", () -> new net.minecraft.client.gui.screens.AlertScreen(() -> Minecraft.getInstance().setScreen(null),
			net.minecraft.network.chat.Component.translatable("selectWorld.recreate.error.title"),
			net.minecraft.network.chat.Component.translatable("selectWorld.recreate.error.text"))),
		java.util.Map.entry("link", () -> new net.minecraft.client.gui.screens.ConfirmLinkScreen(yes -> Minecraft.getInstance().setScreen(null),
			"https://www.minecraft.net/", false)),
		java.util.Map.entry("error", () -> new net.minecraft.client.gui.screens.ErrorScreen(net.minecraft.network.chat.Component.translatable("selectWorld.unable_to_load"),
			net.minecraft.network.chat.Component.literal("level.dat: Unexpected end of file"))),
		java.util.Map.entry("message", () -> new net.minecraft.client.gui.screens.GenericMessageScreen(net.minecraft.network.chat.Component.translatable("menu.savingLevel"))),
		java.util.Map.entry("waiting", () -> net.minecraft.client.gui.screens.GenericWaitingScreen.createWaiting(
			net.minecraft.network.chat.Component.translatable("connect.connecting"), net.minecraft.network.chat.CommonComponents.GUI_CANCEL,
			() -> Minecraft.getInstance().setScreen(null))),
		// batch 5: Statistics, Players, Mods and the advancements (the Journal), each through the game's own screen (the swaps)
		java.util.Map.entry("stats", () -> new net.minecraft.client.gui.screens.achievement.StatsScreen(null, Minecraft.getInstance().player.getStats())),
		java.util.Map.entry("players", () -> new net.minecraft.client.gui.screens.social.SocialInteractionsScreen(null)),
		java.util.Map.entry("mods", () -> new net.neoforged.neoforge.client.gui.ModListScreen(null)),
		java.util.Map.entry("advancements", () -> new net.minecraft.client.gui.screens.advancements.AdvancementsScreen(
			Minecraft.getInstance().player.connection.getAdvancements(), null)),
		// batch 4: the Play screen through the game's own world and server lists (the swaps), its server forms, and each of
		// the Create world screen's sections (the first given the time the game takes to read its data packs)
		java.util.Map.entry("play-worlds", () -> new net.minecraft.client.gui.screens.worldselection.SelectWorldScreen(null)),
		java.util.Map.entry("play-servers", () -> new net.minecraft.client.gui.screens.multiplayer.JoinMultiplayerScreen(null)),
		java.util.Map.entry("play-add", () -> {
			if (Minecraft.getInstance().screen instanceof com.comedymonkey.aetheris.integration.menus.AetherisPlayScreen play)
				play.startAddingServer();
			return Minecraft.getInstance().screen;
		}),
		java.util.Map.entry("play-direct", () -> {
			if (Minecraft.getInstance().screen instanceof com.comedymonkey.aetheris.integration.menus.AetherisPlayScreen play)
				play.startDirectJoin();
			return Minecraft.getInstance().screen;
		}),
		java.util.Map.entry("create-loading", () -> {
			net.minecraft.client.gui.screens.worldselection.CreateWorldScreen.openFresh(Minecraft.getInstance(), null);
			return Minecraft.getInstance().screen;
		}),
		java.util.Map.entry("create-game", () -> Minecraft.getInstance().screen),
		createSection("create-world", com.comedymonkey.aetheris.integration.menus.AetherisCreateWorldScreen.Section.WORLD),
		createSection("create-rules", com.comedymonkey.aetheris.integration.menus.AetherisCreateWorldScreen.Section.RULES),
		createSection("create-packs", com.comedymonkey.aetheris.integration.menus.AetherisCreateWorldScreen.Section.DATA_PACKS),
		createSection("create-experiments", com.comedymonkey.aetheris.integration.menus.AetherisCreateWorldScreen.Section.EXPERIMENTS),
		java.util.Map.entry("progress", () -> {
			net.minecraft.client.gui.screens.ProgressScreen progress = new net.minecraft.client.gui.screens.ProgressScreen(false);
			progress.progressStartNoAbort(net.minecraft.network.chat.Component.translatable("menu.savingLevel"));
			progress.progressStage(net.minecraft.network.chat.Component.translatable("menu.savingChunks"));
			progress.progressStagePercentage(42);
			return progress;
		}));

	/** A picture of the Create world screen at a section (the screen shown, whatever it is, when it is not that screen). */
	private static java.util.Map.Entry<String, java.util.function.Supplier<net.minecraft.client.gui.screens.Screen>> createSection(String name,
		com.comedymonkey.aetheris.integration.menus.AetherisCreateWorldScreen.Section section) {
		return java.util.Map.entry(name, () -> {
			if (Minecraft.getInstance().screen instanceof com.comedymonkey.aetheris.integration.menus.AetherisCreateWorldScreen create)
				create.show(section);
			return Minecraft.getInstance().screen;
		});
	}

	/** Whether to stand some entities in front of the player ({@code -Daetheris.devEntities=true}). */
	private static final boolean ENTITIES = Boolean.getBoolean("aetheris.devEntities");
	/** Which way to turn the player before the pictures, as "yaw,pitch" ({@code -Daetheris.devLook}), or null. */
	private static final String LOOK = System.getProperty("aetheris.devLook");
	/** Whether to set some lights on the showcase's floor ({@code -Daetheris.devLights=true}). */
	private static final boolean LIGHTS = Boolean.getBoolean("aetheris.devLights");
	/** Whether to stand the player over the nearest open water, looking east ({@code -Daetheris.devWater=true}). */
	private static final boolean WATER = Boolean.getBoolean("aetheris.devWater");
	/** How many made-up light sources to ring the player with, for measuring what many lights cost ({@code -Daetheris.devFakeLights}). */
	private static final int FAKE_LIGHTS = Integer.getInteger("aetheris.devFakeLights", 0);
	/** Which hotbar slot to select before the pictures, 0 to 8 ({@code -Daetheris.devHold}), or -1 to leave it. */
	private static final int HOLD = Integer.getInteger("aetheris.devHold", -1);
	/** Whether to build a Create windmill beside the showcase ({@code -Daetheris.devCreate=true}); needs Create installed. */
	private static final boolean CREATE = Boolean.getBoolean("aetheris.devCreate");
	private static final long TIME = Long.getLong("aetheris.devTime", -1L);
	/** How long each view is left on screen before its picture, so the picture is of that view and nothing in between. */
	private static final long SETTLE_NANOS = 1_500_000_000L;
	private static final TerrainRenderer.DebugLayer[] LAYERS = TerrainRenderer.DebugLayer.values();

	/** -1: quieten the scene; 0: the engine's picture; 1 to the number of layers: each layer; then vanilla; then done. */
	private static int stage = -1;
	private static boolean fakeLightsSet;
	private static long readyAt;

	private DevScreenshots() {}

	static void afterFrame(EngineController controller) {
		if (DevPanorama.wanted() && !DevPanorama.done()) {
			DevPanorama.afterFrame(controller);
			if (DevPanorama.done() && !MENUS)
				quitIfAsked();
			return;
		}
		if (SETTINGS) {
			settingsPicture(controller);
			return;
		}
		if (MENUS) {
			menusPicture(controller);
			return;
		}
		if (DevHud.WANTED) {
			DevHud.afterFrame(controller);
			return;
		}
		// the showcase and the time of day can be asked for without the pictures
		if (!(ENABLED || SHOWCASE || TIME >= 0) || stage > LAYERS.length + 1)
			return;
		Minecraft mc = Minecraft.getInstance();
		if (mc.level == null || mc.screen != null)
			return;
		Engine engine = controller.engine();
		long now = System.nanoTime();
		if (stage == -1) {
			if (engine == null || !engine.terrainSettled())
				return;
			quieten(mc);
			if (!ENABLED) {
				stage = LAYERS.length + 2;
				return;
			}
			// longer than the rest: the effects and the weather take a few ticks to reach the client and fade out
			readyAt = now + SETTLE_NANOS * 4 + Long.getLong("aetheris.devWait", 0L) * 1_000_000_000L;
			stage = 0;
		} else if (stage == 0) {
			if (engine != null && FLY > 0 && fly(mc, engine, now))
				return;
			if (engine == null || now < readyAt)
				return;
			if (FAKE_LIGHTS > 0 && !fakeLightsSet) {
				// made-up lights in two rings round the player, a little above the ground; then a wait for the timings to settle
				double[] lights = new double[FAKE_LIGHTS * 7];
				for (int light = 0; light < FAKE_LIGHTS; light++) {
					double turn = light * 2 * Math.PI / FAKE_LIGHTS, ring = 3 + (light % 2) * 5;
					lights[light * 7] = mc.player.getX() + Math.cos(turn) * ring;
					lights[light * 7 + 1] = mc.player.getY() + 1.5;
					lights[light * 7 + 2] = mc.player.getZ() + Math.sin(turn) * ring;
					lights[light * 7 + 3] = 14;
					lights[light * 7 + 4] = lights[light * 7 + 5] = lights[light * 7 + 6] = 1;
				}
				engine.terrainRenderer().setExtraLights(lights);
				fakeLightsSet = true;
				readyAt = now + SETTLE_NANOS * 3;
				return;
			}
			report(mc, controller, "aetheris");
			grab(mc, "aetheris");
			next(engine, 1, now);
		} else if (stage < LAYERS.length) {
			// the layer set at the end of the previous stage has now been on screen for a while
			if (engine == null || now < readyAt)
				return;
			grab(mc, "layer-" + LAYERS[stage].name().toLowerCase(java.util.Locale.ROOT));
			next(engine, stage + 1, now);
		} else if (stage == LAYERS.length) {
			// the game's own picture, once it has rebuilt its chunks
			if (engine != null || !mc.levelRenderer.hasRenderedAllSections() || now < readyAt)
				return;
			report(mc, controller, "vanilla");
			grab(mc, "vanilla");
			AetherisConfig.ENABLED.set(true);
			stage++;
		} else {
			LOGGER.info("Development screenshots saved");
			stage++;
		}
	}

	/**
	 * Asks for the game's video settings screen, as the Options screen's button does, and saves a picture of whatever
	 * opens: with the mod working, that is Aetheris's own screen.
	 */
	private static void settingsPicture(EngineController controller) {
		Minecraft mc = Minecraft.getInstance();
		long now = System.nanoTime();
		if (settingsStage == 0) {
			if (mc.level == null || mc.screen != null || controller.engine() == null || !controller.engine().terrainSettled())
				return;
			// (the game's Options screen, as the title and pause menus open it: Aetheris's Settings screen opens in its place)
			mc.setScreen(new net.minecraft.client.gui.screens.options.OptionsScreen(null, mc.options));
			readyAt = now + SETTLE_NANOS;
			settingsStage = 1;
		} else if (settingsStage == 1 && now >= readyAt) {
			LOGGER.info("Asking for the Options screen opened {}", mc.screen == null ? "nothing" : mc.screen.getClass().getName());
			settingsStage = 2;
		} else if (settingsStage >= 2 && settingsStage < 2 + 2 * SHOTS && now >= readyAt) {
			// each section in turn, then a search: shown, then a frame later its picture taken
			int shot = (settingsStage - 2) / 2;
			if (!(mc.screen instanceof com.comedymonkey.aetheris.integration.settings.SettingsScreen screen)) {
				settingsStage = 2 + 2 * SHOTS;
				return;
			}
			boolean show = (settingsStage - 2) % 2 == 0;
			if (shot == SECTIONS.length) {
				if (show)
					screen.searchFor("chat");
				else {
					grab(mc, "settings-search");
					screen.searchFor("");
				}
			} else if (show)
				screen.showSection(SECTIONS[shot]);
			else
				grab(mc, "settings-" + SECTIONS[shot].key);
			readyAt = now + 300_000_000L;
			settingsStage++;
		} else if (settingsStage == 2 + 2 * SHOTS && now >= readyAt) {
			net.minecraft.client.gui.screens.Screen suggestion = com.comedymonkey.aetheris.integration.settings.SuggestionScreen.create(mc.screen,
				new com.comedymonkey.aetheris.integration.settings.ConfigStore(mc, mc.screen).card());
			if (suggestion != null)
				mc.setScreen(suggestion);
			readyAt = now + 500_000_000L;
			settingsStage++;
		} else if (settingsStage == 3 + 2 * SHOTS && now >= readyAt) {
			grab(mc, "suggestion");
			settingsStage++;
		} else if (settingsStage == 4 + 2 * SHOTS) {
			LOGGER.info("Development screenshots saved");
			settingsStage++;
			quitIfAsked();
		}
	}

	/** Opens each of MENU_SCREENS in turn in the world, and saves a picture of each as it is drawn: menus-confirm and so on. */
	private static void menusPicture(EngineController controller) {
		Minecraft mc = Minecraft.getInstance();
		long now = System.nanoTime();
		if (menusStage == 0) {
			if (mc.level == null || mc.screen != null || controller.engine() == null || !controller.engine().terrainSettled())
				return;
			readyAt = now;
			menusStage = 1;
			// the title screen's picture, not the graphics card suggestion that opens over the first one of a session
			System.setProperty("aetheris.noSuggestion", "true");
		} else if (menusStage <= 2 * MENU_SCREENS.size() && now >= readyAt) {
			// each screen in turn: opened, then a little later its picture taken
			var screen = MENU_SCREENS.get((menusStage - 1) / 2);
			boolean open = (menusStage - 1) % 2 == 0;
			// (moved on first: opening a screen can draw frames before it returns, as Create world's loading screen does)
			readyAt = now + 600_000_000L;
			menusStage++;
			if (open)
				mc.setScreen(screen.getValue().get());
			else {
				LOGGER.info("Menus picture {}: {}{}", screen.getKey(), mc.screen == null ? "nothing" : mc.screen.getClass().getName(),
					mc.screen != null && com.comedymonkey.aetheris.integration.menus.Menus.failed(mc.screen.getClass().getName()) ? ", its look failed" : "");
				// what is on the title and pause screens, for checking the slot for other mods' buttons
				if (mc.screen instanceof net.minecraft.client.gui.screens.TitleScreen || mc.screen instanceof net.minecraft.client.gui.screens.PauseScreen)
					for (var child : mc.screen.children())
						if (child instanceof net.minecraft.client.gui.components.AbstractWidget widget)
							LOGGER.info("  widget {} '{}' at {} {} size {} {}", widget.getClass().getName(), widget.getMessage().getString(), widget.getX(), widget.getY(),
								widget.getWidth(), widget.getHeight());
				grab(mc, "menus-" + screen.getKey());
			}
		} else if (menusStage == 2 * MENU_SCREENS.size() + 1 && now >= readyAt) {
			mc.setScreen(null);
			LOGGER.info("Development screenshots saved");
			menusStage++;
			quitIfAsked();
		}
	}

	/** Quits the game once the pictures are taken, when asked to ({@code -Daetheris.devQuit=true}): for runs nobody watches. */
	private static void quitIfAsked() {
		if (Boolean.getBoolean("aetheris.devQuit")) {
			LOGGER.info("Development pictures done: quitting, as asked");
			Minecraft.getInstance().stop();
		}
	}

	/**
	 * A button added to the title and pause screens as another mod would add one, through NeoForge's event, for seeing
	 * the menus' slot for other mods' buttons ({@code -Daetheris.devModButton=true}, and with the menus' pictures).
	 */
	static void devModButton(net.neoforged.neoforge.client.event.ScreenEvent.Init.Post event) {
		if (event.getScreen() instanceof net.minecraft.client.gui.screens.TitleScreen || event.getScreen() instanceof net.minecraft.client.gui.screens.PauseScreen)
			event.addListener(net.minecraft.client.gui.components.Button.builder(net.minecraft.network.chat.Component.literal("World map (a mod's button)"),
				button -> LOGGER.info("The development mod button was pressed")).bounds(event.getScreen().width / 2 - 100, 4, 200, 20).build());
	}

	static boolean devModButtonWanted() {
		return MENUS || Boolean.getBoolean("aetheris.devModButton");
	}

	/**
	 * Blocks a second to carry the player east through the last eight seconds of the wait before the pictures
	 * ({@code -Daetheris.devFly}), 0 for not at all: for measuring what far terrain costs while the camera moves.
	 */
	private static final double FLY = Double.parseDouble(System.getProperty("aetheris.devFly", "0"));
	private static long flyBegan;
	private static double flyFromX;
	private static boolean flyPictured;

	/** Carries the player east; says what far terrain did meanwhile when the flight is over. Whether the flight is still on. */
	private static boolean fly(Minecraft mc, Engine engine, long now) {
		IntegratedServer server = mc.getSingleplayerServer();
		if (server == null || mc.player == null || flyBegan < 0 || now < readyAt - 8_000_000_000L)
			return false;
		if (flyBegan == 0) {
			flyBegan = now;
			flyFromX = mc.player.getX();
			// (asking empties the "most" figures, so that what is said after the flight is of the flight alone)
			LOGGER.info("Development flight begins; far terrain before it: {}", engine.terrainRenderer().describeFarTerrain());
		}
		if (now >= readyAt) {
			flyBegan = -1;
			LOGGER.info("Development flight: {} blocks in 8 seconds; far terrain during it: {}", Math.round(mc.player.getX() - flyFromX),
				engine.terrainRenderer().describeFarTerrain());
			// and a wait for what the flight left behind to settle before the pictures
			readyAt = now + SETTLE_NANOS * 4;
			return true;
		}
		// a picture in mid-flight, of far terrain as it is while it is still arriving
		if (!flyPictured && now - flyBegan > 5_000_000_000L) {
			flyPictured = true;
			grab(mc, "flight");
		}
		double x = flyFromX + (now - flyBegan) / 1.0e9 * FLY;
		server.execute(() -> {
			for (ServerPlayer player : server.getPlayerList().getPlayers())
				player.teleportTo(server.overworld(), x, player.getY(), player.getZ(), player.getYRot(), player.getXRot());
		});
		return true;
	}

	/** Removes the player's effects and clears the weather, on the single-player server. Does nothing on a remote server. */
	private static void quieten(Minecraft mc) {
		IntegratedServer server = mc.getSingleplayerServer();
		if (server == null) {
			LOGGER.info("Development screenshots: not a single-player world, so the scene is left as it is");
			return;
		}
		server.execute(() -> {
			for (ServerPlayer player : server.getPlayerList().getPlayers())
				player.removeAllEffects();
			// clear for five minutes, then whatever the world decides
			server.overworld().setWeatherParameters(6000, 0, false, false);
			if (TIME >= 0)
				server.overworld().setDayTime(TIME);
			if (SHOWCASE)
				for (ServerPlayer player : server.getPlayerList().getPlayers())
					showcase(server.overworld(), player);
			if (LOOK != null)
				for (ServerPlayer player : server.getPlayerList().getPlayers()) {
					String[] look = LOOK.split(",");
					player.teleportTo(server.overworld(), player.getX(), player.getY(), player.getZ(), Float.parseFloat(look[0]), Float.parseFloat(look[1]));
				}
			if (LIGHTS)
				lights(server.overworld());
			if (CREATE)
				windmill(server.overworld());
			// -Daetheris.devTorches=true sets four torches on the ground round the player, for seeing what a torch set down does
			if (Boolean.getBoolean("aetheris.devTorches"))
				for (ServerPlayer player : server.getPlayerList().getPlayers()) {
					ServerLevel level = player.serverLevel();
					for (int[] offset : new int[][] {{2, 0}, {-2, 0}, {0, 2}, {0, -2}}) {
						BlockPos at = level.getHeightmapPos(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
							player.blockPosition().offset(offset[0], 0, offset[1]));
						level.setBlockAndUpdate(at, Blocks.TORCH.defaultBlockState());
					}
				}
			if (WATER)
				for (ServerPlayer player : server.getPlayerList().getPlayers())
					water(server.overworld(), player);
			if (ENTITIES)
				for (ServerPlayer player : server.getPlayerList().getPlayers())
					entities(server.overworld(), player);
		});
		// The game remakes its frame's textures, as it does when the interface's scale is changed: the engine must notice,
		// or every picture after this is drawn into textures that no longer exist.
		mc.resizeDisplay();
		// -Daetheris.devThird=true looks back at the player from in front, to see how an entity is lit
		if (Boolean.getBoolean("aetheris.devThird"))
			mc.options.setCameraType(net.minecraft.client.CameraType.THIRD_PERSON_FRONT);
		// -Daetheris.devClouds=true switches the game's clouds on, which the engine's clouds wait for
		if (Boolean.getBoolean("aetheris.devClouds"))
			mc.options.cloudStatus().set(net.minecraft.client.CloudStatus.FANCY);
		if (HOLD >= 0 && mc.player != null)
			mc.player.getInventory().selected = HOLD;
		LOGGER.info("Development screenshots: removed the player's effects and cleared the weather");
	}

	/**
	 * Builds, once for a world, on the surface above the player, a floor and a wall of blocks whose textures have relief and varied
	 * materials, facing east so the morning sun strikes it, and stands the player in front of it looking at it.
	 */
	private static void showcase(ServerLevel level, ServerPlayer player) {
		// Built once for a world: where it stands is written down, and later runs only put the player back in front of it.
		// (Before it was written down each run built another on top of the last, and they climbed towards the sky.)
		java.nio.file.Path record = level.getServer().getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT).resolve("aetheris-showcase.txt");
		try {
			if (java.nio.file.Files.exists(record)) {
				String[] at = java.nio.file.Files.readString(record).trim().split(" ");
				player.teleportTo(level, Integer.parseInt(at[0]) + 1.5, Integer.parseInt(at[1]) + 1, Integer.parseInt(at[2]) + 0.5, 90, 18);
				return;
			}
			// a showcase from before they were written down: the player is standing on its floor, so that one is kept
			net.minecraft.world.level.block.state.BlockState under = level.getBlockState(player.blockPosition().below());
			if (under.is(Blocks.STONE_BRICKS) || under.is(Blocks.COBBLESTONE)) {
				java.nio.file.Files.writeString(record, (player.blockPosition().getX() - 1) + " " + (player.blockPosition().getY() - 1) + " " + player.blockPosition().getZ());
				LOGGER.info("Development showcase: keeping the one the player is standing on");
				return;
			}
		} catch (java.io.IOException | RuntimeException e) {
			LOGGER.warn("Development showcase: its record could not be read or written, so it is not built", e);
			return;
		}
		int x = player.blockPosition().getX(), z = player.blockPosition().getZ();
		int floor = level.getMinBuildHeight();
		for (int dx = -4; dx <= 3; dx++)
			for (int dz = -4; dz <= 4; dz++)
				floor = Math.max(floor, level.getHeight(Heightmap.Types.MOTION_BLOCKING, x + dx, z + dz));
		for (int dx = -4; dx <= 3; dx++)
			for (int dz = -4; dz <= 4; dz++) {
				level.setBlockAndUpdate(new BlockPos(x + dx, floor, z + dz), (dx + dz & 1) == 0 ? Blocks.STONE_BRICKS.defaultBlockState() : Blocks.COBBLESTONE.defaultBlockState());
				for (int dy = 1; dy <= 5; dy++)
					level.setBlockAndUpdate(new BlockPos(x + dx, floor + dy, z + dz), Blocks.AIR.defaultBlockState());
			}
		Block[][] wall = {{Blocks.BOOKSHELF, Blocks.FURNACE, Blocks.CRAFTING_TABLE, Blocks.BRICKS, Blocks.OAK_PLANKS},
			{Blocks.IRON_BLOCK, Blocks.GOLD_BLOCK, Blocks.DEEPSLATE_BRICKS, Blocks.BOOKSHELF, Blocks.FURNACE}};
		for (int row = 0; row < wall.length; row++)
			for (int column = 0; column < wall[row].length; column++) {
				BlockState state = wall[row][column].defaultBlockState();
				if (state.hasProperty(FurnaceBlock.FACING))
					state = state.setValue(FurnaceBlock.FACING, Direction.EAST);
				level.setBlockAndUpdate(new BlockPos(x - 3, floor + 1 + row, z - 2 + column), state);
			}
		// a shallow pool between the player and the wall, and glass at either end of it, for the blended pass
		for (int dx = -2; dx <= -1; dx++)
			for (int dz = -1; dz <= 1; dz++) {
				level.setBlockAndUpdate(new BlockPos(x + dx, floor - 1, z + dz), Blocks.STONE.defaultBlockState());
				level.setBlockAndUpdate(new BlockPos(x + dx, floor, z + dz), Blocks.WATER.defaultBlockState());
			}
		level.setBlockAndUpdate(new BlockPos(x - 2, floor + 1, z + 3), Blocks.LIGHT_BLUE_STAINED_GLASS.defaultBlockState());
		level.setBlockAndUpdate(new BlockPos(x - 2, floor + 2, z + 3), Blocks.GLASS.defaultBlockState());
		level.setBlockAndUpdate(new BlockPos(x - 2, floor + 1, z - 3), Blocks.RED_STAINED_GLASS.defaultBlockState());
		// yaw 90 looks west, at the wall
		player.teleportTo(level, x + 1.5, floor + 1, z + 0.5, 90, 18);
		try {
			java.nio.file.Files.writeString(record, x + " " + floor + " " + z);
		} catch (java.io.IOException e) {
			LOGGER.warn("Development showcase: where it stands could not be written down", e);
		}
	}

	/**
	 * Stands a few creatures that do not wander (armour stands) and a chest in front of the player, for judging how what
	 * the game draws is lit. They stay in the world; asked for again, more are added.
	 */
	private static void entities(ServerLevel level, ServerPlayer player) {
		BlockPos feet = player.blockPosition();
		for (int i = -1; i <= 1; i++) {
			net.minecraft.world.entity.decoration.ArmorStand stand = new net.minecraft.world.entity.decoration.ArmorStand(level, feet.getX() - 1.5,
				feet.getY(), feet.getZ() + 0.5 + i * 1.5);
			stand.setYRot(-90);
			stand.setItemSlot(net.minecraft.world.entity.EquipmentSlot.CHEST, new net.minecraft.world.item.ItemStack(
				i == 0 ? net.minecraft.world.item.Items.IRON_CHESTPLATE : net.minecraft.world.item.Items.LEATHER_CHESTPLATE));
			level.addFreshEntity(stand);
		}
	}

	/** Sets a torch, a soul lantern and a redstone torch on the showcase's floor, in front of its wall. */
	private static void lights(ServerLevel level) {
		java.nio.file.Path record = level.getServer().getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT).resolve("aetheris-showcase.txt");
		try {
			String[] at = java.nio.file.Files.readString(record).trim().split(" ");
			int x = Integer.parseInt(at[0]), floor = Integer.parseInt(at[1]), z = Integer.parseInt(at[2]);
			level.setBlockAndUpdate(new BlockPos(x - 2, floor + 1, z - 2), Blocks.AIR.defaultBlockState());
			level.setBlockAndUpdate(new BlockPos(x, floor + 1, z - 3), Blocks.TORCH.defaultBlockState());
			// and a post beside the torch, for the torch to cast a shadow of
			level.setBlockAndUpdate(new BlockPos(x - 1, floor + 1, z - 2), Blocks.OAK_LOG.defaultBlockState());
			level.setBlockAndUpdate(new BlockPos(x - 1, floor + 2, z - 2), Blocks.OAK_LOG.defaultBlockState());
			level.setBlockAndUpdate(new BlockPos(x - 2, floor + 1, z + 2), Blocks.SOUL_LANTERN.defaultBlockState());
			level.setBlockAndUpdate(new BlockPos(x, floor + 1, z + 3), Blocks.REDSTONE_TORCH.defaultBlockState());
		} catch (java.io.IOException | RuntimeException e) {
			LOGGER.warn("Development lights: there is no showcase to set them on", e);
		}
	}

	/**
	 * Finds the nearest open water at sea level (water for four blocks every way), sets one block just above it to stand
	 * on, and stands the player there looking east, low over the water, towards the morning sun.
	 */
	private static void water(ServerLevel level, ServerPlayer player) {
		int sea = level.getSeaLevel() - 1;
		BlockPos from = player.blockPosition();
		BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
		for (int radius = 8; radius <= 160; radius += 8)
			for (int dx = -radius; dx <= radius; dx += 8)
				search:
				for (int dz = -radius; dz <= radius; dz += 8) {
					if (Math.max(Math.abs(dx), Math.abs(dz)) != radius)
						continue;
					for (int ox = -4; ox <= 4; ox += 2)
						for (int oz = -4; oz <= 4; oz += 2)
							if (!level.getFluidState(at.set(from.getX() + dx + ox, sea, from.getZ() + dz + oz)).is(net.minecraft.tags.FluidTags.WATER))
								continue search;
					// (open to the sky: a flooded cave at sea level is not the lake that is wanted)
					if (!level.canSeeSky(new BlockPos(from.getX() + dx, sea + 1, from.getZ() + dz)))
						continue;
					int x = from.getX() + dx, z = from.getZ() + dz;
					// -Daetheris.devHigh=true stands the player 60 blocks above the water instead, looking down across it
					// -Daetheris.devDive=4 stands the player that many blocks under the water instead, on a block set there
					int dive = Integer.getInteger("aetheris.devDive", 0);
					if (dive > 0) {
						level.setBlockAndUpdate(new BlockPos(x, sea - dive - 1, z), Blocks.STONE.defaultBlockState());
						player.teleportTo(level, x + 0.5, sea - dive, z + 0.5, -90, -20);
						LOGGER.info("Development water view: standing {} blocks under open water at {} {} {}", dive, x, sea - dive, z);
						return;
					}
					int up = Boolean.getBoolean("aetheris.devHigh") ? 60 : 1;
					level.setBlockAndUpdate(new BlockPos(x, sea + up, z), Blocks.STONE.defaultBlockState());
					player.teleportTo(level, x + 0.5, sea + up + 1, z + 0.5, -90, up > 1 ? 24 : 14);
					LOGGER.info("Development water view: standing over open water at {} {} {}", x, sea + 2, z);
					return;
				}
		LOGGER.warn("Development water view: no open water within 160 blocks");
	}

	/**
	 * Builds a Create windmill behind the showcase's wall, facing the player: a post, a windmill bearing on top of it,
	 * and nine sails in a cross in front of the bearing, then asks the bearing to assemble them, after which Create turns
	 * them by itself. Create is not something this mod is built against, so its blocks are found by name and the
	 * bearing's "assemble" is called by name; if any of that is not there, it is logged and nothing is built.
	 */
	private static void windmill(ServerLevel level) {
		java.nio.file.Path record = level.getServer().getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT).resolve("aetheris-showcase.txt");
		try {
			String[] at = java.nio.file.Files.readString(record).trim().split(" ");
			int x = Integer.parseInt(at[0]) - 8, floor = Integer.parseInt(at[1]), z = Integer.parseInt(at[2]);
			Block bearing = net.minecraft.core.registries.BuiltInRegistries.BLOCK.get(net.minecraft.resources.ResourceLocation.parse("create:windmill_bearing"));
			Block sail = net.minecraft.core.registries.BuiltInRegistries.BLOCK.get(net.minecraft.resources.ResourceLocation.parse("create:white_sail"));
			if (bearing == Blocks.AIR || sail == Blocks.AIR) {
				LOGGER.warn("Development windmill: Create's blocks were not found, so none is built");
				return;
			}
			for (int dy = 0; dy <= 7; dy++)
				level.setBlockAndUpdate(new BlockPos(x, floor + dy, z), Blocks.SPRUCE_LOG.defaultBlockState());
			BlockPos hub = new BlockPos(x, floor + 8, z);
			BlockState facing = bearing.defaultBlockState();
			if (facing.hasProperty(net.minecraft.world.level.block.state.properties.BlockStateProperties.FACING))
				facing = facing.setValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.FACING, Direction.EAST);
			level.setBlockAndUpdate(hub, facing);
			BlockState cloth = sail.defaultBlockState();
			if (cloth.hasProperty(net.minecraft.world.level.block.state.properties.BlockStateProperties.FACING))
				cloth = cloth.setValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.FACING, Direction.EAST);
			for (int arm = -3; arm <= 3; arm++) {
				level.setBlockAndUpdate(hub.offset(1, arm, 0), cloth);
				level.setBlockAndUpdate(hub.offset(1, 0, arm), cloth);
			}
			net.minecraft.world.level.block.entity.BlockEntity entity = level.getBlockEntity(hub);
			if (entity == null) {
				LOGGER.warn("Development windmill: the bearing has no block entity");
				return;
			}
			entity.getClass().getMethod("assemble").invoke(entity);
			LOGGER.info("Development windmill: built and asked to assemble at {} ({})", hub, entity.getClass().getName());
		} catch (java.io.IOException | ReflectiveOperationException | RuntimeException e) {
			LOGGER.warn("Development windmill: could not be built", e);
		}
	}

	/** Moves on: shows the next layer, or after the last one hands the frame back to vanilla. */
	private static void next(Engine engine, int nextStage, long now) {
		stage = nextStage;
		if (nextStage < LAYERS.length) {
			engine.terrainRenderer().setDebugLayer(LAYERS[nextStage]);
			readyAt = now + SETTLE_NANOS;
		} else {
			engine.terrainRenderer().setDebugLayer(TerrainRenderer.DebugLayer.NONE);
			AetherisConfig.ENABLED.set(false);
			// the game rebuilds every chunk before its picture
			readyAt = now + SETTLE_NANOS * 3;
		}
	}

	/**
	 * Says who is drawing the terrain at the moment of a picture: how many sections the game itself has geometry for and
	 * is drawing, and how many the engine drew. While the engine is on the first must be zero.
	 */
	static void report(Minecraft mc, EngineController controller, String name) {
		Engine engine = controller.engine();
		LOGGER.info("At the {} picture: the game is drawing {} sections of its own; the engine drew {} + {} of its {} solid sections and {} blended",
			name, mc.levelRenderer.countRenderedSections(), engine == null ? 0 : engine.terrainRenderer().solidDrawnFirstPass(),
			engine == null ? 0 : engine.terrainRenderer().solidDrawnSecondPass(), engine == null ? 0 : engine.terrainRenderer().solidSections(),
			engine == null ? 0 : engine.terrainRenderer().sectionsDrawn());
		LOGGER.info("At the {} picture: {} frames a second by the game's own count", name, mc.getFps());
		LOGGER.info("At the {} picture: {}", name, AetherisClient.segments().line());
		// who shows the picture: OpenGL's swap, or Vulkan's swapchain with its present mode and what the hand-over costs
		LOGGER.info("At the {} picture: {}", name, VulkanPresenting.describe());
		// frame generation: frames drawn and shown a second, whether generated ones are shown, its GPU time, the delay it adds
		LOGGER.info("At the {} picture: {}", name, FrameGenerating.describe());
		// motion blur: the shutter, what this frame was measured against, whether the hand was kept out, its GPU time
		LOGGER.info("At the {} picture: {}", name, MotionBlurring.describe(engine));
		if (engine != null) {
			LOGGER.info("At the {} picture: frame {} ms median; world pass {} ms CPU, {} ms GPU", name,
				String.format(java.util.Locale.ROOT, "%.3f", engine.frameTimes().percentileMillis(0.5)),
				String.format(java.util.Locale.ROOT, "%.3f", engine.levelCpuMillis()), String.format(java.util.Locale.ROOT, "%.3f", engine.levelGpuMillis()));
			engine.terrainRenderer().timings().lines().forEach(line -> LOGGER.info("  {}", line));
			// Sable's sub-levels, Create's contraptions and Flywheel's drawing through the engine: what there is of each, and
			// what telling the renderer of them costs (docs/phases/15-idle-cost-of-moving-structures.md)
			LOGGER.info("  {}", MovingStructureFeed.describe(engine.terrainRenderer()));
			LOGGER.info("  far terrain: {}", engine.terrainRenderer().describeFarTerrain());
			LOGGER.info("  far drawn: {}", engine.terrainRenderer().describeFarDrawn());
			LOGGER.info("  {}", EntityCapture.describe());
			LOGGER.info("  {}", BlockEntityCapture.describe());
			// the signs' text the engine draws in the game's place (docs/phases/15-glowing-sign-text.md)
			LOGGER.info("  {}", SignTexts.describe());
			// where waterfalls land, and what the foam's field was told of them (Waterfall Foam)
			LOGGER.info("  {}", com.comedymonkey.aetheris.integration.terrain.WaterfallSpray.describe());
			LOGGER.info("  upscaling: {}", AetherisClient.upscalingState());
			if (AetherisConfig.AUTO_EXPOSURE.get())
				LOGGER.info("  {}", AutoExposure.describe());
			LOGGER.info("  shadow maps drawn that frame: {}; light sources in use: {}; light shadow pictures drawn: {}", engine.terrainRenderer().shadowRedraws(), engine.terrainRenderer().lightsInUse(),
					engine.terrainRenderer().lightShadowRedraws());
			// the far lamps: how many, and their grid, and when it was last built (docs/phases/16-far-lamps.md)
			LOGGER.info("  light sources {}", engine.terrainRenderer().describeFarLamps());
			// video memory: the engine's own count, and the driver's heaps where a Vulkan device can say (memory.DeviceHeaps)
			LOGGER.info("  engine video memory: {} MB as the engine counts what it asked for", engine.budget().totalUsed() >> 20);
			for (String line : com.comedymonkey.aetheris.memory.DeviceHeaps.lines())
				LOGGER.info("  {}", line);
		}
		// the whole frame, part by part, on the CPU and on the GPU, the parts adding up to the frame (diag.WholeFrame;
		// docs/phases/15-the-whole-frame-accounted-for.md); with vanilla rendering, the CPU alone
		for (String line : com.comedymonkey.aetheris.diag.WholeFrame.lines())
			LOGGER.info("At the {} picture: {}", name, line);
	}

	static void grab(Minecraft mc, String name) {
		// (the first part of the name can be chosen, so that two instances taking pictures at once do not overwrite each other's)
		Screenshot.grab(mc.gameDirectory, System.getProperty("aetheris.devPrefix", "dev") + "-" + name + ".png", mc.getMainRenderTarget(), message -> LOGGER.info("Saved {}", message.getString()));
	}
}
