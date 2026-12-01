// Lava as a living thing: slow rolling heat, plates of cooling crust with glowing cracks between them, domes of gas
// that swell and burst. Part of the look (the "Fantasy Colour" setting); with the look off lava is its own texture.
//
// Everything here is worked out from where a pixel of the lava's texture is in the world and from the time, in the
// lava's own sixteenth-of-a-block pixels, so that it stays as blocky as the rest of the game. No simulation, no
// textures read: a few dozen sums for each pixel of lava on the screen.
//
// The time starts again every 180 seconds (uTime.x), so nothing here may simply slide: the fields drift round in
// circles, and each bubble's life is a whole number of lives to the 180 seconds.

float lavaHash(vec2 p) {
	vec3 q = fract(vec3(p.xyx) * vec3(0.1031, 0.1030, 0.0973));
	q += dot(q, q.yzx + 33.33);
	return fract((q.x + q.y) * q.z);
}

float lavaNoise(vec2 p) {
	const float PERIOD = 1024.0;
	vec2 cell = floor(p), within = fract(p);
	within = within * within * (3.0 - 2.0 * within);
	vec2 here = mod(cell, PERIOD), east = mod(cell + vec2(1.0, 0.0), PERIOD), north = mod(cell + vec2(0.0, 1.0), PERIOD), ne = mod(cell + 1.0, PERIOD);
	return mix(mix(lavaHash(here), lavaHash(east), within.x), mix(lavaHash(north), lavaHash(ne), within.x), within.y);
}

float lavaRough(vec2 p) {
	return lavaNoise(p) * 0.55 + lavaNoise(p * 2.1 + 7.3) * 0.3 + lavaNoise(p * 4.3 + 19.1) * 0.15;
}

// The colour of molten rock at a heat from 0 (cold crust) through 1 (yellow) to white-hot above it, linear.
vec3 lavaGlow(float heat) {
	vec3 colour = mix(vec3(0.022, 0.014, 0.016), vec3(0.42, 0.028, 0.005), smoothstep(0.14, 0.34, heat));
	colour = mix(colour, vec3(1.0, 0.26, 0.02), smoothstep(0.3, 0.55, heat));
	colour = mix(colour, vec3(1.3, 0.80, 0.16), smoothstep(0.55, 0.85, heat));
	return mix(colour, vec3(1.9, 1.65, 1.15), smoothstep(0.9, 1.2, heat));
}

