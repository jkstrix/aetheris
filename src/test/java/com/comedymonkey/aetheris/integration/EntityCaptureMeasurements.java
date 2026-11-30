package com.comedymonkey.aetheris.integration;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import com.comedymonkey.aetheris.terrain.CapturedShapes;
import com.comedymonkey.aetheris.terrain.ShapeLooks;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;

import net.minecraft.client.model.EntityModel;
import net.minecraft.client.model.geom.LayerDefinitions;
import net.minecraft.client.model.geom.ModelLayerLocation;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.model.geom.builders.LayerDefinition;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.decoration.ArmorStand;

/**
 * What the capture of entities for the ray tracer costs on the CPU (EntityCapture, ShapeWriter, ReusedShapes;
 * docs/phases/15-cost-of-entities-in-the-ray-scene.md), measured with the game's own models posed and drawn as
 * LivingEntityRenderer poses and draws them, outside the game (one thread, warm). What the game's renderer does around
 * the model (its events, its layers' checks, the name) is not here, nor the textures' reading, nor the copy to the tracer.
 * Asserts nothing, so it is left out of the normal test run. From Git Bash:
 * <pre>
 * AETHERIS_MEASURE=1 ./gradlew test --tests "com.comedymonkey.aetheris.integration.EntityCaptureMeasurements"
 * </pre>
 */
@EnabledIfEnvironmentVariable(named = "AETHERIS_MEASURE", matches = "1")
class EntityCaptureMeasurements {
	/** Counts corners and keeps nothing: what posing and drawing a model costs with nothing written down. */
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

	/**
	 * Other kinds of buffer a model is drawn into, as the game draws into several (its own buffers, the outline's, the
	 * crumbling overlay's, one that sends each corner to two): drawn into first, so that the game's code calling a buffer
	 * does not know which kind it is calling, as in the game, where it calls them all. Outside the game it would know, and
	 * call it as cheaply as if it were the only one.
	 */
	private static final class Elsewhere implements VertexConsumer {
		final int kind;
		float sink;

		Elsewhere(int kind) {
			this.kind = kind;
		}

		@Override
		public VertexConsumer addVertex(float x, float y, float z) {
			sink += x * kind;
			return this;
		}

		@Override
		public VertexConsumer setColor(int red, int green, int blue, int alpha) {
			sink += red;
			return this;
		}

		@Override
		public VertexConsumer setUv(float u, float v) {
			sink += u;
			return this;
		}

		@Override
		public VertexConsumer setUv1(int u, int v) {
			return this;
		}

		@Override
		public VertexConsumer setUv2(int u, int v) {
			sink += u;
			return this;
		}

		@Override
		public VertexConsumer setNormal(float x, float y, float z) {
			sink += y;
			return this;
		}
	}

	/** Draws every kind into several kinds of buffer, so that the game's code calls buffers as it does in the game. */
	private static void drawnElsewhere(List<Kind> kinds) {
		PoseStack pose = new PoseStack();
		VertexConsumer[] elsewhere = {new Elsewhere(1), new Elsewhere(2), ShapeWriter.NOTHING,
			com.mojang.blaze3d.vertex.VertexMultiConsumer.create(new Elsewhere(3), new Elsewhere(4))};
		for (int i = 0; i < 20_000; i++)
			for (VertexConsumer into : elsewhere)
				draw(kinds.get(i % kinds.size()), pose, into, into, i & 7, i & 3, i * 0.01f, i * 0.1f);
	}

	/** A model and the entity it is posed for (null for one whose posing needs a level: drawn as it was made). */
	private record Kind(String name, EntityModel<Entity> model, EntityModel<Entity> layer, Entity entity) {}

	@SuppressWarnings({"unchecked", "rawtypes"})
	private static EntityModel<Entity> model(Map<ModelLayerLocation, LayerDefinition> roots, ModelLayerLocation layer,
		java.util.function.Function<ModelPart, EntityModel> make) {
		return make.apply(roots.get(layer).bakeRoot());
	}

