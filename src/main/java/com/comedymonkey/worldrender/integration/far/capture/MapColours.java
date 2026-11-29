package com.comedymonkey.worldrender.integration.far.capture;

import javax.annotation.Nullable;

import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.SpreadingSnowyDirtBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.MapColor;

/**
 * Colours for far terrain where there are no textures: a dedicated server. Each block's colour is the one the game
 * gives it on a map. That is one colour a block, the same from above and from the side, and coarser than the texture
 * averages a client works out (stone, andesite and cobblestone are all one grey), so a client that receives a tile
 * coloured this way should colour it again from its own textures where it can (see TileRecolour).
 * <p>
 * Biome colours: water takes its biome's water colour, which every biome states. Grass and leaves take a biome's
 * colour only where the biome names one outright (swamps, badlands, cherry groves); the usual grass and leaf colours
 * are looked up in an image that a server never loads.
 */
public final class MapColours implements FarMaterials.Colours {
	public static final MapColours INSTANCE = new MapColours();

	/** How bright the game's still water texture is on average, about: the biome's water colour is multiplied by it. */
	private static final float WATER_TEXTURE = 0.78f;
	/** For blocks the map shows nothing for (glass): a pale blue-grey, so a glass roof is not a hole. */
	private static final int NO_MAP_COLOUR = 0xC4D6DE;

	private MapColours() {}

	@Override
	public long colours(BlockState state, @Nullable Holder<Biome> biome) {
		MapColor map = FarMaterials.mapColour(state);
		int top = map == MapColor.NONE ? NO_MAP_COLOUR : map.col;
		int side = top;
		if (state.getBlock() instanceof SpreadingSnowyDirtBlock)
			side = MapColor.DIRT.col;
		if (biome != null) {
			Biome in = biome.value();
			if (state.getBlock() instanceof LiquidBlock) {
				if (map == MapColor.WATER)
					top = side = scale(in.getWaterColor(), WATER_TEXTURE);
			} else if (map == MapColor.GRASS) {
				top = in.getSpecialEffects().getGrassColorOverride().orElse(top);
				if (!(state.getBlock() instanceof SpreadingSnowyDirtBlock))
					side = top;
			} else if (map == MapColor.PLANT) {
				top = side = in.getSpecialEffects().getFoliageColorOverride().orElse(top);
			}
		}
		return FarMaterials.colours(top, side);
	}

	@Override
	public boolean tinted(BlockState state) {
		MapColor map = FarMaterials.mapColour(state);
		return map == MapColor.GRASS || map == MapColor.PLANT || map == MapColor.WATER;
	}

	private static int scale(int colour, float by) {
		int red = (int) ((colour >> 16 & 255) * by), green = (int) ((colour >> 8 & 255) * by), blue = (int) ((colour & 255) * by);
		return red << 16 | green << 8 | blue;
	}
}
