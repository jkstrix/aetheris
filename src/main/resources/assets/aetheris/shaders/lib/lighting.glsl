// The engine's lighting, shared by the pass that lights solid terrain from the G-buffer (terrain/resolve.frag) and the
// pass that draws blended terrain (terrain/forward.frag). Needs lib/terrain_frame.glsl first, and these samplers
// declared by the shader that includes it: uLightmap (the game's lightmap), uShadowNear and uShadowWide (the sun's
// shadow maps) and uLightShadows (the light sources' shadow pictures), those three as sampler2DShadow; and uLightCells
// (the grid the light sources are sorted into). The far lamps' two textures it declares itself, at units 17 and 18,
// which none of those shaders uses for anything else.

#include "lib/sky.glsl"
#include "lib/clouds.glsl"
#include "lib/lava.glsl"
#include "lib/light_pictures.glsl"
#include "lib/lamp_marks.glsl"

const float PI = 3.14159265359;
// How bright the finished picture is made before it is fitted to the screen's range, and how much of the sky's share of
// the game's light is kept as light from all round. Both follow how bright the sun or moon is (TerrainRenderer): by day
// the picture is turned down to make room for sunlight and the sky's share is halved, the sun being lit separately; by
// night neither is, or the game's already dark light levels would be crushed to black.
#define EXPOSURE uTime.z
#define SKY_FILL uTime.w

vec3 toLinear(vec3 c) {
	return pow(c, vec3(2.2));
}

// The game's lightmap with no light at all, and with full block light and no sky, as light: the same for every pixel. A
// pass drawn with lib/fullscreen.vert built with LIGHTMAP_ENDS has them from there, worked out by the same sums once for
// the whole frame (review SH6); any other works them out here.
#ifdef LIGHTMAP_ENDS
flat in vec3 vLightmapNone, vLightmapFull;
vec3 lightmapNone() {
	return vLightmapNone;
}
vec3 lightmapFull() {
	return vLightmapFull;
}
#else
vec3 lightmapNone() {
	return toLinear(lightmapColor(uLightmap, vec2(0.0)).rgb);
}
vec3 lightmapFull() {
	return toLinear(lightmapColor(uLightmap, vec2(240.0, 0.0)).rgb);
}
#endif

// Fits bright values into the screen's range: dim values are left as they are and bright ones are eased up to white.
// (A film-like curve was used first. It deepens darks and lifts mid-tones, and measured against vanilla from the same
// spot it made the picture a fifth to a third brighter in the middle and up to half darker at the dark end.)
vec3 toScreen(vec3 c) {
	c = 1.0 - exp(-c * EXPOSURE);
	return lookGrade(pow(c, vec3(1.0 / 2.2)));
}
#ifdef SCENE_LIGHT
// Where the float scene holds light (review SH15, stage 2): the light last fitted to the screen as the colour of the
// surface a pass is drawing, before the curve (set by lit, and by lib/reflection.glsl's overMirrored), for what of it is
// above what the screen can show to be kept beside the finished colour (lib/screen_fit.glsl, sceneLight). Nought where
// the pass fitted none.
vec3 sceneCore = vec3(0.0);
#endif

// What a surface reflects seen straight on, from LabPBR's code. For a metal this is its colour and it scatters no
// light; 230 to 237 name metals whose colours are given here as approximations, and anything above takes the texture's.
vec3 reflectance(float code, vec3 albedo, out bool metal) {
	int value = int(code * 255.0 + 0.5);
	metal = value >= 230;
	if (!metal)
		return vec3(code);
	switch (value) {
		case 230: return vec3(0.56, 0.57, 0.58); // iron
		case 231: return vec3(1.00, 0.71, 0.29); // gold
		case 232: return vec3(0.91, 0.92, 0.92); // aluminium
		case 233: return vec3(0.55, 0.55, 0.55); // chrome
		case 234: return vec3(0.95, 0.64, 0.54); // copper
		case 235: return vec3(0.63, 0.63, 0.66); // lead
		case 236: return vec3(0.67, 0.64, 0.59); // platinum
		case 237: return vec3(0.95, 0.93, 0.88); // silver
		default: return albedo;
	}
}

// How much of the sun's light reaches a point past other blocks, 0 to 1, and in y how far the point is towards the edge
// of that shadow map (0 well inside, 1 at the edge and beyond). The map is read at sixteen places spread evenly over a
// disc two and a half texels in radius, each read already blended over four texels, so a shadow's edge is a few texels
// soft and the map's own grid does not show in it.
// A further nudge of the place a shadow is looked up from, set by a pass for surfaces that would otherwise shade
// themselves (plants: a plant's own cards are in the shadow map).
vec3 shadowNudge = vec3(0.0);

// How much of the sun's own light is left when it reaches the surface being lit, 1 in air. Set by a pass for a surface
// under water seen from under water (terrain/resolve.frag): most of the sun's light there is scattered by the water on
// the way down and arrives from all round, not as a beam.
float sunThroughWater = 1.0;

// Sunlight that has bounced off something near by and arrives here, as rays found it (shaders/trace/bounce.frag);
// nothing where no rays were sent. Set by the pass that has such an answer.
#ifdef GL41
// (OpenGL 4.1 has no rays: there the rays' answers below are constants, so that what would read them is not built. A
// Mac's driver spends the time of what is under a test on every pixel whether or not the test passes; measured on an
// Apple M5, plain ground filling the screen at 1708x960, 56 frames a second with the readings in terrain/resolve.frag
// and 85 without)
const vec3 tracedBounce = vec3(0.0);
#else
vec3 tracedBounce = vec3(0.0);
#endif

// Whether the way the surface's face points is not known at this pixel: on an outline, where it was worked out from the
// positions of neighbouring pixels on different surfaces. The light from all round is then not darkened for the surface's
// tilt, which would be a tilt from a direction that is no face's. Set by the pass that knows (terrain/resolve.frag,
// review SH2).
bool faceUnknown = false;

// How much of the sun's light reaches this pixel past the terrain, as rays have found it (terrain.SunTracer), or less
// than nothing when no ray was sent and the shadow maps are to be read. Set by the pass that has such an answer.
#ifdef GL41
const float tracedSun = -1.0;
#else
float tracedSun = -1.0;
#endif
// how near the pixel is to a Nether portal, 0 to 1: the daylight there is dimmed (set as the lights are gone through)
float riftShade = 0.0;
// the colour stained glass gave the sun's light on its way to the pixel; white where rays were not sent
#ifdef GL41
const vec3 tracedSunTint = vec3(1.0);
#else
vec3 tracedSunTint = vec3(1.0);
#endif
// and the light of the lamps that reach it and are not listed below: the mean of what glass made of theirs
#ifdef GL41
const vec3 tracedLampTint = vec3(1.0);
#else
vec3 tracedLampTint = vec3(1.0);
#endif

// The lamps whose light came to this pixel through stained glass, each with its own colour (gfx.vk.TracedSun, the
// lamps' colours' image; open item RT18): how many, and for each its number in the list of lights in the low six bits
// and how much of red, green and blue glass took out of its light above them, 0 to LAMP_STEPS in five bits each. The
// tracer has the same numbers. Set with tracedLights by the pass that has them.
const uint LAMPS_LISTED = 3u, LAMP_ENTRY_BITS = 21u, LAMP_STEPS = 31u, LAMPS_LISTED_SHIFT = 21u;
uint tracedLampsListed = 0u;
uint tracedLampEntries[LAMPS_LISTED] = uint[LAMPS_LISTED](0u, 0u, 0u);

// Lamp k of those listed, from the image's two numbers: its bits begin at bit LAMP_ENTRY_BITS * k of the sixty-four,
// as the tracer put them there.
uint lampEntry(uvec2 words, uint k) {
	uint bit = k * LAMP_ENTRY_BITS;
	uint entry = bit < 32u ? words.x >> bit : 0u;
	if (bit + LAMP_ENTRY_BITS > 32u)
		entry |= bit >= 32u ? words.y >> (bit - 32u) : words.y << (32u - bit);
	return entry & ((1u << LAMP_ENTRY_BITS) - 1u);
}

// Which light sources' light reaches this pixel past the terrain, as rays have found it: a bit for each of the first 63
// in the list (twenty-one in each number), and whether there is such an answer. Set by the pass that has one.
uvec3 tracedLights = uvec3(0u);
#ifdef GL41
const bool tracedLightsKnown = false;
#else
bool tracedLightsKnown = false;
#endif

// (the same from the eight pixels round this one, for softening: set with tracedLights, or left as nothing)
uvec3 tracedAround[8] = uvec3[8](uvec3(0u), uvec3(0u), uvec3(0u), uvec3(0u), uvec3(0u), uvec3(0u), uvec3(0u), uvec3(0u));

