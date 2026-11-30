package com.comedymonkey.aetheris.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;

import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.item.ItemEntity;

/**
 * What of the entities is given to the ray tracer (EntityCapture), with the game's own entities and render types, which
 * the unit tests' launcher can make with no world: which entities are in reach, when their shapes are taken again, and
 * what the shape taken from the game's renderers is. The whole of a capture needs the game running (its renderers and
 * its level), and is not run here: these are the parts it is made of.
 */
class EntityCaptureTest {
	private static final ResourceLocation SKIN = ResourceLocation.withDefaultNamespace("textures/entity/armorstand/wood.png");
	private static final double CAMERA_X = 100.5, CAMERA_Y = 70, CAMERA_Z = -40.25;

	private static Object read(Class<?> owner, String name) throws ReflectiveOperationException {
		Field field = owner.getDeclaredField(name);
		field.setAccessible(true);
		return field.get(null);
	}

	private static float reach() throws ReflectiveOperationException {
		return (float) read(AetherisClient.class, "ENTITY_RAY_REACH");
	}

	private static MultiBufferSource source() throws ReflectiveOperationException {
		return (MultiBufferSource) read(EntityCapture.class, "SOURCE");
	}

	private static ByteBuffer quads() throws ReflectiveOperationException {
		return (ByteBuffer) read(EntityCapture.class, "quads");
	}

	private static int vertices() throws ReflectiveOperationException {
		return (int) read(EntityCapture.class, "vertices");
	}

	private static void setVertices(int count) throws ReflectiveOperationException {
		Field field = EntityCapture.class.getDeclaredField("vertices");
		field.setAccessible(true);
		field.setInt(null, count);
	}

	@BeforeEach
	@AfterEach
	void nothingWrittenDown() throws ReflectiveOperationException {
		setVertices(0);
	}

	/** An armour stand where the camera's frame finds it, that was {@code dx, dy, dz} from where it is now a tick ago. */
	private static ArmorStand standAt(double x, double y, double z) {
		ArmorStand stand = new ArmorStand(EntityType.ARMOR_STAND, null);
		stand.setPos(CAMERA_X + x, CAMERA_Y + y, CAMERA_Z + z);
		stand.xOld = stand.getX();
		stand.yOld = stand.getY();
		stand.zOld = stand.getZ();
		// (a living entity is made facing a random way: this one faces south, and did a tick ago)
		stand.setYRot(0);
		stand.yRotO = 0;
		stand.yHeadRot = stand.yHeadRotO = 0;
		return stand;
	}

	private static boolean given(ArmorStand stand, float partialTick) throws ReflectiveOperationException {
		double limit = (double) reach() * reach();
		return EntityCapture.given(stand, partialTick, CAMERA_X, CAMERA_Y, CAMERA_Z, limit);
	}

	@Test
	void entitiesAreGivenOutToSixteenChunksFromTheCameraEveryWayAlike() throws ReflectiveOperationException {
		assertEquals(16 * 16, reach(), "sixteen chunks (the owner: simple shadows for entities over 16 chunks)");
		assertTrue(given(standAt(255.9, 0, 0), 0));
		assertTrue(given(standAt(0, 0, -256), 0), "exactly at the reach is within it");
		assertFalse(given(standAt(256.1, 0, 0), 0));
		assertTrue(given(standAt(0, 250, 0), 0), "up as far as across");
		assertFalse(given(standAt(0, -260, 0), 0));
		// (a ball, not a box: 200 east and 200 south is 283 away)
		assertFalse(given(standAt(200, 0, 200), 0));
		assertTrue(given(standAt(180, 0, 180), 0));
	}

	@Test
	void whereAnEntityIsDrawnThisFrameDecidesNotWhereItWasLastTick() throws ReflectiveOperationException {
		ArmorStand stand = standAt(260, 0, 0);
		stand.xOld = CAMERA_X + 250;
		assertTrue(given(stand, 0.25f), "a quarter of the way from 250 to 260: 252.5 away");
		assertFalse(given(stand, 0.75f), "three quarters: 257.5 away");
	}

