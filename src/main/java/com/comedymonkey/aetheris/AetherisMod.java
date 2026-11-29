package com.comedymonkey.aetheris;

import com.comedymonkey.aetheris.integration.AetherisClient;
import com.comedymonkey.aetheris.integration.AetherisConfig;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.neoforge.client.gui.ConfigurationScreen;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;

/** Aetheris: a rendering engine inside Minecraft. Client only; on a server the mod does not load. */
@Mod(value = AetherisClient.MOD_ID, dist = Dist.CLIENT)
public final class AetherisMod {
	public AetherisMod(IEventBus modBus, ModContainer container) {
		container.registerConfig(ModConfig.Type.CLIENT, AetherisConfig.SPEC);
		container.registerExtensionPoint(IConfigScreenFactory.class, ConfigurationScreen::new);
		AetherisClient.install(modBus);
	}
}