// The lamps' traced reach steadied over time (trace/lamps.comp), where there is such an answer: for each of red, green
// and blue, the share of the light the lamps rays are asked about would give this place directly that does reach it;
// alpha 1 where it holds. Set by the pass that has one. With it, those lamps' light is worked out as if it arrived, and
// the sum taken down by this share; their answers one by one (tracedLight) are not read.
#ifdef GL41
const vec4 tracedLampsSteady = vec4(0.0);
#else
vec4 tracedLampsSteady = vec4(0.0);
#endif

// Where the tracer asked each pixel about half the lamps, in turn (uRayShares.x 2; a setting, off by default:
// docs/phases/15-cost-of-the-frames-rays.md): whether it did this frame, which half this pixel asked about (lamp i where
// i + tracedLampsParity is even), and for the other half the answers of the pixel beside, in the next column, which asked
// about them: its lamps' bits, its lamps glass coloured and the mean colour of the rest. Set with tracedLights.
#ifdef GL41
const bool tracedLampsHalved = false;
#else
bool tracedLampsHalved = false;
#endif
int tracedLampsParity = 0;
uvec3 tracedLightsBeside = uvec3(0u);
uint tracedLampsListedBeside = 0u;
uint tracedLampEntriesBeside[LAMPS_LISTED] = uint[LAMPS_LISTED](0u, 0u, 0u);
vec3 tracedLampTintBeside = vec3(1.0);

// Whether this pixel's rays asked about light i (every light they are asked about, unless they asked about half).
bool tracedAskedHere(int i) {
	return i >= 63 || !tracedLampsHalved || ((i + tracedLampsParity) & 1) == 0;
}

float tracedLight(int i) {
	if (i >= 63)
		return 1.0;
	int word = i / 21;
	uint bit = uint(i % 21);
	float around = 0.0;
	for (int n = 0; n < 8; n++)
		around += float(tracedAround[n][word] >> bit & 1u);
	uvec3 answered = tracedAskedHere(i) ? tracedLights : tracedLightsBeside;
	return float(answered[word] >> bit & 1u) * 0.2 + around * 0.1;
}

// The colour stained glass gave light i's light on its way here: its own where it is listed, else the mean for the
// rest. (A lamp is listed only where its own ray reached this pixel; one listed whose ray the pixel's bits say did not
// reach it is not believed, and takes the mean.) A light this pixel's rays did not ask about takes the colour the pixel
// beside found for it, by the same rule.
vec3 tracedLampColour(int i) {
	if (!tracedAskedHere(i)) {
		if (i < 63 && (tracedLightsBeside[i / 21] >> uint(i % 21) & 1u) != 0u)
			for (uint k = 0u; k < tracedLampsListedBeside; k++) {
				uint entry = tracedLampEntriesBeside[k];
				if ((entry & 63u) == uint(i))
					return 1.0 - vec3(entry >> 6 & 31u, entry >> 11 & 31u, entry >> 16 & 31u) / float(LAMP_STEPS);
			}
		return tracedLampTintBeside;
	}
	if (i < 63 && (tracedLights[i / 21] >> uint(i % 21) & 1u) != 0u)
		for (uint k = 0u; k < tracedLampsListed; k++) {
			uint entry = tracedLampEntries[k];
			if ((entry & 63u) == uint(i))
				return 1.0 - vec3(entry >> 6 & 31u, entry >> 11 & 31u, entry >> 16 & 31u) / float(LAMP_STEPS);
		}
	return tracedLampTint;
}

vec2 castShadow(sampler2DShadow map, mat4 toShadow, vec3 position, vec3 faceNormal) {
	// Looked up a little way off the surface, for the same reason the map is drawn with a bias. Off along the face
	// itself: the normal map's direction changes from pixel to pixel and would make the shadow's edge follow it.
	vec4 clip = toShadow * vec4(position + faceNormal * 0.03 + shadowNudge, 1.0);
	float edge = smoothstep(0.85, 1.0, max(max(abs(clip.x), abs(clip.y)), abs(clip.z)));
	if (edge >= 1.0)
		return vec2(1.0, 1.0);
	vec3 place = clip.xyz * 0.5 + 0.5;
	// (the map's own size: with rays, the sun's maps traced by rays are read here in the drawn maps' place, and are
	// smaller)
	float texel = 1.0 / float(textureSize(map, 0).x);

	// Each of the sixteen places is somewhere else on the face, and the face is at a different depth there: the lower
	// the sun, the more different. Comparing them all with the depth at the middle makes a face shade itself in
	// streaks. So the face's own slope in the map is worked out, and each place is compared with the face's depth at
	// that place. (The face's direction as the map measures it: the map's axes are square to one another but scaled
	// differently, so each component is divided by its axis's scale twice.)
	mat3 toMap = mat3(toShadow);
	vec3 across = vec3(toMap[0][0], toMap[1][0], toMap[2][0]), up = vec3(toMap[0][1], toMap[1][1], toMap[2][1]),
		away = vec3(toMap[0][2], toMap[1][2], toMap[2][2]);
	vec3 inMap = vec3(dot(faceNormal, across) / dot(across, across), dot(faceNormal, up) / dot(up, up), dot(faceNormal, away) / dot(away, away));
	// depth gained per unit moved across and up the map; a face turned to the sun has inMap.z below zero
	vec2 slope = -inMap.xy / min(inMap.z, -1.0e-6);
	// a face nearly edge-on to the sun slopes without limit; it is all but unlit anyway, so the slope is held
	float steepest = 0.004 / (3.5 * texel);
	slope = clamp(slope, -steepest, steepest);

	// Sixteen places on Vogel's spiral: each a golden angle on from the last, at a radius that keeps them evenly dense.
	// Every other one is read first, eight spread over the whole disc from its middle to its rim. Nearly every pixel is
	// wholly in the light or wholly out of it, and those eight agree: the answer is theirs. Only where they differ, at a
	// shadow's edge, are the other eight read, and the answer is then all sixteen's, as it always was.
	float lit = 0.0;
	for (int i = 1; i < 16; i += 2) {
		float angle = float(i) * 2.39996323;
		float radius = sqrt((float(i) + 0.5) / 16.0) * 2.5 * texel;
		vec2 offset = vec2(cos(angle), sin(angle)) * radius;
		lit += texture(map, vec3(place.xy + offset, place.z + dot(slope, offset)));
	}
	if (lit <= 0.0 || lit >= 8.0)
		return vec2(lit / 8.0, edge);
	for (int i = 0; i < 16; i += 2) {
		float angle = float(i) * 2.39996323;
		float radius = sqrt((float(i) + 0.5) / 16.0) * 2.5 * texel;
		vec2 offset = vec2(cos(angle), sin(angle)) * radius;
		lit += texture(map, vec3(place.xy + offset, place.z + dot(slope, offset)));
	}
	return vec2(lit / 16.0, edge);
}

// Whether lights from outside the engine that something else also draws on what the game and other mods draw (a Veil
// light whose drawing Veil keeps: terrain.AddedLights.SHARED) are added here. The pass that relights those pixels turns
// this off, so that such a light is not added to them twice.
bool sharedLightsFall = true;

// ---- the far lamps (docs/phases/16-far-lamps.md)
//
// Every light within the setting Lamp Distance that is not one of the lights above (uLightPlace: at most 63, chosen near
// the camera, with rays or shadow pictures) is a far lamp, lit without rays: the same colour, falloff, aim and pool as the
// lights above, with what stops its light taken from the game's light level at the surface (directBlockLight's "agrees":
// a place much darker than this lamp alone would make it is behind something), as every lamp was lit before there were
// rays. They are sorted into a grid of their own (terrain.FarLamps): bricks of 16 blocks, a brick that no more than eight
// lamps reach listing them all, and a crowded one holding 64 cells of 4 blocks, each listing the eight lamps that matter
// most in it. uFarGridMap holds, as whole numbers in floats four to a texel, first the bricks (0 for none; for a brick that
// lists its lamps, one more than its list's word; for a crowded one, less than nought, minus one more than its place among
// the crowded), then from uFarGrid.w the crowded bricks' cells (each a list's word), then from uFarShape.w the lists (one
// more than each lamp's number: the far lamps first, then a nought, then any of the lights above, sorted again on the CPU
// whenever one changes kind). A list's word is where it begins among the lists, in texels, times 16, plus how many places
// it has (one more than it has lamps, for the nought). uFarLampMap holds two texels a lamp: where it is
// from the grid's corner and its reach (written negative while the lamp is one of the lights above, nought while it is
// left out), then its colour and marks exactly as uLightColor carries them and the light level of the block an added
// light stands at (uLightPair's). Bound only while uFarShape says there is a grid.
layout(binding = 17) uniform sampler2D uFarGridMap;
layout(binding = 18) uniform sampler2D uFarLampMap;

