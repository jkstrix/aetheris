package com.comedymonkey.aetheris.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

import com.llamalad7.mixinextras.sugar.Local;

import net.minecraft.client.Options;
import net.minecraft.sounds.SoundSource;

/**
 * The music volume starts at 0 rather than the game's 100% (the owner, 2026-12-04). Only the default: a game whose options
 * file already holds a music volume keeps it, and the player can turn the music up in Music and Sounds as ever. Not
 * depended on: without it, the game's default.
 */
@Mixin(Options.class)
public abstract class OptionsMixin {
	@ModifyArg(method = "createSoundSliderOptionInstance", index = 4, at = @At(value = "INVOKE",
		target = "Lnet/minecraft/client/OptionInstance;<init>(Ljava/lang/String;Lnet/minecraft/client/OptionInstance$TooltipSupplier;Lnet/minecraft/client/OptionInstance$CaptionBasedToString;Lnet/minecraft/client/OptionInstance$ValueSet;Ljava/lang/Object;Ljava/util/function/Consumer;)V"))
	private Object aetheris$musicStartsOff(Object initial, @Local(argsOnly = true) SoundSource source) {
		return source == SoundSource.MUSIC ? (Object) 0.0 : initial;
	}
}
