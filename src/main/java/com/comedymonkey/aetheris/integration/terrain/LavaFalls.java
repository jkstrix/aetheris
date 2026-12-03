package com.comedymonkey.aetheris.integration.terrain;

import net.minecraft.core.BlockPos;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.material.FlowingFluid;
import net.minecraft.world.level.material.FluidState;

/**
 * Which lava is not still, and where the fall it is part of begins, so that the look can draw lava on the move as
 * moving (shaders/lib/lava.glsl: lavaFallSurface, lavaFlowSurface) rather than as the still top's pattern, stood on its
 * side for a fall.
 * <p>
 * Every block of lava that is not a source is marked: falling lava, and lava flowing over the ground (a stream, the spread
 * at the foot of a fall). So is a source with falling lava right below it (lava pouring over the lip, whose outer face is
 * flush with the fall's). Its sides are drawn falling from the top of its fall (for lava flowing over level ground, its
 * own top: the front of a stream rolling over its edge); its top, flowing (terrain/gbuffer.frag takes the way it flows
 * from the way the game turned its texture). Not marked: still lava (a lake, a tank of it behind glass), drawn as it was.
 * <p>
 * The mark is the vertex's material number (lava's is otherwise always 0): 1 more than the height of the fall's top,
 * in whole blocks, counted in sixty-fours ({@link #mark}). terrain/gbuffer.frag passes it on for side faces in the
 * normal's spare number, and the lighting pass works out from it how far below the top each pixel is. The top is found
 * by walking up the column while the lava above is falling or flowing, at most {@link #MOST_ABOVE} blocks (all that
 * a section's mesher can see above it); a fall taller than that is taken to begin that far up, which the look does not
 * show, since by then the lava falls at a steady speed and where it began drops out of the pattern.
 * <p>
 * Part of the look. On by default since the owner saw it (2026-12-03); {@code -Daetheris.lavaFall=false} turns it off,
 * and then nothing is marked and lava on the move is drawn as it always was. Read once.
 */
public final class LavaFalls {
	/**
	 * Whether lava on the move is drawn moving: the same switch as terrain.TerrainRenderer.LAVA_FALL, which builds the passes
	 * that draw them. On by default (the owner, 2026-12-03).
	 */
	public static final boolean ON = Boolean.parseBoolean(System.getProperty("aetheris.lavaFall", "true"));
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
	 * The mark for the faces of the lava at height {@code y}: 0 for still lava, else 1 more than the height of the top of
	 * the fall it is part of (the top of the highest block of it; its own top, for lava flowing over level ground) in
	 * sixty-fours, 1 to {@link #REPEAT}.
	 */
	public static int mark(int y, Column column) {
		Kind here = column.at(0);
		if (here == Kind.NONE || here == Kind.SOURCE && column.at(-1) != Kind.FALLING)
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
