package com.comedymonkey.aetheris.integration.far.capture.client;

import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

import javax.annotation.Nullable;

import com.comedymonkey.aetheris.integration.far.capture.FarMaterials;

import net.minecraft.client.Minecraft;
import net.minecraft.client.color.block.BlockColors;
import net.minecraft.client.renderer.block.BlockRenderDispatcher;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.texture.MissingTextureAtlasSprite;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.RandomSource;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.ColorResolver;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.FluidState;
import net.neoforged.neoforge.client.extensions.common.IClientFluidTypeExtensions;
import net.neoforged.neoforge.client.model.data.ModelData;

/**
 * Colours for far terrain from the game's real textures: a material's colour from above is the average of the
 * textures on its model's top face, its colour from the side the average over its four side faces, each under the
 * colour the game tints it with in the biome it is in. Client only.
 * <p>
 * Reading a texture's pixels is done once for every texture of the block atlas, when this is made, on the render
 * thread ({@link #read}). The game frees those pixels when resources are reloaded, and a worker reading them at that
 * moment would crash the game, so workers never touch them: afterwards a material's colours are worked out on
 * whichever thread asks, from the block's model (as the game's own chunk meshing threads read it) and the averages
 * kept here. After a resource reload a new one is read; this one goes on answering from what it kept.
 * <p>
 * Averages are taken in linear light and weighted by how opaque each pixel is, so leaves average to the green of their
 * leaves and not towards the black behind their holes. Where a face has several textures laid over each other (a
 * grass block's side: earth, with a tinted fringe of grass over it), each is laid over the last by how much of the
 * face it covers.
 */
public final class TextureColours implements FarMaterials.Colours {
	private static final float[] TO_LINEAR = new float[256];
	private static final Direction[] SIDES = {Direction.NORTH, Direction.SOUTH, Direction.WEST, Direction.EAST};
	private static final Direction[] ALL = Direction.values();

	static {
		for (int i = 0; i < 256; i++)
			TO_LINEAR[i] = (float) Math.pow(i / 255.0, 2.2);
	}

	/** Per texture: its average red, green and blue in linear light, and how much of it is not see-through (0 to 1). */
	private final Map<TextureAtlasSprite, float[]> averages;
	/** The atlas's own table of textures at the time, for looking textures up by name. */
	private final Map<ResourceLocation, TextureAtlasSprite> source;
	/**
	 * The atlas's missing-texture sprite at the time: the game makes a new one each time it reloads the atlas, so another
	 * one there means resources were reloaded. (The table itself cannot say: NeoForge's getTextures hands out a new
	 * wrapper round it at every call, so a table compared by identity was "reloaded" at every tick, and every block
	 * texture's average was read again twenty times a second on the render thread: found by profiling the flight, batch 3.)
	 */
	@Nullable
	private final TextureAtlasSprite missing;
	private final BlockRenderDispatcher blocks;
	private final BlockColors blockColors;
	/**
	 * Open item FG3: for the game's own blocks drawn by their block entity alone (beds and chests), whose models have no
	 * faces and give only a particle texture (a bed's is oak planks), the texture their block entity is drawn with, from
	 * its own atlas; its average is in {@link #averages} beside the block atlas's. Empty with the switch off.
	 */
	private final Map<net.minecraft.world.level.block.Block, TextureAtlasSprite> entityLooks;
	/**
	 * Whether beds and chests take their colours from the textures their block entities are drawn with (FG3), where they
	 * took their particle texture's: a bed was the colour of oak planks. A change of far terrain's look, if a small one
	 * (such blocks are mostly under a roof, where far terrain shows nothing of them); off by default:
	 * {@code -Daetheris.farEntityBlockColours=true} turns it on. Read once.
	 */
	private static final boolean ENTITY_BLOCK_COLOURS = Boolean.parseBoolean(System.getProperty("aetheris.farEntityBlockColours", "false"));

