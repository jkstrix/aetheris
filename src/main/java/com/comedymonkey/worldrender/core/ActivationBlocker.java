package com.comedymonkey.worldrender.core;

/**
 * A reason the engine can't run, so the game stays on vanilla rendering.
 *
 * @param kind    what sort of reason, which decides whether trying again could help
 * @param message the reason in words a player can read
 */
public record ActivationBlocker(Kind kind, String message) {
	public enum Kind {
		/** Another mod that replaces the renderer is installed. Permanent for this run of the game. */
		INCOMPATIBLE_MOD,
		/** The graphics device lacks something the engine needs. Permanent for this run of the game. */
		UNSUPPORTED_DEVICE,
		/** The engine failed while starting or running. Cleared when the player switches it off and on again. */
		ENGINE_ERROR
	}
}
