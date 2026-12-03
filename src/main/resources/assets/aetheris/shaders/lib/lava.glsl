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
#ifdef LAVA_FALL

// ---- Lava that flows and falls (integration.terrain.LavaFalls; -Daetheris.lavaFall=true, which builds the passes with
// LAVA_FALL)
//
// Lava that is not still (a stream, the spread at the foot of a fall, the fall itself) drawn as molten rock on the move:
// hotter and brighter than a still pool, which has had time to skin over, and never at rest. The same family as the
// top (rolling heat, plates of crust with glowing cracks, channels of hotter rock, pockets of gas, in lavaGlow's colours),
// but laid out in the lava's own frame as it moves, so that all of it travels with the flow: down a fall, along a stream
// the way the game says it flows. Mostly glowing rock, drawn out into brighter and darker threads along the flow, with
// the crust only in torn skins and fragments riding on it. The still top of lava is drawn as it was (lavaSurface).
//
// A fall: lava leaves the top of the fall slowly (LAVA_FALL_LEAVES, about the top's own drift), gathers speed over the
// first block and a half, and falls steadily after that (LAVA_FALL_SPEED): heavy, not water. Because the pattern is
// carried with the lava it stretches as the lava speeds up, as anything poured does: near the top it is round, lower
// down it is drawn out into streaks. A stream on the ground moves along its flow at LAVA_FLOW_SPEED. In both the parts
// move at their own speeds (the hot channels faster than the rest, the crust slower), each plate of crust slips a
// little ahead or behind, the hottest rock churns, and now and then a pocket of gas swells as it is carried along,
// pushing the flow apart round it, and bursts.
//
// Each part is laid out across the flow and in "seconds of flowing" along it. For a fall that is how long the lava at a
// place has been falling, less how long it would have taken at full speed from the fall's top (lavaFallSeconds): once
// lava falls at full speed that no longer depends on where the fall began, so blocks whose top was found (LavaFalls
// looks 16 blocks up) and blocks too far down for it to be found join without a seam. The time starts again every 180
// seconds (uTime.x), so each part repeats a whole number of times in 180 seconds of flowing (its "repeats"), and its
// noise repeats in step.

// What the look's strength and the 180-second time are read from: the frame's own, unless the file that includes this
// says otherwise.
#ifndef LAVA_TIME
#define LAVA_TIME uTime.x
#endif
#ifndef LAVA_LOOK
#define LAVA_LOOK uLook.x
#endif

const float LAVA_FALL_LEAVES = 0.5, LAVA_FALL_PULL = 0.8, LAVA_FALL_SPEED = 1.6, LAVA_FLOW_SPEED = 0.7;
// (how far down it reaches full speed, in blocks, and how long that takes, in seconds)
const float LAVA_FALL_REACHED = (LAVA_FALL_SPEED * LAVA_FALL_SPEED - LAVA_FALL_LEAVES * LAVA_FALL_LEAVES) / (2.0 * LAVA_FALL_PULL);
const float LAVA_FALL_TAKES = (LAVA_FALL_SPEED - LAVA_FALL_LEAVES) / LAVA_FALL_PULL;

// The lava's seconds of falling at a place `below` blocks under the fall's top, whose height is `top`.
float lavaFallSeconds(float below, float top) {
	float falling = below < LAVA_FALL_REACHED ? (sqrt(LAVA_FALL_LEAVES * LAVA_FALL_LEAVES + 2.0 * LAVA_FALL_PULL * below) - LAVA_FALL_LEAVES) / LAVA_FALL_PULL
		: LAVA_FALL_TAKES + (below - LAVA_FALL_REACHED) / LAVA_FALL_SPEED;
	return falling - top / LAVA_FALL_SPEED;
}

