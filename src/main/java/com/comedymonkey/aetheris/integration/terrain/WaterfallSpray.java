package com.comedymonkey.aetheris.integration.terrain;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import com.comedymonkey.aetheris.terrain.TerrainRenderer;
import com.comedymonkey.aetheris.terrain.WaterFoam;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.AABB;

/**
 * Where waterfalls land round the camera, and what they leave there, made to the owner's brief of 2026-12-07 ("Chunky and
 * pixel-art, like Minecraft ... White and pale aqua only"; "How much there is comes from how far the water falls and how
 * much water feeds the fall"), each a switch of its own:
 * <ul>
 * <li>Waterfall Foam, on the water round the landing (terrain.WaterFoam, drawn on the water's own surface in square
 * texels): the field is told where foam is made, each landing by its energy (WaterFlow.fallEnergy: nothing for a drop of a
 * block or two), and which water round each landing it may spread over;
 * <li>Waterfall Spray, in the air (WaterParticle): small square pieces thrown up and out from the open sides of each
 * landing in quick arcs, falling back into the water in under a second, more and higher the more energy the landing has,
 * the odd fleck at a small step; and off whatever stands under a fall;
 * <li>Waterfall Mist, a haze of fine specks hopping low over the water at the foot of a tall, wide fall (WaterParticle).
 * </ul>
 * A landing pulses ({@link #pulse}), the spray and the foam together. At most {@link WaterParticle#MOST} pieces are in the
 * air at once, all falls together, the nearest given theirs first; further off there are fewer and larger ones.
 * <p>
 * (Before, to the first description: spray of the game's round sprites, flakes of foam as particles lying on the water,
 * and mist as volumes in the light in the air. The owner, 2026-12-07: "I'm not happy with the mist and foam and splashes
 * of waterfalls, remove them until I can figure out how to best describe them".)
 * <p>
 * Landings are found by looking through the sections round the camera a few at a time, a tick at a time, only those with
 * moving water in them looked at block by block; what each section was found to hold is kept until it is looked at again.
 */
public final class WaterfallSpray {
	/** How far round the camera landings are looked for, in chunks across, and in sections up and down. */
	private static final int CHUNKS = 7, SECTIONS_UP = 3;
	/**
	 * How many sections with moving water are looked through block by block a tick, and how many sections are looked at at
	 * all (a full sweep in half a second where little water moves, some seconds among many falls).
	 */
	private static final int WATER_SECTIONS_A_TICK = 8, SECTIONS_A_TICK = 200;
	/** How far off spray and mist are thrown, in blocks; and where they are first thinned out, and again. */
	private static final double SPRAY_REACH = 64, SPRAY_FEWER = 24, SPRAY_FEWEST = 48;
	/** What pulls spray back down, in blocks a tick each tick; and mist's specks, which hop lower and slower. */
	private static final float GRAVITY = 0.06f, MIST_GRAVITY = 0.02f;
	/**
	 * Foam (terrain.WaterFoam): how far the camera may move from where the field's window was last centred before it is
	 * centred again, in blocks; how many ticks between looks at the water round the landings; how far from a landing, in
	 * blocks of water gone through, foam may spread; and the most blocks of water told of at once.
	 */
	private static final int FOAM_SLACK = 8, FOAM_TICKS = 10, FOAM_SPREAD = 14, FOAM_MOST = 8192;
	/** Foam: how many blocks down water running over an edge is followed (water/foam.comp's STEP_MOST). */
	private static final int FOAM_STEP = 6;
	/** What a landing is: falling water coming down into water, onto ground, or a small step's foot. */
	private static final int POOL = 0, GROUND = 1, STEP = 2;
	/** Numbers a landing: x, y (the water's top), z, strength, how far it fell, how much water feeds it, what it is. */
	private static final int LANDING = 7;

