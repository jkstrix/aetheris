package com.comedymonkey.aetheris.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.terrain.ShapeLooks;
import com.mojang.blaze3d.vertex.VertexConsumer;

/**
 * Copying the quads of things that have not changed from the capture before, instead of drawing them again (ReusedShapes,
 * as EntityCapture uses it): what is given to the tracer is, frame by frame, byte for byte what drawing every thing again
 * whenever any of them changed gave (the way it was before), for things standing still, walking, swaying between ticks,
 * changing what they hold between ticks, coming and going, and for textures read again; and far fewer are drawn.
 */
class ReusedShapesTest {
	/** A made-up creature: a body where it is, a head turned its way, and an arm that sways with the time if it is one that does. */
	private static final class Creature {
		float x, z, head;
		int tick, holding;
		boolean walking, sways;
		Object texture = "skin";

		/** What of it says it may have changed (as EntityCapture.mark does: its place, its head, its tick, what it holds, and the moment while it walks). */
		long mark(float partialTick) {
			long mark = 17;
			mark = mark * 31 + Float.floatToIntBits(x);
			mark = mark * 31 + Float.floatToIntBits(z);
			mark = mark * 31 + Float.floatToIntBits(head);
			mark = mark * 31 + tick;
			mark = mark * 31 + holding;
			if (walking)
				mark = mark * 31 + Float.floatToIntBits(partialTick);
			return mark;
		}

		/** Drawn as a renderer draws: a body, a head, an arm, and what it holds in a lane of its own. */
		void draw(ShapeWriter writer, float partialTick) {
			VertexConsumer body = writer.lane("body", texture), held = writer.lane("held", "white");
			box(body, x, 0, z, 0.8f, 0xFFFFFFFF);
			box(body, x + (float) Math.sin(head) * 0.2f, 1, z + (float) Math.cos(head) * 0.2f, 0.4f, 0xFFFFFFFF);
			float sway = sways ? (float) Math.sin((tick + partialTick) * 0.3f) * 0.1f : 0;
			float swing = walking ? (float) Math.sin((tick + partialTick) * 1.7f) * 0.3f : 0;
			box(body, x + 0.5f + sway, 0.6f + swing, z, 0.2f, 0xFFFFFFFF);
			if (holding != 0)
				box(held, x + 0.5f, 0.4f, z + 0.2f, 0.1f, 0xFF000000 | holding * 0x10305);
		}
	}

	/** One face of a box (enough for a quad that moves with it). */
	private static void box(VertexConsumer lane, float x, float y, float z, float size, int argb) {
		float[][] corners = {{x, y, z}, {x, y, z + size}, {x + size, y, z + size}, {x + size, y, z}};
		for (float[] corner : corners)
			lane.addVertex(corner[0], corner[1], corner[2], argb, corner[0] * 0.1f % 1, corner[2] * 0.1f % 1, 0, 0xF000F0, 0, 1, 0);
	}

	private static byte[] bytes(ShapeWriter writer, int quads) {
		byte[] out = new byte[quads * (ShapeWriter.QUAD_BYTES + ShapeLooks.BYTES)];
		writer.corners().get(0, out, 0, quads * ShapeWriter.QUAD_BYTES);
		writer.looks().get(0, out, quads * ShapeWriter.QUAD_BYTES, quads * ShapeLooks.BYTES);
		return out;
	}

	/** The way it was: every creature drawn again whenever the mark of all of them changed; the last given otherwise. */
	private static final class AsBefore {
		final ShapeWriter writer = new ShapeWriter(4096);
		long taken = Long.MIN_VALUE;
		byte[] given = new byte[0];
		int draws;

		byte[] frame(List<Creature> creatures, float partialTick, ShapeWriter.Textures textures, int generation) {
			long all = 17 * 31 + generation;
			for (Creature creature : creatures)
				all = all * 31 + creature.mark(partialTick);
			if (all == taken)
				return given;
			taken = all;
			writer.begin(textures);
			for (Creature creature : creatures) {
				writer.thing();
				creature.draw(writer, partialTick);
				draws++;
			}
			given = bytes(writer, writer.finish());
			return given;
		}
	}

