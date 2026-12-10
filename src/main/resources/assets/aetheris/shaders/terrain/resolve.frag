#version 460 core
// Turns the G-buffer into the picture, for every pixel the engine's terrain covers: lit by the sun or moon and the
// game's light levels according to each surface's material, or, when the engine's lighting is switched off, shaded
// exactly as the game shades it (lightmap, face shade, fog).

#include "lib/terrain_frame.glsl"
#include "lib/screen_grain.glsl"

layout(binding = 0) uniform sampler2D uAlbedo;
layout(binding = 1) uniform sampler2D uNormal;
layout(binding = 2) uniform sampler2D uMaterial;
layout(binding = 3) uniform sampler2D uLight;
layout(binding = 4) uniform sampler2D uDepth;
layout(binding = 5) uniform sampler2D uLightmap;
// the terrain's depth as the sun sees it, near the camera and more widely; bound only when uShadow.z says they exist
layout(binding = 6) uniform sampler2DShadow uShadowNear;
layout(binding = 7) uniform sampler2DShadow uShadowWide;
// the light sources' shadow pictures; bound only when some light has them
layout(binding = 8) uniform sampler2DShadow uLightShadows;
// which light sources matter in each cell of the space round the camera; bound only when uLightGrid.w says so
layout(binding = 11) uniform sampler2D uLightCells;
// the last frame's picture, kept after its see-through things were drawn
layout(binding = 9) uniform sampler2D uHistory;
// where the sun reaches, as rays found it; bound only when uEntityShadow.y says there is such a picture this frame
layout(binding = 12) uniform sampler2D uTracedSun;
// what mirrored rays brought back; bound only when uEntityShadow.z says there is such a picture this frame
layout(binding = 14) uniform sampler2D uTracedMirror;
// the traced sun's shadow, steadied over time (trace/denoise.frag); bound with uTracedSun
layout(binding = 15) uniform sampler2D uTracedSunSteady;
// bounced light, gathered (trace/bounce.frag); bound only when uEntityShadow.w says there is such a picture
layout(binding = 16) uniform sampler2D uTracedBounce;
// the lamps' traced reach, steadied over time (trace/lamps.comp); bound only when uLamps.z is 1, saying there is such a
// picture
layout(binding = 10) uniform sampler2D uTracedLampsSteady;
// the colour stained glass gave the traced sun's light, steadied over time with its shadow (trace/denoise.frag); bound
// with uTracedSun
layout(binding = 24) uniform sampler2D uTracedTintSteady;
// the lamps whose light came through stained glass, each with its own colour (SunTracer.lampColourImage); bound with
// uTracedSun where the tracer keeps them, and read only where uTracedSun's red says lamps are listed
#ifdef GL41
// (not declared on OpenGL 4.1, which has no rays and lets a pass read 16 textures: no other texture of its kind is there
// to stand for it, shader.Glsl41, so it would take one of the 16 for nothing; the two reads of it below likewise)
#else
layout(binding = 23) uniform usampler2D uTracedLamps;
#endif

in vec2 vScreen;

layout(location = 0) out vec4 fragColor;
#ifdef SCENE_FLOAT
// Built for the float scene (review SH15; TerrainRenderer.SCENE_FLOAT), the lit terrain is drawn into the game's frame
// as ever, with the screen's grain where it had it, and into the float scene beside it, there without the grain (which
// the fit adds: util/fit.frag) and not cut to eight bits; held to the range the frame holds it to. The frame is then
// as it was at the end of the solid pass, and the float scene is what it was cut from.
layout(location = 1) out vec4 sceneColor;
#endif

// the lightmap's two fixed places come from the full-screen triangle, built with this (lib/fullscreen.vert; review SH6)
#define LIGHTMAP_ENDS 5
#include "lib/lighting.glsl"
#define SCENE_DEPTH uDepth
#include "lib/reflection.glsl"
#include "lib/water.glsl"
#include "lib/water_bed.glsl"
#include "lib/pixel_number.glsl"

// Where the solid terrain at a pixel is, relative to the camera, as main works out its own.
vec3 terrainPlace(ivec2 at, vec2 size) {
	vec2 place = (vec2(at) + 0.5) / size;
	float deep = texelFetch(uDepth, at, 0).r;
#ifdef LINEAR_DISTANCE
	if (deep < 1.0)
		return placeAtDistance(place, texelFetch(uDepth, at, 0).g);
#endif
	vec4 clip = uInverseViewProjection * vec4(vec3(place, deep) * 2.0 - 1.0, 1.0);
	return clip.xyz / clip.w;
}

