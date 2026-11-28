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
// the terrain's depth as the sun sees it; bound only when uShadow.z says there is one
layout(binding = 6) uniform sampler2DShadow uShadowMap;

in vec2 vScreen;

layout(location = 0) out vec4 fragColor;

const float PI = 3.14159265359;
// How bright the finished picture is made before it is fitted to the screen's range.
const float EXPOSURE = 0.35;
// How much of the sky's share of the game's light is kept as light from all round, the sun now being lit separately.
const float SKY_FILL = 0.5;

vec3 toLinear(vec3 c) {
	return pow(c, vec3(2.2));
}

// Fits bright values into the screen's range with a film-like curve (Narkowicz's fit of the ACES curve).
vec3 toScreen(vec3 c) {
	c *= EXPOSURE;
	c = clamp(c * (2.51 * c + 0.03) / (c * (2.43 * c + 0.59) + 0.14), 0.0, 1.0);
	return pow(c, vec3(1.0 / 2.2));
}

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
// of the shadow map (0 well inside, 1 at the edge and beyond). The map is read at sixteen places spread evenly over a
// disc two and a half texels in radius, each read already blended over four texels, so a shadow's edge is a few texels
// soft and the map's own grid does not show in it.
vec2 castShadow(vec3 position, vec3 faceNormal) {
	// Looked up a little way off the surface, for the same reason the map is drawn with a bias. Off along the face
	// itself: the normal map's direction changes from pixel to pixel and would make the shadow's edge follow it.
	vec4 clip = uShadowViewProjection * vec4(position + faceNormal * 0.03, 1.0);
	float edge = smoothstep(0.85, 1.0, max(max(abs(clip.x), abs(clip.y)), abs(clip.z)));
	if (edge >= 1.0)
		return vec2(1.0, 1.0);
	vec3 place = clip.xyz * 0.5 + 0.5;
	float texel = 1.0 / uShadow.x;

	// Each of the sixteen places is somewhere else on the face, and the face is at a different depth there: the lower
	// the sun, the more different. Comparing them all with the depth at the middle makes a face shade itself in
	// streaks. So the face's own slope in the map is worked out, and each place is compared with the face's depth at
	// that place. (The face's direction as the map measures it: the map's axes are square to one another but scaled
	// differently, so each component is divided by its axis's scale twice.)
	mat3 toMap = mat3(uShadowViewProjection);
	vec3 across = vec3(toMap[0][0], toMap[1][0], toMap[2][0]), up = vec3(toMap[0][1], toMap[1][1], toMap[2][1]),
		away = vec3(toMap[0][2], toMap[1][2], toMap[2][2]);
	vec3 inMap = vec3(dot(faceNormal, across) / dot(across, across), dot(faceNormal, up) / dot(up, up), dot(faceNormal, away) / dot(away, away));
	// depth gained per unit moved across and up the map; a face turned to the sun has inMap.z below zero
	vec2 slope = -inMap.xy / min(inMap.z, -1.0e-6);
	// a face nearly edge-on to the sun slopes without limit; it is all but unlit anyway, so the slope is held
	float steepest = 0.004 / (3.5 * texel);
	slope = clamp(slope, -steepest, steepest);

	float lit = 0.0;
	for (int i = 0; i < 16; i++) {
		// Vogel's spiral: each place a golden angle on from the last, at a radius that keeps them evenly dense
		float angle = float(i) * 2.39996323;
		float radius = sqrt((float(i) + 0.5) / 16.0) * 2.5 * texel;
		vec2 offset = vec2(cos(angle), sin(angle)) * radius;
		lit += texture(uShadowMap, vec3(place.xy + offset, place.z + dot(slope, offset)));
	}
	return vec2(lit / 16.0, edge);
}

// How much of the sun's light arrives at a surface point, 0 to 1: past other blocks, past the surface's own relief,
// and not at all on a face turned from the sun.
float sunArrives(vec3 position, vec3 faceNormal, vec4 lightData) {
	// Where there is no shadow map, the game's sky light stands in for one: full only where the sky is open overhead.
	float arrives = smoothstep(11.0 / 15.0, 1.0, lightData.y * 255.0 / 240.0);
	if (uShadow.z > 0.5) {
		vec2 shadow = castShadow(position, faceNormal);
		arrives = mix(shadow.x, arrives, shadow.y);
	}
	return arrives * lightData.w;
}

// The engine's lighting of one surface point; the result is ready for the screen but has no fog.
vec3 lit(vec3 albedoScreen, vec3 normal, vec3 faceNormal, vec4 material, vec4 lightData, vec3 position) {
	vec3 albedo = toLinear(albedoScreen);
	vec3 toCamera = normalize(-position);
	vec3 toSun = uSunDirection.xyz;
	bool metal;
	vec3 f0 = reflectance(material.y, albedo, metal);
	// A metal scatters no light: all it shows is reflection. Until the engine draws reflections, a metal is lit as if it
	// scattered its own colour, which is what a blurred reflection of evenly bright surroundings would look like.
	vec3 scatters = metal ? f0 * 0.6 : albedo;
	// LabPBR's smoothness is perceptual: roughness as the highlight's shape uses it is its complement squared
	float roughness = max(material.x * material.x, 0.02);

	// the sun or moon: light scattered evenly, and a highlight (GGX, with Smith's shadowing and Schlick's fresnel)
	float facing = max(dot(normal, toSun), 0.0);
	vec3 sun = vec3(0.0);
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
		vec3 scattered = metal ? scatters : scatters * (1.0 - fresnel);
		sun = (scattered + highlight * PI) * uSunColor.rgb * facing * sunArrives(position, faceNormal, lightData);
	}

	// light from all round: the game's light levels, with the sky's share turned down and a little more from above
	vec2 levels = lightData.xy * 255.0;
	vec3 fromBlocks = toLinear(lightmapColor(uLightmap, vec2(levels.x, 0.0)).rgb);
	vec3 fromSky = max(toLinear(lightmapColor(uLightmap, levels).rgb) - fromBlocks, 0.0);
	vec3 around = fromBlocks + fromSky * SKY_FILL * (0.7 + 0.3 * normal.y);
	vec3 fill = scatters * around * material.z;

	vec3 glow = albedo * lightData.z * 3.0;
	return toScreen(sun + fill + glow);
}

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
	} else if (uDebug.y > 0.5) {
		fragColor = vec4(applyFog(lit(albedo.rgb, normal, faceNormal, material, lightData, position), fogDistance(position)), 1.0);
	} else {
		float shade = faceShade(normal, normalData.a > 0.5);
		vec3 color = albedo.rgb * material.z * shade * lightmapColor(uLightmap, light).rgb;
		fragColor = vec4(applyFog(color, fogDistance(position)), 1.0);
	}
}
