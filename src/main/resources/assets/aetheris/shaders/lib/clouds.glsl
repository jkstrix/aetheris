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

// A smoothly varying number over the ground, 0 to 1, that repeats every `period` whole steps each way.
float cloudNoise(vec2 place, float period) {
	vec2 cell = floor(place), within = fract(place);
	within = within * within * (3.0 - 2.0 * within);
	vec2 here = mod(cell, period), next = mod(cell + 1.0, period);
	return mix(mix(cloudHash(here), cloudHash(vec2(next.x, here.y)), within.x),
		mix(cloudHash(vec2(here.x, next.y)), cloudHash(next), within.x), within.y);
}

// The same number with how fast it changes each way (x: the number, y and z: its change per whole step across and
// along), from the same four hashes: the change is that of the blend between them, worked out with it.
vec3 cloudNoiseSloped(vec2 place, float period) {
	vec2 cell = floor(place), raw = fract(place);
	vec2 within = raw * raw * (3.0 - 2.0 * raw), turns = 6.0 * raw * (1.0 - raw);
	vec2 here = mod(cell, period), next = mod(cell + 1.0, period);
	float a = cloudHash(here), b = cloudHash(vec2(next.x, here.y)), c = cloudHash(vec2(here.x, next.y)), d = cloudHash(next);
	float value = mix(mix(a, b, within.x), mix(c, d, within.x), within.y);
	float twist = a - b - c + d;
	return vec3(value, turns.x * (b - a + twist * within.y), turns.y * (c - a + twist * within.x));
}

// Where a point is on the clouds' pattern, from its position relative to the camera: in blocks, drifting with the
// clouds. The camera's place and the drift are each wrapped every 4096 blocks to stay precise, and the pattern itself
// repeats every 4096 blocks (256 cells), so nothing is seen at either wrap. (It did not repeat at first, and the whole
// sky and every cloud's shadow changed at once whenever the camera crossed a multiple of 4096 blocks, and every 114
// minutes as the drift wrapped.)
vec2 cloudPlace(vec3 position) {
	return vec2(uCameraBlock.xz & 4095) + uCameraFraction.xz + position.xz + vec2(uClouds.y, 0.0);
}

// The pattern of large and small drifts at a place given in cells: cloud where this is above 1 - uClouds.w. The steps
// of the two noises are 8 and 2.56 cells, which go into 256 cells a whole number of times (32 and 100).
float cloudDrifts(vec2 cells) {
	return cloudNoise(cells * 0.125, 32.0) * 0.65 + cloudNoise(cells * 0.390625 + 40.0, 100.0) * 0.35;
}

// The same with how fast it changes each way, per cell (x: the pattern, y and z: its change per cell across and along).
vec3 cloudDriftsSloped(vec2 cells) {
	vec3 large = cloudNoiseSloped(cells * 0.125, 32.0), small = cloudNoiseSloped(cells * 0.390625 + 40.0, 100.0);
	return vec3(large.x * 0.65 + small.x * 0.35, large.yz * (0.125 * 0.65) + small.yz * (0.390625 * 0.35));
}

// How thick a drift's cloud is, 0.5 to nearly 1: the same over a wide area, different from the next drift's. It varies
// smoothly from place to place, not cell by cell: varying by cell, every cell of a bank of cloud was a slightly
// different grey and an overcast sky was a sheet of squares. (Steps of 10.24 and about 3.66 cells: 25 and 70 to the
// 256.)
float cloudThickness(vec2 cells) {
	return 0.50 + 0.48 * (cloudNoise(cells * 0.09765625 + 100.0, 25.0) * 0.7 + cloudNoise(cells * 0.2734375 + 160.0, 70.0) * 0.3);
}

