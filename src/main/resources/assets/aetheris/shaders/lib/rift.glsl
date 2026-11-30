// The Nether portal as a tear in the world: no flat purple sheet, but a wound with something moving in it and a depth
// behind it that cannot be judged. Part of the look (the "Fantasy Colour" setting); with the look off the portal is the
// game's own texture.
//
// riftSurface is the portal itself (terrain/forward.frag draws it); riftFrame is what the tear does to the obsidian
// that holds it (terrain/gbuffer.frag). Both are worked out from where a pixel is and from the time, in the blocks'
// own sixteenth-of-a-block pixels, with no textures read and nothing simulated.
//
// The time starts again every 180 seconds (uTime.x): what turns, turns a whole number of times in that; what pulses,
// pulses a whole number of times.

float riftHash(vec2 p) {
	vec3 q = fract(vec3(p.xyx) * vec3(0.1031, 0.1030, 0.0973));
	q += dot(q, q.yzx + 33.33);
	return fract((q.x + q.y) * q.z);
}

float riftNoise(vec2 p) {
	vec2 cell = floor(p), within = fract(p);
	within = within * within * (3.0 - 2.0 * within);
	return mix(mix(riftHash(cell), riftHash(cell + vec2(1.0, 0.0)), within.x),
		mix(riftHash(cell + vec2(0.0, 1.0)), riftHash(cell + vec2(1.0, 1.0)), within.x), within.y);
}

float riftRough(vec2 p) {
	return riftNoise(p) * 0.55 + riftNoise(p * 2.1 + 7.3) * 0.3 + riftNoise(p * 4.3 + 19.1) * 0.15;
}

vec2 riftTurned(vec2 p, float angle) {
	float c = cos(angle), s = sin(angle);
	return vec2(c * p.x - s * p.y, s * p.x + c * p.y);
}

// A slow heartbeat, two strokes and a rest, 54 to the 180 seconds: 0 at rest to 1 on the stroke.
float riftBeat() {
	float phase = fract(uTime.x * 54.0 / 180.0);
	return exp(-phase * 9.0) + 0.6 * exp(-abs(phase - 0.22) * 16.0) * step(0.16, phase);
}

