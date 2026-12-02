// The shape of open water: a swell that moves the surface up and down, and finer ripples that only tilt the way it
// points; and the numbers near water (terrain/forward.frag) and far water (terrain/resolve.frag, farWater) share, so that
// the two are the same water where they meet (and lib/water_bed.glsl, their bed). Needs lib/terrain_frame.glsl first.
//
// Every train of waves here has a length that divides 1024 blocks and a beat that divides 180 seconds, so the pattern
// repeats exactly where the place and the time are wrapped (they are wrapped to stay precise far from the world's origin
// and late in a long session).

const float WATER_TURN = 6.28318530718;

// Where a point is on the water's repeating pattern, from its position relative to the camera.
vec2 waterPlace(vec3 position) {
	return cameraWorldXZ(position);
}

// The swell: how far the surface is from its resting level at a place, in blocks, and in slope how steeply it rises
// to the east and to the south. Six trains from 64 blocks long down to 6: the long ones are the rollers, high and
// slow, and the short ones chop on top of them, as on real water.
//
// This is the swell at its unit size, about a quarter of a block either side of the resting level at most. How much
// of it a place gets depends on how far the place is from the shore (waterSwellSize): still water lies only an eighth
// of a block below the top of its block, and a swell that rose further than that at the shore would come up through it.
float waterSwell(vec2 place, float time, out vec2 slope) {
	// each train: how many waves cross 1024 blocks east and south, how many beats in 180 seconds, how high
	const vec4 trains[6] = vec4[6](vec4(14.0, 8.0, 17.0, 0.090), vec4(-20.0, 16.0, 21.0, 0.070), vec4(36.0, -16.0, 26.0, 0.050),
		vec4(-40.0, -50.0, 34.0, 0.030), vec4(88.0, 52.0, 43.0, 0.020), vec4(-96.0, 128.0, 53.0, 0.012));
	float height = 0.0;
	slope = vec2(0.0);
	for (int i = 0; i < 6; i++) {
		vec2 direction = trains[i].xy * (WATER_TURN / 1024.0);
		float phase = dot(direction, place) + trains[i].z * (WATER_TURN / 180.0) * time;
		height += trains[i].w * sin(phase);
		slope += direction * trains[i].w * cos(phase);
	}
	return height;
}

// The light on water (the brightness of its lit colour over that of its colour) at and above which the bed far water is
// given is shown in its full daytime colour (terrain/resolve.frag, farWater; terrain/forward.frag, where near water goes
// over into far water).
const float FAR_BED_DAYLIGHT = 0.2;

// How water takes light out of what is seen through it, for each block of water: red first, then green, and blue last.
const vec3 WATER_ABSORPTION = vec3(0.23, 0.065, 0.040);
// The bed of a usual colour far water lets through where it is shallow, and near water goes over into towards far water.
const vec3 WATER_BED = vec3(0.10, 0.17, 0.38);
// How quickly the light the water scatters back of its own covers what is under it, for each block of water.
const float WATER_DEEPENING = 0.13;

// How big the swell is at a place, from how open the water is there (0 at the shore to 1 seven blocks out and beyond):
// a third of its unit size at the shore, where it must stay under the block's top, to two and a half times in open
// water, where the rollers stand about two thirds of a block high.
float waterSwellSize(float open) {
	return 0.35 + 2.2 * open;
}

float waterHash(vec2 cell) {
	vec3 mixed = fract(vec3(cell.xyx) * vec3(0.1031, 0.1030, 0.0973));
	mixed += dot(mixed, mixed.yzx + 33.33);
	return fract((mixed.x + mixed.y) * mixed.z);
}

