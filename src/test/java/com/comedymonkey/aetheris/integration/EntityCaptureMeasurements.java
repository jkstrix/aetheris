package com.comedymonkey.aetheris.integration;

import java.util.Locale;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;

import net.minecraft.client.model.EntityModel;
import net.minecraft.client.model.geom.LayerDefinitions;
import net.minecraft.client.model.geom.ModelLayerLocation;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.model.geom.builders.LayerDefinition;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.decoration.ArmorStand;

/**
 * What the capture of entities for the ray tracer costs on the CPU (EntityCapture, ShapeWriter), measured with the game's
 * own models posed and drawn as LivingEntityRenderer draws them. Asserts nothing, so it is left out of the normal test run.
 * From Git Bash:
 * <pre>
 * AETHERIS_MEASURE=1 ./gradlew test --tests "com.comedymonkey.aetheris.integration.EntityCaptureMeasurements"
 * </pre>
 */
@EnabledIfEnvironmentVariable(named = "AETHERIS_MEASURE", matches = "1")
class EntityCaptureMeasurements {
	private static final ResourceLocation SKIN = ResourceLocation.withDefaultNamespace("textures/entity/cow/cow.png");

	/** Counts corners and keeps nothing: what drawing a model costs with nothing written down. */
	private static final class Counting implements VertexConsumer {
		long vertices;
		float sink;

		@Override
		public VertexConsumer addVertex(float x, float y, float z) {
			vertices++;
			sink += x;
			return this;
		}

		@Override
		public VertexConsumer setColor(int red, int green, int blue, int alpha) {
			return this;
		}

		@Override
		public VertexConsumer setUv(float u, float v) {
			return this;
		}

		@Override
		public VertexConsumer setUv1(int u, int v) {
			return this;
		}

		@Override
		public VertexConsumer setUv2(int u, int v) {
			return this;
		}

		@Override
		public VertexConsumer setNormal(float x, float y, float z) {
			return this;
		}
	}

	@SuppressWarnings({"unchecked", "rawtypes"})
	private static EntityModel<?> model(Map<ModelLayerLocation, LayerDefinition> roots, ModelLayerLocation layer,
		java.util.function.Function<net.minecraft.client.model.geom.ModelPart, EntityModel> make) {
		return make.apply(roots.get(layer).bakeRoot());
	}

	/** One creature drawn as LivingEntityRenderer draws one: posed, turned, flipped, its model set up and drawn. */
	private static void draw(EntityModel<net.minecraft.world.entity.Entity> model, net.minecraft.world.entity.Entity entity, PoseStack pose, VertexConsumer into, float x, float z, float age) {
		pose.pushPose();
		pose.translate(x, 0, z);
		pose.mulPose(com.mojang.math.Axis.YP.rotationDegrees(180 - age));
		pose.scale(-1, -1, 1);
		pose.translate(0, -1.501f, 0);
		// (a sheep's model needs a sheep, which needs a level: drawn in the pose it was made in)
		if (entity != null)
			model.setupAnim(entity, age * 0.6f, 0.5f, age, 10, 5);
		model.renderToBuffer(pose, into, 0xF000F0, OverlayTexture.NO_OVERLAY, -1);
		pose.popPose();
	}

