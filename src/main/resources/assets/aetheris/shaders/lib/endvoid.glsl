// The End portal as a window on somewhere outside the world: not a black sheet with stars on it, but a calm dark ocean
// with depth under it that cannot be judged, in which clouds of light, stars, a galaxy or two and now and then
// something far larger drift at their own speeds. Part of the look (the "Fantasy Colour" setting); with the look off
// the portal is the game's own.
//
// endOcean is the portal's surface (terrain/gbuffer.frag draws it on a quad the mesher lays just over the game's own);
// endFrame is what it does to the frame blocks round it. Worked out from where a pixel is and from the time, in
// sixteenth-of-a-block pixels, with no textures read.
//
// The time starts again every 180 seconds (uTime.x): everything here goes round a whole number of times in that.

float endHash(vec2 p) {
	vec3 q = fract(vec3(p.xyx) * vec3(0.1031, 0.1030, 0.0973));
	q += dot(q, q.yzx + 33.33);
	return fract((q.x + q.y) * q.z);
}

float endNoise(vec2 p) {
	vec2 cell = floor(p), within = fract(p);
	within = within * within * (3.0 - 2.0 * within);
	return mix(mix(endHash(cell), endHash(cell + vec2(1.0, 0.0)), within.x),
		mix(endHash(cell + vec2(0.0, 1.0)), endHash(cell + vec2(1.0, 1.0)), within.x), within.y);
}

float endRough(vec2 p) {
	return endNoise(p) * 0.55 + endNoise(p * 2.1 + 7.3) * 0.3 + endNoise(p * 4.3 + 19.1) * 0.15;
}

// What is seen at one depth under the surface: the place on that depth's plane that the line of sight passes through,
// in that plane's own pixels (coarser the deeper, as far things are).
vec2 endLayer(vec2 surface, vec2 slide, float depth, vec2 drift) {
	vec2 at = surface + slide * depth + drift;
	return (floor(at * 16.0) + 0.5) / 16.0;
}