	/** As EntityCapture does it now: taken when the mark of all of them changed, the unchanged copied. */
	private static final class AsNow {
		final ShapeWriter writer = new ShapeWriter(4096, true);
		final ReusedShapes reused = new ReusedShapes(writer);
		long taken = Long.MIN_VALUE;
		byte[] given = new byte[0];
		int draws;

		byte[] frame(List<Creature> creatures, long tick, float partialTick, ShapeWriter.Textures textures, int generation) {
			long all = 17 * 31 + generation;
			for (Creature creature : creatures)
				all = all * 31 + creature.mark(partialTick);
			if (all == taken && !writer.texturesNowKnown(textures))
				return given;
			taken = all;
			writer.begin(textures);
			reused.begin(tick, generation);
			for (Creature creature : creatures) {
				if (reused.reuse(creature, creature.mark(partialTick)))
					continue;
				creature.draw(writer, partialTick);
				draws++;
				reused.drawn();
			}
			int quads = writer.finish();
			reused.finish();
			given = bytes(writer, quads);
			return given;
		}
	}

	@Test
	void whatIsGivenIsWhatDrawingEveryCreatureAgainGaveFrameByFrameAndFewerAreDrawn() {
		Map<Object, TextureMeans> known = new HashMap<>();
		known.put("white", TextureMeans.WHITE);
		known.put("skin", TextureMeans.NONE);
		ShapeWriter.Textures textures = known::get;
		List<Creature> creatures = new ArrayList<>();
		for (int i = 0; i < 8; i++) {
			Creature creature = new Creature();
			creature.x = i * 2;
			creature.z = i % 3;
			creature.head = i * 0.3f;
			creatures.add(creature);
		}
		// a cow walking about, a player whose arms sway, one holding something
		creatures.get(1).walking = true;
		creatures.get(2).sways = true;
		creatures.get(5).holding = 3;
		AsBefore before = new AsBefore();
		AsNow now = new AsNow();
		int generation = 0;
		Creature visitor = new Creature();
		visitor.x = 40;
		// 16 frames a tick at first (a fast frame rate), then 3 (a slow one)
		long tick = 100;
		float partialTick = 0;
		for (int frame = 0; frame < 400; frame++) {
			partialTick += frame < 200 ? 1 / 16f : 1 / 3f;
			if (partialTick >= 1) {
				partialTick -= 1;
				tick++;
				for (Creature creature : creatures)
					creature.tick++;
				creatures.get(1).x += 0.05f;
				// the walking one stops a while
				creatures.get(1).walking = tick % 20 < 15;
			}
			if (frame % 37 == 5)
				creatures.get(4).head += 0.1f;
			// what one holds changes between ticks (as the game applies what the server sends whenever it comes)
			if (frame == 90)
				creatures.get(5).holding = 7;
			if (frame == 130)
				creatures.add(3, visitor);
			if (frame == 170)
				creatures.remove(visitor);
			if (frame == 230) {
				// a texture read again (a resource pack's): every quad written with it is to be written afresh
				known.put("skin", TextureMeans.WHITE);
				generation++;
			}
			byte[] expected = before.frame(creatures, partialTick, textures, generation);
			byte[] given = now.frame(creatures, tick, partialTick, textures, generation);
			assertTrue(java.util.Arrays.equals(expected, given), "frame " + frame + " given as drawing them all gave it");
		}
		// (eight creatures, two of them drawn every frame, the walker and the swayer: at sixteen frames a tick the other six
		// are drawn twice a tick, not sixteen times; at three frames a tick twice, not three times)
		assertTrue(now.draws * 5 < before.draws * 3, "fewer drawn: " + now.draws + " against " + before.draws);
	}

