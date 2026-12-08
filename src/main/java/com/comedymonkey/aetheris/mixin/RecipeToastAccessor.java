package com.comedymonkey.aetheris.mixin;

import java.util.List;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import net.minecraft.client.gui.components.toasts.RecipeToast;
import net.minecraft.world.item.crafting.RecipeHolder;

/** Reads the recipes a recipe toast holds, for its card (integration.hud.Cards). Changes nothing. */
@Mixin(RecipeToast.class)
public interface RecipeToastAccessor {
	@Accessor("recipes")
	List<RecipeHolder<?>> aetheris$recipes();
}