// position: of the pixel, relative to the camera; faceNormal: the way the face points (up for the portal seen from
// above, down from below; any of six for an End gateway). Returns the colour, as the screen has colours (not linear).
vec3 endOcean(vec3 position, vec3 faceNormal) {
	vec3 sight = normalize(position);
	vec3 world = vec3(uCameraBlock.xyz & 1023) + uCameraFraction.xyz + position;
	// along the face, and into it
	vec2 surface = abs(faceNormal.y) > 0.5 ? world.xz : abs(faceNormal.x) > 0.5 ? world.zy : world.xy;
	vec2 sightAlong = abs(faceNormal.y) > 0.5 ? sight.xz : abs(faceNormal.x) > 0.5 ? sight.zy : sight.xy;
	float sightInto = abs(abs(faceNormal.y) > 0.5 ? sight.y : abs(faceNormal.x) > 0.5 ? sight.x : sight.z);
	float turn = 6.2831853 * uTime.x / 180.0;
	// The surface is a liquid: slow rings go out across it from places that wander, and what is under it is seen
	// through them a little displaced.
	vec2 bent = vec2(0.0);
	float rings = 0.0;
	for (int i = 0; i < 3; i++) {
		float own = float(i) * 2.4;
		vec2 centre = floor(surface / 6.0 + 0.5) * 6.0 + 2.2 * vec2(cos(turn * (2.0 + float(i)) + own), sin(turn * (3.0 + float(i)) + own * 1.7));
		vec2 from = surface - centre;
		float away = length(from);
		float wave = sin(away * 5.0 - turn * (36.0 + 12.0 * float(i)) + own) * exp(-away * 0.55);
		bent += from / max(away, 0.05) * wave * 0.07;
		rings += wave;
	}
	// how the line of sight slides across the planes below: steeply seen, a little; along the surface, a long way
	vec2 slide = sightAlong / max(sightInto, 0.22) + bent;

	vec3 colour = vec3(0.004, 0.004, 0.012);
	// clouds of light, far down, two sheets drifting against each other
	vec2 driftA = vec2(cos(turn), sin(turn)) * 2.0, driftB = vec2(cos(turn * 2.0 + 2.0), -sin(turn * 2.0 + 2.0)) * 1.4;
	float cloudA = endRough(endLayer(surface, slide, 9.0, driftA) * 0.16 + 5.0);
	float cloudB = endRough(endLayer(surface, slide, 5.0, driftB) * 0.27 + 31.0);
	colour += vec3(0.070, 0.022, 0.150) * smoothstep(0.45, 0.85, cloudA);
	colour += vec3(0.012, 0.085, 0.105) * smoothstep(0.50, 0.88, cloudB) * (0.4 + 0.6 * cloudA);
	colour += vec3(0.020, 0.012, 0.070) * smoothstep(0.3, 0.7, 1.0 - cloudA);
	// dust: a fine grain in the nearer sheet
	colour += vec3(0.05, 0.05, 0.07) * step(0.965, endHash(floor(endLayer(surface, slide, 2.5, driftB * 0.5) * 16.0))) * cloudB;

	// stars, sheet below sheet, each drifting its own way; the deeper the smaller and the more of them
	for (int layer = 1; layer <= 5; layer++) {
		float depth = 1.5 + float(layer) * 2.6, cells = 1.6 + float(layer) * 0.9;
		vec2 drift = vec2(cos(turn * float(layer) + float(layer)), sin(turn * float(layer) + float(layer) * 2.0)) * 0.8;
		vec2 at = endLayer(surface, slide, depth, drift) * cells + float(layer) * 41.0;
		vec2 cell = floor(at);
		float chance = endHash(cell + float(layer) * 13.0);
		if (chance > 0.80) {
			vec2 place = cell + 0.2 + 0.6 * vec2(endHash(cell + 3.0), endHash(cell + 9.0));
			float twinkle = 0.65 + 0.35 * sin(turn * (15.0 + floor(chance * 300.0)) + chance * 80.0);
			float star = smoothstep(0.075 * cells, 0.0, distance(at, place)) * twinkle * (1.25 - 0.17 * float(layer));
			float kind = endHash(cell + 21.0);
			colour += star * (kind > 0.85 ? vec3(1.0, 0.82, 0.45) : kind > 0.5 ? vec3(0.55, 0.95, 1.0) : vec3(0.92, 0.92, 1.0));
		}
	}

	// galaxies: in some of the great cells of the deepest sheet, a slow wheel of light
	{
		vec2 at = endLayer(surface, slide, 14.0, driftA * 0.4) / 7.0 + 17.0;
		vec2 cell = floor(at);
		float chance = endHash(cell + 57.0);
		if (chance > 0.55) {
			vec2 from = (at - (cell + 0.3 + 0.4 * vec2(endHash(cell + 1.0), endHash(cell + 2.0)))) * vec2(1.0, 1.0 + chance);
			float away = length(from) * 5.5, angle = atan(from.y, from.x);
			float arms = 0.5 + 0.5 * sin(angle * 2.0 - log(max(away, 0.02)) * 3.2 + turn * 2.0 + chance * 20.0);
			float wheel = exp(-away * 1.5) * (0.25 + 0.75 * arms * arms);
			colour += vec3(0.30, 0.18, 0.62) * wheel + vec3(1.0, 0.85, 0.55) * exp(-away * 6.0) * 0.7;
		}
	}

	// And, seldom, something very large and very far down, that is there for some seconds and is gone: a ringed
	// world, dark against the light behind it with a thin bright edge. Each great cell of the deep has its own time
	// for it, and in most of its times shows nothing; where one comes it is of its own size and lean, in its own
	// place, and it crosses slowly as it comes and goes. (They came all at once at first, one to every three blocks,
	// in rows: the owner's picture of it was a sheet of them. "It should be random and moving, fluid.")
	{
		vec2 seen = endLayer(surface, slide, 5.0, driftA * 0.3);
		// (the grid they are counted in is itself bent, so that no rows can be made out)
		vec2 grid = seen / 9.0 + (vec2(endNoise(seen * 0.07 + 3.0), endNoise(seen * 0.07 + 51.0)) - 0.5) * 1.6;
		vec2 cell = floor(grid);
		float own = endHash(cell + 131.0);
		float clock = uTime.x / 60.0 + own;
		float which = mod(floor(clock), 3.0), phase = fract(clock);
		float pick = endHash(cell + which * 17.0 + 7.0);
		float shows = pick > 0.72 ? smoothstep(0.18, 0.38, phase) * (1.0 - smoothstep(0.62, 0.86, phase)) : 0.0;
		if (shows > 0.0) {
			float size = 0.5 + 1.1 * endHash(cell + which * 5.0 + 23.0), lean = (endHash(cell + which * 3.0 + 41.0) - 0.5) * 2.4;
			vec2 way = vec2(cos(own * 40.0), sin(own * 40.0));
			vec2 home = (cell + 0.3 + 0.4 * vec2(endHash(cell + which + 1.0), endHash(cell + which + 2.0))) + way * (phase - 0.5) * 0.35;
			vec2 from = (grid - home) * 9.0 / size;
			// (its edge is not a drawn circle: the liquid it is seen through moves)
			from += (vec2(endNoise(seen * 1.3 + turn * 3.0), endNoise(seen * 1.3 - turn * 3.0 + 9.0)) - 0.5) * 0.10;
			float away = length(from);
			float body = 1.0 - smoothstep(0.52, 0.60, away);
			float edge = smoothstep(0.48, 0.56, away) * (1.0 - smoothstep(0.58, 0.70, away));
			float c = cos(lean), si = sin(lean);
			vec2 tilted = vec2(from.x * c + from.y * si, (from.y * c - from.x * si) * (2.6 + 2.0 * pick));
			float ring = smoothstep(0.12, 0.0, abs(length(tilted) - 1.05)) * (1.0 - body * step(0.0, tilted.y));
			colour = mix(colour, vec3(0.002, 0.002, 0.006), body * shows * 0.9);
			colour += (vec3(0.25, 0.75, 0.85) * edge * 0.5 + vec3(0.85, 0.72, 0.42) * ring * 0.4) * shows;
		}
	}

	// the surface itself: the faintest sheen along the crests of its rings
	colour += vec3(0.05, 0.16, 0.18) * smoothstep(0.55, 1.0, rings) * 0.35;
	return clamp(colour, 0.0, 1.0);
}