	private static List<Kind> kinds() {
		Map<ModelLayerLocation, LayerDefinition> roots = LayerDefinitions.createRoots();
		ArmorStand stand = new ArmorStand(EntityType.ARMOR_STAND, null);
		return List.of(new Kind("cow", model(roots, ModelLayers.COW, net.minecraft.client.model.CowModel::new), null, stand),
			new Kind("sheep and wool", model(roots, ModelLayers.SHEEP, net.minecraft.client.model.SheepModel::new),
				model(roots, ModelLayers.SHEEP_FUR, net.minecraft.client.model.SheepFurModel::new), null),
			new Kind("villager", model(roots, ModelLayers.VILLAGER, net.minecraft.client.model.VillagerModel::new), null, stand),
			new Kind("player", model(roots, ModelLayers.PLAYER, part -> new net.minecraft.client.model.PlayerModel<>(part, false)), null, stand));
	}

	/** A texture the size of a creature's, with colour and holes in it, so that a quad's mean is worked out as in the game. */
	private static TextureMeans skin() {
		ByteBuffer rgba = ByteBuffer.allocateDirect(64 * 64 * 4).order(ByteOrder.LITTLE_ENDIAN);
		for (int i = 0; i < 64 * 64; i++)
			rgba.putInt(i * 4, (i % 7 == 0 ? 0 : 0xFF000000) | (int) (i * 2654435761L) & 0xFFFFFF);
		return TextureMeans.of(rgba, 64, 64);
	}

	/** One creature drawn as LivingEntityRenderer draws one: posed, turned, flipped, its model set up and drawn, and its layer. */
	private static void draw(Kind kind, PoseStack pose, VertexConsumer body, VertexConsumer layer, float x, float z, float age, float swing) {
		pose.pushPose();
		pose.translate(x, 0, z);
		pose.mulPose(com.mojang.math.Axis.YP.rotationDegrees(180 - age));
		pose.scale(-1, -1, 1);
		pose.translate(0, -1.501f, 0);
		if (kind.entity() != null)
			kind.model().setupAnim(kind.entity(), swing, swing == 0 ? 0 : 0.5f, age, 10, 5);
		kind.model().renderToBuffer(pose, body, 0xF000F0, OverlayTexture.NO_OVERLAY, -1);
		if (kind.layer() != null)
			kind.layer().renderToBuffer(pose, layer, 0xF000F0, OverlayTexture.NO_OVERLAY, -1);
		pose.popPose();
	}

	@Test
	void whatAQuadCostsDrawnAndWrittenDown() {
		List<Kind> kinds = kinds();
		drawnElsewhere(kinds);
		PoseStack pose = new PoseStack();
		Counting counting = new Counting();
		ShapeWriter writer = new ShapeWriter(60_000);
		TextureMeans skin = skin();
		for (Kind kind : kinds) {
			counting.vertices = 0;
			draw(kind, pose, counting, counting, 0, 0, 0, 0);
			long quads = counting.vertices / 4;
			int rounds = (int) Math.max(1, 3_000_000 / quads);
			// (the best of seven passes: the machine is shared with whatever else runs on it)
			long bestDrawn = Long.MAX_VALUE, bestWritten = Long.MAX_VALUE;
			for (int pass = 0; pass < 7; pass++) {
				long t0 = System.nanoTime();
				for (int i = 0; i < rounds; i++)
					draw(kind, pose, counting, counting, i & 7, i & 3, i * 0.01f, i * 0.1f);
				long t1 = System.nanoTime();
				for (int i = 0; i < rounds; i += 400) {
					writer.begin(key -> skin);
					VertexConsumer body = writer.lane("body", "skin"), layer = writer.lane("layer", "skin");
					for (int j = i; j < Math.min(rounds, i + 400); j++) {
						writer.thing();
						draw(kind, pose, body, layer, j & 7, j & 3, j * 0.01f, j * 0.1f);
					}
					writer.finish();
				}
				long t2 = System.nanoTime();
				if (pass > 0) {
					bestDrawn = Math.min(bestDrawn, t1 - t0);
					bestWritten = Math.min(bestWritten, t2 - t1);
				}
			}
			System.out.printf(Locale.ROOT, "%-15s %4d quads: posed and drawn %6.1f ns a quad (%5.2f us a creature); and written down %6.1f ns a quad (%5.2f us)%n",
				kind.name(), quads, bestDrawn / (double) (rounds * quads), bestDrawn / 1e3 / rounds, bestWritten / (double) (rounds * quads), bestWritten / 1e3 / rounds);
		}
		System.out.println("(sink " + counting.sink + ")");
	}

