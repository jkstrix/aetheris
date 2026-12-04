package com.comedymonkey.aetheris.integration.menus;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.InBedChatScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.WinScreen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.BookEditScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.gui.screens.inventory.SignEditScreen;
import net.minecraft.client.gui.screens.options.OptionsScreen;
import net.minecraft.client.gui.screens.packs.PackSelectionScreen;
import net.minecraft.client.gui.screens.worldselection.SelectWorldScreen;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.neoforged.neoforge.client.gui.ConfigurationScreen;

/**
 * The restyling is for menus, never for the game itself: every inventory and container (a mod's too), chat, the sign and
 * book editors and the credits keep the game's widgets. A mod's own menu, as its config screen, is restyled.
 */
class RestyleTest {
	/** A mod's container screen, outside the game's packages. */
	private abstract static class ModMachineScreen extends AbstractContainerScreen<AbstractContainerMenu> {
		ModMachineScreen() {
			super(null, null, null);
		}
	}

	/** A mod's own config screen. */
	private static class ModConfigScreen extends Screen {
		ModConfigScreen() {
			super(null);
		}
	}

	@Test
	void theGameItselfIsLeftAlone() {
		for (Class<?> type : new Class<?>[] {InventoryScreen.class, ModMachineScreen.class, ChatScreen.class, InBedChatScreen.class,
			SignEditScreen.class, BookEditScreen.class, WinScreen.class})
			assertFalse(Restyle.menu(type), type.getName());
	}

	@Test
	void menusAreRestyled() {
		for (Class<?> type : new Class<?>[] {OptionsScreen.class, SelectWorldScreen.class, PackSelectionScreen.class, ConfigurationScreen.class,
			ModConfigScreen.class})
			assertTrue(Restyle.menu(type), type.getName());
	}
}
