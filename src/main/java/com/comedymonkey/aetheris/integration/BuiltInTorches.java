package com.comedymonkey.aetheris.integration;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.repository.Pack;
import net.minecraft.server.packs.repository.PackSource;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.event.AddPackFindersEvent;

/**
 * The mod's torches: the torch, wall torch, soul torch and soul wall torch with a flame whose own pixels give off light,
 * and the same 3D torch in the hand, flat in the inventory; a resource pack inside the mod (`resourcepacks/torches`,
 * written by tools/torch_pack.py). The owner, 2026-12-06: "I want new models with a flame that has light emission,
 * rather than what is happening now ... also for soul torches". Only models and the flame's own textures are in it, so
 * it looks the same with the engine off (the flame is full bright in the game's own drawing too); the engine makes the
 * flame glow from its pixels, placed and held.
 * <p>
 * It is on unless the player switches it off in the resource pack screen. NeoForge's built-in packs are either always
 * on or off until turned on, so it is offered as one the player turns on, and the game turns it on for them
 * ({@link #keepChosen}) whenever it is missing from the chosen packs and the player's own last word was not to have it:
 * the first time the game starts with it, and after anything else left it out. The game drops every chosen pack after
 * any error while loading them (Minecraft.clearResourcePacksOnError; in the owner's modpack another mod's error drawing
 * the loading screen did, and the owner had to turn the torches on again: "torch resource pack wasn't on in modpack"),
 * and a launcher may put back an options file of its own. The player's word is kept in a mark in the game's folder,
 * written when they leave the resource pack screen ({@link #chosenByPlayer}).
 * <p>
 * While it is on, the engine leaves out the flame it paints over a torch carried in the hand (bloom/composite.frag
 * heldFlame), which stood beside the torch's own flame rather than on it: the model has its own.
 */
public final class BuiltInTorches {
	private static final Logger LOGGER = LoggerFactory.getLogger(BuiltInTorches.class);
	/** Where the pack is in the mod's resources. */
	private static final ResourceLocation LOCATION = ResourceLocation.fromNamespaceAndPath("aetheris", "resourcepacks/torches");
	/** The pack's id, as NeoForge names a pack it finds in a mod (AddPackFindersEvent.addPackFinders). */
	public static final String PACK_ID = "mod/" + LOCATION;

	private BuiltInTorches() {}

	/** On the mod's bus: the pack offered with the game's resource packs, above the game's own. */
	public static void register(AddPackFindersEvent event) {
		event.addPackFinders(LOCATION, PackType.CLIENT_RESOURCES, Component.translatable("aetheris.pack.torches"), PackSource.BUILT_IN, false, Pack.Position.TOP);
	}

	/** The mark of the player's word, in the mod's folder in the game's folder. */
	public static Path mark() {
		return FMLPaths.GAMEDIR.get().resolve("aetheris").resolve("torches-offered");
	}

	/**
	 * Whether the player wants the torches: yes unless the mark says {@code off} (no mark: they have not said; an older
	 * mark, written when the pack was only turned on once, says nothing of their word either).
	 */
	static boolean wanted(Path mark) {
		try {
			return !Files.exists(mark) || !Files.readAllLines(mark).stream().findFirst().orElse("").trim().equals("off");
		} catch (IOException e) {
			return true;
		}
	}

	/**
	 * From the mixin, as the game reads which resource packs are chosen: the torches added to them if they are missing
	 * and the player has not said no, under the player's own packs (so a pack of theirs with its own torches still wins)
	 * and over the rest.
	 *
	 * @param available whether the pack is there to be chosen
	 * @return whether the packs chosen were changed, and the game's options are to be saved
	 */
	public static boolean keepChosen(List<String> chosen, boolean available, Path mark) {
		if (!available || chosen.contains(PACK_ID) || !wanted(mark))
			return false;
		boolean first = !Files.exists(mark);
		if (first && !remember(mark, true))
			// (without the mark a player who switched them off would have them back at every start: better left as they are)
			return false;
		int at = chosen.size();
		for (int i = 0; i < chosen.size(); i++) {
			if (chosen.get(i).startsWith("file/")) {
				at = i;
				break;
			}
		}
		chosen.add(at, PACK_ID);
		if (first)
			LOGGER.info("Turned on the Aetheris torches (resource pack {})", PACK_ID);
		else
			LOGGER.info("Turned the Aetheris torches (resource pack {}) on again: they were missing from the chosen resource packs, "
				+ "and were not switched off in the resource pack screen", PACK_ID);
		return true;
	}

	/** From the mixin, as the player leaves the resource pack screen with these packs chosen: their word on the torches. */
	public static void chosenByPlayer(List<String> chosen, Path mark) {
		boolean on = chosen.contains(PACK_ID);
		if (wanted(mark) != on || !Files.exists(mark))
			remember(mark, on);
	}

	private static boolean remember(Path mark, boolean on) {
		try {
			Files.createDirectories(mark.getParent());
			Files.writeString(mark, (on ? "on" : "off") + "\nThe Aetheris torches, as last chosen in the resource pack screen (on: they are put back "
				+ "if anything else leaves them out; off: they are left off).\n");
			return true;
		} catch (IOException e) {
			LOGGER.warn("Could not write {}", mark, e);
			return false;
		}
	}

	/** Whether the torches are among the resource packs in use. */
	public static boolean inUse(Minecraft mc) {
		return mc.getResourcePackRepository().getSelectedIds().contains(PACK_ID);
	}
}
