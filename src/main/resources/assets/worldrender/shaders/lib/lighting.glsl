// The engine's lighting, shared by the pass that lights solid terrain from the G-buffer (terrain/resolve.frag) and the
// pass that draws blended terrain (terrain/forward.frag). Needs lib/terrain_frame.glsl first, and these samplers
// declared by the shader that includes it: uLightmap (the game's lightmap), uShadowNear and uShadowWide (the shadow
// maps, as sampler2DShadow).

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

// Fits bright values into the screen's range: dim values are left as they are and bright ones are eased up to white.
// (A film-like curve was used first. It deepens darks and lifts mid-tones, and measured against vanilla from the same
// spot it made the picture a fifth to a third brighter in the middle and up to half darker at the dark end.)
vec3 toScreen(vec3 c) {
	c = 1.0 - exp(-c * EXPOSURE);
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
// of that shadow map (0 well inside, 1 at the edge and beyond). The map is read at sixteen places spread evenly over a
// disc two and a half texels in radius, each read already blended over four texels, so a shadow's edge is a few texels
// soft and the map's own grid does not show in it.
// A further nudge of the place a shadow is looked up from, set by a pass for surfaces that would otherwise shade
// themselves (plants: a plant's own cards are in the shadow map).
vec3 shadowNudge = vec3(0.0);

vec2 castShadow(sampler2DShadow map, mat4 toShadow, vec3 position, vec3 faceNormal) {
	// Looked up a little way off the surface, for the same reason the map is drawn with a bias. Off along the face
	// itself: the normal map's direction changes from pixel to pixel and would make the shadow's edge follow it.
	vec4 clip = toShadow * vec4(position + faceNormal * 0.03 + shadowNudge, 1.0);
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
	mat3 toMap = mat3(toShadow);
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
		lit += texture(map, vec3(place.xy + offset, place.z + dot(slope, offset)));
	}
	return vec2(lit / 16.0, edge);
}

// How much of the sun's light arrives at a surface point, 0 to 1: past other blocks, past the surface's own relief,
// and not at all on a face turned from the sun.
float sunArrives(vec3 position, vec3 faceNormal, vec4 lightData) {
	// Where there is no shadow map, the game's sky light stands in for one: full only where the sky is open overhead.
	float arrives = smoothstep(11.0 / 15.0, 1.0, lightData.y * 255.0 / 240.0);
	if (uShadow.z > 0.5) {
		// the sharp map where it reaches, the wide one beyond it, and beyond that the stand-in
		vec2 shadow = castShadow(uShadowNear, uShadowViewProjection[0], position, faceNormal);
		if (shadow.y > 0.0) {
			vec2 wide = castShadow(uShadowWide, uShadowViewProjection[1], position, faceNormal);
			shadow = vec2(mix(shadow.x, mix(wide.x, arrives, wide.y), shadow.y), 0.0);
		}
		arrives = shadow.x;
	}
	return arrives * lightData.w;
}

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
	// the sky's own brightness goes with the sun's; in this scale a sunlit white surface is about 3
	float sunStrength = max(uSunColor.r, max(uSunColor.g, uSunColor.b));
	float brightness = 0.25 + sunStrength * 0.3;
	vec3 horizon = toLinear(uFogColor.rgb) * brightness, overhead = toLinear(uSkyColor.rgb) * brightness;
	// ground in the open: a dull green-grey, lit by the sun and the sky
	vec3 ground = vec3(0.16, 0.17, 0.11) * (sunStrength * 0.8 + 0.35);
	float height = direction.y * (1.0 - blur);
	vec3 seen = height >= 0.0 ? mix(horizon, overhead, smoothstep(0.0, 0.5, height)) : mix(horizon, ground, smoothstep(0.0, -0.15, height));
	// a rough surface mirrors a blur of all of it
	seen = mix(seen, (horizon + overhead + ground) / 3.0, blur);
	return seen * skySeen;
}

// The engine's lighting of one surface point, as light before it is fitted to the screen. What the surface scatters
// is returned; what it reflects like a mirror (the sun's highlight) is given in shine, apart, because a see-through
// surface shows its highlight at full strength however clear it is.
//   albedo     the surface's colour, linear
//   normal     the way the surface points at this pixel; faceNormal the way its whole face points
//   material   x: roughness, y: reflectance as LabPBR codes it, z: ambient occlusion
//   lightData  x: block light, y: sky light, each 0 to 240 over 255; z: light given off; w: how much sun the face admits
vec3 surfaceLight(vec3 albedo, vec3 normal, vec3 faceNormal, vec4 material, vec4 lightData, vec3 position, out vec3 shine) {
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
		vec3 arriving = uSunColor.rgb * facing * sunArrives(position, faceNormal, lightData);
		sun = scattered * arriving;
		shine = highlight * PI * arriving;
	}

	// light from all round: the game's light levels, the sky's share scaled by the fill
	vec2 levels = lightData.xy * 255.0;
	vec3 fromBlocks = toLinear(lightmapColor(uLightmap, vec2(levels.x, 0.0)).rgb);
	vec3 fromSky = max(toLinear(lightmapColor(uLightmap, levels).rgb) - fromBlocks, 0.0);
	// More of it reaches a surface facing up than one facing sideways, and least one facing down: about what the game's
	// own shading of faces by direction amounts to (which is why, measured without this, walls at night were a third
	// brighter than vanilla's).
	// (A half for sideways faces, tried first, made every step of a terraced hillside a hard stripe.)
	float open = normal.y >= 0.0 ? mix(0.78, 1.0, normal.y) : mix(0.78, 0.55, -normal.y);
	vec3 around = (fromBlocks + fromSky * SKY_FILL) * open;
	// A part of the surface tilted away from the way its face points is in a dip or on the side of a bump, where less
	// of the light from all round reaches. Without this the normal map shows only in the sun's light, and in shade a
	// surface with relief looks flat.
	float tilted = max(dot(normal, faceNormal), 0.3);
	around *= mix(1.0, tilted * tilted, 0.7);
	vec3 fill = scatters * around * material.z;

	// the surroundings, mirrored: for a metal in its own colour at every angle, for anything else faintly straight on
	// and strongly edge-on
	if (reflectSurroundings) {
		float edgeOn = pow(1.0 - max(dot(normal, toCamera), 0.0), 5.0);
		vec3 mirrored = (f0 + (1.0 - f0) * edgeOn) * mirror;
		float skySeen = smoothstep(0.3, 1.0, levels.y / 240.0);
		shine += surroundings(reflect(-toCamera, normal), material.x, skySeen) * mirrored * material.z;
	}

	vec3 glow = albedo * lightData.z * 3.0;
	return sun + fill + glow;
}

// The same for a solid surface, ready for the screen but with no fog.
vec3 lit(vec3 albedoScreen, vec3 normal, vec3 faceNormal, vec4 material, vec4 lightData, vec3 position) {
	vec3 shine;
	vec3 scattered = surfaceLight(toLinear(albedoScreen), normal, faceNormal, material, lightData, position, shine);
	return toScreen(scattered + shine);
}
