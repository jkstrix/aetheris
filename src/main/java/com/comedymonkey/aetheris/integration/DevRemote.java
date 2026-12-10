package com.comedymonkey.aetheris.integration;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.comedymonkey.aetheris.core.EngineController;
import com.comedymonkey.aetheris.diag.BenchRun;
import com.comedymonkey.aetheris.far.render.FarTerrainRenderer;
import com.comedymonkey.aetheris.diag.FrameLedger;
import com.comedymonkey.aetheris.diag.WholeFrame;

import net.minecraft.client.Minecraft;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.common.ModConfigSpec;

/**
 * A running game told what to do from outside, for development ({@code -Daetheris.devRemote=true}): so that one game,
 * started once, can be moved about, have its settings changed and its picture taken many times over, where each trial
 * used to start a game of its own and wait a minute and a half for it.
 * <p>
 * Scripts are text files put into {@code <game directory>/aetheris-dev/}. Each is run a line at a time, in the order
 * the files are named, and when one is finished a file of the same name with {@code .done} added is written beside
 * it. The lines:
 * <pre>
 * cmd &lt;a game command, as the player&gt;   cmd time set 1800      cmd tp @s 10 80 10 -90 20
 * set &lt;setting&gt; &lt;value&gt;                   set tracedShadows false (a setting's name as in the config file)
 * preset &lt;name&gt;                            sets every row of a quality preset: vanillaLook, low, medium, high, ultra, rayTraced
 * wait &lt;seconds&gt;                           lets the picture settle
 * shot &lt;name&gt;                              saves screenshots/&lt;prefix&gt;-&lt;name&gt;.png
 * gui off|on                               hides the interface for the shots that follow (as F1 does), or shows it again
 * prop &lt;name&gt; &lt;value&gt;                      sets a system property (aetheris.crossing 0.5 holds the portal crossing)
 * report &lt;name&gt;                            writes the frame's timings to the log, as the dev pictures do
 * bench &lt;name&gt; &lt;frames&gt;                   times that many frames and logs one line of figures (diag.BenchRun);
 *                                          the next line waits for it, and aetheris-dev/bench-active exists meanwhile
 * waitfarsettled &lt;timeoutSeconds&gt;          waits until far terrain has no work pending and its resident mesh has been still for a few seconds
 * view &lt;chunks&gt;                             sets the game's render distance
 * window &lt;width&gt; &lt;height&gt;                   sets the window's size, so that runs compare at one size
 * engine on|off                            switches between the engine and vanilla rendering
 * lightat &lt;x&gt; &lt;y&gt; &lt;z&gt;                     logs the game's light levels at a block, as the client and the server have them, and
 *                                          whether the server's light there lets a monster spawn (renderer-side lights must
 *                                          change none of it)
 * lights                                   logs how many creature and item lights are given (CreatureLights, ItemLights)
 * far                                      logs what far terrain's link has asked the server for and received
 * reload                                   reads the game's resources again (not the engine's shaders: they need a restart)
 * quit                                     closes the game
 * </pre>
 * In a singleplayer world, game commands are run on the game's own server, as an operator; joined to a server, they are
 * sent as the player types them, with the player's own permission.
 */
final class DevRemote {
	static final boolean ENABLED = Boolean.getBoolean("aetheris.devRemote");
	private static final Logger LOGGER = LoggerFactory.getLogger("Aetheris");

	private static final ArrayDeque<String> lines = new ArrayDeque<>();
	private static Path running;
	private static long waitUntil, lookedAt;
	/** Degrees a second the player is being turned to the right ("turn"), 0 for not; and when they were last turned. */
	private static double turnRate;
	private static long turnedAt;
	/** "fly": blocks a second the player is moved, level, the way they face; 0 for none. */
	private static double flyRate;
	private static long flownAt;
	/** The run being timed ("bench"), null for none; when its last frame ended, and the render thread's CPU time then. */
	private static BenchRun bench;
	private static long benchFrameAt, benchCpuAt;
	private static final ThreadMXBean THREADS = ManagementFactory.getThreadMXBean();
	/** Waiting for far terrain to finish loading ({@code waitfarsettled}). */
	private static boolean farSettling;
	private static long farSettleStarted, farSettleDeadline, farSettleStableSince;
	private static FarSettle.Snapshot farSettleSnapshot;
	/** Whether the last {@code waitfarsettled} finished in time; passed into the next {@code bench}. */
	private static boolean farSettled = true;
	private static double farSettleSeconds;

