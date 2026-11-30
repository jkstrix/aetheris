package com.comedymonkey.aetheris.integration;

import java.util.IdentityHashMap;
import java.util.Map;

import com.comedymonkey.aetheris.terrain.TerrainRenderer;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexFormat;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;

/**
 * The entities' shapes, for the ray tracer (terrain.SunTracer.setEntities): with rays, a creature casts its shadow by
 * being in what the rays are sent through, from the sun, the moon and every lamp alike; and with traced reflections it
 * is seen in water, glass and polished blocks, by how each of its quads looks (ShapeWriter: the colour of the part of its
 * texture each shows, the light it is drawn in). The player is among them, in the first person too: the game leaves the
 * one it looks out of undrawn (LevelRenderer leaves the camera's entity out), but its renderer draws it whole when asked,
 * so a player looking down into a pool sees themselves, as their shadow already fell.
 * <p>
 * Nothing is drawn. Each entity in reach is put through the game's own entity renderers with a buffer source that
 * only writes down where the corners of its quads are and how they look, so the shape is the one the game draws,
 * whatever mod the entity is from; and no framebuffer is bound, which is what went wrong with drawing entities into a
 * shadow map while another mod (Veil) sends entity drawing to buffers of its own (the owner saw creatures many blocks
 * away drawn on the screen as dark shapes in mid air, and none of them casting a shadow).
 * <p>
 * The shapes are kept relative to where the camera was when they were taken, and taken again only when something in
 * reach has moved or changed its pose.
 */
final class EntityCapture {
	/** No more quads than this are kept: about four hundred creatures' worth. */
	private static final int MOST_QUADS = 60_000;
	private static final int QUAD_BYTES = ShapeWriter.QUAD_BYTES;

	private static final ShapeWriter WRITER = new ShapeWriter(MOST_QUADS);
	private static long taken = Long.MIN_VALUE;
	private static boolean failed;

	/** Which render types draw what is kept: decided once for each, by its kind and name. */
	private static final Map<RenderType, Boolean> KEPT = new IdentityHashMap<>();

	/**
	 * Quads are kept, except what is not a thing or lies on one and adds nothing to its shape (ShapeKinds.castsShadow):
	 * text above all. The name the game writes over an entity (another player, a named creature looked at, an armour
	 * stand whose name is shown) is drawn as quads too, its letters and the dark plate behind them, and kept it cast a
	 * floating rectangle of shadow over the entity's head. The game's text kinds are named "text..." (the plate behind a
	 * name among them), and NeoForge's, which take the place of the game's letters, "neoforge_text...". So are the glint of
	 * an enchantment (drawn over an item's own quads, it wrote every corner twice), glowing eyes (the head drawn again) and
	 * a charged creeper's swirl. Lines (a fishing line) and strips (a lead) are not quads, and none of them is kept.
	 */
	private static final MultiBufferSource SOURCE = type -> kept(type) ? WRITER.lane(type, TextureLooks.textureOf(type)) : ShapeWriter.NOTHING;

	private static boolean kept(RenderType type) {
		Boolean known = KEPT.get(type);
		if (known == null) {
			known = type.mode() == VertexFormat.Mode.QUADS && ShapeKinds.castsShadow(type.name);
			// (a mod that makes a render type each time it draws would fill this without end)
			if (KEPT.size() >= 4096)
				KEPT.clear();
			KEPT.put(type, known);
		}
		return known;
	}

	private EntityCapture() {}

	/** Forgets what was taken, so that the next call takes everything afresh (a new tracer has nothing). */
	static void forget() {
		taken = Long.MIN_VALUE;
	}

	/** What this frame's entities are measured by: the camera, how far through the tick it is, the reach squared. */
	private static boolean framed;
	private static float framePartialTick;
	private static double frameX, frameY, frameZ, frameLimit;

	/** This frame's entities are given by this measure (set as they are given, by {@link #update}). */
	static void frame(float partialTick, double cameraX, double cameraY, double cameraZ, double limit) {
		framed = true;
		framePartialTick = partialTick;
		frameX = cameraX;
		frameY = cameraY;
		frameZ = cameraZ;
		frameLimit = limit;
	}

	/** No entities are given this frame (rays off, or the capture has failed). */
	static void noFrame() {
		framed = false;
	}

	/**
	 * Whether this entity's shape is with the tracer this frame, by the very test that put it there. The game's round
	 * shadow is left out for exactly these and no others: measured any other way (it was once the entity's place at the
	 * last tick against the camera now), an entity crossing the edge of the reach could go a frame with neither shadow,
	 * or with both.
	 */
	static boolean givenThisFrame(Entity entity) {
		return framed && given(entity, framePartialTick, frameX, frameY, frameZ, frameLimit);
	}

