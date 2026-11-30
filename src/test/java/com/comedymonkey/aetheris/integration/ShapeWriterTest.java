package com.comedymonkey.aetheris.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.terrain.ShapeLooks;
import com.mojang.blaze3d.vertex.VertexConsumer;

/**
 * How what renderers draw is written down for the ray tracer (ShapeWriter): quads gathered a render type at a time, how
 * each looks (its texture's mean colour where it shows it, times its vertices' colour, its light, which way it faces),
 * quads mostly holes left out, and the layers a thing is drawn in set apart. No game is needed: the textures are made
 * here.
 */
class ShapeWriterTest {
	/** A texture of {@code width} by {@code height} texels, each given by {@code texel(x, y)} as 0xAABBGGRR. */
	private static TextureMeans texture(int width, int height, java.util.function.IntBinaryOperator texel) {
		ByteBuffer rgba = ByteBuffer.allocateDirect(width * height * 4).order(ByteOrder.LITTLE_ENDIAN);
		for (int y = 0; y < height; y++)
			for (int x = 0; x < width; x++)
				rgba.putInt((y * width + x) * 4, texel.applyAsInt(x, y));
		return TextureMeans.of(rgba, width, height);
	}

	/** The textures a test's lanes look up, by name; a name not there is not known yet. */
	private static ShapeWriter.Textures textures(Map<String, TextureMeans> known) {
		return key -> known.get((String) key);
	}

	/** A quad facing up (+y), its corners wound counter-clockwise seen from above, at height {@code y}, with its texture places from (u0, v0) to (u1, v1). */
	private static void upQuad(VertexConsumer lane, float y, float u0, float v0, float u1, float v1, int argb, int light) {
		float[][] corners = {{0, y, 0}, {0, y, 1}, {1, y, 1}, {1, y, 0}};
		float[][] places = {{u0, v0}, {u0, v1}, {u1, v1}, {u1, v0}};
		for (int i = 0; i < 4; i++)
			lane.addVertex(corners[i][0], corners[i][1], corners[i][2]).setColor(argb).setUv(places[i][0], places[i][1]).setOverlay(0).setLight(light)
				.setNormal(0, 1, 0);
	}

	private static int colourOf(ShapeWriter writer, int quad) {
		return writer.looks().getInt(quad * ShapeLooks.BYTES);
	}

	private static int facingOf(ShapeWriter writer, int quad) {
		return writer.looks().getInt(quad * ShapeLooks.BYTES + 4);
	}

	@Test
	void aQuadLooksLikeItsTextureWhereItShowsItTimesItsVerticesColourInTheLightItIsDrawnIn() {
		// a texture red on the left half and blue on the right
		TextureMeans halves = texture(16, 16, (x, y) -> x < 8 ? 0xFF0000FF : 0xFFFF0000);
		ShapeWriter writer = new ShapeWriter(8);
		writer.begin(textures(Map.of("halves", halves)));
		VertexConsumer lane = writer.lane("entity_cutout", "halves");
		// the left half, drawn white, in block light 7 and sky light 12 (the game's packed light: block << 4, sky << 20)
		upQuad(lane, 0, 0, 0, 0.5f, 1, 0xFFFFFFFF, 7 << 4 | 12 << 20);
		// the right half, drawn half grey
		upQuad(lane, 0, 0.5f, 0, 1, 1, 0xFF808080, 15 << 4 | 15 << 20);
		assertEquals(2, writer.finish());
		assertEquals(ShapeLooks.colour(1, 0, 0, 7, 12), colourOf(writer, 0), "red, in the light it was drawn in");
		assertEquals(ShapeLooks.colour(0, 0, 128 / 255f, 15, 15), colourOf(writer, 1), "blue times half grey");
		float[] up = ShapeLooks.unpackFacing(facingOf(writer, 0));
		assertEquals(0, up[0], 1e-3);
		assertEquals(1, up[1], 1e-3, "faces the way it is wound to");
		assertEquals(0, up[2], 1e-3);
		assertFalse(writer.unknown());
	}

