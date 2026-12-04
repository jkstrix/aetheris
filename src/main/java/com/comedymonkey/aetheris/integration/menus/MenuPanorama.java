package com.comedymonkey.aetheris.integration.menus;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.CubeMap;
import net.minecraft.client.renderer.PanoramaRenderer;
import net.minecraft.resources.ResourceLocation;

/**
 * Aetheris's panorama behind the title screen and every menu shown without a world (decision D2): six faces rendered by
 * the engine from one spot and shipped with the mod (assets/aetheris/textures/gui/title/background, made with
 * integration.DevPanorama). One renderer for every screen, so it turns on without a jump from one menu to the next.
 * Without the files (or with the menus the game's own), the game's own panorama is drawn.
 */
public final class MenuPanorama {
	static final ResourceLocation BASE = ResourceLocation.fromNamespaceAndPath("aetheris", "textures/gui/title/background/panorama");
	private static PanoramaRenderer renderer;
	private static boolean looked;

	private MenuPanorama() {}

	/** The renderer of Aetheris's panorama, or null when the mod has none to show. */
	public static PanoramaRenderer get() {
		if (!looked) {
			looked = true;
			boolean present = true;
			for (int face = 0; face < 6 && present; face++)
				present = Minecraft.getInstance().getResourceManager().getResource(BASE.withSuffix("_" + face + ".png")).isPresent();
			renderer = present ? new PanoramaRenderer(new CubeMap(BASE)) : null;
		}
		return renderer;
	}
}