// lavaNoise, repeating every `along` cells in y (a whole number) as well as every 1024 in x.
float lavaNoiseRepeating(vec2 p, float along) {
	vec2 period = vec2(1024.0, along);
	vec2 cell = floor(p), within = fract(p);
	within = within * within * (3.0 - 2.0 * within);
	vec2 here = mod(cell, period), east = mod(cell + vec2(1.0, 0.0), period), north = mod(cell + vec2(0.0, 1.0), period), ne = mod(cell + 1.0, period);
	return mix(mix(lavaHash(here), lavaHash(east), within.x), mix(lavaHash(north), lavaHash(ne), within.x), within.y);
}

float lavaRoughRepeating(vec2 p, float along) {
	return lavaNoiseRepeating(p, along) * 0.55 + lavaNoiseRepeating(p * 2.0 + 7.3, along * 2.0) * 0.3 + lavaNoiseRepeating(p * 4.0 + 19.1, along * 4.0) * 0.15;
}

// Where a place is in one part's own cells: across the flow at `acrossCells` cells a block, and along it as that part's
// lava has moved, at `speed` times the lava's own speed, repeating `repeats` times in 180 seconds of flowing.
vec2 lavaFallPlace(float across, float acrossCells, float seconds, float speed, float repeats) {
	return vec2(across * acrossCells, repeats / 180.0 * (seconds / speed - LAVA_TIME));
}