	@Test
	void theLastCornersColourAndLightCountThoughTheyAreSetAfterIt() {
		ShapeWriter writer = new ShapeWriter(4);
		writer.begin(textures(Map.of("white", TextureMeans.WHITE)));
		VertexConsumer lane = writer.lane("type", "white");
		float[][] corners = {{0, 0, 0}, {0, 0, 1}, {1, 0, 1}, {1, 0, 0}};
		for (int i = 0; i < 4; i++)
			lane.addVertex(corners[i][0], corners[i][1], corners[i][2]).setColor(i == 3 ? 0xFF000000 : 0xFFFFFFFF).setLight(i == 3 ? 15 << 20 : 0);
		assertEquals(1, writer.finish());
		// three white corners and one black: three quarters white; the sky light is the most of the corners'
		assertEquals(ShapeLooks.colour(191.25f / 255f * 1, 191.25f / 255f, 191.25f / 255f, 0, 15), colourOf(writer, 0));
	}

	@Test
	void aQuadThatIsMostlyHolesWhereItShowsItsTextureIsLeftOutOnceTheTextureIsKnown() {
		// the outer layer of a player's skin: transparent but for a band one texel high at the top of the face
		TextureMeans overlay = texture(8, 8, (x, y) -> y == 0 ? 0xFF203040 : 0);
		Map<String, TextureMeans> known = new HashMap<>();
		ShapeWriter writer = new ShapeWriter(4);
		writer.begin(textures(known));
		upQuad(writer.lane("entity_translucent", "overlay"), 0, 0, 0, 1, 1, -1, 0);
		assertEquals(1, writer.finish(), "not read yet: kept, whole");
		assertTrue(writer.unknown(), "and the capture is to be taken again");
		assertEquals(ShapeLooks.colour(0.6f, 0.6f, 0.6f, 0, 0), colourOf(writer, 0), "a mid grey meanwhile");

		known.put("overlay", overlay);
		writer.begin(textures(known));
		upQuad(writer.lane("entity_translucent", "overlay"), 0, 0, 0, 1, 1, -1, 0);
		assertEquals(0, writer.finish(), "an eighth covered: left out");
		assertFalse(writer.unknown());
		// the band alone is wholly covered
		upQuad(writer.lane("entity_translucent", "overlay"), 0, 0, 0, 1, 0.125f, -1, 0);
		assertEquals(1, writer.finish());
		assertEquals(ShapeLooks.colour(0x40 / 255f, 0x30 / 255f, 0x20 / 255f, 0, 0), colourOf(writer, 0));
		// and a quad drawn see-through (its vertices' alpha) counts that too
		upQuad(writer.lane("entity_translucent", "overlay"), 0, 0, 0, 1, 0.125f, 0x30FFFFFF, 0);
		assertEquals(1, writer.finish(), "a fifth opaque: left out");
	}

	@Test
	void aRenderTypeWhoseTextureCannotBeKnownIsAMidGreyAndOneWithNoTextureIsItsVerticesColour() {
		ShapeWriter writer = new ShapeWriter(4);
		writer.begin(key -> key == TextureLooks.UNTEXTURED ? TextureMeans.WHITE : null);
		upQuad(writer.lane("some mod's type", null), 0, 0, 0, 1, 1, 0xFF00FF00, 0);
		upQuad(writer.lane("lightning", TextureLooks.UNTEXTURED), 1, 0, 0, 1, 1, 0xFF00FF00, 0);
		assertEquals(2, writer.finish());
		assertEquals(ShapeLooks.colour(0, 0.6f, 0, 0, 0), colourOf(writer, 0), "grey times its green");
		assertEquals(ShapeLooks.colour(0, 1, 0, 0, 0), colourOf(writer, 1), "its own green");
		assertFalse(writer.unknown(), "neither will ever be known better");
	}

