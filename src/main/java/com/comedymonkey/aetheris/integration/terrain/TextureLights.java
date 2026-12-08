package com.comedymonkey.aetheris.integration.terrain;

import java.util.concurrent.ConcurrentHashMap;

import com.comedymonkey.aetheris.integration.material.McPbrAtlases;
import com.comedymonkey.aetheris.material.TextureGlow;
import com.comedymonkey.aetheris.mesh.SectionMesh;
import com.comedymonkey.aetheris.terrain.AddedLights;

import net.minecraft.client.renderer.block.BlockRenderDispatcher;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.SignBlock;
import net.minecraft.world.level.block.state.BlockState;

/**
 * The light cast by blocks whose textures have glowing parts (the setting Glowing Textures Give Light): a rock with a
 * vein of lava painted into it lights the floor before it, dimly, in the lava's colour. What glows is what a resource
 * pack's specular map says does (material.TextureGlow); how much light a block casts is how much of its showing faces
 * glows, and how brightly.
 * <p>
 * The game knows nothing of this light: its light levels are as they were, and so is everything that goes by them. So
 * these are not lights as a torch's are, which the engine draws by shaping the game's own light (those would light
 * nothing here, there being none to shape), but added lights (terrain.AddedLights), as a glow squid's is: light the
 * engine adds, shadowed as the others are. They are recorded with a section's own lights when it is meshed, and go
 * through the same choosing; far off they are not drawn at all (terrain.FarLamps).
 * <p>
 * A wall of such blocks is not a light for each: those in each four blocks cubed are one light, as strong as all of them
 * together, and a section keeps the strongest few. A block the game already has giving about as much light or more (a
 * lamp, glowstone, magma) casts none of this: it is lit as it was. Never a sign of any kind.
 */
public final class TextureLights {
	/** The most of these lights a section keeps. */
	static final int MOST_PER_SECTION = 12;
	/** A block casting less than this casts nothing: a pixel or two of glow in a texture is no lamp. */
	static final float LEAST_POWER = 0.004f;
	/** How far from the block's middle its light is, out through the faces that show: just clear of them. */
	private static final float OUT = 0.75f;
	/** What one block offers: where (in the section's blocks), how much, its colour, and which four blocks cubed it is in. */
	static final int OFFERED = 8;

	private static final float[] NONE = new float[0];

	/** What is known of each block state's faces, for one state of the switch and of the textures. */
	private record Known(long state, ConcurrentHashMap<BlockState, float[]> faces) {}

	private static volatile Known known = new Known(0, new ConcurrentHashMap<>());

	private TextureLights() {}

	/**
	 * Says whether these lights are cast; called every tick. True when that, or what the textures give, has changed since
	 * it was last called: the terrain's lights are recorded when it is meshed, so the world is then to be meshed again.
	 */
	public static boolean set(boolean on) {
		long state = on ? McPbrAtlases.lightsSignature() * 2 + 1 : 0;
		if (state == known.state)
			return false;
		known = new Known(state, new ConcurrentHashMap<>());
		return true;
	}

	/** Something to offer a section's blocks to as it is meshed, or null while no block casts such light. */
	static Gathering gathering() {
		Known now = known;
		return now.state == 0 || !McPbrAtlases.anyLight() ? null : new Gathering(now);
	}

	/** The lights of one section, gathered block by block. On one meshing thread. */
	static final class Gathering {
		private final Known known;
		private float[] offered = new float[OFFERED * 16];
		private int count;
		private final BlockPos.MutableBlockPos beside = new BlockPos.MutableBlockPos();

		private Gathering(Known known) {
			this.known = known;
		}