// What the portal does to the frame blocks round it: old signs that come up and fade, in pale teal and gold, and a
// slow light that travels the ring. Returns the light's colour (as the screen has colours) and how much of it there is.
vec4 endFrame(vec3 position, vec3 faceNormal) {
	vec3 world = vec3(uCameraBlock.xyz & 1023) + uCameraFraction.xyz + position;
	vec2 place = abs(faceNormal.y) > 0.5 ? world.xz : abs(faceNormal.x) > 0.5 ? world.zy : world.xy;
	place = (floor(place * 16.0) + 0.5) / 16.0;
	float turn = 6.2831853 * uTime.x / 180.0;
	float lit = 0.0;
	vec2 quarter = floor(place * 2.0);
	float sign = endHash(quarter + 91.0);
	if (sign > 0.35) {
		vec2 pixel = floor(fract(place * 2.0) * 8.0);
		bool inside = all(greaterThanEqual(pixel, vec2(1.0))) && all(lessThanEqual(pixel, vec2(6.0)));
		// (the same on either side of its middle, as a sign cut on purpose is)
		float stroke = step(0.55, endHash(vec2(min(pixel.x, 7.0 - pixel.x), pixel.y) + quarter * 29.0));
		float shows = smoothstep(-0.2, 1.0, sin(turn * (2.0 + floor(sign * 4.0)) + sign * 50.0));
		lit = (inside ? stroke : 0.0) * shows * 0.75;
	}
	// a hairline of light here and there, steady
	lit = max(lit, 0.5 * smoothstep(0.93, 0.99, 1.0 - abs(endNoise(place * 1.3 + 15.0) * 2.0 - 1.0)));
	// the light that goes round, six times in the 180 seconds
	float travelling = pow(0.5 + 0.5 * cos(atan(world.z - floor(world.z / 5.0 + 0.5) * 5.0, world.x - floor(world.x / 5.0 + 0.5) * 5.0) - turn * 6.0), 12.0);
	lit *= 0.55 + 0.9 * travelling;
	vec3 colour = mix(vec3(0.30, 0.95, 0.90), vec3(1.0, 0.85, 0.50), smoothstep(0.6, 1.0, sign) * 0.8);
	return vec4(colour, clamp(lit, 0.0, 1.0));
}