	private static final RandomSource random = RandomSource.create();
	private static final BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
	/** Each section's landings, as {@link #LANDING} numbers each, by section. */
	private static final Long2ObjectOpenHashMap<float[]> found = new Long2ObjectOpenHashMap<>();
	/** The sections to look through, nearest first, and how far through them the sweep is. */
	private static long[] sweep = new long[0];
	private static int next;
	private static long sweptFrom = Long.MIN_VALUE;
	private static ClientLevel level;
	private static long lastTick = Long.MIN_VALUE;
	/** The landings near enough for spray, this tick, the nearest first; and their blocks, for telling a wide fall. */
	private static final List<float[]> near = new ArrayList<>();
	private static final it.unimi.dsi.fastutil.longs.LongOpenHashSet nearBlocks = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
	/** Foam: the window's blocks as the field is given them (WaterFoam.set), where it is centred, and the water yet to be gone on from. */
	private static final int[] foamHeights = new int[WaterFoam.BLOCKS * WaterFoam.BLOCKS], foamMade = new int[WaterFoam.BLOCKS * WaterFoam.BLOCKS];
	private static final int[] foamQueue = new int[FOAM_MOST * 4];
	private static int foamCentreX, foamCentreZ;
	private static boolean foamCentred;
	private static int foamWater;

	private WaterfallSpray() {}

	/** A frame: once a game tick, more of the sections looked through, spray and mist thrown, and foam's field told. */
	public static void frame(Minecraft mc, TerrainRenderer renderer, double cameraX, double cameraY, double cameraZ, boolean spray, boolean foam,
		boolean misty) {
		int blockX = Mth.floor(cameraX), blockY = Mth.floor(cameraY), blockZ = Mth.floor(cameraZ);
		WaterFoam field = renderer.waterFoam();
		field.on(foam && mc.level != null);
		if ((!spray && !foam && !misty) || mc.level == null) {
			forget();
			return;
		}
		if (mc.level != level) {
			forget();
			level = mc.level;
		}
		long tick = level.getGameTime();
		if (tick == lastTick)
			return;
		lastTick = tick;
		boolean begins = found.isEmpty();
		look(blockX, blockY, blockZ);
		if (spray || misty)
			spray(mc, cameraX, cameraY, cameraZ, spray, misty, tick);
		if (foam)
			foam(field, blockX, blockZ, tick, begins);
	}

	private static void forget() {
		found.clear();
		sweep = new long[0];
		next = 0;
		sweptFrom = Long.MIN_VALUE;
		level = null;
		lastTick = Long.MIN_VALUE;
		foamCentred = false;
	}

	/** More of the sections round the camera looked through for landings. */
	private static void look(int blockX, int blockY, int blockZ) {
		long from = SectionPos.asLong(SectionPos.blockToSectionCoord(blockX), SectionPos.blockToSectionCoord(blockY), SectionPos.blockToSectionCoord(blockZ));
		if (from != sweptFrom) {
			sweptFrom = from;
			order(SectionPos.x(from), SectionPos.y(from), SectionPos.z(from));
		}
		int water = 0;
		for (int looked = 0; looked < Math.min(sweep.length, SECTIONS_A_TICK) && water < WATER_SECTIONS_A_TICK; looked++) {
			if (next >= sweep.length)
				next = 0;
			long section = sweep[next++];
			float[] landings = landings(section);
			if (landings == null)
				found.remove(section);
			else {
				water++;
				if (landings.length == 0)
					found.remove(section);
				else
					found.put(section, landings);
			}
		}
	}

	/** The sections to look through round this one, nearest first; what was found beyond them let go. */
	private static void order(int sectionX, int sectionY, int sectionZ) {
		List<long[]> sections = new ArrayList<>();
		for (int dy = -SECTIONS_UP; dy <= SECTIONS_UP; dy++)
			for (int dz = -CHUNKS; dz <= CHUNKS; dz++)
				for (int dx = -CHUNKS; dx <= CHUNKS; dx++)
					sections.add(new long[] {SectionPos.asLong(sectionX + dx, sectionY + dy, sectionZ + dz), dx * dx + dz * dz + 4L * dy * dy});
		sections.sort((a, b) -> Long.compare(a[1], b[1]));
		sweep = new long[sections.size()];
		for (int i = 0; i < sweep.length; i++)
			sweep[i] = sections.get(i)[0];
		next = 0;
		long[] kept = sweep.clone();
		Arrays.sort(kept);
		found.keySet().removeIf(section -> Arrays.binarySearch(kept, section) < 0);
	}

