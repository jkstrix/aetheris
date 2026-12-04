package com.comedymonkey.aetheris.integration.settings;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * The graphics card, as the settings screen needs it: what it is called, and which of the engine's features it can have.
 * Made from what Vulkan says (ConfigStore.card, from gfx.vk.VulkanProbe); in the tests, by hand.
 *
 * @param name            the card's name as its driver gives it, empty when there is no Vulkan
 * @param rayTracing      the card traces rays and shares memory with OpenGL, which the engine's ray tracing needs both of
 * @param dlss            an NVIDIA RTX card on a system DLSS is shipped for
 * @param frameGeneration an RTX 40-series card or newer, which DLSS Frame Generation needs, on such a system
 * @param memoryMb        the card's own memory in megabytes (its largest heap of device memory), 0 when unknown
 * @param integrated      a graphics chip that is part of the processor, sharing the system's memory
 */
public record Card(String name, boolean rayTracing, boolean dlss, boolean frameGeneration, long memoryMb, boolean integrated) {
	/** No card known: nothing that needs one is offered. */
	public static final Card NONE = new Card("", false, false, false, 0, false);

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
