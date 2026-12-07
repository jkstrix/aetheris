package com.comedymonkey.aetheris.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Map;
import java.util.zip.CRC32;

import org.junit.jupiter.api.Test;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;

import net.minecraft.client.model.EntityModel;
import net.minecraft.client.model.geom.LayerDefinitions;
import net.minecraft.client.model.geom.ModelLayerLocation;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.model.geom.builders.LayerDefinition;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.Direction;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.decoration.ArmorStand;

/**
 * What the writer writes down for the game's own models is what it wrote before it was made faster (docs/phases/
 * 15-cost-of-entities-in-the-ray-scene.md): the bytes of the corners and the looks of a cow, a sheep in its wool, a
 * villager and a player, posed and drawn as the game draws them, each through the game's three ways of giving a corner
 * (all of a corner in one call, as models give them; a call for each part of it, as most renderers do; baked quads, as
 * items and blocks are given), checked against their CRC-32 taken with the writer as it was (commit 0e603b4).
 */
class ShapeWriterBytesTest {
	/** A made-up texture with colour and holes in it everywhere, so that every quad's mean and cover count. */
	private static TextureMeans texture() {
		int size = 64;
		ByteBuffer rgba = ByteBuffer.allocateDirect(size * size * 4).order(ByteOrder.LITTLE_ENDIAN);
		for (int y = 0; y < size; y++)
			for (int x = 0; x < size; x++) {
				int alpha = (x * 7 + y * 3) % 5 == 0 ? 0 : 255;
				rgba.putInt((y * size + x) * 4, alpha << 24 | (x * 4) << 16 | (y * 4) << 8 | (x ^ y) * 4 & 255);
			}
		// (without its mask: the quads it is held to are given whole, or left out, as the writer gave them when this was taken;
		// a quad given in pieces, where the mask is known, is ShapeWriterTest's)
		return TextureMeans.of(rgba, size, size).withoutMask();
	}

	@SuppressWarnings({"unchecked", "rawtypes"})
	private static EntityModel<Entity> model(Map<ModelLayerLocation, LayerDefinition> roots, ModelLayerLocation layer,
		java.util.function.Function<ModelPart, EntityModel> make) {
		return make.apply(roots.get(layer).bakeRoot());
	}

	/** The pose LivingEntityRenderer gives a creature, a little way from the camera, turned and flipped. */
	private static void posed(PoseStack pose, float x, float z, float turn) {
		pose.translate(x, 0.25f, z);
		pose.mulPose(com.mojang.math.Axis.YP.rotationDegrees(180 - turn));
		pose.scale(-1, -1, 1);
		pose.translate(0, -1.501f, 0);
	}

	/** Every corner of a model given one part at a time, as a renderer that draws its own vertices gives them. */
	private static final class PartByPart implements VertexConsumer {
		final VertexConsumer to;
		final PoseStack.Pose pose;

		PartByPart(VertexConsumer to, PoseStack.Pose pose) {
			this.to = to;
			this.pose = pose;
		}

		@Override
		public void addVertex(float x, float y, float z, int colour, float u, float v, int overlay, int light, float nx, float ny, float nz) {
			// (the model's corner is where it ends up already: given back through the pose's inverse would not be exact, so
			// a pose of no turn at all is used for this way)
			to.addVertex(pose, x, y, z).setColor(colour).setUv(u, v).setOverlay(overlay).setLight(light).setNormal(pose, nx, ny, nz);
		}

		@Override
		public VertexConsumer addVertex(float x, float y, float z) {
			throw new UnsupportedOperationException();
		}

		@Override
		public VertexConsumer setColor(int red, int green, int blue, int alpha) {
			throw new UnsupportedOperationException();
		}

		@Override
		public VertexConsumer setUv(float u, float v) {
			throw new UnsupportedOperationException();
		}

		@Override
		public VertexConsumer setUv1(int u, int v) {
			throw new UnsupportedOperationException();
		}

		@Override
		public VertexConsumer setUv2(int u, int v) {
			throw new UnsupportedOperationException();
		}

		@Override
		public VertexConsumer setNormal(float x, float y, float z) {
			throw new UnsupportedOperationException();
		}
	}

