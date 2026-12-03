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
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;

import net.minecraft.client.model.CowModel;
import net.minecraft.client.model.geom.LayerDefinitions;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.renderer.texture.OverlayTexture;

/**
 * Far creatures (ReusedShapes.reuseMoved, as EntityCapture uses it beyond its NEAR): drawn when due, new or changed, as
 * drawing them gives them, byte for byte; moved rigidly between, to where a redraw of a creature that only walked and turned
 * would put them; the draws spread by the budget; a texture become known, or a change of looks, drawn that frame.
 */
class FarShapesTest {
	private static final CowModel<net.minecraft.world.entity.Entity> COW = new CowModel<>(LayerDefinitions.createRoots().get(ModelLayers.COW).bakeRoot());

	/** A far creature: where it is in the world, which way its body faces, and what it looks like. */
	private static final class Far {
		double x, y = 64, z;
		float yaw;
		long changes = 1;
		Object texture = "skin";

		/** Drawn as LivingEntityRenderer draws one, relative to the anchor: moved there, turned by 180 less its yaw, flipped, raised. */
		void draw(ShapeWriter writer, double anchorX, double anchorY, double anchorZ) {
			PoseStack pose = new PoseStack();
			pose.translate(x - anchorX, y - anchorY, z - anchorZ);
			pose.mulPose(com.mojang.math.Axis.YP.rotationDegrees(180 - yaw));
			pose.scale(-1, -1, 1);
			pose.translate(0, -1.501f, 0);
			COW.renderToBuffer(pose, writer.lane("cow", texture), 0xF000F0, OverlayTexture.NO_OVERLAY, -1);
		}
	}

	/** One capture of far creatures, as EntityCapture takes it. @return whether each was drawn (not moved) */
	private static boolean[] capture(ShapeWriter writer, ReusedShapes reused, List<Far> creatures, long tick, double anchorX, double anchorY, double anchorZ, int budget,
		ShapeWriter.Textures textures, int everyTicks) {
		boolean texturesNew = writer.texturesNowKnown(textures);
		writer.begin(textures);
		reused.begin(tick, 0, anchorX, anchorY, anchorZ, budget, texturesNew);
		boolean[] drawn = new boolean[creatures.size()];
		for (int i = 0; i < creatures.size(); i++) {
			Far creature = creatures.get(i);
			if (reused.reuseMoved(creature, creature.changes, everyTicks, creature.x, creature.y, creature.z, creature.yaw))
				continue;
			creature.draw(writer, anchorX, anchorY, anchorZ);
			reused.drawn();
			drawn[i] = true;
		}
		writer.finish();
		reused.finish();
		return drawn;
	}

	/** What drawing them all now gives. */
	private static ShapeWriter drawnAll(List<Far> creatures, double anchorX, double anchorY, double anchorZ, ShapeWriter.Textures textures) {
		ShapeWriter writer = new ShapeWriter(4096);
		writer.begin(textures);
		for (Far creature : creatures) {
			writer.thing();
			creature.draw(writer, anchorX, anchorY, anchorZ);
		}
		writer.finish();
		return writer;
	}

	@Test
	void drawnWhenDueAsDrawingGivesItAndMovedBetweenToWhereARedrawWouldPutIt() {
		ShapeWriter.Textures textures = key -> TextureMeans.WHITE;
		ShapeWriter writer = new ShapeWriter(4096, true);
		ReusedShapes reused = new ReusedShapes(writer);
		Far cow = new Far();
		cow.x = 140.5;
		cow.z = -60.25;
		cow.yaw = 30;
		List<Far> creatures = List.of(cow);
		double anchorX = 128, anchorY = 64, anchorZ = -64;
		long tick = 10;
		float biggest = 0;
		for (int frame = 0; frame < 24; frame++) {
			if (frame % 8 == 0 && frame > 0)
				tick++;
			// (the camera crosses into another cell half way: the anchor moves, and what is moved is carried with it)
			if (frame == 12)
				anchorX = 192;
			boolean[] drawn = capture(writer, reused, creatures, tick, anchorX, anchorY, anchorZ, 1, textures, 1);
			ShapeWriter expected = drawnAll(creatures, anchorX, anchorY, anchorZ, textures);
			int quads = expected.quads();
			assertEquals(quads, writer.quads(), "frame " + frame);
			assertEquals(frame % 8 == 0, drawn[0], "frame " + frame + ": drawn at each new tick (it is due), moved between");
			for (int i = 0; i < quads * 12; i++) {
				float difference = Math.abs(writer.corners().getFloat(i * 4) - expected.corners().getFloat(i * 4));
				if (drawn[0])
					assertEquals(0, difference, "frame " + frame + ": drawn, the very bytes");
				biggest = Math.max(biggest, difference);
			}
			for (int quad = 0; quad < quads; quad++)
				assertEquals(expected.looks().getInt(quad * ShapeLooks.BYTES), writer.looks().getInt(quad * ShapeLooks.BYTES), "the colours as drawn");
			// it walks, and turns its body
			cow.x += 0.13;
			cow.z -= 0.07;
			cow.y += 0.01;
			cow.yaw += 4.5f;
		}
		assertTrue(biggest < 1e-4f, "moved where a redraw puts it, to a ten-thousandth of a block: " + biggest);
		assertTrue(biggest > 0, "(and moved, not drawn)");
	}