	private TextureColours(Map<TextureAtlasSprite, float[]> averages, Map<ResourceLocation, TextureAtlasSprite> source, @Nullable TextureAtlasSprite missing,
		BlockRenderDispatcher blocks, BlockColors blockColors, Map<net.minecraft.world.level.block.Block, TextureAtlasSprite> entityLooks) {
		this.entityLooks = entityLooks;
		this.averages = averages;
		this.source = source;
		this.missing = missing;
		this.blocks = blocks;
		this.blockColors = blockColors;
	}

	/** Reads every block texture's average. Render thread only. Milliseconds for the game's own textures; more with many mods. */
	public static TextureColours read(Minecraft mc) {
		TextureAtlas atlas = mc.getModelManager().getAtlas(InventoryMenu.BLOCK_ATLAS);
		Map<ResourceLocation, TextureAtlasSprite> textures = atlas.getTextures();
		Map<TextureAtlasSprite, float[]> averages = new IdentityHashMap<>(textures.size() * 2);
		for (TextureAtlasSprite sprite : textures.values())
			averages.put(sprite, average(sprite));
		Map<net.minecraft.world.level.block.Block, TextureAtlasSprite> entityLooks = new IdentityHashMap<>();
		if (ENTITY_BLOCK_COLOURS)
			entityLooks(entityLooks, averages);
		return new TextureColours(averages, textures, missingSprite(atlas), mc.getBlockRenderer(), mc.getBlockColors(), entityLooks);
	}

	/**
	 * The textures the game's beds and chests are drawn with by their block entities (FG3), each averaged into
	 * {@code averages}. Render thread, as the block atlas's: the textures' pixels are read here and never by a worker.
	 * Only the game's own blocks: a mod's bed or chest may be drawn with textures of its own, and keeps its particle's.
	 */
	private static void entityLooks(Map<net.minecraft.world.level.block.Block, TextureAtlasSprite> into, Map<TextureAtlasSprite, float[]> averages) {
		try {
			for (net.minecraft.world.level.block.Block block : net.minecraft.core.registries.BuiltInRegistries.BLOCK)
				if (block instanceof net.minecraft.world.level.block.BedBlock bed
					&& "minecraft".equals(net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(block).getNamespace()))
					into.put(block, net.minecraft.client.renderer.Sheets.BED_TEXTURES[bed.getColor().getId()].sprite());
			into.put(net.minecraft.world.level.block.Blocks.CHEST, net.minecraft.client.renderer.Sheets.CHEST_LOCATION.sprite());
			into.put(net.minecraft.world.level.block.Blocks.TRAPPED_CHEST, net.minecraft.client.renderer.Sheets.CHEST_TRAP_LOCATION.sprite());
			into.put(net.minecraft.world.level.block.Blocks.ENDER_CHEST, net.minecraft.client.renderer.Sheets.ENDER_CHEST_LOCATION.sprite());
		} catch (RuntimeException e) {
			// an atlas not there (a resource pack that broke it): the particle textures, as before
			into.clear();
			return;
		}
		for (TextureAtlasSprite sprite : into.values())
			averages.computeIfAbsent(sprite, TextureColours::average);
	}

	/**
	 * Whether the game's textures are no longer the ones this was read from: the atlas has another missing-texture
	 * sprite. Not while the atlas is being reloaded (it has none then): the next tick after, when it is ready. Render
	 * thread only.
	 */
	public boolean stale(Minecraft mc) {
		TextureAtlasSprite now = missingSprite(mc.getModelManager().getAtlas(InventoryMenu.BLOCK_ATLAS));
		return now != null && now != missing;
	}

	/** The atlas's missing-texture sprite, or null while it has none (between clearing and filling it on a reload). */
	@Nullable
	private static TextureAtlasSprite missingSprite(TextureAtlas atlas) {
		try {
			return atlas.getSprite(MissingTextureAtlasSprite.getLocation());
		} catch (IllegalStateException e) {
			return null;
		}
	}