	@Test
	void anUnchangedCreatureIsTriedOnceThenCopiedThroughTheTickAndTheNextAndOneThatSwaysIsDrawnEachTime() {
		ShapeWriter writer = new ShapeWriter(64, true);
		ReusedShapes reused = new ReusedShapes(writer);
		Creature still = new Creature(), swaying = new Creature();
		swaying.sways = true;
		swaying.x = 3;
		ShapeWriter.Textures textures = key -> TextureMeans.WHITE;
		int[][] counts = new int[4][];
		float[] moments = {0.1f, 0.3f, 0.5f, 0.7f};
		for (int frame = 0; frame < 4; frame++) {
			writer.begin(textures);
			reused.begin(7, 0);
			for (Creature creature : List.of(still, swaying))
				if (!reused.reuse(creature, creature.mark(moments[frame]))) {
					creature.draw(writer, moments[frame]);
					reused.drawn();
				}
			writer.finish();
			reused.finish();
			counts[frame] = new int[] {reused.drawnCount(), reused.triedCount(), reused.copiedCount()};
		}
		assertArrayEqualsWith(new int[] {2, 0, 0}, counts[0], "the first frame: both new");
		assertArrayEqualsWith(new int[] {0, 2, 0}, counts[1], "the second: both tried, being unchanged by their marks");
		assertArrayEqualsWith(new int[] {1, 0, 1}, counts[2], "the third: the still one copied, the swaying one drawn");
		assertArrayEqualsWith(new int[] {1, 0, 1}, counts[3], "and so for the rest of the tick");
		// a new tick: its tick is in its mark, so both are drawn; the still one, the same as it was through the last tick,
		// is steady through this one too and copied after without being tried; the swaying one is tried again
		still.tick++;
		swaying.tick++;
		for (int frame = 0; frame < 3; frame++) {
			writer.begin(textures);
			reused.begin(8, 0);
			for (Creature creature : List.of(still, swaying))
				if (!reused.reuse(creature, creature.mark(0.2f + frame * 0.2f))) {
					creature.draw(writer, 0.2f + frame * 0.2f);
					reused.drawn();
				}
			writer.finish();
			reused.finish();
			counts[frame] = new int[] {reused.drawnCount(), reused.triedCount(), reused.copiedCount()};
		}
		assertArrayEqualsWith(new int[] {2, 0, 0}, counts[0], "the new tick: both drawn");
		assertArrayEqualsWith(new int[] {0, 1, 1}, counts[1], "the still one copied at once, the swaying one tried");
		assertArrayEqualsWith(new int[] {1, 0, 1}, counts[2], "and the swaying one drawn from then on");
		// a still one that comes out otherwise at the new tick (it began to turn its head) is to be tried again
		still.tick++;
		still.head += 0.5f;
		int[][] after = new int[2][];
		for (int frame = 0; frame < 2; frame++) {
			writer.begin(textures);
			reused.begin(9, 0);
			if (!reused.reuse(still, still.mark(0.3f + frame * 0.3f))) {
				still.draw(writer, 0.3f + frame * 0.3f);
				reused.drawn();
			}
			writer.finish();
			reused.finish();
			after[frame] = new int[] {reused.drawnCount(), reused.triedCount(), reused.copiedCount()};
		}
		assertArrayEqualsWith(new int[] {1, 0, 0}, after[0], "drawn, not the same as before");
		assertArrayEqualsWith(new int[] {0, 1, 0}, after[1], "so tried, not copied");
	}

	private static void assertArrayEqualsWith(int[] expected, int[] actual, String message) {
		assertEquals(java.util.Arrays.toString(expected), java.util.Arrays.toString(actual), message + " (drawn, tried, copied)");
	}

