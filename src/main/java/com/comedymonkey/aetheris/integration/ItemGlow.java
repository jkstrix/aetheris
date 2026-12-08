package com.comedymonkey.aetheris.integration;

import com.comedymonkey.aetheris.integration.material.McPbrAtlases;
import com.comedymonkey.aetheris.material.GlowSheet;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;

/**
 * The glowing parts of an item's texture (a weapon, a tool: whatever its specular map {@code name_s.png} says gives off
 * light), drawn again over the item so that they glow in any light: in the hand, held by another, lying on the ground, in
 * a frame, on a stand. As a creature's glowing parts are ({@link GlowLayer}): added at full brightness, by how far the
 * light the item is drawn in falls short of full, and marked ({@link GlowMarks}) so that the relighting leaves them
 * glowing and gives them to bloom.
 * <p>
 * The game draws an item's faces from its block atlas (mixin.ItemGlowMixin tells this as it does); each face of a
 * texture with glowing parts is drawn again from the sheet of them (integration.material.McPbrAtlases.glows), into a
 * buffer of the engine's own, which is drawn once the game has drawn the items themselves: in the world where the game
 * draws its items' glints (mixin.ItemGlowPassMixin), and for the hand as the game finishes drawing the hands, while its
 * view of them still stands (mixin.ItemGlowHandMixin). Outside those two
 * stretches of a frame (the interface, the player's figure in the inventory) nothing is gathered.
 * <p>
 * Not for items that are blocks (a block's glow in the hand is as it was), nor for items the game draws by code of
 * their own (a trident, a shield). The glow gives no light to the world. Only while the engine draws and its Entity
 * Lighting is on: switched to vanilla, an item is the game's and nothing of it glows. Render thread only.
 */
public final class ItemGlow {
	private static final ResourceLocation SHEET = ResourceLocation.fromNamespaceAndPath("aetheris", "glow/items");
	private static final Direction[] SIDES = Direction.values();

	private static MultiBufferSource.BufferSource buffers;
	private static McPbrAtlases.Glows uploaded;
	private static RenderType type;
	private static boolean open, gathered;
	private static ItemDisplayContext context;
	private static final RandomSource RANDOM = RandomSource.create();
	private static final Moved MOVED = new Moved();

	private ItemGlow() {}

	/** From the mixins: a stretch of the frame begins in which items are drawn into the world's picture. */
	public static void opens() {
		open = AetherisClient.drawsTerrain() && AetherisConfig.RELIGHT_ENTITIES.get();
	}

	/** From the mixins: the game has drawn the items of this stretch; their glow is drawn over them. */
	public static void closes() {
		open = false;
		if (!gathered)
			return;
		gathered = false;
		buffers.endBatch();
	}

	/** From the mixin: the game is about to draw an item, to be seen this way. */
	public static void itemBegins(ItemDisplayContext seen) {
		context = seen;
	}

	/** From the mixin: the game has drawn the item. */
	public static void itemEnds() {
		context = null;
	}

	/** Whether an item seen this way, in this stretch of the frame, is one whose glow is drawn. */
	static boolean glows(boolean open, ItemDisplayContext seen, boolean block) {
		return open && seen != null && seen != ItemDisplayContext.GUI && !block;
	}

	/** From the mixin: the game has drawn a model's faces for an item, with this pose. */
	public static void drawn(BakedModel model, ItemStack stack, int light, PoseStack pose) {
		if (!glows(open, context, stack.getItem() instanceof BlockItem))
			return;
		McPbrAtlases.Glows glows = McPbrAtlases.glows();
		if (glows.pixels() == null)
			return;
		try {
			VertexConsumer into = null;
			float added = 0;
			for (int side = 0; side <= SIDES.length; side++) {
				RANDOM.setSeed(42L);
				for (BakedQuad quad : model.getQuads(null, side < SIDES.length ? SIDES[side] : null, RANDOM)) {
					TextureAtlasSprite sprite = quad.getSprite();
					GlowSheet.Place place = sprite == null ? null : glows.places().get(sprite);
					if (place == null)
						continue;
					if (into == null) {
						into = buffer(glows);
						added = (GlowLayer.colour(GlowLayer.drawnIn(light), 1) & 255) / 255f;
						gathered = true;
					}
					MOVED.to(into, sprite, place, glows);
					MOVED.putBulkData(pose.last(), quad, added, added, added, 1, LightTexture.FULL_BRIGHT, OverlayTexture.NO_OVERLAY);
				}
			}
		} catch (RuntimeException e) {
			// (a mod's model that will not give its faces a second time: its item does not glow)
		}
	}

	private static VertexConsumer buffer(McPbrAtlases.Glows glows) {
		if (glows != uploaded) {
			NativeImage image = new NativeImage(glows.width(), glows.height(), false);
			for (int y = 0; y < glows.height(); y++)
				for (int x = 0; x < glows.width(); x++)
					image.setPixelRGBA(x, y, glows.pixels()[y * glows.width() + x]);
			Minecraft.getInstance().getTextureManager().register(SHEET, new DynamicTexture(image));
			uploaded = glows;
		}
		if (buffers == null) {
			buffers = MultiBufferSource.immediate(new ByteBufferBuilder(1 << 16));
			type = RenderType.eyes(SHEET);
		}
		return buffers.getBuffer(type);
	}

	/** Where a place on the glow sheet is, for a point of a texture in the block atlas: 0 to 1 across (or down) the sheet. */
	static float moved(float at, float from, float to, int place, int size, int sheet) {
		float along = to == from ? 0 : (at - from) / (to - from);
		return (place + Math.max(0, Math.min(1, along)) * size) / sheet;
	}

	/** Gives vertices on, with their place in the block atlas made the same place on the glow sheet. */
	private static final class Moved implements VertexConsumer {
		private VertexConsumer into;
		private TextureAtlasSprite sprite;
		private GlowSheet.Place place;
		private int width, height;

		void to(VertexConsumer into, TextureAtlasSprite sprite, GlowSheet.Place place, McPbrAtlases.Glows glows) {
			this.into = into;
			this.sprite = sprite;
			this.place = place;
			width = glows.width();
			height = glows.height();
		}

		@Override
		public VertexConsumer addVertex(float x, float y, float z) {
			into.addVertex(x, y, z);
			return this;
		}

		@Override
		public VertexConsumer setColor(int red, int green, int blue, int alpha) {
			into.setColor(red, green, blue, alpha);
			return this;
		}

		@Override
		public VertexConsumer setUv(float u, float v) {
			into.setUv(moved(u, sprite.getU0(), sprite.getU1(), place.x(), place.width(), width),
				moved(v, sprite.getV0(), sprite.getV1(), place.y(), place.height(), height));
			return this;
		}

		@Override
		public VertexConsumer setUv1(int u, int v) {
			into.setUv1(u, v);
			return this;
		}

		@Override
		public VertexConsumer setUv2(int u, int v) {
			into.setUv2(u, v);
			return this;
		}

		@Override
		public VertexConsumer setNormal(float x, float y, float z) {
			into.setNormal(x, y, z);
			return this;
		}
	}
}