// How much cloud there is over a place: 0 for clear sky, up to 1 for the thickest. Each cell is cloud or not, by the
// pattern of drifts; how thick its cloud is depends on which drift it belongs to.
//   uClouds.w  how much of the sky is cloud, 0 to 1 (more in rain)
float cloudAt(vec2 place) {
	vec2 cell = floor(place / CLOUD_CELL);
	if (cloudDrifts(cell) < 1.0 - uClouds.w)
		return 0.0;
	return cloudThickness(place / CLOUD_CELL);
}

// The same read smoothly, not cell by cell, for where the cells cannot be seen: in the clouds' shadows, and in clouds
// far away. None outside a drift, rising inside its edge over `soft` of the pattern's range, and thicker drifts more.
float cloudSmooth(vec2 cells, float soft) {
	return smoothstep(0.0, soft, cloudDrifts(cells) - (1.0 - uClouds.w)) * cloudThickness(cells);
}

// The share of the pattern's range over which a cloud's shadow comes in at its edge (as it always was), and, with its
// edge softened, how wide that edge is at the least, in blocks, and how much wider for each block the light goes from
// the cloud to the ground: some ten blocks under a high sun, fifteen or more under a low one. (The old share is two
// blocks where the pattern changes fastest and six or seven where it changes as it mostly does.)
const float CLOUD_EDGE_SHARE = 0.035, CLOUD_PENUMBRA = 8.0, CLOUD_PENUMBRA_SLANT = 0.015;

// How much of the sun's light the clouds let through to a point, 0 to 1. The point's place under the clouds is found
// along the sun's light, so a cloud's shadow lies where the sun throws it, not straight below.
float cloudShadow(vec3 position) {
	vec3 sun = uSunDirection.xyz;
	float rise = uClouds.x - position.y;
	if (uClouds.z < 0.5 || sun.y < 0.06 || rise <= 0.0)
		return 1.0;
	float slant = rise / sun.y;
	vec3 under = position + sun * slant;
	// The clouds' pattern read smoothly, not cell by cell: two readings give a shadow with a soft edge, where reading
	// the cells themselves took four places of five readings each to soften it. A cloud is high up, and its shadow is
	// never sharp. (Measured at 3840×2160 over a lake, this lookup was a large part of the lighting pass's time.)
	vec2 cells = cloudPlace(under) / CLOUD_CELL;
	float cloud;
	if (uClouds.z > 1.5) {
		// The edge softened over a width in blocks (TerrainRenderer.SOFT_CLOUD_SHADOWS): the pattern's edge was softened
		// over a fixed share of its range, which is a block or two where the pattern changes fast, and the owner found the
		// shadows' edges hard. How fast the pattern changes there, from the same readings, turns the width into a share of
		// its range. The width is that of a real cloud's shadow: a few blocks, more the farther the light goes from the
		// cloud to the ground (a low sun's). The middle of the edge stays where it was, and nowhere is the edge made
		// sharper than it was: where the pattern changes slowly the share is the old one.
		vec3 drifts = cloudDriftsSloped(cells);
		float slope = length(drifts.yz) / CLOUD_CELL;
		float spread = max(CLOUD_EDGE_SHARE * 0.5, 0.5 * (CLOUD_PENUMBRA + CLOUD_PENUMBRA_SLANT * slant) * slope);
		cloud = smoothstep(-spread, spread, drifts.x - (1.0 - uClouds.w) - CLOUD_EDGE_SHARE * 0.5) * cloudThickness(cells);
	} else {
		cloud = cloudSmooth(cells, CLOUD_EDGE_SHARE);
	}
	// A thick cloud keeps off nearly all the sun's direct light; what is left on the ground under it is the light from
	// all round. (At under half, as it first was, the shadows were there and nobody could see them.) They fade out far
	// away: by a thousand blocks without far terrain, and at far terrain's end with it, where the shadows of clouds
	// drifting over distant hills are a good part of what makes them look far.
	float end = max(1000.0, uFar.y);
	return 1.0 - min(cloud * 1.15, 0.92) * (1.0 - smoothstep(end * 0.6, end, length(under.xz)));
}