	@Test
	void quadsWrittenWithATextureNotYetKnownAreNotCopiedButDrawnAgainOnceItIs() {
		Map<Object, TextureMeans> known = new HashMap<>();
		ShapeWriter.Textures textures = known::get;
		ShapeWriter writer = new ShapeWriter(64, true);
		ReusedShapes reused = new ReusedShapes(writer);
		Creature creature = new Creature();
		for (int frame = 0; frame < 3; frame++) {
			writer.begin(textures);
			reused.begin(1, 0);
			if (!reused.reuse(creature, creature.mark(0))) {
				creature.draw(writer, 0);
				reused.drawn();
			}
			writer.finish();
			reused.finish();
			assertEquals(1, reused.drawnCount(), "frame " + frame + ": its skin not known, it is drawn each time it is taken");
			assertTrue(writer.unknown());
			assertEquals(List.of("skin"), writer.unknownTextures());
			assertFalse(writer.texturesNowKnown(textures), "nothing to take it again for");
		}
		known.put("skin", TextureMeans.WHITE);
		known.put("white", TextureMeans.WHITE);
		assertTrue(writer.texturesNowKnown(textures), "its skin is known now: to be taken again");
		writer.begin(textures);
		reused.begin(1, 0);
		assertFalse(reused.reuse(creature, creature.mark(0)), "drawn, not copied");
		creature.draw(writer, 0);
		reused.drawn();
		writer.finish();
		reused.finish();
		assertFalse(writer.unknown());
	}

	@Test
	void whatTheLimitCutOffIsNotCopiedAndWhatIsCopiedPastItIsCutOffAsDrawnQuadsAre() {
		// room for five quads: three creatures of three quads each do not fit
		ShapeWriter writer = new ShapeWriter(5, true);
		ReusedShapes reused = new ReusedShapes(writer);
		List<Creature> creatures = new ArrayList<>();
		for (int i = 0; i < 3; i++) {
			Creature creature = new Creature();
			creature.x = i;
			creatures.add(creature);
		}
		ShapeWriter.Textures textures = key -> TextureMeans.WHITE;
		int[] quads = new int[4];
		for (int frame = 0; frame < 4; frame++) {
			writer.begin(textures);
			reused.begin(1, 0);
			for (Creature creature : creatures)
				if (!reused.reuse(creature, creature.mark(0))) {
					creature.draw(writer, 0);
					reused.drawn();
				}
			quads[frame] = writer.finish();
			reused.finish();
			assertTrue(writer.full(), "frame " + frame);
		}
		assertEquals("[5, 5, 5, 5]", java.util.Arrays.toString(quads), "the first five, every time");
		assertTrue(writer.sameAsLast());
	}

