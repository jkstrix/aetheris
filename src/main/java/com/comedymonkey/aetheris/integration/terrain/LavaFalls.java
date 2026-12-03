package com.comedymonkey.aetheris.integration.terrain;

import net.minecraft.core.BlockPos;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.material.FlowingFluid;
import net.minecraft.world.level.material.FluidState;

/**
 * Which of lava's faces belong to a fall, and where that fall begins, so that the look can draw lava that falls as
 * falling (shaders/lib/lava.glsl, lavaFall) rather than as the top's pattern stood on its side.
 * <p>
 * A lava block's side faces are part of a fall when the block is falling lava, or when falling lava is right below it
 * (the lava spilling over the lip, whose outer face is flush with the fall's). Not marked: the sides of lava that is not
 * falling (a tank of it behind glass, the front of a stream on level ground), which keep the look they had.
 * <p>
 * The mark is the vertex's material number (lava's is otherwise always 0): 1 more than the height of the fall's top,
 * in whole blocks, counted in sixty-fours ({@link #mark}). terrain/gbuffer.frag passes it on for side faces in the
 * normal's spare number, and the lighting pass works out from it how far below the top each pixel is. The top is found
 * by walking up the column while the lava above is falling or flowing, at most {@link #MOST_ABOVE} blocks (all that
 * a section's mesher can see above it); a fall taller than that is taken to begin that far up, which the look does not
 * show, since by then the lava falls at a steady speed and where it began drops out of the pattern.
 * <p>
 * Part of the look. {@code -Daetheris.lavaFall=true} turns it on; off (the default) nothing is marked and lava's sides
 * are drawn as they always were. Read once.
 */
public final class LavaFalls {
	/**
	 * Whether lava falls are drawn falling: the same switch as terrain.TerrainRenderer.LAVA_FALL, which builds the passes
	 * that draw them. Off by default until the owner has seen it.
	 */
	public static final boolean ON = Boolean.parseBoolean(System.getProperty("aetheris.lavaFall", "false"));
	/** The tops of falls are counted in this many blocks before they repeat (lib/lava.glsl's LAVA_FALL_REPEAT). */
	public static final int REPEAT = 64;
	/** How far up the column the top of a fall is looked for, in blocks. */
	public static final int MOST_ABOVE = 16;

	/** What a block of a column of lava is, as far as falls go. */
	public enum Kind {
		/** Not lava. */
		NONE,
		/** Lava that is still: a source block. */
		SOURCE,
		/** Lava that flows over something. */
		FLOWING,
		/** Lava that falls. */
		FALLING
	}

	/** The column above and below a block of lava: the kind of the block {@code dy} blocks up from it (down for less than 0). */
	@FunctionalInterface
	public interface Column {
		Kind at(int dy);
	}

	private LavaFalls() {}

	/**
	 * The mark for the faces of the lava at height {@code y}: 0 for lava that is not part of a fall, else 1 more than the
	 * height of the fall's top (the top of the highest block of it) in sixty-fours, 1 to {@link #REPEAT}.
	 */
	public static int mark(int y, Column column) {
		Kind here = column.at(0);
		if (here == Kind.NONE || here != Kind.FALLING && column.at(-1) != Kind.FALLING)
			return 0;
		int up = 0;
		while (up < MOST_ABOVE) {
			Kind above = column.at(up + 1);
			if (above != Kind.FALLING && above != Kind.FLOWING)
				break;
			up++;
		}
		return 1 + Math.floorMod(y + up + 1, REPEAT);
	}

	/** The mark for the lava at {@code at} in a world (or a section's region of it), as {@link #mark}. */
	static int mark(BlockGetter region, BlockPos at) {
		BlockPos.MutableBlockPos probe = new BlockPos.MutableBlockPos();
		return mark(at.getY(), dy -> kind(region.getFluidState(probe.setWithOffset(at, 0, dy, 0))));
	}

	static Kind kind(FluidState fluid) {
		if (fluid.isEmpty() || !fluid.is(FluidTags.LAVA))
			return Kind.NONE;
		if (fluid.isSource())
			return Kind.SOURCE;
		return fluid.hasProperty(FlowingFluid.FALLING) && fluid.getValue(FlowingFluid.FALLING) ? Kind.FALLING : Kind.FLOWING;
	}
}