		/**
		 * Offers a block: if textures on faces of it that show have glowing parts, it casts light.
		 *
		 * @param emission the light the game has the block give, 0 to 15
		 */
		void offer(BlockState state, BlockAndTintGetter region, BlockPos at, int emission, BlockRenderDispatcher blocks) {
			float[] faces = known.faces.get(state);
			if (faces == null) {
				faces = faces(state, blocks);
				known.faces.put(state, faces);
			}
			if (faces == NONE)
				return;
			float power = 0, red = 0, green = 0, blue = 0;
			int outX = 0, outY = 0, outZ = 0;
			Direction first = null;
			for (Direction face : Direction.values()) {
				float gives = faces[face.ordinal() * 4];
				if (gives <= 0)
					continue;
				// (a face with a solid block against it shows nothing)
				beside.setWithOffset(at, face);
				if (region.getBlockState(beside).isSolidRender(region, beside))
					continue;
				power += gives;
				red += gives * faces[face.ordinal() * 4 + 1];
				green += gives * faces[face.ordinal() * 4 + 2];
				blue += gives * faces[face.ordinal() * 4 + 3];
				outX += face.getStepX();
				outY += face.getStepY();
				outZ += face.getStepZ();
				if (first == null)
					first = face;
			}
			// (nothing, or no more than the game has it give already: it is lit as it was)
			if (power < LEAST_POWER || reach(Math.min(power, 1)) <= emission + 2)
				return;
			// where the light is: out through the faces that show (two opposite ones cancel: then out through the first)
			float length = (float) Math.sqrt(outX * outX + outY * outY + outZ * outZ);
			float x = first.getStepX(), y = first.getStepY(), z = first.getStepZ();
			if (length > 0) {
				x = outX / length;
				y = outY / length;
				z = outZ / length;
			}
			if ((count + 1) * OFFERED > offered.length)
				offered = java.util.Arrays.copyOf(offered, offered.length * 2);
			int base = count++ * OFFERED;
			int blockX = SectionPos.sectionRelative(at.getX()), blockY = SectionPos.sectionRelative(at.getY()), blockZ = SectionPos.sectionRelative(at.getZ());
			offered[base] = blockX + 0.5f + x * OUT;
			offered[base + 1] = blockY + 0.5f + y * OUT;
			offered[base + 2] = blockZ + 0.5f + z * OUT;
			offered[base + 3] = power;
			offered[base + 4] = red / power;
			offered[base + 5] = green / power;
			offered[base + 6] = blue / power;
			offered[base + 7] = (blockX >> 2) + (blockY >> 2) * 4 + (blockZ >> 2) * 16;
		}

		/**
		 * The colour of a light-giving block's own light, as its textures' glowing parts have it, or null to leave it as it
		 * was: for a block the game has giving light, whose light the engine draws from the game's light levels and colours
		 * by the block's name (McTerrainSource.lightColour). With this setting on, a block whose textures say what of it
		 * glows gives light of that colour: the game's level says how far and how bright, the texture what colour (the
		 * owner, 2026-12-08). Not the game's own blocks, whose colours are as the owner approved them.
		 */
		float[] lampColour(BlockState state, BlockRenderDispatcher blocks) {
			if (net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(state.getBlock()).getNamespace().equals("minecraft"))
				return null;
			float[] faces = known.faces.get(state);
			if (faces == null) {
				faces = faces(state, blocks);
				known.faces.put(state, faces);
			}
			if (faces == NONE)
				return null;
			float power = 0, red = 0, green = 0, blue = 0;
			for (int at = 0; at < 24; at += 4) {
				power += faces[at];
				red += faces[at] * faces[at + 1];
				green += faces[at] * faces[at + 2];
				blue += faces[at] * faces[at + 3];
			}
			return power < LEAST_POWER ? null : TextureLights.lampColour(red / power, green / power, blue / power);
		}

		/**
		 * The lights gathered, as a section's lights are kept ({@link SectionMesh#LIGHT_FLOATS} numbers each), no more than
		 * there is room for; empty when there are none.
		 */
		float[] lights(int room) {
			return thinned(offered, count, room);
		}
	}

	/**
	 * What each of a block state's six faces gives, four numbers a face (how much, and its colour): the strongest of the
	 * textures drawn on that face. {@link #NONE} for a state none of whose textures glow, and for a sign.
	 */
	private static float[] faces(BlockState state, BlockRenderDispatcher blocks) {
		if (state.getRenderShape() != RenderShape.MODEL || state.getBlock() instanceof SignBlock || state.is(BlockTags.ALL_SIGNS))
			return NONE;
		BakedModel model = blocks.getBlockModel(state);
		RandomSource random = RandomSource.create(42);
		float[] faces = new float[24];
		boolean any = false;
		for (int side = -1; side < 6; side++) {
			Direction culled = side < 0 ? null : Direction.values()[side];
			random.setSeed(42);
			for (BakedQuad quad : model.getQuads(state, culled, random)) {
				TextureGlow.Light light = McPbrAtlases.lightOf(quad.getSprite());
				if (light == null)
					continue;
				int at = (culled != null ? culled : quad.getDirection()).ordinal() * 4;
				if (light.power() > faces[at]) {
					faces[at] = light.power();
					faces[at + 1] = light.red();
					faces[at + 2] = light.green();
					faces[at + 3] = light.blue();
					any = true;
				}
			}
		}
		return any ? faces : NONE;
	}

