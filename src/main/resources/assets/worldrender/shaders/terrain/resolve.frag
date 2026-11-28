#version 460 core
// Turns the G-buffer into the picture, for every pixel the engine's terrain covers. At this stage of the project it
// applies the game's own shading (lightmap, face shade, fog), so the result matches vanilla; the engine's lighting
// replaces this.

#include "lib/terrain_frame.glsl"

layout(binding = 0) uniform sampler2D uAlbedo;
layout(binding = 1) uniform sampler2D uNormal;
layout(binding = 2) uniform sampler2D uMaterial;
layout(binding = 3) uniform sampler2D uLight;
layout(binding = 4) uniform sampler2D uDepth;
layout(binding = 5) uniform sampler2D uLightmap;

in vec2 vScreen;

layout(location = 0) out vec4 fragColor;

void main() {
	ivec2 pixel = ivec2(gl_FragCoord.xy);
	vec4 albedo = texelFetch(uAlbedo, pixel, 0);
	// not the engine's terrain: the sky, or whatever the game has drawn, stays as it is
	if (albedo.a == 0.0)
		discard;

	vec4 normalData = texelFetch(uNormal, pixel, 0);
	vec3 normal = unpackNormal(normalData.xy * 2.0 - 1.0);
	vec4 material = texelFetch(uMaterial, pixel, 0);
	vec2 light = texelFetch(uLight, pixel, 0).xy * 255.0;
	float depth = texelFetch(uDepth, pixel, 0).r;

	// where the surface is, relative to the camera
	vec4 clip = uInverseViewProjection * vec4(vec3(vScreen, depth) * 2.0 - 1.0, 1.0);
	vec3 position = clip.xyz / clip.w;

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
	} else {
		float shade = faceShade(normal, normalData.a > 0.5);
		vec3 color = albedo.rgb * material.z * shade * lightmapColor(uLightmap, light).rgb;
		fragColor = vec4(applyFog(color, fogDistance(position)), 1.0);
	}
}
