package com.comedymonkey.aetheris.integration.settings;

/** The settings screen's sections, down its left side, in this order. */
public enum Section {
	RENDERING("rendering", false),
	DISPLAY("display", false),
	WORLD("world", false),
	UPSCALING("upscaling", true),
	LIGHTING("lighting", true),
	RAY_TRACING("rayTracing", true),
	ATMOSPHERE("atmosphere", true),
	MATERIALS("materials", true),
	CAMERA("camera", false),
	ADVANCED("advanced", false);

	/** The section's name in the language file, aetheris.settings.section.<key>. */
	public final String key;
	/** All of it is the engine's, and so dimmed while Rendering mode is Vanilla. */
	public final boolean engine;

	Section(String key, boolean engine) {
		this.key = key;
		this.engine = engine;
	}
}
