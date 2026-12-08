package com.comedymonkey.aetheris.integration.hud;

import java.util.EnumSet;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.comedymonkey.aetheris.integration.AetherisConfig;
import com.comedymonkey.aetheris.mixin.AetherisMixinPlugin;

/**
 * Boss bars, advancement messages and the game's and other mods' other messages (toasts) in the look of Aetheris's menus,
 * the designs the owner chose on 8 Dec 2026 (docs/analysis/2026-12-08-hud-messages.md): the boss bars as one inline row
 * each ({@link BossBars}), advancements as a ribbon across the screen ({@link Ribbons}), and every other toast, a mod's
 * too, in a stack of cards at the top right ({@link Toasts}).
 * <p>
 * The switch is AetherisConfig.HUD, with {@code -Daetheris.vanillaHud=true} over it. Off, the game draws all of it as its
 * own. And a guard for each of the three: should one throw, or a mixin it needs not be applied, that one is the game's own
 * for the rest of the session and the log says why. None of it is depended on by the engine.
 */
public final class Hud {
	private static final Logger LOGGER = LoggerFactory.getLogger("Aetheris");
	private static final boolean FORCED_VANILLA = Boolean.getBoolean("aetheris.vanillaHud");

	/**
	 * The three parts, each with the mixins it needs before anything is drawn: those into classes the game loads at its
	 * start. The toasts' accessors are applied only when the game makes its first toast of that kind, so they are asked
	 * about one toast at a time: Cards.kind for the cards, Ribbons.onToastAdd for the advancement's.
	 */
	public enum Part {
		BOSS_BARS("BossHealthOverlayMixin"),
		TOASTS("ToastComponentMixin"),
		RIBBONS("ToastComponentMixin");

		final String[] mixins;

		Part(String... mixins) {
			this.mixins = mixins;
		}
	}

	private static final Set<Part> FAILED = EnumSet.noneOf(Part.class);

	private Hud() {}

	/** Whether the HUD's messages are Aetheris's now, by the switch alone. */
	public static boolean switchedOn() {
		return !FORCED_VANILLA && AetherisConfig.SPEC.isLoaded() && AetherisConfig.HUD.get();
	}

	/** Whether this part is Aetheris's now: switched on, not failed this session, and every mixin it needs applied. */
	public static boolean on(Part part) {
		if (!switchedOn() || FAILED.contains(part))
			return false;
		for (String mixin : part.mixins)
			if (!AetherisMixinPlugin.applied(mixin)) {
				fail(part, new IllegalStateException(mixin + " was not applied"));
				return false;
			}
		return true;
	}

	/** Gives this part back to the game for the rest of the session. */
	public static void fail(Part part, Throwable e) {
		if (FAILED.add(part))
			LOGGER.error("Aetheris's {} failed, so the game draws its own for the rest of this session", part.name().toLowerCase(java.util.Locale.ROOT).replace('_', ' '), e);
	}

	/** Whether a part has failed this session (for the development pictures). */
	public static boolean failed(Part part) {
		return FAILED.contains(part);
	}
}