	@Test
	void eachRenderTypeHasALaneOfItsOwnSoCornersWrittenToTwoInTurnStayInTheirQuads() {
		ShapeWriter writer = new ShapeWriter(4);
		writer.begin(textures(Map.of("item", TextureMeans.WHITE)));
		VertexConsumer item = writer.lane("item_entity_translucent_cull", "item"), other = writer.lane("entity_cutout", "item");
		assertSame(item, writer.lane("item_entity_translucent_cull", "item"), "the same lane each time for the same type");
		assertNotSame(item, other);
		// corners given to the two in turn, as a renderer drawing to two buffers at once gives them
		float[][] corners = {{0, 0, 0}, {0, 0, 1}, {1, 0, 1}, {1, 0, 0}};
		for (float[] corner : corners) {
			item.addVertex(corner[0], corner[1], corner[2]);
			other.addVertex(corner[0] + 5, corner[1], corner[2]);
		}
		assertEquals(2, writer.finish());
		// (each quad written whole, the item's first, as its lane was the first in the thing: neither moved, see below)
		for (int quad = 0; quad < 2; quad++) {
			float x = writer.corners().getFloat(quad * ShapeWriter.QUAD_BYTES);
			for (int corner = 0; corner < 4; corner++)
				assertEquals(corners[corner][0] + x, writer.corners().getFloat((quad * 4 + corner) * 12), 1e-3, "quad " + quad + ", corner " + corner);
		}
	}

	@Test
	void eachFurtherLayerAThingIsDrawnInIsMovedOutSoThatTheLastDrawnIsMetFirst() {
		ShapeWriter writer = new ShapeWriter(8);
		writer.begin(textures(Map.of("villager", TextureMeans.WHITE, "clothes", TextureMeans.WHITE, "badge", TextureMeans.WHITE)));
		VertexConsumer body = writer.lane("body", "villager"), clothes = writer.lane("clothes", "clothes"), badge = writer.lane("badge", "badge");
		// a villager: its body, then its clothes and its badge over it, the same quad each time
		writer.thing();
		upQuad(body, 0, 0, 0, 1, 1, -1, 0);
		upQuad(clothes, 0, 0, 0, 1, 1, -1, 0);
		upQuad(badge, 0, 0, 0, 1, 1, -1, 0);
		// a second villager, drawn in the same order: its layers are counted afresh
		writer.thing();
		upQuad(body, 0, 0, 0, 1, 1, -1, 0);
		upQuad(clothes, 0, 0, 0, 1, 1, -1, 0);
		assertEquals(5, writer.finish());
		float[] heights = new float[5];
		for (int quad = 0; quad < 5; quad++)
			heights[quad] = writer.corners().getFloat(quad * ShapeWriter.QUAD_BYTES + 4);
		assertEquals(0, heights[0], 0, "the body where it is");
		assertEquals(ShapeWriter.LAYER_STEP, heights[1], 1e-7f, "its clothes a step out, the way they face");
		assertEquals(2 * ShapeWriter.LAYER_STEP, heights[2], 1e-7f, "its badge two");
		assertEquals(0, heights[3], 0, "the next villager's body where it is");
		assertEquals(ShapeWriter.LAYER_STEP, heights[4], 1e-7f);
	}

	@Test
	void pastTheMostQuadsNothingMoreIsWrittenAndTheWriterSaysSo() {
		ShapeWriter writer = new ShapeWriter(2);
		writer.begin(textures(Map.of("t", TextureMeans.WHITE)));
		VertexConsumer lane = writer.lane("type", "t");
		for (int i = 0; i < 3; i++)
			upQuad(lane, i, 0, 0, 1, 1, -1, 0);
		assertEquals(2, writer.finish());
		assertTrue(writer.full());
		assertEquals(1, writer.corners().getFloat(ShapeWriter.QUAD_BYTES + 4), 0, "the first two kept");
		assertEquals(ByteOrder.nativeOrder(), writer.corners().order());
		assertEquals(ByteOrder.nativeOrder(), writer.looks().order());
		assertEquals(2 * ShapeWriter.QUAD_BYTES, writer.corners().capacity());
		assertEquals(2 * ShapeLooks.BYTES, writer.looks().capacity());
	}
}