// A far lamp's light shown in a false colour (prop aetheris.farLampsShown), and the far rule's part of a light above that is
// being handed over (lampHandOver), so the card can show which lamps are which.
const vec3 FAR_SHOWN = vec3(1.0, 0.1, 0.9), HANDED_SHOWN = vec3(0.1, 1.0, 0.2);

// Texel n of one of the far lamps' textures, which are 4096 texels wide (terrain.FarLamps.TEXELS_WIDE).
vec4 farTexel(sampler2D map, int n) {
	return texelFetch(map, ivec2(n & 4095, n >> 12), 0);
}

// The far lamps listed in the cell a place is in: how many (0 outside the grid, or in a brick or cell no lamp reaches),
// and in start the texel their list begins at.
int farCellList(vec3 position, out int start) {
	start = 0;
	if (uFarShape.x < 0.5)
		return 0;
	vec3 inGrid = position - uFarGrid.xyz;
	ivec3 brick = ivec3(floor(inGrid / 16.0)), bricks = ivec3(uFarShape.xyz + 0.5);
	if (any(lessThan(brick, ivec3(0))) || any(greaterThanEqual(brick, bricks)))
		return 0;
	int b = (brick.z * bricks.y + brick.y) * bricks.x + brick.x;
	float word = farTexel(uFarGridMap, b >> 2)[b & 3];
	int entry;
	if (word > 0.5) {
		// a brick no more than eight lamps reach lists them all (each lamp's own reach is asked after)
		entry = int(word + 0.5) - 1;
	} else if (word < -0.5) {
		// a crowded brick has cells of its own, 64 from its place among those that have them
		ivec3 cell = clamp(ivec3(floor(inGrid * 0.25)) - brick * 4, ivec3(0), ivec3(3));
		int c = (int(-word + 0.5) - 1) * 64 + (cell.z * 4 + cell.y) * 4 + cell.x;
		entry = int(farTexel(uFarGridMap, int(uFarGrid.w + 0.5) + (c >> 2))[c & 3] + 0.5);
	} else {
		return 0;
	}
	start = int(uFarShape.w + 0.5) + (entry >> 4);
	return entry & 15;
}

#ifdef FAR_SHADOWS
// The far shadow map: everything far terrain holds, as the sun sees it, out to far terrain's whole reach
// (far/render/FarTerrainRenderer.updateShadow). Its texels are most of a block across: it is for a tree's shadow on the
// ground beside it and a mountain's across a valley, seen from far off. The pass that lights the G-buffer has it, and
// with -Daetheris.farShadowsWaterEntities the blended pass and the relight of creatures (TerrainRenderer.withFarShadows),
// each at a unit it does not use for anything else (FAR_SHADOW_UNIT; 13 unless it says).
#ifndef FAR_SHADOW_UNIT
#define FAR_SHADOW_UNIT 13
#endif
layout(binding = FAR_SHADOW_UNIT) uniform sampler2DShadow uShadowFarMap;
#endif
// The way the surface being lit points, for the far shadow map; set by surfaceLight.
vec3 farShadowNormal = vec3(0.0, 1.0, 0.0);

// How much of the sun's light reaches a point by the far shadow map, 0 to 1; or `otherwise` where there is no such map
// or the point is outside it. With a lift, only what stands more than that many blocks from the point towards the sun
// shades it (see sunArrives, FAR_SHADOWS_NEAR).
float farShadow(vec3 position, float otherwise, float lift);
float farShadow(vec3 position, float otherwise) {
	return farShadow(position, otherwise, 0.0);
}
float farShadow(vec3 position, float otherwise, float lift) {
#ifdef FAR_SHADOWS
	if (uShadowFar.x < 0.5)
		return otherwise;
	// Looked up from most of a texel off the surface. Off along the block's own face: the world is blocks, and a
	// direction taken from a normal map, or worked out across the edge of something, would scatter the lookups.
	vec3 size = abs(farShadowNormal);
	vec3 face = size.y >= size.x && size.y >= size.z ? vec3(0.0, sign(farShadowNormal.y), 0.0)
		: size.x >= size.z ? vec3(sign(farShadowNormal.x), 0.0, 0.0) : vec3(0.0, 0.0, sign(farShadowNormal.z));
	vec4 clip = uShadowFarMatrix * vec4(position + face * (0.7 * uShadowFar.z + 0.05), 1.0);
	float edge = smoothstep(0.9, 1.0, max(max(abs(clip.x), abs(clip.y)), abs(clip.z)));
	if (edge >= 1.0)
		return otherwise;
	vec3 place = clip.xyz * 0.5 + 0.5;
	// each reading is compared with the face's own depth at the place it is taken, as castShadow does and for its reason
	mat3 toMap = mat3(uShadowFarMatrix);
	vec3 across = vec3(toMap[0][0], toMap[1][0], toMap[2][0]), up = vec3(toMap[0][1], toMap[1][1], toMap[2][1]),
		away = vec3(toMap[0][2], toMap[1][2], toMap[2][2]);
	vec3 inMap = vec3(dot(face, across) / dot(across, across), dot(face, up) / dot(up, up), dot(face, away) / dot(away, away));
	vec2 slope = -inMap.xy / min(inMap.z, -1.0e-6);
	// held to a block and a half of depth over two texels
	float steepest = 0.75 * length(away) / (2.0 * uShadowFar.y);
	slope = clamp(slope, -steepest, steepest);
	// (the map is square to the light, so a point moved towards the sun is only nearer in depth: length(away) a block)
	place.z -= 0.5 * length(away) * lift;
	// four readings, each already blended over four texels, at the corners of a square turned so that no two share a
	// row or a column of texels: an edge some two texels soft
	float lit = 0.0;
	const vec2 PLACES[4] = vec2[4](vec2(0.9, 0.3), vec2(-0.3, 0.9), vec2(-0.9, -0.3), vec2(0.3, -0.9));
	for (int i = 0; i < 4; i++) {
		vec2 offset = PLACES[i] * uShadowFar.y;
		lit += texture(uShadowFarMap, vec3(place.xy + offset, place.z + dot(slope, offset)));
	}
	return mix(lit * 0.25, otherwise, edge);
#else
	return otherwise;
#endif
}

// How much of the sun's light arrives at a surface point, 0 to 1: past other blocks, past the surface's own relief,
// and not at all on a face turned from the sun.
float sunArrives(vec3 position, vec3 faceNormal, vec4 lightData) {
	// a face turned from the sun, or shaded by its own relief, gets none whatever the maps say: they are not read
	if (lightData.w <= 0.0)
		return 0.0;
	// Where there is no shadow map, the game's sky light stands in for one: full only where the sky is open overhead.
	float arrives = smoothstep(11.0 / 15.0, 1.0, lightData.y * 255.0 / 240.0);
#ifdef END_FLASHES
	// (in the End, where the sun's light is a flash of the storm's and there is no sky light to stand in for a map, beyond
	// the maps it reaches everything: EndAtmosphere, E5)
	arrives = 1.0;
#endif
	if (uShadow.z > 0.5) {
		if (tracedSun >= 0.0) {
			// a ray was sent: the maps are not read
			arrives = tracedSun;
		} else {
			// the sharp map where it reaches, the wide one beyond it, beyond that the far map, and beyond that the stand-in
#ifdef FAR_SHADOWS_NEAR
			float drawnShare = 1.0;
#endif
			vec2 shadow = castShadow(uShadowNear, uShadowViewProjection[0], position, faceNormal);
			if (shadow.y > 0.0) {
				vec2 wide = castShadow(uShadowWide, uShadowViewProjection[1], position, faceNormal);
				if (wide.y > 0.0)
					arrives = farShadow(position, arrives);
#ifdef FAR_SHADOWS_NEAR
				drawnShare = 1.0 - shadow.y * wide.y;
#endif
				shadow = vec2(mix(shadow.x, mix(wide.x, arrives, wide.y), shadow.y), 0.0);
			}
			arrives = shadow.x;
#ifdef FAR_SHADOWS_NEAR
			// Within the drawn maps, the far map too, for far terrain beyond the game's own (a far mountain's shadow across
			// the valley the camera is in), which the drawn maps do not hold. Far terrain also holds a coarser copy of the
			// game's terrain, which the drawn maps already have sharply; so only what stands more than FAR_SHADOWS_NEAR
			// blocks from the point towards the sun is asked of it, and the darker of the two answers is taken.
			if (drawnShare > 0.0 && arrives > 0.0)
				arrives = min(arrives, farShadow(position, 1.0, float(FAR_SHADOWS_NEAR)));
#endif
		}
	}
	// and the clouds' shadows, which lie over everything alike (not worked out where nothing arrives: review SH4)
	return arrives > 0.0 ? arrives * lightData.w * cloudShadow(position) : 0.0;
}

