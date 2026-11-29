package com.comedymonkey.worldrender;

import com.comedymonkey.worldrender.integration.far.net.FarProtocol;
import com.comedymonkey.worldrender.integration.far.server.FarServer;
import com.comedymonkey.worldrender.integration.far.server.FarServerConfig;

import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;

/**
 * The part of WorldRender that runs wherever there is a server: on a dedicated server, and inside a client for its
 * integrated one. It keeps and serves far terrain; it draws nothing.
 * <p>
 * This is the mod's entry class for both sides. {@link WorldRenderMod} is a second entry class for the same mod that
 * only a client constructs, after this one. A dedicated server loads this class and everything it reaches, and has no
 * client classes to load: nothing reachable from here may name one ({@code CommonEntryTest} holds it to that).
 */
@Mod(FarProtocol.MOD_ID)
public final class WorldRenderCommon {
	public WorldRenderCommon(IEventBus modBus, ModContainer container) {
		container.registerConfig(ModConfig.Type.SERVER, FarServerConfig.SPEC);
		FarServer.install(modBus);
		com.comedymonkey.worldrender.integration.far.FarWiring.install();
		com.comedymonkey.worldrender.integration.far.FarFrontier.install();
	}
}