	@Test
	void theRoundShadowIsLeftOutForExactlyTheEntitiesGivenThisFrame() throws ReflectiveOperationException {
		double limit = (double) reach() * reach();
		ArmorStand crossing = standAt(260, 0, 0);
		crossing.xOld = CAMERA_X + 250;
		EntityCapture.noFrame();
		assertFalse(EntityCapture.givenThisFrame(standAt(2, 0, 0)), "with nothing given this frame every entity keeps the round shadow");
		// (its place at the tick is beyond the reach, where it is drawn a quarter through the tick is within it: it is
		// given, so the round shadow goes; measured at the tick it would have had both)
		EntityCapture.frame(0.25f, CAMERA_X, CAMERA_Y, CAMERA_Z, limit);
		assertTrue(EntityCapture.givenThisFrame(crossing));
		EntityCapture.frame(0.75f, CAMERA_X, CAMERA_Y, CAMERA_Z, limit);
		assertFalse(EntityCapture.givenThisFrame(crossing));
		EntityCapture.noFrame();
	}

	@Test
	void anInvisibleEntityIsNeverGiven() throws ReflectiveOperationException {
		ArmorStand stand = standAt(2, 0, 0);
		assertTrue(given(stand, 0));
		stand.setInvisible(true);
		assertFalse(given(stand, 0), "an invisible entity casts no shadow (a hologram's armour stand)");
	}

	@Test
	void theShapesAreTakenAgainWhenAnEntityMovesTurnsOrTicksAndNotForANewFrameAlone() {
		ArmorStand stand = standAt(3, 0, 4);
		long still = EntityCapture.mark(17, stand, 0.5f);
		assertEquals(still, EntityCapture.mark(17, stand, 0.5f), "the same entity as it was");
		assertEquals(still, EntityCapture.mark(17, stand, 0.9f), "a new frame of the same tick, with nothing in motion, is not a change");

		double x = stand.getX();
		stand.setPos(x + 0.01, stand.getY(), stand.getZ());
		assertNotEquals(still, EntityCapture.mark(17, stand, 0.5f), "moved");
		stand.setPos(x, stand.getY(), stand.getZ());
		assertEquals(still, EntityCapture.mark(17, stand, 0.5f), "and back");

		stand.setYRot(30);
		stand.yRotO = 30;
		assertNotEquals(still, EntityCapture.mark(17, stand, 0.5f), "turned");
		stand.setYRot(0);
		stand.yRotO = 0;

		stand.yHeadRot = 45;
		stand.yHeadRotO = 45;
		assertNotEquals(still, EntityCapture.mark(17, stand, 0.5f), "its head turned");
		stand.yHeadRot = stand.yHeadRotO = 0;
		assertEquals(still, EntityCapture.mark(17, stand, 0.5f));

		stand.tickCount++;
		long ticked = EntityCapture.mark(17, stand, 0.5f);
		assertNotEquals(still, ticked, "a tick has passed: anything may have moved some part of itself");

		stand.swinging = true;
		assertNotEquals(EntityCapture.mark(17, stand, 0.5f), EntityCapture.mark(17, stand, 0.9f), "while swinging an arm, every frame is a change");
	}

	@Test
	void anotherEntityInReachIsAChangeAndTheOrderTheyComeInCounts() {
		ArmorStand one = standAt(3, 0, 4), two = standAt(-3, 0, 4);
		long alone = EntityCapture.mark(17, one, 0);
		long both = EntityCapture.mark(alone, two, 0);
		assertNotEquals(alone, both, "a second entity come into reach");
		assertNotEquals(both, EntityCapture.mark(EntityCapture.mark(17, two, 0), one, 0), "the same two, listed the other way: taken again, to be safe");
	}

