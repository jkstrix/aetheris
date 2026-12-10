package com.comedymonkey.aetheris.integration;

/**
 * The place a section of the game's was last met at in a whole walk of its visible list to build dirty sections, kept
 * on the section by SectionDirtyMixin for the walk of the dirty sections (DirtyWalk, GameCompileWalk). Render thread
 * only.
 */
public interface SectionStamp {
	/** The number of the whole walk that last stamped the section; 0 for none. */
	int aetheris$stampedFor();

	/** Its place in that walk. */
	int aetheris$stampedAt();

	void aetheris$stamp(int walk, int place);
}
