package com.comedymonkey.aetheris.integration.hud;

import static org.junit.jupiter.api.Assertions.assertFalse;

import org.junit.jupiter.api.Test;

/** What each part of the HUD waits for before it draws anything. */
class HudTest {
	@Test
	void noPartWaitsForAToastsAccessor() {
		// The game loads a toast's class, and so applies its accessor, only when the first toast of that kind is made. On
		// 8 Dec 2026 the toasts part waited for the tip's accessor before any tip existed, failed at the first toast, and
		// gave every toast back to the game. The accessors are asked about one toast at a time (Cards.kind, Ribbons).
		for (Hud.Part part : Hud.Part.values())
			for (String mixin : part.mixins)
				assertFalse(mixin.endsWith("ToastAccessor"), part + " waits for " + mixin);
	}
}
