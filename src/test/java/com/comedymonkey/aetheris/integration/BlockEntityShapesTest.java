package com.comedymonkey.aetheris.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import org.junit.jupiter.api.Test;

/**
 * The parts of giving block entities to the ray tracer (BlockEntityCapture) that need no game running: which render
 * types are shapes that stop light, how corners are written down, and when the shapes are taken again and given anew.
 */
class BlockEntityShapesTest {
	/** The render types of solid things are kept; light, writing, overlays and the End portal's surfaces are not. */
	@Test
	void onlySolidShapesCastShadows() {
		// what chests, signs, beds, banners, bells and blocks drawn by a renderer are drawn with
		for (String solid : new String[] {"entity_solid", "entity_cutout", "entity_cutout_no_cull", "entity_cutout_no_cull_z_offset", "entity_smooth_cutout",
			"entity_translucent", "entity_translucent_cull", "item_entity_translucent_cull", "entity_no_outline", "armor_cutout_no_cull", "solid", "cutout_mipped",
			"cutout", "translucent", "translucent_moving_block", "some_mod:its_own"})
			assertTrue(ShapeKinds.castsShadow(solid), solid);
		for (String light : new String[] {"beacon_beam", "end_portal", "end_gateway", "lightning", "dragon_rays", "dragon_rays_depth", "text", "text_intensity",
			"text_see_through", "text_background", "text_polygon_offset", "glint", "glint_translucent", "entity_glint", "entity_glint_direct", "armor_entity_glint",
			"eyes", "breeze_eyes", "energy_swirl", "breeze_wind", "crumbling", "entity_shadow", "leash", "water_mask"})
			assertFalse(ShapeKinds.castsShadow(light), light);
		assertTrue(ShapeKinds.castsShadow(null), "a type with no name is kept");
	}

	/** Corners go down three floats each, four to a quad; past the limit nothing more is kept, and a cut-off quad is not counted. */
	@Test
	void cornersAreWrittenFourToAQuadUpToTheLimit() {
		CornerWriter writer = new CornerWriter(2);
		for (int i = 0; i < 4; i++)
			writer.addVertex(i, i + 0.5f, -i).setColor(1, 2, 3, 4).setUv(0.1f, 0.2f).setUv1(1, 2).setUv2(3, 4).setNormal(0, 1, 0);
		assertEquals(1, writer.quads());
		assertFalse(writer.full());
		assertEquals(3f, writer.corners().getFloat(3 * 12));
		assertEquals(3.5f, writer.corners().getFloat(3 * 12 + 4));
		assertEquals(-3f, writer.corners().getFloat(3 * 12 + 8));
		for (int i = 0; i < 7; i++)
			writer.addVertex(9, 9, 9);
		assertEquals(2, writer.quads(), "eight corners kept of eleven");
		assertTrue(writer.full());
		writer.clear();
		assertEquals(0, writer.quads());
		assertFalse(writer.full());
		writer.addVertex(1, 1, 1).addVertex(1, 1, 1).addVertex(1, 1, 1);
		assertEquals(0, writer.quads(), "three corners are no quad");

		CornerWriter nothing = new CornerWriter(0);
		nothing.addVertex(1, 2, 3);
		assertEquals(0, nothing.quads());
	}

	private static ByteBuffer shapes(float... values) {
		ByteBuffer bytes = ByteBuffer.allocateDirect(Math.max(values.length * 4, 4)).order(ByteOrder.nativeOrder());
		for (int i = 0; i < values.length; i++)
			bytes.putFloat(i * 4, values[i]);
		return bytes;
	}

	/** Taken once a tick; given to the tracer only when they differ; while they keep differing, taken every frame. */
	@Test
	void shapesAreTakenEachTickAndEveryFrameWhileTheyChange() {
		CaptureSchedule schedule = new CaptureSchedule(64);
		assertTrue(schedule.due(10), "nothing taken yet");
		assertTrue(schedule.taken(10, shapes(1, 2, 3), 12), "the first are new");
		// (they differed from nothing, so they are taken again the next frame, to see whether they are still changing)
		assertTrue(schedule.due(10));
		assertFalse(schedule.taken(10, shapes(1, 2, 3), 12), "the same again: not given again");
		assertFalse(schedule.due(10), "standing still: not again within the tick");
		assertTrue(schedule.due(11), "a new tick");

		// a lid begins to lift: new each frame until it stops
		assertTrue(schedule.taken(11, shapes(1, 2, 4), 12));
		assertTrue(schedule.due(11));
		assertTrue(schedule.taken(11, shapes(1, 2, 5), 12));
		assertTrue(schedule.due(11));
		assertFalse(schedule.taken(11, shapes(1, 2, 5), 12));
		assertFalse(schedule.due(11));

		// fewer of them, or none at all, is a change too
		assertTrue(schedule.taken(12, shapes(1, 2, 5), 8));
		assertTrue(schedule.taken(12, shapes(), 0));
		assertFalse(schedule.taken(13, shapes(), 0), "still none");

		// forgetting makes the next ones new, whatever they are
		schedule.forget();
		assertTrue(schedule.due(13));
		assertTrue(schedule.taken(13, shapes(), 0), "none counts as new for a new tracer");
	}
}
