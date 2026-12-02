package com.comedymonkey.aetheris;

import com.comedymonkey.aetheris.integration.far.net.FarProtocol;
import com.comedymonkey.aetheris.integration.far.server.FarServer;
import com.comedymonkey.aetheris.integration.far.server.FarServerConfig;

import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;

/**
 * The part of Aetheris that runs wherever there is a server: on a dedicated server, and inside a client for its
 * integrated one. It keeps and serves far terrain; it draws nothing.
 * <p>
 * This is the mod's entry class for both sides. {@link AetherisMod} is a second entry class for the same mod that
 * only a client constructs, after this one. A dedicated server loads this class and everything it reaches, and has no
 * client classes to load: nothing reachable from here may name one ({@code CommonEntryTest} holds it to that).
 */
@Mod(FarProtocol.MOD_ID)
public final class AetherisCommon {
	public AetherisCommon(IEventBus modBus, ModContainer container) {
		container.registerConfig(ModConfig.Type.SERVER, FarServerConfig.SPEC);
		FarServer.install(modBus);
		com.comedymonkey.aetheris.integration.far.FarWiring.install();
		com.comedymonkey.aetheris.integration.far.FarFrontier.install();
		farGenerationTest();
	}

	/** The class of far terrain generation's measuring run: a dev run's only (gradle/dev-only.txt), so found by its name. */
	static final String FAR_GEN_TEST = "com.comedymonkey.aetheris.integration.far.gen.FarGenDev";

	/**
	 * Far terrain generation's measuring run, when {@code -Daetheris.farGenTest=<radius>} asks for it (integration.far.gen,
	 * its class's comment; the dev run's {@code -PfarGenTest=<radius>}). It was documented as working and was wired to
	 * nothing, so the switch did nothing and said nothing (review TD2). The release jars leave the class out: there the
	 * switch says so in the log.
	 */
	private static void farGenerationTest() {
		if (System.getProperty("aetheris.farGenTest") == null)
			return;
		try {
			Class.forName(FAR_GEN_TEST).getMethod("install").invoke(null);
		} catch (ClassNotFoundException e) {
			org.slf4j.LoggerFactory.getLogger("Aetheris").warn("aetheris.farGenTest is set, but far generation's measuring run is a dev run's tool and is not in this build");
		} catch (ReflectiveOperationException e) {
			throw new IllegalStateException("far generation's measuring run would not start", e);
		}
	}
}
