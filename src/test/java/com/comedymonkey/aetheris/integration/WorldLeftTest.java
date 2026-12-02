package com.comedymonkey.aetheris.integration;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;

/**
 * Nothing of the mod's keeps the world left reachable once the game has replaced or closed it (review INT-10), and the
 * captures for the rays, with their writers, are made only once there has been a tracer. Read from the sources, as the
 * game's classes cannot be loaded here.
 */
class WorldLeftTest {
	private static final Path SOURCES = Path.of(System.getProperty("aetheris.mainSources"));

	private static String read(String file) throws IOException {
		return Files.readString(SOURCES.resolve("com/comedymonkey/aetheris/" + file)).replaceAll("\\s+", " ");
	}

	/** The body of the method that begins with {@code head}, to its first closing brace at the method's own depth. */
	private static String body(String source, String head) {
		int from = source.indexOf(head);
		assertTrue(from >= 0, head);
		int depth = 0;
		for (int at = source.indexOf('{', from); at < source.length(); at++) {
			char c = source.charAt(at);
			if (c == '{')
				depth++;
			else if (c == '}' && --depth == 0)
				return source.substring(from, at + 1);
		}
		throw new AssertionError("no end to " + head);
	}

	@Test
	void theWorldsRememberedAreForgottenWhenTheWorldChanges() throws IOException {
		String changed = body(read("integration/AetherisClient.java"), "public static void levelChanged(boolean closed)");
		for (String forgotten : new String[] {"skyFrame = null;", "UPSCALING.levelChanged();", "TerrainChanges.levelChanged();", "AutoExposure.levelChanged();",
			"FlywheelFeed.levelChanged();", "BlockEntityCapture.forget();", "EntityCapture.forget();"})
			assertTrue(changed.contains(forgotten), forgotten);
		// the portal crossing keeps its player through a change of dimension, which it needs to know the new player by
		assertTrue(changed.contains("if (closed) PortalCrossing.standAside(engine);"), "the crossing forgets only when the world is left");
		assertTrue(read("mixin/LevelRendererMixin.java").contains("AetherisClient.levelChanged(level == null);"), "closed when there is no world after");
		assertTrue(body(read("integration/AutoExposure.java"), "static void levelChanged()").contains("meteredLevel = null;"));
		assertTrue(body(read("integration/Upscaling.java"), "void levelChanged()").contains("upscaledLevel = null;"));
		assertTrue(body(read("integration/TerrainChanges.java"), "static void levelChanged()").contains("gridLevel = null;"));
		String guest = body(read("compat/flywheel/FlywheelGuest.java"), "public void forgetFrame()");
		assertTrue(guest.contains("context = null;"), "Flywheel's frame, with the world in it");
	}

	@Test
	void theCapturesAreMadeOnlyOnceThereHasBeenATracer() throws IOException {
		String client = read("integration/AetherisClient.java");
		String changed = body(client, "public static void levelChanged(boolean closed)");
		assertTrue(changed.contains("if (capturesMade) { EntityCapture.forget(); BlockEntityCapture.forget(); }"), "not loaded by a change of world before");
		assertTrue(client.contains("capturesMade |= renderer.sunTracer() != null;"));
		assertTrue(client.contains("} else if (capturesMade) { EntityCapture.noFrame();"), "nor by a frame without rays");
		assertTrue(client.contains("if (capturesMade) BlockEntityCapture.update("), "nor the block entities' capture");
		assertFalse(client.replace("if (capturesMade) BlockEntityCapture.update(", "").contains("BlockEntityCapture.update("), "called nowhere else");
	}
}