	/**
	 * A section's landings; null where it has no moving water (so was quick to look at), empty where it has and none lands.
	 * Water lands only where water moves: a fall is falling water, and a step's lip is flowing water or stands beside it. So
	 * a section whose blocks' list has no water but still water (a lake, the sea) is not looked through at all, nor one
	 * under which none falls. (Before, every section with water was gone through block by block, the sea's among them.)
	 */
	private static float[] landings(long section) {
		int sectionX = SectionPos.x(section), sectionY = SectionPos.y(section), sectionZ = SectionPos.z(section);
		LevelChunk chunk = level.getChunkSource().getChunk(sectionX, sectionZ, false);
		if (chunk == null)
			return null;
		int index = chunk.getSectionIndexFromSectionY(sectionY);
		if (index < 0 || index >= chunk.getSections().length)
			return null;
		LevelChunkSection blocks = chunk.getSections()[index];
		if (blocks.hasOnlyAir() || !blocks.getStates().maybeHas(state -> state.getFluidState().is(FluidTags.WATER)))
			return null;
		// (a pool at the very top of its section has the fall that lands in it in the section above)
		if (!blocks.getStates().maybeHas(WaterfallSpray::moves)
			&& (index + 1 >= chunk.getSections().length || !chunk.getSections()[index + 1].getStates().maybeHas(WaterfallSpray::moves)))
			return null;
		float[] landings = new float[0];
		int count = 0;
		int originX = sectionX << 4, originY = sectionY << 4, originZ = sectionZ << 4;
		for (int y = 0; y < 16; y++)
			for (int z = 0; z < 16; z++)
				for (int x = 0; x < 16; x++) {
					FluidState here = blocks.getFluidState(x, y, z);
					if (!here.is(FluidTags.WATER))
						continue;
					int worldX = originX + x, worldY = originY + y, worldZ = originZ + z;
					float[] landing = landing(blocks, here, x, y, z, worldX, worldY, worldZ);
					if (landing == null)
						continue;
					if (count + landing.length > landings.length)
						landings = Arrays.copyOf(landings, Math.max(LANDING * 8, landings.length * 2));
					System.arraycopy(landing, 0, landings, count, landing.length);
					count += landing.length;
				}
		return Arrays.copyOf(landings, count);
	}

	/** Whether a block is water that moves: flowing or falling, not a source. */
	private static boolean moves(net.minecraft.world.level.block.state.BlockState state) {
		FluidState fluid = state.getFluidState();
		return fluid.is(FluidTags.WATER) && !fluid.isSource();
	}

