package com.comedymonkey.aetheris.integration;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.comedymonkey.aetheris.core.EngineController;
import com.mojang.blaze3d.platform.NativeImage;

import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.server.IntegratedServer;
import com.mojang.datafixers.util.Pair;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BiomeTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.tags.StructureTags;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.BuiltinStructures;
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;

/**
 * A development aid for the title screen's panorama (the modern menus, decision D2: a panorama the engine renders,
 * shipped with the mod), off unless the game is started with {@code -Daetheris.devPanorama=<spots>}. For each spot it
 * stands the player there and saves the six faces of a cube round them, drawn by the engine, as the game's own panorama
 * files are laid out: panorama_0 straight ahead, 1 to the right, 2 behind, 3 to the left, 4 up and 5 down, each 90
 * degrees across.
 * <p>
 * A face is the middle square of an ordinary frame with the field of view at 90 degrees (the game's field of view is the
 * vertical one, so the square is 90 degrees both ways), taken once the view has been still long enough for the
 * temporal upscaler and the shadows to settle. The interface and the overlay are hidden and the field of view kept still
 * meanwhile, and put back after.
 * <p>
 * The spots are a comma-separated list, each a place and optionally {@code @} a time of day: {@code peak} (the highest
 * ground within the chunks loaded round the player), {@code water} (over open water near the player), {@code mountain}
 * (on the highest ground of the nearest peaks), {@code trial} (in the biggest room of the nearest trial chamber),
 * {@code spawn}, {@code here}, or {@code x y z}. The difficulty is peaceful meanwhile, so no monster is in shot. The files go to the screenshots folder, under aetheris-panorama, one folder a spot.
 * It changes the world it is run in (the time, the weather, the difficulty, the player's place and game mode for the
 * while, all put back after, and the chunks it makes round each spot), which is why it is never on by default.
 */
final class DevPanorama {
	private static final Logger LOGGER = LoggerFactory.getLogger("Aetheris");
	private static final String SPOTS = System.getProperty("aetheris.devPanorama");
	private static final long FIRST_WAIT = 20_000_000_000L, FACE_WAIT = 3_000_000_000L;

	private record Spot(String label, String place, long time) {}

	private static List<Spot> spots;
	private static int spot, face = -1;
	private static long readyAt;
	private static boolean done;
	// what is put back afterwards
	private static int oldFov;
	private static double oldFovEffects;
	private static boolean oldBob, oldOverlay, oldHideGui, oldDaylight;
	private static Difficulty oldDifficulty;
	private static double[] oldPlace;
	private static GameType oldMode;

	private DevPanorama() {}

	static boolean done() {
		return done;
	}

	static boolean wanted() {
		return SPOTS != null && !SPOTS.isBlank();
	}

	static void afterFrame(EngineController controller) {
		if (done)
			return;
		Minecraft mc = Minecraft.getInstance();
		IntegratedServer server = mc.getSingleplayerServer();
		if (mc.level == null || mc.player == null || server == null || controller.engine() == null)
			return;
		long now = System.nanoTime();
		if (spots == null) {
			if (!controller.engine().terrainSettled())
				return;
			spots = parse(SPOTS);
			hold(mc, server);
			go(mc, server, now);
			return;
		}
		if (now < readyAt)
			return;
		// (after a long way, the world there is still coming in)
		if (face < 0 && !controller.engine().terrainSettled())
			return;
		if (face >= 0) {
			save(mc, spots.get(spot).label(), face);
			face++;
		} else {
			face = 0;
			// the six faces at one exposure, the one the view ahead settled at, or their edges would not meet
			AutoExposure.hold(true);
		}
		if (face < 6) {
			turn(mc, face);
			readyAt = now + FACE_WAIT;
			return;
		}
		AutoExposure.hold(false);
		spot++;
		face = -1;
		if (spot < spots.size()) {
			go(mc, server, now);
			return;
		}
		putBack(mc, server);
		done = true;
		LOGGER.info("Development screenshots saved");
	}

