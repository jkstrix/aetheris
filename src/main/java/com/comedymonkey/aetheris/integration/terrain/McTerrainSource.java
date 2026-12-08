package com.comedymonkey.aetheris.integration.terrain;

import java.util.List;
import java.util.function.Supplier;

import com.comedymonkey.aetheris.mesh.QuadWriter;
import com.comedymonkey.aetheris.mesh.SectionMesh;
import com.comedymonkey.aetheris.mesh.TerrainVertex;
import com.comedymonkey.aetheris.scene.SectionKey;
import com.comedymonkey.aetheris.terrain.TerrainStreamer;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.ItemBlockRenderTypes;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.block.BlockRenderDispatcher;
import net.minecraft.client.renderer.block.ModelBlockRenderer;
import net.minecraft.client.renderer.chunk.RenderChunkRegion;
import net.minecraft.client.renderer.chunk.RenderRegionCache;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.material.FluidState;
import net.neoforged.neoforge.client.ClientHooks;
import net.neoforged.neoforge.client.event.AddSectionGeometryEvent;
import net.neoforged.neoforge.client.model.data.ModelData;

/**
 * The client's world, as the terrain streamer sees it: which sections are ready to mesh, and how to mesh one.
 * <p>
 * Meshing a section follows what Minecraft's own section compiler does, block for block, so the result contains what
 * vanilla's would: every block model with its mod-supplied model data and render layers, every fluid including mods'
 * own fluid renderers, and geometry mods add through NeoForge's section geometry event. The differences are where the
 * vertices go ({@link QuadSink}) and that directional shade is left out ({@link UnshadedRegion}). Block entities and
 * the visibility graph are not handled here: Minecraft's compiler still does those.
 * <p>
 * As in vanilla, the section's blocks are copied on the render thread and meshed on a worker.
 */
public final class McTerrainSource implements TerrainStreamer.Source {
	/** Per worker thread: the two passes' writers, reused from section to section. */
	private static final ThreadLocal<QuadWriter[]> WRITERS = ThreadLocal.withInitial(() -> new QuadWriter[] {new QuadWriter(4096), new QuadWriter(512)});

	/** The game's copies of chunks, shared by the snapshots of one batch; null between batches. */
	private RenderRegionCache batch;

	@Override
	public void beginBatch() {
		batch = new RenderRegionCache();
	}

	@Override
	public void endBatch() {
		batch = null;
	}

	@Override
	public Snapshot snapshot(long section) {
		Minecraft mc = Minecraft.getInstance();
		ClientLevel level = mc.level;
		if (level == null)
			return Snapshot.EMPTY;
		SectionPos pos = SectionPos.of(SectionKey.x(section), SectionKey.y(section), SectionKey.z(section));
		// a mesh reads its neighbours (hidden faces, ambient occlusion, fluid heights), so all eight must be there
		for (int dz = -1; dz <= 1; dz++)
			for (int dx = -1; dx <= 1; dx++)
				if (level.getChunkSource().getChunk(pos.x() + dx, pos.z() + dz, ChunkStatus.FULL, false) == null)
					return Snapshot.WAITING;
		// mods' extra section geometry is asked for here, on the render thread, as vanilla does
		List<AddSectionGeometryEvent.AdditionalSectionRenderer> extra = ClientHooks.gatherAdditionalRenderers(pos.origin(), level);
		// a section with no blocks of its own is still built when a mod has geometry to add to it, as the game does
		// (one cache for a frame's batch, as the game has: the sections of a column all need the same nine chunks' copies)
		RenderRegionCache regions = batch != null ? batch : new RenderRegionCache();
		RenderChunkRegion region = regions.createRegion(level, pos, extra.isEmpty());
		if (region == null)
			return Snapshot.EMPTY;
		BlockRenderDispatcher blocks = mc.getBlockRenderer();
		Supplier<SectionMesh> job = () -> mesh(pos, region, extra, blocks, true);
		return new Snapshot(State.READY, job);
	}

	/**
	 * Meshes sixteen blocks cubed of something that is not the game's own terrain, exactly as a terrain section is meshed:
	 * a Create contraption's blocks, as Create keeps them in a world of the contraption's own. Its positions are relative
	 * to the cube's corner, which is to be at a multiple of sixteen. On the render thread: the blocks are read where they
	 * are, not copied.
	 */
	public static SectionMesh meshBlocks(net.minecraft.world.level.BlockAndTintGetter blocks, int cornerX, int cornerY, int cornerZ) {
		return mesh(SectionPos.of(SectionPos.blockToSectionCoord(cornerX), SectionPos.blockToSectionCoord(cornerY), SectionPos.blockToSectionCoord(cornerZ)), blocks,
			List.of(), Minecraft.getInstance().getBlockRenderer(), false);
	}