	/** What the parts of writing a quad's look cost, each alone, warm: the texture's mean, the colour word, the facing word. */
	@Test
	void whatThePartsOfAQuadsLookCost() {
		TextureMeans means = skin();
		float[] out = new float[4];
		int n = 2_000_000;
		float sink = 0;
		int words = 0;
		long bestMean = Long.MAX_VALUE, bestColour = Long.MAX_VALUE, bestFacing = Long.MAX_VALUE;
		for (int pass = 0; pass < 7; pass++) {
			long t0 = System.nanoTime();
			for (int i = 0; i < n; i++) {
				float u = (i & 63) / 64f, v = ((i >> 6) & 63) / 64f;
				means.mean(u, v, u + 0.125f, v + 0.0625f, out);
				sink += out[0];
			}
			long t1 = System.nanoTime();
			for (int i = 0; i < n; i++)
				words += ShapeLooks.colour((i & 255) / 255f, 0.5f, 0.25f, i & 15, 15);
			long t2 = System.nanoTime();
			for (int i = 0; i < n; i++)
				words += ShapeLooks.facing((i & 255) - 128, 64, (i & 15) - 8);
			long t3 = System.nanoTime();
			if (pass > 0) {
				bestMean = Math.min(bestMean, t1 - t0);
				bestColour = Math.min(bestColour, t2 - t1);
				bestFacing = Math.min(bestFacing, t3 - t2);
			}
		}
		System.out.printf(Locale.ROOT, "a texture's mean %.1f ns; the colour word %.1f ns; the facing word %.1f ns%n", bestMean / (double) n, bestColour / (double) n,
			bestFacing / (double) n);
		// Flywheel's parts: their quads and looks put together from what the GPU wrote down (CapturedShapes), per quad
		int quads = 20_000;
		ByteBuffer positions = ByteBuffer.allocateDirect(quads * 4 * CapturedShapes.VERTEX_BYTES).order(ByteOrder.nativeOrder());
		for (int i = 0; i < quads * 4; i++)
			positions.putFloat(i * 16, i * 0.01f).putFloat(i * 16 + 4, (i & 3) * 0.5f).putFloat(i * 16 + 8, (i >> 1 & 1) * 0.5f).putInt(i * 16 + 12, 0xF0806040);
		ByteBuffer corners = ByteBuffer.allocateDirect(quads * 4 * CapturedShapes.CORNER_BYTES).order(ByteOrder.nativeOrder());
		ByteBuffer looks = ByteBuffer.allocateDirect(quads * ShapeLooks.BYTES).order(ByteOrder.nativeOrder());
		List<CapturedShapes.Draw> draws = List.of(new CapturedShapes.Draw(0, 4, quads, null));
		long bestCorners = Long.MAX_VALUE, bestLooks = Long.MAX_VALUE;
		for (int pass = 0; pass < 300; pass++) {
			long t0 = System.nanoTime();
			CapturedShapes.assemble(positions, quads * 4, draws, corners, null, quads);
			long t1 = System.nanoTime();
			CapturedShapes.assemble(positions, quads * 4, draws, corners, looks, quads);
			long t2 = System.nanoTime();
			if (pass >= 100) {
				bestCorners = Math.min(bestCorners, t1 - t0);
				bestLooks = Math.min(bestLooks, t2 - t1);
			}
		}
		System.out.printf(Locale.ROOT, "Flywheel's parts put together: corners alone %.1f ns a quad, with their looks %.1f ns a quad%n", bestCorners / (double) quads,
			bestLooks / (double) quads);
		System.out.println("(sink " + sink + " " + words + ")");
	}

