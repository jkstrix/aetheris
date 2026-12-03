package com.comedymonkey.aetheris.integration.far;

import java.util.function.Supplier;

import com.comedymonkey.aetheris.integration.far.capture.FarMaterials;
import com.comedymonkey.aetheris.integration.far.capture.MapColours;
import com.comedymonkey.aetheris.integration.far.capture.PaletteNames;
import com.comedymonkey.aetheris.integration.far.gen.FarGenServer;
import com.comedymonkey.aetheris.integration.far.server.FarGenerationDriver;
import com.comedymonkey.aetheris.integration.far.server.FarServer;

import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

/**
 * Joins the three pieces of far terrain that run wherever there is a server: serving (which keeps a store for each
 * dimension and answers players), capture (a chunk to a tile) and generation (making ground nobody has visited exist).
 * Each was written against the other two's needs and not against their classes; this is where they meet. It is on the
 * server's side of the mod, so it is in the server's jar and uses nothing of the client's.
 */
public final class FarWiring {
	/** A dedicated server has no textures: its tiles take the colours the game gives blocks on a map. */
	private static final FarMaterials MAP_COLOURS = new FarMaterials(MapColours.INSTANCE);
	private static volatile Supplier<FarMaterials> materials = () -> MAP_COLOURS;
	/** Where the client keeps what its palette entries stand for; null on a dedicated server, and where the client keeps nothing. */
	private static volatile PaletteNames names;

	private FarWiring() {}

	/** To be called once, from the mod's common entry class, after serving has been installed. */
	public static void install() {
		// generation writes into the stores serving keeps, and takes its colours from whoever has the best to give
		FarGenServer.install(FarServer::store, () -> materials.get(), () -> names);
		// a chunk the server saves, or loads without a tile for it, is captured (plot chunks of physics mods are turned away there)
		FarServer.chunkCapture((level, chunk, sink) -> FarGenServer.capture(level, chunk, sink));
		FarServer.generationDriver(new FarGenerationDriver() {
			@Override
			public boolean request(ResourceKey<Level> dimension, int chunkX, int chunkZ) {
				return FarGenServer.request(dimension, chunkX, chunkZ);
			}

			@Override
			public int pending() {
				return FarGenServer.pending();
			}
		});
	}

	/**
	 * A client has the game's textures, and its own server, the one inside it, should colour tiles from them and not
	 * from map colours. Called by the client's side of the mod as it is constructed; it may answer null until the textures
	 * are loaded, and a different object after they are reloaded.
	 */
	public static void materials(Supplier<FarMaterials> fromTextures) {
		materials = fromTextures;
	}

	/**
	 * Where the client keeps, by name, what the palette entries its textures make stand for (PaletteNames), so that the
	 * tiles its own server makes with them can be coloured again after the textures change. Called by the client's side
	 * of the mod as it is constructed.
	 */
	public static void names(PaletteNames kept) {
		names = kept;
	}
}