	@Test
	void aCreatureThatLooksOtherwiseIsDrawnThatFrameWhateverTheBudget() {
		ShapeWriter.Textures textures = key -> TextureMeans.WHITE;
		ShapeWriter writer = new ShapeWriter(4096, true);
		ReusedShapes reused = new ReusedShapes(writer);
		Far cow = new Far();
		cow.x = 200;
		List<Far> creatures = List.of(cow);
		assertTrue(capture(writer, reused, creatures, 1, 192, 64, 0, 0, textures, 4)[0], "new: drawn, though the budget is nothing");
		assertFalse(capture(writer, reused, creatures, 1, 192, 64, 0, 0, textures, 4)[0], "the same: moved");
		cow.changes = 2;
		assertTrue(capture(writer, reused, creatures, 1, 192, 64, 0, 0, textures, 4)[0], "dyed, hurt, given a helmet: drawn that frame");
		assertFalse(capture(writer, reused, creatures, 2, 192, 64, 0, 0, textures, 4)[0], "not due for four ticks");
		assertFalse(capture(writer, reused, creatures, 5, 192, 64, 0, 0, textures, 4)[0], "due, but no budget: moved");
		assertTrue(capture(writer, reused, creatures, 5, 192, 64, 0, 1, textures, 4)[0], "due, and budget: drawn");
	}

	@Test
	void theDrawsDueAreSpreadOverTheFramesByTheBudget() {
		ShapeWriter.Textures textures = key -> TextureMeans.WHITE;
		ShapeWriter writer = new ShapeWriter(8192, true);
		ReusedShapes reused = new ReusedShapes(writer);
		List<Far> creatures = new ArrayList<>();
		for (int i = 0; i < 30; i++) {
			Far cow = new Far();
			cow.x = 100 + i * 3;
			creatures.add(cow);
		}
		capture(writer, reused, creatures, 1, 64, 64, 0, 4, textures, 1);
		// a new tick: all thirty are due, four a frame drawn, the rest moved
		int[] drawnEachFrame = new int[9];
		for (int frame = 0; frame < 9; frame++) {
			boolean[] drawn = capture(writer, reused, creatures, 2, 64, 64, 0, 4, textures, 1);
			for (boolean one : drawn)
				drawnEachFrame[frame] += one ? 1 : 0;
			assertEquals(30 - drawnEachFrame[frame], reused.movedCount());
		}
		assertEquals("[4, 4, 4, 4, 4, 4, 4, 2, 0]", java.util.Arrays.toString(drawnEachFrame), "thirty in eight frames, four at most a frame");
	}

	@Test
	void aFarCreatureWithATextureNotYetKnownIsMovedGreyAndDrawnOnceItIsKnown() {
		Map<Object, TextureMeans> known = new HashMap<>();
		ShapeWriter.Textures textures = known::get;
		ShapeWriter writer = new ShapeWriter(4096, true);
		ReusedShapes reused = new ReusedShapes(writer);
		Far squid = new Far();
		squid.x = 150;
		List<Far> creatures = List.of(squid);
		assertTrue(capture(writer, reused, creatures, 1, 128, 64, 0, 0, textures, 1)[0]);
		assertTrue(writer.unknown());
		for (int frame = 0; frame < 3; frame++) {
			squid.x += 0.1;
			assertFalse(capture(writer, reused, creatures, 1, 128, 64, 0, 0, textures, 1)[0], "not known: moved, grey, not drawn every frame for it");
		}
		known.put("skin", TextureMeans.WHITE);
		assertTrue(capture(writer, reused, creatures, 1, 128, 64, 0, 0, textures, 1)[0], "known now: drawn that frame");
		assertFalse(writer.unknown());
	}

