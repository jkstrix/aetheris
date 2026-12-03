package com.comedymonkey.aetheris.integration;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Comparator;
import java.util.stream.IntStream;

import com.comedymonkey.aetheris.terrain.HeatVolume;
import com.comedymonkey.aetheris.scene.SectionKey;
import com.comedymonkey.aetheris.terrain.TerrainRenderer;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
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
 * Finds in the world the seeds of the Nether's heat volume (work list O4, N2; terrain.HeatVolume): for each cell of two
 * blocks round the camera, how much of it is lava, whether some of that falls, and whether the cell is solid. A section at
 * a time, nearest the camera first, as the window moves and as sections change (TerrainChanges.sectionChanged), within a
 * small share of each frame; on the render thread, while the Nether's look is drawn and the heat volume's switch is on.
 * Nothing is kept or done otherwise.
 * <p>
 * Most sections are told apart without looking at a block: one with only air, or with nothing in its palette but blocks
 * that stop light (solid through), or with nothing that does and no lava (empty). The rest are read block by block from
 * their palettes, 4,096 reads.
 */
final class NetherHeatScan {
	/** How long the scan may take of a frame, in nanoseconds; at least one section is scanned while any is waiting. */
	private static final long BUDGET_NANOS = 250_000;
	/** The window's sections, by how far each is from the camera's section (the window's middle), nearest first. */
	private static final int[] ORDER = IntStream.range(0, HeatVolume.SECTIONS_X * HeatVolume.SECTIONS_Y * HeatVolume.SECTIONS_Z).boxed()
		.sorted(Comparator.comparingInt(NetherHeatScan::apart)).mapToInt(Integer::intValue).toArray();
	private static final long NONE = Long.MIN_VALUE;

	/** Which section each slot holds the seeds of, as found (NONE for none). */
	private static final long[] held = new long[ORDER.length];
	/** Sections that changed since they were found, to be found again. */
	private static final LongOpenHashSet changed = new LongOpenHashSet();
	private static final ByteBuffer cells = ByteBuffer.allocateDirect(HeatVolume.SECTION_BYTES), nothing = ByteBuffer.allocateDirect(HeatVolume.SECTION_BYTES);
	private static final byte[] solid = new byte[HeatVolume.SECTION_BYTES], lava = new byte[HeatVolume.SECTION_BYTES], falling = new byte[HeatVolume.SECTION_BYTES];
	private static ClientLevel level;
	private static HeatVolume volume;
	private static int originX, originY, originZ;
	private static boolean active;

	static {
		Arrays.fill(held, NONE);
	}

	private NetherHeatScan() {}

	/** The window's i-th section's distance from the window's middle, in sections (squared). */
	private static int apart(int i) {
		int x = i % HeatVolume.SECTIONS_X - HeatVolume.SECTIONS_X / 2, z = i / HeatVolume.SECTIONS_X % HeatVolume.SECTIONS_Z - HeatVolume.SECTIONS_Z / 2,
			y = i / (HeatVolume.SECTIONS_X * HeatVolume.SECTIONS_Z) - HeatVolume.SECTIONS_Y / 2;
		return x * x + y * y * 4 + z * z;
	}

	/** From TerrainChanges: a section's blocks changed. */
	static void sectionChanged(int sectionX, int sectionY, int sectionZ) {
		if (active)
			changed.add(SectionKey.pack(sectionX, sectionY, sectionZ));
	}

