package com.comedymonkey.aetheris.integration;

import java.util.ArrayList;
import java.util.List;

import com.comedymonkey.aetheris.terrain.NetherAtmosphere;
import com.comedymonkey.aetheris.terrain.TerrainRenderer;

import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.material.FlowingFluid;
import net.minecraft.world.level.material.FluidState;

/**
 * The Nether's tall lava falls, as landmarks (work list O4, N4; terrain.NetherAtmosphere): every fall taller than
 * {@link #LEAST_HEIGHT} blocks within the render distance, found by sweeping the loaded sections round the camera a few
 * at a time, over and over (a sweep of twelve chunks' distance takes some half a second). A section with no falling lava
 * in its palette is passed over without a block being read; one with some is read for its columns of falling lava. At the
 * end of each sweep the falls are put together from the columns (one landmark to each fall, its tallest column), and the
 * nearest {@link NetherAtmosphere#FALLS} are given to the renderer. Also what the Nether's particles make heavy smoke at
 * the foot of ({@link #feet}). On the render thread, while the Nether's look is drawn and the smoke's switch is on.
 * <p>
 * Falls beyond the render distance are not listed: far terrain is not drawn in a dimension without a sky (FarServerLimits),
 * so there is nothing of them to read; the landmarks reach as far as the render distance.
 */
final class NetherFalls {
	/** How tall a fall must be, in blocks, to stand as a landmark (the plan's "eight blocks to start"). */
	static final int LEAST_HEIGHT = 8;
	/** How long a frame's share of the sweep may take, in nanoseconds; at least one section is looked at. */
	private static final long BUDGET_NANOS = 100_000;
	/** Two landmarks are no nearer than this, in blocks across: a broad fall's columns are one fall. */
	private static final int APART = 3;

	private static ClientLevel level;
	/** The sweep under way: round which chunk, how far, which sections up, and how far through it is. */
	private static int centreX, centreZ, radius, lowSection, sections, cursor = -1;
	/** The columns of falling lava found in this sweep: by the column's place, how many blocks fall in it, the lowest and the highest. */
	private static final Long2ObjectOpenHashMap<int[]> columns = new Long2ObjectOpenHashMap<>();
	/** The last sweep's falls, nearest the camera (as it was then) first: x, y, z of each one's foot, and its height. */
	private static double[] found = new double[0];
	private static int foundCount;

	private NetherFalls() {}

	/** Each frame, before the world is drawn. */
	static void frame(Minecraft mc, TerrainRenderer renderer, double cameraX, double cameraY, double cameraZ) {
		NetherAtmosphere nether = renderer.netherAtmosphere();
		if (!NetherAtmosphere.SMOKE || !nether.on() || mc.level == null) {
			if (level != null)
				forget(nether);
			return;
		}
		if (mc.level != level) {
			forget(nether);
			level = mc.level;
		}
		if (cursor < 0) {
			centreX = Math.floorDiv((int) Math.floor(cameraX), 16);
			centreZ = Math.floorDiv((int) Math.floor(cameraZ), 16);
			radius = mc.options.getEffectiveRenderDistance();
			lowSection = level.getMinSection();
			sections = level.getMaxSection() - lowSection;
			columns.clear();
			cursor = 0;
		}
		int across = radius * 2 + 1, total = across * across * sections;
		long start = System.nanoTime();
		do {
			int column = cursor / sections, up = cursor % sections;
			look(centreX - radius + column % across, lowSection + up, centreZ - radius + column / across);
			cursor++;
		} while (cursor < total && System.nanoTime() - start < BUDGET_NANOS);
		if (cursor >= total) {
			finish(cameraX, cameraY, cameraZ);
			nether.setFalls(found, foundCount);
			cursor = -1;
		}
	}

	/** The feet of the falls found, x, y, z, four numbers each (the fourth the fall's height), and how many: for the particles. */
	static double[] feet() {
		return found;
	}

	static int count() {
		return foundCount;
	}

	private static void forget(NetherAtmosphere nether) {
		level = null;
		cursor = -1;
		columns.clear();
		found = new double[0];
		foundCount = 0;
		nether.setFalls(found, 0);
	}

	/** Reads one section's falling lava into the sweep's columns. */
	private static void look(int sectionX, int sectionY, int sectionZ) {
		LevelChunk chunk = level.getChunkSource().getChunk(sectionX, sectionZ, ChunkStatus.FULL, false);
		if (chunk == null)
			return;
		int index = chunk.getSectionIndexFromSectionY(sectionY);
		if (index < 0 || index >= chunk.getSectionsCount())
			return;
		LevelChunkSection section = chunk.getSection(index);
		if (section.hasOnlyAir())
			return;
		PalettedContainer<BlockState> states = section.getStates();
		if (!states.maybeHas(NetherFalls::falling))
			return;
		for (int y = 0; y < 16; y++)
			for (int z = 0; z < 16; z++)
				for (int x = 0; x < 16; x++) {
					if (!falling(states.get(x, y, z)))
						continue;
					int worldX = sectionX * 16 + x, worldY = sectionY * 16 + y, worldZ = sectionZ * 16 + z;
					int[] seen = columns.computeIfAbsent((long) worldX << 32 | worldZ & 0xFFFFFFFFL, key -> new int[] {0, Integer.MAX_VALUE, Integer.MIN_VALUE});
					seen[0]++;
					seen[1] = Math.min(seen[1], worldY);
					seen[2] = Math.max(seen[2], worldY);
				}
	}

	private static boolean falling(BlockState state) {
		FluidState fluid = state.getFluidState();
		return fluid.is(FluidTags.LAVA) && fluid.hasProperty(FlowingFluid.FALLING) && fluid.getValue(FlowingFluid.FALLING);
	}

	/** Puts the falls together from the sweep's columns: the tallest first, one to each fall, then the nearest kept. */
	private static void finish(double cameraX, double cameraY, double cameraZ) {
		List<double[]> tall = new ArrayList<>();
		for (Long2ObjectMap.Entry<int[]> entry : columns.long2ObjectEntrySet()) {
			int[] seen = entry.getValue();
			if (seen[0] >= LEAST_HEIGHT)
				tall.add(new double[] {(int) (entry.getLongKey() >> 32) + 0.5, seen[1], (int) entry.getLongKey() + 0.5, seen[2] - seen[1] + 1});
		}
		tall.sort((a, b) -> Double.compare(b[3], a[3]));
		List<double[]> kept = new ArrayList<>();
		for (double[] fall : tall) {
			boolean near = false;
			for (double[] other : kept)
				near |= Math.abs(other[0] - fall[0]) <= APART && Math.abs(other[2] - fall[2]) <= APART;
			if (!near)
				kept.add(fall);
		}
		kept.sort((a, b) -> Double.compare(apart(a, cameraX, cameraY, cameraZ), apart(b, cameraX, cameraY, cameraZ)));
		foundCount = Math.min(kept.size(), NetherAtmosphere.FALLS);
		found = new double[foundCount * 4];
		for (int i = 0; i < foundCount; i++)
			System.arraycopy(kept.get(i), 0, found, i * 4, 4);
	}

	private static double apart(double[] fall, double x, double y, double z) {
		double dx = fall[0] - x, dy = fall[1] + fall[3] * 0.5 - y, dz = fall[2] - z;
		return dx * dx + dy * dy + dz * dz;
	}
}
