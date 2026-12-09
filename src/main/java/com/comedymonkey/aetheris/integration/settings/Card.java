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

	/**
	 * A discrete Intel Arc card (A380, B580, Pro B50): every other Intel chip is part of the processor, the Arc B390 and
	 * B370 of a laptop's processor among them.
	 */
	private static final Pattern INTEL_ARC_CARD = Pattern.compile("arc(\\(tm\\))?\\s+(pro\\s+)?(a\\d{2,3}|b[4-9]\\d{1,2})\\b");
	/** AMD's graphics that are part of the processor: named without a model ("Radeon Graphics"), or Vega with one or two digits. */
	private static final Pattern AMD_IN_PROCESSOR = Pattern.compile("radeon(\\(tm\\))?\\s+(graphics|vega\\s+\\d{1,2}\\b|r[357]\\s+graphics)");

	/**
	 * The card from what OpenGL says of it, for a mode that does not ask Vulkan (Aetheris - OpenGL) or a machine without
	 * it: its name and memory, and nothing that needs Vulkan. OpenGL does not say whether a chip is part of the
	 * processor, so that is told from the name.
	 *
	 * @param renderer OpenGL's name for the card (GL_RENDERER); NVIDIA's ends in the bus and the processor's instructions
	 *                 ("/PCIe/SSE2"), and Mesa's has its own name in front and the driver in brackets at the end, which
	 *                 are all left off (withoutDriver)
	 * @param memoryMb the card's own memory in megabytes, 0 when the driver does not say
	 */
	public static Card fromOpenGl(String renderer, long memoryMb) {
		String driverless = withoutDriver(renderer);
		int slash = driverless.indexOf('/');
		String name = (slash < 0 ? driverless : driverless.substring(0, slash)).trim();
		if (name.isEmpty())
			return NONE;
		String lower = name.toLowerCase(Locale.ROOT);
		boolean integrated = lower.contains("intel") && !INTEL_ARC_CARD.matcher(lower).find() || AMD_IN_PROCESSOR.matcher(lower).find();
		return new Card(name, false, false, false, Math.max(0, memoryMb), integrated);
	}

	/** What an Intel Mac's older drivers put after a card's name ("AMD Radeon Pro 560X OpenGL Engine"). */
	private static final String MAC_SUFFIX = " OpenGL Engine";

	/** What Mesa puts after a card's name: the driver, the chip and the compiler in brackets ("(radeonsi, navi22, LLVM 15.0.7)"). */
	private static final Pattern DRIVER_SUFFIX = Pattern.compile("\\s+\\((?!(r|tm)\\)$)[^()]*\\)$", Pattern.CASE_INSENSITIVE);

	/**
	 * A card's name without what the driver adds to it: Mesa's "Mesa " in front, and the driver in brackets at the end, as
	 * Mesa's OpenGL and Linux's Vulkan drivers give it. "Mesa Intel(R) UHD Graphics 630 (CFL GT2)" is "Intel(R) UHD Graphics
	 * 630" and "AMD Radeon RX 6700 XT (RADV NAVI22)" is "AMD Radeon RX 6700 XT". A (R) or (TM) at the end is kept.
	 * An Intel Mac's " OpenGL Engine" at the end is left off too.
	 */
	public static String withoutDriver(String name) {
		String trimmed = name.trim();
		if (trimmed.regionMatches(true, 0, "Mesa ", 0, 5))
			trimmed = trimmed.substring(5).trim();
		if (trimmed.regionMatches(true, Math.max(0, trimmed.length() - MAC_SUFFIX.length()), MAC_SUFFIX, 0, MAC_SUFFIX.length()))
			trimmed = trimmed.substring(0, trimmed.length() - MAC_SUFFIX.length()).trim();
		return DRIVER_SUFFIX.matcher(trimmed).replaceFirst("");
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