	/** @param world whether the blocks are the world's own (a section of terrain), and not a moving structure's */
	private static SectionMesh mesh(SectionPos pos, net.minecraft.world.level.BlockAndTintGetter region, List<AddSectionGeometryEvent.AdditionalSectionRenderer> extra,
		BlockRenderDispatcher blocks, boolean world) {
		long start = System.nanoTime();
		QuadWriter[] writers = WRITERS.get();
		// a section that failed part-way on this thread left its quads in the writers; they are not this section's
		writers[0].reset();
		writers[1].reset();
		QuadSink opaque = new QuadSink(writers[0]), translucent = new QuadSink(writers[1]);
		UnshadedRegion unshaded = new UnshadedRegion(region);
		BlockPos origin = pos.origin();
		PoseStack pose = new PoseStack();
		RandomSource random = RandomSource.create();
		ShoreDistance shore = null;
		float[] lights = new float[0];
		int lightCount = 0;
		// (the lights cast by blocks whose textures have glowing parts, with that setting on: TextureLights; the world's own
		// blocks only)
		TextureLights.Gathering glowingTextures = world ? TextureLights.gathering() : null;
		ModelBlockRenderer.enableCaching();
		try {
			for (BlockPos at : BlockPos.betweenClosed(origin, origin.offset(15, 15, 15))) {
				BlockState state = region.getBlockState(at);
				FluidState fluid = state.getFluidState();
				// A block that gives light is recorded as a light source. Of a light-giving fluid itself (lava; not a lantern
				// or a sea pickle that merely stands in water) only the surface counts, and not every block of that: a lake
				// of lava is otherwise thousands of lights, and would crowd out every torch near it. Along its shore, where
				// its light falls on something, one block in four; out in the lake one in sixteen. (One in four all over, a
				// lake of four hundred blocks was a hundred lights; the sixty or so nearest the camera were used, and the
				// banks further off had none and stood dark beside it.)
				int emission = state.getLightEmission(region, at);
				if (glowingTextures != null && state.getRenderShape() == RenderShape.MODEL)
					glowingTextures.offer(state, region, at, emission, blocks);
				if (emission > 0 && state.getBlock() instanceof net.minecraft.world.level.block.LiquidBlock) {
					boolean atEdge = region.getFluidState(at.east()).isEmpty() || region.getFluidState(at.west()).isEmpty()
						|| region.getFluidState(at.south()).isEmpty() || region.getFluidState(at.north()).isEmpty();
					int every = atEdge ? 1 : 3;
					if ((at.getX() & every) != 0 || (at.getZ() & every) != 0 || !region.getFluidState(at.above()).isEmpty())
						emission = 0;
				}
				// (of a portal, every other block up: a tall one is otherwise a column of lights)
				if (emission > 0 && state.is(net.minecraft.world.level.block.Blocks.NETHER_PORTAL) && (at.getY() & 1) != 0)
					emission = 0;
				if (emission > 0 && lightCount < MAX_LIGHTS_PER_SECTION) {
					if ((lightCount + 1) * SectionMesh.LIGHT_FLOATS > lights.length)
						lights = java.util.Arrays.copyOf(lights, Math.max(8, lightCount * 2) * SectionMesh.LIGHT_FLOATS);
					int base = lightCount++ * SectionMesh.LIGHT_FLOATS;
					// (lava's light is deep orange, and wavers: see FLICKERS; a portal's is a dark red, and wavers too)
					boolean molten = state.getBlock() instanceof net.minecraft.world.level.block.LiquidBlock;
					boolean torn = state.is(net.minecraft.world.level.block.Blocks.NETHER_PORTAL);
					float[] colour = molten ? MOLTEN : torn ? TORN : lightColour(state);
					// (with Glowing Textures Give Light, another mod's block whose textures say what of it glows gives light of
					// that colour: TextureLights.lampColour)
					float[] painted = molten || torn || glowingTextures == null ? null : glowingTextures.lampColour(state, blocks);
					if (painted != null)
						colour = painted;
					lights[base] = SectionPos.sectionRelative(at.getX()) + 0.5f;
					// (lava's light is from its surface, a little over it: from the middle of the block, below the rim of
					// the bank, it reached nothing that did not stand up out of the ground)
					lights[base + 1] = SectionPos.sectionRelative(at.getY()) + (state.getBlock() instanceof net.minecraft.world.level.block.LiquidBlock ? 1.05f : 0.5f);
					lights[base + 2] = SectionPos.sectionRelative(at.getZ()) + 0.5f;
					lights[base + 3] = emission;
					lights[base + 4] = colour[0];
					lights[base + 5] = colour[1];
					// (which way the light is thrown rides in with the blue: see aim)
					lights[base + 6] = colour[2] + AIM_STEP * (aim(state, blocks) + (molten || torn ? FLICKERS : 0) + (torn ? RIFT : 0)
						+ (state.is(net.minecraft.world.level.block.Blocks.BEACON) ? BEAM : 0) + (state.is(net.minecraft.world.level.block.Blocks.END_PORTAL) ? VOID : 0));
				}
				if (!fluid.isEmpty()) {
					// a fluid that gives light (lava) is its own light all over: it is not lit by anything, itself included
					QuadSink sink = sinkFor(ItemBlockRenderTypes.getRenderLayer(fluid), opaque, translucent,
						TerrainVertex.FLAG_FLUID | (fluid.createLegacyBlock().getLightEmission() > 0 ? TerrainVertex.FLAG_EMITS_WHOLE : 0));
					// water's vertices carry how far they are from the shore, for the waves
					if (fluid.is(net.minecraft.tags.FluidTags.WATER)) {
						if (shore == null)
							shore = new ShoreDistance(region, origin, world);
						sink.shore(shore);
					}
					// a lava fall's faces carry where the fall begins, for the look to draw them falling (LavaFalls; not for a
					// moving structure's lava, whose places are its own and not the world's)
					int fall = LavaFalls.ON && world && fluid.is(net.minecraft.tags.FluidTags.LAVA) ? LavaFalls.mark(region, at) : 0;
					if (fall != 0)
						sink.marked(fall);
					blocks.renderLiquid(at, unshaded, sink, state, fluid);
					sink.shore(null);
					if (fall != 0)
						sink.marked(0);
				}
				// An End portal is not a model: the game draws it block by block with a renderer of its own. With the look
				// on, the engine draws it (shaders/lib/endvoid.glsl) on a face laid a hair over the game's, which is then
				// behind it and unseen. The face is laid always; the shader draws nothing on it with the look off.
				// (The portal's top, and its underside, which the game draws lower down; and all six faces of an End gateway,
				// which the game draws the same way.)
				boolean gateway = state.is(net.minecraft.world.level.block.Blocks.END_GATEWAY);
				if (gateway || state.is(net.minecraft.world.level.block.Blocks.END_PORTAL)) {
					opaque.flags(0);
					opaque.marked(END_OCEAN);
					float x = SectionPos.sectionRelative(at.getX()), y = SectionPos.sectionRelative(at.getY()), z = SectionPos.sectionRelative(at.getZ());
					float out = gateway ? 0.004f : 0, bottom = gateway ? -out : 0.37f, top = gateway ? 1 + out : 0.755f;
					for (net.minecraft.core.Direction face : net.minecraft.core.Direction.values())
						if (gateway || face.getAxis() == net.minecraft.core.Direction.Axis.Y)
							endFace(opaque, face, x - out, bottom, z - out, x + 1 + out, y + top, z + 1 + out, y);
					opaque.marked(0);
				}
				if (state.getRenderShape() == RenderShape.MODEL) {
					BakedModel model = blocks.getBlockModel(state);
					ModelData data = model.getModelData(unshaded, at, state, region.getModelData(at));
					random.setSeed(state.getSeed(at));
					for (RenderType layer : model.getRenderTypes(state, random, data)) {
						java.util.Set<net.minecraft.client.renderer.texture.TextureAtlasSprite> glowing = glows(state, blocks);
						// a Nether portal, and the obsidian that holds it, are marked for what the look makes of them
						boolean portal = state.is(net.minecraft.world.level.block.Blocks.NETHER_PORTAL);
						boolean rift = portal || (state.is(net.minecraft.world.level.block.Blocks.OBSIDIAN) || state.is(net.minecraft.world.level.block.Blocks.CRYING_OBSIDIAN))
							&& touchesRift(region, at);
						QuadSink sink = sinkFor(layer, opaque, translucent, (glowing == NONE || portal ? 0 : TerrainVertex.FLAG_EMITS) | (rift ? TerrainVertex.FLAG_RIFT : 0));
						sink.glowing(glowing == ANY ? null : glowing);
						sink.carried(portal ? riftPlace(state, region, at) : null);
						sink.joined(joined(state, region, at));
						// (the frame of an End portal that is open is marked for what the look makes of it)
						boolean endFrame = state.is(net.minecraft.world.level.block.Blocks.END_PORTAL_FRAME) && besideEndPortal(region, at);
						// (and ice, which the rays let less light through than glass: TerrainVertex.MATERIAL_ICE)
						sink.marked(endFrame ? END_FRAME : state.is(net.minecraft.tags.BlockTags.ICE) ? TerrainVertex.MATERIAL_ICE : 0);
						// (the one pose set to this block's place, the same matrix pushPose and translate made from the identity;
						// pushPose made a new pose of two matrices for every block and layer: found profiling the flight, batch 3)
						pose.last().pose().translation(SectionPos.sectionRelative(at.getX()), SectionPos.sectionRelative(at.getY()), SectionPos.sectionRelative(at.getZ()));
						pose.last().normal().identity();
						blocks.renderBatched(state, at, unshaded, pose, sink, true, random, data, layer);
						sink.finishPending();
						sink.glowing(null);
						sink.carried(null);
						sink.joined(null);
						sink.marked(0);
					}
				}
			}
			// mods' extra geometry draws against the plain region, so it keeps whatever shading its renderer applies
			// Each layer a mod asks for gets a sink of its own, with that layer's marks: a mod's renderer may take two
			// layers' consumers first and write to them afterwards, and one shared sink would mark the first's quads as
			// the second's.
			if (!extra.isEmpty() && region instanceof RenderChunkRegion chunkRegion) {
				java.util.Map<RenderType, QuadSink> own = new java.util.IdentityHashMap<>();
				ClientHooks.addAdditionalGeometry(extra, layer -> (VertexConsumer) own.computeIfAbsent(layer, wanted -> {
					boolean blended = wanted == RenderType.translucent() || wanted == RenderType.tripwire();
					QuadSink sink = new QuadSink(writers[blended ? 1 : 0]);
					sink.flags(blended ? 0 : flagsFor(wanted));
					return sink;
				}), chunkRegion, pose);
				own.values().forEach(QuadSink::finishPending);
			}
			opaque.finishPending();
			translucent.finishPending();
		} finally {
			ModelBlockRenderer.clearCache();
		}
		// (after the section's own lights, in the room they leave)
		if (glowingTextures != null) {
			float[] cast = glowingTextures.lights(MAX_LIGHTS_PER_SECTION - lightCount);
			if (cast.length > 0) {
				lights = java.util.Arrays.copyOf(lights, lightCount * SectionMesh.LIGHT_FLOATS + cast.length);
				System.arraycopy(cast, 0, lights, lightCount * SectionMesh.LIGHT_FLOATS, cast.length);
				lightCount += cast.length / SectionMesh.LIGHT_FLOATS;
			}
		}
		return new SectionMesh(writers[0].takeCutoutLast(), writers[1].take(), System.nanoTime() - start,
			lightCount == 0 ? null : java.util.Arrays.copyOf(lights, lightCount * SectionMesh.LIGHT_FLOATS));
	}

