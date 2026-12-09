package com.comedymonkey.aetheris.integration;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.Map;

import com.comedymonkey.aetheris.mixin.RenderStateShardAccessor;
import com.comedymonkey.aetheris.scene.StructurePlacement;
import com.comedymonkey.aetheris.terrain.ShapeLooks;
import com.comedymonkey.aetheris.terrain.SunTracer;
import com.comedymonkey.aetheris.terrain.TerrainRenderer;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexFormat;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;

/**
 * The block entities' shapes, for the ray tracer (terrain.SunTracer.setBlockEntities): chests, signs, beds, banners,
 * bells, skulls, lecterns, everything the game draws with a block entity renderer and not in the terrain's meshes. With
 * rays they cast shadows by being in what the rays are sent through, from the sun, the moon and every lamp, as the
 * terrain does; and with traced reflections they are seen in water, glass and polished blocks, by how each quad looks.
 * <p>
 * As with entities (EntityCapture), nothing is drawn: each block entity in reach is put through the game's own
 * renderer for it, with a buffer source that only writes down where the corners of its quads are and how each looks
 * (ShapeWriter), so the shape is the one the game draws, whatever mod the block is from. What is not a solid shape is
 * left out (ShapeKinds.castsShadow): a beacon's beam, the End portal's surface, the writing on a sign.
 * <p>
 * Which block entities: those in the loaded chunks within the entity ray reach (AetherisClient.ENTITY_RAY_REACH) of
 * the camera, whether on the screen or not, since one behind the camera casts its shadow in front of it; and of those,
 * only what the game itself would draw from where the camera is (the renderer's own view distance, 64 blocks for the
 * game's, by way of BlockEntityRenderDispatcher.render), so nothing casts a shadow that is not itself drawn. And the block
 * entities of Sable's sub-levels within that reach, each where its sub-level is (they are in plot chunks far away: see
 * compat.sable.SableStructures.forEachBlockEntity). Left out: one Flywheel draws in place of its renderer while the
 * engine's backend reads Flywheel's drawing back for the tracer (FlywheelFeed.shapeFromFlywheel), so no shape is given
 * twice; and a Create contraption's, which come with the contraption's entity (EntityCapture).
 * <p>
 * The shapes are kept relative to a fixed point near the camera, which moves only when the camera crosses into another
 * 64-block cell, so that standing shapes taken twice are the same bytes and are not built again. When they are taken
 * is CaptureSchedule's: once a game tick, and every frame while they change; and when a texture not known when they were
 * last taken has become known. Only the first capture of a tick walks the chunks and draws every near block entity; those
 * between draw only the block entities that were seen to change, and copy the rest (see update). They are still given to
 * the tracer whole, as one set, whenever any of them has changed, with the runs of those that came out otherwise lately
 * (ReusedShapes.keepLately): the tracer keeps those in a structure apart from the still ones (INT-4), so that a banner
 * swaying builds again its own structure and not the street's chests and signs.
 */
final class BlockEntityCapture {
	/** No more quads than this are kept: some three thousand chests' worth. */
	private static final int MOST_QUADS = 60_000;
	/** The cell the shapes are kept relative to, in blocks (as the shadow maps' own fixed point). */
	private static final double ANCHOR = 64;

