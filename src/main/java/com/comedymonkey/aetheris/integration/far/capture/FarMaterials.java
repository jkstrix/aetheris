package com.comedymonkey.aetheris.integration.far.capture;

import java.util.Arrays;
import java.util.concurrent.ConcurrentHashMap;

import javax.annotation.Nullable;

import com.comedymonkey.aetheris.far.FarTile;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.level.material.MapColor;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * What every block state is to far terrain, worked out once and remembered: its token for {@link TileBuilder} (full
 * block, cover or nothing; which material), and each material's palette entry (colours, flags, light given off) in
 * each biome that colours it. Safe from any thread. Runs on a dedicated server as well as a client: where the colours
 * come from is the one part that differs, and is passed in ({@link Colours}).
 *
 * <h2>Materials</h2>
 * A material is a block, not a block state: every state of oak leaves is one material, every level of flowing water
 * is water. A state that gives off a different light from its block's usual state (a lit lamp, a lit furnace) is a
 * material of its own. A block that is not itself a full block but holds a fluid (seagrass, kelp, a waterlogged
 * fence) is that fluid. Colours are taken from the block's usual state.
 * <p>
 * A block the game draws with its block entity's renderer rather than with a model (a chest, a bed, a sign, a banner, a
 * skull, a shulker box, many of Create's machines) is left out, as air is: far terrain shows what is under or behind
 * it. Its model has no faces, so there is nothing to take its colour from but the particle icon, which is mostly the
 * wrong colour (every bed was the colour of oak planks), and seen from far such a block is a speck on the ground at
 * most. A block that has a block entity but is drawn with a model (a furnace, a hopper, a barrel) is kept as any other.
 * A block entity's block that holds a fluid (a waterlogged chest) is that fluid, as for any block that is not kept.
 */
public final class FarMaterials {
	/** Where a material's colours come from: the real textures on a client, the game's map colours on a server. */
	public interface Colours {
		/**
		 * A material's colour seen from above and from the side, packed by {@link FarMaterials#colours}.
		 *
		 * @param biome the biome it is in; null for a material {@link #tinted} said no biome colours
		 */
		long colours(BlockState state, @Nullable Holder<Biome> biome);

		/** Whether the biome a block is in changes its colour (grass, leaves, water). */
		boolean tinted(BlockState state);
	}

	/** Packs two 0xRRGGBB colours for {@link Colours#colours}. */
	public static long colours(int top, int side) {
		return (long) (top & 0xFFFFFF) | (long) (side & 0xFFFFFF) << 24;
	}

	/**
	 * Whether blocks drawn by their block entity alone are kept in far terrain, coloured by their particle icon, as they
	 * were before they were left out. Off by default: {@code -Daetheris.farBlockEntities=true} keeps them. Read once.
	 */
	public static final boolean KEEP_BLOCK_ENTITIES = Boolean.parseBoolean(System.getProperty("aetheris.farBlockEntities", "false"));

	private final Colours colours;
	private final boolean keepBlockEntities;
	private final ConcurrentHashMap<BlockState, Integer> tokens = new ConcurrentHashMap<>();
	private final ConcurrentHashMap<BlockState, Integer> materialIds = new ConcurrentHashMap<>();
	private final ConcurrentHashMap<Holder<Biome>, Integer> biomeIds = new ConcurrentHashMap<>();
	private final ConcurrentHashMap<Long, Long> entries = new ConcurrentHashMap<>();
	// read without a lock: the arrays are replaced, never changed in place below their count
	private volatile BlockState[] materialStates = new BlockState[256];
	private volatile Object[] biomes = new Object[64];
	private int materialCount, biomeCount;

	public FarMaterials(Colours colours) {
		this(colours, KEEP_BLOCK_ENTITIES);
	}

	/** @param keepBlockEntities whether blocks drawn by their block entity alone are kept (for tests; otherwise {@link #KEEP_BLOCK_ENTITIES}) */
	public FarMaterials(Colours colours, boolean keepBlockEntities) {
		this.colours = colours;
		this.keepBlockEntities = keepBlockEntities;
	}

	/** The state's token for {@link TileBuilder}; 0 for a state far terrain leaves out. */
	public int token(BlockState state) {
		Integer known = tokens.get(state);
		if (known != null)
			return known;
		int token = classify(state);
		tokens.put(state, token);
		return token;
	}

	/** The number far terrain knows a biome by, for {@link #material}. */
	public int biomeIndex(Holder<Biome> biome) {
		Integer known = biomeIds.get(biome);
		if (known != null)
			return known;
		synchronized (this) {
			known = biomeIds.get(biome);
			if (known != null)
				return known;
			if (biomeCount == biomes.length)
				biomes = Arrays.copyOf(biomes, biomeCount * 2);
			biomes[biomeCount] = biome;
			biomeIds.put(biome, biomeCount);
			return biomeCount++;
		}
	}

	/** The block state a material's colours are taken from. */
	public BlockState state(int material) {
		return materialStates[material];
	}

	/** The biome behind a number from {@link #biomeIndex}. */
	@SuppressWarnings("unchecked")
	public Holder<Biome> biome(int index) {
		return (Holder<Biome>) biomes[index];
	}

	/**
	 * A material's palette entry (FarTile.material).
	 *
	 * @param biome from {@link #biomeIndex}, or -1 for a material no biome colours
	 */
	public long material(int material, int biome) {
		Long key = (long) (biome + 1) << 32 | material;
		Long known = entries.get(key);
		if (known != null)
			return known;
		long entry = entry(state(material), biome < 0 ? null : biome(biome));
		entries.put(key, entry);
		return entry;
	}