	private DevRemote() {}

	/** Called after every frame, on the render thread. */
	static void afterFrame(EngineController controller) {
		Minecraft mc = Minecraft.getInstance();
		if (!ENABLED || mc.level == null || mc.player == null)
			return;
		long now = System.nanoTime();
		// "turn": the player is turned a little every frame, as a mouse turns them, so that the camera moves smoothly
		// (a teleport turns it once a tick and leaves the frames between still)
		if (turnRate != 0) {
			if (turnedAt != 0)
				mc.player.turn(turnRate * (now - turnedAt) * 1.0e-9 / 0.15, 0);
			turnedAt = now;
		}
		// "fly": the player is moved a little every frame, level and the way they face, so that a bench can time frames
		// while chunks stream in (a teleport moves them once a tick, and not through the chunks between)
		if (flyRate != 0) {
			if (flownAt != 0) {
				double step = flyRate * (now - flownAt) * 1.0e-9, yaw = Math.toRadians(mc.player.getYRot());
				mc.player.setPos(mc.player.getX() - Math.sin(yaw) * step, mc.player.getY(), mc.player.getZ() + Math.cos(yaw) * step);
			}
			flownAt = now;
		}
		if (bench != null) {
			benchFrame(mc, now);
			return;
		}
		if (farSettling) {
			tickFarSettle(controller, now);
			return;
		}
		if (now < waitUntil)
			return;
		if (running == null) {
			// (the folder is looked in five times a second, not every frame)
			if (now - lookedAt < 200_000_000L)
				return;
			lookedAt = now;
			Path folder = mc.gameDirectory.toPath().resolve("aetheris-dev");
			try {
				Files.createDirectories(folder);
				try (Stream<Path> files = Files.list(folder)) {
					running = files.filter(file -> file.getFileName().toString().endsWith(".txt") && !Files.exists(done(file))).sorted().findFirst().orElse(null);
				}
				if (running == null)
					return;
				lines.addAll(Files.readAllLines(running));
				LOGGER.info("Dev remote: running {}", running.getFileName());
			} catch (IOException e) {
				LOGGER.warn("Dev remote: could not read the scripts folder", e);
				return;
			}
		}
		// one line a frame, so that what a line changes is drawn before the next line is run
		String line = lines.pollFirst();
		if (line == null) {
			try {
				Files.writeString(done(running), "done\n");
			} catch (IOException e) {
				LOGGER.warn("Dev remote: could not mark {} as done", running.getFileName(), e);
			}
			LOGGER.info("Dev remote: finished {}", running.getFileName());
			running = null;
			return;
		}
		line = line.strip();
		if (line.isEmpty() || line.startsWith("#"))
			return;
		try {
			run(mc, controller, line);
		} catch (RuntimeException e) {
			LOGGER.warn("Dev remote: \"{}\" failed: {}", line, e.toString());
		}
	}

	private static void tickFarSettle(EngineController controller, long now) {
		FarSettle.Snapshot snapshot = FarSettle.read(controller);
		if (!snapshot.workClear()) {
			farSettleStableSince = 0;
			farSettleSnapshot = snapshot;
			if (now >= farSettleDeadline)
				endFarSettle(snapshot, now, false);
			return;
		}
		if (farSettleSnapshot == null || !snapshot.sameResident(farSettleSnapshot)) {
			farSettleSnapshot = snapshot;
			farSettleStableSince = now;
		} else if (farSettleStableSince == 0)
			farSettleStableSince = now;
		boolean stable = now - farSettleStableSince >= (long) (FarSettle.STABLE_SECONDS * 1.0e9);
		if (stable)
			endFarSettle(snapshot, now, true);
		else if (now >= farSettleDeadline)
			endFarSettle(snapshot, now, false);
	}