	/** Whether a block of water is where water lands (as WaterFlow's landings), and so how: null where it is not. */
	private static float[] landing(LevelChunkSection blocks, FluidState here, int x, int y, int z, int worldX, int worldY, int worldZ) {
		if (WaterFlow.falling(here)) {
			// falling water on ground: it lands here, and spreads out; on the floor of a shallow pool, the pool's top round it
			FluidState below = y > 0 ? blocks.getFluidState(x, y - 1, z) : fluid(worldX, worldY - 1, worldZ);
			if (below.is(FluidTags.WATER) || level.getBlockState(at.set(worldX, worldY - 1, worldZ)).getCollisionShape(level, at).isEmpty())
				return null;
			float top = 0.05f;
			for (int side = 0; side < 4; side++) {
				FluidState beside = fluid(worldX + (side == 0 ? 1 : side == 1 ? -1 : 0), worldY, worldZ + (side == 2 ? 1 : side == 3 ? -1 : 0));
				if (beside.is(FluidTags.WATER) && !WaterFlow.falling(beside))
					top = Math.max(top, beside.getOwnHeight());
			}
			return fallLanding(worldX, worldY, worldZ, worldY, worldY + top, GROUND);
		}
		FluidState above = y < 15 ? blocks.getFluidState(x, y + 1, z) : fluid(worldX, worldY + 1, worldZ);
		if (WaterFlow.falling(above))
			// water with a fall coming down onto it
			return fallLanding(worldX, worldY + 1, worldZ, worldY, worldY + here.getOwnHeight(), POOL);
		if (above.is(FluidTags.WATER))
			return null;
		// a small step pouring onto this water from beside it: the water a block up, on the ledge beside, that ends over this
		for (int side = 0; side < 4; side++) {
			int dx = side == 0 ? 1 : side == 1 ? -1 : 0, dz = side == 2 ? 1 : side == 3 ? -1 : 0;
			FluidState upper = fluid(worldX + dx, worldY + 1, worldZ + dz);
			if (!upper.is(FluidTags.WATER) || WaterFlow.falling(upper) || fluid(worldX + dx, worldY, worldZ + dz).is(FluidTags.WATER))
				continue;
			float feed = 0.5f * WaterFlow.lipFeed(level, at, worldX + dx, worldY + 1, worldZ + dz);
			return new float[] {worldX + 0.5f + 0.45f * dx, worldY + here.getOwnHeight(), worldZ + 0.5f + 0.45f * dz, WaterFlow.landingStrength(1, feed), 1, feed,
				STEP};
		}
		return null;
	}

	/** A fall's landing, where its column's lowest falling block is {@code columnY}: how far it fell and what feeds it. */
	private static float[] fallLanding(int worldX, int columnY, int worldZ, int waterY, float top, int kind) {
		int lip = columnY;
		while (lip + 1 < level.getMaxBuildHeight() && WaterFlow.falling(fluid(worldX, lip + 1, worldZ)))
			lip++;
		float drop = lip - columnY + 1;
		float feed = fluid(worldX, lip + 1, worldZ).is(FluidTags.WATER) ? WaterFlow.lipFeed(level, at, worldX, lip + 1, worldZ) : 0;
		return new float[] {worldX + 0.5f, top, worldZ + 0.5f, WaterFlow.landingStrength(drop, feed), drop, feed, kind};
	}

	private static FluidState fluid(int worldX, int worldY, int worldZ) {
		return level.getFluidState(at.set(worldX, worldY, worldZ));
	}