// position: relative to the camera; faceNormal: the way the portal's face points; fromCentre: where the pixel is on the
// portal, in blocks from its middle (across, up); reach: half the portal's width and height in blocks.
// Returns the colour (linear) and how solid it is; glows: how much of it is light of its own, for bloom.
vec4 riftSurface(vec3 position, vec3 faceNormal, vec2 fromCentre, vec2 reach, out float glows) {
	vec3 sight = normalize(position);
	vec3 across = abs(faceNormal.x) > 0.5 ? vec3(0.0, 0.0, 1.0) : vec3(1.0, 0.0, 0.0);
	// in the portal's own pixels
	vec2 p = (floor(fromCentre * 16.0) + 0.5) / 16.0;
	float turn = 6.2831853 * uTime.x / 180.0, beat = riftBeat();
	// how far out from the middle, 0 to 1 at the frame
	float out01 = clamp(length(p / max(reach, vec2(0.5))), 0.0, 1.4);
	// it breathes: the whole surface drawn a little towards the middle and let go
	p *= 1.0 + 0.05 * sin(turn * 18.0) - 0.04 * beat;

	// The surface: layers turning about the middle at their own speeds, faster near it, like something going down a
	// drain that has no bottom.
	float spin = turn * 6.0 + 1.8 / (0.3 + out01);
	vec2 inner = riftTurned(p, spin), outer = riftTurned(p, -turn * 4.0 - 0.9 / (0.4 + out01));
	float thick = riftRough(inner * 0.9 + 3.0), thin = riftRough(outer * 1.7 + 11.0), grain = riftNoise(inner * 3.3 + 40.0);

	// The depth behind it. What is seen there slides against the surface as the eye moves, layer behind layer, so it
	// has no distance that can be told: stars, a stain of far light, embers going up, and now and then a red country.
	vec2 slide = vec2(dot(sight, across), sight.y) / max(abs(dot(sight, faceNormal)), 0.3);
	vec3 depth = vec3(0.004, 0.0, 0.010);
	float stars = 0.0;
	for (int layer = 1; layer <= 4; layer++) {
		vec2 at = (fromCentre + slide * (float(layer) * 1.7)) * (2.5 + float(layer) * 1.5) + float(layer) * 37.0;
		vec2 cell = floor(at);
		float chance = riftHash(cell + float(layer) * 17.0);
		if (chance > 0.93) {
			vec2 place = cell + 0.25 + 0.5 * vec2(riftHash(cell + 3.0), riftHash(cell + 9.0));
			float twinkle = 0.6 + 0.4 * sin(turn * (20.0 + floor(chance * 400.0)) + chance * 60.0);
			float star = smoothstep(0.16, 0.0, distance(at, place)) * twinkle / float(layer);
			stars += star;
			depth += star * mix(vec3(0.7, 0.75, 1.3), vec3(1.3, 0.55, 0.45), riftHash(cell + 21.0));
		}
	}
	float stain = riftRough((fromCentre + slide * 6.0) * 0.35 + vec2(cos(turn * 2.0), sin(turn * 2.0)) * 0.6 + 60.0);
	depth += vec3(0.05, 0.008, 0.11) * smoothstep(0.5, 0.9, stain) + vec3(0.008, 0.012, 0.045) * smoothstep(0.35, 0.7, 1.0 - stain);
	// (a glimpse of the other side, for a moment, a few times a minute)
	float glimpse = smoothstep(0.9, 1.0, sin(turn * 11.0 + 1.3));
	float country = riftRough((fromCentre + slide * 3.5) * vec2(0.5, 1.4) + 90.0);
	depth += vec3(0.9, 0.16, 0.03) * glimpse * smoothstep(0.45, 0.8, country) * (1.0 - smoothstep(0.2, 1.0, out01));
	// embers and drops of the red stuff, going up against all sense, in the middle distance
	float embers = 0.0;
	vec2 column = (fromCentre + slide * 2.4) * vec2(5.0, 1.0);
	float lane = floor(column.x);
	for (int which = 0; which < 2; which++) {
		float own = riftHash(vec2(lane, float(which) * 13.0 + 5.0));
		if (own < 0.45)
			continue;
		// (a whole number of climbs in the 180 seconds)
		float climb = fract(uTime.x * (6.0 + floor(own * 14.0)) / 180.0 + own * 9.0);
		float height = (climb * 2.0 - 1.0) * (reach.y + 1.5);
		vec2 away = vec2((fract(column.x) - 0.3 - 0.4 * own) / 5.0, column.y - height);
		embers += smoothstep(0.07, 0.0, length(away * vec2(1.0, 0.55))) * (1.0 - climb) * 1.6;
		// its trail below it
		embers += 0.35 * smoothstep(0.035, 0.0, abs(away.x)) * smoothstep(0.0, -0.6, away.y) * step(away.y, 0.0) * (1.0 - climb);
	}
	depth += vec3(1.8, 0.22, 0.05) * embers;

	// What lies over the depth: a skin like liquid shadow, thickest at the frame and worn through in the middle.
	float skin = smoothstep(0.30, 0.72, thick * 0.6 + thin * 0.4 + 0.42 * out01 - 0.10);
	vec3 surface = mix(vec3(0.008, 0.0, 0.012), vec3(0.055, 0.004, 0.07), grain * thin);
	// dark fingers reaching in from the frame and drawing back
	float fingers = smoothstep(0.55, 0.82, riftRough(p * 1.2 + vec2(sin(turn * 4.0), cos(turn * 4.0)) * 0.8 + 70.0)) * smoothstep(0.25, 0.95, out01);
	surface *= 1.0 - 0.85 * fingers;
	// rivers of dark red through it, and thin bright veins that beat
	float rivers = smoothstep(0.62, 0.88, 1.0 - abs(riftNoise(inner * 0.6 + thick * 1.1 + 7.0) * 2.0 - 1.0));
	surface = mix(surface, vec3(0.16, 0.0, 0.006), rivers * 0.9);
	float veins = smoothstep(0.86, 0.985, 1.0 - abs(riftNoise(outer * 1.4 + thin * 1.5 + 23.0) * 2.0 - 1.0));
	surface += vec3(1.1, 0.03, 0.02) * veins * (0.35 + 0.9 * beat);
	// cracks that spread bright for a moment and go out, now here and now there
	float where = riftNoise(p * 0.5 + 130.0);
	float surge = pow(max(sin(turn * (12.0 + floor(where * 4.0)) + where * 40.0), 0.0), 10.0);
	float cracks = smoothstep(0.90, 0.99, 1.0 - abs(riftNoise(p * 2.3 + 51.0) * 2.0 - 1.0)) * surge;
	surface += vec3(2.3, 0.45, 0.16) * cracks;
	// the edge of the tear, where what is behind it shows violet
	float rim = smoothstep(0.95, 1.3, out01);
	surface += vec3(0.20, 0.03, 0.42) * rim * (0.2 + 0.5 * thin);

	vec3 colour = mix(depth, surface, skin);
	// each beat sends a ring out across it from the middle
	float ringAt = fract(uTime.x * 54.0 / 180.0);
	float ring = smoothstep(0.07, 0.0, abs(out01 - ringAt * 1.3)) * (1.0 - ringAt) * (1.0 - ringAt);
	colour += vec3(0.8, 0.04, 0.06) * ring * 0.5;

	glows = 0.5 * clamp(veins * (0.3 + 0.7 * beat) * skin + cracks + ring * 0.35 + (stars * 0.6 + embers * 0.6) * (1.0 - skin), 0.0, 1.0);
	return vec4(colour, 0.985);
}