	private static void endFarSettle(FarSettle.Snapshot snapshot, long now, boolean ok) {
		farSettling = false;
		farSettled = ok;
		farSettleSeconds = (now - farSettleStarted) / 1.0e9;
		FarTerrainRenderer.Settlement mesh = snapshot.mesh();
		if (ok)
			LOGGER.info(
				"Far settle: ok in {} s (mesh in flight {}, patches waiting {}, ray meshes {}, gen {}, tiles waiting {}, unanswered {}; {} patches, {} quads, {} MB)",
				String.format(Locale.ROOT, "%.2f", farSettleSeconds), mesh.meshInFlight(), mesh.patchesWaiting(), mesh.rayMeshes(),
				snapshot.genPending(), snapshot.tilesWaiting(), snapshot.tilesUnanswered(), mesh.patchesHeld(), mesh.quadsHeld(),
				String.format(Locale.ROOT, "%.1f", mesh.arenaBytes() / 1048576.0));
		else
			LOGGER.warn(
				"Far settle: TIMEOUT after {} s (mesh in flight {}, patches waiting {}, ray meshes {}, gen {}, tiles waiting {}, unanswered {}; {} patches, {} quads, {} MB)",
				String.format(Locale.ROOT, "%.2f", farSettleSeconds), mesh.meshInFlight(), mesh.patchesWaiting(), mesh.rayMeshes(),
				snapshot.genPending(), snapshot.tilesWaiting(), snapshot.tilesUnanswered(), mesh.patchesHeld(), mesh.quadsHeld(),
				String.format(Locale.ROOT, "%.1f", mesh.arenaBytes() / 1048576.0));
	}

	private static void benchFrame(Minecraft mc, long now) {
		long cpu = THREADS.isCurrentThreadCpuTimeSupported() ? THREADS.getCurrentThreadCpuTime() : -1;
		if (benchFrameAt != 0)
			bench.frame(now - benchFrameAt, cpu < 0 || benchCpuAt < 0 ? -1 : cpu - benchCpuAt);
		benchFrameAt = now;
		benchCpuAt = cpu;
		// (the ledger's figures are of its last WINDOW frames: one reading for each WINDOW frames of the run)
		if (bench.frames() > 0 && bench.frames() % FrameLedger.WINDOW == 0)
			bench.gpuMillis(WholeFrame.gpuTotalMillis());
		if (!bench.done())
			return;
		Runtime runtime = Runtime.getRuntime();
		LOGGER.info("Bench: {}", bench.line(runtime.totalMemory() - runtime.freeMemory()));
		bench = null;
		try {
			Files.deleteIfExists(benchMarker(mc));
		} catch (IOException e) {
			LOGGER.warn("Dev remote: could not remove the bench marker", e);
		}
	}

	private static Path benchMarker(Minecraft mc) {
		return mc.gameDirectory.toPath().resolve("aetheris-dev").resolve("bench-active");
	}

	private static Path done(Path script) {
		return script.resolveSibling(script.getFileName() + ".done");
	}