	static List<Spot> parse(String spec) {
		List<Spot> parsed = new ArrayList<>();
		for (String part : spec.split(",")) {
			String place = part.trim();
			long time = -1;
			int at = place.indexOf('@');
			if (at >= 0) {
				time = Long.parseLong(place.substring(at + 1).trim());
				place = place.substring(0, at).trim();
			}
			if (place.isEmpty())
				continue;
			String label = (place.replace(' ', '_') + (time >= 0 ? "-" + time : "")).replaceAll("[^A-Za-z0-9_\\-]", "");
			parsed.add(new Spot(label, place, time));
		}
		return parsed;
	}

	/** Hides the interface and the overlay and keeps the field of view still, for every spot. */
	private static void hold(Minecraft mc, IntegratedServer server) {
		oldFov = mc.options.fov().get();
		oldFovEffects = mc.options.fovEffectScale().get();
		oldBob = mc.options.bobView().get();
		oldHideGui = mc.options.hideGui;
		oldOverlay = AetherisConfig.SHOW_OVERLAY.get();
		mc.options.fov().set(90);
		mc.options.fovEffectScale().set(0.0);
		mc.options.bobView().set(false);
		mc.options.hideGui = true;
		AetherisConfig.SHOW_OVERLAY.set(false);
		server.execute(() -> {
			ServerLevel level = server.overworld();
			oldDaylight = level.getGameRules().getBoolean(GameRules.RULE_DAYLIGHT);
			level.getGameRules().getRule(GameRules.RULE_DAYLIGHT).set(false, server);
			level.setWeatherParameters(6000, 0, false, false);
			oldDifficulty = server.getWorldData().getDifficulty();
			server.setDifficulty(Difficulty.PEACEFUL, true);
			for (ServerPlayer player : server.getPlayerList().getPlayers()) {
				oldMode = player.gameMode.getGameModeForPlayer();
				oldPlace = new double[] {player.getX(), player.getY(), player.getZ(), player.getYRot(), player.getXRot()};
				player.removeAllEffects();
				player.setGameMode(GameType.SPECTATOR);
			}
		});
	}

	private static void putBack(Minecraft mc, IntegratedServer server) {
		mc.options.fov().set(oldFov);
		mc.options.fovEffectScale().set(oldFovEffects);
		mc.options.bobView().set(oldBob);
		mc.options.hideGui = oldHideGui;
		AetherisConfig.SHOW_OVERLAY.set(oldOverlay);
		server.execute(() -> {
			server.overworld().getGameRules().getRule(GameRules.RULE_DAYLIGHT).set(oldDaylight, server);
			if (oldDifficulty != null)
				server.setDifficulty(oldDifficulty, true);
			for (ServerPlayer player : server.getPlayerList().getPlayers()) {
				if (oldPlace != null)
					player.teleportTo(server.overworld(), oldPlace[0], oldPlace[1], oldPlace[2], (float) oldPlace[3], (float) oldPlace[4]);
				if (oldMode != null)
					player.setGameMode(oldMode);
			}
		});
	}

	/** Stands the player at the next spot, at its time of day, and waits for the world there to be drawn. */
	private static void go(Minecraft mc, IntegratedServer server, long now) {
		Spot next = spots.get(spot);
		server.execute(() -> {
			ServerLevel level = server.overworld();
			if (next.time() >= 0)
				level.setDayTime(next.time());
			for (ServerPlayer player : server.getPlayerList().getPlayers()) {
				double[] at = place(level, player, next.place());
				if (at == null) {
					LOGGER.warn("Development panorama: no place found for {}; taken where the player is", next.place());
					continue;
				}
				player.teleportTo(level, at[0], at[1], at[2], player.getYRot(), 0);
				LOGGER.info("Development panorama {}: standing at {} {} {}", next.label(), Math.round(at[0]), Math.round(at[1]), Math.round(at[2]));
			}
		});
		readyAt = now + FIRST_WAIT;
	}

	/** Where the player was when the panoramas began: the dev world's showcase and earlier tests' blocks are round it. */
	private static BlockPos start;
	private static final int KEEP_AWAY = Integer.getInteger("aetheris.devPanoramaAway", 64);

