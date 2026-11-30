package com.comedymonkey.aetheris.integration;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.Map;

import com.comedymonkey.aetheris.terrain.TerrainRenderer;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;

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
 * The shapes are kept relative to a fixed point near the camera, which moves only when the camera crosses into another
 * 64-block cell (as the block entities' are), and taken again only when something in reach has moved or changed (its
 * mark, {@link #mark}), or a texture not known when they were taken has become known. Taken again, an entity whose mark
 * has not changed is not drawn again but copied from the capture before (ReusedShapes), so that what a capture costs goes
 * with the entities that changed, not with all of them in reach (docs/phases/15-cost-of-entities-in-the-ray-scene.md).
 */
final class EntityCapture {
	/** No more quads than this are kept: about four hundred creatures' worth. */
	private static final int MOST_QUADS = 60_000;
	private static final int QUAD_BYTES = ShapeWriter.QUAD_BYTES;
	/** The cell the shapes are kept relative to, in blocks. */
	private static final double ANCHOR = 64;
	/** Every equipment slot, once (the game's values() makes a new array each time). */
	private static final EquipmentSlot[] SLOTS = EquipmentSlot.values();

	private static final ShapeWriter WRITER = new ShapeWriter(MOST_QUADS, true);
	private static final ReusedShapes REUSED = new ReusedShapes(WRITER);
	private static long taken = Long.MIN_VALUE;
	private static boolean failed;
	/** What the tracer was last given: whether anything since this was forgotten, whether they cast shadows, and where they were kept relative to. */
	private static boolean handed, handedCastShadows;
	private static double handedX, handedY, handedZ;
	/** Where the last capture's shapes were kept relative to. */
	private static double takenX = Double.NaN, takenY = Double.NaN, takenZ = Double.NaN;
	/** This frame's entities in reach, in the order the game lists them, and each one's mark. */
	private static final ArrayList<Entity> IN_REACH = new ArrayList<>();
	private static long[] marks = new long[64];

	/** Counted since the engine's report last asked (describe): frames, captures, entities in reach, drawn, tried, copied, given to the tracer. */
	private static long countedFrames, countedCaptures, countedInReach, countedDrawn, countedTried, countedCopied, countedHanded;

	/** What each render type is written into: its lane in the writer, or nothing (decided once for each, by its kind and name). */
	private static final Map<RenderType, VertexConsumer> LANES = new IdentityHashMap<>();

	/**
	 * Quads are kept, except what is not a thing or lies on one and adds nothing to its shape (ShapeKinds.castsShadow):
	 * text above all. The name the game writes over an entity (another player, a named creature looked at, an armour
	 * stand whose name is shown) is drawn as quads too, its letters and the dark plate behind them, and kept it cast a
	 * floating rectangle of shadow over the entity's head. The game's text kinds are named "text..." (the plate behind a
	 * name among them), and NeoForge's, which take the place of the game's letters, "neoforge_text...". So are the glint of
	 * an enchantment (drawn over an item's own quads, it wrote every corner twice), glowing eyes (the head drawn again) and
	 * a charged creeper's swirl. Lines (a fishing line) and strips (a lead) are not quads, and none of them is kept.
	 */
	private static final MultiBufferSource SOURCE = EntityCapture::laneOf;

	private static VertexConsumer laneOf(RenderType type) {
		VertexConsumer lane = LANES.get(type);
		if (lane == null) {
			boolean kept = type.mode() == VertexFormat.Mode.QUADS && ShapeKinds.castsShadow(type.name);
			lane = kept ? WRITER.lane(type, TextureLooks.textureOf(type)) : ShapeWriter.NOTHING;
			// (a mod that makes a render type each time it draws would fill this without end)
			if (LANES.size() >= 4096)
				LANES.clear();
			LANES.put(type, lane);
		}
		return lane;
	}

	private EntityCapture() {}

	/** Forgets what was taken, so that the next call takes everything afresh (a new tracer has nothing). */
	static void forget() {
		taken = Long.MIN_VALUE;
		handed = false;
		REUSED.forget();
		IN_REACH.clear();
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
		double anchorX = Math.floor(cameraX / ANCHOR) * ANCHOR, anchorY = Math.floor(cameraY / ANCHOR) * ANCHOR, anchorZ = Math.floor(cameraZ / ANCHOR) * ANCHOR;
		// (whether they cast shadows, where they are kept relative to and the textures' generation are worked into the
		// mark: a change in any is a capture)
		long now = castShadows ? 17 : 19;
		now = now * 31 + Double.doubleToLongBits(anchorX) * 3 + Double.doubleToLongBits(anchorY) * 5 + Double.doubleToLongBits(anchorZ) * 7;
		now = now * 31 + TextureLooks.generation();
		IN_REACH.clear();
		for (Entity entity : mc.level.entitiesForRendering())
			if (given(entity, partialTick, cameraX, cameraY, cameraZ, limit)) {
				if (IN_REACH.size() == marks.length)
					marks = java.util.Arrays.copyOf(marks, marks.length * 2);
				long mark = mark(17, entity, partialTick);
				marks[IN_REACH.size()] = mark;
				IN_REACH.add(entity);
				now = now * 31 + mark;
			}
		countedFrames++;
		countedInReach += IN_REACH.size();
		// (a texture not known when they were last taken, and known now, makes them come out otherwise: taken again)
		if (now == taken && !WRITER.texturesNowKnown(TextureLooks.SOURCE))
			return;
		countedCaptures++;
		taken = now;
		// (kept relative to another place: nothing of the last capture is where it was)
		if (anchorX != takenX || anchorY != takenY || anchorZ != takenZ)
			REUSED.forget();
		takenX = anchorX;
		takenY = anchorY;
		takenZ = anchorZ;
		WRITER.begin(TextureLooks.SOURCE);
		REUSED.begin(mc.level.getGameTime(), TextureLooks.generation());
		EntityRenderDispatcher dispatcher = mc.getEntityRenderDispatcher();
		PoseStack pose = new PoseStack();
		int quads;
		try {
			// the round patch the game draws under an entity is not part of its shape
			dispatcher.setRenderShadow(false);
			for (int i = 0; i < IN_REACH.size(); i++) {
				Entity entity = IN_REACH.get(i);
				if (REUSED.reuse(entity, marks[i]))
					continue;
				double x = Mth.lerp(partialTick, entity.xOld, entity.getX()) - anchorX, y = Mth.lerp(partialTick, entity.yOld, entity.getY()) - anchorY,
					z = Mth.lerp(partialTick, entity.zOld, entity.getZ()) - anchorZ;
				dispatcher.render(entity, x, y, z, Mth.lerp(partialTick, entity.yRotO, entity.getYRot()), partialTick, pose, SOURCE,
					dispatcher.getPackedLightCoords(entity, partialTick));
				REUSED.drawn();
			}
			// (whole quads only: a shape cut off at the limit loses its last corners)
			quads = WRITER.finish();
			REUSED.finish();
			countedDrawn += REUSED.drawnCount();
			countedTried += REUSED.triedCount();
			countedCopied += REUSED.copiedCount();
		} catch (RuntimeException e) {
			// some mod's entity cannot be put through this way: entities cast no traced shadow for the session
			failed = true;
			quads = 0;
			REUSED.forget();
			org.slf4j.LoggerFactory.getLogger("Aetheris").warn("An entity could not be given to the ray tracer; entities cast no traced shadows this session", e);
		} finally {
			dispatcher.setRenderShadow(true);
		}
		// What is the same as the tracer has, in the same place and casting shadows as it was, is not given again: the
		// tracer builds its structure again each time it is given them.
		if (handed && !failed && castShadows == handedCastShadows && anchorX == handedX && anchorY == handedY && anchorZ == handedZ && WRITER.sameAsLast())
			return;
		handed = true;
		countedHanded++;
		handedCastShadows = castShadows;
		handedX = anchorX;
		handedY = anchorY;
		handedZ = anchorZ;
		renderer.sunTracer().setEntities(WRITER.corners(), WRITER.looks(), quads, castShadows, anchorX, anchorY, anchorZ);
	}

	/**
	 * For the engine's report: a frame's entities in reach, captures, and entities drawn, tried and copied, on average
	 * over the frames since it last asked (counted only while the capture runs), and how often the tracer was given them.
	 */
	static String describe() {
		long frames = Math.max(countedFrames, 1);
		String line = String.format(java.util.Locale.ROOT,
			"entities for the rays, a frame on average over %d frames: %.1f in reach; %.2f captures; %.2f drawn, %.2f tried, %.2f copied; given to the tracer %.2f times",
			countedFrames, countedInReach / (double) frames, countedCaptures / (double) frames, countedDrawn / (double) frames, countedTried / (double) frames,
			countedCopied / (double) frames, countedHanded / (double) frames);
		countedFrames = countedCaptures = countedInReach = countedDrawn = countedTried = countedCopied = countedHanded = 0;
		return line;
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
	 * {@code mark} with what of an entity says its shape, or how it looks, may have changed worked into it: an entity is
	 * drawn again only when its mark is not what it was (ReusedShapes), and the entities' shapes are taken again only when
	 * the mark of all of them is not what it was.
	 * <p>
	 * Where it is drawn, which way it faces, its tick (anything may move some part of itself that cannot be seen from here
	 * with each tick), and every frame while its limbs are in motion. Besides, what changes in a frame that is not a tick,
	 * as the game applies what arrives from the server whenever it arrives: its synched data (EntityDataChanges: its pose,
	 * a sheep's wool and colour, a villager's profession, a horse's markings, the item an item entity is), the way its body
	 * faces, its being hurt or dying, what it holds and wears (each stack by identity: the game puts in a new stack when one
	 * changes), and a player's skin.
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
		if (entity.getEntityData() instanceof EntityDataChanges changes)
			now = now * 31 + changes.aetheris$changes();
		if (entity instanceof LivingEntity living) {
			now = now * 31 + Float.floatToIntBits(Mth.lerp(partialTick, living.yHeadRotO, living.yHeadRot)) + Float.floatToIntBits(living.getXRot()) * 13L;
			if (living.walkAnimation.isMoving() || living.swinging || living.isUsingItem())
				now = now * 31 + Float.floatToIntBits(partialTick);
			now = now * 31 + Float.floatToIntBits(Mth.rotLerp(partialTick, living.yBodyRotO, living.yBodyRot));
			now = now * 31 + living.hurtTime * 41 + living.deathTime;
			for (EquipmentSlot slot : SLOTS)
				now = now * 31 + System.identityHashCode(living.getItemBySlot(slot));
			if (living instanceof AbstractClientPlayer player)
				now = now * 31 + player.getSkin().hashCode();
		}
		return now;
	}
}