	/**
	 * Foam's field told of the water round the landings: every {@link #FOAM_TICKS} ticks, and at once when the camera has
	 * gone {@link #FOAM_SLACK} blocks from where the window was centred or the first landings have just been found. Each
	 * landing with any energy makes foam in its block, by its energy; and from each the water at its height is gone through
	 * block by block, as far as {@link #FOAM_SPREAD} blocks off, for the field to know where foam may spread and where the
	 * shore is. (Only that water is looked at: the land and the open water away from any fall cost nothing.)
	 */
	private static void foam(WaterFoam field, int blockX, int blockZ, long tick, boolean begins) {
		boolean moved = !foamCentred || Math.abs(blockX - foamCentreX) > FOAM_SLACK || Math.abs(blockZ - foamCentreZ) > FOAM_SLACK;
		if (!moved && !begins && tick % FOAM_TICKS != 0)
			return;
		if (moved) {
			foamCentreX = blockX;
			foamCentreZ = blockZ;
			foamCentred = true;
		}
		int firstX = foamCentreX - WaterFoam.BLOCKS / 2, firstZ = foamCentreZ - WaterFoam.BLOCKS / 2;
		Arrays.fill(foamHeights, WaterFoam.NO_WATER);
		Arrays.fill(foamMade, 0);
		int queued = 0;
		for (float[] landings : found.values())
			for (int i = 0; i < landings.length; i += LANDING) {
				if ((int) landings[i + 6] == STEP)
					continue;
				float energy = WaterFlow.fallEnergy(landings[i + 4], landings[i + 5]);
				if (energy <= 0)
					continue;
				int x = Mth.floor(landings[i]), y = Mth.floor(landings[i + 1]), z = Mth.floor(landings[i + 2]);
				if (x < firstX || z < firstZ || x >= firstX + WaterFoam.BLOCKS || z >= firstZ + WaterFoam.BLOCKS)
					continue;
				int block = WaterFoam.index(x, z);
				if (foamHeights[block] == WaterFoam.NO_WATER && queued < FOAM_MOST) {
					foamHeights[block] = y;
					foamQueue[queued * 4] = x;
					foamQueue[queued * 4 + 1] = y;
					foamQueue[queued * 4 + 2] = z;
					foamQueue[queued * 4 + 3] = 0;
					queued++;
				}
				if (foamHeights[block] == y)
					foamMade[block] = Math.max(foamMade[block] & 255, Math.round(energy * 255)) | 128 << 8 | 128 << 16;
			}
		// out from the landings over the water at their height, the nearest water first
		for (int next = 0; next < queued; next++) {
			int x = foamQueue[next * 4], y = foamQueue[next * 4 + 1], z = foamQueue[next * 4 + 2], gone = foamQueue[next * 4 + 3];
			if (gone >= FOAM_SPREAD)
				continue;
			for (int side = 0; side < 4 && queued < FOAM_MOST; side++) {
				int nx = x + (side == 0 ? 1 : side == 1 ? -1 : 0), nz = z + (side == 2 ? 1 : side == 3 ? -1 : 0);
				if (nx < firstX || nz < firstZ || nx >= firstX + WaterFoam.BLOCKS || nz >= firstZ + WaterFoam.BLOCKS)
					continue;
				int block = WaterFoam.index(nx, nz);
				if (foamHeights[block] != WaterFoam.NO_WATER)
					continue;
				// level water with its top open (not under more water, nor under ice or anything else lying on it)
				FluidState there = fluid(nx, y, nz);
				if (!there.is(FluidTags.WATER) || WaterFlow.falling(there))
					continue;
				at.set(nx, y + 1, nz);
				if (level.getFluidState(at).is(FluidTags.WATER) || !level.getBlockState(at).getCollisionShape(level, at).isEmpty())
					continue;
				foamHeights[block] = y;
				// (the game's flow there, with which foam is carried: none on a source, which is most of a pool)
				if (!there.isSource()) {
					net.minecraft.world.phys.Vec3 flow = there.getFlow(level, at.set(nx, y, nz));
					foamMade[block] |= (Mth.clamp(Math.round((float) flow.x * 127), -127, 127) + 128) << 8 | (Mth.clamp(Math.round((float) flow.z * 127), -127, 127) + 128) << 16;
				} else
					foamMade[block] |= 128 << 8 | 128 << 16;
				foamQueue[queued * 4] = nx;
				foamQueue[queued * 4 + 1] = y;
				foamQueue[queued * 4 + 2] = nz;
				foamQueue[queued * 4 + 3] = gone + 1;
				queued++;
			}
			// And down, where this water runs over an edge (a fall that lands on a slope goes on down it, step by step: the
			// owner, 2026-12-07, "It doesn't work when water falls onto land"): gone on from where that lands, a few blocks
			// lower at most (water/foam.comp, STEP_MOST). Its own block there has no top to draw foam on; the water beside
			// it has.
			if (queued < FOAM_MOST && WaterFlow.falling(fluid(x, y - 1, z))) {
				int down = y - 1;
				while (y - down < FOAM_STEP && WaterFlow.falling(fluid(x, down - 1, z)))
					down--;
				if (fluid(x, down - 1, z).is(FluidTags.WATER))
					down--;
				if (y - down <= FOAM_STEP) {
					foamQueue[queued * 4] = x;
					foamQueue[queued * 4 + 1] = down;
					foamQueue[queued * 4 + 2] = z;
					foamQueue[queued * 4 + 3] = gone + 1;
					queued++;
				}
			}
		}
		field.set(firstX, firstZ, foamHeights, foamMade);
		foamWater = queued;
	}

