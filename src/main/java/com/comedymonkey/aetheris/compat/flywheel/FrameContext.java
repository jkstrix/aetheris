package com.comedymonkey.aetheris.compat.flywheel;

import org.joml.Matrix4f;
import org.joml.Matrix4fc;

import dev.engine_room.flywheel.api.backend.RenderContext;
import net.minecraft.client.Camera;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.RenderBuffers;

/**
 * The frame as Flywheel's uniforms are written from it (Flywheel's RenderContext): the same level renderer, world,
 * camera, matrices and partial tick that Flywheel's own context for this frame holds (Flywheel makes its own at the start
 * of the game's drawing of the world, from the same objects), taken where the engine draws its solid terrain, which is
 * where the engine's backend draws Flywheel's instances into the G-buffer.
 */
record FrameContext(LevelRenderer renderer, ClientLevel level, RenderBuffers buffers, Matrix4fc modelView, Matrix4fc projection, Matrix4fc viewProjection,
	Camera camera, float partialTick) implements RenderContext {
	static FrameContext of(LevelRenderer renderer, ClientLevel level, RenderBuffers buffers, Matrix4fc modelView, Matrix4fc projection, Camera camera,
		float partialTick) {
		// (copied: the game reuses its matrices from frame to frame)
		Matrix4f view = new Matrix4f(modelView), lens = new Matrix4f(projection);
		return new FrameContext(renderer, level, buffers, view, lens, new Matrix4f(lens).mul(view), camera, partialTick);
	}
}