	/**
	 * A far thing that has not moved (a block entity across the street, a creature standing still) is copied as the very
	 * bytes it was drawn as, capture after capture, so that what compares captures (CaptureSchedule) sees no change; drawn
	 * again when due, or at once when it looks otherwise (its block state). A block entity near is drawn every time.
	 */
	@Test
	void aFarThingThatHasNotMovedIsCopiedAsTheVeryBytesAndANearOneDrawnEachTime() {
		ShapeWriter.Textures textures = key -> TextureMeans.WHITE;
		ShapeWriter writer = new ShapeWriter(4096, true);
		ReusedShapes reused = new ReusedShapes(writer);
		Far lamp = new Far(), sign = new Far();
		lamp.x = 170.5;
		lamp.z = 3.25;
		sign.x = 10;
		for (int frame = 0; frame < 40; frame++) {
			long tick = frame / 8;
			writer.begin(textures);
			reused.begin(tick, 0, 128, 64, 0, 1, false);
			reused.drawNext(sign, sign.changes, sign.x, sign.y, sign.z, 0);
			sign.draw(writer, 128, 64, 0);
			reused.drawn();
			boolean moved = reused.reuseMoved(lamp, lamp.changes, 4, lamp.x, lamp.y, lamp.z, 0);
			if (!moved) {
				lamp.draw(writer, 128, 64, 0);
				reused.drawn();
			}
			writer.finish();
			reused.finish();
			assertEquals(1, reused.drawnCount() - (moved ? 0 : 1), "frame " + frame + ": the near one drawn");
			assertEquals(frame == 0 || frame == 32, !moved, "frame " + frame + ": the far one drawn when new and when due, four ticks on");
			if (frame > 0)
				assertTrue(writer.sameAsLast(), "frame " + frame + ": the same bytes as the last capture");
		}
		lamp.changes = 99;
		writer.begin(textures);
		reused.begin(5, 0, 128, 64, 0, 0, false);
		assertFalse(reused.reuseMoved(lamp, lamp.changes, 4, lamp.x, lamp.y, lamp.z, 0), "its block state changed: drawn at once");
	}

	@Test
	void aNearCreatureGoingFarIsMovedFromWhereItWasDrawnAndOneComingNearIsDrawn() {
		ShapeWriter.Textures textures = key -> TextureMeans.WHITE;
		ShapeWriter writer = new ShapeWriter(4096, true);
		ReusedShapes reused = new ReusedShapes(writer);
		Far cow = new Far();
		cow.x = 30;
		// near: drawn
		writer.begin(textures);
		reused.begin(1, 0, 0, 64, 0, 0, false);
		assertFalse(reused.reuse(cow, 77, cow.changes, cow.x, cow.y, cow.z, cow.yaw));
		cow.draw(writer, 0, 64, 0);
		reused.drawn();
		writer.finish();
		reused.finish();
		// far the next frame: moved from there
		cow.x = 33;
		assertFalse(capture(writer, reused, List.of(cow), 1, 0, 64, 0, 0, textures, 1)[0], "moved, not drawn");
		ShapeWriter expected = drawnAll(List.of(cow), 0, 64, 0, textures);
		assertEquals(expected.corners().getFloat(0), writer.corners().getFloat(0), 1e-4f);
		// near again, with the mark it had: drawn, not copied (its quads were last moved)
		writer.begin(textures);
		reused.begin(1, 0, 0, 64, 0, 0, false);
		assertFalse(reused.reuse(cow, 77, cow.changes, cow.x, cow.y, cow.z, cow.yaw), "drawn");
		cow.draw(writer, 0, 64, 0);
		reused.drawn();
		writer.finish();
		reused.finish();
	}

	/** One capture of a near creature past the near draws' bound (review INT-5). @return whether it was drawn (not moved or copied) */
	private static boolean pastBudget(ShapeWriter writer, ReusedShapes reused, Far cow, long tick, long mark, ShapeWriter.Textures textures) {
		writer.begin(textures);
		reused.begin(tick, 0, 0, 64, 0, 0, false);
		boolean drawn = !reused.reuseOverBudget(cow, mark, cow.changes, 1, cow.x, cow.y, cow.z, cow.yaw);
		if (drawn) {
			cow.draw(writer, 0, 64, 0);
			reused.drawn();
		}
		writer.finish();
		reused.finish();
		return drawn;
	}

	@Test
	void aNearCreaturePastTheBudgetIsMovedForATickOrTwoAndDrawnWhenItLooksOtherwiseOrThatIsUp() {
		ShapeWriter.Textures textures = key -> TextureMeans.WHITE;
		ShapeWriter writer = new ShapeWriter(4096, true);
		ReusedShapes reused = new ReusedShapes(writer);
		Far cow = new Far();
		cow.x = 10;
		assertTrue(pastBudget(writer, reused, cow, 5, 1, textures), "new: drawn whatever the bound");
		// it walks and turns (its mark changes every frame): moved, where a redraw would put its body
		cow.x = 10.3;
		cow.yaw = 12;
		assertFalse(pastBudget(writer, reused, cow, 5, 2, textures), "moved");
		ShapeWriter expected = drawnAll(List.of(cow), 0, 64, 0, textures);
		for (int i = 0; i < expected.quads() * 12; i++)
			assertEquals(expected.corners().getFloat(i * 4), writer.corners().getFloat(i * 4), 1e-4f);
		cow.x = 10.6;
		assertFalse(pastBudget(writer, reused, cow, 6, 3, textures), "a tick after its drawing: still moved");
		cow.x = 10.9;
		assertTrue(pastBudget(writer, reused, cow, 7, 4, textures), "two ticks after: drawn whatever the bound");
		cow.x = 11.2;
		assertFalse(pastBudget(writer, reused, cow, 7, 5, textures), "moved again");
		cow.changes = 2;
		assertTrue(pastBudget(writer, reused, cow, 7, 6, textures), "it looks otherwise (hurt, say): drawn at once");
	}
}