// What the surface mirrors of the world as the screen shows it, as light, and in alpha how far to trust it; set by a
// pass that can look (lib/reflection.glsl). Where it is not trusted the stand-in below is used.
vec4 reflectedScene = vec4(0.0);
#ifdef LAVA_FALL

// For a pixel of the side of a lava fall (integration.terrain.LavaFalls; the G-buffer normal's spare number says so),
// the height of the fall's top in sixty-fours, which a pass that reads the G-buffer sets (terrain/resolve.frag); less
// than 0 for every other pixel, which is drawn as it always was.
float lavaFallTop = -1.0;
// And for a pixel of the top of lava that flows, the way it flows, in LAVA_FLOW_TURNS of a turn; less than 0 for others.
int lavaFlowTurns = -1;
#endif

// Whether surfaceLight adds the reflection of the surroundings to shine. A pass that mixes that reflection in its own
// way (blended terrain, which must also work out how opaque the reflection makes it) turns this off and calls
// surroundings itself.
bool reflectSurroundings = true;

// What is seen in a direction from a place outdoors, as light: the sky, paler towards the horizon, and below the
// horizon the ground, lit as open ground is. It stands in for a real reflection of the world, which the engine does
// not draw yet: enough for a polished surface to look polished, since what it mirrors changes with the way it faces
// and the way it is looked at.
//   blur     0 for a sharp mirror to 1 for a surface so rough it mirrors only an average of everything
//   skySeen  how open to the sky the place is, 0 to 1; under cover the surroundings are dark
vec3 surroundings(vec3 direction, float blur, float skySeen) {
	// The sky's own brightness goes with the sun's; in this scale a sunlit white surface is about 3. Ground in the open: a
	// dull green-grey, lit by the sun and the sky. The three are the same for the whole frame, and are worked out once
	// from the same numbers by the same sums (terrain.FrameTerms; review SH6), as they were here:
	//   sunStrength = max(uSunColor.r, max(uSunColor.g, uSunColor.b)), brightness = 0.25 + sunStrength * 0.3
	//   horizon = toLinear(uFogColor.rgb) * brightness, overhead = toLinear(uSkyColor.rgb) * brightness
	//   ground = vec3(0.16, 0.17, 0.11) * (sunStrength * 0.8 + 0.35)
	vec3 horizon = uSurroundHorizon.rgb, overhead = uSurroundOverhead.rgb;
	vec3 ground = uSurroundGround.rgb;
	float height = direction.y * (1.0 - blur);
	// with the engine's own sky, what is above the horizon is that sky's air (not its sun: the sun's highlight is worked
	// out apart) and the horizon is its horizon
	if (uSkyMore.y > 0.5) {
		horizon = skyAtmosphere(normalize(vec3(direction.x, 0.03, direction.z)));
		// (the same for every pixel, and so worked out once a frame)
		overhead = uSkyOverhead.rgb;
		if (height >= 0.0)
			return mix(skyAtmosphere(normalize(vec3(direction.x, max(height, 0.02), direction.z))), (horizon + overhead + ground) / 3.0, blur) * skySeen;
	}
	vec3 seen = height >= 0.0 ? mix(horizon, overhead, smoothstep(0.0, 0.5, height)) : mix(horizon, ground, smoothstep(0.0, -0.15, height));
	// a rough surface mirrors a blur of all of it
	seen = mix(seen, (horizon + overhead + ground) / 3.0, blur);
	return seen * skySeen;
}

// The highlight a light in a given direction makes on a surface, as a multiple of that light's strength (GGX, with
// Smith's shadowing and Schlick's fresnel; the facing term is included).
vec3 highlightFrom(vec3 toLight, vec3 normal, vec3 toCamera, float roughness, vec3 f0) {
	float facing = max(dot(normal, toLight), 0.0);
	if (facing <= 0.0)
		return vec3(0.0);
	vec3 halfway = normalize(toLight + toCamera);
	float nh = max(dot(normal, halfway), 0.0), nv = max(dot(normal, toCamera), 1.0e-3), vh = max(dot(toCamera, halfway), 0.0);
	float a2 = roughness * roughness;
	float spread = nh * nh * (a2 - 1.0) + 1.0;
	float k = roughness * 0.5;
	float shadowing = (facing / (facing * (1.0 - k) + k)) * (nv / (nv * (1.0 - k) + k));
	return a2 / (PI * spread * spread) * shadowing * (f0 + (1.0 - f0) * pow(1.0 - vh, 5.0)) / (4.0 * nv) * PI;
}

// How much of a light source's light reaches a place past the terrain, 0 to 1, from the light's shadow pictures (where
// the place is in them: lib/light_pictures.glsl).
//   place    which light's pictures
//   lightAt  where the light is, relative to the camera, and reach how far its light goes
float lightShadow(float place, vec3 position, vec3 faceNormal, vec3 lightAt, float reach) {
	// looked up from a little off the surface, as the sun's shadows are
	float face, depth;
	vec2 across;
	lightPicturePlace(position + faceNormal * 0.06 - lightAt, reach, face, across, depth);
	// four readings round the point, each already blended over four texels; kept inside this picture's own square
	vec2 squares = lightPictureSquare();
	float lit = 0.0;
	for (int i = 0; i < 4; i++) {
		vec2 nudge = vec2(i & 1, i >> 1) * 1.5 - 0.75;
		vec2 within = clamp((across * 0.5 + 0.5) * squares + nudge, vec2(1.0), squares - 1.0);
		lit += texture(uLightShadows, vec3((vec2(face, place) * squares + within) / uLightInfo.zw, depth));
	}
	return lit * 0.25;
}

