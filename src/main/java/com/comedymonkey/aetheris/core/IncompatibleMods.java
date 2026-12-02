package com.comedymonkey.aetheris.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * The mods the engine will not run beside (docs/architecture/05-compatibility-layer.md, section 4). Each replaces the
 * chunk renderer the engine hooks, or hosts shaderpacks, or (Distant Horizons) draws a far terrain of its own into the
 * frame. The engine never interferes with them: it stays off, and says why.
 */
public final class IncompatibleMods {
	/** Mod id to the name shown to the player, and why, where it is not that the mod replaces the same parts of the renderer. */
	private static final Map<String, String> MODS = new LinkedHashMap<>(), WHY = new LinkedHashMap<>();
	static {
		MODS.put("sodium", "Sodium");
		MODS.put("embeddium", "Embeddium");
		MODS.put("iris", "Iris");
		MODS.put("oculus", "Oculus");
		MODS.put("optifine", "OptiFine");
		// Far terrain is the engine's own (docs/architecture/14-own-far-terrain.md). Distant Horizons draws its LODs at the
		// head of the game's terrain layers, into a framebuffer of its own copied onto the main one: beside the engine that
		// is a second far terrain in the same frame, outside the engine's G-buffer, light and depth, at its full cost on top
		// of the engine's (review TD1). Players are likely to have it in the packs this is for; they are told, as for the
		// rest, rather than shown two far terrains.
		MODS.put("distanthorizons", "Distant Horizons");
		WHY.put("distanthorizons", "draws a far terrain of its own into the frame, beside the engine's");
	}

	private IncompatibleMods() {}

	public static List<ActivationBlocker> find(Predicate<String> isModLoaded) {
		List<ActivationBlocker> blockers = new ArrayList<>();
		for (Map.Entry<String, String> mod : MODS.entrySet())
			if (isModLoaded.test(mod.getKey()))
				blockers.add(new ActivationBlocker(ActivationBlocker.Kind.INCOMPATIBLE_MOD,
					mod.getValue() + " is installed, and " + WHY.getOrDefault(mod.getKey(), "replaces the same parts of the renderer")));
		return blockers;
	}
}