	private static float[] average(TextureAtlasSprite sprite) {
		int width = sprite.contents().width(), height = sprite.contents().height();
		// a very large texture is sampled, not read whole: its average does not need every pixel
		int step = Math.max(1, Math.max(width, height) / 64);
		double red = 0, green = 0, blue = 0, opaque = 0;
		int count = 0;
		try {
			for (int y = 0; y < height; y += step)
				for (int x = 0; x < width; x += step) {
					// the game's pixels are alpha, blue, green, red from the high byte down
					int pixel = sprite.getPixelRGBA(0, x, y);
					float alpha = (pixel >>> 24) / 255f;
					red += TO_LINEAR[pixel & 255] * alpha;
					green += TO_LINEAR[pixel >> 8 & 255] * alpha;
					blue += TO_LINEAR[pixel >> 16 & 255] * alpha;
					opaque += alpha;
					count++;
				}
		} catch (RuntimeException e) {
			// a texture whose pixels cannot be read (not RGBA, or already freed) counts as not there
			return new float[] {0, 0, 0, 0};
		}
		if (opaque <= 0)
			return new float[] {0, 0, 0, 0};
		return new float[] {(float) (red / opaque), (float) (green / opaque), (float) (blue / opaque), (float) (opaque / count)};
	}

	@Override
	public boolean tinted(BlockState state) {
		if (state.getBlock() instanceof LiquidBlock)
			return true;
		BakedModel model = blocks.getBlockModel(state);
		RandomSource random = RandomSource.create(42);
		for (int i = 0; i <= ALL.length; i++)
			for (BakedQuad quad : model.getQuads(state, i == ALL.length ? null : ALL[i], random, ModelData.EMPTY, null))
				if (quad.isTinted())
					return true;
		return false;
	}

	@Override
	public long colours(BlockState state, @Nullable Holder<Biome> biome) {
		Tint tint = new Tint(state, biome);
		float[] top = new float[4], side = new float[4];
		if (state.getBlock() instanceof LiquidBlock) {
			FluidState fluid = state.getFluidState();
			IClientFluidTypeExtensions look = IClientFluidTypeExtensions.of(fluid);
			TextureAtlasSprite sprite = source.get(look.getStillTexture(fluid, tint, BlockPos.ZERO));
			over(top, sprite, look.getTintColor(fluid, tint, BlockPos.ZERO));
			System.arraycopy(top, 0, side, 0, 4);
		} else {
			BakedModel model = blocks.getBlockModel(state);
			RandomSource random = RandomSource.create(42);
			List<BakedQuad> loose = model.getQuads(state, null, random, ModelData.EMPTY, null);
			face(top, model, loose, state, Direction.UP, tint, random);
			for (Direction direction : SIDES)
				face(side, model, loose, state, direction, tint, random);
			// a model with no faces that way (a crop, which is two crossed sheets): all of it, then (a block its block entity
			// draws) the texture that draws it, then its particle's texture
			if (top[3] == 0 && side[3] == 0) {
				for (BakedQuad quad : loose)
					over(top, quad, tint);
				if (top[3] == 0)
					over(top, entityLooks.get(state.getBlock()), -1);
				if (top[3] == 0)
					over(top, model.getParticleIcon(ModelData.EMPTY), -1);
			}
			if (top[3] == 0)
				System.arraycopy(side, 0, top, 0, 4);
			if (side[3] == 0)
				System.arraycopy(top, 0, side, 0, 4);
		}
		if (top[3] == 0)
			throw new IllegalStateException("no texture for " + state);
		return FarMaterials.colours(pack(top), pack(side));
	}

	/**
	 * How opaque the game's still water texture is on average, 0 to 1, as near water draws it texel by texel; or -1 if it
	 * is not known. For far water, which must be as see-through as the near water it joins.
	 */
	public float waterOpacity() {
		try {
			TextureAtlasSprite sprite = source.get(IClientFluidTypeExtensions.of(net.minecraft.world.level.material.Fluids.WATER).getStillTexture());
			float[] average = sprite == null ? null : averages.get(sprite);
			return average == null || average[3] <= 0 ? -1 : average[3];
		} catch (RuntimeException e) {
			return -1;
		}
	}