	private static final ShapeWriter WRITER = new ShapeWriter(MOST_QUADS, true);
	/**
	 * Block entities farther than EntityCapture.NEAR from the camera are drawn once in {@link #FAR_EVERY_TICKS} ticks and
	 * copied as they were between (ReusedShapes.reuseMoved: they do not move, so the copy is the bytes as drawn, carried
	 * only when the anchor moves): a sign or a lamp across the street never changes, and what does change over there (a
	 * banner's sway, a chest's lid, the light when a lamp is switched) is a speck of shadow or a few pixels of reflection,
	 * and keeps up to a fifth of a second behind. A change of block state (a lamp switched by its state, a door's block, a
	 * chest turned) has it drawn that capture. The near are drawn at the first capture of every tick, as they always were,
	 * and at the captures between only while they come out otherwise each time (see update).
	 */
	private static final int FAR_EVERY_TICKS = 4;
	/**
	 * For how many ticks a block entity whose quads came out otherwise is given to the tracer as drawn lately, to be kept
	 * apart from the still ones (ReusedShapes.keepLately; work list INT-4): twice the far ones' time between draws, so that
	 * a far banner drawn once in four ticks, a little late when the budget is short, stays with the drawn ones and the
	 * still ones' structure is not built again each time it is drawn.
	 */
	private static final int LATELY_TICKS = 2 * FAR_EVERY_TICKS;
	/** The renderers that threw here: what they draw is left out, and the rest still given (review INT-3). */
	private static final LeftOutRenderers LEFT_OUT = new LeftOutRenderers("block entity");
	/** The near drawn, and far drawn and copied, in the captures since the engine's report last asked. */
	private static long countedCaptures, countedDrawn, countedCopied;
	/** Which render types draw solid shapes: decided once for each, by its name. */
	private static final Map<RenderType, Boolean> SHAPED = new IdentityHashMap<>();
	private static final MultiBufferSource SOURCE = type -> shaped(type) ? WRITER.lane(type, TextureLooks.textureOf(type)) : ShapeWriter.NOTHING;
	/** Where the schedule keeps the last shapes it was given (CaptureSchedule.Kept): made once, for every schedule made anew over it. */
	private static final CaptureSchedule.Kept SCHEDULE_KEPT = new CaptureSchedule.Kept(MOST_QUADS * ShapeWriter.QUAD_BYTES, MOST_QUADS * ShapeLooks.BYTES);
	private static final PoseStack POSE = new PoseStack();
	/** Where the camera is in a sub-level's plot, worked out for each of its block entities (render thread only). */
	private static final double[] PLOT_CAMERA = new double[3];
	private static boolean failed, fullLogged;
	/** How many block entities were far in the last capture. */
	private static int lastFar;
	/** How far from the camera (squared) each block entity in reach the last walk of the chunks found was (Taken.inReach). */
	private static double[] inReachDistance = new double[64];

	/**
	 * What was taken for one tracer: when the shapes are taken again and whether they are new (the schedule), the shapes
	 * kept to be copied from one capture to the next, and what the last walk of the chunks found. Made anew with each
	 * tracer, which {@link #update} notices by identity (as SignTexts notices a new renderer), and when what was taken is
	 * let go of ({@link #forget}): one object replaced, in place of fields forgotten one by one (review TD18). The writer,
	 * and where the schedule keeps the last shapes, are not in it: they are the session's, made with the first tracer
	 * (review INT-10), and read only as far as what is in it says.
	 */
	private static final class Taken {
		/** The tracer it was taken for, held weakly: one closed with its engine is not kept reachable by this. */
		final WeakReference<SunTracer> tracer;
		final CaptureSchedule schedule = new CaptureSchedule(SCHEDULE_KEPT);
		final ReusedShapes reused = new ReusedShapes(WRITER);
		/**
		 * The block entities in reach found by the last walk of the chunks, nearest first. The chunks are walked at the first
		 * capture of each tick; the captures between, taken while some block entity changes, go through these again instead
		 * (see update).
		 */
		final ArrayList<BlockEntity> inReach = new ArrayList<>();
		/** The tick the chunks were last walked in, and the anchor and reach then: none for not walked. */
		long walkedTick = Long.MIN_VALUE;
		double walkedAnchorX = Double.NaN, walkedAnchorY, walkedAnchorZ;
		float walkedReach = Float.NaN;

		Taken(SunTracer tracer) {
			this.tracer = new WeakReference<>(tracer);
			reused.keepLately(LATELY_TICKS);
		}
	}

	/**
	 * Nothing taken, for no tracer: what there is between a capture's being let go of and its next tracer. It is never
	 * written to: the capture replaces it with one for its tracer before it takes anything, and while there is no tracer
	 * takes nothing.
	 */
	private static final Taken NOTHING = new Taken(null);
	private static Taken taken = NOTHING;

	private BlockEntityCapture() {}

	private static boolean shaped(RenderType type) {
		Boolean known = SHAPED.get(type);
		if (known == null) {
			known = type.mode() == VertexFormat.Mode.QUADS && ShapeKinds.castsShadow(((RenderStateShardAccessor) type).aetheris$name());
			// (a mod that makes a render type each time it draws would fill this without end)
			if (SHAPED.size() >= 4096)
				SHAPED.clear();
			SHAPED.put(type, known);
		}
		return known;
	}

	/** Lets go of what was taken, so that the next call takes everything afresh: when the world is left (review INT-10). */
	static void forget() {
		taken = NOTHING;
	}

