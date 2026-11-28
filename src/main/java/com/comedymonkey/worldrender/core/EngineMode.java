package com.comedymonkey.worldrender.core;

/** Who renders the world (docs/architecture/00-rendering-architecture.md, section 3). */
public enum EngineMode {
	/** Minecraft, exactly as without this mod: every hook does nothing and no GPU memory is held. */
	VANILLA,
	/** The engine. */
	WORLDRENDER
}