// What the mirrored rays found for a pixel of a smooth solid surface: the light, and in alpha how much of the mirrored
// light it stands for (the rest is the stand-in sky's, lib/lighting.glsl), or nothing where no ray met anything near it
// (the screen is then searched, as before).
//
// A surface that is not a perfect mirror spreads what it mirrors over a cone that widens with its roughness (GGX's alpha,
// the square of LabPBR's), and a pixel's one ray along the mirrored line drew gold and iron as sharp as a mirror (the
// owner: "their reflections are soft and ours are harsh"). So the answers of the pixels round about, on the same face,
// are gathered with this one's: as far out as the cone's width at the distance the ray went, seen from the eye, a pixel's
// neighbours mirror the neighbouring parts of the same reflected picture. Near what it mirrors (a block standing on
// polished stone) a reflection stays sharp; far, it blurs. Sixteen pixels on a spiral turned by the pixel's number, which
// a temporal filter averages over its frames. Only pixels of the same face are taken: on its plane, their mapped normal
// close to this one's, about as rough. A ray of theirs that went off into the sky counts as the stand-in sky, so the
// outline of what is mirrored softens on both sides. While DLSS Ray Reconstruction denoises (uEntityShadow.z 2: the rays
// were each sent along a line the roughness spreads over, trace/mirror.comp as built for it) the pixel's own answer is
// taken, as before, and ray reconstruction averages them.
vec4 softMirror(ivec2 pixel, vec2 screen, float depth, vec3 position, vec3 normal, vec3 faceNormal, float roughness) {
	vec4 own = texelFetch(uTracedMirror, pixel, 0);
	bool ownMet = own.a > 0.5 && own.a < 1.5;
	float alpha = roughness * roughness;
	if (uEntityShadow.z > 1.5 || alpha < 2.0e-3)
		return ownMet ? vec4(own.rgb, 1.0) : vec4(0.0);
	vec2 size = vec2(textureSize(uDepth, 0));
	float away = length(position);
	// the angle a pixel spans from the eye, and the cone's width (twice alpha, about the mirrored light's spread) as
	// seen from the eye at the distance the ray went (a ray into the sky: as far as can be)
	vec4 up = uInverseViewProjection * vec4(vec3(screen + vec2(0.0, 1.0 / size.y), depth) * 2.0 - 1.0, 1.0);
	vec4 here = uInverseViewProjection * vec4(vec3(screen, depth) * 2.0 - 1.0, 1.0);
	float pixelAngle = length(up.xyz / up.w - here.xyz / here.w) / max(away, 1.0e-3);
	float went = ownMet ? (own.a - 1.0) * 8192.0 : 1.0e6;
	float radius = min(2.0 * alpha * went / (away + went) / max(pixelAngle, 1.0e-6), 40.0);
	if (radius < 1.0)
		return ownMet ? vec4(own.rgb, 1.0) : vec4(0.0);
	float turn = 6.2831853 * pixelNumberNow();
	vec3 sum = ownMet ? own.rgb : vec3(0.0);
	float met = ownMet ? 1.0 : 0.0, taken = 1.0;
	for (int i = 0; i < 16; i++) {
		float out_ = sqrt((float(i) + 0.5) / 16.0), angle = float(i) * 2.39996323 + turn;
		ivec2 at = pixel + ivec2(round(vec2(cos(angle), sin(angle)) * out_ * radius));
		if (any(lessThan(at, ivec2(0))) || any(greaterThanEqual(at, ivec2(size))) || at == pixel)
			continue;
		float rough = texelFetch(uMaterial, at, 0).x;
		if (rough >= 0.6 || abs(rough - roughness) > 0.15)
			continue;
		if (abs(dot(terrainPlace(at, size) - position, faceNormal)) > 0.03 + 0.003 * away)
			continue;
		if (dot(unpackNormal(texelFetch(uNormal, at, 0).xy * 2.0 - 1.0), normal) < 0.8)
			continue;
		float weight = exp(-2.0 * out_ * out_);
		vec4 found = texelFetch(uTracedMirror, at, 0);
		taken += weight;
		if (found.a > 0.5 && found.a < 1.5) {
			sum += found.rgb * weight;
			met += weight;
		}
	}
	return met > 0.0 ? vec4(sum / met, met / taken) : vec4(0.0);
}

// How see-through the game's water texture is: what terrain/forward.frag reads from the texture for near water. Its
// average, as the renderer has it from the textures (uRayShares.z), and otherwise the constant it was.
const float WATER_SOLID_BEFORE = 0.7;
#define WATER_SOLID (uRayShares.z > 0.0 ? uRayShares.z : WATER_SOLID_BEFORE)

