#version 460 core
// The engine's sky, drawn over the whole frame where the game would draw its own: before the terrain, and before
// anything another mod draws at a distance, all of which is then drawn over it (docs/architecture/11-sky-and-atmosphere.md).

#include "lib/terrain_frame.glsl"
#include "lib/sky.glsl"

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
#ifdef SCENE_LIGHT
	// (the sky's light kept, for what of it is above what the screen can show: the sun's glare, lib/screen_fit.glsl)
	vec3 light = skyLight(direction);
	vec3 colour = lookNightSky(lookTwilightSky(lookSkyColour(pow(1.0 - exp(-light * uTime.z), vec3(1.0 / 2.2)), direction), direction), direction);
#else
	vec3 colour = lookNightSky(lookTwilightSky(lookSkyColour(pow(1.0 - exp(-skyLight(direction) * uTime.z), vec3(1.0 / 2.2)), direction), direction), direction);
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
