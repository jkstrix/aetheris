package com.comedymonkey.aetheris.mixin;

import java.util.List;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.comedymonkey.aetheris.integration.BuiltInTorches;

import net.minecraft.client.Options;
import net.minecraft.server.packs.repository.PackRepository;

/**
 * The mod's torches (integration.BuiltInTorches) on unless the player switched them off: put back among the chosen
 * resource packs as the game reads them, and the player's word taken as they leave the resource pack screen. Not
 * depended on: without it, the pack is off until the player turns it on.
 */
@Mixin(Options.class)
public abstract class ResourcePackDefaultsMixin {
	@Shadow
	public List<String> resourcePacks;

	@Shadow
	public abstract void save();

	@Unique
	private boolean aetheris$torchesAdded;

	@Inject(method = "loadSelectedResourcePacks", at = @At("HEAD"))
	private void aetheris$keepTorches(PackRepository packs, CallbackInfo info) {
		aetheris$torchesAdded = BuiltInTorches.keepChosen(resourcePacks, packs.getPack(BuiltInTorches.PACK_ID) != null, BuiltInTorches.mark());
	}

	@Inject(method = "loadSelectedResourcePacks", at = @At("TAIL"))
	private void aetheris$saveTorches(PackRepository packs, CallbackInfo info) {
		// (written now, so that the choice outlives a game closed before its options are next saved)
		if (aetheris$torchesAdded) {
			aetheris$torchesAdded = false;
			save();
		}
	}

	/** (the resource pack screen's Done: the only way the player chooses packs) */
	@Inject(method = "updateResourcePacks", at = @At("TAIL"))
	private void aetheris$playersWord(PackRepository packs, CallbackInfo info) {
		BuiltInTorches.chosenByPlayer(resourcePacks, BuiltInTorches.mark());
	}
}