	/**
	 * The palette entry of a block state's material, for a state that did not come through {@link #token}: one named by
	 * the other side of a connection.
	 *
	 * @param biome the biome it is in, or null
	 */
	public long material(BlockState state, @Nullable Holder<Biome> biome) {
		return material(materialId(state), biome == null ? -1 : biomeIndex(biome));
	}

	/** A palette entry for a state in a biome, straight from the colour source: not remembered. */
	public long entry(BlockState state, @Nullable Holder<Biome> biome) {
		long both;
		try {
			both = colours.colours(state, biome);
		} catch (RuntimeException e) {
			// a mod's colour code that wants a real world; the map colour needs none
			both = MapColours.INSTANCE.colours(state, biome);
		}
		return FarTile.material((int) (both & 0xFFFFFF), (int) (both >> 24 & 0xFFFFFF), flags(state), emission(state));
	}

	private static int flags(BlockState state) {
		int traits = 0;
		if (state.getBlock() instanceof LiquidBlock)
			traits |= isWater(state.getFluidState()) ? MaterialRules.IS_WATER : MaterialRules.IS_OTHER_LIQUID;
		if (state.getBlock() instanceof LeavesBlock || state.is(BlockTags.LEAVES))
			traits |= MaterialRules.IS_LEAVES;
		MapColor map = mapColour(state);
		if (state.is(BlockTags.SNOW) || state.is(BlockTags.ICE) || map == MapColor.SNOW || map == MapColor.ICE)
			traits |= MaterialRules.IS_SNOW_OR_ICE;
		if (state.is(BlockTags.PLANKS) || state.is(BlockTags.WOOL) || state.is(BlockTags.STONE_BRICKS) || state.is(BlockTags.STAIRS)
			|| state.is(BlockTags.SLABS) || state.is(BlockTags.WALLS))
			traits |= MaterialRules.IS_BUILT;
		return MaterialRules.flags(BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath(), traits);
	}

	/** Water by the game's tag, which mods add their own kinds of water to, or the game's own water whatever the tags say. */
	private static boolean isWater(FluidState fluid) {
		return fluid.is(FluidTags.WATER) || fluid.getType().isSame(Fluids.WATER);
	}

	/** The light a state gives off with no world around it, 0 to 15. */
	static int emission(BlockState state) {
		try {
			return state.getLightEmission(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
		} catch (RuntimeException e) {
			return 0;
		}
	}

	static MapColor mapColour(BlockState state) {
		try {
			return state.getMapColor(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
		} catch (RuntimeException e) {
			return MapColor.STONE;
		}
	}

	private int classify(BlockState state) {
		if (state.isAir())
			return 0;
		RenderShape shape = state.getRenderShape();
		boolean shown = shape == RenderShape.MODEL || shape == RenderShape.ENTITYBLOCK_ANIMATED && keepBlockEntities;
		int kind = shown ? shapeKind(state) : 0;
		BlockState drawn = state;
		boolean fluid = false;
		if (kind != TileBuilder.FULL) {
			FluidState held = state.getFluidState();
			if (!held.isEmpty()) {
				drawn = held.createLegacyBlock();
				if (drawn.isAir())
					return 0;
				kind = TileBuilder.FULL;
				fluid = true;
			}
		}
		if (kind == 0)
			return 0;
		BlockState usual = drawn.getBlock().defaultBlockState();
		BlockState from = emission(usual) == emission(drawn) ? usual : drawn;
		boolean tinted;
		try {
			tinted = fluid || colours.tinted(from);
		} catch (RuntimeException e) {
			tinted = false;
		}
		return TileBuilder.token(materialId(from), kind, tinted, !fluid && opaque(state));
	}

	private int materialId(BlockState from) {
		Integer known = materialIds.get(from);
		if (known != null)
			return known;
		synchronized (this) {
			known = materialIds.get(from);
			if (known != null)
				return known;
			if (materialCount == materialStates.length)
				materialStates = Arrays.copyOf(materialStates, materialCount * 2);
			// written before the number is given out below, so whoever has the number can read the state
			materialStates[materialCount] = from;
			materialIds.put(from, materialCount);
			return materialCount++;
		}
	}

	private static boolean opaque(BlockState state) {
		try {
			return state.canOcclude() && state.isSolidRender(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
		} catch (RuntimeException e) {
			return state.canOcclude();
		}
	}

	/** Full block, cover or nothing, by the state's outline with no world around it (as the game works out its own shape cache). */
	private static int shapeKind(BlockState state) {
		try {
			VoxelShape shape = state.getShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
			if (shape.isEmpty())
				return 0;
			double[] volume = new double[1];
			shape.forAllBoxes((x0, y0, z0, x1, y1, z1) -> volume[0] += (x1 - x0) * (y1 - y0) * (z1 - z0));
			double footprint = (shape.max(net.minecraft.core.Direction.Axis.X) - shape.min(net.minecraft.core.Direction.Axis.X))
				* (shape.max(net.minecraft.core.Direction.Axis.Z) - shape.min(net.minecraft.core.Direction.Axis.Z));
			return MaterialRules.kind(volume[0], footprint, shape.min(net.minecraft.core.Direction.Axis.Y));
		} catch (RuntimeException e) {
			// a mod's block whose shape needs its block entity: go by whether it hides what is behind it
			return state.canOcclude() ? TileBuilder.FULL : 0;
		}
	}
}
