// What a light source's marks say, read the one way for every reader of the lights (uLightPlace, uLightColor in
// lib/terrain_frame.glsl): lib/lighting.glsl's directBlockLight and its far lamps, lib/lamps.glsl's lampAt, and
// foreign/light.frag. The marks ride in the light's blue in steps of 8 (integration.terrain.McTerrainSource, and
// terrain.AddedLights for 128 and up), and each reader strips them as it needs; what follows is what they all work out
// alike from them. Needs lib/terrain_frame.glsl first.

// How a light-giving block that wavers (lava's: 8 in its marks) wavers this frame, at its place relative to the camera:
// each in its own time, never still and never out.
float lampWavers(vec3 place) {
	vec3 at = vec3(uCameraBlock.xyz & 1023) + uCameraFraction.xyz + place;
	float own = at.x * 1.7 + at.z * 2.3 + at.y * 0.9, turn = 6.2831853 * uTime.x / 180.0;
	return 0.8 + 0.2 * (0.6 * sin(turn * 67.0 + own) + 0.4 * sin(turn * 151.0 + own * 1.9));
}

// The way a light-giving block throws its light, from its aim (1 to 6 for east, west, up, down, south, north:
// McTerrainSource.aim; called only for one of those).
vec3 lampAimWay(float aim) {
	return aim < 1.5 ? vec3(1.0, 0.0, 0.0) : aim < 2.5 ? vec3(-1.0, 0.0, 0.0) : aim < 3.5 ? vec3(0.0, 1.0, 0.0)
		: aim < 4.5 ? vec3(0.0, -1.0, 0.0) : aim < 5.5 ? vec3(0.0, 0.0, 1.0) : vec3(0.0, 0.0, -1.0);
}

// The way an added light that shines one way shines, unfolded from the octahedron its two numbers in red and green
// ({folded}, 0 to 255) were folded onto.
vec3 lampAddedWay(vec2 folded) {
	vec2 f = folded / 255.0 * 2.0 - 1.0;
	vec3 way = vec3(f, 1.0 - abs(f.x) - abs(f.y));
	float under = max(-way.z, 0.0);
	way.xy += vec2(way.x >= 0.0 ? -under : under, way.y >= 0.0 ? -under : under);
	return normalize(way);
}

// How far from its way an added light's light reaches, in radians, from the cone in its marks (1 to 255).
float lampAddedSpread(float cone) {
	return cone / 255.0 * 6.2831853;
}

// Whether a light is a beacon's, from its blue: 32 in its marks (McTerrainSource.BEAM).
bool lampIsBeacon(float blue) {
	return mod(floor(blue / 8.0), 64.0) > 31.5;
}
