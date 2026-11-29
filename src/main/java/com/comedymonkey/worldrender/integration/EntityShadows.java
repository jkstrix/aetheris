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
 * Run before the engine's own passes, on the frames when the picture has to change, with the game's state restored
 * after: the view, the framebuffer that was bound and its viewport are put back as they were.
 */
final class EntityShadows {
	private static final Logger LOGGER = LoggerFactory.getLogger("WorldRender");
	/** The most entities drawn into the map in a frame; beyond it the rest, in the game's own order, are simply left out. */
	private static final int MOST = 256;
	private static boolean failed;
	/** How long drawing the entities' shadows takes on the CPU, smoothed, and how many entities the last frame drew. */
	static double millis;
	static int drawnLast;
	/** What the map's picture was drawn for (see draw), and how often it has been drawn again and how often left alone. */
	private static long drawnPicture, drawnView, drawnAt;
	static long redrawn, skipped;

	private EntityShadows() {}

	/**
	 * Whether entity shadows have been given up for the session. The map is then no longer drawn, so nothing may read it
	 * and the game's round patches must come back.
	 */
	static boolean failed() {
		return failed;
	}

	/**
	 * Whether an entity belongs in the map: within reach, visible, and somewhere the sky's light reaches at all. One deep
	 * in a cave or a mine casts no shadow the sun could make, and there are often more creatures under the ground than on it.
	 */
	private static boolean casts(Minecraft mc, Entity entity, double dx, double dz, double limit) {
		return dx * dx + dz * dz <= limit && !entity.isInvisible()
			&& mc.level.getBrightness(net.minecraft.world.level.LightLayer.SKY, entity.blockPosition().above()) > 0;
	}

	private static long turned(long hash, net.minecraft.core.Rotations pose) {
		return hash * 31 + Float.floatToIntBits(pose.getX()) + Float.floatToIntBits(pose.getY()) * 7L + Float.floatToIntBits(pose.getZ()) * 13L;
	}

