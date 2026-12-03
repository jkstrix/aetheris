package com.comedymonkey.aetheris.gfx.vk;

/**
 * Whether opacity micromaps are used (review LMP7 and RT-A6; trace.OpacityMicromaps): {@code -Daetheris.opacityMicromaps=true},
 * off by default. Read once, when the Vulkan device is made (VulkanDevice asks for the extension and its feature only
 * with it on, and only where the card offers them) and when the tracer's scene is. With it off nothing of them is made
 * or asked for, the ray shader is the one shipped, and everything is as it was. Here, beside the device, because the
 * device asks for them and the tracer's package is above it (review TD16); it is a class of its own so that it is read
 * when first asked for, as before, and not whenever the device's class is loaded.
 * <p>
 * <b>Held off until after the first release</b> (the owner, 2026-12-03): on the RTX 5090 the graphics device is lost
 * about two seconds after the micromaps are attached and traversed (docs/engineering-work-list.md, LMP7/RT-A6, for what
 * was found). Asked for, they stay off and say so once in the log, so the switch can never cost the device.
 * {@code -Daetheris.opacityMicromaps.unsafe=true} as well lets them on, for resuming the work.
 */
public final class OpacityMicromapSwitch {
	/** Whether they are on. */
	public static final boolean ON = asked();

	private OpacityMicromapSwitch() {}

	private static boolean asked() {
		if (!Boolean.getBoolean("aetheris.opacityMicromaps"))
			return false;
		if (Boolean.getBoolean("aetheris.opacityMicromaps.unsafe"))
			return true;
		org.slf4j.LoggerFactory.getLogger("Aetheris").warn("Opacity micromaps are held off until after the first release: the device is lost when they are traced on this "
			+ "driver (-Daetheris.opacityMicromaps.unsafe=true lets them on, for working on them)");
		return false;
	}
}