// The far lamps' light at a place (see uFarGridMap above): added to directBlockLight's sums as the lights above add theirs,
// by the same arithmetic step for step, with what stops it the game's light level's guess in place of rays or shadow
// pictures. A far lamp is lit as one of the lights above would be at the moment it stops being one of them (lampHandOver),
// so a lamp changing kind is not seen to. The light-giving blocks' light that rays would take down by the steadied share
// goes into direct and directGleam, which the caller keeps apart from that share's: no rays were asked about these.
//   inNearGrid  whether the place is inside the grid the lights above are sorted into: outside it they are listed nowhere
//               else, so they are lit here, by the far rule, with the far lamps
void farLampsLight(float level, vec3 position, vec3 normal, vec3 toCamera, float roughness, vec3 f0, bool inNearGrid, inout float weight,
	inout float facing, inout vec3 colour, inout vec3 gleam, inout vec3 direct, inout vec3 directGleam, inout vec3 carried, inout vec3 shine) {
	if (uFarLamps.x < 0.5)
		return;
	// (within uFarGather.w of where the lights were chosen, every light that can reach a place is one of the lights above:
	// a light reaching a place that near was itself near enough, and the lights left without a place were all farther)
	if (inNearGrid && distance(position, uFarGather.xyz) < uFarGather.w)
		return;
	int start;
	int count = farCellList(position, start);
	bool shown = uFarLamps.x > 1.5;
	vec4 ids = vec4(0.0);
	for (int k = 0; k < count; k++) {
		if ((k & 3) == 0)
			ids = farTexel(uFarGridMap, start + (k >> 2));
		int id = int(ids[k & 3] + 0.5) - 1;
		// A list holds its far lamps first, then a nought, then any of the lights above (terrain.FarLamps sorts it again as
		// they are chosen): where those lights are listed in their own grid they light this place themselves, and nothing
		// past the nought is read. Elsewhere they are lit here, by the far rule.
		if (id < 0) {
			if (inNearGrid)
				break;
			continue;
		}
		vec4 place = farTexel(uFarLampMap, id * 2);
		// (one of the lights above has its reach written negative; one left out for now, nought)
		if (place.w < 0.0 && inNearGrid)
			continue;
		float reach = abs(place.w);
		vec3 lamp = place.xyz + uFarGrid.xyz;
		vec3 to = lamp - position;
		float away = length(to);
		if (away >= reach)
			continue;
		// fading out over the last 16 blocks of the setting's distance from the camera
		float kept = 1.0 - smoothstep(uFarLamps.w - 16.0, uFarLamps.w, length(lamp));
		if (kept <= 0.0)
			continue;
		vec4 look = farTexel(uFarLampMap, id * 2 + 1);
		vec3 toLight = to / max(away, 1.0e-3);
		float nearness = 1.0 - away / reach;
		nearness *= nearness;
		// (how the surface faces it and its highlight are worked out below, once a lamp has passed the tests that send most
		// far lamps away: review SH9)
		vec3 hue = look.rgb;
		float addedMarks = floor(hue.b / 8.0);
		if (addedMarks > 127.5) {
			// a light from outside the engine (terrain.AddedLights), taken apart and lit as directBlockLight lights one
			vec3 own = hue;
			vec2 folded = floor(own.rg / 8.0);
			own.rg -= folded * 8.0;
			own.b -= addedMarks * 8.0;
			addedMarks -= 128.0;
			bool shadowless = mod(addedMarks, 2.0) > 0.5, alsoDrawn = mod(floor(addedMarks / 2.0), 2.0) > 0.5;
			float cone = floor(addedMarks / 4.0);
			if (alsoDrawn && !sharedLightsFall)
				continue;
			float left = 1.0 - away / reach;
			float strength = left * left * left * kept;
			float faces;
			if (cone > 0.5) {
				vec3 way = lampAddedWay(folded);
				float spread = lampAddedSpread(cone);
				float off = acos(clamp(dot(-toLight, way), -1.0, 1.0));
				strength *= 1.0 - smoothstep(0.0, 1.0, min(off, spread) / spread);
				faces = (dot(normal, toLight) * 0.5 + 0.5 + 0.4) / 1.4;
			} else {
				faces = (max(dot(normal, toLight), 0.0) + 0.4) / 1.4;
			}
			if (strength <= 0.0)
				continue;
			// What stops it: the game's light levels know nothing of it, but where it stands at a light-giving block of its
			// own (a lamp whose colour another mod gives through Veil, at the lamp's lens) the game's light level of that
			// block's light is the guess, as for the block itself; elsewhere nothing does, as for one of the lights above
			// with neither rays nor shadow pictures.
			float pair = look.w;
			float reaches = shadowless || pair < 0.5 ? 1.0 : clamp((level - (pair - away * 1.4) + 3.0) / 3.0, 0.0, 1.0);
			if (shown)
				own = FAR_SHOWN * dot(own, vec3(0.299, 0.587, 0.114));
			vec3 lift = highlightFrom(toLight, normal, toCamera, roughness, f0);
			carried += own * strength * faces * reaches;
			shine += own * strength * reaches * lift;
			continue;
		}
		// a light-giving block: its marks taken apart as directBlockLight takes them
		float aim = floor(hue.b / 8.0);
		hue.b -= aim * 8.0;
		float wavers = 1.0;
		if (aim > 63.5)
			aim -= 64.0;
		if (aim > 31.5)
			aim -= 32.0;
		if (aim > 15.5) {
			aim -= 16.0;
			riftShade = max(riftShade, nearness * kept);
		}
		if (aim > 7.5) {
			aim -= 8.0;
			wavers = lampWavers(lamp);
			hue *= wavers;
		}
		float open = 1.0;
		if (aim > 0.5) {
			open = smoothstep(-0.3, 0.15, dot(-toLight, lampAimWay(aim)));
		}
		// The far rule: the game's light level's guess at what stops it. With rays it stands where the rays' answer would,
		// so it takes the direct part and is in how much of the place the lamps account for; without, as for any of the
		// lights above that has no shadow pictures.
		float agrees = clamp((level - (reach - away * 1.4) + 3.0) / 3.0, 0.0, 1.0);
		float share = nearness * agrees * kept;
		if (share <= 0.0)
			continue;
		float towards = max(dot(normal, normalize(to + normal * (tracedLightsKnown ? 0.6 : 0.35))), 0.0);
		vec3 lift = highlightFrom(toLight, normal, toCamera, roughness, f0);
		float reaches = open * (tracedLightsKnown ? agrees : 1.0);
		if (shown)
			hue = FAR_SHOWN;
		weight += share;
		facing += share * towards * reaches;
		colour += share * hue;
		gleam += share * reaches * hue * lift;
		float left = 1.0 - away / reach;
		float strength = left * left * left / (1.0 + 0.08 * away * away) * (reach / 15.0) * wavers * kept;
		vec3 own = hue / max(dot(hue, vec3(0.299, 0.587, 0.114)), 0.3);
		own = max(mix(vec3(dot(own, vec3(0.299, 0.587, 0.114))), own, 2.2), 0.0);
		direct += strength * reaches * towards * own;
		directGleam += strength * reaches * own * lift;
	}
}

// Whether something bright drawn over the terrain at a place is inside a far lamp's block (or in a far beacon's beam,
// within the beacon's reach), as foreign/light.frag asks of the lights above: how much it glows, 0 for not.
float farFittingGlow(vec3 position, float most) {
	if (uFarLamps.x < 0.5)
		return 0.0;
	int start;
	int count = farCellList(position, start);
	vec4 ids = vec4(0.0);
	for (int k = 0; k < count; k++) {
		if ((k & 3) == 0)
			ids = farTexel(uFarGridMap, start + (k >> 2));
		int id = int(ids[k & 3] + 0.5) - 1;
		if (id < 0)
			continue;
		vec4 place = farTexel(uFarLampMap, id * 2);
		if (place.w == 0.0)
			continue;
		float blue = farTexel(uFarLampMap, id * 2 + 1).b;
		// (no light from outside the engine, which is no block: terrain.AddedLights, marks of 128 and up)
		if (blue >= 8.0 * 128.0)
			continue;
		vec3 lamp = place.xyz + uFarGrid.xyz;
		vec3 from = abs(position - lamp);
		if (lampIsBeacon(blue) && max(from.x, from.z) < 0.45 && position.y > lamp.y)
			return 0.8;
		if (max(from.x, max(from.y, from.z)) < 0.56)
			return smoothstep(0.45, 0.8, most);
	}
	return 0.0;
}