	@Test
	void quadsAreWrittenDownAndLinesStripsAndTextAreNot() throws ReflectiveOperationException {
		MultiBufferSource source = source();
		VertexConsumer writer = source.getBuffer(RenderType.entitySolid(SKIN));
		assertSame(writer, source.getBuffer(RenderType.entityCutoutNoCull(SKIN)), "every kind of quads an entity is drawn with");
		assertSame(writer, source.getBuffer(RenderType.entityTranslucent(SKIN)));
		assertSame(writer, source.getBuffer(RenderType.armorCutoutNoCull(SKIN)));
		assertSame(writer, source.getBuffer(RenderType.solid()), "and a falling block's own");
		assertNotSame(writer, source.getBuffer(RenderType.lines()), "a fishing line");
		assertNotSame(writer, source.getBuffer(RenderType.leash()), "a lead, drawn as a strip of triangles");
		// The name over an entity is quads as well: kept, it cast a floating rectangle of shadow over a player's or a named
		// creature's head.
		ResourceLocation font = ResourceLocation.withDefaultNamespace("default/0");
		assertNotSame(writer, source.getBuffer(RenderType.text(font)), "a name's letters");
		assertNotSame(writer, source.getBuffer(RenderType.textSeeThrough(font)), "seen through walls");
		assertNotSame(writer, source.getBuffer(RenderType.textPolygonOffset(font)));
		assertNotSame(writer, source.getBuffer(RenderType.textIntensity(font)));
		assertNotSame(writer, source.getBuffer(RenderType.textBackground()), "the plate behind a name");
		assertNotSame(writer, source.getBuffer(RenderType.textBackgroundSeeThrough()));

		VertexConsumer nothing = source.getBuffer(RenderType.lines());
		nothing.addVertex(1, 2, 3).setColor(-1).setNormal(0, 1, 0);
		nothing.addVertex(4, 5, 6).setColor(-1).setNormal(0, 1, 0);
		assertEquals(0, vertices(), "nothing of a line is kept");
	}

	@Test
	void aModelsQuadIsWrittenDownWhereTheDispatcherPutsItRelativeToTheCameraAndNothingElseOfIt() throws ReflectiveOperationException {
		VertexConsumer writer = source().getBuffer(RenderType.entityCutoutNoCull(SKIN));
		// as EntityRenderDispatcher.render does: the pose moved to the entity, relative to the camera, and turned with it
		PoseStack pose = new PoseStack();
		pose.translate(3, -1, 4);
		pose.mulPose(com.mojang.math.Axis.YP.rotationDegrees(90));
		float[][] corners = {{0, 0, 0}, {1, 0, 0}, {1, 1, 0}, {0, 1, 0}};
		for (float[] corner : corners)
			writer.addVertex(pose.last(), corner[0], corner[1], corner[2]).setColor(255, 255, 255, 255).setUv(0, 0).setOverlay(0).setLight(0xF000F0)
				.setNormal(pose.last(), 0, 0, 1);
		assertEquals(4, vertices(), "four corners, and nothing for colour, texture, light or normal");
		// turned a quarter about up: x goes to -z
		float[][] expected = {{3, -1, 4}, {3, -1, 3}, {3, 0, 3}, {3, 0, 4}};
		ByteBuffer quads = quads();
		for (int i = 0; i < 4; i++)
			for (int axis = 0; axis < 3; axis++)
				assertEquals(expected[i][axis], quads.getFloat(i * 12 + axis * 4), 1e-5, "corner " + i + " axis " + axis);
	}