	/**
	 * A glow's colour (linear) as a lamp's, relative to plain torchlight as the other lamps' colours are: its hue kept and
	 * made strong, the brightest part a little over one, as a dyed lamp's is (McTerrainSource.dyeLight); a glow with
	 * hardly any hue is plain light.
	 */
	public static float[] lampColour(float red, float green, float blue) {
		// (as the screen has it, which is what the other lamps' colours were chosen by)
		red = (float) Math.pow(Math.max(red, 0), 1 / 2.2);
		green = (float) Math.pow(Math.max(green, 0), 1 / 2.2);
		blue = (float) Math.pow(Math.max(blue, 0), 1 / 2.2);
		float most = Math.max(red, Math.max(green, blue)), least = Math.min(red, Math.min(green, blue));
		if (!(most > 0) || most - least < 0.08f * most)
			return new float[] {1, 1, 1};
		float scale = 1.15f / most;
		return new float[] {(red - least * 0.6f) * scale, (green - least * 0.6f) * scale, (blue - least * 0.6f) * scale};
	}

	/**
	 * How far a light of this power reaches, in blocks: 2 for almost none, 12 for a block glowing white all over. By the
	 * square root, as a light twice as strong is seen about that much farther.
	 */
	public static float reach(float power) {
		return 2 + 10 * (float) Math.sqrt(Math.max(0, Math.min(1, power)));
	}

	/**
	 * How bright a light of this reach is close by, as an added light's colour: as a light of that level lying on the
	 * ground is (integration.CreatureLights: the level's share of 15, twice over).
	 */
	static float brightness(float reach) {
		return reach / 15 * 2;
	}

	/**
	 * A section's blocks' lights made few: those in each four blocks cubed become one light, where the strongest of them
	 * is, as strong as all of them together (no stronger than one block glowing all over) and of their colours mixed by
	 * strength; the strongest {@link #MOST_PER_SECTION} of those are kept, or as many as there is room for. The same
	 * blocks give the same lights whatever order they were offered in but for which of two equally strong blocks a light
	 * stands at, which is the one offered first.
	 *
	 * @param offered {@link #OFFERED} numbers a block
	 * @return the lights, as added lights that terrain shadows (terrain.AddedLights), places in the section's blocks
	 */
	static float[] thinned(float[] offered, int count, int room) {
		int keep = Math.min(room, MOST_PER_SECTION);
		if (count == 0 || keep <= 0)
			return NONE;
		float[] power = new float[64], red = new float[64], green = new float[64], blue = new float[64];
		int[] strongest = new int[64];
		java.util.Arrays.fill(strongest, -1);
		for (int i = 0; i < count; i++) {
			int base = i * OFFERED, cell = (int) offered[base + 7];
			float gives = offered[base + 3];
			power[cell] += gives;
			red[cell] += gives * offered[base + 4];
			green[cell] += gives * offered[base + 5];
			blue[cell] += gives * offered[base + 6];
			if (strongest[cell] < 0 || gives > offered[strongest[cell] * OFFERED + 3])
				strongest[cell] = i;
		}
		Integer[] cells = new Integer[64];
		int lit = 0;
		for (int cell = 0; cell < 64; cell++)
			if (strongest[cell] >= 0)
				cells[lit++] = cell;
		java.util.Arrays.sort(cells, 0, lit, (a, b) -> power[a] != power[b] ? Float.compare(power[b], power[a]) : Integer.compare(a, b));
		int kept = Math.min(lit, keep);
		float[] lights = new float[kept * SectionMesh.LIGHT_FLOATS];
		double[] one = new double[AddedLights.NUMBERS];
		int written = 0;
		for (int i = 0; i < kept; i++) {
			int cell = cells[i], base = strongest[cell] * OFFERED;
			float reach = reach(Math.min(power[cell], 1)), bright = brightness(reach);
			float most = Math.max(red[cell], Math.max(green[cell], blue[cell]));
			if (!(most > 0)
				|| !AddedLights.point(one, 0, offered[base], offered[base + 1], offered[base + 2], reach, red[cell] / most * bright, green[cell] / most * bright,
					blue[cell] / most * bright, true, false))
				continue;
			for (int n = 0; n < SectionMesh.LIGHT_FLOATS; n++)
				lights[written * SectionMesh.LIGHT_FLOATS + n] = (float) one[n];
			written++;
		}
		return written == kept ? lights : java.util.Arrays.copyOf(lights, written * SectionMesh.LIGHT_FLOATS);
	}
}
