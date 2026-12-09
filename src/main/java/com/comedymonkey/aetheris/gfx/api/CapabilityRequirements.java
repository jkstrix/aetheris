package com.comedymonkey.aetheris.gfx.api;

import java.util.ArrayList;
import java.util.List;

/** What the engine cannot run without (docs/architecture/00-rendering-architecture.md, section 4). */
public final class CapabilityRequirements {
	/** The smallest atlas edge the engine's material atlases need. */
	public static final int MIN_TEXTURE_SIZE = 8192;

	/**
	 * Which of the engine's devices is asked: each draws the same picture from a different set of the card's abilities,
	 * so each has its own list of what it cannot do without.
	 */
	public enum Profile {
		/** The device for OpenGL 4.6: culls and counts its draws on the GPU, and reads storage buffers in its shaders. */
		GL46,
		/**
		 * The device for OpenGL 4.1, all a Mac has: lists its draws on the CPU and stands in for mapped buffers with
		 * memory of its own, so it asks for none of what 4.1 lacks.
		 */
		GL41
	}

	private CapabilityRequirements() {}

	/** The required capabilities this device lacks, in words a player can read. Empty when it can run the engine. */
	public static List<String> missing(Capabilities c) {
		return missing(c, Profile.GL46);
	}

	/** The capabilities a device of this profile needs and this card lacks, in words a player can read. */
	public static List<String> missing(Capabilities c, Profile profile) {
		if (profile == Profile.GL41) {
			List<String> missing = new ArrayList<>();
			if (!c.timerQueries())
				missing.add("timer queries");
			if (c.maxTextureSize() < MIN_TEXTURE_SIZE)
				missing.add("textures of " + MIN_TEXTURE_SIZE + " pixels (this device stops at " + c.maxTextureSize() + ")");
			return missing;
		}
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
