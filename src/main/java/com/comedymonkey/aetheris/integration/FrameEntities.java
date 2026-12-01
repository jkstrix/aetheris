package com.comedymonkey.aetheris.integration;

import java.util.ArrayList;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.entity.Entity;

/**
 * Every entity the game draws this frame (ClientLevel.entitiesForRendering), listed once a frame for the three that look
 * through all of them before the solid pass: the entities' shapes for the rays (EntityCapture), the creatures that give
 * light (CreatureLights) and Create's contraptions (compat.create.CreateStructures). Each walked the game's own list for
 * itself before, three walks of the same entities a frame.
 * <p>
 * The list is the game's order. It is let go of when the solid pass's preparation ends ({@link #clear}), so that it holds
 * no entity from one frame to the next, nor from a world that has been left. Render thread only.
 */
final class FrameEntities {
	private static final ArrayList<Entity> ALL = new ArrayList<>();
	/** The level the list was made from, while it is held. */
	private static ClientLevel listed;

	private FrameEntities() {}

	/** This frame's entities, in the game's order: listed at the first call since the last {@link #clear}. */
	static ArrayList<Entity> of(ClientLevel level) {
		if (listed != level) {
			ALL.clear();
			for (Entity entity : level.entitiesForRendering())
				ALL.add(entity);
			listed = level;
		}
		return ALL;
	}

	/** The frame's preparation is over: the list is let go of, and the next call lists the entities afresh. */
	static void clear() {
		ALL.clear();
		listed = null;
	}
}