	@Test
	void aBlockModelsQuadGivenInBulkIsOneQuadOfFourCorners() throws ReflectiveOperationException {
		// (as an item on the ground or a minecart's block are drawn: baked quads, eight numbers a vertex)
		int[] packed = new int[32];
		float[][] corners = {{0, 1, 0}, {0, 1, 1}, {1, 1, 1}, {1, 1, 0}};
		for (int i = 0; i < 4; i++) {
			packed[i * 8] = Float.floatToRawIntBits(corners[i][0]);
			packed[i * 8 + 1] = Float.floatToRawIntBits(corners[i][1]);
			packed[i * 8 + 2] = Float.floatToRawIntBits(corners[i][2]);
			packed[i * 8 + 3] = -1;
		}
		BakedQuad quad = new BakedQuad(packed, -1, Direction.UP, null, false);
		PoseStack pose = new PoseStack();
		pose.translate(-2, 0.5, 0);
		source().getBuffer(RenderType.entityCutout(SKIN)).putBulkData(pose.last(), quad, 1, 1, 1, 1, 0xF000F0, 0);
		assertEquals(4, vertices());
		assertEquals(-2, quads().getFloat(0), 1e-6);
		assertEquals(1.5, quads().getFloat(4), 1e-6);
		assertEquals(-1, quads().getFloat(2 * 12), 1e-6, "the third corner, moved with the pose");
		assertEquals(1, quads().getFloat(2 * 12 + 8), 1e-6);
	}

	@Test
	void pastTheMostQuadsNothingMoreIsWrittenAndOnlyWholeQuadsAreGiven() throws ReflectiveOperationException {
		int most = (int) read(EntityCapture.class, "MOST_QUADS");
		VertexConsumer writer = source().getBuffer(RenderType.entitySolid(SKIN));
		for (int i = 0; i < most * 4 + 7; i++)
			writer.addVertex(i, 0, 0);
		assertEquals(most * 4, vertices(), "the rest are dropped, not written past the end");
		assertEquals(most * 4 - 1, quads().getFloat((most * 4 - 1) * 12), "the last kept is the last there was room for");

		setVertices(0);
		for (int i = 0; i < 4 * 5 + 2; i++)
			writer.addVertex(i, 0, 0);
		assertEquals(5, vertices() / 4, "a quad cut off part way is not given (update gives vertices / 4)");
	}

	@Test
	void whatIsWrittenDownIsWhatTheTracerTakesAndNoMoreThanItHasRoomFor() throws ReflectiveOperationException {
		Class<?> tracer = Class.forName("com.comedymonkey.aetheris.gfx.vk.TracedSun");
		int most = (int) read(EntityCapture.class, "MOST_QUADS"), quadBytes = (int) read(EntityCapture.class, "QUAD_BYTES");
		// (the entities and the block entities have room for as many quads each: TracedSun.Shapes)
		int tracerMost = (int) read(tracer, "MOST_SHAPE_QUADS"), cornerBytes = (int) read(tracer, "SHAPE_VERTEX_BYTES");
		assertTrue(most <= tracerMost, "the tracer has room for every quad taken: " + most + " against " + tracerMost);
		assertEquals(4 * cornerBytes, quadBytes, "four corners a quad, each as the tracer reads one (three floats)");
		assertEquals(3 * Float.BYTES, cornerBytes);
		ByteBuffer quads = quads();
		assertEquals(most * quadBytes, quads.capacity());
		assertEquals(ByteOrder.nativeOrder(), quads.order(), "the tracer copies the bytes as they are, and reads them as the machine's own floats");
		assertTrue(quads.isDirect(), "copied by address");
	}

	@Test
	void anItemOnTheGroundIsGivenLikeAnyOtherEntity() throws ReflectiveOperationException {
		ItemEntity item = new ItemEntity(EntityType.ITEM, null);
		item.setPos(CAMERA_X + 5, CAMERA_Y, CAMERA_Z);
		item.xOld = item.getX();
		item.yOld = item.getY();
		item.zOld = item.getZ();
		assertTrue(EntityCapture.given(item, 0, CAMERA_X, CAMERA_Y, CAMERA_Z, (double) reach() * reach()));
		long mark = EntityCapture.mark(17, item, 0);
		item.tickCount++;
		assertNotEquals(mark, EntityCapture.mark(17, item, 0), "it spins and bobs with every tick");
	}
}