// What the tear does to the obsidian that frames it: red cracks that beat, old marks cut into it, and a spark of light
// that runs along it now and then. Returns the light's colour (linear) and how much of the surface is that light.
// position: relative to the camera; faceNormal: the way the face points.
vec4 riftFrame(vec3 position, vec3 faceNormal) {
	vec3 world = vec3(uCameraBlock.xyz & 1023) + uCameraFraction.xyz + position;
	vec2 place = abs(faceNormal.y) > 0.5 ? world.xz : abs(faceNormal.x) > 0.5 ? world.zy : world.xy;
	place = (floor(place * 16.0) + 0.5) / 16.0;
	float turn = 6.2831853 * uTime.x / 180.0, beat = riftBeat();
	float near = 1.0 - smoothstep(20.0, 56.0, length(position));
	// cracks
	float cracked = smoothstep(0.87, 0.985, 1.0 - abs(riftNoise(place * 1.6 + riftNoise(place * 0.7) * 1.8 + 9.0) * 2.0 - 1.0));
	float lit = cracked * (0.35 + 0.75 * beat);
	// marks: in some of the block's quarters a sign made of a few of its pixels, coming up and fading
	vec2 quarter = floor(place * 2.0);
	float sign = riftHash(quarter + 77.0);
	if (sign > 0.6) {
		vec2 pixel = floor(fract(place * 2.0) * 8.0);
		bool inside = all(greaterThanEqual(pixel, vec2(1.0))) && all(lessThanEqual(pixel, vec2(6.0)));
		// (the same on either side of its middle, as a sign that was cut on purpose is)
		float stroke = step(0.56, riftHash(vec2(min(pixel.x, 7.0 - pixel.x), pixel.y) + quarter * 31.0));
		float shows = smoothstep(0.2, 1.0, sin(turn * (3.0 + floor(sign * 5.0)) + sign * 50.0));
		lit = max(lit, (inside ? stroke : 0.0) * shows * 0.7 * near);
	}
	vec3 colour = mix(vec3(1.3, 0.06, 0.03), vec3(1.6, 0.42, 0.10), cracked * beat);
	// the spark: a bright place that travels the frame, four times in the 180 seconds, white-violet
	float along = world.x + world.y + world.z;
	float spark = smoothstep(0.5, 0.0, abs(fract(along / 24.0 - uTime.x * 4.0 / 180.0 * 30.0) - 0.5) * 24.0)
		* smoothstep(0.985, 1.0, sin(turn * 4.0 + floor(along / 24.0)))
		* step(0.45, riftNoise(place * 5.0 + uTime.x * 9.0));
	colour = mix(colour, vec3(1.5, 1.2, 2.2), clamp(spark, 0.0, 1.0));
	return vec4(colour, clamp(max(lit, spark), 0.0, 1.0));
}
