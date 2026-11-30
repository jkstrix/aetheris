package com.comedymonkey.aetheris.integration;

/**
 * What an entity's synched data (net.minecraft.network.syncher.SynchedEntityData) says of how often it has changed: a
 * count, raised each time a value is set to another or values arrive from the server (mixin.SynchedEntityDataMixin). A
 * sheep shorn or dyed, a villager given a profession, a creature's pose or flags changed: all synched data, which the
 * game applies when it arrives, in whatever frame that is, not only in a tick. The entities' capture for the ray tracer
 * works it into an entity's mark (EntityCapture.mark), so such a change is taken that frame.
 */
public interface EntityDataChanges {
	/** How many times this entity's synched data has changed (it only grows, and wraps round). */
	int aetheris$changes();
}
