package com.comedymonkey.aetheris.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import net.minecraft.client.gui.components.toasts.TutorialToast;
import net.minecraft.network.chat.Component;

/** Reads a tutorial toast's words and progress, for its card (integration.hud.Cards). Changes nothing. */
@Mixin(TutorialToast.class)
public interface TutorialToastAccessor {
	@Accessor("title")
	Component aetheris$title();

	/** Null when the toast has only its title. */
	@Accessor("message")
	Component aetheris$message();

	@Accessor("progressable")
	boolean aetheris$progressable();

	/** The progress as the toast last drew it, eased towards the progress set. */
	@Accessor("lastProgress")
	float aetheris$lastProgress();
}
