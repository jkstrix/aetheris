package com.comedymonkey.worldrender.integration.terrain;

import net.minecraft.client.renderer.chunk.RenderChunkRegion;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.ColorResolver;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.FluidState;
import net.neoforged.neoforge.client.model.data.ModelData;
import net.neoforged.neoforge.common.world.AuxiliaryLightManager;

/**
 * A section's surroundings exactly as Minecraft snapshots them for meshing, except that no face is darkened for the
 * direction it points in. Minecraft bakes that directional shade into vertex colours; the engine lights faces from
 * their normals instead, so the colour it stores must be free of it (and a mesh on a ship stays right when the ship
 * turns).
 */
final class UnshadedRegion implements BlockAndTintGetter {
	private final RenderChunkRegion region;

	UnshadedRegion(RenderChunkRegion region) {
		this.region = region;
	}

	@Override
	public float getShade(Direction direction, boolean shade) {
		return 1.0f;
	}

	@Override
	public float getShade(float normalX, float normalY, float normalZ, boolean shade) {
		return 1.0f;
	}

	@Override
	public LevelLightEngine getLightEngine() {
		return region.getLightEngine();
	}

	@Override
	public int getBlockTint(BlockPos pos, ColorResolver resolver) {
		return region.getBlockTint(pos, resolver);
	}

	@Override
	public BlockEntity getBlockEntity(BlockPos pos) {
		return region.getBlockEntity(pos);
	}

	@Override
	public BlockState getBlockState(BlockPos pos) {
		return region.getBlockState(pos);
	}

	@Override
	public FluidState getFluidState(BlockPos pos) {
		return region.getFluidState(pos);
	}

	@Override
	public int getHeight() {
		return region.getHeight();
	}

	@Override
	public int getMinBuildHeight() {
		return region.getMinBuildHeight();
	}

	@Override
	public ModelData getModelData(BlockPos pos) {
		return region.getModelData(pos);
	}

	@Override
	public AuxiliaryLightManager getAuxLightManager(ChunkPos pos) {
		return region.getAuxLightManager(pos);
	}
}