	/**
	 * Gives the tracer the shapes of the entities within {@code reach} blocks of the camera, and how they look, if they
	 * have changed since they were last given.
	 *
	 * @param castShadows whether they stop the light (entity shadows on); if not, they are given only to be seen in
	 *                    mirrors (traced reflections on)
	 */
	static void update(Minecraft mc, TerrainRenderer renderer, float reach, float partialTick, double cameraX, double cameraY, double cameraZ, boolean castShadows) {
		noFrame();
		if (failed || mc.level == null || renderer.sunTracer() == null)
			return;
		double limit = (double) reach * reach;
		frame(partialTick, cameraX, cameraY, cameraZ, limit);
		// (whether they cast shadows is worked into the mark: switching it gives them anew)
		long now = castShadows ? 17 : 19;
		for (Entity entity : mc.level.entitiesForRendering())
			if (given(entity, partialTick, cameraX, cameraY, cameraZ, limit))
				now = mark(now, entity, partialTick);
		if (now == taken)
			return;
		taken = now;
		WRITER.begin(TextureLooks.SOURCE);
		EntityRenderDispatcher dispatcher = mc.getEntityRenderDispatcher();
		PoseStack pose = new PoseStack();
		int quads;
		try {
			// the round patch the game draws under an entity is not part of its shape
			dispatcher.setRenderShadow(false);
			for (Entity entity : mc.level.entitiesForRendering()) {
				if (!given(entity, partialTick, cameraX, cameraY, cameraZ, limit))
					continue;
				WRITER.thing();
				double x = Mth.lerp(partialTick, entity.xOld, entity.getX()) - cameraX, y = Mth.lerp(partialTick, entity.yOld, entity.getY()) - cameraY,
					z = Mth.lerp(partialTick, entity.zOld, entity.getZ()) - cameraZ;
				dispatcher.render(entity, x, y, z, Mth.lerp(partialTick, entity.yRotO, entity.getYRot()), partialTick, pose, SOURCE,
					dispatcher.getPackedLightCoords(entity, partialTick));
			}
			// (whole quads only: a shape cut off at the limit loses its last corners)
			quads = WRITER.finish();
		} catch (RuntimeException e) {
			// some mod's entity cannot be put through this way: entities cast no traced shadow for the session
			failed = true;
			quads = 0;
			org.slf4j.LoggerFactory.getLogger("Aetheris").warn("An entity could not be given to the ray tracer; entities cast no traced shadows this session", e);
		} finally {
			dispatcher.setRenderShadow(true);
		}
		// (a texture not yet read back: taken again the next frame, when it may be)
		if (WRITER.unknown())
			taken = Long.MIN_VALUE;
		renderer.sunTracer().setEntities(WRITER.corners(), WRITER.looks(), quads, castShadows, cameraX, cameraY, cameraZ);
	}

	/**
	 * Whether an entity's shape is given to the tracer: it is not invisible nor a spectator, and where it is drawn this frame is within
	 * {@code limit} (the reach, squared) of the camera, every way alike.
	 */
	static boolean given(Entity entity, float partialTick, double cameraX, double cameraY, double cameraZ, double limit) {
		double dx = Mth.lerp(partialTick, entity.xOld, entity.getX()) - cameraX, dy = Mth.lerp(partialTick, entity.yOld, entity.getY()) - cameraY,
			dz = Mth.lerp(partialTick, entity.zOld, entity.getZ()) - cameraZ;
		// (nor a player watching as a spectator, whom the game draws to other spectators as a floating head)
		return !(dx * dx + dy * dy + dz * dz > limit) && !entity.isInvisible() && !entity.isSpectator();
	}

	/**
	 * {@code mark} with what of an entity says its shape may have changed worked into it: the entities' shapes are taken
	 * again only when the mark of all of them is not what it was.
	 */
	static long mark(long mark, Entity entity, float partialTick) {
		double x = Mth.lerp(partialTick, entity.xOld, entity.getX()), y = Mth.lerp(partialTick, entity.yOld, entity.getY()),
			z = Mth.lerp(partialTick, entity.zOld, entity.getZ());
		long now = mark * 31 + entity.getId();
		now = now * 31 + Double.doubleToLongBits(x) * 3 + Double.doubleToLongBits(y) * 5 + Double.doubleToLongBits(z) * 7;
		now = now * 31 + Float.floatToIntBits(Mth.lerp(partialTick, entity.yRotO, entity.getYRot()));
		// (anything may be moving some part of itself that cannot be seen from here: it is taken to change every tick,
		// and every frame while its limbs are in motion)
		now = now * 31 + entity.tickCount;
		if (entity instanceof net.minecraft.world.entity.LivingEntity living) {
			now = now * 31 + Float.floatToIntBits(Mth.lerp(partialTick, living.yHeadRotO, living.yHeadRot)) + Float.floatToIntBits(living.getXRot()) * 13L;
			if (living.walkAnimation.isMoving() || living.swinging || living.isUsingItem())
				now = now * 31 + Float.floatToIntBits(partialTick);
		}
		return now;
	}
}