	/** Lays the textures of one face of a model over what is in {@code into}. */
	private void face(float[] into, BakedModel model, List<BakedQuad> loose, BlockState state, Direction direction, Tint tint, RandomSource random) {
		float[] face = new float[4];
		for (BakedQuad quad : model.getQuads(state, direction, random, ModelData.EMPTY, null))
			over(face, quad, tint);
		for (BakedQuad quad : loose)
			if (quad.getDirection() == direction)
				over(face, quad, tint);
		if (face[3] == 0)
			return;
		// the four sides are averaged: each adds its colour by its share
		if (into[3] == 0) {
			System.arraycopy(face, 0, into, 0, 3);
			into[3] = 1;
		} else {
			float share = 1 / (into[3] + 1);
			for (int i = 0; i < 3; i++)
				into[i] += (face[i] - into[i]) * share;
			into[3] += 1;
		}
	}

	private void over(float[] into, BakedQuad quad, Tint tint) {
		over(into, quad.getSprite(), quad.isTinted() ? tint.of(quad.getTintIndex()) : -1);
	}

	/** Lays a texture, under a tint (0xRRGGBB in the low bytes; -1 for none), over what is in {@code into} by how much it covers. */
	private void over(float[] into, @Nullable TextureAtlasSprite sprite, int tint) {
		float[] average = sprite == null ? null : averages.get(sprite);
		if (average == null || average[3] == 0)
			return;
		float red = average[0] * TO_LINEAR[tint >> 16 & 255], green = average[1] * TO_LINEAR[tint >> 8 & 255], blue = average[2] * TO_LINEAR[tint & 255];
		float covers = into[3] == 0 ? 1 : average[3];
		into[0] += (red - into[0]) * covers;
		into[1] += (green - into[1]) * covers;
		into[2] += (blue - into[2]) * covers;
		into[3] = 1;
	}

	private static int pack(float[] linear) {
		return toSrgb(linear[0]) << 16 | toSrgb(linear[1]) << 8 | toSrgb(linear[2]);
	}

	private static int toSrgb(float linear) {
		return Math.max(0, Math.min(255, Math.round((float) Math.pow(linear, 1 / 2.2) * 255)));
	}

	/**
	 * What the game's colour providers are asked through: a world that is one block in one biome. A provider that wants
	 * more of the world than that (its light, a block entity) gets an exception, and the material falls back to its
	 * map colour.
	 */
	private final class Tint implements BlockAndTintGetter {
		private final BlockState state;
		@Nullable
		private final Holder<Biome> biome;

		Tint(BlockState state, @Nullable Holder<Biome> biome) {
			this.state = state;
			this.biome = biome;
		}

		/** The colour the game tints this layer of the block with, or -1 for none. */
		int of(int tintIndex) {
			// with no biome, the provider is asked as the game asks it for an item: it answers with its usual colour
			return biome == null ? blockColors.getColor(state, null, null, tintIndex) : blockColors.getColor(state, this, BlockPos.ZERO, tintIndex);
		}

		@Override
		public int getBlockTint(BlockPos pos, ColorResolver resolver) {
			return biome == null ? -1 : resolver.getColor(biome.value(), pos.getX(), pos.getZ());
		}

		@Override
		public float getShade(Direction direction, boolean shade) {
			return 1;
		}

		@Override
		public LevelLightEngine getLightEngine() {
			throw new UnsupportedOperationException("far terrain colours have no light");
		}

		@Override
		public BlockEntity getBlockEntity(BlockPos pos) {
			return null;
		}

		@Override
		public BlockState getBlockState(BlockPos pos) {
			return state;
		}

		@Override
		public FluidState getFluidState(BlockPos pos) {
			return state.getFluidState();
		}

		@Override
		public int getHeight() {
			return 384;
		}

		@Override
		public int getMinBuildHeight() {
			return -64;
		}
	}
}
