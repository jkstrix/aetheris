package com.comedymonkey.aetheris.integration;

import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.util.List;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;

/**
 * A hint, shown once, that a modern garbage collector makes play smoother (the owner, 2026-12-04). Flying over new ground,
 * Java's default collector (G1) paused the whole game for a median 19 ms about every 1.2 seconds, while the game made some
 * 2 GB of garbage a second generating, lighting and saving chunks; Generational ZGC did the same work with pauses of
 * 0.01 ms. A mod cannot choose the collector: Java chooses it as it starts, from the launcher's arguments. So the player is
 * told, in the chat as they first join a world, what to add to their launcher's Java arguments (a click copies it), once
 * (AetherisConfig.COLLECTOR_HINT_SHOWN), and not at all if the game already runs on ZGC or Shenandoah.
 */
final class CollectorHint {
	private CollectorHint() {}

	static void loggedIn(ClientPlayerNetworkEvent.LoggingIn event) {
		if (!AetherisConfig.SPEC.isLoaded() || AetherisConfig.COLLECTOR_HINT_SHOWN.get())
			return;
		String arguments = arguments(Runtime.version().feature(),
			ManagementFactory.getGarbageCollectorMXBeans().stream().map(GarbageCollectorMXBean::getName).toList());
		if (arguments == null)
			return;
		AetherisConfig.COLLECTOR_HINT_SHOWN.set(true);
		AetherisConfig.SPEC.save();
		Component copy = Component.literal(arguments).withStyle(style -> style.withColor(ChatFormatting.AQUA).withUnderlined(true)
			.withClickEvent(new ClickEvent(ClickEvent.Action.COPY_TO_CLIPBOARD, arguments))
			.withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.translatable("aetheris.collectorHint.copy"))));
		event.getPlayer().displayClientMessage(Component.translatable("aetheris.collectorHint", copy), false);
	}

	/**
	 * What to add to the launcher's Java arguments for Generational ZGC, given the Java version (its feature number: 21)
	 * and the collectors' names as Java gives them; null when the game already runs on a collector that does not pause it
	 * (ZGC, Shenandoah). From Java 23 ZGC is generational by itself, and the second argument is not wanted (Java 24 drops it).
	 */
	static String arguments(int javaVersion, List<String> collectors) {
		for (String name : collectors)
			if (name.startsWith("ZGC") || name.startsWith("Shenandoah"))
				return null;
		return javaVersion >= 23 ? "-XX:+UseZGC" : "-XX:+UseZGC -XX:+ZGenerational";
	}
}
