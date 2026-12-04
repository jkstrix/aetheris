package com.comedymonkey.aetheris.integration.settings;

import java.util.List;

/**
 * The words a key bind's row shows when its key is another's too (the plan's Key binds wireframe: "Same key as Sprint:
 * both act at once", in words on the row rather than the game's red brackets).
 */
public final class KeyClash {
	private KeyClash() {}

	/** The warning for a key shared with these others, by their names; null when it is shared with none. */
	public static Text words(List<Text> others) {
		if (others.isEmpty())
			return null;
		if (others.size() == 1)
			return Text.of("aetheris.settings.keys.clash.one", others.get(0));
		return Text.of("aetheris.settings.keys.clash.many", others.get(0), others.size() - 1);
	}
}
