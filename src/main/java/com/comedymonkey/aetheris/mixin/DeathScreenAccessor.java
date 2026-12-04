package com.comedymonkey.aetheris.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import net.minecraft.client.gui.screens.DeathScreen;
import net.minecraft.network.chat.Component;

/** Reads what the death screen says, for its look (integration.menus.Looks). Changes nothing; not depended on. */
@Mixin(DeathScreen.class)
public interface DeathScreenAccessor {
	@Accessor("causeOfDeath")
	Component aetheris$cause();

	@Accessor("deathScore")
	Component aetheris$score();
}