	/** A section with more light sources than this has the rest left out (they still light by the game's light levels). */
	private static final int MAX_LIGHTS_PER_SECTION = 64;
	private static final float[] PLAIN = {1, 1, 1}, SOUL = {0.45f, 0.8f, 1.15f}, RED = {1.15f, 0.3f, 0.25f}, FIRE = {1.1f, 0.8f, 0.55f},
		COOL = {0.8f, 0.95f, 1.15f}, PURPLE = {0.85f, 0.6f, 1.2f}, GREEN = {0.6f, 1.1f, 0.6f};

	/**
	 * A light-giving block's colour, relative to plain torchlight (which the game's own lightmap already tints warm).
	 * The game has no colour for a light, so this goes by the block's name; anything not recognised is plain.
	 */
	private static final java.util.concurrent.ConcurrentHashMap<BlockState, java.util.Set<net.minecraft.client.renderer.texture.TextureAtlasSprite>> GLOWS = new java.util.concurrent.ConcurrentHashMap<>();
	/** Stands for "no part of it glows" and for "any part of it may" (a block that is never dark: glowstone, a torch). */
	private static final java.util.Set<net.minecraft.client.renderer.texture.TextureAtlasSprite> NONE = java.util.Set.of(), ANY = new java.util.HashSet<>();

