package com.comedymonkey.aetheris.integration;

/**
 * A place in the game's list of visible sections, kept on each of the game's sections (mixin.RenderSectionMixin) for
 * the walk of its dirty sections (GameCompileWalk, DirtySectionWalk). Render thread only.
 */
public interface SectionStamp {
	/** The list the section was last stamped for (0 for none yet). */
	int aetheris$stampedFor();

	/** Its place in that list. */
	int aetheris$stampedAt();

	void aetheris$stamp(int list, int place);
}