	/** For the dev report: what was found, and what foam's field was last told. */
	public static String describe() {
		int landings = 0, steps = 0, withEnergy = 0, making = 0;
		StringBuilder nearest = new StringBuilder();
		for (float[] each : found.values())
			for (int i = 0; i < each.length; i += LANDING) {
				landings++;
				if ((int) each[i + 6] == STEP)
					steps++;
				else if (WaterFlow.fallEnergy(each[i + 4], each[i + 5]) > 0) {
					withEnergy++;
					if (withEnergy <= 6)
						nearest.append(String.format(java.util.Locale.ROOT, " [%d %d %d %s drop %.0f feed %.2f energy %.2f]", Mth.floor(each[i]), Mth.floor(each[i + 1]),
							Mth.floor(each[i + 2]), (int) each[i + 6] == GROUND ? "ground" : "pool", each[i + 4], each[i + 5], WaterFlow.fallEnergy(each[i + 4], each[i + 5])));
				}
			}
		for (int each : foamMade)
			if ((each & 255) > 0)
				making++;
		return "waterfalls: " + landings + " landings in " + found.size() + " sections (" + steps + " steps, " + withEnergy + " with energy); foam's field told of " + foamWater
			+ " blocks of water, " + making + " making foam; some:" + nearest;
	}

	/**
	 * How a landing pulses, 0.55 to 1, at a moment of the game's clock (seconds, starting again every 180): two slow beats,
	 * their turn set by where the landing is, so that the columns of one wide fall keep time and falls apart from each other
	 * do not. The same as water/foam.comp's, so the spray thrown up comes with the foam's surge. The owner's brief,
	 * 2026-12-07: "Impacts pulse a little rather than running at one steady rate, so a waterfall feels like it breathes".
	 */
	static float pulse(int blockX, int blockZ, float seconds) {
		float turn = (((blockX >> 2) * 7 + (blockZ >> 2) * 13) & 15) / 16f;
		return 0.55f + 0.45f * (0.5f + 0.5f * Mth.sin(Mth.TWO_PI * (seconds / 2.4f + turn))) * (0.65f + 0.35f * Mth.sin(Mth.TWO_PI * (seconds / 4.5f + turn * 3)));
	}

