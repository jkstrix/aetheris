// The shape of open water: a swell that moves the surface up and down, and finer ripples that only tilt the way it
// points. Needs lib/terrain_frame.glsl first.
//
// Every train of waves here has a length that divides 1024 blocks and a beat that divides 180 seconds, so the pattern
// repeats exactly where the place and the time are wrapped (they are wrapped to stay precise far from the world's origin
// and late in a long session).

const float WATER_TURN = 6.28318530718;

// Where a point is on the water's repeating pattern, from its position relative to the camera.
vec2 waterPlace(vec3 position) {
	return vec2(uCameraBlock.xz & 1023) + uCameraFraction.xz + position.xz;
}

// The swell: how far the surface is from its resting level at a place, in blocks, and in slope how steeply it rises
// to the east and to the south. Six trains from 64 blocks long down to 6: the long ones are the rollers, high and
// slow, and the short ones chop on top of them, as on real water.
//
// The surface rolls between about four tenths of a block below its resting level and one tenth above, not evenly
// either side of it. Still water lies only an eighth of a block below the top of its block: a swell that rose further
// than that would come up through the shore. (Higher rollers than these need the water to know how far it is from the
// shore, so that they can die away as they reach it; the mesher does not record that yet.)
float waterSwell(vec2 place, float time, out vec2 slope) {
	// each train: how many waves cross 1024 blocks east and south, how many beats in 180 seconds, how high
	const vec4 trains[6] = vec4[6](vec4(14.0, 8.0, 17.0, 0.090), vec4(-20.0, 16.0, 21.0, 0.070), vec4(36.0, -16.0, 26.0, 0.050),
		vec4(-40.0, -50.0, 34.0, 0.030), vec4(88.0, 52.0, 43.0, 0.020), vec4(-96.0, 128.0, 53.0, 0.012));
	float height = -0.16;
	slope = vec2(0.0);
	for (int i = 0; i < 6; i++) {
		vec2 direction = trains[i].xy * (WATER_TURN / 1024.0);
		float phase = dot(direction, place) + trains[i].z * (WATER_TURN / 180.0) * time;
		height += trains[i].w * sin(phase);
		slope += direction * trains[i].w * cos(phase);
	}
	return height;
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