	/**
	 * Block entities as BlockEntityCapture takes them: once a tick, and every frame while what was taken differs from what
	 * was taken before. The way it was, every one was drawn at every such frame; now only the first frame of a tick draws
	 * them all, and the frames between draw only those whose last two drawings differed (ReusedShapes.reuseStill). What the
	 * game changes in its tick (a lid that starts to lift, an animation that starts or stops) comes out the same either way,
	 * frame by frame, and one that sways every frame no longer has the others drawn with it.
	 */
	@Test
	void stillBlockEntitiesAreCopiedBetweenTicksWhileOneSwaysAndWhatIsGivenIsAsBefore() {
		ShapeWriter.Textures textures = key -> TextureMeans.WHITE;
		List<Creature> blocks = new ArrayList<>();
		for (int i = 0; i < 6; i++) {
			Creature block = new Creature();
			block.x = i * 2;
			blocks.add(block);
		}
		// a banner that sways with the time; a chest whose lid lifts for a while from a tick on (it moves by the moment,
		// as a lid does between the tick it was at and the next)
		blocks.get(1).sways = true;
		Creature chest = blocks.get(4);
		ShapeWriter beforeWriter = new ShapeWriter(4096, true), nowWriter = new ShapeWriter(4096, true);
		ReusedShapes reused = new ReusedShapes(nowWriter);
		byte[] givenBefore = new byte[0], givenNow = new byte[0];
		boolean movingBefore = false, movingNow = false;
		long takenBefore = Long.MIN_VALUE, takenNow = Long.MIN_VALUE;
		int drawsBefore = 0, drawsNow = 0;
		long tick = 50;
		float partialTick = 0;
		for (int frame = 0; frame < 300; frame++) {
			partialTick += 1 / 10f;
			if (partialTick >= 1) {
				partialTick -= 1;
				tick++;
				for (Creature block : blocks)
					block.tick++;
				chest.walking = tick % 12 < 4;
				// a block entity's look changed in the tick (a banner dyed anew)
				if (tick == 70)
					blocks.get(5).holding = 2;
			}
			if (movingBefore || tick != takenBefore) {
				beforeWriter.begin(textures);
				for (Creature block : blocks) {
					beforeWriter.thing();
					block.draw(beforeWriter, partialTick);
					drawsBefore++;
				}
				byte[] taken = bytes(beforeWriter, beforeWriter.finish());
				movingBefore = !java.util.Arrays.equals(taken, givenBefore);
				givenBefore = taken;
				takenBefore = tick;
			}
			if (movingNow || tick != takenNow) {
				boolean firstOfTick = tick != takenNow;
				nowWriter.begin(textures);
				reused.begin(tick, 0);
				for (int i = 0; i < blocks.size(); i++) {
					Creature block = blocks.get(i);
					if (reused.reuseStill(block, 0, firstOfTick, i, 0, 0))
						continue;
					block.draw(nowWriter, partialTick);
					drawsNow++;
					reused.drawn();
				}
				int quads = nowWriter.finish();
				reused.finish();
				byte[] taken = bytes(nowWriter, quads);
				movingNow = !java.util.Arrays.equals(taken, givenNow);
				givenNow = taken;
				takenNow = tick;
			}
			assertTrue(java.util.Arrays.equals(givenBefore, givenNow), "frame " + frame + " given as drawing them all gave it");
		}
		// (six, one of them always moving: before, all six at all ten frames of a tick; now six at the first and one or two after)
		assertTrue(drawsNow * 3 < drawsBefore, "fewer drawn: " + drawsNow + " against " + drawsBefore);
	}

	@Test
	void aStillBlockEntityWhoseBlockStateChangesIsDrawnAtOnce() {
		ShapeWriter writer = new ShapeWriter(64, true);
		ReusedShapes reused = new ReusedShapes(writer);
		Creature block = new Creature();
		ShapeWriter.Textures textures = key -> TextureMeans.WHITE;
		int[] drawn = new int[4];
		long[] states = {1, 1, 1, 2};
		for (int frame = 0; frame < 4; frame++) {
			writer.begin(textures);
			reused.begin(1, 0);
			if (!reused.reuseStill(block, states[frame], frame == 0, 0, 0, 0)) {
				block.draw(writer, 0);
				reused.drawn();
			}
			writer.finish();
			reused.finish();
			drawn[frame] = reused.drawnCount();
		}
		// drawn at the first capture of the tick; drawn again to be compared (nothing to compare with the first time);
		// copied; drawn when its block state is another
		assertEquals("[1, 1, 0, 1]", java.util.Arrays.toString(drawn));
	}

