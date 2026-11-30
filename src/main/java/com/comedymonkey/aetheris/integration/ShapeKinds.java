package com.comedymonkey.aetheris.integration;

/**
 * Which of what a block entity's or an entity's renderer draws is a solid shape that stops light and is seen in a
 * mirror, by the name of the render type it is drawn with (integration.BlockEntityCapture, EntityCapture). Knows nothing
 * of the game but the names.
 */
final class ShapeKinds {
	private ShapeKinds() {}

	/**
	 * Whether what a render type of this name draws is a solid shape that stops light. Left out: what is light and not a
	 * thing (a beacon's beam, lightning, the dragon's rays, glowing eyes, the glint of an enchantment, a breeze's wind, a
	 * charged creeper's swirl), what lies on a surface and adds nothing to its shape (writing, the game's and NeoForge's
	 * own, which takes the game's place for some letters; the cracks of a block being broken, a shadow, a lead), and the
	 * surfaces of the End portal and gateway, whose looks are the engine's own and settled (lib/endvoid.glsl). Everything
	 * else drawn as quads is kept: a solid, cut-out or see-through part of a block entity or a creature alike. A type with
	 * no name is kept.
	 */
	static boolean castsShadow(String name) {
		if (name == null)
			return true;
		return !(name.equals("beacon_beam") || name.equals("end_portal") || name.equals("end_gateway") || name.equals("lightning") || name.startsWith("dragon_rays")
			|| name.startsWith("text") || name.startsWith("neoforge_text") || name.contains("glint") || name.equals("eyes") || name.equals("breeze_eyes")
			|| name.equals("energy_swirl") || name.equals("breeze_wind") || name.equals("crumbling") || name.equals("entity_shadow") || name.equals("leash") || name.equals("water_mask"));
	}
}
