package com.comedymonkey.worldrender.integration.far.server;

import java.util.Arrays;

import com.comedymonkey.worldrender.far.FarTile;

/**
 * Takes out of a tile what a player could not see from above ground, before it is sent. A tile holds every run of
 * every column, caves and ore included; sent as it is, far terrain would be an X-ray of everywhere a player has asked
 * about. What is kept:
 * <ul>
 * <li>every run down to the lowest one the sky's light reaches. That keeps the crown of a tree and the ground under
 * it, an overhang and what it hangs over, the floor of a cave mouth as far in as daylight goes;</li>
 * <li>below that, runs that begin within a set depth of that surface, so that the surface keeps its layers (grass on
 * earth on stone) where a cliff shows them.</li>
 * </ul>
 * Where anything below was taken out, the lowest kept run is carried down to the tile's floor. Otherwise its true
 * bottom would give away how deep the first cave under it is; and a column with nothing under it (a floating island)
 * is left with its true bottom, because nothing was taken from it.
 * <p>
 * Materials no kept run uses are dropped from the palette: a palette that still listed diamond ore would say the
 * tile holds some.
 * <p>
 * This reads light as the tile recorded it, so it is right only where there is a sky; the caller does not use it in
 * a dimension without one.
 */
public final class UndergroundFilter {
	private UndergroundFilter() {}

	/**
	 * @param depth how far below the lowest sky-lit run's top a run may begin and still be kept, in blocks
	 * @return the tile itself when nothing had to go, otherwise a new one with the same key, stamp and kind
	 */
	public static FarTile strip(FarTile tile, int depth) {
		int runCount = tile.runCount();
		if (runCount == 0)
			return tile;
		long[] runs = tile.runs();
		int floor = Integer.MAX_VALUE;
		for (long run : runs)
			floor = Math.min(floor, FarTile.bottom(run));

		long[] kept = new long[runCount];
		int[] starts = new int[FarTile.COLUMNS + 1];
		int[] remap = new int[tile.materialCount()];
		Arrays.fill(remap, -1);
		long[] palette = new long[tile.materialCount()];
		int out = 0, materials = 0;
		boolean changed = false;
		int[] columnStarts = tile.columnStarts();
		for (int column = 0; column < FarTile.COLUMNS; column++) {
			starts[column] = out;
			int start = columnStarts[column], end = columnStarts[column + 1];
			if (start == end)
				continue;
			int lowestLit = start;
			for (int i = start; i < end; i++)
				if (FarTile.skyLight(runs[i]) > 0)
					lowestLit = i;
			int keepBelow = FarTile.top(runs[lowestLit]) - depth;
			int last = lowestLit;
			while (last + 1 < end && FarTile.top(runs[last + 1]) > keepBelow)
				last++;
			for (int i = start; i <= last; i++) {
				long run = runs[i];
				int material = FarTile.materialOf(run);
				if (material >= remap.length)
					// a run naming a material the palette lacks: leave the tile alone rather than guess
					return tile;
				if (remap[material] < 0) {
					remap[material] = materials;
					palette[materials++] = tile.material(material);
				}
				int bottom = i == last && last + 1 < end ? floor : FarTile.bottom(run);
				kept[out++] = FarTile.run(bottom, FarTile.top(run), remap[material], FarTile.skyLight(run), FarTile.blockLight(run));
			}
			changed |= last + 1 < end;
		}
		starts[FarTile.COLUMNS] = out;
		if (!changed && materials == palette.length)
			return tile;
		return new FarTile(tile.key(), starts, Arrays.copyOf(kept, out), Arrays.copyOf(palette, materials), tile.stamp(), tile.kind());
	}
}
