package com.comedymonkey.aetheris.integration.menus;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.level.storage.LevelSummary;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;

/**
 * The world or server played last, for the title screen's Continue. The game keeps no such record for servers, so
 * Aetheris writes its own as a world or server is joined, to {@code aetheris/last_played.json} in the game's folder.
 * Until there is one (the first start with Aetheris), Continue offers the world the game says was played last, if any.
 *
 * @param kind  "world" or "server"
 * @param id    the world's folder, or the server's address
 * @param shown the world's or server's name, as the player knows it
 */
public record LastPlayed(String kind, String id, String shown) {
	private static final Logger LOGGER = LoggerFactory.getLogger("Aetheris");

	public boolean world() {
		return "world".equals(kind);
	}

	/** Records what was just joined. Realms are left out: Continue cannot join one without Realms' own steps. */
	public static void onLoggingIn(ClientPlayerNetworkEvent.LoggingIn event) {
		Minecraft minecraft = Minecraft.getInstance();
		LastPlayed played = null;
		IntegratedServer server = minecraft.getSingleplayerServer();
		if (server != null) {
			Path folder = server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize().getFileName();
			if (folder != null)
				played = new LastPlayed("world", folder.toString(), server.getWorldData().getLevelName());
		} else {
			ServerData data = minecraft.getCurrentServer();
			if (data != null && !data.isRealm() && data.type() != ServerData.Type.LAN)
				played = new LastPlayed("server", data.ip, data.name);
		}
		if (played != null)
			try {
				played.save(file(minecraft));
			} catch (IOException | RuntimeException e) {
				LOGGER.warn("Could not record the last world or server played", e);
			}
	}

	static Path file(Minecraft minecraft) {
		return minecraft.gameDirectory.toPath().resolve("aetheris").resolve("last_played.json");
	}

	void save(Path file) throws IOException {
		Files.createDirectories(file.getParent());
		Files.writeString(file, toJson(), StandardCharsets.UTF_8);
	}

	String toJson() {
		JsonObject json = new JsonObject();
		json.addProperty("kind", kind);
		json.addProperty("id", id);
		json.addProperty("shown", shown);
		return json.toString();
	}

	/** What a record says, or null when it is not one (a hand-edited or half-written file). */
	static LastPlayed fromJson(String text) {
		try {
			JsonObject json = JsonParser.parseString(text).getAsJsonObject();
			String kind = json.get("kind").getAsString(), id = json.get("id").getAsString(), shown = json.has("shown") ? json.get("shown").getAsString() : id;
			if (!("world".equals(kind) || "server".equals(kind)) || id.isBlank())
				return null;
			return new LastPlayed(kind, id, shown);
		} catch (RuntimeException e) {
			return null;
		}
	}

	/**
	 * What Continue offers: the record, when its world still exists (or it is a server); else the world played last by the
	 * game's own reckoning; null when there is neither. Read off the render thread: the worlds' list is read from disk.
	 */
	public static CompletableFuture<LastPlayed> find(Minecraft minecraft) {
		return CompletableFuture.supplyAsync(() -> {
			Path file = file(minecraft);
			LastPlayed recorded = null;
			try {
				if (Files.isRegularFile(file))
					recorded = fromJson(Files.readString(file, StandardCharsets.UTF_8));
			} catch (IOException | RuntimeException e) {
				LOGGER.warn("Could not read the last world or server played", e);
			}
			if (recorded != null && !recorded.world())
				return recorded;
			if (recorded != null && minecraft.getLevelSource().levelExists(recorded.id()))
				return recorded;
			return null;
		}).thenCompose(found -> found != null ? CompletableFuture.completedFuture(found) : newestWorld(minecraft));
	}

	private static CompletableFuture<LastPlayed> newestWorld(Minecraft minecraft) {
		try {
			return minecraft.getLevelSource().loadLevelSummaries(minecraft.getLevelSource().findLevelCandidates()).thenApply(LastPlayed::newest);
		} catch (Exception e) {
			LOGGER.warn("Could not list the worlds for Continue", e);
			return CompletableFuture.completedFuture(null);
		}
	}

	/** The world of the summaries played last that can be opened as it is, or null. */
	static LastPlayed newest(List<LevelSummary> summaries) {
		return summaries.stream()
			.filter(summary -> !summary.isLocked() && !summary.requiresManualConversion() && !summary.isDisabled())
			.max(Comparator.comparingLong(LevelSummary::getLastPlayed))
			.map(summary -> new LastPlayed("world", summary.getLevelId(), summary.getLevelName()))
			.orElse(null);
	}
}
