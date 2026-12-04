package com.comedymonkey.aetheris.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import net.minecraft.client.gui.components.AbstractWidget;

/**
 * Tells a widget whether the pointer is over it. The game works that out as it draws the widget; the menus' looks of the
 * game's own screens (integration.menus.Looks) draw the screen's buttons themselves, so they say it instead, and the
 * narrator and the button's tooltip go on knowing which button is under the pointer. The engine does not depend on this
 * (AetherisMixinPlugin.NOT_DEPENDED_ON): without it the looks are not used.
 */
@Mixin(AbstractWidget.class)
public interface AbstractWidgetAccessor {
	@Accessor("isHovered")
	void aetheris$setHovered(boolean hovered);
}
