package com.comedymonkey.aetheris.integration.settings;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * The graphics card, as the settings screen needs it: what it is called, and which of the engine's features it can have.
 * Made from what Vulkan says (ConfigStore.card, from gfx.vk.VulkanProbe), or from what OpenGL says where Vulkan is not
 * asked or not there (fromOpenGl); in the tests, by hand.
 *
 * @param name            the card's name as its driver gives it, empty when neither Vulkan nor OpenGL gives one
 * @param rayTracing      the card traces rays and shares memory with OpenGL, which the engine's ray tracing needs both of
 * @param dlss            an NVIDIA RTX card on a system DLSS is shipped for
 * @param frameGeneration an RTX 40-series card or newer, which DLSS Frame Generation needs, on such a system
 * @param memoryMb        the card's own memory in megabytes (its largest heap of device memory), 0 when unknown
 * @param integrated      a graphics chip that is part of the processor, sharing the system's memory
 */
public record Card(String name, boolean rayTracing, boolean dlss, boolean frameGeneration, long memoryMb, boolean integrated) {
	/** No card known: nothing that needs one is offered. */
	public static final Card NONE = new Card("", false, false, false, 0, false);

	/** A discrete Intel Arc card (A380, B580): every other Intel chip is part of the processor. */
	private static final Pattern INTEL_ARC_CARD = Pattern.compile("arc(\\(tm\\))?\\s+[ab]\\d{3}");
	/** AMD's graphics that are part of the processor: named without a model ("Radeon Graphics"), or Vega with one or two digits. */
	private static final Pattern AMD_IN_PROCESSOR = Pattern.compile("radeon(\\(tm\\))?\\s+(graphics|vega\\s+\\d{1,2}\\b|r[357]\\s+graphics)");

	/**
	 * The card from what OpenGL says of it, for a mode that does not ask Vulkan (Aetheris - OpenGL) or a machine without
	 * it: its name and memory, and nothing that needs Vulkan. OpenGL does not say whether a chip is part of the
	 * processor, so that is told from the name.
	 *
	 * @param renderer OpenGL's name for the card (GL_RENDERER); NVIDIA's ends in the bus and the processor's instructions
	 *                 ("/PCIe/SSE2"), which are left off
	 * @param memoryMb the card's own memory in megabytes, 0 when the driver does not say
	 */
	public static Card fromOpenGl(String renderer, long memoryMb) {
		int slash = renderer.indexOf('/');
		String name = (slash < 0 ? renderer : renderer.substring(0, slash)).trim();
		if (name.isEmpty())
			return NONE;
		String lower = name.toLowerCase(Locale.ROOT);
		boolean integrated = lower.contains("intel") && !INTEL_ARC_CARD.matcher(lower).find() || AMD_IN_PROCESSOR.matcher(lower).find();
		return new Card(name, false, false, false, Math.max(0, memoryMb), integrated);
	}

	/** NVIDIA's vendor number, as Vulkan gives it. */
	public static final int NVIDIA = 0x10DE;

	/** RTX 40 and 50 series and later, desktop or laptop; the RTX PRO and Ada workstation cards. */
	private static final Pattern FRAME_GENERATION = Pattern.compile("rtx\\s*(pro\\s|\\d{4}\\s*ada|[4-9]\\d{3})");

	/**
	 * Whether a card of this name can have DLSS Frame Generation: an RTX 40-series card or newer. NVIDIA gives no
	 * feature to ask for, so it is known by name, as NVIDIA's own list gives them.
	 */
	public static boolean frameGenerationByName(String name) {
		return FRAME_GENERATION.matcher(name.toLowerCase(Locale.ROOT)).find();
	}

	/** Whether a card of this vendor and name can have DLSS: NVIDIA's RTX cards. */
	public static boolean dlssByName(int vendor, String name) {
		return vendor == NVIDIA && name.toLowerCase(Locale.ROOT).contains("rtx");
	}
}