float waterNoise(vec2 place) {
	const float PERIOD = 1024.0;
	vec2 cell = floor(place), within = fract(place);
	within = within * within * (3.0 - 2.0 * within);
	vec2 here = mod(cell, PERIOD), east = mod(cell + vec2(1.0, 0.0), PERIOD), north = mod(cell + vec2(0.0, 1.0), PERIOD), ne = mod(cell + 1.0, PERIOD);
	return mix(mix(waterHash(here), waterHash(east), within.x), mix(waterHash(north), waterHash(ne), within.x), within.y);
}

// The wind on the water: how rough the surface is at a place, from nearly smooth (0.25) to well ruffled (1.5). Wind
// comes in gusts, so the water is ruffled in patches tens of blocks across with smooth water between, and the patches
// come and go. This is what keeps a lake from looking the same all over: the trains of ripples are regular, the wind is
// not. (Two patterns, each fading in as the other fades out, three times in the clock's 180 seconds.)
float waterWind(vec2 place, float time) {
	float turn = sin(time * (WATER_TURN / 180.0) * 3.0) * 0.5 + 0.5;
	float first = waterNoise(place / 29.0) * 0.6 + waterNoise(place / 9.0 + 13.0) * 0.4;
	float second = waterNoise(place / 31.0 + 57.0) * 0.6 + waterNoise(place / 11.0 + 91.0) * 0.4;
	float gust = mix(first, second, turn);
	return 0.25 + 1.25 * smoothstep(0.25, 0.75, gust);
}

// The look of a large water from far off: lanes. Wind does not ruffle a lake evenly; it lays long streaks of rough water
// down its own direction, a couple of hundred blocks long and a few tens across, with slicks of smooth water between
// them, and these shift slowly. Rough water mirrors the sky dully and smooth water sharply, so from a hill a lake is
// streaked light and dark, and it is by these that its size is seen. They are far too large to see from the shore.
// Returns how rough, 0 for a slick to 1 for well ruffled.
float waterLanes(vec2 place, float time) {
	const vec2 downwind = vec2(0.94, 0.34), across = vec2(-0.34, 0.94);
	vec2 lane = vec2(dot(place, downwind) / 170.0, dot(place, across) / 26.0);
	float turn = sin(time * (WATER_TURN / 180.0) * 2.0) * 0.5 + 0.5;
	float first = waterNoise(lane) * 0.6 + waterNoise(lane * vec2(2.3, 2.9) + 31.0) * 0.4;
	float second = waterNoise(lane + 71.0) * 0.6 + waterNoise(lane * vec2(2.1, 3.1) + 113.0) * 0.4;
	return smoothstep(0.3, 0.7, mix(first, second, turn));
}

// How rough still water is as a mirror at a place {away} blocks off: smooth in the slicks and rough in the wind's lanes
// (waterLanes), and rougher with distance, where the ripples can no longer be seen one by one and what they did to the
// surface's lean becomes what they do to its sheen.
float waterRoughness(vec2 place, float time, float away) {
	return mix(0.05, 0.36, waterLanes(place, time)) + 0.10 * smoothstep(40.0, 200.0, away);
}

// The ripples: seven trains from five and a half blocks down to under one, too small to move the surface, which tilt
// it enough to break the sun's reflection into glitter.
vec2 waterRipples(vec2 place, float time) {
	const vec4 trains[7] = vec4[7](vec4(160.0, 96.0, 97.0, 0.030), vec4(-128.0, 224.0, 131.0, 0.026), vec4(352.0, -96.0, 173.0, 0.020),
		vec4(64.0, -416.0, 211.0, 0.016), vec4(704.0, 448.0, 263.0, 0.014), vec4(-512.0, 992.0, 311.0, 0.012), vec4(1088.0, -640.0, 367.0, 0.010));
	vec2 slope = vec2(0.0);
	for (int i = 0; i < 7; i++) {
		vec2 direction = trains[i].xy * (WATER_TURN / 1024.0);
		slope += normalize(direction) * trains[i].w * cos(dot(direction, place) + trains[i].z * (WATER_TURN / 180.0) * time);
	}
	return slope;
}
