package com.comedymonkey.aetheris.integration.hud;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.client.gui.components.toasts.Toast;
import net.minecraft.client.gui.components.toasts.ToastComponent;

/** Which toasts get a card drawn from what they hold, and which keep their own drawing; which system toasts warn. */
class CardsTest {
	/** A mod's toast. */
	private static final class ModToast implements Toast {
		@Override
		public Visibility render(GuiGraphics graphics, ToastComponent component, long time) {
			return Visibility.HIDE;
		}
	}

	@Test
	void aModsToastKeepsItsOwnDrawing() {
		assertEquals(Cards.Kind.OTHER, Cards.kind(new ModToast()));
		assertEquals(160, Cards.size(new ModToast(), null, 600)[0]);
		assertEquals(32, Cards.size(new ModToast(), null, 600)[1]);
	}

	@Test
	void warningsAreTheToastsOfSomethingWrong() {
		assertTrue(Cards.warning(SystemToast.SystemToastId.UNSECURE_SERVER_WARNING));
		assertTrue(Cards.warning(SystemToast.SystemToastId.CHUNK_SAVE_FAILURE));
		assertFalse(Cards.warning(SystemToast.SystemToastId.WORLD_BACKUP));
		assertFalse(Cards.warning(SystemToast.SystemToastId.NARRATOR_TOGGLE));
		assertFalse(Cards.warning(new SystemToast.SystemToastId()), "a mod's own system toast is a notice");
	}
}
