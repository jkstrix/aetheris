package com.comedymonkey.aetheris.compat.create;

import java.util.function.Function;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.ColorResolver;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.FluidState;
import net.neoforged.neoforge.client.model.data.ModelData;

/**
 * A contraption's blocks as the engine's mesher reads them: the world Create keeps for drawing the contraption (its
 * render level, with the contraption's own light and model data), with each block as Create draws it, which is not
 * always the block the contraption holds (Create's ClientContraption.RenderedBlocks; ContraptionVisual wraps the render
 * level the same way, for the same reason: what neighbours a block has decides its hidden faces and its shading).
 */
final class ContraptionBlocks implements BlockAndTintGetter {
	private final BlockAndTintGetter world;
	private final Function<BlockPos, BlockState> blocks;

	ContraptionBlocks(BlockAndTintGetter world, Function<BlockPos, BlockState> blocks) {
		this.world = world;
		this.blocks = blocks;
	}

	@Override
	public BlockState getBlockState(BlockPos pos) {
		return blocks.apply(pos);
	}

	@Override
	public FluidState getFluidState(BlockPos pos) {
		return getBlockState(pos).getFluidState();
	}

	@Override
	public BlockEntity getBlockEntity(BlockPos pos) {
		return world.getBlockEntity(pos);
	}

	@Override
	public ModelData getModelData(BlockPos pos) {
		return world.getModelData(pos);
	}

	@Override
	public float getShade(Direction direction, boolean shade) {
		return world.getShade(direction, shade);
	}

	@Override
	public LevelLightEngine getLightEngine() {
		return world.getLightEngine();
	}

	@Override
	public int getBrightness(LightLayer layer, BlockPos pos) {
		return world.getBrightness(layer, pos);
	}

	@Override
	public int getBlockTint(BlockPos pos, ColorResolver resolver) {
		return world.getBlockTint(pos, resolver);
	}

	@Override
	public int getHeight() {
		return world.getHeight();
	}

	@Override
	public int getMinBuildHeight() {
		return world.getMinBuildHeight();
	}
}