	/**
	 * Block entities of a sub-level (BlockEntityCapture, with Sable): copied between ticks as the world's are, but only
	 * while the sub-level's placement is number for number what it was when they were last drawn. Frame by frame what is
	 * given is what drawing every one at every capture gives, as the sub-level stands, moves, stands again, and is turned
	 * back to a placement it had before.
	 */
	@Test
	void subLevelBlockEntitiesAreCopiedOnlyWhileTheirSubLevelStandsWhereItStood() {
		ShapeWriter.Textures textures = key -> TextureMeans.WHITE;
		List<Creature> blocks = new ArrayList<>();
		for (int i = 0; i < 4; i++) {
			Creature block = new Creature();
			block.x = i * 2;
			blocks.add(block);
		}
		ShapeWriter everyWriter = new ShapeWriter(4096, true), nowWriter = new ShapeWriter(4096, true);
		ReusedShapes reused = new ReusedShapes(nowWriter);
		long tick = 10;
		int drawsNow = 0, drawsEvery = 0;
		double[] placement = {1, 0, 0, 5, 0, 1, 0, 0, 0, 0, 1, 0};
		for (int frame = 0; frame < 120; frame++) {
			if (frame % 10 == 0)
				tick++;
			boolean firstOfTick = frame % 10 == 0;
			// standing, then moving along x for a while, then standing; then a placement it had before, with a new array
			if (frame >= 30 && frame < 50)
				placement[3] += 0.25;
			if (frame == 80)
				placement = new double[] {1, 0, 0, 5, 0, 1, 0, 0, 0, 0, 1, 0};
			if (frame == 95)
				placement = placement.clone();
			// (drawn where the sub-level puts it: here only shifted along x)
			everyWriter.begin(textures);
			for (Creature block : blocks) {
				everyWriter.thing();
				float x = block.x;
				block.x = (float) (x + placement[3]);
				block.draw(everyWriter, 0);
				block.x = x;
				drawsEvery++;
			}
			byte[] every = bytes(everyWriter, everyWriter.finish());
			nowWriter.begin(textures);
			reused.begin(tick, 0);
			for (int i = 0; i < blocks.size(); i++) {
				Creature block = blocks.get(i);
				if (reused.reuseStill(block, 0, firstOfTick, i, 0, 0, placement))
					continue;
				float x = block.x;
				block.x = (float) (x + placement[3]);
				block.draw(nowWriter, 0);
				block.x = x;
				drawsNow++;
				reused.drawn();
			}
			int quads = nowWriter.finish();
			reused.finish();
			org.junit.jupiter.api.Assertions.assertArrayEquals(every, bytes(nowWriter, quads), "frame " + frame);
		}
		assertTrue(drawsNow * 2 < drawsEvery, "fewer drawn: " + drawsNow + " against " + drawsEvery);
	}

	@Test
	void aSubLevelBlockEntityIsDrawnWhenItsPlacementChangesAndNotCopiedWithoutOne() {
		ShapeWriter writer = new ShapeWriter(64, true);
		ReusedShapes reused = new ReusedShapes(writer);
		Creature block = new Creature();
		ShapeWriter.Textures textures = key -> TextureMeans.WHITE;
		double[][] placements = {{1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0}, {1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0}, {1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0},
			// turned a hair about its corner: the block's place in its plot is the same, its placement is not
			{1, 0, 1.0e-9, 0, 0, 1, 0, 0, -1.0e-9, 0, 1, 0}, {1, 0, 1.0e-9, 0, 0, 1, 0, 0, -1.0e-9, 0, 1, 0}, null};
		int[] drawn = new int[placements.length];
		for (int frame = 0; frame < placements.length; frame++) {
			writer.begin(textures);
			reused.begin(1, 0);
			if (!reused.reuseStill(block, 1, frame == 0, 0, 0, 0, placements[frame])) {
				block.draw(writer, 0);
				reused.drawn();
			}
			writer.finish();
			reused.finish();
			drawn[frame] = reused.drawnCount();
		}
		// drawn at the first capture; drawn again to compare; copied; drawn when turned; drawn again to compare (nothing to
		// compare with at the new placement); drawn when given as one of the world's, with no placement
		assertEquals("[1, 1, 0, 1, 1, 1]", java.util.Arrays.toString(drawn));
	}

	@Test
	void forgottenEverythingIsDrawn() {
		ShapeWriter writer = new ShapeWriter(64, true);
		ReusedShapes reused = new ReusedShapes(writer);
		Creature creature = new Creature();
		ShapeWriter.Textures textures = key -> TextureMeans.WHITE;
		for (int frame = 0; frame < 3; frame++) {
			if (frame == 2)
				reused.forget();
			writer.begin(textures);
			reused.begin(1, 0);
			if (!reused.reuse(creature, creature.mark(0))) {
				creature.draw(writer, 0);
				reused.drawn();
			}
			writer.finish();
			reused.finish();
		}
		assertEquals(1, reused.drawnCount(), "after forgetting, drawn as new");
	}