	/**
	 * Which of a block's textures are what gives its light, so that the bright parts of them glow: a lamp's lit face, a
	 * torch's flame, a furnace's burning front. {@link #NONE} for a block no part of which does, {@link #ANY} for one
	 * all of which may. Not the casing of a block that gives light because of what is in it: a tank is as bright with
	 * lava in it as with water, and it is the lava that glows (the owner, of a copper tank drawn glowing: "it's the lava
	 * inside this that's emissive, not the casing; if there was water in it it wouldn't glow").
	 * <p>
	 * This is a guess, made only for a block whose model does not say for itself: a model that marks faces as giving
	 * light ("neoforge_data": {"block_light": ...}) has those faces glow and no others ({@link QuadSink#declaresLight}).
	 * The guess: the state itself must give light, and what glows is the textures it has that the same block's dark
	 * states have not (those one change of a property away: the lamp switched off, the tank holding water).
	 */
	private static java.util.Set<net.minecraft.client.renderer.texture.TextureAtlasSprite> glows(BlockState state, BlockRenderDispatcher blocks) {
		java.util.Set<net.minecraft.client.renderer.texture.TextureAtlasSprite> known = GLOWS.get(state);
		if (known != null)
			return known;
		java.util.Set<net.minecraft.client.renderer.texture.TextureAtlasSprite> glows = NONE;
		// (a block that gives barely any light does not glow: an End portal's frame gives a light of 1, and with its pale
		// stone taken for a lamp's bright part the whole frame shone white)
		if (state.getLightEmission() >= 3) {
			java.util.List<net.minecraft.client.renderer.block.model.BakedQuad> lit = quads(state, blocks);
			boolean declared = false;
			for (net.minecraft.client.renderer.block.model.BakedQuad quad : lit)
				declared |= QuadSink.declaresLight(quad);
			if (!declared) {
				boolean anyDark = false;
				java.util.Set<net.minecraft.client.renderer.texture.TextureAtlasSprite> dark = new java.util.HashSet<>();
				for (net.minecraft.world.level.block.state.properties.Property<?> property : state.getProperties())
					for (BlockState other : others(state, property))
						if (other.getLightEmission() == 0) {
							anyDark = true;
							for (net.minecraft.client.renderer.block.model.BakedQuad quad : quads(other, blocks))
								dark.add(quad.getSprite());
						}
				if (anyDark) {
					glows = new java.util.HashSet<>();
					for (net.minecraft.client.renderer.block.model.BakedQuad quad : lit)
						if (!dark.contains(quad.getSprite()))
							glows.add(quad.getSprite());
					if (glows.isEmpty())
						glows = NONE;
				} else if (!state.hasBlockEntity() || state.is(net.minecraft.world.level.block.Blocks.BEACON))
					// (never dark, and keeping nothing inside it; one that does is a machine whose contents glow. A beacon
					// keeps its state there, and is itself the light: its bright core glows)
					glows = ANY;
			}
		}
		GLOWS.put(state, glows);
		return glows;
	}

