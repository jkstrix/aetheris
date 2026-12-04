package com.comedymonkey.aetheris.integration.menus;

import java.util.Locale;

/**
 * The reckoning behind the Journal (the advancements screen the owner chose, 2026-12-04), kept apart from the drawing so
 * it can be tested: what state an advancement is in, how close it is to done, what a step is called when the game has no
 * name for it, and where the tree sits when a tab opens.
 */
final class Journal {
	enum State {
		EARNED, PROGRESS, OPEN
	}

	/** Trees of more than this many advancements open at their root, at a readable size, rather than squeezed to fit. */
	static final int FIT_MOST = 45;
	static final double LEAST_SCALE = 0.3, MOST_SCALE = 2.2, FIT_MOST_SCALE = 1.6, BIG_TREE_SCALE = 0.9;

	private Journal() {}

	/** Earned when the game says so; in progress once one step is done; otherwise not started. */
	static State state(int done, boolean earned) {
		return earned ? State.EARNED : done > 0 ? State.PROGRESS : State.OPEN;
	}

	/**
	 * How close an advancement is to done, for Next up: the share of its steps done, and between equal shares the one with
	 * more steps done (8 of 10 before 4 of 5). Not in progress, or of one step only (only ever none or all): -1, never shown.
	 */
	static double closeness(int done, int total, boolean earned) {
		if (earned || done <= 0 || total <= 1 || done >= total)
			return -1;
		return (double) done / total + done * 1e-6;
	}

	/** A step's name when the game has none: "minecraft:snowy_taiga" as "Snowy taiga". */
	static String prettify(String criterion) {
		String name = criterion;
		int cut = Math.max(name.lastIndexOf(':'), name.lastIndexOf('/'));
		if (cut >= 0 && cut < name.length() - 1)
			name = name.substring(cut + 1);
		name = name.replace('_', ' ').trim();
		if (name.isEmpty())
			return criterion;
		return name.substring(0, 1).toUpperCase(Locale.ROOT) + name.substring(1);
	}

	/** Whether an advancement is found by a search: by its title or its description, in any case. */
	static boolean matches(String query, String title, String description) {
		String lower = query.toLowerCase(Locale.ROOT);
		return title.toLowerCase(Locale.ROOT).contains(lower) || description.toLowerCase(Locale.ROOT).contains(lower);
	}

	/**
	 * Where a tree sits in a view {@code width} by {@code height} when its tab opens, as {scale, x, y} (the view's offset
	 * of the tree's origin): the whole tree fitted and centred, or, for a big tree, opened at its root at a readable size.
	 */
	static double[] fit(double minX, double minY, double maxX, double maxY, double rootY, int count, int width, int height, boolean whole) {
		if (count <= FIT_MOST || whole) {
			double scale = Math.min((width - 40) / (maxX - minX + 40), (height - 40) / (maxY - minY + 40));
			scale = Math.max(LEAST_SCALE, Math.min(FIT_MOST_SCALE, scale));
			return new double[] { scale, width / 2.0 - (minX + maxX) / 2 * scale, height / 2.0 - (minY + maxY) / 2 * scale };
		}
		double scale = BIG_TREE_SCALE;
		return new double[] { scale, 30 - minX * scale, height / 2.0 - rootY * scale };
	}

	/** The scale after zooming by {@code factor}, kept to what can still be read and found. */
	static double zoomed(double scale, double factor) {
		return Math.max(LEAST_SCALE, Math.min(MOST_SCALE, scale * factor));
	}
}
