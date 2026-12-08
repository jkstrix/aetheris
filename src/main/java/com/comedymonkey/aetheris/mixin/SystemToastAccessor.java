package com.comedymonkey.aetheris.mixin;

import java.util.List;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

/** Reads a system toast's title and lines, for its card (integration.hud.Cards). Changes nothing. */
@Mixin(SystemToast.class)
public interface SystemToastAccessor {
	@Accessor("title")
	Component aetheris$title();

	@Accessor("messageLines")
	List<FormattedCharSequence> aetheris$messageLines();
}
