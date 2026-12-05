package com.comedymonkey.aetheris.integration.material;

import com.comedymonkey.aetheris.integration.AetherisConfig;

import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.repository.Pack;
import net.minecraft.server.packs.repository.PackSource;
import net.minecraft.server.packs.resources.Resource;
import net.neoforged.neoforge.event.AddPackFindersEvent;

/**
 * The engine's built-in LabPBR maps for the game's blocks: SPBR by ShulkerSakura (based on Vanilla Normals Renewed by
 * Poudingue), GPL-3.0, in two resource packs inside the mod, each with its licence and credits beside it
 * (`resourcepacks/spbr` and `resourcepacks/spbr_glowing_ore`, NOTICE.txt). The owner's choice of 2026-12-05, in place of
 * the generated specular maps before them; the mod's code stays MIT, the packs GPL. Only the normal and specular
 * companions (`_n.png`, `_s.png`) are in them, which nothing but Aetheris reads, so with the engine off they change
 * nothing; and only those that line up with 1.21.1's own textures, and nothing of water, sky or clouds (the owner's
 * word). Lava keeps the engine's own specular maps, part of its approved look.
 * <p>
 * The mod's plain water is not in these packs but in the mod's own resources (`assets/minecraft/textures/block/water_*`):
 * still and flowing water's textures one even grey at vanilla's average colour and opacity (177, alpha 180), at
 * vanilla's sizes and animation, so the water keeps vanilla's tint and clarity without its painted waves, which repeat
 * across a lake seen from afar. The SPBR pack is below vanilla, so a texture in it that vanilla also has would never
 * show (the maps are fine there: vanilla has none); the mod's resources are above vanilla and below the player's packs.
 * <p>
 * SPBR is always active and at the bottom of the list, credited in the resource pack screen: a resource pack the player
 * adds that has its own maps wins where it has them. NeoForge's built-in resource packs are either always active or off
 * until the player turns them on; to be on by default and still be switched off, it is always active and the engine
 * leaves its maps unread while the setting Built-in PBR ({@link AetherisConfig#BUILT_IN_PBR}) is off.
 * <p>
 * SPBR's GlowingOre patch, whose ore specular maps make ores give off light, is off until the player turns it on in the
 * resource pack screen (the owner's choice); turned on it goes above SPBR, so its ore maps win. It is the player's own
 * switch and is read whatever Built-in PBR says.
 */
public final class BuiltInPbr {
	/** Where SPBR's maps are in the mod's resources. */
	private static final ResourceLocation LOCATION = ResourceLocation.fromNamespaceAndPath("aetheris", "resourcepacks/spbr");
	/** Where SPBR's glowing ores are in the mod's resources. */
	private static final ResourceLocation GLOWING_ORE = ResourceLocation.fromNamespaceAndPath("aetheris", "resourcepacks/spbr_glowing_ore");
	/** The pack's id, as NeoForge names a pack it finds in a mod (AddPackFindersEvent.addPackFinders). */
	static final String PACK_ID = "mod/" + LOCATION;

	private BuiltInPbr() {}

	/** On the mod's bus: the packs offered with the game's resource packs. */
	public static void register(AddPackFindersEvent event) {
		event.addPackFinders(LOCATION, PackType.CLIENT_RESOURCES, Component.translatable("aetheris.pack.pbr"), PackSource.BUILT_IN, true, Pack.Position.BOTTOM);
		event.addPackFinders(GLOWING_ORE, PackType.CLIENT_RESOURCES, Component.translatable("aetheris.pack.glowingOre"), PackSource.BUILT_IN, false, Pack.Position.TOP);
	}

	/** Whether a companion file the game found is SPBR's and is to be left unread (the setting is off). */
	static boolean leftOut(Resource resource) {
		return PACK_ID.equals(resource.sourcePackId()) && !AetherisConfig.builtInPbr();
	}
}