	@Test
	void whatAQuadCostsDrawnAndWrittenDown() {
		Map<ModelLayerLocation, LayerDefinition> roots = LayerDefinitions.createRoots();
		ArmorStand stand = new ArmorStand(EntityType.ARMOR_STAND, null);
		Object[][] kinds = {
			{"cow", model(roots, ModelLayers.COW, net.minecraft.client.model.CowModel::new), stand},
			{"sheep", model(roots, ModelLayers.SHEEP, net.minecraft.client.model.SheepModel::new), null},
			{"sheep's wool", model(roots, ModelLayers.SHEEP_FUR, net.minecraft.client.model.SheepFurModel::new), null},
			{"villager", model(roots, ModelLayers.VILLAGER, net.minecraft.client.model.VillagerModel::new), stand},
			{"player", model(roots, ModelLayers.PLAYER, part -> new net.minecraft.client.model.PlayerModel<>(part, false)), stand},
		};
		PoseStack pose = new PoseStack();
		Counting counting = new Counting();
		ShapeWriter writer = new ShapeWriter(60_000);
		RenderType type = RenderType.entityCutoutNoCull(SKIN);
		TextureMeans means = TextureMeans.NONE;
		for (Object[] kind : kinds) {
			@SuppressWarnings("unchecked")
			EntityModel<net.minecraft.world.entity.Entity> model = (EntityModel<net.minecraft.world.entity.Entity>) kind[1];
			net.minecraft.world.entity.Entity entity = (net.minecraft.world.entity.Entity) kind[2];
			counting.vertices = 0;
			draw(model, entity, pose, counting, 0, 0, 0);
			long quads = counting.vertices / 4;
			int rounds = (int) Math.max(1, 3_000_000 / quads);
			// warmed up first: the game has been drawing these for a while
			for (int pass = 0; pass < 3; pass++) {
				long t0 = System.nanoTime();
				for (int i = 0; i < rounds; i++)
					draw(model, entity, pose, counting, i & 7, i & 3, i * 0.01f);
				long t1 = System.nanoTime();
				for (int i = 0; i < rounds; i += 400) {
					writer.begin(key -> means);
					VertexConsumer lane = writer.lane(type, SKIN);
					for (int j = i; j < Math.min(rounds, i + 400); j++) {
						writer.thing();
						draw(model, entity, pose, lane, j & 7, j & 3, j * 0.01f);
					}
					writer.finish();
				}
				long t2 = System.nanoTime();
				if (pass == 2)
					System.out.printf(Locale.ROOT, "%-13s %4d quads: drawn %6.1f ns a quad (%6.2f us a creature); drawn and written down %6.1f ns a quad (%6.2f us)%n",
						kind[0], quads, (t1 - t0) / (double) (rounds * quads), (t1 - t0) / 1e3 / rounds, (t2 - t1) / (double) (rounds * quads), (t2 - t1) / 1e3 / rounds);
			}
		}
		System.out.println("(sink " + counting.sink + ")");
	}

	/** What the parts of writing a quad down cost, each alone, warm: the texture's mean, the colour word, the facing word. */
	@Test
	void whatThePartsOfAQuadsLookCost() {
		java.nio.ByteBuffer rgba = java.nio.ByteBuffer.allocateDirect(64 * 64 * 4);
		for (int i = 0; i < 64 * 64 * 4; i++)
			rgba.put(i, (byte) (i * 31));
		TextureMeans means = TextureMeans.of(rgba, 64, 64);
		float[] out = new float[4];
		int n = 2_000_000;
		float sink = 0;
		int words = 0;
		for (int pass = 0; pass < 3; pass++) {
			long t0 = System.nanoTime();
			for (int i = 0; i < n; i++) {
				float u = (i & 63) / 64f, v = ((i >> 6) & 63) / 64f;
				means.mean(u, v, u + 0.125f, v + 0.0625f, out);
				sink += out[0];
			}
			long t1 = System.nanoTime();
			for (int i = 0; i < n; i++)
				words += com.comedymonkey.aetheris.terrain.ShapeLooks.colour((i & 255) / 255f, 0.5f, 0.25f, i & 15, 15);
			long t2 = System.nanoTime();
			for (int i = 0; i < n; i++)
				words += com.comedymonkey.aetheris.terrain.ShapeLooks.facing((i & 255) - 128, 64, (i & 15) - 8);
			long t3 = System.nanoTime();
			if (pass == 2)
				System.out.printf(Locale.ROOT, "a texture's mean %.1f ns; the colour word %.1f ns; the facing word %.1f ns%n", (t1 - t0) / (double) n,
					(t2 - t1) / (double) n, (t3 - t2) / (double) n);
		}
		System.out.println("(sink " + sink + " " + words + ")");
	}
}
