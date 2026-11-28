package com.comedymonkey.worldrender.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * The mods the engine will not run beside (docs/architecture/05-compatibility-layer.md, section 4). Each replaces the
 * chunk renderer the engine hooks, or hosts shaderpacks. The engine never interferes with them: it stays off.
 */
public final class IncompatibleMods {
	/** Mod id to the name shown to the player. */
	private static final Map<String, String> MODS = new LinkedHashMap<>();
	static {
		MODS.put("sodium", "Sodium");
		MODS.put("embeddium", "Embeddium");
		MODS.put("iris", "Iris");
		MODS.put("oculus", "Oculus");
		MODS.put("optifine", "OptiFine");
	}

	private IncompatibleMods() {}

	public static List<ActivationBlocker> find(Predicate<String> isModLoaded) {
		List<ActivationBlocker> blockers = new ArrayList<>();
		for (Map.Entry<String, String> mod : MODS.entrySet())
			if (isModLoaded.test(mod.getKey()))
				blockers.add(new ActivationBlocker(ActivationBlocker.Kind.INCOMPATIBLE_MOD,
					mod.getValue() + " is installed, and replaces the same parts of the renderer"));
		return blockers;
	}
}