	/** This tick's spray and mist where each fall lands, the nearest first, while there is room for more in the air. */
	private static void spray(Minecraft mc, double cameraX, double cameraY, double cameraZ, boolean spray, boolean misty, long tick) {
		float share = WaterContact.share(mc);
		int room = WaterParticle.room();
		if (share <= 0 || room <= 0)
			return;
		near.clear();
		nearBlocks.clear();
		for (float[] landings : found.values())
			for (int i = 0; i < landings.length; i += LANDING) {
				double dx = landings[i] - cameraX, dy = landings[i + 1] - cameraY, dz = landings[i + 2] - cameraZ;
				double away = dx * dx + dy * dy + dz * dz;
				if (away < SPRAY_REACH * SPRAY_REACH) {
					near.add(new float[] {landings[i], landings[i + 1], landings[i + 2], landings[i + 3], landings[i + 4], landings[i + 5], landings[i + 6],
						(float) Math.sqrt(away)});
					if ((int) landings[i + 6] != STEP)
						nearBlocks.add(BlockPos.asLong(Mth.floor(landings[i]), Mth.floor(landings[i + 1]), Mth.floor(landings[i + 2])));
				}
			}
		near.sort((a, b) -> Float.compare(a[7], b[7]));
		float seconds = (tick % 3600) / 20f;
		for (float[] landing : near) {
			if (room <= 0)
				break;
			boolean step = (int) landing[6] == STEP;
			int x = Mth.floor(landing[0]), y = Mth.floor(landing[1]), z = Mth.floor(landing[2]);
			float energy = step ? 0 : WaterFlow.fallEnergy(landing[4], landing[5]);
			// (fewer and larger further off: "If it turns to noise at a distance, thin it out there rather than shrinking it")
			float fewer = landing[7] < SPRAY_FEWER ? 1 : landing[7] < SPRAY_FEWEST ? 0.5f : 0.25f;
			int least = landing[7] < SPRAY_FEWER ? 1 : landing[7] < SPRAY_FEWEST ? 2 : 3;
			// (how hard it is breathing now: half as much again at the top of a pulse, half at the bottom)
			float breath = 0.5f + (pulse(x, z, seconds) - 0.55f) / 0.45f;
			if (energy <= 0) {
				// a step, or a drop of a block or two: "almost nothing: the odd fleck"
				if (spray && random.nextFloat() < 0.025f * share * fewer
					&& thrown(mc, landing, step, 0.15f + 0.15f * random.nextFloat(), 0.02f + 0.03f * random.nextFloat(), least, false))
					room--;
				continue;
			}
			if (spray) {
				int pieces = whole(12 * (float) Math.pow(energy, 1.6) * breath * fewer * share);
				// (most stay low, a crown along the foot; the higher the fewer, and the largest thrown highest)
				float highest = 0.3f + 2.2f * energy;
				for (int i = 0; i < pieces && room > 0; i++) {
					float size = random.nextFloat();
					int texels = Math.max(least, size < 0.7f ? 1 : size < 0.95f || energy < 0.5f ? 2 : 3);
					float height = texels >= 3 ? highest * (0.5f + 0.5f * random.nextFloat()) : highest * (float) Math.pow(random.nextFloat(), 2.2);
					if (thrown(mc, landing, false, Math.max(height, 0.08f), (0.03f + 0.09f * random.nextFloat()) * (0.5f + 0.5f * energy), texels, false))
						room--;
				}
			}
			// mist: at the foot of a tall fall that is wide or full, and of no other
			if (misty && landing[4] >= 8 && (landing[5] >= 0.4f || nearBlocks.contains(BlockPos.asLong(x + 1, y, z)) || nearBlocks.contains(BlockPos.asLong(x - 1, y, z))
				|| nearBlocks.contains(BlockPos.asLong(x, y, z + 1)) || nearBlocks.contains(BlockPos.asLong(x, y, z - 1)))) {
				int specks = whole(3 * energy * breath * fewer * share);
				for (int i = 0; i < specks && room > 0; i++) {
					// (most a hand's height over the water, the odd one a block up: thickest at the surface)
					float up = 0.03f + 0.09f * random.nextFloat() + (random.nextFloat() < 0.1f ? 0.08f * random.nextFloat() : 0);
					if (thrown(mc, landing, false, up * up / (2 * MIST_GRAVITY), 0.02f + 0.04f * random.nextFloat(), Math.min(least, 2), true))
						room--;
				}
			}
		}
		if (spray && tick % 2 == 0)
			underFalls(mc, cameraX, cameraY, cameraZ, share, room);
	}

	/** Some number near this, a whole one: the part over a whole one by chance. */
	private static int whole(float many) {
		int count = (int) many;
		return count + (random.nextFloat() < many - count ? 1 : 0);
	}