	/**
	 * Made anew over the same writer, as EntityCapture and BlockEntityCapture make it with each tracer (review TD18), it
	 * draws and copies, frame by frame, exactly as one that is forgotten does, and gives the same bytes.
	 */
	@Test
	void madeAnewItDoesAsOneForgotten() {
		ShapeWriter forgottenWriter = new ShapeWriter(64, true), madeWriter = new ShapeWriter(64, true);
		ReusedShapes forgotten = new ReusedShapes(forgottenWriter), made = new ReusedShapes(madeWriter);
		Creature creature = new Creature();
		ShapeWriter.Textures textures = key -> TextureMeans.WHITE;
		for (int frame = 0; frame < 10; frame++) {
			creature.tick = frame / 2;
			creature.walking = frame >= 6;
			if (frame == 3 || frame == 7) {
				forgotten.forget();
				made = new ReusedShapes(madeWriter);
			}
			ShapeWriter[] writers = {forgottenWriter, madeWriter};
			ReusedShapes[] reused = {forgotten, made};
			int[] drawn = new int[2];
			byte[][] given = new byte[2][];
			for (int i = 0; i < 2; i++) {
				writers[i].begin(textures);
				reused[i].begin(creature.tick, 0);
				if (!reused[i].reuse(creature, creature.mark(0.5f))) {
					creature.draw(writers[i], 0.5f);
					reused[i].drawn();
				}
				int quads = writers[i].finish();
				reused[i].finish();
				drawn[i] = reused[i].drawnCount();
				given[i] = bytes(writers[i], quads);
			}
			assertEquals(drawn[0], drawn[1], "drawn alike at frame " + frame);
			org.junit.jupiter.api.Assertions.assertArrayEquals(given[0], given[1], "the same bytes at frame " + frame);
		}
	}

	@Test
	void aThingWhoseDrawingThrewIsTakenBackAndTheOthersAreKept() {
		// (review INT-3: one renderer that throws used to take every thing's shape away for the session)
		ShapeWriter writer = new ShapeWriter(64, true);
		ReusedShapes reused = new ReusedShapes(writer);
		Creature before = new Creature(), broken = new Creature(), after = new Creature();
		broken.x = 3;
		after.x = 6;
		ShapeWriter.Textures textures = key -> TextureMeans.WHITE;
		writer.begin(textures);
		reused.begin(1, 0);
		assertFalse(reused.reuse(before, before.mark(0)));
		before.draw(writer, 0);
		reused.drawn();
		int kept = writer.quads();
		assertFalse(reused.reuse(broken, broken.mark(0)));
		// two whole quads and one corner of a third, and then its renderer throws
		VertexConsumer lane = writer.lane("body", "skin");
		box(lane, 3, 0, 0, 1, 0xFFFFFFFF);
		box(lane, 3, 1, 0, 1, 0xFFFFFFFF);
		lane.addVertex(3, 2, 0, 0xFFFFFFFF, 0, 0, 0, 0xF000F0, 0, 1, 0);
		reused.failed();
		assertEquals(kept, writer.quads(), "what it wrote is taken back");
		assertFalse(reused.reuse(after, after.mark(0)));
		after.draw(writer, 0);
		reused.drawn();
		int quads = writer.finish();
		reused.finish();
		assertTrue(reused.hasQuads(before));
		assertFalse(reused.hasQuads(broken));
		assertTrue(reused.hasQuads(after));

		// the same as drawing the two others alone: not a corner of the broken one is left, nor does it bend their layers
		ShapeWriter alone = new ShapeWriter(64);
		alone.begin(textures);
		before.draw(alone, 0);
		alone.thing();
		after.draw(alone, 0);
		assertEquals(quads, alone.finish());
		assertTrue(java.util.Arrays.equals(bytes(alone, quads), bytes(writer, quads)));

		// given again unchanged, it is drawn afresh, not copied from a capture it is not in
		writer.begin(textures);
		reused.begin(1, 0);
		reused.reuse(before, before.mark(0));
		assertFalse(reused.reuse(broken, broken.mark(0)));
	}

