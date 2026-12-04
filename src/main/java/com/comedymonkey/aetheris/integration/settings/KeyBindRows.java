package com.comedymonkey.aetheris.integration.settings;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

import org.lwjgl.glfw.GLFW;

import com.mojang.blaze3d.platform.InputConstants;

import net.minecraft.Util;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.client.settings.KeyModifier;

/**
 * The Key binds section's rows: every key of the game's and the mods', the game's under their categories and the mods'
 * under "From other mods", each with the key it is bound to, and a warning in words on the row when another key is bound
 * the same (the game's own test for it, with NeoForge's for Shift against Shift+G). Binding a key is the game's own
 * screen's way, NeoForge's modifiers included: click the key, then press the new one (or a mouse button); Esc clears it.
 */
final class KeyBindRows {
	/** The game's own key categories; any other is a mod's. */
	private static final Set<String> GAMES = Set.of("key.categories.movement", "key.categories.gameplay", "key.categories.inventory",
		"key.categories.creative", "key.categories.multiplayer", "key.categories.ui", "key.categories.misc");

	/** A heading (key null) or a key's row. {@code mods} marks the heading over the mods' categories. */
	record Entry(KeyMapping key, Component heading, boolean mods) {}

	private final Minecraft minecraft;
	private final Options options;
	/** The key waiting for its new key, or null. */
	KeyMapping capturing;
	// (as the game's screen: a modifier pressed first, then a key; the bind is made when both are let go)
	private InputConstants.Key pressedKey = InputConstants.UNKNOWN, pressedModifier = InputConstants.UNKNOWN;
	private boolean keyHeld, modifierHeld;
	/** When a bind was last made, so the key that made it does nothing more on this screen. */
	long lastBound;

	KeyBindRows(Minecraft minecraft) {
		this.minecraft = minecraft;
		this.options = minecraft.options;
	}

	/** The rows in order: the game's categories, then the mods', each under its heading. */
	List<Entry> entries() {
		KeyMapping[] keys = options.keyMappings.clone();
		Arrays.sort(keys);
		List<Entry> games = new ArrayList<>(), mods = new ArrayList<>();
		String category = null;
		for (KeyMapping key : keys) {
			List<Entry> into = GAMES.contains(key.getCategory()) ? games : mods;
			if (!key.getCategory().equals(category)) {
				into.add(new Entry(null, Component.translatable(key.getCategory()), false));
				category = key.getCategory();
			}
			into.add(new Entry(key, null, false));
		}
		if (!mods.isEmpty()) {
			games.add(new Entry(null, Component.translatable("aetheris.settings.keys.fromMods"), true));
			games.addAll(mods);
		}
		return games;
	}

	/** The keys bound the same as this one, by their names. */
	List<Text> clashes(KeyMapping key) {
		List<Text> others = new ArrayList<>();
		if (key.isUnbound())
			return others;
		for (KeyMapping other : options.keyMappings)
			if (other != key && key.same(other) || other != key && other.hasKeyModifierConflict(key))
				others.add(Text.of(other.getName()));
		return others;
	}

	/** What the row's control shows: the key, or a prompt while it waits for one. */
	Component shown(KeyMapping key) {
		return key == capturing ? Component.translatable("aetheris.settings.keys.press") : key.getTranslatedKeyMessage();
	}

	void capture(KeyMapping key) {
		capturing = key;
		pressedKey = InputConstants.UNKNOWN;
		pressedModifier = InputConstants.UNKNOWN;
		keyHeld = modifierHeld = false;
	}

	void reset(KeyMapping key) {
		key.setToDefault();
		options.setKey(key, key.getDefaultKey());
		KeyMapping.resetMapping();
	}

	void resetAll() {
		for (KeyMapping key : options.keyMappings)
			key.setToDefault();
		KeyMapping.resetMapping();
		options.save();
	}

	/** A mouse button pressed while a key waits: bound to it. */
	boolean mouseClicked(int button) {
		if (capturing == null)
			return false;
		options.setKey(capturing, InputConstants.Type.MOUSE.getOrCreate(button));
		done();
		return true;
	}

	boolean keyPressed(int keyCode, int scanCode) {
		if (capturing == null)
			return false;
		InputConstants.Key key = InputConstants.getKey(keyCode, scanCode);
		if (pressedModifier == InputConstants.UNKNOWN && KeyModifier.isKeyCodeModifier(key)) {
			pressedModifier = key;
			modifierHeld = true;
		} else {
			pressedKey = key;
			keyHeld = true;
		}
		return true;
	}

	boolean keyReleased(int keyCode, int scanCode) {
		// (scan code 63 is the Mac's Fn key, sent only as let go: NeoForge's screen ignores it)
		if (capturing == null || Minecraft.ON_OSX && scanCode == 63)
			return false;
		if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
			capturing.setKeyModifierAndCode(KeyModifier.NONE, InputConstants.UNKNOWN);
			options.setKey(capturing, InputConstants.UNKNOWN);
			done();
			return true;
		}
		InputConstants.Key key = InputConstants.getKey(keyCode, scanCode);
		if (pressedKey.equals(key))
			keyHeld = false;
		else if (pressedModifier.equals(key))
			modifierHeld = false;
		if (keyHeld || modifierHeld)
			return true;
		if (!pressedKey.equals(InputConstants.UNKNOWN)) {
			capturing.setKeyModifierAndCode(KeyModifier.getKeyModifier(pressedModifier), pressedKey);
			options.setKey(capturing, pressedKey);
		} else if (!pressedModifier.equals(InputConstants.UNKNOWN)) {
			capturing.setKeyModifierAndCode(KeyModifier.NONE, pressedModifier);
			options.setKey(capturing, pressedModifier);
		} else
			return true;
		done();
		return true;
	}

	private void done() {
		capturing = null;
		pressedKey = InputConstants.UNKNOWN;
		pressedModifier = InputConstants.UNKNOWN;
		keyHeld = modifierHeld = false;
		lastBound = Util.getMillis();
		KeyMapping.resetMapping();
	}
}
