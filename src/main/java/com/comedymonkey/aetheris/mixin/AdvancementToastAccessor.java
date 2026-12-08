package com.comedymonkey.aetheris.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import net.minecraft.advancements.AdvancementHolder;
import net.minecraft.client.gui.components.toasts.AdvancementToast;

/** Reads which advancement a toast is for, to show it as a ribbon (integration.hud.Ribbons). Changes nothing. */
@Mixin(AdvancementToast.class)
public interface AdvancementToastAccessor {
	@Accessor("advancement")
	AdvancementHolder aetheris$advancement();
}