	/** Whether a column is too near where the player began to be a spot ({@code -Daetheris.devPanoramaAway}, 64 blocks). */
	private static boolean away(int x, int z) {
		return start != null && Math.abs(x - start.getX()) < KEEP_AWAY && Math.abs(z - start.getZ()) < KEEP_AWAY;
	}

	/** Where the eye should be for a spot (the player's feet, so 1.6 below), or null when none is found. */
	private static double[] place(ServerLevel level, ServerPlayer player, String place) {
		if (start == null)
			start = player.blockPosition();
		BlockPos from = start;
		switch (place) {
			case "here":
				return new double[] {player.getX(), player.getY(), player.getZ()};
			case "spawn": {
				BlockPos spawn = level.getSharedSpawnPos();
				int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, spawn.getX(), spawn.getZ());
				return new double[] {spawn.getX() + 0.5, y + 1, spawn.getZ() + 0.5};
			}
			case "peak": {
				// the highest ground among the loaded chunks round the player, a few blocks above it
				int bestY = Integer.MIN_VALUE, bestX = 0, bestZ = 0;
				for (int dx = -176; dx <= 176; dx += 4)
					for (int dz = -176; dz <= 176; dz += 4) {
						int x = from.getX() + dx, z = from.getZ() + dz;
						if (away(x, z) || !level.hasChunk(x >> 4, z >> 4))
							continue;
						int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
						if (y > bestY) {
							bestY = y;
							bestX = x;
							bestZ = z;
						}
					}
				return bestY == Integer.MIN_VALUE ? null : new double[] {bestX + 0.5, bestY + 3, bestZ + 0.5};
			}
			case "water": {
				// a little above open water near the player, the shore in view
				int sea = level.getSeaLevel() - 1;
				for (int radius = 16; radius <= 160; radius += 8)
					for (int dx = -radius; dx <= radius; dx += 8)
						for (int dz = -radius; dz <= radius; dz += 8) {
							if (Math.max(Math.abs(dx), Math.abs(dz)) != radius)
								continue;
							int x = from.getX() + dx, z = from.getZ() + dz;
							if (!away(x, z) && level.hasChunk(x >> 4, z >> 4) && level.getFluidState(new BlockPos(x, sea, z)).is(FluidTags.WATER)
								&& level.canSeeSky(new BlockPos(x, sea + 1, z)))
								return new double[] {x + 0.5, sea + 4, z + 0.5};
						}
				return null;
			}
			case "mountain":
				return mountain(level, from);
			case "trial":
				return trialChamber(level, from);
			default: {
				String[] xyz = place.trim().split("\\s+");
				if (xyz.length != 3)
					return null;
				return new double[] {Double.parseDouble(xyz[0]), Double.parseDouble(xyz[1]), Double.parseDouble(xyz[2])};
			}
		}
	}

	/** A few blocks above the highest ground of the nearest peaks (jagged, frozen or stony; any mountain if none). */
	private static double[] mountain(ServerLevel level, BlockPos from) {
		Pair<BlockPos, Holder<Biome>> found = level.findClosestBiome3d(
			biome -> biome.is(Biomes.JAGGED_PEAKS) || biome.is(Biomes.FROZEN_PEAKS) || biome.is(Biomes.STONY_PEAKS), from, 6400, 32, 64);
		if (found == null)
			found = level.findClosestBiome3d(biome -> biome.is(BiomeTags.IS_MOUNTAIN), from, 6400, 32, 64);
		if (found == null)
			return null;
		BlockPos near = found.getFirst();
		int bestY = Integer.MIN_VALUE, bestX = near.getX(), bestZ = near.getZ();
		for (int dx = -64; dx <= 64; dx += 8)
			for (int dz = -64; dz <= 64; dz += 8) {
				int x = near.getX() + dx, z = near.getZ() + dz;
				// (the height of a chunk not yet made reads as the bottom of the world: made first)
				level.getChunk(x >> 4, z >> 4);
				int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
				if (y > bestY) {
					bestY = y;
					bestX = x;
					bestZ = z;
				}
			}
		return new double[] {bestX + 0.5, bestY + 3, bestZ + 0.5};
	}

	/**
	 * Standing on the floor of the biggest room of the nearest trial chamber (a piece from its chamber pool if there is
	 * one), as near the room's middle as there is floor with room above it.
	 */
	private static double[] trialChamber(ServerLevel level, BlockPos from) {
		BlockPos found = level.findNearestMapStructure(StructureTags.ON_TRIAL_CHAMBERS_MAPS, from, 100, false);
		Structure structure = level.registryAccess().registryOrThrow(Registries.STRUCTURE).get(BuiltinStructures.TRIAL_CHAMBERS);
		if (found == null || structure == null)
			return null;
		StructureStart start = level.getChunk(found.getX() >> 4, found.getZ() >> 4, ChunkStatus.STRUCTURE_STARTS).getStartForStructure(structure);
		if (start == null || !start.isValid())
			return null;
		BoundingBox room = null;
		boolean chamber = false;
		for (StructurePiece piece : start.getPieces()) {
			boolean isChamber = piece instanceof PoolElementStructurePiece pool && pool.getElement().toString().contains("/chamber/");
			BoundingBox box = piece.getBoundingBox();
			long volume = (long) box.getXSpan() * box.getYSpan() * box.getZSpan();
			if (room == null || (isChamber && !chamber) || (isChamber == chamber && volume > (long) room.getXSpan() * room.getYSpan() * room.getZSpan())) {
				room = box;
				chamber = isChamber;
			}
		}
		if (room == null)
			return null;
		for (int x = room.minX(); x <= room.maxX() + 15; x += 16)
			for (int z = room.minZ(); z <= room.maxZ() + 15; z += 16)
				level.getChunk(Math.min(x, room.maxX()) >> 4, Math.min(z, room.maxZ()) >> 4);
		int cx = (room.minX() + room.maxX()) / 2, cz = (room.minZ() + room.maxZ()) / 2;
		int reach = Math.max(room.getXSpan(), room.getZSpan()) / 2;
		for (int r = 0; r <= reach; r++)
			for (int dx = -r; dx <= r; dx++)
				for (int dz = -r; dz <= r; dz++) {
					if (Math.max(Math.abs(dx), Math.abs(dz)) != r)
						continue;
					int x = cx + dx, z = cz + dz;
					for (int y = room.minY() + 1; y <= room.maxY() - 3; y++) {
						BlockPos feet = new BlockPos(x, y, z);
						if (level.getBlockState(feet.below()).blocksMotion() && level.getBlockState(feet).isAir() && level.getBlockState(feet.above()).isAir()
							&& level.getBlockState(feet.above(2)).isAir()) {
							LOGGER.info("Development panorama: trial chamber room {} ({})", room, chamber ? "a chamber" : "the biggest piece");
							return new double[] {x + 0.5, y + 0.5, z + 0.5};
						}
					}
				}
		return null;
	}

	/** Turns the camera to a face: ahead, right, behind, left, up, down, as the game's own panorama files are. */
	private static void turn(Minecraft mc, int face) {
		float yaw = mc.player.getYRot();
		if (face == 0)
			baseYaw = yaw;
		float[][] turns = {{0, 0}, {90, 0}, {180, 0}, {-90, 0}, {0, -90}, {0, 90}};
		float y = (baseYaw + turns[face][0]) % 360f, x = turns[face][1];
		mc.player.setYRot(y);
		mc.player.setXRot(x);
		mc.player.yRotO = y;
		mc.player.xRotO = x;
	}

	private static float baseYaw;

	/** Saves the middle square of the frame as one face. */
	private static void save(Minecraft mc, String label, int face) {
		File folder = new File(mc.gameDirectory, "screenshots/aetheris-panorama/" + label);
		folder.mkdirs();
		try (NativeImage frame = Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
			int size = Math.min(frame.getWidth(), frame.getHeight());
			try (NativeImage square = new NativeImage(size, size, false)) {
				frame.copyRect(square, (frame.getWidth() - size) / 2, (frame.getHeight() - size) / 2, 0, 0, size, size, false, false);
				File file = new File(folder, "panorama_" + face + ".png");
				square.writeToFile(file);
				LOGGER.info("Development panorama: saved {}", file);
			}
		} catch (IOException | RuntimeException e) {
			LOGGER.warn("Development panorama: could not save face {} of {}", face, label, e);
		}
	}
}