	/**
	 * A light's blue is sent with the way it is thrown added to it, in steps of this (lib/lighting.glsl takes them apart
	 * again): no light's blue comes near it.
	 */
	private static final float AIM_STEP = 8.0f;
	/** Added to the way a light is thrown (which is 0 to 6) for a light that wavers as lava's does. */
	private static final int FLICKERS = 8;
	private static final float[] MOLTEN = {1.3f, 0.6f, 0.22f};
	/** Added likewise for a Nether portal's light, so that whoever goes through the lights can tell it (RiftParticles). */
	public static final int RIFT = 16;
	/** Added likewise for a beacon's light: its beam stands over it (foreign/light.frag knows the beam by that). */
	private static final int BEAM = 32;
	private static final float[] TORN = {1.35f, 0.16f, 0.32f};

	/**
	 * Where a block of a Nether portal is on its portal, as three numbers to be carried in place of the quads' colour
	 * (terrain/forward.frag reads them back): how far the block is from the portal's middle, across and up, in tenths of
	 * a block with 120 added; and half the portal's width and height, in half blocks, sixteen times the one plus the
	 * other. The portal is followed from the block outward for as far as there is portal, 21 blocks at most each way.
	 */
	private static int[] riftPlace(BlockState state, net.minecraft.world.level.BlockAndTintGetter region, BlockPos at) {
		net.minecraft.core.Direction.Axis axis = state.getValue(net.minecraft.world.level.block.NetherPortalBlock.AXIS);
		net.minecraft.core.Direction along = axis == net.minecraft.core.Direction.Axis.X ? net.minecraft.core.Direction.EAST : net.minecraft.core.Direction.SOUTH;
		int before = run(region, at, along.getOpposite()), after = run(region, at, along), below = run(region, at, net.minecraft.core.Direction.DOWN),
			above = run(region, at, net.minecraft.core.Direction.UP);
		float across = (before - after) / 2f, up = (below - above) / 2f;
		int halfWide = Math.min(15, before + after + 1), halfHigh = Math.min(15, below + above + 1);
		return new int[] {Math.max(0, Math.min(255, Math.round(across * 10) + 120)), Math.max(0, Math.min(255, Math.round(up * 10) + 120)), halfWide * 16 + halfHigh};
	}

	/** How many blocks of portal follow a block of portal in a direction. */
	private static int run(net.minecraft.world.level.BlockAndTintGetter region, BlockPos from, net.minecraft.core.Direction way) {
		BlockPos.MutableBlockPos at = from.mutable();
		int count = 0;
		while (count < 21 && region.getBlockState(at.move(way)).is(net.minecraft.world.level.block.Blocks.NETHER_PORTAL))
			count++;
		return count;
	}

