#version 460 core
// The engine's sky, drawn over the whole frame where the game would draw its own: before the terrain, and before
// anything another mod draws at a distance, all of which is then drawn over it (docs/architecture/11-sky-and-atmosphere.md).

#include "lib/terrain_frame.glsl"
#include "lib/sky.glsl"
#ifdef END_SKY
// In the End with its atmosphere (work list O6, E3): a sky of its own kind in the place of the game's stars
#include "lib/end_sky.glsl"
#endif

in vec2 vScreen;

layout(location = 0) out vec4 fragColor;
#ifdef SCENE_FLOAT
// Built for the float scene (review SH15; TerrainRenderer.SCENE_FLOAT), the sky is drawn into the game's frame as ever
// and into the float scene beside it, there without the grain (which the fit adds: util/fit.frag) and not cut to eight
// bits; held to the range the frame holds it to. Where the float scene holds light (SCENE_LIGHT; review SH15, stage 2), it
// keeps the light that colour stands for (lib/screen_fit.glsl).
layout(location = 1) out vec4 sceneColor;
#ifdef SCENE_LIGHT
#include "lib/screen_fit.glsl"
#endif
#endif

#if defined(SKY_SKIPS) || defined(SKY_FILL)
// Where last frame's terrain covered the sky round about (sky/sky_cover.frag; review SH11, terrain.SkyCover), a tile of 16
// by 16 pixels to a texel: 1 where the sky is not shaded at first.
layout(binding = 0) uniform sampler2D uSkyCover;
#endif
#ifdef SKY_FILL
// The terrain's depth, once the solid terrain (far terrain with it) has been drawn: 1 where there is none
layout(binding = 1) uniform sampler2D uTerrainDepth;
#endif

void main() {
#ifdef SKY_SKIPS
	// (left for the terrain to cover, and shaded after it where it did not: SKY_FILL)
	if (texelFetch(uSkyCover, ivec2(gl_FragCoord.xy) / 16, 0).r > 0.5)
		discard;
#endif
#ifdef SKY_FILL
	// the pixels left above that the terrain did not cover after all; every other pixel is as it is
	ivec2 pixel = ivec2(gl_FragCoord.xy);
	if (texelFetch(uSkyCover, pixel / 16, 0).r < 0.5 || texelFetch(uTerrainDepth, pixel, 0).r < 1.0)
		discard;
#endif
	// which way this pixel looks
	vec4 far = uInverseViewProjection * vec4(vec3(vScreen, 1.0) * 2.0 - 1.0, 1.0);
	vec3 direction = normalize(far.xyz / far.w);
	// fitted to the screen as the terrain is (lib/lighting.glsl, toScreen), so the two meet at the horizon
#ifdef END_SKY
	// (the End's, as the screen shows it, and the light that stands for, for the float scene: lib/end_sky.glsl)
	vec3 colour = endSky(direction);
#ifdef SCENE_LIGHT
	vec3 light = endLightOf(colour);
#endif
#else
#ifdef SCENE_LIGHT
	// (the sky's light kept, for what of it is above what the screen can show: the sun's glare, lib/screen_fit.glsl)
	vec3 light = skyLight(direction);
	vec3 colour = lookNightSky(lookTwilightSky(lookSkyColour(pow(1.0 - exp(-light * uTime.z), vec3(1.0 / 2.2)), direction), direction), direction);
#else
	vec3 colour = lookNightSky(lookTwilightSky(lookSkyColour(pow(1.0 - exp(-skyLight(direction) * uTime.z), vec3(1.0 / 2.2)), direction), direction), direction);
#endif
#endif
#ifdef SEA_EDGE_FOG
	// Seen from under water, the sky is what is left where the world drawn has ended: past the game's chunks and the far
	// sea bed, and wherever far water's surface is not drawn over the eye (its top is not drawn from below). Shown as it
	// is, the end of the world under water was the bright sky, where everything nearer had gone into the water's own blue
	// (the owner, 2026-12-03: "at the end of rendering distance underwater should fog"). So it is coloured as the water
	// colours what is seen through it (lib/look.glsl, lookWater), as from a long way off: looking level or down, nothing
	// but the water's own light; looking up, the underside of the surface as terrain/forward.frag draws it, the deeper
	// water's colour mirrored, seen through the water up to it. In the round window on the sky overhead, open by day, the
	// sky is left as it is: there terrain/forward.frag lays the surface over it as before, and beyond the window that
	// surface hides it wholly, so where near water's surface is drawn nothing changes. (TerrainRenderer.SEA_EDGE_FOG)
	if (lookSubmerged()) {
		// (as terrain/forward.frag has the window and the colour beyond it: the line of sight bent as it leaves the water,
		// and the window closed as the light goes)
		float bent = 1.0 - 1.33 * 1.33 * (1.0 - direction.y * direction.y);
		float window = direction.y > 0.0 ? smoothstep(0.0, 0.16, bent) : 0.0;
		float dark = 1.0 - smoothstep(LOOK_WATER_NIGHT, 0.30, lookWaterLight());
		// (four hundred blocks: farther than the water lets anything through from, and past the surface looking up)
		vec3 water = lookWater(lookWaterBody(uLook.z + 9.0) * 1.15, direction * 400.0);
		colour = mix(water, colour, window * (1.0 - dark));
#ifdef SCENE_LIGHT
		// (none of the sun's light above what the screen shows is kept but in the window)
		light *= window * (1.0 - dark);
#endif
	}
#endif
	// a grain finer than one step of the screen's range: without it a sky this smooth shows as bands
	float grain = fract(sin(dot(gl_FragCoord.xy, vec2(12.9898, 78.233))) * 43758.5453);
	fragColor = vec4(colour + (grain - 0.5) / 255.0, 1.0);
#ifdef SCENE_FLOAT
#ifdef SCENE_LIGHT
	sceneColor = vec4(sceneLight(colour, light), 1.0);
#else
	sceneColor = vec4(clamp(colour, 0.0, 1.0), 1.0);
#endif
#endif
}