	/**
	 * @param target where to draw, and the view to draw with (from camera-relative world position to the map)
	 * @param reach  how far from the camera, in blocks, an entity can be and still fall in the map
	 */
	static void draw(Minecraft mc, TerrainRenderer renderer, TerrainRenderer.EntityShadowTarget target, float reach, float partialTick, double cameraX,
		double cameraY, double cameraZ) {
		if (failed || mc.level == null)
			return;
		long began = System.nanoTime();
		// Is the picture in the map still right? It is when the map itself would show the same view (target.picture) and
		// every entity within reach is where and how it was. Then nothing is drawn: on most frames, for most entities,
		// nothing has moved, and drawing them all again every frame was the engine's largest cost on the CPU.
		double limit = (reach + 8.0) * (reach + 8.0);
		long now = target.picture();
		int casting = 0;
		for (Entity entity : mc.level.entitiesForRendering()) {
			double x = Mth.lerp(partialTick, entity.xOld, entity.getX()), y = Mth.lerp(partialTick, entity.yOld, entity.getY()),
				z = Mth.lerp(partialTick, entity.zOld, entity.getZ());
			double dx = x - cameraX, dz = z - cameraZ;
			if (!casts(mc, entity, dx, dz, limit))
				continue;
			casting++;
			now = now * 31 + entity.getId();
			now = now * 31 + Double.doubleToLongBits(x) * 3 + Double.doubleToLongBits(y) * 5 + Double.doubleToLongBits(z) * 7;
			now = now * 31 + Float.floatToIntBits(Mth.lerp(partialTick, entity.yRotO, entity.getYRot()));
			// what is not a creature (a Create contraption turning, a minecart, a boat) can change in ways not seen from
			// here: it is taken to change every tick
			if (!(entity instanceof net.minecraft.world.entity.LivingEntity))
				now = now * 31 + entity.tickCount;
			if (entity instanceof net.minecraft.world.entity.LivingEntity living) {
				now = now * 31 + Float.floatToIntBits(Mth.lerp(partialTick, living.yHeadRotO, living.yHeadRot)) + Float.floatToIntBits(living.getXRot()) * 13L
					+ living.getPose().ordinal() * 17L + living.hurtTime * 19L + living.deathTime * 23L;
				// limbs in motion, or an arm swinging: a different picture every frame
				if (living.walkAnimation.isMoving() || living.swinging || living.isUsingItem())
					now = now * 31 + began;
				// an armour stand moves only when someone poses it; any other creature may be moving some part of itself
				// that cannot be seen from here (a shulker's lid, a blaze's rods), and is taken to change every tick
				if (living instanceof net.minecraft.world.entity.decoration.ArmorStand stand)
					now = turned(turned(turned(turned(turned(turned(now, stand.getHeadPose()), stand.getBodyPose()), stand.getLeftArmPose()), stand.getRightArmPose()),
						stand.getLeftLegPose()), stand.getRightLegPose());
				else
					now = now * 31 + living.tickCount;
			}
		}
		// With nothing in reach to cast a shadow the map is empty, and the renderer is told so: it then reads no map, where
		// it used to read an empty one for every sunlit pixel near the camera. The map is emptied once, if the last picture
		// had something in it, and after that left alone: its view changes with every tick of the sun, and it used to be
		// emptied again for each.
		if (casting == 0) {
			renderer.noEntityShadows();
			drawnPicture = now;
			drawnView = target.picture();
			drawnLast = 0;
			skipped++;
			millis += ((System.nanoTime() - began) / 1.0e6 - millis) * 0.05;
			return;
		}
		// And when something has moved, the picture is still not drawn more often than about eighty times a second: at a
		// few hundred frames a second a shadow that is one or two frames behind the creature casting it cannot be told
		// from one that is not, and drawing it every frame cost most of a millisecond. (By the clock, so a recording made
		// slowly, frame by frame, draws it for every frame.) Not when the map's own view has changed: then the old picture
		// is of the wrong place.
		boolean sameView = target.picture() == drawnView;
		if (now == drawnPicture || sameView && began - drawnAt < 12_000_000L) {
			skipped++;
			millis += ((System.nanoTime() - began) / 1.0e6 - millis) * 0.05;
			return;
		}
		drawnPicture = now;
		drawnView = target.picture();
		drawnAt = began;
		redrawn++;
		renderer.clearEntityShadows();
		EntityRenderDispatcher dispatcher = mc.getEntityRenderDispatcher();
		MultiBufferSource.BufferSource buffers = mc.renderBuffers().bufferSource();
		// anything the game has waiting to be drawn belongs in its own picture, not in the shadow map
		buffers.endBatch();
		// where the game was drawing, to be put back exactly: usually its main target, but another mod may have its own bound
		int boundBefore = GlStateManager.getBoundFramebuffer(), viewX = GlStateManager.Viewport.x(), viewY = GlStateManager.Viewport.y(),
			viewWidth = GlStateManager.Viewport.width(), viewHeight = GlStateManager.Viewport.height();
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
			int drawn = 0;
			for (Entity entity : mc.level.entitiesForRendering()) {
				double x = Mth.lerp(partialTick, entity.xOld, entity.getX()) - cameraX, y = Mth.lerp(partialTick, entity.yOld, entity.getY()) - cameraY,
					z = Mth.lerp(partialTick, entity.zOld, entity.getZ()) - cameraZ;
				if (!casts(mc, entity, x, z, limit))
					continue;
				dispatcher.render(entity, x, y, z, Mth.lerp(partialTick, entity.yRotO, entity.getYRot()), partialTick, pose, buffers,
					dispatcher.getPackedLightCoords(entity, partialTick));
				if (++drawn >= MOST)
					break;
			}
			buffers.endBatch();
			drawnLast = drawn;
			renderer.entityShadowsDrawn(drawn);
		} catch (RuntimeException e) {
			// some mod's entity cannot be drawn this way: entity shadows are given up for the session, not the frame
			failed = true;
			drawnPicture = 0;
			LOGGER.warn("Entity shadows are off for this session: an entity could not be drawn into the shadow map", e);
		} finally {
			dispatcher.setRenderShadow(true);
			view.popMatrix();
			RenderSystem.applyModelViewMatrix();
			RenderSystem.restoreProjectionMatrix();
			GlStateManager._glBindFramebuffer(GlConst.GL_FRAMEBUFFER, boundBefore);
			RenderSystem.viewport(viewX, viewY, viewWidth, viewHeight);
		}
		millis += ((System.nanoTime() - began) / 1.0e6 - millis) * 0.05;
	}
}