	/**
	 * For a block of the game's own glass (clear, stained or tinted; not panes, and not other mods' glass, which may
	 * join up in ways of its own), which sides of each of its six faces have the same glass beyond them: the frame the
	 * texture has along such a side is not drawn (shaders/lib/glass.glsl, where the bits are set out). Null for any
	 * other block.
	 */
	private static int[] joined(BlockState state, net.minecraft.world.level.BlockAndTintGetter region, BlockPos at) {
		if (!(state.getBlock() instanceof net.minecraft.world.level.block.TransparentBlock)
			|| !net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(state.getBlock()).getNamespace().equals("minecraft"))
			return null;
		int[] joined = new int[6];
		for (net.minecraft.core.Direction face : net.minecraft.core.Direction.values()) {
			net.minecraft.core.Direction.Axis first = face.getAxis() == net.minecraft.core.Direction.Axis.X ? net.minecraft.core.Direction.Axis.Z : net.minecraft.core.Direction.Axis.X;
			net.minecraft.core.Direction.Axis second = face.getAxis() == net.minecraft.core.Direction.Axis.Y ? net.minecraft.core.Direction.Axis.Z : net.minecraft.core.Direction.Axis.Y;
			int sides = 0;
			for (int side = 0; side < 4; side++) {
				net.minecraft.core.Direction way = net.minecraft.core.Direction.fromAxisAndDirection(side < 2 ? first : second,
					(side & 1) == 0 ? net.minecraft.core.Direction.AxisDirection.NEGATIVE : net.minecraft.core.Direction.AxisDirection.POSITIVE);
				// the same glass beside it, and that glass's own face showing too (nothing standing in front of it)
				if (region.getBlockState(at.relative(way)).getBlock() == state.getBlock()
					&& !region.getBlockState(at.relative(way).relative(face)).isSolidRender(region, at.relative(way).relative(face)))
					sides |= 1 << side;
			}
			joined[face.ordinal()] = sides;
		}
		return joined;
	}

	/** Material numbers (a vertex's, where it is not water's or glass's): the End portal's surface, and its frame. */
	private static final int END_OCEAN = 32, END_FRAME = 33;
	/** Added to a light's marks for an End portal's light (VoidParticles looks for it). */
	public static final int VOID = 64;

	private static boolean besideEndPortal(net.minecraft.world.level.BlockAndTintGetter region, BlockPos at) {
		for (net.minecraft.core.Direction way : net.minecraft.core.Direction.Plane.HORIZONTAL)
			if (region.getBlockState(at.relative(way)).is(net.minecraft.world.level.block.Blocks.END_PORTAL))
				return true;
		return false;
	}

	/** One face of a box, as four corners in the order that makes it face outward. {@code low} and the fourth number are the box's bottom: the block's height and how far up it the bottom is. */
	private static void endFace(QuadSink sink, net.minecraft.core.Direction face, float x0, float bottom, float z0, float x1, float y1, float z1, float blockY) {
		float y0 = blockY + bottom;
		float[][] corners = switch (face) {
			case UP -> new float[][] {{x0, y1, z0}, {x0, y1, z1}, {x1, y1, z1}, {x1, y1, z0}};
			case DOWN -> new float[][] {{x0, y0, z0}, {x1, y0, z0}, {x1, y0, z1}, {x0, y0, z1}};
			case NORTH -> new float[][] {{x1, y0, z0}, {x0, y0, z0}, {x0, y1, z0}, {x1, y1, z0}};
			case SOUTH -> new float[][] {{x0, y0, z1}, {x1, y0, z1}, {x1, y1, z1}, {x0, y1, z1}};
			case WEST -> new float[][] {{x0, y0, z0}, {x0, y0, z1}, {x0, y1, z1}, {x0, y1, z0}};
			case EAST -> new float[][] {{x1, y0, z1}, {x1, y0, z0}, {x1, y1, z0}, {x1, y1, z1}};
		};
		for (float[] corner : corners)
			sink.addVertex(corner[0], corner[1], corner[2]).setColor(255, 255, 255, 255).setUv(0, 0).setUv2(240, 240)
				.setNormal(face.getStepX(), face.getStepY(), face.getStepZ());
		sink.finishPending();
	}

	/** Whether a block touches a block of Nether portal. */
	private static boolean touchesRift(net.minecraft.world.level.BlockAndTintGetter region, BlockPos at) {
		for (net.minecraft.core.Direction way : net.minecraft.core.Direction.values())
			if (region.getBlockState(at.relative(way)).is(net.minecraft.world.level.block.Blocks.NETHER_PORTAL))
				return true;
		return false;
	}
	private static final java.util.concurrent.ConcurrentHashMap<BlockState, Integer> AIMS = new java.util.concurrent.ConcurrentHashMap<>();