	/** Each frame, before the world is drawn. */
	static void frame(Minecraft mc, TerrainRenderer renderer, double cameraX, double cameraY, double cameraZ) {
		HeatVolume heat = renderer.netherAtmosphere().heat();
		if (heat == null || mc.level == null) {
			if (active)
				forget();
			return;
		}
		if (mc.level != level || heat != volume) {
			forget();
			level = mc.level;
			volume = heat;
		}
		active = true;
		// the window: the camera's section in its middle
		int x = Math.floorDiv((int) Math.floor(cameraX), 16) - HeatVolume.SECTIONS_X / 2, y = Math.floorDiv((int) Math.floor(cameraY), 16) - HeatVolume.SECTIONS_Y / 2,
			z = Math.floorDiv((int) Math.floor(cameraZ), 16) - HeatVolume.SECTIONS_Z / 2;
		if (x != originX || y != originY || z != originZ || !windowGiven) {
			originX = x;
			originY = y;
			originZ = z;
			windowGiven = true;
			heat.window(x, y, z);
		}
		long start = System.nanoTime();
		boolean any = false;
		for (int i : ORDER) {
			int sectionX = originX + i % HeatVolume.SECTIONS_X, sectionZ = originZ + i / HeatVolume.SECTIONS_X % HeatVolume.SECTIONS_Z,
				sectionY = originY + i / (HeatVolume.SECTIONS_X * HeatVolume.SECTIONS_Z);
			long key = SectionKey.pack(sectionX, sectionY, sectionZ);
			int slot = HeatVolume.slot(sectionX, sectionY, sectionZ);
			boolean fresh = held[slot] != key;
			if (!fresh && !changed.contains(key))
				continue;
			// (a slot that held another section holds nothing until this one is found: no lava, no rock, from the last one)
			if (fresh && held[slot] != NONE) {
				nothing.clear();
				heat.putSection(sectionX, sectionY, sectionZ, nothing);
				held[slot] = NONE;
			}
			if (any && System.nanoTime() - start > BUDGET_NANOS)
				continue;
			any = true;
			if (!scan(sectionX, sectionY, sectionZ))
				continue; // (not loaded yet: asked again later)
			cells.clear();
			heat.putSection(sectionX, sectionY, sectionZ, cells);
			held[slot] = key;
			changed.remove(key);
		}
	}

	private static boolean windowGiven;

	/** Lets go of everything found: another world, the heat volume made again, or the look no longer drawn. */
	private static void forget() {
		Arrays.fill(held, NONE);
		changed.clear();
		level = null;
		volume = null;
		active = false;
		windowGiven = false;
	}

	/** Finds one section's seeds into {@link #cells}; false when its chunk is not loaded. */
	private static boolean scan(int sectionX, int sectionY, int sectionZ) {
		LevelChunk chunk = level.getChunkSource().getChunk(sectionX, sectionZ, ChunkStatus.FULL, false);
		if (chunk == null)
			return false;
		cells.clear();
		for (int i = 0; i < HeatVolume.SECTION_BYTES; i++)
			cells.put(i, (byte) 0);
		int index = chunk.getSectionIndexFromSectionY(sectionY);
		if (index < 0 || index >= chunk.getSectionsCount())
			return true;
		LevelChunkSection section = chunk.getSection(index);
		if (section.hasOnlyAir())
			return true;
		PalettedContainer<BlockState> states = section.getStates();
		boolean anyOpen = states.maybeHas(state -> !state.canOcclude());
		if (!anyOpen) {
			for (int i = 0; i < HeatVolume.SECTION_BYTES; i++)
				cells.put(i, (byte) HeatVolume.SOLID);
			return true;
		}
		boolean anyLava = states.maybeHas(state -> state.getFluidState().is(FluidTags.LAVA));
		if (!anyLava && !states.maybeHas(BlockState::canOcclude))
			return true;
		Arrays.fill(solid, (byte) 0);
		Arrays.fill(lava, (byte) 0);
		Arrays.fill(falling, (byte) 0);
		for (int y = 0; y < 16; y++)
			for (int z = 0; z < 16; z++)
				for (int x = 0; x < 16; x++) {
					BlockState state = states.get(x, y, z);
					int cell = ((y >> 1) * 8 + (z >> 1)) * 8 + (x >> 1);
					if (state.canOcclude()) {
						solid[cell]++;
					} else if (anyLava) {
						FluidState fluid = state.getFluidState();
						if (fluid.is(FluidTags.LAVA)) {
							lava[cell]++;
							if (fluid.hasProperty(FlowingFluid.FALLING) && fluid.getValue(FlowingFluid.FALLING))
								falling[cell] = 1;
						}
					}
				}
		for (int i = 0; i < HeatVolume.SECTION_BYTES; i++)
			cells.put(i, (byte) (lava[i] | (falling[i] != 0 ? HeatVolume.FALLING : 0) | (solid[i] >= 5 ? HeatVolume.SOLID : 0)));
		return true;
	}
}
