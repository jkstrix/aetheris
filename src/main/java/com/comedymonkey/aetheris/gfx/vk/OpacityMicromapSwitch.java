package com.comedymonkey.aetheris.gfx.vk;

/**
 * Whether opacity micromaps are used (review LMP7 and RT-A6; trace.OpacityMicromaps): {@code -Daetheris.opacityMicromaps=true},
 * off by default. Read once, when the Vulkan device is made (VulkanDevice asks for the extension and its feature only
 * with it on, and only where the card offers them) and when the tracer's scene is. With it off nothing of them is made
 * or asked for, the ray shader is the one shipped, and everything is as it was. Here, beside the device, because the
 * device asks for them and the tracer's package is above it (review TD16); it is a class of its own so that it is read
 * when first asked for, as before, and not whenever the device's class is loaded.
 * <p>
 * <b>No longer held off</b> (the owner, 2026-12-05). They were, from 2026-12-03, behind a second switch
 * ({@code -Daetheris.opacityMicromaps.unsafe}), while the graphics device was lost about two seconds after the micromaps
 * were attached and traversed: every build and attach had left {@code usageCountsCount} at 0
 * (docs/engineering-work-list.md, item 16). That switch is gone and is not read.
 */
public final class OpacityMicromapSwitch {
	/** Whether they are on. */
	public static final boolean ON = asked();

	private OpacityMicromapSwitch() {}

	private static boolean asked() {
		return Boolean.getBoolean("aetheris.opacityMicromaps");
	}
}
