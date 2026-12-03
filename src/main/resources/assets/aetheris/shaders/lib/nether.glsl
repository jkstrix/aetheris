// The Nether's atmosphere (work list O4; docs/analysis/2026-12-03-nether-atmosphere-plan.md; terrain.NetherAtmosphere):
// what its parts share. Included at the end of lib/terrain_frame.glsl when a pass is built with NETHER, which only the
// passes' Nether variants are; they are drawn only in the Nether, and only while the setting Nether Atmosphere is on.
// Every other build of every pass is without it, and is the text it was before (terrain.NetherAtmosphereTest). Each part
// is asked for by a name of its own (NETHER_DARK and so on), given only while its switch is on.
//
// Lava is the thing not to touch (the owner, 2026-12-03: "Its very important the nether does not change the lava pattern
// on top of for falling lava"). Nothing here moves lava's pixels, recolours them, lays anything over them near the eye
// or changes their brightness on the screen: each part knows lava by the G-buffer's mark (light given off above 0.998,
// the mark the heat shimmer already skips it by) and leaves it as it is.

// Whether a light-giving block in the list of lights is lava, from its blue, where its marks ride in steps of 8
// (integration.terrain.McTerrainSource): 8 for a light that wavers, and nothing of a portal's (16), a beacon's (32), an
// End portal's (64) or an added light's (128 and up).
bool netherMolten(float blue) {
	int marks = int(floor(blue / 8.0));
	return (marks & 8) != 0 && marks < 16;
}

#ifdef NETHER_DARK
// ---- N1. Darkness and lava light
//
// The game's lightmap in the Nether has a floor: its ambient light leaves every place no light reaches a flat grey, and
// with every face shaded alike that is most of what makes the Nether look flat and bright. Most of that floor is taken
// away, and what is kept is netherrack's own faint glow, a dull warm red, so nothing is wholly unseen (the owner,
// 2026-12-03: "not too dark as you can't see, netherrack does faintly glow after all"). A creature past lava's light
// still reads as a shape against it, and by its own glow where it has one (integration.CreatureLights).
const float NETHER_FLOOR_TAKEN = 0.65;
const vec3 NETHER_FLOOR_GLOW = vec3(1.30, 0.80, 0.62);
// Block light falls away faster than the game's levels have it: what is above the floor is taken by this power of the
// level's share of full light, so it is bright near a light and goes quickly past it.
const float NETHER_FALLOFF = 1.5;
// What the air takes out of lava's light for each block it travels, of red, green and blue: blue and green first, so
// lava's light turns from gold to orange to red as it goes, the colour bleeding the brief asks for, from one constant.
const vec3 NETHER_ABSORB = vec3(0.0, 0.035, 0.09);

// The game's block light at a place (as light, from its lightmap), with the floor taken down and the light above it
// falling away faster: {none} is the lightmap with no light at all, {level} the game's block light, 0 to 15. With Night
// Vision the darkness goes as the game's own effect lifts the dark (uNether.y).
vec3 netherDarkBlocks(vec3 fromBlocks, vec3 none, float level) {
	float dark = uNether.y;
	if (dark <= 0.0)
		return fromBlocks;
	vec3 above = max(fromBlocks - none, vec3(0.0)) * pow(clamp(level / 15.0, 0.0, 1.0), NETHER_FALLOFF);
	vec3 kept = none * (1.0 - NETHER_FLOOR_TAKEN) * NETHER_FLOOR_GLOW;
	return mix(fromBlocks, kept + above, dark);
}

// How much more quickly lava's light falls away with distance in the Nether than a lamp's usual 1 / (1 + 0.08 d²): it is
// intense close by and gone past it.
float netherLavaReach(float away) {
	return mix(1.0, 1.0 / (1.0 + 0.03 * away * away), uNether.y);
}

// What is left of lava's light, of red, green and blue, after {away} blocks of the Nether's air.
vec3 netherBleed(float away) {
	return exp(-NETHER_ABSORB * away);
}
#endif
