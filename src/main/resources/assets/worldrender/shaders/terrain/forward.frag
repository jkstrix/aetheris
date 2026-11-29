#version 460 core
// See forward.vert. Lit by the engine (sun, shadows, materials, and a reflection of the sky that strengthens as the
// surface is seen more edge-on), or, when the engine's lighting is switched off, shaded exactly as the game shades it.

#include "lib/terrain_frame.glsl"

layout(binding = 0) uniform sampler2D uAtlas;
layout(binding = 1) uniform sampler2D uLightmap;
layout(binding = 2) uniform sampler2D uNormalAtlas;
layout(binding = 3) uniform sampler2D uSpecularAtlas;
layout(binding = 6) uniform sampler2DShadow uShadowNear;
layout(binding = 7) uniform sampler2DShadow uShadowWide;

#include "lib/lighting.glsl"
#include "lib/water.glsl"

in vec2 vUv;
in vec4 vColor;
in vec3 vVanillaShade;
in float vOcclusion;
in vec2 vLight;
in vec3 vPosition;
flat in vec3 vNormal;
flat in vec3 vTangent;
flat in float vHandedness;
flat in uint vFlags;
in float vStill;

layout(location = 0) out vec4 fragColor;

void main() {
	// the game's "cutout" layer reads the full-size texture only; its other layers use mip levels
	bool noMips = (vFlags & FLAG_NO_MIPS) != 0u;
	vec4 color = (noMips ? textureLod(uAtlas, vUv, 0.0) : texture(uAtlas, vUv)) * vColor;

	// the game's thresholds: 0.1 for "cutout", 0.5 for "cutout mipped"
	if ((vFlags & FLAG_CUTOUT) != 0u && color.a < (noMips ? 0.1 : 0.5))
		discard;

	float fromCamera = fogDistance(vPosition);
	if (uDebug.y < 0.5) {
		fragColor = vec4(applyFog(color.rgb * vVanillaShade, fromCamera), color.a);
		return;
	}

	// what the surface is: water is smooth and reflects 2% straight on, whatever the pack says; the rest is read from
	// the pack's maps as solid terrain's is
	bool fluid = (vFlags & FLAG_FLUID) != 0u;
	vec3 normal = vNormal;
	vec4 material = vec4(0.12, 0.02, vOcclusion, 0.0);
	float glow = 0.0;
	if (!fluid) {
		vec4 normalMap = noMips ? textureLod(uNormalAtlas, vUv, 0.0) : texture(uNormalAtlas, vUv);
		vec4 specularMap = noMips ? textureLod(uSpecularAtlas, vUv, 0.0) : texture(uSpecularAtlas, vUv);
		vec2 tilt = clamp((normalMap.xy * 255.0 - 128.0) / 127.0, -1.0, 1.0);
		vec3 down = cross(vNormal, vTangent) * vHandedness;
		normal = normalize(vTangent * tilt.x + down * tilt.y + vNormal * sqrt(max(0.0, 1.0 - dot(tilt, tilt))));
		material = vec4(1.0 - specularMap.r, specularMap.g, vOcclusion * normalMap.b, specularMap.b);
		glow = specularMap.a > 0.999 ? 0.0 : specularMap.a;
	}
	// Still water's top points the way the swell and the ripples tilt it (flowing water keeps its own flat faces). The ripples flatten with distance, where they would
	// be finer than the picture's pixels; the swell, being long, is kept much farther.
	if (fluid && vNormal.y > 0.9 && vStill > 0.999 && uTime.y > 0.0) {
		vec2 place = waterPlace(vPosition);
		float away = length(vPosition);
		vec2 slope;
		waterSwell(place, uTime.x, slope);
		slope = slope * (1.0 - smoothstep(96.0, 256.0, away)) + waterRipples(place, uTime.x) * (1.0 - smoothstep(24.0, 96.0, away));
		slope *= uTime.y;
		normal = normalize(vec3(-slope.x, 1.0, -slope.y));
	}
	// seen from behind (the underside of a water surface from below), the surface faces the viewer
	vec3 toCamera = normalize(-vPosition);
	vec3 faceNormal = dot(vNormal, toCamera) < 0.0 ? -vNormal : vNormal;
	if (dot(normal, toCamera) < 0.0)
		normal = reflect(normal, toCamera) * -1.0;

	vec4 lightData = vec4(vLight, glow, smoothstep(0.0, 0.08, dot(faceNormal, uSunDirection.xyz)));
	vec3 shine;
	reflectSurroundings = false;
	vec3 scattered = surfaceLight(toLinear(color.rgb), normal, faceNormal, material, lightData, vPosition, shine);

	// The sky, mirrored: little of it straight on, nearly all of it edge-on, less from a rough surface, and none where
	// the sky cannot be seen from. What is mirrored is a stand-in for the surroundings (lib/lighting.glsl, surroundings).
	bool metal;
	vec3 f0 = reflectance(material.y, toLinear(color.rgb), metal);
	float smoothness = 1.0 - material.x;
	vec3 mirrored = f0 + (1.0 - f0) * pow(1.0 - max(dot(normal, toCamera), 0.0), 5.0);
	mirrored *= smoothness * smoothness;
	float skySeen = smoothstep(0.3, 1.0, vLight.y * 255.0 / 240.0);
	vec3 reflected = shine + surroundings(reflect(-toCamera, normal), material.x, skySeen) * mirrored;

	// What is mirrored covers what is behind the surface, however clear the surface is: so the surface is made as
	// opaque as its own colour and its mirroring together make it, and its colour is set so the mix comes out right.
	float strength = clamp(max(max(mirrored.r, mirrored.g), mirrored.b) * skySeen + dot(shine, vec3(0.3)), 0.0, 1.0);
	float alpha = 1.0 - (1.0 - color.a) * (1.0 - strength);
	vec3 picture = toScreen((scattered * color.a + reflected) / max(alpha, 1.0e-3));
	fragColor = vec4(applyFog(picture, fromCamera), alpha);
}
