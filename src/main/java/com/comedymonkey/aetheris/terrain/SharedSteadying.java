package com.comedymonkey.aetheris.terrain;

/**
 * Whether the traced answers are steadied on the shared steadying (batch 14, item 10; lib/steady.glsl) or each on its own
 * pass, as before it: the setting Denoiser (integration.AetherisConfig.DENOISER), told here each frame, which the rays
 * pick up at the start of the next ({@link FrameRays#frameBegun}). {@code -Daetheris.sharedSteadying=true} or
 * {@code =false} holds it on or off whatever the setting says, as the dev switch did before there was a setting. Read on
 * the render thread.
 */
public final class SharedSteadying {
	/** {@code -Daetheris.sharedSteadying}, when given: true or false; null when not given. Read once. */
	private static final Boolean HELD = held(System.getProperty("aetheris.sharedSteadying"));
	/** The setting as last told; off until told, as it is by default. */
	private static volatile boolean wanted;

	private SharedSteadying() {}

	static Boolean held(String property) {
		return property == null ? null : Boolean.valueOf(Boolean.parseBoolean(property));
	}

	/** Whether the shared steadying is wanted now. */
	public static boolean on() {
		return HELD != null ? HELD : wanted;
	}

	/** The setting, told each frame by the client. */
	public static void set(boolean on) {
		wanted = on;
	}
}