// Gives the light from light-giving blocks a direction.
//
// How much of that light arrives at a place is still the game's own light level there: the game has already worked out
// how it spreads round corners and is stopped by walls, and the picture's levels are balanced to it. What the game does
// not have is where the light comes from. The light sources near the camera supply that: each one that the game's
// light level agrees could be lighting this place is weighed by how near it is, and the surface is lit by how it faces
// them, tinted by their colours, and given their highlights.
//
//   fromBlocks  the game's block light here, as light; changed to the directed light
//   level       the game's block light level here, 0 to 15
//   shine       highlights are added to it
// A light the player carries is not in the game's light levels at all, and is simply added.
void directBlockLight(inout vec3 fromBlocks, float level, vec3 position, vec3 normal, vec3 faceNormal, vec3 toCamera, float roughness, vec3 f0,
	inout vec3 shine, out vec3 carried) {
	carried = vec3(0.0);
	float weight = 0.0, facing = 0.0;
	vec3 colour = vec3(0.0), gleam = vec3(0.0), direct = vec3(0.0), directGleam = vec3(0.0), whole = vec3(0.0);
	// (the added lights' light that the steadied share is to take down, and their highlights, gathered apart)
	bool steadied = tracedLightsKnown && tracedLampsSteady.a > 0.5;
	vec3 addedSteadied = vec3(0.0), addedSteadiedGleam = vec3(0.0);
	// (the far rule's part of the light-giving blocks' direct light, which no rays were asked about and the steadied share
	// is not to take down: the far lamps', and that of lights above being handed over to them)
	vec3 farDirect = vec3(0.0), farDirectGleam = vec3(0.0);
	bool shown = uFarLamps.x > 1.5;
	int count = int(uLightInfo.x);
	// Which lights to look at. The space round the camera is divided into cells of four blocks, 32 by 16 by 32 of them,
	// and each cell lists the eight lights that matter most in it (ChosenLights.sortLightsIntoCells), in a texture four
	// texels to a cell, in the first two each number one more than the light's place in the list. Outside the grid there
	// are none, and the game's undirected light stands.
	int listed[9];
	int listedCount = 0;
	ivec3 cell = ivec3(floor((position - uLightGrid.xyz) * 0.25));
	bool inNearGrid = uLightGrid.w > 0.5 && all(greaterThanEqual(cell, ivec3(0))) && all(lessThan(cell, ivec3(32, 16, 32)));
	// The lights that reach the cell and found no place in it, more than eight reaching it (review LMP15): a bit each, in the
	// cell's last two texels, each number's bytes low first. They gave it no light at all, and in a crowded street a cell
	// between lamps lost a lamp's pool and colour at its border. They are lit after the eight, by the far rule, as a light
	// being handed over to the far lamps wholly is (lampHandOver at 1): what stops them the game's light level's guess, no
	// rays asked of them (the tracer asks them in turn, being read here by nothing else). Read only where the cell is full.
	uvec2 crowded = uvec2(0u);
	if (inNearGrid) {
		ivec2 at = ivec2((cell.y * 32 + cell.x) * 4, cell.z);
		vec4 first = texelFetch(uLightCells, at, 0) * 255.0, second = texelFetch(uLightCells, at + ivec2(1, 0), 0) * 255.0;
		for (int slot = 0; slot < 4; slot++) {
			int one = int(first[slot] + 0.5), other = int(second[slot] + 0.5);
			if (one > 0 && one <= count)
				listed[listedCount++] = one - 1;
			if (other > 0 && other <= count)
				listed[listedCount++] = other - 1;
		}
		if (listedCount == 8) {
			uvec4 low = uvec4(texelFetch(uLightCells, at + ivec2(2, 0), 0) * 255.0 + 0.5), high = uvec4(texelFetch(uLightCells, at + ivec2(3, 0), 0) * 255.0 + 0.5);
			crowded = uvec2(low.r | low.g << 8u | low.b << 16u | low.a << 24u, high.r | high.g << 8u | high.b << 16u | high.a << 24u);
		}
	}
	// a carried light is last in the list and in no cell
	if (count > 0 && uLightColor[count - 1].w > 0.5 && uLightColor[count - 1].w < 1.5)
		listed[listedCount++] = count - 1;
	for (int entry = 0; entry < listedCount || (crowded.x | crowded.y) != 0u; entry++) {
		// (the cell's own lights, then those crowded out of it, by the far rule)
		bool farRule = entry >= listedCount;
		int i;
		if (!farRule) {
			i = listed[entry];
		} else {
			i = crowded.x != 0u ? findLSB(crowded.x) : 32 + findLSB(crowded.y);
			if (i < 32)
				crowded.x &= crowded.x - 1u;
			else
				crowded.y &= crowded.y - 1u;
			if (i >= count)
				continue;
		}
		vec3 to = uLightPlace[i].xyz - position;
		float reach = uLightPlace[i].w;
		float away = length(to);
		if (away >= reach)
			continue;
		vec3 toLight = to / max(away, 1.0e-3);
		// fading to nothing at the light's reach
		float nearness = 1.0 - away / reach;
		nearness *= nearness;
		// a surface very close to a light (the block a torch is fixed to) is lit as if the light stood a little off it
		float towards = max(dot(normal, normalize(to + normal * (tracedLightsKnown ? 0.6 : 0.35))), 0.0);
		if (uLightColor[i].w > 0.5 && uLightColor[i].w < 1.5) {
			// a carried light: about as bright at arm's length as the same thing set down as a block
			vec3 strength = toLinear(vec3(1.0, 0.85, 0.65)) * uLightColor[i].rgb * nearness * (reach / 15.0);
			// its shadow pictures, when it has them, are in the last place of the texture; a fifth of its light is taken
			// to have bounced about and is left in shadow
			float reaches = uLightColor[i].w > 1.1 ? lightShadow(7.0, position, faceNormal, uLightPlace[i].xyz, reach) : 1.0;
			carried += strength * (0.2 + 0.8 * towards * reaches);
			shine += strength * reaches * highlightFrom(toLight, normal, toCamera, roughness, f0);
			continue;
		}
		// The light's own numbers, taken apart from its colour and marks once a frame on the CPU (terrain.LampRecords: the
		// same rules as lib/lamp_marks.glsl and lib/lamps.glsl's lampAt, and farLampsLight's above; review SH9 and LMP14),
		// where every pixel it might light took them apart again.
		int marks = int(uLampOwn[i].w + 0.5);
		// A light from outside the engine that the game's light levels know nothing of (another mod's dynamic light: a
		// Veil light, compat.veil.VeilLights), its marks in its blue as terrain.AddedLights writes them, 128 and up. Its
		// light is added, as a carried light's is, and falls off and turns to a surface as Veil's own does, so a lamp lights
		// the ground with the colour, reach and shape its maker gave it: as the cube of how far short of its reach the
		// place is, and on a face turned from it still 0.4 of 1.4. Terrain stops it as it stops other lights (rays, or the
		// light's shadow pictures), unless its maker asked for none to.
		if ((marks & LAMP_RECORD_ADDED) != 0) {
			// (its own colour with the marks taken out; whether nothing is to stop it, and whether something else draws it too)
			vec3 own = uLampHue[i].rgb;
			bool shadowless = (marks & LAMP_RECORD_SHADOWLESS) != 0, alsoDrawn = (marks & LAMP_RECORD_ALSO_DRAWN) != 0;
			if (alsoDrawn && !sharedLightsFall)
				continue;
			float left = 1.0 - away / reach;
			float strength = left * left * left;
			float faces;
			// (its spread, nought for one that shines all round)
			float spread = uLampHue[i].w;
			if (spread > 0.0) {
				// one that shines one way (a Veil area light): the way unfolded from the octahedron it was folded onto, and
				// its light fading as Veil's does, to nothing at its spread from that way; a face is lit as Veil lights one
				vec3 way = uLampWay[i].xyz;
				float off = acos(clamp(dot(-toLight, way), -1.0, 1.0));
				strength *= 1.0 - smoothstep(0.0, 1.0, min(off, spread) / spread);
				faces = (dot(normal, toLight) * 0.5 + 0.5 + 0.4) / 1.4;
			} else {
				faces = (max(dot(normal, toLight), 0.0) + 0.4) / 1.4;
			}
			if (strength <= 0.0)
				continue;
			// (coloured by stained glass on its way, as rays found it: made strong as a lamp's is, below)
			vec3 glass = tracedLightsKnown && !shadowless ? tracedLampColour(i) : vec3(1.0);
			glass *= glass;
			vec3 lift = highlightFrom(toLight, normal, toCamera, roughness, f0);
			// Near the edge of the lights chosen it is handed over to the far rule (lampHandOver; farLampsLight lights a far
			// added light so): that share of its light is stopped as the game's light level of the block it stands at says,
			// and is not coloured by glass. (One that nothing stops is lit alike by both rules.)
			float handed = shadowless ? 0.0 : farRule ? 1.0 : lampHandOver(i);
			if (handed > 0.0) {
				float pair = uLightPair[i >> 2][i & 3];
				float given = pair < 0.5 ? 1.0 : clamp((level - (pair - away * 1.4) + 3.0) / 3.0, 0.0, 1.0);
				vec3 handedOwn = shown ? HANDED_SHOWN * dot(own, vec3(0.299, 0.587, 0.114)) : own;
				carried += handedOwn * strength * faces * given * handed;
				shine += handedOwn * strength * given * handed * lift;
			}
			if (steadied && !shadowless) {
				// (its own colour through glass light by light; the steadied share, for all such lamps, after the loop)
				addedSteadied += own * strength * faces * glass * (1.0 - handed);
				addedSteadiedGleam += own * strength * glass * lift * (1.0 - handed);
				continue;
			}
			float reaches = shadowless ? 1.0 : tracedLightsKnown ? tracedLight(i)
				: uLightColor[i].w >= 1.5 ? lightShadow(uLightColor[i].w - 2.0, position, faceNormal, uLightPlace[i].xyz, reach) : 1.0;
			carried += own * strength * faces * reaches * glass * (1.0 - handed);
			shine += own * strength * reaches * glass * lift * (1.0 - handed);
			continue;
		}
		// Does the game's light here agree that this light reaches this place? The game's light falls by one level a
		// block, counted along the grid, which is up to 1.7 times the straight distance: a place much darker than this
		// light alone would make it is behind something.
		// (where rays have been sent the question is answered properly, light by light, and this guess is not made)
		// The light's colour comes with the way the light is thrown added to its blue, in steps of 8 (0 for all round, 1
		// to 6 for east, west, up, down, south, north: McTerrainSource.aim). A lamp with its lens on one side gives no
		// direct light behind the lens: one fixed under a ceiling does not light the ceiling.
		// (8 more for a light that wavers, lava's: each in its own time, never still and never out; its colour comes with
		// the marks taken out and this frame's wavering already in it, and the wavering beside it)
		// (16 more marks a Nether portal's light, for whoever reads the lights outside the shaders)
		// (and 32 more a beacon's)
		// (and 64 more an End portal's)
		vec3 hue = uLampHue[i].rgb;
		float wavers = uLampHue[i].w;
#ifdef NETHER_DARK
		// (in the Nether, with its atmosphere, lava's light turns from gold to orange to red as it travels, and falls off
		// faster: lib/nether.glsl)
		bool netherLava = netherMolten(uLightColor[i].b);
		if (netherLava)
			hue *= netherBleed(away);
#endif
		if ((marks & LAMP_RECORD_PORTAL) != 0) {
			// (a Nether portal: it takes the light of day from what is round it, and leaves its own)
			riftShade = max(riftShade, nearness);
		}
		float open = 1.0;
		if ((marks & LAMP_RECORD_AIMED) != 0) {
			open = smoothstep(-0.3, 0.15, dot(-toLight, uLampWay[i].xyz));
		}
		float guess = clamp((level - (reach - away * 1.4) + 3.0) / 3.0, 0.0, 1.0);
		// Near the edge of the lights chosen, a light is handed over to the far rule (lampHandOver), which farLampsLight lights
		// the far lamps by: in that share, the guess above stands where the rays' answer (or the shadow pictures') would.
		float handed = farRule ? 1.0 : lampHandOver(i);
		float agrees = tracedLightsKnown ? mix(1.0, guess, handed) : guess;
		float share = nearness * agrees;
		// a light that gives this place nothing has no shadow worth reading
		if (share <= 0.0)
			continue;
		// Terrain in the way takes the light's direct part, its facing and its highlight, and leaves the part that has
		// bounced about, which the game's light level still measures.
		// (as rays found it, where they were sent: every light then has its shadows, not only the few with shadow pictures)
		float reaches = open * (steadied ? 1.0 : tracedLightsKnown ? tracedLight(i)
			: uLightColor[i].w >= 1.5 ? lightShadow(uLightColor[i].w - 2.0, position, faceNormal, uLightPlace[i].xyz, reach) : 1.0);
		// (and as the far rule has it: the guess where rays would answer, nothing in the way where they would not)
		float given = open * (tracedLightsKnown ? guess : 1.0) * handed;
		vec3 lift = highlightFrom(toLight, normal, toCamera, roughness, f0);
		weight += share;
		facing += share * towards * reaches * (1.0 - handed) + share * towards * given;
		colour += share * hue;
		gleam += share * reaches * hue * lift * (1.0 - handed) + share * given * hue * lift;
		// each light's own light, in its own colour, where it reaches: as strong as its reach, falling off with distance
		// How strong: as a real lamp's light falls, quickly at first and then ever more slowly, to nothing at its reach.
		// So there is a bright pool close to each lamp and dimmer ground between lamps, where the game's light levels
		// (one step a block, and a street of lamps all at the top level) have everything evenly lit.
		float left = 1.0 - away / reach;
		float strength = left * left * left / (1.0 + 0.08 * away * away) * (reach / 15.0) * wavers;
		// its colour as a hue at plain light's brightness, and that hue made strong (lib/lamps.glsl's lampOwnColour, once a
		// frame on the CPU)
		vec3 own = uLampOwn[i].rgb;
#ifdef NETHER_DARK
		if (netherLava) {
			strength *= netherLavaReach(away);
			own *= netherBleed(away);
		}
#endif
		whole += strength * own * (0.35 + 0.65 * open);
		// What stained glass made of this light on its way here, as rays found it: each lamp its own colour, so a red
		// window and a blue one lit by different lamps throw red and blue, not one purple. Squared, as the one colour for
		// all the lamps at a pixel was before: the tint made strong (docs/phases/08, "stronger tints").
		vec3 glass = tracedLightsKnown ? tracedLampColour(i) : vec3(1.0);
		glass *= glass;
		direct += strength * reaches * towards * own * glass * (1.0 - handed);
		directGleam += strength * reaches * own * glass * lift * (1.0 - handed);
		// (the far rule's share, coloured by no glass and kept from the steadied share; in the false colour it is shown in)
		vec3 handedOwn = shown ? HANDED_SHOWN : own;
		farDirect += strength * given * towards * handedOwn;
		farDirectGleam += strength * given * handedOwn * lift;
	}
	// the far lamps, by the far rule (none within uFarGather.w of where the lights were chosen)
	farLampsLight(level, position, normal, toCamera, roughness, f0, inNearGrid, weight, facing, colour, gleam, farDirect, farDirectGleam, carried, shine);
	if (steadied) {
		carried += addedSteadied * tracedLampsSteady.rgb;
		shine += addedSteadiedGleam * tracedLampsSteady.rgb;
		direct *= tracedLampsSteady.rgb;
		directGleam *= tracedLampsSteady.rgb;
	}
	direct += farDirect;
	directGleam += farDirectGleam;
	if (weight <= 0.0)
		return;
	// how fully the place is accounted for by light sources; where it is not, the game's undirected light stays
	float known = clamp(weight * 4.0, 0.0, 1.0);
	if (tracedLightsKnown) {
		// With every light's reach known by rays, the light is put together from the lights themselves: each one's own,
		// in its own colour, where it gets to; and for the light that has bounced about, a part of the game's undirected
		// light, tinted by the lights near by. (The game's light alone fills a lit tunnel evenly, whatever stands in it:
		// measured so, a row of coloured lamps made one bluish grey and iron bars cast nothing.)
		// How bright the place is stays what the game's light level says, which is what the whole picture is balanced
		// to: the lights' own sums would be several times that where a few lamps stand together (tried: a tunnel of lamps
		// came out white from end to end). What the rays give is how that brightness is shared: each light's part of it
		// in its own colour, only where that light gets to, and more on a face turned towards it.
		// With every light's reach known by rays, the light is put together from the lights themselves: each one's own,
		// in its own colour, as strong as its distance makes it, only where it gets to and more on a face turned to it.
		// Of the game's undirected light a little is kept, tinted by the lights near by, for what has bounced about: so
		// what no lamp reaches is dim, not black, and not lit as if it glowed by itself. (The owner's direction for a
		// corridor of lamps: bright near each, a falling away, pools of light, darker between; "prevent walls, floors
		// and ceilings from appearing self-illuminated". An earlier attempt at the lights' own sums came out white from
		// end to end; that one had no falling away with distance beyond the reach's, and three times this strength.)
		vec3 full = lightmapFull();
		vec3 hue = colour / weight;
		hue /= max(dot(hue, vec3(0.299, 0.587, 0.114)), 0.3);
		// (what glass made of each light is in direct already, light by light)
		vec3 lit = full * direct * 1.7 + fromBlocks * 0.14 * hue;
		shine += full * directGleam * known;
		fromBlocks = mix(fromBlocks, lit, known);
		return;
	}
	// a surface facing its lights gets more than the game gives it and one turned from them less: the same on average
	// The lights' colour is a hue, at the brightness of plain light: a strongly coloured lamp has a colour whose parts
	// add up to much less than white's, and taken as it stands it halved the light. (Seen on the owner's street of dyed
	// lamps: a pig under them was drawn at half its brightness, and a bat black.)
	vec3 hue = colour / weight;
	hue /= max(dot(hue, vec3(0.299, 0.587, 0.114)), 0.3);
	vec3 directed = fromBlocks * (0.35 + 1.1 * facing / weight) * hue;
	shine += fromBlocks * (gleam / weight) * known;
	fromBlocks = mix(fromBlocks, directed, known);
}

