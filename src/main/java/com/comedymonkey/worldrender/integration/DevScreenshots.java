package com.comedymonkey.worldrender.integration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.comedymonkey.worldrender.core.Engine;
import com.comedymonkey.worldrender.core.EngineController;
import com.comedymonkey.worldrender.terrain.TerrainRenderer;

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
 * A development aid, off unless the game is started with {@code -Dworldrender.devScreenshots=true}: once the terrain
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
	private static final Logger LOGGER = LoggerFactory.getLogger("WorldRender");
	private static final boolean ENABLED = Boolean.getBoolean("worldrender.devScreenshots");
	/** The time of day to set before the pictures ({@code -Dworldrender.devTime}), or -1 to leave it. */
	/** Whether to build the showcase wall and move the player to it ({@code -Dworldrender.devShowcase=true}). */
	private static final boolean SHOWCASE = Boolean.getBoolean("worldrender.devShowcase");
	/** Whether to open the video settings and save a picture of the screen ({@code -Dworldrender.devSettings=true}). */
	private static final boolean SETTINGS = Boolean.getBoolean("worldrender.devSettings");
	private static int settingsStage;
	private static final long TIME = Long.getLong("worldrender.devTime", -1L);
	/** How long each view is left on screen before its picture, so the picture is of that view and nothing in between. */
	private static final long SETTLE_NANOS = 1_500_000_000L;
	private static final TerrainRenderer.DebugLayer[] LAYERS = TerrainRenderer.DebugLayer.values();

	/** -1: quieten the scene; 0: the engine's picture; 1 to the number of layers: each layer; then vanilla; then done. */
	private static int stage = -1;
	private static long readyAt;

	private DevScreenshots() {}

	static void afterFrame(EngineController controller) {
		if (SETTINGS) {
			settingsPicture(controller);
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
			readyAt = now + SETTLE_NANOS * 4;
			stage = 0;
		} else if (stage == 0) {
			if (engine == null || now < readyAt)
				return;
			report(mc, controller, "worldrender");
			grab(mc, "worldrender");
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
			WorldRenderConfig.ENABLED.set(true);
			stage++;
		} else {
			LOGGER.info("Development screenshots saved");
			stage++;
		}
	}

	/**
	 * Asks for the game's video settings screen, as the Options screen's button does, and saves a picture of whatever
	 * opens: with the mod working, that is WorldRender's own screen.
	 */
	private static void settingsPicture(EngineController controller) {
		Minecraft mc = Minecraft.getInstance();
		long now = System.nanoTime();
		if (settingsStage == 0) {
			if (mc.level == null || mc.screen != null || controller.engine() == null || !controller.engine().terrainSettled())
				return;
			mc.setScreen(new net.minecraft.client.gui.screens.options.VideoSettingsScreen(null, mc, mc.options));
			readyAt = now + SETTLE_NANOS;
			settingsStage = 1;
		} else if (settingsStage == 1 && now >= readyAt) {
			LOGGER.info("Asking for the video settings opened {}", mc.screen == null ? "nothing" : mc.screen.getClass().getName());
			grab(mc, "settings");
			settingsStage = 2;
		} else if (settingsStage == 2) {
			LOGGER.info("Development screenshots saved");
			settingsStage = 3;
		}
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
		});
		// The game remakes its frame's textures, as it does when the interface's scale is changed: the engine must notice,
		// or every picture after this is drawn into textures that no longer exist.
		mc.resizeDisplay();
		LOGGER.info("Development screenshots: removed the player's effects and cleared the weather");
	}

	/**
	 * Builds, on the surface above the player, a floor and a wall of blocks whose textures have relief and varied
	 * materials, facing east so the morning sun strikes it, and stands the player in front of it looking at it.
	 */
	private static void showcase(ServerLevel level, ServerPlayer player) {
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
		// yaw 90 looks west, at the wall
		player.teleportTo(level, x + 0.5, floor + 1, z + 0.5, 90, 8);
	}

	/** Moves on: shows the next layer, or after the last one hands the frame back to vanilla. */
	private static void next(Engine engine, int nextStage, long now) {
		stage = nextStage;
		if (nextStage < LAYERS.length) {
			engine.terrainRenderer().setDebugLayer(LAYERS[nextStage]);
			readyAt = now + SETTLE_NANOS;
		} else {
			engine.terrainRenderer().setDebugLayer(TerrainRenderer.DebugLayer.NONE);
			WorldRenderConfig.ENABLED.set(false);
			// the game rebuilds every chunk before its picture
			readyAt = now + SETTLE_NANOS * 3;
		}
	}

	/**
	 * Says who is drawing the terrain at the moment of a picture: how many sections the game itself has geometry for and
	 * is drawing, and how many the engine drew. While the engine is on the first must be zero.
	 */
	private static void report(Minecraft mc, EngineController controller, String name) {
		Engine engine = controller.engine();
		LOGGER.info("At the {} picture: the game is drawing {} sections of its own; the engine drew {} + {} of its {} solid sections and {} blended",
			name, mc.levelRenderer.countRenderedSections(), engine == null ? 0 : engine.terrainRenderer().solidDrawnFirstPass(),
			engine == null ? 0 : engine.terrainRenderer().solidDrawnSecondPass(), engine == null ? 0 : engine.terrainRenderer().solidSections(),
			engine == null ? 0 : engine.terrainRenderer().sectionsDrawn());
		LOGGER.info("At the {} picture: {} frames a second by the game's own count", name, mc.getFps());
		LOGGER.info("At the {} picture: {}", name, WorldRenderClient.segments().line());
		if (engine != null) {
			LOGGER.info("At the {} picture: frame {} ms median; world pass {} ms CPU, {} ms GPU", name,
				String.format(java.util.Locale.ROOT, "%.3f", engine.frameTimes().percentileMillis(0.5)),
				String.format(java.util.Locale.ROOT, "%.3f", engine.levelCpuMillis()), String.format(java.util.Locale.ROOT, "%.3f", engine.levelGpuMillis()));
			engine.terrainRenderer().timings().lines().forEach(line -> LOGGER.info("  {}", line));
		}
	}

	private static void grab(Minecraft mc, String name) {
		Screenshot.grab(mc.gameDirectory, "dev-" + name + ".png", mc.getMainRenderTarget(), message -> LOGGER.info("Saved {}", message.getString()));
	}
}