// Molten rock on the move, as light: own, the lava texture's colour there (linear); across, where it is across the flow
// in blocks, already in the texture's own pixels; seconds, its seconds of flowing (the way the flow goes, more); near, 1
// close by and 0 far off, where what is small would only glitter.
vec3 lavaMolten(vec3 own, float across, float seconds, float near) {
	float turn = 6.2831853 * LAVA_TIME / 180.0;

	// Pockets of gas, first, as they push the rest aside: in places a pocket swells as it is carried along, its rim
	// glowing, the flow parted round it, and bursts white-hot, sending a ring out.
	vec2 pocketsAt = lavaFallPlace(across, 1.0 / 1.5, seconds, 1.0, 96.0);
	vec2 pocketCell = floor(pocketsAt);
	vec2 push = vec2(0.0);
	float gas = 0.0, lifted = 0.0, liftedTo = 0.0;
	for (int dy = -1; dy <= 1; dy++)
		for (int dx = -1; dx <= 1; dx++) {
			vec2 cell = pocketCell + vec2(dx, dy), named = mod(cell, vec2(1024.0, 96.0));
			float chance = lavaHash(named + 71.3);
			if (chance < 0.65)
				continue;
			float size = 0.22 + 0.38 * lavaHash(named + 5.9);
			vec2 centre = cell + 0.3 + 0.4 * vec2(lavaHash(named + 29.0), lavaHash(named + 53.0));
			vec2 off = pocketsAt - centre;
			float apart = length(off);
			float lives = 10.0 + floor((1.0 - (size - 0.22) / 0.38) * 16.0);
			float life = fract(LAVA_TIME * lives / 180.0 + chance * 7.0);
			if (life < 0.82) {
				float swollen = smoothstep(0.0, 0.82, life), reach = size * swollen;
				float inside = 1.0 - smoothstep(reach - 0.07, reach, apart);
				float rim = inside * smoothstep(reach - 0.2, reach - 0.04, apart);
				// what flows past is pushed out round it
				push += off / max(apart, 1.0e-3) * swollen * 0.35 * reach * (1.0 - smoothstep(reach * 0.6, reach * 1.8, apart));
				lifted = max(lifted, inside * swollen);
				liftedTo = max(liftedTo, 0.55 + 0.25 * swollen);
				gas += 0.3 * rim * swollen + 0.16 * inside * swollen * dot(off / max(reach, 0.05), vec2(-0.6, 0.8));
			} else {
				float gone = (life - 0.82) / 0.18;
				gas += 0.9 * (1.0 - gone) * (1.0 - gone) * (1.0 - smoothstep(0.0, size * 1.3, apart));
				float ring = size + gone * 1.3;
				gas += 0.28 * (1.0 - gone) * (1.0 - smoothstep(0.0, 0.1, abs(apart - ring)));
			}
		}
	// (the push in blocks across, and in seconds of flowing along: the pockets' cells, as they are laid out, the other way)
	across -= push.x * 1.5;
	seconds -= push.y * 180.0 / 96.0;

	// Convection: a heavy rolling field carried along, bent by a second, drawn out by the flow.
	vec2 bendAt = lavaFallPlace(across, 0.35, seconds, 1.0, 46.0);
	vec2 bend = vec2(lavaNoiseRepeating(bendAt + vec2(11.0, 0.0), 46.0), lavaNoiseRepeating(bendAt + vec2(47.0, 0.0), 46.0)) - 0.5;
	float rolling = lavaRoughRepeating(lavaFallPlace(across, 0.22, seconds, 1.0, 29.0) + bend * 0.9, 29.0);
	// Where it is hottest the rock churns: what is fine in it is stirred, round and round.
	float hot = smoothstep(0.45, 0.8, rolling);
	vec2 stirAt = lavaFallPlace(across, 1.3, seconds, 1.15, 215.0);
	vec2 stir = vec2(lavaNoiseRepeating(stirAt + vec2(5.0, 0.0), 215.0), lavaNoiseRepeating(stirAt + vec2(31.0, 0.0), 215.0)) - 0.5;
	stir = mat2(cos(turn * 7.0), sin(turn * 7.0), -sin(turn * 7.0), cos(turn * 7.0)) * stir * hot * near;
	float fine = lavaRoughRepeating(lavaFallPlace(across, 0.9, seconds, 1.15, 136.0) + bend * 1.6 + stir * 1.4 + vec2(31.0, 0.0), 136.0);
	// Rock on the move has had no time to cool: hotter all over than a still pool.
	float heat = 0.3 + 0.7 * rolling + 0.26 * (fine - 0.5) * near;
	// Threads drawn out along the flow, brighter and darker, moving a little faster than the body.
	float threads = lavaNoiseRepeating(lavaFallPlace(across, 2.4, seconds, 1.2, 270.0) + vec2(stir.x * 0.8 + bend.x * 2.0, 0.0), 270.0);
	heat += 0.2 * (threads - 0.5) * (0.4 + 0.6 * near);
	// Channels of faster, hotter rock running along it, wandering, parting and joining again.
	float channel = 1.0 - abs(lavaNoiseRepeating(lavaFallPlace(across, 0.3, seconds, 1.3, 28.0) + vec2(bend.x * 1.2 + stir.x * 0.4 + 90.0, bend.y * 0.6), 28.0) * 2.0 - 1.0);
	heat += 0.34 * smoothstep(0.8, 1.0, channel);
	// the game's own texture stays in it as grain
	heat += (dot(own, vec3(0.299, 0.587, 0.114)) - 0.42) * 0.3;
	// the whole body breathing, region by region
	heat *= 0.93 + 0.07 * sin(turn * 20.0 + rolling * 9.0);

	// Crust: torn skins riding on the flow, slower than the lava under them and drawn out by it, where the rock is
	// coolest, and some of the plates (cooler rafts) wherever the rock is not at its hottest. Each slips a little ahead
	// or behind the rest, and cools and warms in its own time, so they part, show the glow between them, and close again.
	vec2 plates = lavaFallPlace(across, 0.7, seconds, 0.85, 80.0) + vec2(bend.x * 0.7, bend.y * 0.5);
	vec2 plateCell = floor(plates);
	float nearest = 8.0, second = 8.0, plateOf = 0.0;
	for (int dy = -1; dy <= 1; dy++)
		for (int dx = -1; dx <= 1; dx++) {
			vec2 cell = plateCell + vec2(dx, dy), named = mod(cell, vec2(1024.0, 80.0));
			float one = lavaHash(named + 3.1), other = lavaHash(named + 17.7);
			vec2 site = cell + 0.08 + 0.84 * vec2(one, other) + vec2(0.12 * cos(turn * 3.0 + one * 6.28), 0.2 * sin(turn * 2.0 + other * 6.28));
			float apart = distance(plates, site);
			if (apart < nearest) {
				second = nearest;
				nearest = apart;
				plateOf = one;
			} else if (apart < second)
				second = apart;
		}
	float cooling = 0.5 + 0.5 * sin(turn * (2.0 + floor(plateOf * 4.0)) + plateOf * 6.28);
	float crust = max(smoothstep(0.0, 0.1, 0.36 - heat + 0.2 * (cooling - 0.5)), step(0.76, plateOf) * smoothstep(0.0, 0.1, 0.66 - heat + 0.15 * (cooling - 0.5)));
	float crack = 1.0 - smoothstep(0.02, 0.06 + 0.09 * (1.0 - cooling), second - nearest);
	float skin = 0.04 + 0.13 * fine * near + 0.06 * plateOf;
	heat = mix(heat, mix(skin, 0.55 + 0.4 * rolling, crack), crust * 0.9);

	// the pockets over it all: lifting the crust off where they swell, and their rims and bursts
	heat = mix(heat, max(heat, liftedTo), lifted);
	heat += gas;
	// small bubbles breaking all the time where the rock is open, carried along with it
	vec2 specks = floor(lavaFallPlace(across, 16.0, seconds, 1.0, 4608.0));
	float tick = floor(LAVA_TIME * 4.0);
	heat += 0.25 * near * (1.0 - crust) * step(0.992, lavaHash(vec2(specks.x, mod(specks.y, 4608.0)) + tick * vec2(3.7, 9.1)));

	return mix(own, lavaGlow(heat), LAVA_LOOK);
}

