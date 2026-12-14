package com.comedymonkey.aetheris.integration;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;

import com.comedymonkey.aetheris.terrain.SunTracer;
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
 * mark, {@link #mark}), or a texture not known when they were taken has become known. Taken again, an entity within
 * {@link #NEAR} blocks (and always the player, what it looks out of, what it rides and its fishing hook) is drawn as the
 * game would draw it, or copied from the capture before where its mark has not changed. One farther off is drawn once a
 * tick (beyond {@link #FAR}, once in {@link #FAR_EVERY_TICKS}), the draws spread over the frames; between them its last
 * quads are moved as far as it has gone and turned as far as its body has turned; and it is drawn at once when it looks
 * otherwise ({@link #changes}) (ReusedShapes; docs/phases/15-cost-of-entities-in-the-ray-scene.md). Every entity in reach
 * is still given, as mirrored rays reach anything within 256 blocks: only how often the far ones are drawn is less.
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
	/** The renderers that threw here: what they draw is left out, and the rest still given (review INT-3). */
	private static final LeftOutRenderers LEFT_OUT = new LeftOutRenderers("entity");
	private static boolean failed, fullLogged;
	private static final Set<Entity> LAST_TRACED = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
	private static Set<Entity> tracedThisFrame = LAST_TRACED;
	/**
	 * Within this many blocks of the camera an entity is drawn every frame, as the game would draw it (or copied where it
	 * cannot have changed); beyond it, drawn once a tick and moved between (ReusedShapes.reuseMoved). Not a setting: it is
	 * meant not to be seen. What is examined closely, a creature's shadow on the ground beside you or its reflection in the
	 * pool you stand at, is within a couple of dozen blocks. At 32 blocks a block is about 48 pixels across at 3840 by 2160
	 * (a 70 degree field of view), and a walking cow's leg swings at most about a third of a block in a tick: at the edge of
	 * this the most a limb can be behind is some 15 pixels at the leg's tip in a shadow, mostly far less, and it keeps the
	 * game's own twenty poses a second while its body glides and turns every frame. At 100 blocks a creature is a few pixels
	 * in a reflection. (The open item's suggestion was 24 to 32; the larger is taken.)
	 */
	static final double NEAR = 32;
	/** Beyond this many blocks an entity is drawn once in {@link #FAR_EVERY_TICKS} ticks, not every tick: a speck of shadow, a few pixels of reflection. */
	static final double FAR = 96;
	static final int FAR_EVERY_TICKS = 4;
	/**
	 * A system property that, set to true, draws every entity in reach as a near one (every frame, as before this): for
	 * comparing the two on the card (the dev remote's "prop aetheris.entitiesEveryFrame true").
	 */
	static final String EVERY_FRAME_PROPERTY = "aetheris.entitiesEveryFrame";
	/**
	 * How long a capture may spend drawing near entities through the game's renderers, in nanoseconds; 0 for no bound.
	 * Within {@link #NEAR} every creature whose limbs move is drawn every frame, however many there are: about 16
	 * microseconds each, so some 1.6 ms of the frame with a hundred animals in a pen, a farm or a crowd round the player
	 * (review INT-5). With a bound, once the near draws of a capture have taken it, the near entities after (the farther,
	 * as they are taken nearest first) are not drawn but moved rigidly, as far ones are (ReusedShapes.reuseOverBudget):
	 * they glide and turn with their bodies and keep the pose of their last drawing, for at most {@link #NEAR_STALE_TICKS}
	 * ticks, and are drawn whatever the bound once that is up, or the moment they look otherwise. The player, what it looks
	 * out of, what it rides and its fishing hook are always drawn, and with {@link #EVERY_FRAME_PROPERTY} every entity is.
	 * Stale limbs on some near creatures' shadows and reflections when it bites, so a picture change, and off by default:
	 * {@code -Daetheris.nearEntityBudget=500} bounds it to half a millisecond (the number is in microseconds); unset or 0,
	 * every near entity is drawn as before. Read once.
	 */
	static final long NEAR_BUDGET_NANOS = Math.max(0, Long.getLong("aetheris.nearEntityBudget", 0)) * 1000;
	/** How many ticks old a near entity's pose may be while it is moved for being past the near draws' bound (NEAR_BUDGET_NANOS). */
	static final int NEAR_STALE_TICKS = 1;
	/**
	 * {@link #EVERY_FRAME_PROPERTY} as it was read at the start of this frame's capture: read once a frame (so that the dev
	 * remote can still switch it in a running game) and tested as a field wherever it is wanted after.
	 */
	private static boolean everyFrame;
	/**
	 * For each of this frame's entities in reach (Taken.inReach, in the order the game lists them): its mark, its changes,
	 * where it is, which way it faces, how often it is drawn (0: every frame).
	 */
	private static long[] marks = new long[64], changes = new long[64];
	private static double[] xs = new double[64], ys = new double[64], zs = new double[64];
	private static float[] yaws = new float[64];
	private static int[] everyTicks = new int[64];
	/** For each, whether it is the player, what it looks out of, what it rides or rides with, or its fishing hook: always drawn as near. */
	private static boolean[] owns = new boolean[64];
	/** The game's tick last seen, the frames in it so far, and the frames a tick on average. */
	private static long lastTick = Long.MIN_VALUE;
	private static int framesThisTick;
	private static double framesPerTick = 3;

	/** Counted since the engine's report last asked (describe): frames, captures, entities in reach and near, drawn, tried, copied, moved, given to the tracer. */
	private static long countedFrames, countedCaptures, countedInReach, countedNear, countedDrawn, countedTried, countedCopied, countedMoved, countedHanded;
	/** Counted likewise: near entities taken past the near draws' bound (NEAR_BUDGET_NANOS). */
	private static long countedPastBudget;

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

	/**
	 * What was taken for one tracer: the mark of everything in reach when the shapes were last taken, and what the tracer
	 * was last given; the shapes kept to be copied from one capture to the next; and this frame's entities in reach. Made
	 * anew with each tracer, which {@link #update} notices by identity (as SignTexts notices a new renderer), and when what
	 * was taken is let go of ({@link #forget}): one object replaced, in place of fields forgotten one by one (review
	 * TD18). The writer and its lanes are not in it: they are the session's, made with the first tracer (review INT-10),
	 * and what the writer keeps of the last capture is read only through the shapes kept here.
	 */
	private static final class Taken {
		/** The tracer it was taken for, held weakly: one closed with its engine is not kept reachable by this. */
		final WeakReference<SunTracer> tracer;
		final ReusedShapes reused = new ReusedShapes(WRITER);
		final ArrayList<Entity> inReach = new ArrayList<>();
		/** The mark of everything in reach when the shapes were last taken; Long.MIN_VALUE for none taken. */
		long mark = Long.MIN_VALUE;
		/** What the tracer was last given: whether anything, whether they cast shadows, and where they were kept relative to. */
		boolean handed, handedCastShadows;
		double handedX, handedY, handedZ;

		Taken(SunTracer tracer) {
			this.tracer = new WeakReference<>(tracer);
		}
	}

	/**
	 * Nothing taken, for no tracer: what there is between a capture's being let go of and its next tracer. It is never
	 * written to: the capture replaces it with one for its tracer before it takes anything, and while there is no tracer
	 * takes nothing. (So letting go, which the frame does every frame while the rays want nothing of the capture, makes
	 * nothing new.)
	 */
	private static final Taken NOTHING = new Taken(null);
	private static Taken taken = NOTHING;

	private EntityCapture() {}

	/**
	 * Lets go of what was taken, so that the next call takes everything afresh: when the rays want the entities no more,
	 * and when the world is left (review INT-10: the entities kept to be copied belong to it).
	 */
	static void forget() {
		taken = NOTHING;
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

	/** Tests only: say which entities the tracer holds this frame (as after a capture). */
	static void tracedForTest(Entity... entities) {
		LAST_TRACED.clear();
		for (Entity entity : entities)
			LAST_TRACED.add(entity);
		tracedThisFrame = LAST_TRACED;
	}

	/**
	 * Whether this entity's shape is with the tracer this frame, by the very test that put it there. The game's round
	 * shadow is left out for exactly these and no others: measured any other way (it was once the entity's place at the
	 * last tick against the camera now), an entity crossing the edge of the reach could go a frame with neither shadow,
	 * or with both.
	 */
	static boolean givenThisFrame(Entity entity) {
		return framed && tracedThisFrame.contains(entity);
	}

	/**
	 * Gives the tracer the shapes of the entities within {@code reach} blocks of the camera, and how they look, if they
	 * have changed since they were last given.
	 *
	 * @param castShadows whether they stop the light (entity shadows on); if not, they are given only to be seen in
	 *                    mirrors (traced reflections on)
	 */
	static void update(Minecraft mc, TerrainRenderer renderer, float reach, float partialTick, double cameraX, double cameraY, double cameraZ, boolean castShadows) {
		// (a new tracer has nothing: what was taken for another is let go of whole)
		if (taken.tracer.get() != renderer.sunTracer())
			taken = new Taken(renderer.sunTracer());
		noFrame();
		if (failed || mc.level == null || renderer.sunTracer() == null)
			return;
		double limit = (double) reach * reach;
		frame(partialTick, cameraX, cameraY, cameraZ, limit);
		double anchorX = Math.floor(cameraX / ANCHOR) * ANCHOR, anchorY = Math.floor(cameraY / ANCHOR) * ANCHOR, anchorZ = Math.floor(cameraZ / ANCHOR) * ANCHOR;
		long tick = mc.level.getGameTime();
		// (how many frames a tick there are, smoothed: what the budget of far draws a frame is worked out from)
		if (tick != lastTick) {
			if (framesThisTick > 0 && tick == lastTick + 1)
				framesPerTick += (framesThisTick - framesPerTick) * 0.2;
			lastTick = tick;
			framesThisTick = 0;
		}
		framesThisTick++;
		everyFrame = Boolean.getBoolean(EVERY_FRAME_PROPERTY);
		Entity player = mc.player, camera = mc.getCameraEntity();
		Entity riding = player == null ? null : player.getRootVehicle();
		Entity hook = mc.player == null ? null : mc.player.fishing;
		// (whether they cast shadows, where they are kept relative to and the textures' generation are worked into the
		// mark: a change in any is a capture)
		long now = castShadows ? 17 : 19;
		now = now * 31 + Double.doubleToLongBits(anchorX) * 3 + Double.doubleToLongBits(anchorY) * 5 + Double.doubleToLongBits(anchorZ) * 7;
		now = now * 31 + TextureLooks.generation();
		taken.inReach.clear();
		double farDraws = 0;
		int near = 0;
		ArrayList<Entity> all = FrameEntities.of(mc.level);
		for (int e = 0; e < all.size(); e++) {
			Entity entity = all.get(e);
			// (where it is drawn this frame, worked out once and used for the reach, the mark and the drawing)
			double x = Mth.lerp(partialTick, entity.xOld, entity.getX()), y = Mth.lerp(partialTick, entity.yOld, entity.getY()),
				z = Mth.lerp(partialTick, entity.zOld, entity.getZ());
			if (given(entity, x, y, z, cameraX, cameraY, cameraZ, limit) && (LEFT_OUT.none() || !LEFT_OUT.leftOut(mc.getEntityRenderDispatcher().getRenderer(entity)))) {
				int i = taken.inReach.size();
				if (i == marks.length)
					grow();
				xs[i] = x;
				ys[i] = y;
				zs[i] = z;
				yaws[i] = yaw(entity, partialTick);
				long changed = changes(entity);
				changes[i] = changed;
				long mark = mark(17, entity, partialTick, x, y, z, changed);
				marks[i] = mark;
				double dx = x - cameraX, dy = y - cameraY, dz = z - cameraZ, away = dx * dx + dy * dy + dz * dz;
				// near: within NEAR, or the player, what it looks out of, what it rides and rides with, its fishing hook
				boolean own = entity == player || entity == camera || entity == hook || riding != null && entity.getRootVehicle() == riding;
				owns[i] = own;
				boolean close = everyFrame || away <= NEAR * NEAR || own;
				everyTicks[i] = close ? 0 : away <= FAR * FAR ? 1 : FAR_EVERY_TICKS;
				if (close)
					near++;
				else
					farDraws += 1.0 / everyTicks[i];
				taken.inReach.add(entity);
				now = now * 31 + mark;
			}
		}
		countedFrames++;
		countedInReach += taken.inReach.size();
		countedNear += near;
		// (a texture not known when they were last taken, and known now, makes them come out otherwise: taken again)
		boolean texturesNew = WRITER.texturesNowKnown(TextureLooks.SOURCE);
		if (now == taken.mark && !texturesNew) {
			tracedThisFrame = LAST_TRACED;
			return;
		}
		countedCaptures++;
		taken.mark = now;
		WRITER.begin(TextureLooks.SOURCE);
		LAST_TRACED.clear();
		// The far draws due in a tick, spread over its frames, with one to spare: about ten a frame with seventy-eight far
		// creatures at 150 frames a second. One that must be drawn (new, or changed) is drawn whatever the budget.
		int budget = (int) Math.ceil(farDraws / Math.max(framesPerTick, 1)) + 1;
		taken.reused.begin(tick, TextureLooks.generation(), anchorX, anchorY, anchorZ, budget, texturesNew);
		EntityRenderDispatcher dispatcher = mc.getEntityRenderDispatcher();
		PoseStack pose = new PoseStack();
		int quads;
		// (the time this capture's near draws have taken, while they are bounded: NEAR_BUDGET_NANOS)
		boolean bounded = NEAR_BUDGET_NANOS > 0 && !everyFrame;
		long nearSpent = 0;
		try {
			// the round patch the game draws under an entity is not part of its shape
			dispatcher.setRenderShadow(false);
			int[] order = entityOrder(taken.inReach.size());
			for (int o = 0; o < order.length; o++) {
				int i = order[o];
				Entity entity = taken.inReach.get(i);
				if (WRITER.full()) {
					taken.reused.omitted(entity);
					continue;
				}
				boolean pastBudget = bounded && everyTicks[i] == 0 && !owns[i] && nearSpent > NEAR_BUDGET_NANOS;
				if (pastBudget)
					countedPastBudget++;
				boolean written = pastBudget ? taken.reused.reuseOverBudget(entity, marks[i], changes[i], NEAR_STALE_TICKS, xs[i], ys[i], zs[i], yaws[i])
					: everyTicks[i] == 0 ? taken.reused.reuse(entity, marks[i], changes[i], xs[i], ys[i], zs[i], yaws[i])
					: taken.reused.reuseMoved(entity, changes[i], everyTicks[i], xs[i], ys[i], zs[i], yaws[i]);
				if (written) {
					if (taken.reused.hasQuads(entity))
						LAST_TRACED.add(entity);
					continue;
				}
				long drawStart = bounded && everyTicks[i] == 0 ? System.nanoTime() : 0;
				try {
					dispatcher.render(entity, xs[i] - anchorX, ys[i] - anchorY, zs[i] - anchorZ, Mth.lerp(partialTick, entity.yRotO, entity.getYRot()), partialTick, pose,
						SOURCE, dispatcher.getPackedLightCoords(entity, partialTick));
				} catch (RuntimeException | LinkageError e) {
					if (drawStart != 0)
						nearSpent += System.nanoTime() - drawStart;
					// One renderer that cannot be put through this way (it casts the buffer source to the game's own, or
					// reads what only the game's pass sets up) is left out, and only it: its entities keep the game's round
					// shadow, and the rest are still given. (A new pose stack: one it threw out of may be left pushed.)
					taken.reused.failed();
					LEFT_OUT.failed(dispatcher.getRenderer(entity), entity.getType(), e);
					pose = new PoseStack();
					continue;
				}
				if (drawStart != 0)
					nearSpent += System.nanoTime() - drawStart;
				taken.reused.drawn();
				if (taken.reused.hasQuads(entity))
					LAST_TRACED.add(entity);
			}
			// (whole quads only: a shape cut off at the limit loses its last corners)
			quads = WRITER.finish();
			taken.reused.finish();
			tracedThisFrame = LAST_TRACED;
			if (WRITER.full() && !fullLogged) {
				fullLogged = true;
				org.slf4j.LoggerFactory.getLogger("Aetheris").warn("More than {} quads of entities are in reach; nearer ones are kept and the rest keep the game's round shadow. Logged once.", MOST_QUADS);
			}
			countedDrawn += taken.reused.drawnCount();
			countedTried += taken.reused.triedCount();
			countedCopied += taken.reused.copiedCount();
			countedMoved += taken.reused.movedCount();
		} catch (RuntimeException e) {
			// Something other than one entity's renderer failed (each of those is caught above, and left out alone): entities
			// cast no traced shadow for the session.
			failed = true;
			quads = 0;
			taken.reused.forget();
			org.slf4j.LoggerFactory.getLogger("Aetheris").warn("An entity could not be given to the ray tracer; entities cast no traced shadows this session", e);
		} finally {
			dispatcher.setRenderShadow(true);
		}
		// What is the same as the tracer has, in the same place and casting shadows as it was, is not given again: the
		// tracer builds its structure again each time it is given them.
		if (taken.handed && !failed && castShadows == taken.handedCastShadows && anchorX == taken.handedX && anchorY == taken.handedY && anchorZ == taken.handedZ
			&& WRITER.sameAsLast())
			return;
		taken.handed = true;
		countedHanded++;
		taken.handedCastShadows = castShadows;
		taken.handedX = anchorX;
		taken.handedY = anchorY;
		taken.handedZ = anchorZ;
		renderer.sunTracer().setEntities(WRITER.corners(), WRITER.looks(), quads, castShadows, anchorX, anchorY, anchorZ);
	}

	/** Indices of this frame's entities in reach (Taken.inReach), nearest to the camera first (same places as {@code xs}/{@code ys}/{@code zs}). */
	private static int[] entityOrder(int count) {
		Integer[] order = new Integer[count];
		for (int i = 0; i < count; i++)
			order[i] = i;
		Arrays.sort(order, (a, b) -> {
			double da = distSq(a), db = distSq(b);
			return da < db ? -1 : da > db ? 1 : 0;
		});
		int[] sorted = new int[count];
		for (int i = 0; i < count; i++)
			sorted[i] = order[i];
		return sorted;
	}

	private static double distSq(int index) {
		double dx = xs[index] - frameX, dy = ys[index] - frameY, dz = zs[index] - frameZ;
		return dx * dx + dy * dy + dz * dz;
	}

	private static void grow() {
		int more = marks.length * 2;
		marks = java.util.Arrays.copyOf(marks, more);
		changes = java.util.Arrays.copyOf(changes, more);
		xs = java.util.Arrays.copyOf(xs, more);
		ys = java.util.Arrays.copyOf(ys, more);
		zs = java.util.Arrays.copyOf(zs, more);
		yaws = java.util.Arrays.copyOf(yaws, more);
		everyTicks = java.util.Arrays.copyOf(everyTicks, more);
		owns = java.util.Arrays.copyOf(owns, more);
	}

	/** Which way an entity faces as the game turns its model this frame, in degrees: a creature's body; anything else, its own. */
	static float yaw(Entity entity, float partialTick) {
		return entity instanceof LivingEntity living ? Mth.rotLerp(partialTick, living.yBodyRotO, living.yBodyRot) : Mth.lerp(partialTick, entity.yRotO, entity.getYRot());
	}

	/**
	 * For the engine's report: a frame's entities in reach (and of them near), captures, and entities drawn, tried, copied
	 * and moved, on average over the frames since it last asked (counted only while the capture runs), and how often the
	 * tracer was given them.
	 */
	static String describe() {
		long frames = Math.max(countedFrames, 1);
		String line = String.format(java.util.Locale.ROOT,
			"entities for the rays, a frame on average over %d frames: %.1f in reach, %.1f of them near%s; %.2f captures; %.2f drawn, %.2f tried, %.2f copied, "
				+ "%.2f moved without drawing%s; given to the tracer %.2f times",
			countedFrames, countedInReach / (double) frames, countedNear / (double) frames,
			everyFrame ? " (all drawn as near: " + EVERY_FRAME_PROPERTY + ")" : "", countedCaptures / (double) frames,
			countedDrawn / (double) frames, countedTried / (double) frames, countedCopied / (double) frames, countedMoved / (double) frames,
			NEAR_BUDGET_NANOS > 0 ? String.format(java.util.Locale.ROOT, " (%.2f near past the bound of %d microseconds)", countedPastBudget / (double) frames,
				NEAR_BUDGET_NANOS / 1000) : "",
			countedHanded / (double) frames);
		countedFrames = countedCaptures = countedInReach = countedNear = countedDrawn = countedTried = countedCopied = countedMoved = countedHanded = countedPastBudget = 0;
		return line;
	}

	/**
	 * Whether an entity's shape is given to the tracer: it is not invisible nor a spectator, and where it is drawn this frame is within
	 * {@code limit} (the reach, squared) of the camera, every way alike.
	 */
	static boolean given(Entity entity, float partialTick, double cameraX, double cameraY, double cameraZ, double limit) {
		return given(entity, Mth.lerp(partialTick, entity.xOld, entity.getX()), Mth.lerp(partialTick, entity.yOld, entity.getY()),
			Mth.lerp(partialTick, entity.zOld, entity.getZ()), cameraX, cameraY, cameraZ, limit);
	}

	/** As {@link #given(Entity, float, double, double, double, double)}, with where it is drawn this frame already worked out. */
	static boolean given(Entity entity, double x, double y, double z, double cameraX, double cameraY, double cameraZ, double limit) {
		double dx = x - cameraX, dy = y - cameraY, dz = z - cameraZ;
		// (nor a player watching as a spectator, whom the game draws to other spectators as a floating head)
		return !(dx * dx + dy * dy + dz * dz > limit) && !entity.isInvisible() && !entity.isSpectator();
	}

	/**
	 * {@code mark} with what of an entity says its shape, or how it looks, may have changed worked into it: a near entity is
	 * drawn again only when its mark is not what it was (ReusedShapes), and the entities' shapes are taken again only when
	 * the mark of all of them is not what it was.
	 * <p>
	 * Where it is drawn, which way it faces, its tick (anything may move some part of itself that cannot be seen from here
	 * with each tick), and every frame while its limbs are in motion; its head and its body's turn; and its {@link #changes}.
	 */
	static long mark(long mark, Entity entity, float partialTick) {
		return mark(mark, entity, partialTick, Mth.lerp(partialTick, entity.xOld, entity.getX()), Mth.lerp(partialTick, entity.yOld, entity.getY()),
			Mth.lerp(partialTick, entity.zOld, entity.getZ()), changes(entity));
	}

	/**
	 * As {@link #mark(long, Entity, float)}, with where it is drawn this frame and its {@link #changes} already worked out
	 * (the capture has both for every entity in reach, and each was worked out twice an entity a frame).
	 */
	static long mark(long mark, Entity entity, float partialTick, double x, double y, double z, long changes) {
		long now = mark * 31 + entity.getId();
		now = now * 31 + Double.doubleToLongBits(x) * 3 + Double.doubleToLongBits(y) * 5 + Double.doubleToLongBits(z) * 7;
		now = now * 31 + Float.floatToIntBits(Mth.lerp(partialTick, entity.yRotO, entity.getYRot()));
		// (anything may be moving some part of itself that cannot be seen from here: it is taken to change every tick,
		// and every frame while its limbs are in motion)
		now = now * 31 + entity.tickCount;
		// (a boat and its riders ride the swell as they are drawn, moving every frame though they keep still: WaterSwell)
		if (entity.getRootVehicle() instanceof net.minecraft.world.entity.vehicle.Boat)
			now = now * 31 + Float.floatToIntBits(partialTick);
		if (entity instanceof LivingEntity living) {
			now = now * 31 + Float.floatToIntBits(Mth.lerp(partialTick, living.yHeadRotO, living.yHeadRot)) + Float.floatToIntBits(living.getXRot()) * 13L;
			if (living.walkAnimation.isMoving() || living.swinging || living.isUsingItem())
				now = now * 31 + Float.floatToIntBits(partialTick);
			now = now * 31 + Float.floatToIntBits(Mth.rotLerp(partialTick, living.yBodyRotO, living.yBodyRot));
		}
		return now * 31 + changes;
	}

	/**
	 * What of an entity says it looks otherwise, apart from where it is and its pose: what a mirror shows at once even of a
	 * far entity, which is then drawn that frame (ReusedShapes.reuseMoved). The game applies what arrives from the server
	 * whenever it arrives, in any frame, not only in ticks: its synched data (EntityDataChanges: its pose, a sheep's wool and
	 * colour, a villager's profession, a horse's markings, the item an item entity is), its being hurt or dying, what it holds
	 * and wears (each stack by identity: the game puts in a new stack when one changes), and a player's skin.
	 */
	static long changes(Entity entity) {
		long now = entity.getId();
		if (entity.getEntityData() instanceof EntityDataChanges changes)
			now = now * 31 + changes.aetheris$changes();
		if (entity instanceof LivingEntity living) {
			now = now * 31 + living.hurtTime * 41 + living.deathTime;
			for (EquipmentSlot slot : SLOTS)
				now = now * 31 + System.identityHashCode(living.getItemBySlot(slot));
			if (living instanceof AbstractClientPlayer player)
				now = now * 31 + player.getSkin().hashCode();
		}
		return now;
	}
}