	/** A creature of the scene: its kind, and the entity whose state its mark is worked out from. */
	private static final class Creature {
		final Kind kind;
		final ArmorStand state = new ArmorStand(EntityType.ARMOR_STAND, null);
		boolean walking, sways;

		Creature(Kind kind, double x, double z, boolean walking, boolean sways) {
			this.kind = kind;
			this.walking = walking;
			this.sways = sways;
			state.setPos(x, 64, z);
			state.xOld = x;
			state.yOld = 64;
			state.zOld = z;
			state.setYRot(0);
			state.yRotO = 0;
			state.yHeadRot = state.yHeadRotO = 0;
			state.yBodyRot = state.yBodyRotO = 0;
		}

		void tick() {
			state.xOld = state.getX();
			state.zOld = state.getZ();
			state.tickCount++;
			if (walking) {
				state.setPos(state.getX() + 0.1, 64, state.getZ());
				state.walkAnimation.setSpeed(0.5f);
				state.walkAnimation.update(0.5f, 0.4f);
			} else
				state.walkAnimation.setSpeed(0);
		}

		void draw(PoseStack pose, ShapeWriter writer, float partialTick, double anchorX, double anchorZ) {
			float age = state.tickCount + (sways ? partialTick : 0);
			float swing = walking ? state.walkAnimation.position(partialTick) : 0;
			draw0(pose, writer.lane(kind.name() + " body", "skin"), writer.lane(kind.name() + " layer", "skin"),
				(float) (Mth.lerp(partialTick, state.xOld, state.getX()) - anchorX), (float) (state.getZ() - anchorZ), age, swing);
		}

		private void draw0(PoseStack pose, VertexConsumer body, VertexConsumer layer, float x, float z, float age, float swing) {
			pose.pushPose();
			pose.translate(x, 0, z);
			pose.scale(-1, -1, 1);
			pose.translate(0, -1.501f, 0);
			if (kind.entity() != null)
				kind.model().setupAnim(kind.entity(), swing, walking ? 0.5f : 0, age, 10, 5);
			kind.model().renderToBuffer(pose, body, 0xF000F0, OverlayTexture.NO_OVERLAY, -1);
			if (kind.layer() != null)
				kind.layer().renderToBuffer(pose, layer, 0xF000F0, OverlayTexture.NO_OVERLAY, -1);
			pose.popPose();
		}
	}