	/**
	 * Which way a light-giving block throws its light: 0 for all round (a torch, glowstone), else 1 to 6 for east, west,
	 * up, down, south, north. A lamp whose lens is on its underside lights what is below it and not the ceiling it is
	 * fixed to (the owner: "some lamps that face down cast light up").
	 * <p>
	 * The lens is found, not guessed from a property's name: it is the part of the model its maker marked as giving
	 * light ({@link QuadSink#declaresLight}), or the part the dark block has and the lit one has not (the unlit glass,
	 * which a lamp that draws its lit lens itself leaves out of its lit model). Where that part sits clearly to one side
	 * of the block, that side is the way the light goes. A block with no such part, or with it all round, lights all round.
	 */
	private static int aim(BlockState state, BlockRenderDispatcher blocks) {
		Integer known = AIMS.get(state);
		if (known != null)
			return known;
		java.util.List<net.minecraft.client.renderer.block.model.BakedQuad> lit = quads(state, blocks);
		java.util.Set<net.minecraft.client.renderer.block.model.BakedQuad> inLit = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
		inLit.addAll(lit);
		java.util.Set<net.minecraft.client.renderer.block.model.BakedQuad> lens = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
		for (net.minecraft.client.renderer.block.model.BakedQuad quad : lit)
			if (QuadSink.declaresLight(quad))
				lens.add(quad);
		for (net.minecraft.world.level.block.state.properties.Property<?> property : state.getProperties())
			for (BlockState other : others(state, property))
				if (other.getLightEmission() == 0) {
					java.util.List<net.minecraft.client.renderer.block.model.BakedQuad> dark = quads(other, blocks);
					// (a block whose dark state is another model altogether shares no quads with it, and tells nothing)
					boolean shares = false;
					for (net.minecraft.client.renderer.block.model.BakedQuad quad : dark)
						shares |= inLit.contains(quad);
					if (shares)
						for (net.minecraft.client.renderer.block.model.BakedQuad quad : dark)
							if (!inLit.contains(quad))
								lens.add(quad);
				}
		double x = 0, y = 0, z = 0;
		int corners = 0;
		for (net.minecraft.client.renderer.block.model.BakedQuad quad : lens) {
			int[] data = quad.getVertices();
			for (int at = 0; at + net.neoforged.neoforge.client.model.IQuadTransformer.STRIDE <= data.length; at += net.neoforged.neoforge.client.model.IQuadTransformer.STRIDE) {
				x += Float.intBitsToFloat(data[at + net.neoforged.neoforge.client.model.IQuadTransformer.POSITION]) - 0.5;
				y += Float.intBitsToFloat(data[at + net.neoforged.neoforge.client.model.IQuadTransformer.POSITION + 1]) - 0.5;
				z += Float.intBitsToFloat(data[at + net.neoforged.neoforge.client.model.IQuadTransformer.POSITION + 2]) - 0.5;
				corners++;
			}
		}
		int aim = 0;
		if (corners > 0) {
			x /= corners;
			y /= corners;
			z /= corners;
			double length = Math.sqrt(x * x + y * y + z * z), most = Math.max(Math.abs(x), Math.max(Math.abs(y), Math.abs(z)));
			// clearly off centre, and clearly along one axis
			if (length > 0.15 && most > 0.8 * length)
				aim = most == Math.abs(x) ? (x > 0 ? 1 : 2) : most == Math.abs(y) ? (y > 0 ? 3 : 4) : (z > 0 ? 5 : 6);
		}
		AIMS.put(state, aim);
		return aim;
	}

	private static <T extends Comparable<T>> java.util.List<BlockState> others(BlockState state, net.minecraft.world.level.block.state.properties.Property<T> property) {
		java.util.List<BlockState> others = new java.util.ArrayList<>();
		for (T value : property.getPossibleValues())
			if (!value.equals(state.getValue(property)))
				others.add(state.setValue(property, value));
		return others;
	}

	/**
	 * Every quad a state is drawn with, in order. (The model object itself cannot be compared: a block put together from
	 * parts by its state has one model for all its states, which chooses its parts when asked for its quads.)
	 */
	private static java.util.List<net.minecraft.client.renderer.block.model.BakedQuad> quads(BlockState state, BlockRenderDispatcher blocks) {
		BakedModel model = blocks.getBlockModel(state);
		java.util.List<net.minecraft.client.renderer.block.model.BakedQuad> all = new java.util.ArrayList<>();
		RandomSource random = RandomSource.create(42);
		all.addAll(model.getQuads(state, null, random));
		for (net.minecraft.core.Direction side : net.minecraft.core.Direction.values()) {
			random.setSeed(42);
			all.addAll(model.getQuads(state, side, random));
		}
		return all;
	}