	/** For the engine's report: block entities drawn and copied a capture, on average over the captures since it last asked. */
	static String describe() {
		long captures = Math.max(countedCaptures, 1);
		String line = String.format(java.util.Locale.ROOT, "block entities for the rays: %d captures; a capture on average %.1f drawn, %.1f copied without drawing (far, not due)",
			countedCaptures, countedDrawn / (double) captures, countedCopied / (double) captures);
		countedCaptures = countedDrawn = countedCopied = 0;
		return line;
	}

	/** Which of a block entity's changes are drawn at once even when far: its block state (each is one object in the game). */
	private static long changes(BlockEntity entity) {
		return System.identityHashCode(entity.getBlockState());
	}

	/**
	 * Finds the block entities in the loaded chunks within {@code reach} blocks of the camera that the game draws with a
	 * renderer and Flywheel does not draw in its place, and keeps them nearest first (Taken.inReach).
	 */
	private static void walk(Minecraft mc, BlockEntityRenderDispatcher dispatcher, float reach, double cameraX, double cameraY, double cameraZ) {
		taken.inReach.clear();
		double limit = (double) reach * reach;
		int chunks = (int) Math.ceil(reach / 16.0);
		int middleX = (int) Math.floor(cameraX) >> 4, middleZ = (int) Math.floor(cameraZ) >> 4;
		ArrayList<BlockEntity> found = new ArrayList<>();
		double[] distSq = new double[64];
		for (int chunkX = middleX - chunks; chunkX <= middleX + chunks; chunkX++)
			for (int chunkZ = middleZ - chunks; chunkZ <= middleZ + chunks; chunkZ++) {
				LevelChunk chunk = mc.level.getChunkSource().getChunk(chunkX, chunkZ, ChunkStatus.FULL, false);
				if (chunk == null)
					continue;
				for (BlockEntity entity : chunk.getBlockEntities().values()) {
					if (entity.isRemoved())
						continue;
					BlockPos at = entity.getBlockPos();
					double dx = at.getX() + 0.5 - cameraX, dy = at.getY() + 0.5 - cameraY, dz = at.getZ() + 0.5 - cameraZ;
					double away = dx * dx + dy * dy + dz * dz;
					if (away > limit)
						continue;
					BlockEntityRenderer<BlockEntity> drawnBy = dispatcher.getRenderer(entity);
					if (drawnBy == null || LEFT_OUT.leftOut(drawnBy))
						continue;
					if (FlywheelFeed.shapeFromFlywheel(entity))
						continue;
					int i = found.size();
					if (i == distSq.length)
						distSq = Arrays.copyOf(distSq, distSq.length * 2);
					distSq[i] = away;
					found.add(entity);
				}
			}
		Integer[] order = new Integer[found.size()];
		for (int i = 0; i < order.length; i++)
			order[i] = i;
		final double[] distances = distSq;
		Arrays.sort(order, Comparator.comparingDouble(i -> distances[i]));
		if (inReachDistance.length < order.length)
			inReachDistance = new double[Math.max(order.length, inReachDistance.length * 2)];
		for (int o = 0; o < order.length; o++) {
			taken.inReach.add(found.get(order[o]));
			inReachDistance[o] = distSq[order[o]];
		}
	}

	/**
	 * Puts a block entity through its renderer, at the pose pushed for it on {@link #POSE}, which this pops. When the
	 * renderer throws (it casts the buffer source to the game's own, or reads what only the game's pass sets up), what it
	 * wrote is taken back and that renderer alone is left out from then on: the other block entities are still given
	 * (review INT-3).
	 *
	 * @return whether it was drawn ({@link ReusedShapes#drawn} is then the caller's to call)
	 */
	private static boolean draw(BlockEntityRenderDispatcher dispatcher, BlockEntity entity, float partialTick) {
		try {
			dispatcher.render(entity, partialTick, POSE, SOURCE);
			return true;
		} catch (RuntimeException | LinkageError e) {
			taken.reused.failed();
			LEFT_OUT.failed(dispatcher.getRenderer(entity), entity.getType(), e);
			return false;
		} finally {
			// (back to the one pose the stack holds between block entities, whatever a renderer that threw left pushed)
			while (!POSE.clear())
				POSE.popPose();
		}
	}

