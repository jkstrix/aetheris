package com.comedymonkey.worldrender.gfx.api;

import java.util.ArrayList;
import java.util.List;

/** What the engine cannot run without (docs/architecture/00-rendering-architecture.md, section 4). */
public final class CapabilityRequirements {
	/** The smallest atlas edge the engine's material atlases need. */
	public static final int MIN_TEXTURE_SIZE = 8192;

	private CapabilityRequirements() {}

	/** The required capabilities this device lacks, in words a player can read. Empty when it can run the engine. */
	public static List<String> missing(Capabilities c) {
		List<String> missing = new ArrayList<>();
		if (!c.directStateAccess())
			missing.add("direct state access");
		if (!c.computeShaders())
			missing.add("compute shaders");
		if (!c.multiDrawIndirectCount())
			missing.add("multi-draw indirect with a GPU-side count");
		if (!c.persistentMapping())
			missing.add("persistently mapped buffers");
		if (!c.drawParameters())
			missing.add("shader draw parameters");
		if (!c.clipControl())
			missing.add("clip control");
		if (!c.timerQueries())
			missing.add("timer queries");
		if (!c.textureViews())
			missing.add("texture views");
		if (c.maxTextureSize() < MIN_TEXTURE_SIZE)
			missing.add("textures of " + MIN_TEXTURE_SIZE + " pixels (this device stops at " + c.maxTextureSize() + ")");
		return missing;
	}
}