	public static float[] lightColour(BlockState state) {
		// A block that says what colour it is (a lamp that can be dyed: a property named "color" whose value is a dye's
		// name) gives light of that colour.
		for (var property : state.getProperties())
			if (property.getName().equals("color") || property.getName().equals("colour")) {
				net.minecraft.world.item.DyeColor dye = net.minecraft.world.item.DyeColor.byName(String.valueOf(state.getValue(property)).toLowerCase(java.util.Locale.ROOT), null);
				if (dye != null)
					return dyeLight(dye);
			}
		String name = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath();
		if (name.contains("soul"))
			return SOUL;
		// (before "redstone": a redstone lamp's light is warm white, not red)
		if (name.contains("lamp") || name.contains("bulb") || name.contains("glowstone") || name.contains("ochre"))
			return WARM;
		if (name.contains("redstone"))
			return RED;
		if (name.contains("sea_lantern") || name.contains("conduit") || name.contains("beacon") || name.contains("end_rod") || name.contains("sea_pickle"))
			return COOL;
		if (name.contains("pearlescent"))
			return PINK;
		if (name.equals("end_portal") || name.equals("end_gateway"))
			return COOL;
		if (name.contains("amethyst") || name.contains("portal") || name.contains("crying_obsidian") || name.contains("respawn_anchor"))
			return PURPLE;
		if (name.contains("verdant") || name.contains("glow_lichen") || name.contains("sculk"))
			return GREEN;
		if (name.contains("shroomlight") || name.contains("jack_o"))
			return ORANGE;
		if (name.contains("fire") || name.contains("lava") || name.contains("magma") || name.contains("furnace") || name.contains("smoker"))
			return FIRE;
		// (a plain flame: a torch, a lantern, a candle; the soul, redstone, sea and jack o' kinds were taken above)
		if (WARM_FLAMES && (name.contains("torch") || name.contains("lantern") || name.contains("candle")))
			return FLAME;
		return PLAIN;
	}

	/**
	 * Whether a plain flame (a torch, wall torch, lantern or candle, set down, held or lying as an item) gives warm
	 * light, the golden colour of {@link #FLAME}, rather than plain light, which the lighting makes the colour of the
	 * game's own block light at its brightest and comes out nearly white (the owner: "regular lanterns and torches should
	 * cast a warm colour"). On by default since the owner saw it (2026-12-03); {@code -Daetheris.warmTorches=false}
	 * gives plain light again. Read once (the terrain's lights are recorded when it is meshed).
	 */
	public static final boolean WARM_FLAMES = Boolean.parseBoolean(System.getProperty("aetheris.warmTorches", "true"));
	/**
	 * A plain flame's light with {@link #WARM_FLAMES}: golden, between plain light and fire's ({@link #FIRE}, a campfire's).
	 * The lighting makes a light's colour strong (lib/lighting.glsl), so this comes out about 1.4, 0.93, 0.36 of plain light.
	 */
	static final float[] FLAME = {1.1f, 0.9f, 0.66f};

	private static final float[] WARM = {1.1f, 0.92f, 0.62f}, PINK = {1.15f, 0.7f, 1.0f}, ORANGE = {1.15f, 0.7f, 0.4f};
	private static final float[][] DYE_LIGHTS = new float[net.minecraft.world.item.DyeColor.values().length][];

	/** A dye's colour as a light's: its hue kept and made strong, as bright as the other lights' colours are. */
	private static float[] dyeLight(net.minecraft.world.item.DyeColor dye) {
		float[] light = DYE_LIGHTS[dye.ordinal()];
		if (light == null) {
			int colour = dye.getTextureDiffuseColor();
			float red = (colour >> 16 & 255) / 255f, green = (colour >> 8 & 255) / 255f, blue = (colour & 255) / 255f;
			float most = Math.max(red, Math.max(green, blue)), least = Math.min(red, Math.min(green, blue));
			if (most - least < 0.08f)
				// white, grey and black dyes: plain light
				light = PLAIN;
			else {
				// the hue made stronger (the least part taken down), and the brightest part brought to a little over one
				float scale = 1.15f / most;
				light = new float[] {(red - least * 0.6f) * scale, (green - least * 0.6f) * scale, (blue - least * 0.6f) * scale};
			}
			DYE_LIGHTS[dye.ordinal()] = light;
		}
		return light;
	}

	/** Which pass a Minecraft render layer's geometry goes to, with the sink set to mark it as that layer needs. */
	private static QuadSink sinkFor(RenderType layer, QuadSink opaque, QuadSink translucent, int extraFlags) {
		if (layer == RenderType.translucent() || layer == RenderType.tripwire()) {
			translucent.flags(extraFlags);
			return translucent;
		}
		opaque.flags(extraFlags | flagsFor(layer));
		return opaque;
	}

	/** The marks a solid layer's vertices carry. */
	private static int flagsFor(RenderType layer) {
		if (layer == RenderType.cutoutMipped())
			return TerrainVertex.FLAG_CUTOUT;
		if (layer == RenderType.cutout())
			return TerrainVertex.FLAG_CUTOUT | TerrainVertex.FLAG_NO_MIPS;
		return 0;
	}
}