	/**
	 * The scene measured on the card (open item RT22): six creatures beside a pool and the player, at 150 frames a second and
	 * 20 ticks: two creatures walking, four standing, and the player, whose arms sway with the time (the game's idle arms).
	 * A capture each frame anything changed, worked out as EntityCapture works it out: every creature drawn again (as it was),
	 * and the unchanged copied (as it is now).
	 */
	@Test
	void whatAFrameOfSixCreaturesAndThePlayerCosts() {
		List<Kind> kinds = kinds();
		drawnElsewhere(kinds);
		TextureMeans skin = skin();
		ShapeWriter.Textures textures = key -> skin;
		// (each way five times, in turn, so that neither has the other's warming, and the best of each given: the machine is
		// shared with whatever else runs on it)
		double[] best = {Double.MAX_VALUE, Double.MAX_VALUE}, bestMarks = new double[2];
		String[] counts = new String[2];
		for (int round = 0; round < 10; round++) {
			int strategy = round % 2;
			List<Creature> scene = new ArrayList<>();
			scene.add(new Creature(kinds.get(0), 3, 2, true, false));
			scene.add(new Creature(kinds.get(0), 5, 4, false, false));
			scene.add(new Creature(kinds.get(0), 7, 1, false, false));
			scene.add(new Creature(kinds.get(1), 2, 6, true, false));
			scene.add(new Creature(kinds.get(1), 6, 7, false, false));
			scene.add(new Creature(kinds.get(2), 9, 3, false, false));
			scene.add(new Creature(kinds.get(3), 0.5, 0.5, false, true));
			ShapeWriter writer = new ShapeWriter(60_000, true);
			ReusedShapes reused = new ReusedShapes(writer);
			PoseStack pose = new PoseStack();
			long taken = Long.MIN_VALUE, spent = 0, marking = 0;
			int frames = 0, captures = 0, draws = 0, quads = 0;
			float partialTick = 0;
			long tick = 0;
			long[] marks = new long[scene.size()];
			for (int frame = 0; frame < 30_000; frame++) {
				partialTick += 20f / 150;
				if (partialTick >= 1) {
					partialTick -= 1;
					tick++;
					for (Creature creature : scene)
						creature.tick();
				}
				long t0 = System.nanoTime();
				long all = 17;
				for (int i = 0; i < scene.size(); i++) {
					marks[i] = EntityCapture.mark(17, scene.get(i).state, partialTick);
					all = all * 31 + marks[i];
				}
				long t1 = System.nanoTime();
				if (all != taken) {
					taken = all;
					writer.begin(textures);
					reused.begin(tick, 0);
					for (int i = 0; i < scene.size(); i++) {
						Creature creature = scene.get(i);
						if (strategy == 0)
							writer.thing();
						else if (reused.reuse(creature, marks[i]))
							continue;
						creature.draw(pose, writer, partialTick, 0, 0);
						draws++;
						if (strategy == 1)
							reused.drawn();
					}
					quads = writer.finish();
					if (strategy == 1) {
						reused.finish();
						writer.sameAsLast();
					}
					captures++;
				}
				long t2 = System.nanoTime();
				// (the first ten thousand frames warm the code up, as the game's have been running a while)
				if (frame >= 10_000) {
					frames++;
					spent += t2 - t0;
					marking += t1 - t0;
				}
			}
			if (spent / 1e3 / frames < best[strategy]) {
				best[strategy] = spent / 1e3 / frames;
				bestMarks[strategy] = marking / 1e3 / frames;
			}
			counts[strategy] = String.format(Locale.ROOT, "%d quads; %d captures and %d creatures drawn in %d frames", quads, captures, draws, 30_000);
		}
		for (int strategy = 0; strategy < 2; strategy++)
			System.out.printf(Locale.ROOT, "six creatures and the player, %s: %.1f us a frame on average (the marks %.2f us of it), %s%n",
				strategy == 0 ? "every one drawn again (as it was)" : "the unchanged copied (as now)", best[strategy], bestMarks[strategy], counts[strategy]);
	}

