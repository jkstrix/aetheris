package com.comedymonkey.worldrender;

import com.comedymonkey.worldrender.integration.WorldRenderClient;
import com.comedymonkey.worldrender.integration.WorldRenderConfig;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.neoforge.client.gui.ConfigurationScreen;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;

/** WorldRender: a rendering engine inside Minecraft. Client only; on a server the mod does not load. */
@Mod(value = WorldRenderClient.MOD_ID, dist = Dist.CLIENT)
public final class WorldRenderMod {
	public WorldRenderMod(IEventBus modBus, ModContainer container) {
		container.registerConfig(ModConfig.Type.CLIENT, WorldRenderConfig.SPEC);
		container.registerExtensionPoint(IConfigScreenFactory.class, ConfigurationScreen::new);
		WorldRenderClient.install(modBus);
	}
}
