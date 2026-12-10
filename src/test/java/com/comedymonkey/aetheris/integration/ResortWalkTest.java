package com.comedymonkey.aetheris.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.Test;

/**
 * The game's walk to sort translucent sections again, given only the visible sections with any geometry
 * (GameSectionWalk.resortWalk): the loop, as the game writes it, sorts the same sections in the same order as over the
 * whole list, whichever sections have which layers, whether the camera changed section, and however many there are.
 */
class ResortWalkTest {
	private record Section(boolean geometry, boolean translucent, boolean aligned) {}

	@Test
	void theSameSectionsAreSortedInTheSameOrder() {
		Random random = new Random(7);
		for (int run = 0; run < 2000; run++) {
			List<Section> visible = new ArrayList<>();
			for (int i = random.nextInt(200); i > 0; i--) {
				boolean geometry = random.nextInt(4) == 0;
				visible.add(new Section(geometry, geometry && random.nextBoolean(), random.nextBoolean()));
			}
			List<Section> withGeometry = new ArrayList<>();
			for (Section section : visible)
				if (section.geometry())
					withGeometry.add(section);
			boolean changedSection = random.nextBoolean();
			assertEquals(sorted(visible, changedSection), sorted(withGeometry, changedSection));
		}
	}

	/** LevelRenderer.renderSectionLayer's loop: up to 15, those it asks of that have the translucent layer. */
	private static List<Section> sorted(List<Section> walk, boolean changedSection) {
		List<Section> sorted = new ArrayList<>();
		int l = 0;
		for (Section section : walk)
			if (l < 15 && (changedSection || section.aligned()) && resort(section, sorted))
				l++;
		return sorted;
	}

	private static boolean resort(Section section, List<Section> sorted) {
		if (!section.translucent())
			return false;
		sorted.add(section);
		return true;
	}
}