// The side of a lava fall. own: the lava texture's colour there (linear); world: where it is in the world; faceNormal:
// which way the face points; top: the height of the fall's top, in sixty-fours (LavaFalls); away: how far it is from
// the camera.
vec3 lavaFallSurface(vec3 own, vec3 world, vec3 faceNormal, float top, float away) {
	if (LAVA_LOOK <= 0.0)
		return own;
	// Across the fall: x and z together, the same at the edge two faces share, so a fall's corners join. (The face's own
	// coordinate is taken whole: the face lies on it, and its pixels would otherwise fall either side of it at random.)
	bool eastWest = abs(faceNormal.x) > abs(faceNormal.z);
	float along = eastWest ? world.z : world.x, through = eastWest ? world.x : world.z;
	// in the texture's own pixels
	float across = (floor(along * 16.0) + 0.5) / 16.0 + floor(through + 0.5);
	float height = (floor(world.y * 16.0) + 0.5) / 16.0;
	float below = mod(top - height, float(LAVA_FALL_REPEAT));
	return lavaMolten(own, across, lavaFallSeconds(below, height + below), 1.0 - smoothstep(24.0, 72.0, away));
}

// The top of lava that flows (a stream, the spread at the foot of a fall): flow, the way it flows over the ground (x
// and z, of length 1). The rest as lavaFallSurface.
vec3 lavaFlowSurface(vec3 own, vec3 world, vec2 flow, float away) {
	if (LAVA_LOOK <= 0.0)
		return own;
	// in the texture's own pixels, then across the flow and along it
	vec2 place = (floor(world.xz * 16.0) + 0.5) / 16.0;
	float across = dot(place, vec2(-flow.y, flow.x)), along = dot(place, flow);
	return lavaMolten(own, across, along / LAVA_FLOW_SPEED, 1.0 - smoothstep(24.0, 72.0, away));
}

// The way lava flows from its mark in the G-buffer (LAVA_FLOW_STEPS on: the turn from +x towards +z, in LAVA_FLOW_TURNS).
vec2 lavaFlowWay(int turns) {
	float angle = 6.2831853 * float(turns) / float(LAVA_FLOW_TURNS);
	return vec2(cos(angle), sin(angle));
}

#endif
