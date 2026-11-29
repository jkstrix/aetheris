#version 460 core
// Relights what the game and other mods drew over the terrain (see foreign/copy.frag), so that it sits in the same
// light as the terrain: the sun and its shadows, less light from the sky, and the same fitting to the screen.
//
// Those pixels arrive already lit by whoever drew them. Their own colour is not known, only the lit result, so the
// game's lighting is divided out as nearly as it can be estimated and the engine's put in its place. The estimate uses
// the light levels of the terrain behind the pixel, which for a creature standing on the ground are near enough its own;
// where there is no terrain behind (something against the sky) full sky light is assumed. The game's own shading by
// direction stays in the colour; it is mild and gives shape.

#include "lib/terrain_frame.glsl"

layout(binding = 0) uniform sampler2D uForeign;
layout(binding = 1) uniform sampler2D uForeignDepth;
layout(binding = 2) uniform sampler2D uAlbedo;
layout(binding = 3) uniform sampler2D uLight;
layout(binding = 5) uniform sampler2D uLightmap;
layout(binding = 6) uniform sampler2DShadow uShadowNear;
layout(binding = 7) uniform sampler2DShadow uShadowWide;

#include "lib/lighting.glsl"

in vec2 vScreen;

layout(location = 0) out vec4 fragColor;

void main() {
	ivec2 pixel = ivec2(gl_FragCoord.xy);
	// where the surface is, and which way it faces, from the depth it was drawn at
	float depth = texelFetch(uForeignDepth, pixel, 0).r;
	vec4 clip = uInverseViewProjection * vec4(vec3(vScreen, depth) * 2.0 - 1.0, 1.0);
	vec3 position = clip.xyz / clip.w;
	vec3 faceNormal = normalize(cross(dFdx(position), dFdy(position)));
	if (dot(faceNormal, position) > 0.0)
		faceNormal = -faceNormal;
	vec4 drawn = texelFetch(uForeign, pixel, 0);
	if (drawn.a == 0.0)
		discard;
	// an outline pixel has a neighbour on another surface, and no direction can be had from it: it is lit as if it
	// faced half towards the sun
	bool outline = abs(dFdx(depth)) + abs(dFdy(depth)) > 0.002 * (1.0 - depth) + 1.0e-5;

	// The hand is lit as the place the player stands is lit, and shadowed if that place is. It is drawn with a view of
	// its own, so its position and direction as worked out above are not to be trusted: it is lit as if it faced half
	// towards the sun, with a little of its shape kept.
	bool hand = uPyramid.w > 0.5;
	vec2 levels = hand ? vec2(uSunDirection.w, uSunColor.w)
		: (texelFetch(uAlbedo, pixel, 0).a > 0.0 ? texelFetch(uLight, pixel, 0).xy * 255.0 : vec2(0.0, 240.0));
	vec3 fromBlocks = toLinear(lightmapColor(uLightmap, vec2(levels.x, 0.0)).rgb);
	vec3 gameLight = toLinear(lightmapColor(uLightmap, levels).rgb);
	vec3 fromSky = max(gameLight - fromBlocks, 0.0);

	// Softer than terrain's: a creature is not made of flat faces, and the direction worked out from depth is coarse.
	// A surface turned from the sun still takes a little of it, so no side of a creature goes flat black.
	float towards = dot(faceNormal, uSunDirection.xyz);
	float facing = outline ? 0.5 : mix(max(towards, 0.0), towards * 0.5 + 0.5, 0.5);
	if (hand) {
		facing = mix(0.5, facing, 0.4);
		position = vec3(0.0);
		faceNormal = uSunDirection.xyz;
	}
	vec3 sun = uSunColor.rgb * facing * sunArrives(position, faceNormal, vec4(levels / 255.0, 0.0, 1.0));
	vec3 engineLight = fromBlocks + fromSky * SKY_FILL + sun;
	// never more than a few times brighter than drawn: in deep darkness the game's light is nearly nothing to divide by
	vec3 change = min(engineLight / max(gameLight, vec3(0.02)), vec3(6.0));
	fragColor = vec4(toScreen(toLinear(drawn.rgb) * change), 1.0);
}
