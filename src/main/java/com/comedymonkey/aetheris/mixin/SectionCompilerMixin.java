package com.comedymonkey.aetheris.mixin;

import java.util.List;
import java.util.function.Function;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import com.comedymonkey.aetheris.integration.LevititeLook;
import com.comedymonkey.aetheris.integration.MovingStructureFeed;
import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;

import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.block.BlockRenderDispatcher;
import net.minecraft.client.renderer.chunk.RenderChunkRegion;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.neoforged.neoforge.client.event.AddSectionGeometryEvent;
import net.neoforged.neoforge.client.model.data.ModelData;

/**
 * While the engine draws the terrain, the game builds its sections without any terrain geometry: the three calls that
 * produce it are skipped (docs/architecture/00-rendering-architecture.md, section 5.2). Everything else the game's
 * section compiler does still happens, because the rest of the game depends on it: block entities are still collected,
 * and the visibility graph is still built.
 * <p>
 * The calls are wrapped, not replaced, so other mods' hooks on this method keep working. The game rebuilds every
 * section when the engine switches on or off, so sections never stay in the wrong state.
 * <p>
 * Sable's plot sections (the blocks of its moving structures) are built this way only while the engine draws those
 * structures itself; otherwise their geometry is built as the game builds it, and Sable draws it
 * (integration.MovingStructureFeed.hollows; docs/phases/13-create-and-sub-levels.md).
 * <p>
 * With {@code -Daetheris.levititeLook=true} (off by default) Aeronautics' two levitite layers are built all the same,
 * the block's solid layer still left to the engine, so that Aeronautics draws its levitite look over the engine's picture
 * (integration.LevititeLook).
 */
@Mixin(SectionCompiler.class)
public abstract class SectionCompilerMixin {
	@WrapWithCondition(method = "compile(Lnet/minecraft/core/SectionPos;Lnet/minecraft/client/renderer/chunk/RenderChunkRegion;Lcom/mojang/blaze3d/vertex/VertexSorting;Lnet/minecraft/client/renderer/SectionBufferBuilderPack;Ljava/util/List;)Lnet/minecraft/client/renderer/chunk/SectionCompiler$Results;",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/block/BlockRenderDispatcher;renderBatched(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/BlockAndTintGetter;Lcom/mojang/blaze3d/vertex/PoseStack;Lcom/mojang/blaze3d/vertex/VertexConsumer;ZLnet/minecraft/util/RandomSource;Lnet/neoforged/neoforge/client/model/data/ModelData;Lnet/minecraft/client/renderer/RenderType;)V"))
	private boolean aetheris$blocks(BlockRenderDispatcher dispatcher, BlockState state, BlockPos pos, BlockAndTintGetter level, PoseStack pose,
		VertexConsumer consumer, boolean checkSides, RandomSource random, ModelData modelData, RenderType renderType, @Local(argsOnly = true) SectionPos section) {
		// (Aeronautics' two levitite layers are still built with -Daetheris.levititeLook, for Aeronautics to draw its look
		// over the engine's plain model: integration.LevititeLook)
		return !MovingStructureFeed.hollows(section.x(), section.z()) || LevititeLook.kept(renderType);
	}

	@WrapWithCondition(method = "compile(Lnet/minecraft/core/SectionPos;Lnet/minecraft/client/renderer/chunk/RenderChunkRegion;Lcom/mojang/blaze3d/vertex/VertexSorting;Lnet/minecraft/client/renderer/SectionBufferBuilderPack;Ljava/util/List;)Lnet/minecraft/client/renderer/chunk/SectionCompiler$Results;",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/block/BlockRenderDispatcher;renderLiquid(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/BlockAndTintGetter;Lcom/mojang/blaze3d/vertex/VertexConsumer;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/material/FluidState;)V"))
	private boolean aetheris$fluids(BlockRenderDispatcher dispatcher, BlockPos pos, BlockAndTintGetter level, VertexConsumer consumer,
		BlockState state, FluidState fluid, @Local(argsOnly = true) SectionPos section) {
		return !MovingStructureFeed.hollows(section.x(), section.z());
	}

	@WrapWithCondition(method = "compile(Lnet/minecraft/core/SectionPos;Lnet/minecraft/client/renderer/chunk/RenderChunkRegion;Lcom/mojang/blaze3d/vertex/VertexSorting;Lnet/minecraft/client/renderer/SectionBufferBuilderPack;Ljava/util/List;)Lnet/minecraft/client/renderer/chunk/SectionCompiler$Results;",
		at = @At(value = "INVOKE", target = "Lnet/neoforged/neoforge/client/ClientHooks;addAdditionalGeometry(Ljava/util/List;Ljava/util/function/Function;Lnet/minecraft/client/renderer/chunk/RenderChunkRegion;Lcom/mojang/blaze3d/vertex/PoseStack;)V"))
	private boolean aetheris$extraGeometry(List<AddSectionGeometryEvent.AdditionalSectionRenderer> renderers,
		Function<RenderType, VertexConsumer> buffers, RenderChunkRegion region, PoseStack pose, @Local(argsOnly = true) SectionPos section) {
		return !MovingStructureFeed.hollows(section.x(), section.z());
	}
}
