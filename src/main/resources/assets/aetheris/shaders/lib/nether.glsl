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
// with every face shaded alike that is most of what makes the Nether look flat and bright. Some of that floor is taken
// away, and what is kept is warmer. And the Nether's ground glows faintly with a light of its own (netherGlow), so no
// surface ever goes near black and netherrack always reads, dim and moody, even far from any lava or torch (the owner,
// 2026-12-03: "not too dark as you can't see, netherrack does faintly glow after all"; 2026-12-04, of a tunnel nearly
// black at the first floor of a third: "Netherrack should glow slightly so you should never be in the pitch black"). A
// creature past lava's light still reads as a shape, and by its own glow where it has one (integration.CreatureLights).
const float NETHER_FLOOR_TAKEN = 0.4;
const vec3 NETHER_FLOOR_GLOW = vec3(1.20, 0.88, 0.75);
// The ground's own glow: how much light it gives itself, as a share of plain light (the Nether's red stone the most,
// netherrack, nether bricks, crimson nylium; other ground half as much), and its warm colour.
const float NETHER_GLOW = 0.22, NETHER_GLOW_OTHER = 0.5;
const vec3 NETHER_GLOW_TINT = vec3(1.15, 0.85, 0.75);
// Set by the lighting pass for the terrain it lights (terrain/resolve.frag): the ground glows, and nothing else does (not
// the creatures and things the relight lights, nor far water).
bool netherOwnGlow = false;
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

// The light a surface of the Nether's ground gives itself, from its own colour (linear): a faint warm glow, the most for
// the red stone the Nether is made of (red well over green and blue). With Night Vision it goes as the darkness does
// (uNether.y), so the picture is then the game's own.
vec3 netherGlow(vec3 albedo) {
	if (!netherOwnGlow)
		return vec3(0.0);
	float red = smoothstep(0.25, 0.6, (albedo.r - max(albedo.g, albedo.b)) / max(albedo.r, 1.0e-3));
	return albedo * NETHER_GLOW_TINT * (NETHER_GLOW * mix(NETHER_GLOW_OTHER, 1.0, red) * uNether.y);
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

#ifdef NETHER_HEAT
// ---- N2. The heat volume (terrain.HeatVolume, nether/heat.comp)
//
// A grid round the camera, in cells of two blocks, 128 by 48 by 128 of them, laid out flat as 48 levels of 128 by 128 in
// eight columns and six rows: for each cell of air, the lava light that reaches it (x) and how hot it is (y), each 0 to 1.
// Read between cells: across and along by the card's own blending within a level, up between two levels here.
layout(binding = 26) uniform sampler2D uNetherHeat;

vec2 netherHeatLevel(vec2 across, float level) {
	vec2 tile = vec2(mod(level, 8.0), floor(level / 8.0)) * 128.0;
	return textureLod(uNetherHeat, (tile + clamp(across, 0.0, 127.0) + 0.5) / vec2(1024.0, 768.0), 0.0).rg;
}

// The heat volume at a place relative to the camera; nothing outside its window, or while it holds nothing yet.
vec2 netherHeat(vec3 place) {
	if (uNether.z < 0.5)
		return vec2(0.0);
	vec3 cell = (place + uCameraFraction.xyz - uNetherVolume.xyz) * 0.5 - 0.5;
	if (any(lessThan(cell, vec3(-0.5))) || any(greaterThan(cell, vec3(127.5, 47.5, 127.5))))
		return vec2(0.0);
	float level = clamp(floor(cell.y), 0.0, 46.0);
	return mix(netherHeatLevel(cell.xz, level), netherHeatLevel(cell.xz, level + 1.0), clamp(cell.y - level, 0.0, 1.0));
}
#endif

#ifdef NETHER_GRADE
// ---- N7. The Nether's grade
//
// A grade for the Nether in the look (with the look's amount, uLook.x): the blacks pulled towards maroon and purple-black,
// the mid-tones a little less saturated, the highlights kept warm. It is laid on where the float scene is made the finished
// picture, the last thing done to it (lib/screen_fit.glsl's screenFit, in util/fit.frag and in foreign/take_back.frag's
// finishing, both built with NETHER_GRADE): nothing reads the picture back as light after that, so it needs no undoing,
// and every pass before it is as it was. (With the float scene not holding light, -Daetheris.sceneLight=false, it is not
// laid on at all.) Not on lava: a pixel the G-buffer marks as lava keeps its approved colours exactly (netherUngraded). And
// it is the identity in the brightest tones, so lava's white-hot glow, in bloom round lava too, keeps lava's colour.
// the G-buffer's light levels, whose mark says where lava is (TextureUnits.Fit.NETHER_LIGHT, TakeBack.NETHER_LIGHT)
layout(binding = 2) uniform sampler2D uNetherLight;
// What the grade does: the colour the darkest tones are pulled towards, as a share of their own brightness and a little
// beside; how much colour the mid-tones lose; the warmth the highlights keep.
const vec3 NETHER_GRADE_DARK = vec3(1.25, 0.72, 1.05), NETHER_GRADE_LIFT = vec3(0.012, 0.002, 0.008);
const float NETHER_GRADE_MUTED = 0.15;
const vec3 NETHER_GRADE_WARM = vec3(1.03, 1.0, 0.95);
// Set by the pass for a pixel of lava, which the grade leaves as it is.
bool netherUngraded = false;

// Whether the pixel at {pixel} is lava, by the G-buffer's mark (the shimmer's).
bool netherLavaAt(ivec2 pixel) {
	return texelFetch(uNetherLight, pixel, 0).z > 0.998;
}

// A finished colour, graded for the Nether.
vec3 netherGrade(vec3 s) {
	float amount = uLook.x;
	if (amount <= 0.0 || netherUngraded)
		return s;
	float bright = dot(s, vec3(0.299, 0.587, 0.114));
	// the blacks towards maroon and purple-black: the darkest tones take that hue at their own brightness, and a breath of it
	float dark = 1.0 - smoothstep(0.0, 0.18, bright);
	vec3 g = mix(s, bright * NETHER_GRADE_DARK, 0.35 * dark * dark) + NETHER_GRADE_LIFT * dark * dark;
	// the mid-tones a little less saturated
	float middle = smoothstep(0.06, 0.25, bright) * (1.0 - smoothstep(0.45, 0.75, bright));
	g = mix(g, vec3(dot(g, vec3(0.299, 0.587, 0.114))), NETHER_GRADE_MUTED * middle);
	// the highlights kept warm, and the very brightest left as they are
	float high = smoothstep(0.45, 0.7, bright) * (1.0 - smoothstep(0.8, 0.95, bright));
	g *= mix(vec3(1.0), NETHER_GRADE_WARM, high);
	return mix(s, clamp(g, 0.0, 1.0), amount);
}
#endif