	/**
	 * The lake as the card found it (open item RT22): 78 entities in the 256-block ball, every one alive and moving each tick
	 * (as the card's report showed: none copied), placed at random in the ball (so most are far: within 32 blocks are about
	 * 0.2 per cent of the ball, within 96 about 5), three of them close by, and the player, whose arms sway. 150 frames a
	 * second, 20 ticks. Every entity drawn every frame (as opt-b first had it, and as with aetheris.entitiesEveryFrame), against
	 * the near drawn every frame and the far drawn once a tick (or four) and moved between, worked out as EntityCapture does.
	 */
	@Test
	void whatAFrameOverTheLakeCosts() {
		List<Kind> kinds = kinds();
		drawnElsewhere(kinds);
		TextureMeans skin = skin();
		ShapeWriter.Textures textures = key -> skin;
		double[] best = {Double.MAX_VALUE, Double.MAX_VALUE};
		String[] counts = new String[2];
		for (int round = 0; round < 8; round++) {
			int strategy = round % 2;
			java.util.Random random = new java.util.Random(78);
			List<Creature> scene = new ArrayList<>();
			for (int i = 0; i < 78; i++) {
				double distance = i < 3 ? 6 + i * 6 : 256 * Math.cbrt(random.nextDouble()), angle = random.nextDouble() * Math.PI * 2;
				scene.add(new Creature(kinds.get(i % 3), Math.cos(angle) * distance, Math.sin(angle) * distance, true, false));
			}
			scene.add(new Creature(kinds.get(3), 0.5, 0.5, false, true));
			ShapeWriter writer = new ShapeWriter(60_000, true);
			ReusedShapes reused = new ReusedShapes(writer);
			PoseStack pose = new PoseStack();
			long spent = 0;
			int frames = 0, draws = 0, moves = 0;
			float partialTick = 0;
			long tick = 0;
			double framesPerTick = 7.5;
			int n = scene.size();
			long[] marks = new long[n], changes = new long[n];
			int[] every = new int[n];
			for (int frame = 0; frame < 9_000; frame++) {
				partialTick += 20f / 150;
				if (partialTick >= 1) {
					partialTick -= 1;
					tick++;
					for (Creature creature : scene)
						creature.tick();
				}
				long t0 = System.nanoTime();
				double farDraws = 0;
				for (int i = 0; i < n; i++) {
					ArmorStand state = scene.get(i).state;
					marks[i] = EntityCapture.mark(17, state, partialTick);
					changes[i] = EntityCapture.changes(state);
					double x = Mth.lerp(partialTick, state.xOld, state.getX()), z = state.getZ(), away = x * x + z * z;
					every[i] = strategy == 0 || away <= EntityCapture.NEAR * EntityCapture.NEAR || i == n - 1 ? 0 : away <= EntityCapture.FAR * EntityCapture.FAR ? 1
						: EntityCapture.FAR_EVERY_TICKS;
					if (every[i] > 0)
						farDraws += 1.0 / every[i];
				}
				writer.begin(textures);
				reused.begin(tick, 0, 0, 64, 0, (int) Math.ceil(farDraws / framesPerTick) + 1, false);
				for (int i = 0; i < n; i++) {
					Creature creature = scene.get(i);
					ArmorStand state = creature.state;
					double x = Mth.lerp(partialTick, state.xOld, state.getX());
					float yaw = EntityCapture.yaw(state, partialTick);
					boolean written = every[i] == 0 ? reused.reuse(creature, marks[i], changes[i], x, 64, state.getZ(), yaw)
						: reused.reuseMoved(creature, changes[i], every[i], x, 64, state.getZ(), yaw);
					if (written)
						continue;
					creature.draw(pose, writer, partialTick, 0, 0);
					reused.drawn();
				}
				writer.finish();
				reused.finish();
				writer.sameAsLast();
				long t1 = System.nanoTime();
				if (frame >= 3_000) {
					frames++;
					spent += t1 - t0;
					draws += reused.drawnCount() + reused.triedCount();
					moves += reused.movedCount();
				}
			}
			if (spent / 1e3 / frames < best[strategy])
				best[strategy] = spent / 1e3 / frames;
			counts[strategy] = String.format(Locale.ROOT, "%.2f drawn and %.2f moved a frame", draws / (double) frames, moves / (double) frames);
		}
		for (int strategy = 0; strategy < 2; strategy++)
			System.out.printf(Locale.ROOT, "the lake, 78 moving and the player, %s: %.1f us a frame on average, %s%n",
				strategy == 0 ? "every one drawn every frame" : "near every frame, far once a tick and moved", best[strategy], counts[strategy]);
		// and what moving one creature's quads costs, against drawing it
		ShapeWriter writer = new ShapeWriter(60_000, true);
		writer.begin(textures);
		Creature cow = new Creature(kinds.get(0), 100, 0, true, false);
		cow.draw(new PoseStack(), writer, 0, 0, 0);
		int quads = writer.finish();
		long bestMove = Long.MAX_VALUE;
		for (int pass = 0; pass < 2_000; pass++) {
			writer.begin(textures);
			long t0 = System.nanoTime();
			for (int i = 0; i < 100; i++)
				writer.copyLastMoved(0, quads, 100, 0, 0, 0.999f, 0.04f, 100.1f + i * 0.001f, 0, 0.05f);
			long t1 = System.nanoTime();
			if (pass > 200)
				bestMove = Math.min(bestMove, t1 - t0);
			writer.finish();
			// (what was moved last time is what is moved from next time: a cow's quads, a hundred times)
			writer.begin(textures);
			writer.copyLast(0, quads);
			writer.finish();
		}
		System.out.printf(Locale.ROOT, "moving a cow's %d quads: %.2f us (%.1f ns a quad)%n", quads, bestMove / 100e3, bestMove / 100.0 / quads);
	}
}
