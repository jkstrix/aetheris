package com.comedymonkey.aetheris.gfx.vk;

/**
 * Whether opacity micromaps are used (review LMP7 and RT-A6; trace.OpacityMicromaps): on wherever the card builds them
 * (the owner, 2026-12-05), and {@code -Daetheris.opacityMicromaps=false} switches them off. Read once, when the Vulkan
 * device is made (VulkanDevice asks for the extension and its feature only with it on, and only where the card offers
 * them) and when the tracer's scene is. With it off, or on a card that does not offer them, nothing of them is made or
 * asked for, the ray shader is the one without them, and everything is as it was. Here, beside the device, because the
 * device asks for them and the tracer's package is above it (review TD16); it is a class of its own so that it is read
 * when first asked for, and not whenever the device's class is loaded.
 * <p>
 * They were held off from 2026-12-03 to 2026-12-05, behind this switch and a second
 * ({@code -Daetheris.opacityMicromaps.unsafe}, gone and not read), while the graphics device was lost about two seconds
 * after the micromaps were attached and traversed: every build and attach had left {@code usageCountsCount} at 0
 * (docs/engineering-work-list.md, item 16). They have run on one card and driver (an RTX 5090, 621.40).
 */
public final class OpacityMicromapSwitch {
	/** Whether they are on. */
	public static final boolean ON = asked();

	private OpacityMicromapSwitch() {}

	private static boolean asked() {
		return !"false".equalsIgnoreCase(System.getProperty("aetheris.opacityMicromaps"));
	}
}