// own: the lava texture's colour there (linear); position: relative to the camera; faceNormal: which way the face points.
vec3 lavaSurface(vec3 own, vec3 position, vec3 faceNormal) {
	if (uLook.x <= 0.0)
		return own;
	vec3 world = cameraWorld(position);
	vec2 place = abs(faceNormal.y) > 0.5 ? world.xz : abs(faceNormal.x) > 0.5 ? world.zy : world.xy;
	// in the texture's own pixels
	place = (floor(place * 16.0) + 0.5) / 16.0;
	// far off the small things are smaller than a pixel of the screen and would only glitter
	float near = 1.0 - smoothstep(24.0, 72.0, length(position));
	float turn = 6.2831853 * uTime.x / 180.0;

	// Convection: two fields drifting round slowly, one bending the other, heavy and thick.
	vec2 driftA = vec2(cos(turn * 2.0), sin(turn * 2.0)) * 3.0;
	vec2 driftB = vec2(cos(turn * 5.0 + 1.7), -sin(turn * 5.0 + 1.7)) * 1.2;
	vec2 bend = vec2(lavaNoise(place * 0.35 + driftB + 11.0), lavaNoise(place * 0.35 - driftB + 47.0)) - 0.5;
	float rolling = lavaRough(place * 0.22 + driftA * 0.22 + bend * 0.9);
	float fine = lavaRough(place * 0.9 - driftA * 0.5 + bend * 1.6 + 31.0);
	float heat = 0.08 + 0.72 * rolling + 0.26 * (fine - 0.5) * near;
	// channels of faster, hotter rock winding through it
	float channel = 1.0 - abs(lavaNoise(place * 0.3 + bend * 1.2 + driftB * 0.6 + 90.0) * 2.0 - 1.0);
	heat += 0.30 * smoothstep(0.86, 1.0, channel);
	// the game's own texture stays in it as grain
	heat += (dot(own, vec3(0.299, 0.587, 0.114)) - 0.42) * 0.3;
	// the whole body breathing, region by region
	heat *= 0.93 + 0.07 * sin(turn * 20.0 + rolling * 9.0);

	// Crust: where the rock is coolest it skins over in plates. Each plate drifts a little and cools and warms in its
	// own time, so plates part, show the glow between them, and close again.
	vec2 plates = place * 0.42 + bend * 0.7 + vec2(lavaNoise(place * 0.11 + 3.0), lavaNoise(place * 0.11 + 61.0)) * 1.6;
	vec2 plateCell = floor(plates);
	float nearest = 8.0, second = 8.0, plateOf = 0.0;
	for (int dy = -1; dy <= 1; dy++)
		for (int dx = -1; dx <= 1; dx++) {
			vec2 cell = plateCell + vec2(dx, dy);
			float one = lavaHash(cell + 3.1), other = lavaHash(cell + 17.7);
			vec2 site = cell + 0.08 + 0.84 * vec2(one, other) + 0.12 * vec2(cos(turn * 3.0 + one * 6.28), sin(turn * 3.0 + other * 6.28));
			float away = distance(plates, site);
			if (away < nearest) {
				second = nearest;
				nearest = away;
				plateOf = one;
			} else if (away < second)
				second = away;
		}
	float cooling = 0.5 + 0.5 * sin(turn * (2.0 + floor(plateOf * 4.0)) + plateOf * 6.28);
	float crust = smoothstep(0.0, 0.12, 0.43 - heat + 0.2 * (cooling - 0.5));
	// the cracks between plates, wider where the plates are parting
	float crack = 1.0 - smoothstep(0.02, 0.07 + 0.09 * (1.0 - cooling), second - nearest);
	// (the skin is not even: paler where it is thin, and each plate a little its own shade)
	float skin = 0.02 + 0.13 * fine * near + 0.06 * plateOf;
	heat = mix(heat, mix(skin, 0.5 + 0.4 * rolling, crack), crust * 0.94);

	// Gas: in places a dome swells slowly, its rim glowing, and bursts white-hot, sending a ring out across the surface.
	vec2 pocketCell = floor(place / 1.5);
	for (int dy = -1; dy <= 1; dy++)
		for (int dx = -1; dx <= 1; dx++) {
			vec2 cell = pocketCell + vec2(dx, dy);
			float chance = lavaHash(cell + 71.3);
			if (chance < 0.5)
				continue;
			float size = 0.22 + 0.38 * lavaHash(cell + 5.9);
			vec2 centre = (cell + 0.3 + 0.4 * vec2(lavaHash(cell + 29.0), lavaHash(cell + 53.0))) * 1.5;
			float away = distance(place, centre);
			// (a whole number of lives in the 180 seconds: 7 to 18 seconds each, the big ones slowest)
			float lives = 10.0 + floor((1.0 - (size - 0.22) / 0.38) * 16.0);
			float life = fract(uTime.x * lives / 180.0 + chance * 7.0);
			if (life < 0.82) {
				float swollen = smoothstep(0.0, 0.82, life), reach = size * swollen;
				float inside = 1.0 - smoothstep(reach - 0.07, reach, away);
				float rim = inside * smoothstep(reach - 0.2, reach - 0.04, away);
				// the dome lifts the crust off and shows the heat under it
				heat = mix(heat, max(heat, 0.45 + 0.25 * swollen), inside * swollen);
				heat += 0.3 * rim * swollen;
				// and it stands up from the surface: brighter on one side of it and darker on the other, as a dome is
				heat += 0.16 * inside * swollen * dot((place - centre) / max(reach, 0.05), vec2(-0.6, -0.8));
			} else {
				float gone = (life - 0.82) / 0.18;
				heat += 0.9 * (1.0 - gone) * (1.0 - gone) * (1.0 - smoothstep(0.0, size * 1.3, away));
				float ring = size + gone * 1.3;
				heat += 0.28 * (1.0 - gone) * (1.0 - smoothstep(0.0, 0.1, abs(away - ring)));
			}
		}
	// small bubbles breaking all the time where the rock is open
	float tick = floor(uTime.x * 4.0);
	heat += 0.25 * near * (1.0 - crust) * step(0.992, lavaHash(floor(place * 16.0) + tick * vec2(3.7, 9.1)));

	return mix(own, lavaGlow(heat), uLook.x);
}
