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
// the light sources' shadow pictures; bound only when some light has them
layout(binding = 8) uniform sampler2DShadow uLightShadows;
// which light sources matter in each cell of the space round the camera; bound only when uLightGrid.w says so
layout(binding = 11) uniform sampler2D uLightCells;
// the entities as the sun sees them; bound only when uEntityShadow.x says there is such a map
layout(binding = 10) uniform sampler2DShadow uEntityShadows;
// the solid terrain behind and around: its depth this frame and (alpha) where that depth is real; and the picture as it
// stood when the last frame's solid world was finished
layout(binding = 4) uniform sampler2D uSceneDepth;
layout(binding = 5) uniform sampler2D uSceneMask;
layout(binding = 9) uniform sampler2D uHistory;
// the picture as it stood just before the blended terrain was drawn: what is behind the water
layout(binding = 12) uniform sampler2D uBehind;

#include "lib/lighting.glsl"
#define SCENE_DEPTH uSceneDepth
#define SCENE_MASK uSceneMask
#include "lib/reflection.glsl"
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
in float vOpen;

layout(location = 0) out vec4 fragColor;

// The haze of the air between the eye and a thing, laid over its colour: the same haze the solid world has
// (sky/volumetric.frag), which is drawn before the water and so never reaches it. Without it distant water was the one
// clear thing in a hazy view, and met the sky at a hard line. On water it gathers half as fast again, so that a lake
// goes over into the sky's colour before it reaches the horizon.
vec3 hazed(vec3 colour, float away, bool water) {
	float toFog = clamp(away / max(uFogParams.x, 48.0), 0.0, 1.0);
	float low = 1.0 - smoothstep(0.1, 0.6, uSunDirection.y);
	float veil = min(uDepthScale.z * (0.44 + 0.12 * low) * pow(toFog, 0.9) * (water ? 1.5 : 1.0), 0.9);
	return mix(colour, uFogColor.rgb, veil);
}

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
		// The swell's lean fades with distance sooner than the swell itself: far off, with the ripples gone, a few long
		// trains of waves leaning the surface this way and that showed as stripes across the water.
		slope = slope * waterSwellSize(vOpen) * (1.0 - smoothstep(36.0, 120.0, away)) + waterRipples(place, uTime.x) * waterWind(place, uTime.x) * (1.0 - smoothstep(24.0, 96.0, away));
		slope *= uTime.y;
		normal = normalize(vec3(-slope.x, 1.0, -slope.y));
		// How rough the water is, as a mirror: smooth in the slicks and rough in the wind's lanes, and rougher with
		// distance, where the ripples can no longer be seen one by one and what they did to the surface's lean becomes
		// what they do to its sheen. So near water has ripples, middling water has structure, and far water has lanes.
		material.x = mix(0.05, 0.36, waterLanes(place, uTime.x)) + 0.10 * smoothstep(40.0, 200.0, away);
	}
	// Flowing and falling water is broken and full of air: it is rough, and shows its own texture, where a still pool is
	// a mirror. (Treated as a mirror too, a waterfall's steep faces showed nothing but pale sky.)
	if (fluid && !(vNormal.y > 0.9 && vStill > 0.999))
		material.x = 0.62;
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
	// what the screen shows of the world where the mirrored line of sight meets it, and the stand-in where it shows nothing
	// (not looked for where the surface mirrors too little for it to show: water seen from above, mostly)
	vec4 seen = max(max(mirrored.r, mirrored.g), mirrored.b) > 0.05 ? sceneReflection(vPosition, normal, toCamera, material.x) : vec4(0.0);
	vec3 reflected = shine + mix(surroundings(reflect(-toCamera, normal), material.x, skySeen), seen.rgb, seen.a) * mirrored;

	// What is mirrored covers what is behind the surface, however clear the surface is: so the surface is made as
	// opaque as its own colour and its mirroring together make it, and its colour is set so the mix comes out right.
	float strength = clamp(max(max(mirrored.r, mirrored.g), mirrored.b) * skySeen + dot(shine, vec3(0.3)), 0.0, 1.0);
	float alpha = 1.0 - (1.0 - color.a) * (1.0 - strength);
	vec3 picture = toScreen((scattered * color.a + reflected) / max(alpha, 1.0e-3));
	// Water is looked through, and bends what is seen through it. The line of sight is bent on entering the water by the
	// way the surface leans at that very point (Snell's law, water being a third denser to light than air), and goes on
	// through the water to whatever is below. So each wave is a lens: what lies under it is seen a little out of place,
	// more the deeper the water under it and the more the wave leans, and a great deal more at a glancing angle than
	// straight down. Nothing is moved that the surface's own shape does not move.
	if (fluid && dot(vNormal, toCamera) > 0.0) {
		vec2 screen = gl_FragCoord.xy / vec2(textureSize(uBehind, 0));
		float surfaceAhead = (uViewProjection * vec4(vPosition, 1.0)).w;
		// how much water the line of sight goes through before it meets the bottom
		float water = clamp(terrainDistance(screen) - surfaceAhead, 0.0, 10.0);
		vec3 sight = -toCamera;
		// where a flat surface would send the line, and where this wave sends it: the difference is what the wave does
		vec3 bent = refract(sight, normal, 0.75), flat_ = refract(sight, faceNormal, 0.75);
		vec4 moved = uViewProjection * vec4(vPosition + sight * water + (bent - flat_) * water, 1.0);
		vec2 seenAt = moved.xy / max(moved.w, 1.0e-4) * 0.5 + 0.5;
		// what is found there must be under the water: a wave must not pull something in front of the water into it
		if (seenAt.x < 0.0 || seenAt.x > 1.0 || seenAt.y < 0.0 || seenAt.y > 1.0 || terrainDistance(seenAt) < surfaceAhead)
			seenAt = screen;
		vec3 through = textureLod(uBehind, seenAt, 0.0).rgb;
		// how much water lies between the surface and what is seen through it
		float column = clamp(terrainDistance(seenAt) - surfaceAhead, 0.0, 40.0);

		// Sunlight comes down through the same waves, and each wave gathers it or spreads it: bright wandering lines on
		// the bottom of shallow water, where the surface's lean changes over. Fainter with depth, and only where the sun
		// reaches the water.
		vec2 bottom = waterPlace(vPosition + sight * column) + uSunDirection.xz * column * 0.4;
		vec2 lean = waterRipples(bottom * 1.7, uTime.x) + waterRipples(bottom.yx * 1.1 + 40.0, uTime.x);
		float gathered = 1.0 - smoothstep(0.0, 0.022, abs(lean.x - lean.y));
		float sunOnWater = clamp(max(uSunColor.r, max(uSunColor.g, uSunColor.b)), 0.0, 1.0) * skySeen * cloudShadow(vPosition);
		through *= 1.0 + 0.45 * gathered * sunOnWater * exp(-column * 0.35) * smoothstep(0.0, 0.3, column);

		// Water takes light out of what is seen through it, red first, then green, and blue last: so the bottom keeps
		// its colours in a hand's depth of water, turns blue-green in a few blocks, and is gone in a dozen. That is what
		// lets depth be judged by eye.
		through *= exp(-column * vec3(0.23, 0.065, 0.040));
		// and it scatters a little light of its own back, which is the colour of deep water
		float deep = 1.0 - (1.0 - alpha) * exp(-column * 0.13);
		// The water's own colour goes with its depth: over the shallows it is pale and green-blue, over deep water dark
		// and heavy. (Its mirroring is left as it is: that is the sky's colour, not the water's.)
		float heavy = smoothstep(1.5, 22.0, column);
		vec3 body = picture * mix(vec3(0.90, 1.08, 1.03), vec3(0.46, 0.60, 0.80), heavy);
		vec3 seen = mix(through, applyFog(mix(body, picture, strength), fromCamera), deep);
		fragColor = vec4(hazed(seen, length(vPosition), true), 1.0);
		return;
	}
	fragColor = vec4(applyFog(hazed(picture, length(vPosition), false), fromCamera), alpha);
}