	private static long crc(ShapeWriter writer, int quads) {
		CRC32 crc = new CRC32();
		crc.update(writer.corners().slice(0, quads * ShapeWriter.QUAD_BYTES));
		crc.update(writer.looks().slice(0, quads * com.comedymonkey.aetheris.terrain.ShapeLooks.BYTES));
		return crc.getValue();
	}

	/** The scene: four creatures, each drawn twice (a layer over it), in two lanes, every way of giving corners. */
	private static ShapeWriter scene() {
		Map<ModelLayerLocation, LayerDefinition> roots = LayerDefinitions.createRoots();
		ArmorStand stand = new ArmorStand(EntityType.ARMOR_STAND, null);
		TextureMeans means = texture();
		ShapeWriter writer = new ShapeWriter(4096);
		writer.begin(key -> "skin".equals(key) ? means : "white".equals(key) ? TextureMeans.WHITE : null);
		VertexConsumer body = writer.lane("body", "skin"), coat = writer.lane("coat", "white"), unread = writer.lane("unread", "unread");
		Object[][] kinds = {
			{model(roots, ModelLayers.COW, net.minecraft.client.model.CowModel::new), stand},
			{model(roots, ModelLayers.SHEEP, net.minecraft.client.model.SheepModel::new), null},
			{model(roots, ModelLayers.SHEEP_FUR, net.minecraft.client.model.SheepFurModel::new), null},
			{model(roots, ModelLayers.VILLAGER, net.minecraft.client.model.VillagerModel::new), stand},
			{model(roots, ModelLayers.PLAYER, part -> new net.minecraft.client.model.PlayerModel<>(part, false)), stand},
		};
		int at = 0;
		for (Object[] kind : kinds) {
			@SuppressWarnings("unchecked")
			EntityModel<Entity> model = (EntityModel<Entity>) kind[0];
			Entity entity = (Entity) kind[1];
			if (entity != null)
				model.setupAnim(entity, at * 0.7f, 0.6f, at * 3.3f, 20 - at * 9, at * 4 - 6);
			writer.thing();
			PoseStack pose = new PoseStack();
			posed(pose, at * 1.5f - 3, 4 - at, at * 37);
			model.renderToBuffer(pose, body, 0xA00050, OverlayTexture.NO_OVERLAY, 0xFFD0B090);
			model.renderToBuffer(pose, coat, 0xF000F0, OverlayTexture.pack(3, 10), 0xC0FF8040);
			// the same, a corner a part at a time: a pose of no turn, so the corners are the model's as drawn
			PoseStack still = new PoseStack();
			model.renderToBuffer(pose, new PartByPart(unread, still.last()), 0x300090, 0, -1);
			at++;
		}
		// baked quads, as an item on the ground is given
		writer.thing();
		for (int quad = 0; quad < 6; quad++) {
			int[] packed = new int[32];
			for (int i = 0; i < 4; i++) {
				packed[i * 8] = Float.floatToRawIntBits((i == 1 || i == 2 ? 1 : 0) + quad * 0.1f);
				packed[i * 8 + 1] = Float.floatToRawIntBits(quad * 0.25f);
				packed[i * 8 + 2] = Float.floatToRawIntBits(i >= 2 ? 1 : 0);
				packed[i * 8 + 3] = 0xFF80C0FF - quad * 0x10;
				packed[i * 8 + 4] = Float.floatToRawIntBits((i == 1 || i == 2 ? 0.5f : 0.25f));
				packed[i * 8 + 5] = Float.floatToRawIntBits(i >= 2 ? 0.75f : 0.5f);
			}
			PoseStack pose = new PoseStack();
			pose.translate(-2, 0.5, quad);
			pose.mulPose(com.mojang.math.Axis.XP.rotationDegrees(quad * 15));
			body.putBulkData(pose.last(), new BakedQuad(packed, -1, Direction.UP, null, false), 0.9f, 0.8f, 0.7f, 1, 0xF000F0, 0);
		}
		return writer;
	}

	@Test
	void theGameModelsQuadsAndLooksAreTheBytesTheyWereBefore() {
		ShapeWriter writer = scene();
		int quads = writer.finish();
		assertEquals(EXPECTED_QUADS, quads, "as many quads (some left out as mostly holes)");
		assertEquals(EXPECTED_CRC, crc(writer, quads), "the same bytes");
	}

	private static final int EXPECTED_QUADS = 798;
	private static final long EXPECTED_CRC = 1827302099L;
}