	private static void run(Minecraft mc, EngineController controller, String line) {
		int space = line.indexOf(' ');
		String word = space < 0 ? line : line.substring(0, space), rest = space < 0 ? "" : line.substring(space + 1).strip();
		switch (word.toLowerCase(Locale.ROOT)) {
			case "cmd" -> {
				MinecraftServer server = mc.getSingleplayerServer();
				if (server == null) {
					// joined to a server: sent as the player would type it, with only the player's own permission
					mc.player.connection.sendCommand(rest);
					waitUntil = System.nanoTime() + 250_000_000L;
					return;
				}
				java.util.UUID id = mc.player.getUUID();
				server.execute(() -> {
					ServerPlayer player = server.getPlayerList().getPlayer(id);
					if (player != null)
						server.getCommands().performPrefixedCommand(player.createCommandSourceStack().withPermission(4).withSuppressedOutput(), rest);
				});
				// (the server runs it on its own thread, and what it changes reaches the client a tick or two later)
				waitUntil = System.nanoTime() + 250_000_000L;
			}
			case "set" -> {
				String[] parts = rest.split("\\s+", 2);
				set(parts[0], parts.length > 1 ? parts[1] : "");
			}
			// "preset low": every row of that quality preset set, as the settings screen's slider sets them (QualityPresets.NAMES)
			case "preset" -> {
				int position = com.comedymonkey.aetheris.integration.settings.QualityPresets.NAMES.indexOf(rest);
				if (position < 0)
					throw new IllegalArgumentException("no preset is called " + rest);
				com.comedymonkey.aetheris.integration.settings.SettingsModel model = new com.comedymonkey.aetheris.integration.settings.SettingsModel();
				new com.comedymonkey.aetheris.integration.settings.QualityPresets(model).apply(
					new com.comedymonkey.aetheris.integration.settings.ConfigStore(mc, mc.screen), position);
			}
			case "wait" -> waitUntil = System.nanoTime() + (long) (Double.parseDouble(rest) * 1.0e9);
			case "shot" -> DevScreenshots.grab(mc, rest);
			// "gui off" hides the interface, as F1 does, so that the next "shot" has the picture alone; "gui on" shows it again
			case "gui" -> mc.options.hideGui = rest.equalsIgnoreCase("off");
			case "report" -> {
				DevScreenshots.report(mc, controller, rest);
				// (the tracer's own count of what it holds and spends, which it otherwise says only now and then)
				var tracer = controller.engine().terrainRenderer().sunTracer();
				if (tracer != null)
					LOGGER.info("At the {} picture: {}", rest, tracer.stats());
			}
			case "waitfarsettled" -> {
				double seconds = Double.parseDouble(rest);
				if (seconds <= 0)
					throw new IllegalArgumentException("timeout must be positive: " + rest);
				long start = System.nanoTime();
				farSettling = true;
				farSettled = false;
				farSettleSeconds = 0;
				farSettleStarted = start;
				farSettleDeadline = start + (long) (seconds * 1.0e9);
				farSettleStableSince = 0;
				farSettleSnapshot = null;
			}
			case "bench" -> {
				String[] parts = rest.split("\\s+", 2);
				bench = new BenchRun(parts[0], parts.length > 1 ? Integer.parseInt(parts[1]) : 600, farSettled, farSettleSeconds);
				benchFrameAt = 0;
				try {
					Files.writeString(benchMarker(mc), parts[0] + "\n");
				} catch (IOException e) {
					LOGGER.warn("Dev remote: could not write the bench marker", e);
				}
			}
			case "view" -> {
				mc.options.renderDistance().set(Integer.parseInt(rest));
				// the server sends a player chunks out to the distance the player asked for, which the game tells it only when
				// the options are sent (as the video settings screen does on closing): without this it stayed at the old one
				mc.options.broadcastOptions();
			}
			case "window" -> {
				String[] parts = rest.split("\\s+", 2);
				org.lwjgl.glfw.GLFW.glfwSetWindowSize(mc.getWindow().getWindow(), Integer.parseInt(parts[0]), Integer.parseInt(parts[1]));
			}
			case "engine" -> AetherisConfig.ENABLED.set(rest.equalsIgnoreCase("on"));
			case "reload" -> {
				// the game's resources read again: textures, models, languages. Not the engine's shaders, whose programs are
				// made once, as the engine switches on: a changed shader is seen after a restart of the game (review TD17)
				mc.reloadResourcePacks();
				waitUntil = System.nanoTime() + 6_000_000_000L;
			}
			case "prop" -> {
				String[] parts = rest.split("\s+", 2);
				System.setProperty(parts[0], parts.length > 1 ? parts[1] : "");
			}
			// a point light of Veil where the player stands, as another mod would make one (nothing without Veil);
			// "veillight stopped" for one that terrain stops, as a mod asks for with Veil's occlusion
			case "veillight" -> VeilCalls.devLight(mc.player.getX(), mc.player.getY() + 1, mc.player.getZ(), rest.equalsIgnoreCase("stopped"));
			// "sharecheck VARIANT TIMES [WIDTH HEIGHT]" makes and lets go of shared images on a device of its own (VK8;
			// gfx.vk.SharingLeakCheck); "sharecheck close" closes that device
			case "sharecheck" -> {
				String[] parts = rest.split("\\s+");
				if (parts[0].equals("close"))
					com.comedymonkey.aetheris.gfx.vk.SharingLeakCheck.close();
				else
					com.comedymonkey.aetheris.gfx.vk.SharingLeakCheck.run(parts[0], Integer.parseInt(parts[1]), parts.length > 3 ? Integer.parseInt(parts[2]) : 3840,
						parts.length > 3 ? Integer.parseInt(parts[3]) : 2160);
			}
			// "vkmem": what each live Vulkan device holds open, logged (VK8)
			case "vkmem" -> com.comedymonkey.aetheris.gfx.vk.VulkanDevice.describeLive().forEach(each -> LOGGER.info("vkmem: {}", each));
			// "freeze 15" holds the render thread that many seconds, as a hung game would (for HangWatch)
			case "freeze" -> {
				try {
					Thread.sleep((long) (Double.parseDouble(rest) * 1000));
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
				}
			}
			// "fly 100" moves the player level, the way they face, at that many blocks a second, every frame, until "fly 0"
			case "fly" -> {
				flyRate = Double.parseDouble(rest);
				flownAt = 0;
			}
			// "turn 90" turns the player to the right at that many degrees a second, every frame, until "turn 0"
			case "turn" -> {
				turnRate = Double.parseDouble(rest);
				turnedAt = 0;
			}
			// "layer SUNLIGHT" shows that layer of the G-buffer (the names of TerrainRenderer.DebugLayer); "layer NONE" the picture
			case "layer" -> controller.engine().terrainRenderer().setDebugLayer(com.comedymonkey.aetheris.terrain.TerrainRenderer.DebugLayer.valueOf(rest.toUpperCase(Locale.ROOT)));
			case "veilbuffers" -> VeilCalls.devBuffers();
			case "lightat" -> {
				String[] parts = rest.split("\s+");
				net.minecraft.core.BlockPos at = new net.minecraft.core.BlockPos(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]), Integer.parseInt(parts[2]));
				LOGGER.info("Light at {} on the client: block {}, sky {}", at.toShortString(), mc.level.getBrightness(net.minecraft.world.level.LightLayer.BLOCK, at),
					mc.level.getBrightness(net.minecraft.world.level.LightLayer.SKY, at));
				MinecraftServer server = mc.getSingleplayerServer();
				var dimension = mc.level.dimension();
				if (server != null)
					server.execute(() -> {
						net.minecraft.server.level.ServerLevel level = server.getLevel(dimension);
						boolean dark = net.minecraft.world.entity.monster.Monster.isDarkEnoughToSpawn(level, at, net.minecraft.util.RandomSource.create(1));
						LOGGER.info("Light at {} on the server: block {}, sky {}, raw brightness {}, dark enough for a monster to spawn: {}", at.toShortString(),
							level.getBrightness(net.minecraft.world.level.LightLayer.BLOCK, at), level.getBrightness(net.minecraft.world.level.LightLayer.SKY, at),
							level.getMaxLocalRawBrightness(at), dark);
					});
				waitUntil = System.nanoTime() + 250_000_000L;
			}
			case "lights" -> LOGGER.info("Creature and item lights: {}", CreatureLights.describe());
			case "far" -> LOGGER.info("Far terrain link: {}", AetherisClient.farLinkStats());
			case "quit" -> mc.stop();
			default -> throw new IllegalArgumentException("no such instruction");
		}
	}

	/** Sets one of the mod's client settings by the name it has in the config file. */
	@SuppressWarnings({"unchecked", "rawtypes"})
	private static void set(String name, String value) {
		try {
			for (Field field : AetherisConfig.class.getDeclaredFields()) {
				if (!Modifier.isStatic(field.getModifiers()) || !ModConfigSpec.ConfigValue.class.isAssignableFrom(field.getType()))
					continue;
				ModConfigSpec.ConfigValue setting = (ModConfigSpec.ConfigValue) field.get(null);
				List<String> path = setting.getPath();
				if (!path.get(path.size() - 1).equalsIgnoreCase(name))
					continue;
				Object now = setting.get();
				if (now instanceof Boolean)
					setting.set(Boolean.parseBoolean(value));
				else if (now instanceof Integer)
					setting.set(Integer.parseInt(value));
				else if (now instanceof Double)
					setting.set(Double.parseDouble(value));
				else if (now instanceof Enum<?> named)
					setting.set(Enum.valueOf(named.getDeclaringClass(), value.toUpperCase(Locale.ROOT)));
				else
					throw new IllegalArgumentException("a setting of a kind this cannot set: " + now.getClass().getSimpleName());
				return;
			}
		} catch (IllegalAccessException e) {
			throw new IllegalStateException(e);
		}
		throw new IllegalArgumentException("no setting named " + name);
	}
}