// Whether a surface is nothing but its own light, by the glow the G-buffer gave it: lava, which has the most there is,
// or the End portal's surface, marked a little under that. surfaceLight gives such a surface its own colour and works
// out no light for it, so nothing that only feeds that light need be found for it either.
bool ownLightOnly(vec4 lightData) {
	return lightData.z > 0.988 && (lightData.z < 0.996 || lightData.z > 0.998);
}

// The engine's lighting of one surface point, as light before it is fitted to the screen. What the surface scatters
// is returned; what it reflects like a mirror (the sun's highlight) is given in shine, apart, because a see-through
// surface shows its highlight at full strength however clear it is.
//   albedo     the surface's colour, linear
//   normal     the way the surface points at this pixel; faceNormal the way its whole face points
//   material   x: roughness, y: reflectance as LabPBR codes it, z: ambient occlusion
//   lightData  x: block light, y: sky light, each 0 to 240 over 255; z: light given off; w: how much sun the face admits
vec3 surfaceLight(vec3 albedo, vec3 normal, vec3 faceNormal, vec4 material, vec4 lightData, vec3 position, out vec3 shine) {
	// A surface that is nothing but its own light (lava: terrain/gbuffer.frag gives it the most glow there is) shows its
	// own colour and nothing else. Lit like other ground, a lake of lava was dark with a bright patch round each of the
	// light sources it is counted as (one block in four), and even all over only from far off (the owner: "lava
	// inconsistent rendering").
	// (and the End portal's surface, marked a little under that: its own colour and nothing else, as it was drawn)
	// (Asked before any light is worked out, not after: the sun, the lamps and what is mirrored were all found for such a
	// pixel and thrown away, and over a sea of lava those are the pixels with the most lamps in reach. Nothing below is
	// read again once this returns: riftShade and farShadowNormal are read only further down in here.)
	if (ownLightOnly(lightData)) {
		shine = vec3(0.0);
		if (lightData.z < 0.996)
			return albedo;
#ifdef LAVA_FALL
		// (lava that is not still, as the G-buffer marks it, on the move: the side of a fall falling, the top of a stream
		// flowing; lib/lava.glsl)
		if (lavaFallTop >= 0.0)
			return lavaFallSurface(albedo, cameraWorld(position), faceNormal, lavaFallTop, length(position));
		if (lavaFlowTurns >= 0)
			return lavaFlowSurface(albedo, cameraWorld(position), lavaFlowWay(lavaFlowTurns), length(position));
#endif
		return lavaSurface(albedo, position, faceNormal);
	}
	vec3 toCamera = normalize(-position);
	vec3 toSun = uSunDirection.xyz;
	bool metal;
	vec3 f0 = reflectance(material.y, albedo, metal);
	// How much like a mirror the surface is: LabPBR's smoothness, squared so that only really smooth things mirror.
	float smoothness = 1.0 - material.x;
	float mirror = smoothness * smoothness;
	// A metal scatters no light: all it shows is reflection, in its own colour. The engine reflects only a stand-in for
	// the surroundings so far (surroundings, above), so a metal keeps some of its texture's colour as scattered light:
	// all of it when rough, a quarter when polished. A metal whose reflectance LabPBR leaves to the texture mirrors in
	// the texture's colour.
	vec3 scatters = metal ? albedo * (1.0 - 0.75 * mirror) : albedo;
	// LabPBR's smoothness is perceptual: roughness as the highlight's shape uses it is its complement squared
	float roughness = max(material.x * material.x, 0.02);

	// the sun or moon: light scattered evenly, and a highlight (GGX, with Smith's shadowing and Schlick's fresnel)
	float facing = max(dot(normal, toSun), 0.0);
	vec3 sun = vec3(0.0);
	shine = vec3(0.0);
	if (facing > 0.0) {
		vec3 halfway = normalize(toSun + toCamera);
		float nh = max(dot(normal, halfway), 0.0), nv = max(dot(normal, toCamera), 1.0e-3), vh = max(dot(toCamera, halfway), 0.0);
		float a2 = roughness * roughness;
		float spread = nh * nh * (a2 - 1.0) + 1.0;
		float distribution = a2 / (PI * spread * spread);
		float k = roughness * 0.5;
		float shadowing = (facing / (facing * (1.0 - k) + k)) * (nv / (nv * (1.0 - k) + k));
		vec3 fresnel = f0 + (1.0 - f0) * pow(1.0 - vh, 5.0);
		vec3 highlight = distribution * shadowing * fresnel / (4.0 * facing * nv);
		// what is reflected is not scattered; a metal's stand-in colour is already its reflection
		vec3 scattered = metal ? scatters * 0.9 : scatters * (1.0 - fresnel);
		farShadowNormal = normal;
		vec3 arriving = uSunColor.rgb * lookSun() * sunThroughWater * facing * sunArrives(position, faceNormal, lightData) * tracedSunTint;
		sun = scattered * arriving;
		shine = highlight * PI * arriving;
	}

	// light from all round: the game's light levels, the sky's share scaled by the fill
	vec2 levels = lightData.xy * 255.0;
	vec3 fromBlocks = toLinear(lightmapColor(uLightmap, vec2(levels.x, 0.0)).rgb);
#ifdef NETHER_DARK
	// (in the Nether, with its atmosphere: the lightmap's floor taken down to netherrack's faint glow, and block light falling
	// away faster; lib/nether.glsl)
	fromBlocks = netherDarkBlocks(fromBlocks, lightmapNone(), levels.x / 16.0);
#endif
#ifdef END_LIGHT
	// (in the End, with its atmosphere: the lightmap's floor replaced by a weak light from all round whose colour drifts;
	// lib/end.glsl)
	fromBlocks = endLightBlocks(fromBlocks, lightmapNone());
#endif
	// The sky's share of the game's light: what the lightmap gives at this sky level with no block light, less what it
	// gives with neither. (It was "the whole, less the block light's share". But the game's whole is capped: beside a
	// torch in daylight the whole hardly rises while the block light's share does, so the sky's share came out smaller,
	// and setting a torch down made the ground round it darker by day. The owner: "when I put torches down it seems to
	// get darker".) Where there is no block light the two sums are the same.
	vec3 fromSky = max(toLinear(lightmapColor(uLightmap, vec2(0.0, levels.y)).rgb) - lightmapNone(), 0.0);
	vec3 carried;
	directBlockLight(fromBlocks, levels.x / 16.0, position, normal, faceNormal, toCamera, roughness, f0, shine, carried);
	fromBlocks += carried;
	// More of it reaches a surface facing up than one facing sideways, and least one facing down: about what the game's
	// own shading of faces by direction amounts to (which is why, measured without this, walls at night were a third
	// brighter than vanilla's).
	// (A half for sideways faces, tried first, made every step of a terraced hillside a hard stripe.)
	float open = normal.y >= 0.0 ? mix(0.78, 1.0, normal.y) : mix(0.78, 0.55, -normal.y);
#ifdef END_LIGHT
	// (in the End, with its atmosphere, the light comes from no direction: every face takes it alike)
	open = 1.0;
#endif
	// (under stained glass the light from all round is the glass's colour too, most of it: the sun's ray says whether
	// glass stands over the place. Without this a coloured window made a faint stain in a shadow that was faint itself;
	// the owner asked for it "upped by quite a bit")
	vec3 around = (fromBlocks + fromSky * lookFill() * SKY_FILL * mix(vec3(1.0), tracedSunTint, 0.8) * (1.0 - 0.6 * riftShade * uLook.x)) * open;
	// A part of the surface tilted away from the way its face points is in a dip or on the side of a bump, where less
	// of the light from all round reaches. Without this the normal map shows only in the sun's light, and in shade a
	// surface with relief looks flat.
	float tilted = faceUnknown ? 1.0 : max(dot(normal, faceNormal), 0.3);
	around *= mix(1.0, tilted * tilted, 0.7);
	vec3 fill = scatters * (around + tracedBounce) * material.z;
#ifdef NETHER_DARK
	// (in the Nether with its atmosphere, the ground's own faint glow, which no shade takes: lib/nether.glsl)
	fill += netherGlow(albedo);
#endif
#ifdef END_FLASHES
	// (in the End, the storm's flash round about, and without its shadows its direct light too: lib/end.glsl)
	fill += scatters * endFlashSurface(normal) * material.z;
#endif

	// the surroundings, mirrored: for a metal in its own colour at every angle, for anything else faintly straight on
	// and edge-on more, strongly when smooth
	if (reflectSurroundings) {
		// How much more is mirrored edge-on, less the rougher the surface: the part of Karis's fit to the mirrored light
		// over all roughnesses ("Physically Based Shading on Mobile", 2014) that is the same for every colour. For a
		// smooth surface it is about Schlick's (1 - cos)^5, as this was; but that rises to a whole mirror edge-on whatever
		// the roughness, and a mid-rough block (SPBR's melon, half smooth) mirrored the sky across every part of it that
		// leaned from the eye. At that roughness the most edge-on is a tenth.
		float nv = max(dot(normal, toCamera), 0.0);
		vec4 fit = material.x * vec4(-1.0, -0.0275, -0.572, 0.022) + vec4(1.0, 0.0425, 1.04, -0.04);
		float edgeOn = clamp(1.04 * (min(fit.x * fit.x, exp2(-9.28 * nv)) * fit.x + fit.y) + fit.w, 0.0, 1.0);
		vec3 mirrored = (f0 + (1.0 - f0) * edgeOn) * mirror * material.z;
		// Most surfaces mirror nothing at all (a texture with no specular map has no smoothness), and working out what
		// the surroundings would have shown them, the sky's colour in three directions, was about half the arithmetic of
		// a lit pixel, multiplied by nought. Below this much it could not change the picture by a step of the screen.
		if (max(mirrored.r, max(mirrored.g, mirrored.b)) > 0.0005) {
			float skySeen = smoothstep(0.3, 1.0, levels.y / 240.0);
			// (the stand-in only where what the scene showed does not cover it wholly: with alpha 1 it is multiplied by nought)
			vec3 around = reflectedScene.a < 1.0 ? surroundings(reflect(-toCamera, normal), material.x, skySeen) : vec3(0.0);
			shine += mix(around, reflectedScene.rgb, reflectedScene.a) * mirrored;
		}
	}

	// (a surface that is nothing but its own light never comes this far: the top of this)
	vec3 glow = albedo * lightData.z * 3.0;
	return sun * (1.0 - 0.5 * riftShade * uLook.x) + fill + glow;
}

// The same for a solid surface, ready for the screen but with no fog.
vec3 lit(vec3 albedoScreen, vec3 normal, vec3 faceNormal, vec4 material, vec4 lightData, vec3 position) {
	vec3 shine;
	vec3 scattered = surfaceLight(toLinear(lookSurface(albedoScreen)), normal, faceNormal, material, lightData, position, shine);
#ifdef SCENE_LIGHT
	sceneCore = scattered + shine;
#endif
	return toScreen(scattered + shine);
}