	/**
	 * A piece thrown up and out from one of a landing's open sides (where the water it lands in lies beside it: never
	 * towards the cliff, and never from the falling water's own face), to fall back into the water where it started.
	 *
	 * @param height how high it goes, in blocks
	 * @param out how fast it goes outwards, in blocks a tick
	 * @param texels how large it is, in texels of the world (sixteenths of a block)
	 * @param speck whether it is one of mist's, which begin further out over the water and fall slowly
	 * @return whether there was a side to throw it from
	 */
	private static boolean thrown(Minecraft mc, float[] landing, boolean step, float height, float out, int texels, boolean speck) {
		int x = Mth.floor(landing[0]), y = Mth.floor(landing[1]), z = Mth.floor(landing[2]);
		double fromX, fromZ, angle;
		if (step) {
			// a step's foot is where its water comes down already (landing): anywhere about it, any way
			fromX = landing[0] + (random.nextDouble() - 0.5) * 0.6;
			fromZ = landing[2] + (random.nextDouble() - 0.5) * 0.6;
			angle = random.nextDouble() * Math.PI * 2;
			at.set(x, y + 1, z);
		} else {
			int side = random.nextInt(4), dx = 0, dz = 0;
			boolean open = false;
			for (int tried = 0; tried < 4 && !open; tried++) {
				dx = side == 0 ? 1 : side == 1 ? -1 : 0;
				dz = side == 2 ? 1 : side == 3 ? -1 : 0;
				FluidState beside = fluid(x + dx, y, z + dz);
				open = beside.is(FluidTags.WATER) && !WaterFlow.falling(beside) && !nearBlocks.contains(BlockPos.asLong(x + dx, y, z + dz));
				side = (side + 1) & 3;
			}
			if (!open)
				return false;
			double along = random.nextDouble() - 0.5, off = speck ? 0.5 + 0.75 * random.nextDouble() : 0.5 + 0.1 * random.nextDouble();
			fromX = x + 0.5 + dx * off + dz * along;
			fromZ = z + 0.5 + dz * off + dx * along;
			angle = Math.atan2(dz, dx) + (random.nextDouble() - 0.5) * Math.PI * 0.67;
			at.set(x + dx, y + 1, z + dz);
		}
		// (lit as the open air beside the fall is, looked up once as it is thrown: not as the falling water's own shade)
		int light = level.isLoaded(at) ? LevelRenderer.getLightColor(level, at) : 0xF000F0;
		float gravity = speck ? MIST_GRAVITY : GRAVITY;
		WaterParticle.add(mc, fromX, landing[1] + 0.03, fromZ, Math.cos(angle) * out, Math.sqrt(2 * gravity * height), Math.sin(angle) * out, texels, gravity,
			landing[1], light);
		return true;
	}

	/**
	 * Spray off whatever stands under a fall near the camera: thrown up and out from its top, to land round it. The owner's
	 * brief, 2026-12-07: "walking under a fall throws extra spray around them".
	 */
	private static void underFalls(Minecraft mc, double cameraX, double cameraY, double cameraZ, float share, int room) {
		for (Entity entity : level.entitiesForRendering()) {
			if (room <= 0)
				break;
			if (entity.isSpectator() || entity.distanceToSqr(cameraX, cameraY, cameraZ) > SPRAY_FEWER * SPRAY_FEWER)
				continue;
			AABB box = entity.getBoundingBox();
			at.set(entity.getX(), box.maxY - 0.1, entity.getZ());
			if (!WaterFlow.falling(level.getFluidState(at)))
				continue;
			at.setY(at.getY() + 1);
			int light = LevelRenderer.getLightColor(level, at);
			float width = entity.getBbWidth();
			int pieces = whole((4 + 4 * Math.min(width, 1.5f)) * share);
			for (int i = 0; i < pieces && room > 0; i++, room--) {
				double angle = random.nextDouble() * Math.PI * 2, from = width * 0.5 * random.nextDouble(), out = 0.04 + 0.07 * random.nextDouble();
				float height = 0.25f + 0.45f * random.nextFloat();
				// (it falls as far as the thing's feet, or to the water it stands in)
				WaterParticle.add(mc, entity.getX() + Math.cos(angle) * from, box.maxY + 0.02, entity.getZ() + Math.sin(angle) * from, Math.cos(angle) * out,
					Math.sqrt(2 * GRAVITY * height), Math.sin(angle) * out, random.nextFloat() < 0.75f ? 1 : 2, GRAVITY, box.minY + 0.3, light);
			}
		}
	}
}
