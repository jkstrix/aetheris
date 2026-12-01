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

	private static ShapeWriter writer() throws ReflectiveOperationException {
		return (ShapeWriter) read(EntityCapture.class, "WRITER");
	}

	private static ByteBuffer quads() throws ReflectiveOperationException {
		return writer().corners();
	}

	/** The quads written down since the capture began, the last of them finished as a capture finishes them. */
	private static int written() throws ReflectiveOperationException {
		return writer().finish();
	}

	/**
	 * A capture begun, as EntityCapture.update begins one, with every texture taken as one that cannot be read (the tests
	 * have no game to read textures from): a mid grey, covered all over, so that nothing is left out for being holes.
	 */
	@BeforeEach
	@AfterEach
	void nothingWrittenDown() throws ReflectiveOperationException {
		writer().begin(texture -> TextureMeans.NONE);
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
		stand.yBodyRot = stand.yBodyRotO = 0;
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
		EntityCapture.tracedForTest(crossing);
		assertTrue(EntityCapture.givenThisFrame(crossing));
		EntityCapture.frame(0.75f, CAMERA_X, CAMERA_Y, CAMERA_Z, limit);
		EntityCapture.tracedForTest();
		assertFalse(EntityCapture.givenThisFrame(crossing));
		EntityCapture.noFrame();
	}

	@Test
	void anInvisibleEntityIsNeverGiven() throws ReflectiveOperationException {
		// (nor a player watching as a spectator, which needs a level to make and is not made here: EntityCapture.given)
		ArmorStand stand = standAt(2, 0, 0);
		assertTrue(given(stand, 0));
		stand.setInvisible(true);
		assertFalse(given(stand, 0), "an invisible entity casts no shadow (a hologram's armour stand)");
	}

	@Test
	void theMarkAndTheReachWithThePlaceAndChangesWorkedOutOnceAreAsWorkedOutEachTime() throws ReflectiveOperationException {
		ArmorStand stand = standAt(3, 0, 4);
		// (between ticks: a tick ago it was elsewhere, so where it is drawn depends on the moment)
		stand.xOld -= 0.7;
		stand.zOld += 0.4;
		stand.hurtTime = 3;
		double limit = (double) reach() * reach();
		for (float partialTick : new float[] {0, 0.3f, 0.95f}) {
			double x = net.minecraft.util.Mth.lerp(partialTick, stand.xOld, stand.getX()), y = net.minecraft.util.Mth.lerp(partialTick, stand.yOld, stand.getY()),
				z = net.minecraft.util.Mth.lerp(partialTick, stand.zOld, stand.getZ());
			assertEquals(EntityCapture.mark(17, stand, partialTick), EntityCapture.mark(17, stand, partialTick, x, y, z, EntityCapture.changes(stand)));
			assertEquals(EntityCapture.given(stand, partialTick, CAMERA_X, CAMERA_Y, CAMERA_Z, limit),
				EntityCapture.given(stand, x, y, z, CAMERA_X, CAMERA_Y, CAMERA_Z, limit));
		}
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

	/**
	 * What changes in a frame that is not a tick, as the game applies what the server sends whenever it arrives, is a
	 * change that frame: being hurt (the red flash) or dying, the body turning, what is held or worn. (The synched data's
	 * count, EntityDataChanges, is a mixin's, which the unit tests' launcher does not apply: in the game the engine does
	 * not switch on without it.)
	 */
	@Test
	void anEntityHurtDyingTurningItsBodyOrChangingWhatItHoldsOrWearsIsAChangeThatFrame() {
		ArmorStand stand = standAt(3, 0, 4);
		long still = EntityCapture.mark(17, stand, 0.5f);
		stand.hurtTime = 10;
		assertNotEquals(still, EntityCapture.mark(17, stand, 0.5f), "hurt");
		stand.hurtTime = 9;
		assertNotEquals(EntityCapture.mark(17, stand, 0.5f), still, "and as the flash fades");
		stand.hurtTime = 0;
		assertEquals(still, EntityCapture.mark(17, stand, 0.5f));
		stand.deathTime = 1;
		assertNotEquals(still, EntityCapture.mark(17, stand, 0.5f), "dying (it falls over)");
		stand.deathTime = 0;

		stand.yBodyRot = 30;
		assertNotEquals(still, EntityCapture.mark(17, stand, 0.5f), "its body turned");
		assertNotEquals(EntityCapture.mark(17, stand, 0.5f), EntityCapture.mark(17, stand, 0.9f), "and while it turns, every frame");
		stand.yBodyRot = 0;
		assertEquals(still, EntityCapture.mark(17, stand, 0.5f));

		net.minecraft.world.item.ItemStack sword = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.IRON_SWORD);
		stand.setItemSlot(net.minecraft.world.entity.EquipmentSlot.MAINHAND, sword);
		long holding = EntityCapture.mark(17, stand, 0.5f);
		assertNotEquals(still, holding, "a sword in its hand");
		assertEquals(holding, EntityCapture.mark(17, stand, 0.9f), "and holding it still, no change");
		stand.setItemSlot(net.minecraft.world.entity.EquipmentSlot.MAINHAND, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.IRON_SWORD));
		assertNotEquals(holding, EntityCapture.mark(17, stand, 0.5f), "another sword (renamed, enchanted, dyed: the game puts in a new stack)");
		stand.setItemSlot(net.minecraft.world.entity.EquipmentSlot.MAINHAND, net.minecraft.world.item.ItemStack.EMPTY);
		assertEquals(still, EntityCapture.mark(17, stand, 0.5f), "empty-handed again");
		stand.setItemSlot(net.minecraft.world.entity.EquipmentSlot.HEAD, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.LEATHER_HELMET));
		assertNotEquals(still, EntityCapture.mark(17, stand, 0.5f), "a helmet on");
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
	void quadsAreWrittenDownAndLinesStripsTextGlintAndEyesAreNot() throws ReflectiveOperationException {
		MultiBufferSource source = source();
		// every kind of quads an entity is drawn with, each in a lane of its own (ShapeWriter), and a falling block's own
		RenderType[] kept = {RenderType.entitySolid(SKIN), RenderType.entityCutoutNoCull(SKIN), RenderType.entityTranslucent(SKIN), RenderType.armorCutoutNoCull(SKIN),
			RenderType.solid()};
		for (RenderType type : kept) {
			VertexConsumer lane = source.getBuffer(type);
			assertNotSame(ShapeWriter.NOTHING, lane, type.name + " is kept");
			assertSame(lane, source.getBuffer(type), "the same lane each time for " + type.name);
		}
		assertSame(ShapeWriter.NOTHING, source.getBuffer(RenderType.lines()), "a fishing line");
		assertSame(ShapeWriter.NOTHING, source.getBuffer(RenderType.leash()), "a lead, drawn as a strip of triangles");
		// The name over an entity is quads as well: kept, it cast a floating rectangle of shadow over a player's or a named
		// creature's head.
		ResourceLocation font = ResourceLocation.withDefaultNamespace("default/0");
		assertSame(ShapeWriter.NOTHING, source.getBuffer(RenderType.text(font)), "a name's letters");
		assertSame(ShapeWriter.NOTHING, source.getBuffer(RenderType.textSeeThrough(font)), "seen through walls");
		assertSame(ShapeWriter.NOTHING, source.getBuffer(RenderType.textPolygonOffset(font)));
		assertSame(ShapeWriter.NOTHING, source.getBuffer(RenderType.textIntensity(font)));
		assertSame(ShapeWriter.NOTHING, source.getBuffer(RenderType.textBackground()), "the plate behind a name");
		assertSame(ShapeWriter.NOTHING, source.getBuffer(RenderType.textBackgroundSeeThrough()));
		// An enchantment's glint is the item's quads again: written to the same writer, every corner went down twice and the
		// item's quads came out as nothing. Glowing eyes are the head again, and a charged creeper's swirl is light.
		assertSame(ShapeWriter.NOTHING, source.getBuffer(RenderType.entityGlint()), "the glint");
		assertSame(ShapeWriter.NOTHING, source.getBuffer(RenderType.armorEntityGlint()));
		assertSame(ShapeWriter.NOTHING, source.getBuffer(RenderType.eyes(SKIN)), "glowing eyes");
		assertSame(ShapeWriter.NOTHING, source.getBuffer(RenderType.energySwirl(SKIN, 0, 0)), "a charged creeper's swirl");

		VertexConsumer nothing = source.getBuffer(RenderType.lines());
		nothing.addVertex(1, 2, 3).setColor(-1).setNormal(0, 1, 0);
		nothing.addVertex(4, 5, 6).setColor(-1).setNormal(0, 1, 0);
		assertEquals(0, written(), "nothing of a line is kept");
	}

	@Test
	void anEnchantedItemsQuadsAreWrittenOnceWholeThoughItsGlintTakesEveryCornerToo() throws ReflectiveOperationException {
		MultiBufferSource source = source();
		// as ItemRenderer.getFoilBuffer gives them: one consumer that passes each corner to the glint's buffer and the item's
		VertexConsumer both = com.mojang.blaze3d.vertex.VertexMultiConsumer.create(source.getBuffer(RenderType.entityGlint()),
			source.getBuffer(RenderType.itemEntityTranslucentCull(SKIN)));
		float[][] corners = {{0, 0, 0}, {1, 0, 0}, {1, 1, 0}, {0, 1, 0}};
		for (float[] corner : corners)
			both.addVertex(corner[0], corner[1], corner[2]).setColor(-1).setUv(0, 0).setOverlay(0).setLight(0xF000F0).setNormal(0, 0, 1);
		assertEquals(1, written(), "one quad");
		for (int i = 0; i < 4; i++)
			for (int axis = 0; axis < 3; axis++)
				assertEquals(corners[i][axis], quads().getFloat(i * 12 + axis * 4), 1e-6, "corner " + i + " axis " + axis);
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
		assertEquals(1, written(), "four corners, one quad");
		// how it looks: a mid grey (no texture can be read here) in full light, facing the way it is wound (towards +z,
		// turned a quarter about up: towards +x)
		int look = writer().looks().getInt(0);
		assertEquals(com.comedymonkey.aetheris.terrain.ShapeLooks.colour(0.6f, 0.6f, 0.6f, 15, 15), look);
		float[] facing = com.comedymonkey.aetheris.terrain.ShapeLooks.unpackFacing(writer().looks().getInt(4));
		assertEquals(1, facing[0], 1e-3);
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
		assertEquals(1, written());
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
		assertEquals(most, written(), "the rest are dropped, not written past the end");
		assertTrue(writer().full());
		assertEquals(most * 4 - 1, quads().getFloat((most * 4 - 1) * 12), "the last kept is the last there was room for");

		writer().begin(texture -> TextureMeans.NONE);
		for (int i = 0; i < 4 * 5 + 2; i++)
			writer.addVertex(i, 0, 0);
		assertEquals(5, written(), "a quad cut off part way is not given");
	}

	@Test
	void whatIsWrittenDownIsWhatTheTracerTakesAndNoMoreThanItHasRoomFor() throws ReflectiveOperationException {
		Class<?> tracer = Class.forName("com.comedymonkey.aetheris.gfx.vk.TracedSun");
		int most = (int) read(EntityCapture.class, "MOST_QUADS"), quadBytes = (int) read(EntityCapture.class, "QUAD_BYTES");
		assertEquals(most * com.comedymonkey.aetheris.terrain.ShapeLooks.BYTES, writer().looks().capacity(), "a look for every quad");
		assertTrue(writer().looks().isDirect());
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
