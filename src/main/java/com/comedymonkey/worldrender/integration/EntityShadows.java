package com.comedymonkey.worldrender.integration;

import org.joml.Matrix4f;
import org.joml.Matrix4fStack;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.comedymonkey.worldrender.terrain.TerrainRenderer;
import com.mojang.blaze3d.platform.GlConst;
import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexSorting;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;

/**
 * Draws the entities round the camera as the sun sees them, into the engine's entity shadow map, so that they cast
 * shadows of their true shapes.
 * <p>
 * The game's own entity renderers and shaders do the drawing, exactly as they draw entities for the screen; only the
 * view and the place drawn into are different. That works because the game's entity render types draw into whatever
 * framebuffer is bound (their output state, RenderStateShard.MAIN_TARGET, binds nothing). Nothing of the game's is
 * replaced or patched, so any mod's entity that draws through the game's entity renderers is included. Colour goes
 * nowhere: the map has only depth.
 * <p>
 * Run before the engine's own passes each frame, with the game's state restored after: the view, the framebuffer and
 * its viewport are put back as they were.
 */
final class EntityShadows {
	private static final Logger LOGGER = LoggerFactory.getLogger("WorldRender");
	/** The most entities drawn into the map in a frame; beyond it the farthest loaded are simply left out. */
	private static final int MOST = 256;
	private static boolean failed;

	private EntityShadows() {}

	/**
	 * @param target where to draw, and the view to draw with (from camera-relative world position to the map)
	 * @param reach  how far from the camera, in blocks, an entity can be and still fall in the map
	 */
	static void draw(Minecraft mc, TerrainRenderer.EntityShadowTarget target, float reach, float partialTick, double cameraX, double cameraY,
		double cameraZ) {
		if (failed || mc.level == null)
			return;
		EntityRenderDispatcher dispatcher = mc.getEntityRenderDispatcher();
		MultiBufferSource.BufferSource buffers = mc.renderBuffers().bufferSource();
		// anything the game has waiting to be drawn belongs in its own picture, not in the shadow map
		buffers.endBatch();
		RenderSystem.backupProjectionMatrix();
		Matrix4fStack view = RenderSystem.getModelViewStack();
		view.pushMatrix();
		try {
			// the map's view does all the work; positions arrive relative to the camera, as the map's view expects
			RenderSystem.setProjectionMatrix(new Matrix4f(target.matrix()), VertexSorting.ORTHOGRAPHIC_Z);
			view.identity();
			RenderSystem.applyModelViewMatrix();
			GlStateManager._glBindFramebuffer(GlConst.GL_FRAMEBUFFER, (int) target.framebuffer());
			RenderSystem.viewport(0, 0, target.size(), target.size());
			// the round patch the game draws under an entity is not part of its shape
			dispatcher.setRenderShadow(false);
			PoseStack pose = new PoseStack();
			double limit = (reach + 8.0) * (reach + 8.0);
			int drawn = 0;
			for (Entity entity : mc.level.entitiesForRendering()) {
				double x = Mth.lerp(partialTick, entity.xOld, entity.getX()) - cameraX, y = Mth.lerp(partialTick, entity.yOld, entity.getY()) - cameraY,
					z = Mth.lerp(partialTick, entity.zOld, entity.getZ()) - cameraZ;
				if (x * x + z * z > limit || entity.isInvisible())
					continue;
				dispatcher.render(entity, x, y, z, Mth.lerp(partialTick, entity.yRotO, entity.getYRot()), partialTick, pose, buffers,
					dispatcher.getPackedLightCoords(entity, partialTick));
				if (++drawn >= MOST)
					break;
			}
			buffers.endBatch();
		} catch (RuntimeException e) {
			// some mod's entity cannot be drawn this way: entity shadows are given up for the session, not the frame
			failed = true;
			LOGGER.warn("Entity shadows are off for this session: an entity could not be drawn into the shadow map", e);
		} finally {
			dispatcher.setRenderShadow(true);
			view.popMatrix();
			RenderSystem.applyModelViewMatrix();
			RenderSystem.restoreProjectionMatrix();
			mc.getMainRenderTarget().bindWrite(true);
		}
	}
}