	/**
	 * Gives the tracer the shapes of the block entities within {@code reach} blocks of the camera, when it is time to
	 * take them and they have changed since they were last given.
	 */
	static void update(Minecraft mc, TerrainRenderer renderer, float reach, float partialTick, double cameraX, double cameraY, double cameraZ) {
		// (a new tracer has nothing: what was taken for another is let go of whole)
		if (taken.tracer.get() != renderer.sunTracer())
			taken = new Taken(renderer.sunTracer());
		if (failed || mc.level == null || renderer.sunTracer() == null)
			return;
		long tick = mc.level.getGameTime();
		// (and when a texture the last capture did not know is known now: taken again, as it would come out otherwise)
		boolean texturesNew = WRITER.texturesNowKnown(TextureLooks.SOURCE);
		if (!taken.schedule.due(tick) && !texturesNew)
			return;
		double anchorX = Math.floor(cameraX / ANCHOR) * ANCHOR, anchorY = Math.floor(cameraY / ANCHOR) * ANCHOR, anchorZ = Math.floor(cameraZ / ANCHOR) * ANCHOR;
		WRITER.begin(TextureLooks.SOURCE);
		// (the far due a capture, by how many were far the last time, with one to spare)
		taken.reused.begin(tick, TextureLooks.generation(), anchorX, anchorY, anchorZ, (int) Math.ceil(lastFar / (double) FAR_EVERY_TICKS) + 1, texturesNew);
		int far = 0;
		double near = EntityCapture.NEAR * EntityCapture.NEAR;
		BlockEntityRenderDispatcher dispatcher = mc.getBlockEntityRenderDispatcher();
		// The chunks are walked, and every near block entity drawn, at the first capture of a tick, as they always were. The
		// captures between, taken every frame while something changes (a banner swaying, a lid lifting), do not walk the
		// chunks again nor draw every block entity: they go through those the walk found, in the same order, and draw only
		// those whose last drawing came out otherwise than the one before (ReusedShapes.reuseStill), copying the rest. One
		// block entity that never stops moving used to make the whole capture run every frame. What is found, near or far,
		// and in reach, is then the walk's, as it was in every frame of a tick when nothing changed. (The anchor moving, a
		// texture becoming known, or another reach has the walk done again at once.)
		boolean walk = tick != taken.walkedTick || texturesNew || anchorX != taken.walkedAnchorX || anchorY != taken.walkedAnchorY || anchorZ != taken.walkedAnchorZ
			|| reach != taken.walkedReach;
		try {
			if (walk) {
				walk(mc, dispatcher, reach, cameraX, cameraY, cameraZ);
				taken.walkedTick = tick;
				taken.walkedAnchorX = anchorX;
				taken.walkedAnchorY = anchorY;
				taken.walkedAnchorZ = anchorZ;
				taken.walkedReach = reach;
			}
			for (int i = 0; i < taken.inReach.size(); i++) {
				BlockEntity entity = taken.inReach.get(i);
				// (gone since the walk: a block broken, a chunk let go of; the walk would not have found it)
				if (!walk && entity.isRemoved())
					continue;
				BlockPos at = entity.getBlockPos();
				double away = inReachDistance[i];
				if (WRITER.full()) {
					taken.reused.omitted(entity);
					continue;
				}
				if (away <= near) {
					if (taken.reused.reuseStill(entity, changes(entity), walk, at.getX(), at.getY(), at.getZ()))
						continue;
				} else {
					far++;
					if (taken.reused.reuseMoved(entity, changes(entity), FAR_EVERY_TICKS, at.getX(), at.getY(), at.getZ(), 0))
						continue;
				}
				POSE.pushPose();
				POSE.translate(at.getX() - anchorX, at.getY() - anchorY, at.getZ() - anchorZ);
				if (draw(dispatcher, entity, partialTick))
					taken.reused.drawn();
			}
			// The block entities of Sable's sub-levels, which are in plot chunks far out from here: each placed where its
			// sub-level is (docs/phases/13-create-and-sub-levels.md). A contraption's come with the entities (EntityCapture).
			MovingStructureFeed.forEachSubLevelBlockEntity(mc.level, cameraX, cameraY, cameraZ, reach, (entity, placement) -> {
				BlockEntityRenderer<BlockEntity> drawnBy = dispatcher.getRenderer(entity);
				if (drawnBy == null || LEFT_OUT.leftOut(drawnBy) || FlywheelFeed.shapeFromFlywheel(entity))
					return;
				BlockPos at = entity.getBlockPos();
				double shiftX = placement[0] * at.getX() + placement[1] * at.getY() + placement[2] * at.getZ() + placement[3] - anchorX;
				double shiftY = placement[4] * at.getX() + placement[5] * at.getY() + placement[6] * at.getZ() + placement[7] - anchorY;
				double shiftZ = placement[8] * at.getX() + placement[9] * at.getY() + placement[10] * at.getZ() + placement[11] - anchorZ;
				// A near one whose sub-level stands where it stood is taken as a near block entity of the world is: drawn at the
				// first capture of a tick, and copied at those between while its last two drawings came out the same, its
				// sub-level's placement number for number as it was and its block state the same. Near both in the world and in
				// its plot, where the renderers are told the camera is (a sub-level drawn smaller puts the camera farther off
				// there), so that no renderer's own distance from the camera can change what it draws between ticks, as for one
				// of the world. The rest are drawn each time, as their sub-level moves them.
				double cx = shiftX + anchorX + 0.5 * (placement[0] + placement[1] + placement[2]) - cameraX,
					cy = shiftY + anchorY + 0.5 * (placement[4] + placement[5] + placement[6]) - cameraY,
					cz = shiftZ + anchorZ + 0.5 * (placement[8] + placement[9] + placement[10]) - cameraZ;
				StructurePlacement.unapply(placement, cameraX, cameraY, cameraZ, PLOT_CAMERA);
				double px = at.getX() + 0.5 - PLOT_CAMERA[0], py = at.getY() + 0.5 - PLOT_CAMERA[1], pz = at.getZ() + 0.5 - PLOT_CAMERA[2];
				if (cx * cx + cy * cy + cz * cz <= near && px * px + py * py + pz * pz <= near) {
					if (taken.reused.reuseStill(entity, changes(entity), walk, at.getX(), at.getY(), at.getZ(), placement))
						return;
				} else {
					taken.reused.drawNext(entity, changes(entity), Double.NaN, 0, 0, 0);
				}
				POSE.pushPose();
				// the block's own corner taken where its sub-level has it, column by column
				POSE.last().pose().set((float) placement[0], (float) placement[4], (float) placement[8], 0, (float) placement[1], (float) placement[5],
					(float) placement[9], 0, (float) placement[2], (float) placement[6], (float) placement[10], 0, (float) shiftX, (float) shiftY, (float) shiftZ, 1);
				if (draw(dispatcher, entity, partialTick))
					taken.reused.drawn();
			});
		} catch (RuntimeException e) {
			// Something other than one block entity's renderer failed (each of those is caught in draw, and left out alone):
			// block entities cast no traced shadow for the session.
			failed = true;
			taken.reused.forget();
			renderer.sunTracer().setBlockEntities(null, 0, 0, 0, 0);
			org.slf4j.LoggerFactory.getLogger("Aetheris").warn("A block entity could not be given to the ray tracer; block entities cast no traced shadows this session", e);
			return;
		}
		// (whole quads only: a shape cut off at the limit loses its last corners)
		int quads = WRITER.finish();
		taken.reused.finish();
		lastFar = far;
		countedCaptures++;
		countedDrawn += taken.reused.drawnCount();
		countedCopied += taken.reused.movedCount();
		if (WRITER.full() && !fullLogged) {
			fullLogged = true;
			org.slf4j.LoggerFactory.getLogger("Aetheris").warn("More than {} quads of block entities are in reach; the rest cast no traced shadow. Logged once.", MOST_QUADS);
		}
		// (with the runs of those drawn otherwise lately, which the tracer may keep in a structure apart from the still ones)
		if (taken.schedule.taken(tick, WRITER.corners(), quads * ShapeWriter.QUAD_BYTES, WRITER.looks(), quads * ShapeLooks.BYTES))
			renderer.sunTracer().setBlockEntities(WRITER.corners(), WRITER.looks(), quads, taken.reused.lately(), taken.reused.latelyRuns(), anchorX, anchorY, anchorZ);
		// (A texture not yet read back has its quads kept, grey, until it is known, and then the shapes are taken again: see
		// the top. They were taken again every frame until then, which for a texture the game had not loaded, of a creature's
		// head on a skull nobody had looked at, was every frame for good: docs/phases/15-cost-of-entities-in-the-ray-scene.md.)
	}
}