// Far terrain's water (far/terrain.frag marks it in the normal layer's third number), as terrain/forward.frag draws
// near water over deep water, step for step: the same sheen in lanes, the same mirroring of the sky and of the screen,
// the same heavy colour of its depth. Far water is not looked through, so what near water does with
// what lies under it is left out; everything else must stay the same as there, or a lake changes colour along the
// line where the game's chunks end. (It was first lit as a painted floor of a chosen dark blue, and the owner's
// verdict on the join: "terrain join looks good, water not so much".)
vec3 farWater(vec3 colourScreen, vec3 normal, vec3 faceNormal, vec4 material, vec4 lightData, vec3 position, float fromCamera) {
	float away = length(position);
	vec3 toCamera = normalize(-position);
	material.x = 0.12;
	if (uTime.y > 0.0)
		material.x = waterRoughness(waterPlace(position), uTime.x, away);
	vec3 colour = toLinear(colourScreen);
	vec3 shine;
	reflectSurroundings = false;
	vec3 scattered = surfaceLight(colour, normal, faceNormal, material, lightData, position, shine);
	bool metal;
	vec3 f0 = reflectance(material.y, colour, metal);
	float smoothness = 1.0 - material.x;
	vec3 mirrored = (f0 + (1.0 - f0) * pow(1.0 - max(dot(normal, toCamera), 0.0), 5.0)) * smoothness * smoothness;
	float skySeen = smoothstep(0.3, 1.0, lightData.y * 255.0 / 240.0);
	vec4 seen = max(max(mirrored.r, mirrored.g), mirrored.b) > 0.05 ? sceneReflection(position, normal, toCamera, material.x) : vec4(0.0);
	shine *= lookMoonGlint();
	// (the stand-in only where what was seen does not cover it wholly: with seen.a 1 it is multiplied by nought)
	vec3 around = seen.a < 1.0 ? surroundings(reflect(-toCamera, normal), material.x, skySeen) : vec3(0.0);
	vec3 reflected = shine + mix(around, seen.rgb, seen.a) * mirrored;
	float strength = mirrorStrength(mirrored, skySeen, shine), alpha;
	vec3 picture = overMirrored(scattered, WATER_SOLID, reflected, strength, alpha);
	vec3 water = lookFog(lookNight(lookNightWater(mix(picture * lookWaterDeep(), picture, strength)), away), position, fromCamera);
	// Near water lets a little of what is under it through, the less the deeper. Far water knows only how shallow it is
	// (the material's fourth number: 1 at the shore, 0 where it is more than four blocks deep), so it lets through that
	// share of a bed of a usual colour, seen through that much water. Measured on the owner's lake without this, near
	// water was a seventh darker in red than far water across the join, and a twentieth in blue.
	float shallow = material.w;
	float column = 1.0 + 7.0 * (1.0 - shallow) * (1.0 - shallow);
	// The bed is lit by what light there is, as the water over it is: by day it is the colour above, and as the light
	// goes it goes with it, and takes the night's grading as the water does. (It was the day's colour at any hour, so by
	// night far water's shallows stood out pale against dark water, and far water was paler than the near water it
	// joins: a line across a lake along the chunks' edges.) How much light there is, is read off the water's own lit
	// colour. terrain/forward.frag does the same where near water goes over into this (lib/water.glsl, waterUsualBed).
	float lit = dot(scattered, LOOK_LUMA) / max(dot(colour, LOOK_LUMA), 1.0e-3);
	vec3 through = waterUsualBed(column, lit, away);
	water = mix(through, water, 1.0 - (1.0 - alpha) * exp(-column * WATER_DEEPENING));
	// (the haze of the air is laid over near and far water alike afterwards: sky/volumetric.frag)
	return water;
}

// Whether a pixel is within a region of the screen that may be bent this frame (uBendHeat, uBendPortal: x0, y0, x1, y1,
// inclusive; empty when x0 is past x1).
bool bentHere(ivec2 pixel, vec4 region) {
	return all(greaterThanEqual(vec2(pixel), region.xy)) && all(lessThanEqual(vec2(pixel), region.zw));
}