	/**
	 * The runs of the block entities that changed lately (ReusedShapes.keepLately; work list INT-4), as BlockEntityCapture
	 * gives them to the tracer to be kept apart: a near banner swaying is in them at every capture, as is a far one drawn
	 * once in four ticks while the window is longer than that; still ones are in them only while they are new, and then
	 * never; and the runs are where those things' quads are in what is given, side by side ones as one.
	 */
	@Test
	void theRunsOfThoseThatChangedLatelyAreTheSwayingAndNeverTheStill() {
		ShapeWriter.Textures textures = key -> TextureMeans.WHITE;
		ShapeWriter writer = new ShapeWriter(4096, true);
		ReusedShapes reused = new ReusedShapes(writer);
		reused.keepLately(8);
		// a chest, a banner near, a sign, a banner far, and another far banner beside it
		Creature[] blocks = new Creature[5];
		for (int i = 0; i < blocks.length; i++) {
			blocks[i] = new Creature();
			blocks[i].x = i * 2;
		}
		blocks[1].sways = blocks[3].sways = blocks[4].sways = true;
		boolean[] far = {false, false, false, true, true};
		long tick = 50, taken = Long.MIN_VALUE;
		float partialTick = 0;
		for (int frame = 0; frame < 300; frame++) {
			partialTick += 1 / 10f;
			if (partialTick >= 1) {
				partialTick -= 1;
				tick++;
				for (Creature block : blocks)
					block.tick++;
			}
			boolean firstOfTick = tick != taken;
			taken = tick;
			writer.begin(textures);
			reused.begin(tick, 0, 0, 0, 0, 10, false);
			int[] from = new int[blocks.length];
			for (int i = 0; i < blocks.length; i++) {
				from[i] = writer.quads();
				boolean copied = far[i] ? reused.reuseMoved(blocks[i], 0, 4, i, 0, 0, 0) : reused.reuseStill(blocks[i], 0, firstOfTick, i, 0, 0);
				if (copied)
					continue;
				blocks[i].draw(writer, partialTick);
				reused.drawn();
			}
			int quads = writer.finish();
			reused.finish();
			int[] runs = java.util.Arrays.copyOf(reused.lately(), reused.latelyRuns() * 2);
			if (tick < 50 + 8) {
				// (all new at first: everything changed lately)
				assertTrue(java.util.Arrays.equals(new int[] {0, quads}, runs), "frame " + frame + ": all new, " + java.util.Arrays.toString(runs));
				continue;
			}
			// the near banner, and the two far ones side by side as one run; not the chest nor the sign
			assertTrue(java.util.Arrays.equals(new int[] {from[1], from[2] - from[1], from[3], quads - from[3]}, runs),
				"frame " + frame + ": " + java.util.Arrays.toString(runs));
		}
		// with the window shorter than the far ones' time between draws, they are in the runs only now and then
		ShapeWriter shortWriter = new ShapeWriter(4096, true);
		ReusedShapes shortWindow = new ReusedShapes(shortWriter);
		shortWindow.keepLately(2);
		int withFar = 0, without = 0;
		for (long t = 0; t < 40; t++) {
			shortWriter.begin(textures);
			shortWindow.begin(t, 0, 0, 0, 0, 10, false);
			blocks[3].tick = (int) t;
			if (!shortWindow.reuseMoved(blocks[3], 0, 4, 3, 0, 0, 0)) {
				blocks[3].draw(shortWriter, 0);
				shortWindow.drawn();
			}
			shortWriter.finish();
			shortWindow.finish();
			if (t >= 8) {
				if (shortWindow.latelyRuns() > 0)
					withFar++;
				else
					without++;
			}
		}
		assertTrue(withFar > 0 && without > 0, withFar + " with, " + without + " without");
	}
}
