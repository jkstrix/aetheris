package com.comedymonkey.aetheris.integration;

import java.util.Collection;

import com.comedymonkey.aetheris.mixin.TextureAtlasAccessor;
import com.comedymonkey.aetheris.terrain.AtlasRegions;

import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.world.inventory.InventoryMenu;
import net.neoforged.neoforge.client.event.TextureAtlasStitchedEvent;

/**
 * Tells the engine where each texture lies in the block atlas (terrain.AtlasRegions) whenever the game stitches it: the
 * regions the ray tracer builds its opacity micromaps over, with -Daetheris.opacityMicromaps (review LMP7 and RT-A6). A
 * few thousand rectangles, kept whether or not the switch is on; nothing reads them with it off.
 */
public final class AtlasRegionCapture {
	private AtlasRegionCapture() {}

	public static void onStitched(TextureAtlasStitchedEvent event) {
		TextureAtlas atlas = event.getAtlas();
		if (!atlas.location().equals(InventoryMenu.BLOCK_ATLAS))
			return;
		Collection<TextureAtlasSprite> sprites = atlas.getTextures().values();
		int[] rects = new int[sprites.size() * 4];
		int at = 0;
		for (TextureAtlasSprite sprite : sprites) {
			rects[at++] = sprite.getX();
			rects[at++] = sprite.getY();
			rects[at++] = sprite.contents().width();
			rects[at++] = sprite.contents().height();
		}
		TextureAtlasAccessor size = (TextureAtlasAccessor) atlas;
		AtlasRegions.set(size.aetheris$width(), size.aetheris$height(), rects);
	}
}