#ifdef SCENE_FLOAT
// (built for the float scene this is the pass's main, run by the one at the end of the file)
#define main resolveMain
#endif
void main() {
	ivec2 pixel = ivec2(gl_FragCoord.xy);
	vec2 screen = vScreen;
#ifndef NOTHING_BENDS
	// Heat shimmer (part of the look): what is seen across lava is seen through the hot air over it, and wavers. A pixel
	// with lava a little way below it on the screen, and nearer the eye than itself, is drawn from the picture a pixel
	// or two to the side, by an amount that runs up the screen in waves. Lava within about fifty blocks only.
	if (uLook.x > 0.0) {
		ivec2 size = textureSize(uDepth, 0);
		float unit = float(size.y) / 1080.0;
		// (Each of the two is looked for only within its own region of the screen this frame, uBendHeat and uBendPortal,
		// found on the CPU from the quads that can leave the marks it looks for (terrain.Bending). Outside its region none of
		// its taps can fall on such a mark, so it would change nothing there: it is not looked for, and costs no reading of
		// the G-buffer. The test is the same for whole blocks of pixels together, so the GPU takes one way for all of them.
		// Within its region each is exactly as it was.)
#ifndef NO_HEAT_BENDS
		if (bentHere(pixel, uBendHeat)) {
			float here = texelFetch(uDepth, pixel, 0).r, hot = 0.0;
			// (the lava itself is not seen through the air over it: with its own rows moved about by the shimmer its surface
			// showed faint strips, the owner's words, where the edges of its plates were stepped from row to row)
			// (where there is terrain: its depth is under 1, which the albedo's alpha was read to ask: review SH7)
			bool molten = texelFetch(uLight, pixel, 0).z > 0.998 && here < 1.0;
			for (int tap = 0; tap < 3 && !molten; tap++) {
				ivec2 below = ivec2(pixel.x, max(pixel.y - int((tap == 0 ? 14.0 : tap == 1 ? 40.0 : 90.0) * unit), 0));
				float lavaDepth = texelFetch(uDepth, below, 0).r;
				if (texelFetch(uLight, below, 0).z > 0.998 && lavaDepth < 1.0) {
					if (lavaDepth < here) {
						vec4 there = uInverseViewProjection * vec4(vec3((vec2(below) + 0.5) / vec2(size), lavaDepth) * 2.0 - 1.0, 1.0);
						hot = max(hot, (1.0 - 0.3 * float(tap)) * (1.0 - smoothstep(20.0, 56.0, length(there.xyz / there.w))));
					}
				}
			}
#ifdef NETHER_SHIMMER
			// In the Nether with its atmosphere, the hot air the heat volume holds along the line of sight bends what is seen
			// through it as well, from any angle: the far shore across a lake, the rock beside a fall, a cavern over a lava river
			// (lib/nether.glsl). Within the same fifty-odd blocks; not lava itself, which is seen as it is.
			// (the heat volume, which the shimmer is built with: NetherAtmosphere)
#ifdef NETHER_HEAT
			if (!molten && here < 1.0) {
				vec4 seen = uInverseViewProjection * vec4(vec3((vec2(pixel) + 0.5) / vec2(size), here) * 2.0 - 1.0, 1.0);
				vec3 sight = seen.xyz / seen.w;
				float ends = length(sight), reach = min(ends, 56.0);
				vec3 way = sight / max(ends, 1.0e-4);
				for (int k = 1; k <= 3; k++) {
					float along = reach * float(k) / 4.0;
					hot = max(hot, smoothstep(0.25, 0.85, netherHeat(way * along).y) * (1.0 - smoothstep(20.0, 56.0, along)));
				}
			}
#endif
#endif
			if (hot > 0.0) {
				float turn = 6.2831853 * uTime.x / 180.0;
				float sway = sin(gl_FragCoord.y * 0.19 / unit + turn * 270.0) + 0.6 * sin(gl_FragCoord.y * 0.43 / unit - turn * 410.0 + gl_FragCoord.x * 0.05 / unit);
				int shift = int(round(sway * 1.7 * unit * hot * uLook.x));
#ifdef NETHER_SHIMMER
				// (and nothing is drawn from lava into a neighbour, so the edge of a fall or a lake does not smear)
				if (texelFetch(uLight, ivec2(clamp(pixel.x + shift, 0, size.x - 1), pixel.y), 0).z > 0.998)
					shift = 0;
#endif
				pixel.x = clamp(pixel.x + shift, 0, size.x - 1);
				screen.x += float(shift) / float(size.x);
			}
		}
#endif
		// And what is seen close beside a portal is not seen straight. Beside the frame of a Nether portal (marked in the
		// G-buffer: a quarter in the normal's spare number) it wavers as over a fire, both ways. Beside the End portal's
		// surface (253 of 255 in the glow) it is drawn in towards the portal, a little and slowly, as light is bent by
		// something heavy. Looked for a little way to each side on the screen, in what is not itself the portal.
		if (bentHere(pixel, uBendPortal)) {
			float own = texelFetch(uLight, pixel, 0).z;
			if (!(own > 0.988 && own < 0.996) && abs(texelFetch(uNormal, pixel, 0).b - 0.25) > 0.05) {
				vec2 drawn = vec2(0.0);
				float torn = 0.0;
				for (int tap = 0; tap < 4; tap++) {
					ivec2 way = tap == 0 ? ivec2(1, 0) : tap == 1 ? ivec2(-1, 0) : tap == 2 ? ivec2(0, 1) : ivec2(0, -1);
					ivec2 at = clamp(pixel + way * int(26.0 * unit), ivec2(0), size - 1);
					if (texelFetch(uDepth, at, 0).r >= 1.0)
						continue;
					float glow = texelFetch(uLight, at, 0).z;
					if (glow > 0.988 && glow < 0.996)
						drawn += vec2(way);
					else if (abs(texelFetch(uNormal, at, 0).b - 0.25) < 0.05)
						torn += 1.0;
				}
				float turn = 6.2831853 * uTime.x / 180.0;
				vec2 moved = drawn * (2.0 + 1.2 * sin(turn * 40.0 + gl_FragCoord.x * 0.03 / unit + gl_FragCoord.y * 0.04 / unit));
				if (torn > 0.0)
					// (waves about seventy pixels long at 1080 rows; at 27, as they first were, the owner found the wobble too tight)
					moved += min(torn, 2.0) * 1.3 * vec2(sin(gl_FragCoord.y * 0.09 / unit + turn * 300.0), sin(gl_FragCoord.x * 0.08 / unit - turn * 240.0));
				ivec2 by = ivec2(round(moved * unit * uLook.x));
				if (by != ivec2(0)) {
					ivec2 to = clamp(pixel + by, ivec2(0), size - 1);
					screen += vec2(to - pixel) / vec2(size);
					pixel = to;
				}
			}
		}
	}
#endif
	// where the surface is, relative to the camera
	float depth = texelFetch(uDepth, pixel, 0).r;
	vec4 clip = uInverseViewProjection * vec4(vec3(screen, depth) * 2.0 - 1.0, 1.0);
	vec3 position = clip.xyz / clip.w;
#ifdef LINEAR_DISTANCE
	// (review SH3: from the distance ahead the G-buffer wrote beside the depth, exact far off; the sky, which has none, as before)
	if (depth < 1.0)
		position = placeAtDistance(screen, texelFetch(uDepth, pixel, 0).g);
#endif
	// The way the face itself points, from how the position changes across the screen (the stored normal is the normal
	// map's). Wrong along the outlines of things, where neighbouring pixels are of different surfaces; it is used only
	// to nudge the shadow lookup, so that costs a pixel's width of error there.
	vec3 faceNormal = normalize(cross(dFdx(position), dFdy(position)));
#ifdef OUTLINE_AMBIENT
	// On an outline (a pixel with a neighbour on another surface: the relighting pass's test, foreign/light.frag) that
	// direction is no face's, and the light from all round was darkened for the surface's tilt from it, by up to two
	// thirds: a dark fringe along the outlines of things in shade and at night. There the light from all round is not
	// darkened for tilt (lib/lighting.glsl, faceUnknown); what else the direction is used for is as it was. A face of no
	// direction at all (the changes nought, and the sum no number) is taken to face the eye, as there. (Review SH2;
	// TerrainRenderer.OUTLINE_AMBIENT.)
	faceUnknown = abs(dFdx(depth)) + abs(dFdy(depth)) > 0.002 * (1.0 - depth) + 1.0e-5;
	if (any(isnan(faceNormal)) || any(isinf(faceNormal))) {
		faceNormal = -normalize(position);
		faceUnknown = true;
	}
#endif
	if (dot(faceNormal, position) > 0.0)
		faceNormal = -faceNormal;
	vec4 albedo = texelFetch(uAlbedo, pixel, 0);
	// not the engine's terrain: the sky, or whatever the game has drawn, stays as it is
	if (albedo.a == 0.0)
		discard;

	vec4 normalData = texelFetch(uNormal, pixel, 0);
#ifdef LAVA_FALL
	// (the side of a lava fall carries where the fall begins, the top of a stream the way it flows: terrain/gbuffer.frag,
	// lib/lava.glsl)
	int fallSteps = int(normalData.b * 1023.0 + 0.5) - LAVA_FALL_STEPS;
	lavaFallTop = fallSteps >= 0 && fallSteps < LAVA_FALL_REPEAT ? float(fallSteps) : -1.0;
	int flowSteps = int(normalData.b * 1023.0 + 0.5) - LAVA_FLOW_STEPS;
	lavaFlowTurns = flowSteps >= 0 && flowSteps < LAVA_FLOW_TURNS ? flowSteps : -1;
#endif
	vec3 normal = unpackNormal(normalData.xy * 2.0 - 1.0);
	// a plant is looked up in the shadow map from a little way towards the sun, clear of its own cards, and as a surface
	// facing up
	if (normalData.a > 0.5 && uDebug.y > 0.5) {
		shadowNudge = uSunDirection.xyz * 0.7;
		faceNormal = vec3(0.0, 1.0, 0.0);
		// (which is known)
		faceUnknown = false;
	}
	vec4 material = texelFetch(uMaterial, pixel, 0);
	vec4 lightData = texelFetch(uLight, pixel, 0);
#ifdef NETHER_AIR
	// (in the Nether with its atmosphere, lava glows through the fog at its own brightness, never faded into the Nether's
	// dark far colour: lib/terrain_frame.glsl, applyFog)
	netherLavaGlows = lightData.z > 0.998;
#endif
	vec2 light = lightData.xy * 255.0;

	int layer = int(uDebug.x);
	if (layer == 1) {
		fragColor = vec4(albedo.rgb, 1.0);
	} else if (layer == 2) {
		fragColor = vec4(normal * 0.5 + 0.5, 1.0);
	} else if (layer == 3) {
		// red: light from blocks, green: light from the sky
		fragColor = vec4(light / 240.0, 0.0, 1.0);
	} else if (layer == 4) {
		fragColor = vec4(vec3(material.z), 1.0);
	} else if (layer == 5) {
		// distance from the camera, white at 64 blocks
		fragColor = vec4(vec3(clamp(length(position) / 64.0, 0.0, 1.0)), 1.0);
	} else if (layer == 6) {
		fragColor = vec4(vec3(material.x), 1.0);
	} else if (layer == 7) {
		// reflectance; surfaces that are metal show gold
		fragColor = material.y >= 229.5 / 255.0 ? vec4(1.0, 0.75, 0.2, 1.0) : vec4(vec3(material.y * 255.0 / 229.0), 1.0);
	} else if (layer == 8) {
		fragColor = vec4(vec3(lightData.z), 1.0);
	} else if (layer == 9) {
		fragColor = vec4(vec3(sunArrives(position, faceNormal, lightData)), 1.0);
	} else if (layer == 11) {
		// Every surface as a perfect mirror, by the way its face points: how far what it found is trusted. Not what it
		// found: that is read from the last frame's picture, which while this layer shows is this layer.
		fragColor = vec4(vec3(sceneReflection(position, faceNormal, normalize(-position), 0.0).a), 1.0);
	} else if (layer == 10) {
		// the nearest light source that has shadow pictures: white where its light reaches, black in its shadow
		vec3 shown = vec3(0.35);
		// a carried light that has shadow pictures is shown in preference: it is last in the list, its pictures in place 7
		int last = int(uLightInfo.x) - 1;
		bool carried = last >= 0 && uLightColor[last].w > 1.1 && uLightColor[last].w < 1.5;
		if (carried && distance(uLightPlace[last].xyz, position) < uLightPlace[last].w)
			shown = vec3(lightShadow(7.0, position, faceNormal, uLightPlace[last].xyz, uLightPlace[last].w));
		for (int i = 0; i < int(uLightInfo.x) && !carried; i++) {
			if (uLightColor[i].w < 1.5)
				continue;
			if (distance(uLightPlace[i].xyz, position) < uLightPlace[i].w)
				shown = vec3(lightShadow(uLightColor[i].w - 2.0, position, faceNormal, uLightPlace[i].xyz, uLightPlace[i].w));
			break;
		}
		fragColor = vec4(shown, 1.0);
	} else if (uDebug.y > 0.5) {
		// The sun's shadow as rays found it, where there is such an answer: for the game's own terrain, which is what the
		// rays were sent through, and for far terrain when it was in the rays' world this frame too (uEntityShadow.x);
		// otherwise far terrain keeps its own shadow map. One ray a pixel gives an edge one pixel hard, so the pixel's answer
		// is taken with its four neighbours'.
#ifdef GL41
		// (OpenGL 4.1 has no rays and so no answers of theirs to read: left out, as a Mac's driver spends the time of these
		// readings on every pixel though none takes them; measured on an Apple M5, 56 frames a second with them, 85 without)
#else
		if (uEntityShadow.y > 0.5 && (uEntityShadow.x > 0.5 || uFar.y <= 0.0 || length(position.xz) < uFar.x)) {
			ivec2 last = textureSize(uDepth, 0) - 1;
			vec4 here = texelFetch(uTracedSun, pixel, 0);
			tracedSun = texelFetch(uTracedSunSteady, pixel, 0).r;
			// the colour stained glass gave the sun's light on its way here, steadied over time as the shadow is
			// (trace/denoise.frag, which takes it out of the sun's answer)
			tracedSunTint = texelFetch(uTracedTintSteady, pixel, 0).rgb;
			// the lamps' light likewise: how much of red, green and blue glass took out of it, 0 to 7 each, in the
			// whole part of the sun's answer above the sun's own colours (gfx.vk.TracedSun)
			float taken = floor(here.a);
			tracedLampTint = 1.0 - vec3(mod(floor(taken / 4096.0), 8.0), mod(floor(taken / 32768.0), 8.0), floor(taken / 262144.0)) / 7.0;
			tracedLights = uvec3(here.rgb + 0.5);
			tracedLightsKnown = true;
			// and the lamps whose light came through glass, each with its own colour: how many, in red's bits above its
			// lights', and the lamps themselves in the lamps' image (lib/lighting.glsl, lampEntry)
			tracedLampsListed = min(tracedLights.r >> LAMPS_LISTED_SHIFT, LAMPS_LISTED);
			if (tracedLampsListed > 0u) {
				uvec2 words = texelFetch(uTracedLamps, pixel, 0).xy;
				for (uint k = 0u; k < tracedLampsListed; k++)
					tracedLampEntries[k] = lampEntry(words, k);
			}
			// (where the rays asked each pixel about half the lamps, the other half's answers from the pixel beside, in the
			// next column, which asked about them: docs/phases/15-cost-of-the-frames-rays.md)
			if (uRayShares.x > 1.5) {
				tracedLampsHalved = true;
				tracedLampsParity = (pixel.x + int(uRayShares.y + 0.5)) & 1;
				ivec2 beside = ivec2(pixel.x < last.x ? pixel.x + 1 : max(pixel.x - 1, 0), pixel.y);
				vec4 there = texelFetch(uTracedSun, beside, 0);
				float besideTaken = floor(there.a);
				tracedLampTintBeside = 1.0 - vec3(mod(floor(besideTaken / 4096.0), 8.0), mod(floor(besideTaken / 32768.0), 8.0), floor(besideTaken / 262144.0)) / 7.0;
				tracedLightsBeside = uvec3(there.rgb + 0.5);
				tracedLampsListedBeside = min(tracedLightsBeside.r >> LAMPS_LISTED_SHIFT, LAMPS_LISTED);
				if (tracedLampsListedBeside > 0u) {
					uvec2 words = texelFetch(uTracedLamps, beside, 0).xy;
					for (uint k = 0u; k < tracedLampsListedBeside; k++)
						tracedLampEntriesBeside[k] = lampEntry(words, k);
				}
			}
			if (uEntityShadow.w > 0.5)
				tracedBounce = texelFetch(uTracedBounce, pixel, 0).rgb * uEntityShadow.w;
			// (the lamps' answers steadied over time, where they have been: then they are all that is read of the lamps. A
			// pixel the steadied picture holds nothing for is lit directly by no lamp that rays are asked about, and needs
			// no answers at all. uLamps.z 2: those lamps light no pixel of the screen, the pass that steadies them was not
			// run, and every pixel holds nothing, as the whole picture would)
			if (uLamps.z > 0.5) {
				if (uLamps.z < 1.5)
					tracedLampsSteady = texelFetch(uTracedLampsSteady, pixel, 0);
			} else {
				// (without it, the eight neighbours' answers too: a light is a little ball to the rays, each pixel's
				// ray going to its own place on it, so along a shadow's edge pixels disagree in a grain; each light's
				// reach is taken as the share of nine pixels that it reached)
				int around = 0;
				for (int dy = -1; dy <= 1; dy++)
					for (int dx = -1; dx <= 1; dx++)
						if (dx != 0 || dy != 0)
							tracedAround[around++] = uvec3(texelFetch(uTracedSun, clamp(pixel + ivec2(dx, dy), ivec2(0), last), 0).rgb + 0.5);
			}
		}
#endif
		// a smooth surface mirrors what the screen shows of the world
		// (but not one that is nothing but its own light, lava or the End portal's surface: the lighting returns its own
		// colour before it looks at what is mirrored, lib/lighting.glsl)
		if (material.x < 0.6 && !ownLightOnly(lightData)) {
			// (as a ray found it, where rays were sent: what is off the screen is mirrored too; where the ray went off into
			// the sky, or none was sent, the screen is searched as before and the stand-in sky fills in)
			// (softened by the surface's roughness: softMirror)
#ifdef GL41
			vec4 traced = vec4(0.0);
#else
			vec4 traced = uEntityShadow.z > 0.5 ? softMirror(pixel, screen, depth, position, normal, faceNormal, material.x) : vec4(0.0);
#endif
			reflectedScene = traced.a > 0.0 ? traced : sceneReflection(position, normal, normalize(-position), material.x);
		}
		// what the fog hides completely is not lit first
		float fromCamera = fogDistance(position);
#ifdef NETHER_AIR
		// (but lava is, in the Nether with its atmosphere: it glows through the fog however thick, out to where it is drawn)
		if (fromCamera >= uFogParams.y && uFogColor.a >= 1.0 && !lookSubmerged() && !netherLavaGlows)
#else
		if (fromCamera >= uFogParams.y && uFogColor.a >= 1.0 && !lookSubmerged())
#endif
			fragColor = vec4(uFogColor.rgb, 1.0);
		else if (normalData.b > 0.5)
			fragColor = vec4(farWater(albedo.rgb, normal, faceNormal, material, lightData, position, fromCamera) + screenGrain(), 1.0);
		else
		{
			// Under water, seen from under water, the sun's beam is a small part of the light: the water scatters most of
			// it on the way down, more the deeper, and what reaches the bed comes from the whole lit body of water above
			// and around it. So the beam is cut to a third at the surface and less below, and the water's own light is
			// added from all round in its place. (Lit as in air, every level stretch of sand was the brightest thing in
			// the picture: "the seabed appears self-illuminated rather than naturally lit".)
			float sunk = uLook.z - position.y;
			bool inWater = lookSubmerged() && sunk > 0.0;
			if (inWater)
				sunThroughWater = 0.32 * exp(-sunk * 0.11);
#ifdef NETHER_DARK
			// (in the Nether with its atmosphere the ground glows faintly with its own light: lib/nether.glsl)
			netherOwnGlow = true;
#endif
			vec3 surface = lookNight(lit(albedo.rgb, normal, faceNormal, material, lightData, position), length(position))
				+ lookRim(normal, position, smoothstep(0.3, 1.0, lightData.y * 255.0 / 240.0));
			if (inWater) {
				// the water's light from all round, on every face alike, by the surface's own colour
				surface += albedo.rgb * lookWaterBody(sunk * 0.5) * 0.55 * smoothstep(0.2, 0.9, lightData.y * 255.0 / 240.0);
				// and what is still bright is eased down: nothing on the bed is as bright as the surface above it
				float bright = dot(surface, LOOK_LUMA);
				surface *= 1.0 / (1.0 + 1.1 * max(bright - 0.32, 0.0));
			}
			// Seen from under water, the sea bed has the sun's light wandering on it in bright lines, gathered by the waves
			// above: fainter the deeper, and only where the sky is open above.
			float depth = uLook.z - position.y;
			if (lookSubmerged() && depth > 0.0 && normal.y > 0.3) {
				float showing = exp(-depth * 0.10) * smoothstep(0.3, 1.0, lightData.y * 255.0 / 240.0) * lookDay() * (1.0 - uLook.w);
				if (showing > 0.02) {
					vec2 bed = waterPlace(position) + uSunDirection.xz * depth * 0.4;
					vec2 lean = waterRipples(bed * 1.7, uTime.x) + waterRipples(bed.yx * 1.1 + 40.0, uTime.x);
					surface *= 1.0 + 0.4 * (1.0 - smoothstep(0.0, 0.05, abs(lean.x - lean.y))) * showing;
				}
			}
			// (with the screen's grain: lib/screen_grain.glsl)
			fragColor = vec4(lookFog(surface, position, fromCamera) + screenGrain(), 1.0);
		}
	} else {
		float shade = faceShade(normal, normalData.a > 0.5);
		vec3 color = albedo.rgb * material.z * shade * lightmapColor(uLightmap, light).rgb;
		fragColor = vec4(applyFog(color, fogDistance(position)), 1.0);
	}
#ifdef NETHER_HEAT
	// (the Nether's heat volume drawn over the terrain in false colour, -Daetheris.netherHeatShown: the lava light that
	// reaches the air in red, how hot it is in green, read half a block out from each surface; lib/nether.glsl)
	if (uNetherVolume.w > 0.5) {
		vec2 heat = netherHeat(position + faceNormal * 0.5);
		fragColor.rgb = mix(fragColor.rgb, vec3(heat.x, heat.y, 0.12), 0.75);
	}
#endif
}
#ifdef SCENE_FLOAT
#undef main
#ifdef SCENE_LIGHT
// Where the float scene holds light (SCENE_LIGHT; review SH15, stage 2), it keeps the light the lit terrain's finished
// colour stands for (lib/screen_fit.glsl).
#include "lib/screen_fit.glsl"
#endif
void main() {
	resolveMain();
	sceneColor = clamp(fragColor, 0.0, 1.0);
#ifdef SCENE_LIGHT
	// (with the light above what the screen can show of the light the surface was lit by: lib/screen_fit.glsl)
	sceneColor.rgb = sceneLight(sceneColor.rgb, sceneCore);
#endif
	// (screenGrain is nought here, and says whether it was asked for: lib/screen_grain.glsl)
	if (screenGrained)
		fragColor.rgb += frameGrain();
}
#endif
