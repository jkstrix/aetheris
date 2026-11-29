// The engine's clouds: where they are, and how much of the sun they keep off the ground. Needs lib/terrain_frame.glsl
// first.
//
// The clouds are a layer of blocks at one height, as the game's are, 16 blocks to a cell: where there is cloud is
// decided cell by cell, so they keep the game's square edges. What the game's clouds do not have is here: each drift of
// cloud is see-through to its own degree, some thin and some thick, and the clouds shade what is under them.

// How thick the layer is, in blocks, and how big its cells are.
const float CLOUD_THICK = 4.0, CLOUD_CELL = 16.0;

float cloudHash(vec2 cell) {
	vec3 mixed = fract(vec3(cell.xyx) * vec3(0.1031, 0.1030, 0.0973));
	mixed += dot(mixed, mixed.yzx + 33.33);
	return fract((mixed.x + mixed.y) * mixed.z);
}

// A smoothly varying number over the ground, 0 to 1.
float cloudNoise(vec2 place) {
	vec2 cell = floor(place), within = fract(place);
	within = within * within * (3.0 - 2.0 * within);
	return mix(mix(cloudHash(cell), cloudHash(cell + vec2(1.0, 0.0)), within.x),
		mix(cloudHash(cell + vec2(0.0, 1.0)), cloudHash(cell + vec2(1.0, 1.0)), within.x), within.y);
}

// Where a point is on the clouds' pattern, from its position relative to the camera: in blocks, drifting with the
// clouds. (The camera's place is wrapped every 4096 blocks to stay precise; the pattern has a seam there.)
vec2 cloudPlace(vec3 position) {
	return vec2(uCameraBlock.xz & 4095) + uCameraFraction.xz + position.xz + vec2(uClouds.y, 0.0);
}

// How much cloud there is over a place: 0 for clear sky, up to 1 for the thickest. Each cell is cloud or not, by a
// pattern of large and small drifts; how thick its cloud is depends on which drift it belongs to.
//   uClouds.w  how much of the sky is cloud, 0 to 1 (more in rain)
float cloudAt(vec2 place) {
	vec2 cell = floor(place / CLOUD_CELL);
	float drifts = cloudNoise(cell / 7.0) * 0.65 + cloudNoise(cell / 2.6 + 40.0) * 0.35;
	if (drifts < 1.0 - uClouds.w)
		return 0.0;
	// The drift's own thickness: the same over a wide area, different from the next drift's. It varies smoothly from
	// place to place, not cell by cell: varying by cell, every cell of a bank of cloud was a slightly different grey and
	// an overcast sky was a sheet of squares.
	vec2 smooth_ = place / CLOUD_CELL;
	return 0.50 + 0.48 * (cloudNoise(smooth_ / 11.0 + 100.0) * 0.7 + cloudNoise(smooth_ / 3.7 + 160.0) * 0.3);
}

// How much of the sun's light the clouds let through to a point, 0 to 1. The point's place under the clouds is found
// along the sun's light, so a cloud's shadow lies where the sun throws it, not straight below.
float cloudShadow(vec3 position) {
	vec3 sun = uSunDirection.xyz;
	float rise = uClouds.x - position.y;
	if (uClouds.z < 0.5 || sun.y < 0.06 || rise <= 0.0)
		return 1.0;
	vec3 under = position + sun * (rise / sun.y);
	// The clouds' pattern read smoothly, not cell by cell: two readings give a shadow with a soft edge, where reading
	// the cells themselves took four places of five readings each to soften it. A cloud is high up, and its shadow is
	// never sharp. (Measured at 3840×2160 over a lake, this lookup was a large part of the lighting pass's time.)
	vec2 place = cloudPlace(under) / CLOUD_CELL;
	float drifts = cloudNoise(place / 7.0) * 0.65 + cloudNoise(place / 2.6 + 40.0) * 0.35;
	// how much cloud is overhead along the light: none outside a drift, rising quickly inside its edge, and thicker
	// drifts keeping off more
	float thickness = 0.50 + 0.48 * (cloudNoise(place / 11.0 + 100.0) * 0.7 + cloudNoise(place / 3.7 + 160.0) * 0.3);
	float cloud = smoothstep(0.0, 0.035, drifts - (1.0 - uClouds.w)) * thickness;
	// A thick cloud keeps off nearly all the sun's direct light; what is left on the ground under it is the light from
	// all round. (At under half, as it first was, the shadows were there and nobody could see them.) Far away, where the
	// shadows are too small to see, they fade out.
	return 1.0 - min(cloud * 1.15, 0.92) * (1.0 - smoothstep(600.0, 1000.0, length(under.xz)));
}
