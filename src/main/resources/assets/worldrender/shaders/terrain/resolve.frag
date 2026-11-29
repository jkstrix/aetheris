#version 460 core
// Turns the G-buffer into the picture, for every pixel the engine's terrain covers: lit by the sun or moon and the
// game's light levels according to each surface's material, or, when the engine's lighting is switched off, shaded
// exactly as the game shades it (lightmap, face shade, fog).

#include "lib/terrain_frame.glsl"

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
// the entities as the sun sees them; bound only when uEntityShadow.x says there is such a map
layout(binding = 10) uniform sampler2DShadow uEntityShadows;
// the picture as it stood when the last frame's solid world was finished
layout(binding = 9) uniform sampler2D uHistory;

in vec2 vScreen;

layout(location = 0) out vec4 fragColor;

#include "lib/lighting.glsl"
#define SCENE_DEPTH uDepth
#define SCENE_MASK uAlbedo
#include "lib/reflection.glsl"

void main() {
	ivec2 pixel = ivec2(gl_FragCoord.xy);
	// where the surface is, relative to the camera
	float depth = texelFetch(uDepth, pixel, 0).r;
	vec4 clip = uInverseViewProjection * vec4(vec3(vScreen, depth) * 2.0 - 1.0, 1.0);
	vec3 position = clip.xyz / clip.w;
	// The way the face itself points, from how the position changes across the screen (the stored normal is the normal
	// map's). Wrong along the outlines of things, where neighbouring pixels are of different surfaces; it is used only
	// to nudge the shadow lookup, so that costs a pixel's width of error there.
	vec3 faceNormal = normalize(cross(dFdx(position), dFdy(position)));
	if (dot(faceNormal, position) > 0.0)
		faceNormal = -faceNormal;
	vec4 albedo = texelFetch(uAlbedo, pixel, 0);
	// not the engine's terrain: the sky, or whatever the game has drawn, stays as it is
	if (albedo.a == 0.0)
		discard;

	vec4 normalData = texelFetch(uNormal, pixel, 0);
	vec3 normal = unpackNormal(normalData.xy * 2.0 - 1.0);
	// a plant is looked up in the shadow map from a little way towards the sun, clear of its own cards, and as a surface
	// facing up
	if (normalData.a > 0.5 && uDebug.y > 0.5) {
		shadowNudge = uSunDirection.xyz * 0.7;
		faceNormal = vec3(0.0, 1.0, 0.0);
	}
	vec4 material = texelFetch(uMaterial, pixel, 0);
	vec4 lightData = texelFetch(uLight, pixel, 0);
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
		// a smooth surface mirrors what the screen shows of the world
		if (material.x < 0.6)
			reflectedScene = sceneReflection(position, normal, normalize(-position), material.x);
		fragColor = vec4(applyFog(lit(albedo.rgb, normal, faceNormal, material, lightData, position), fogDistance(position)), 1.0);
	} else {
		float shade = faceShade(normal, normalData.a > 0.5);
		vec3 color = albedo.rgb * material.z * shade * lightmapColor(uLightmap, light).rgb;
		fragColor = vec4(applyFog(color, fogDistance(position)), 1.0);
	}
}
