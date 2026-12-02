// The bed far water lets through, which near water goes over into where the game's chunks end: the one rule for both
// (terrain/resolve.frag, farWater; terrain/forward.frag). Needs lib/lighting.glsl and lib/water.glsl first.

// The usual bed (WATER_BED) seen through {column} blocks of water, lit by what light there is as the water over it is
// ({lit}: the brightness of the water's lit colour over that of its colour), and graded by night as the water is,
// {away} blocks from the camera.
vec3 waterUsualBed(float column, float lit, float away) {
	return lookNight(lookNightWater(toScreen(toLinear(WATER_BED * exp(-column * WATER_ABSORPTION)) * min(lit / FAR_BED_DAYLIGHT, 1.0))), away);
}
