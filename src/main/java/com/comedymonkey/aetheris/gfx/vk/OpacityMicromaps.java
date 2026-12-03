package com.comedymonkey.aetheris.gfx.vk;

/**
 * Opacity micromaps for the terrain's quads with holes (review LMP7 and RT-A6, work list item 16): the holes of the
 * atlas's textures stored on the triangles of the bottom-level structures (VK_EXT_opacity_micromap), so that the card
 * settles for itself where a ray meets a leaf's solid middle or one of its holes, and asks the ray shader only at the
 * edges between the two.
 */
final class OpacityMicromaps {
	/**
	 * Whether opacity micromaps are used: {@code -Daetheris.opacityMicromaps=true}, off by default. Read once, when the
	 * Vulkan device is made (VulkanDevice asks for the extension and its feature only with it on, and only where the card
	 * offers them). With it off nothing of them is made or asked for, and everything is as it was.
	 */
	static final boolean ON = Boolean.getBoolean("aetheris.opacityMicromaps");

	private OpacityMicromaps() {}
}
