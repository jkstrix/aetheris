// The End's sky (work list O6, E3; docs/analysis/2026-12-03-end-atmosphere-plan.md): sky/sky.frag built with END_SKY, drawn
// in the End while its atmosphere is on, in the place of the game's tiled stars, which are the outer-space look the brief
// rejects. A sky of its own kind, not the normal sky with its sun and moon:
//
// - No star field: a deep, dim gradient, darkest overhead, darker still below towards the void.
// - Ribbons of energy: vast, slow bands of faint light high up that fold over themselves, and drift against the way they
//   seem to lean. Not an aurora: they move wrongly.
// - A weak cosmic glow along the horizon, lavender to cyan by turns round it, which the air (E2) fades into, so islands and
//   sky have no hard line between them.
// Colours as the screen shows them (sky/sky.frag takes them to light for the float scene: endLightOf). Everything that moves
// goes round a whole number of times in the clock's 180 seconds. Needs lib/end.glsl and lib/sky.glsl (skyNoise2, skyNoise3).

// The gradient: overhead, at the horizon, and straight down.
const vec3 END_SKY_OVERHEAD = vec3(0.006, 0.004, 0.013), END_SKY_HORIZON = vec3(0.030, 0.024, 0.050), END_SKY_BELOW = vec3(0.003, 0.009, 0.013);
// The glow along the horizon, lavender and cyan, and how far above and below it it reaches.
const vec3 END_GLOW_LAVENDER = vec3(0.19, 0.16, 0.29), END_GLOW_CYAN = vec3(0.10, 0.27, 0.32);
const float END_GLOW_WIDE = 0.11;
// The ribbons: how bright they are at most, and their colours.
const float END_RIBBONS = 0.30;
const vec3 END_RIBBON_PALE = vec3(0.32, 0.58, 0.66), END_RIBBON_VIOLET = vec3(0.42, 0.28, 0.62);

// The clock's turn, 0 to 2 pi over its 180 seconds.
float endTurn() {
	return uTime.x * (6.2831853 / END_CLOCK);
}

// How much ribbon there is in a direction above the horizon, and how far it is from pale to violet (y).
vec2 endRibbons(vec3 direction) {
	if (direction.y < 0.04)
		return vec2(0.0);
	// the dome laid out flat, so that bands across it are vast arcs overhead
	vec2 dome = direction.xz / (direction.y + 0.30);
	float turn = endTurn();
	// The bands lean one way (their slant) and the whole of them drifts the other: the warp that folds them moves round a
	// circle one way, the bands slide across the other, once in the clock's turn each, so they are back where they began.
	vec2 circle = vec2(cos(turn), sin(turn));
	vec2 fold = vec2(skyNoise2(dome * 0.9 + circle * 0.6), skyNoise2(dome * 0.9 + vec2(5.2, 1.3) - circle * 0.6)) - 0.5;
	vec2 warped = dome + 1.1 * fold;
	float across = warped.x * 2.4 + warped.y * 1.1 - 2.0 * skyNoise2(warped * 0.7 - circle * 0.4);
	// (sliding against the lean: the phase goes back once round as the clock goes forward)
	float band = abs(sin(across * 1.5 - turn));
	float thin = pow(1.0 - band, 10.0) + 0.35 * pow(1.0 - band, 3.0) * 0.4;
	// broken along their length, faint where they fold most, and gone near the horizon, where the glow is
	float along = skyNoise2(warped * 1.7 + circle * 0.3);
	float strength = thin * smoothstep(0.2, 0.75, along) * smoothstep(0.04, 0.30, direction.y);
	return vec2(strength * END_RIBBONS, smoothstep(0.3, 0.8, skyNoise2(warped * 0.5 + 9.1)));
}

// The End's sky in a direction, as the screen shows it, without the storm.
vec3 endSkyBase(vec3 direction) {
	float up = direction.y;
	vec3 colour = up >= 0.0 ? mix(END_SKY_HORIZON, END_SKY_OVERHEAD, smoothstep(0.0, 0.75, up)) : mix(END_SKY_HORIZON, END_SKY_BELOW, smoothstep(0.0, 0.5, -up));
	// the glow along the horizon, lavender and cyan by turns round it, the turns drifting slowly round
	float around = atan(direction.z, direction.x);
	// (the noise read round a circle, so it meets itself behind the eye)
	float hue = 0.5 + 0.5 * sin(around * 2.0 + endTurn()) * (0.6 + 0.4 * skyNoise2(vec2(cos(around), sin(around)) * 1.6 + 3.0));
	float glow = exp(-(up * up) / (END_GLOW_WIDE * END_GLOW_WIDE)) * (up < 0.0 ? 0.55 : 1.0);
	colour += mix(END_GLOW_LAVENDER, END_GLOW_CYAN, hue) * glow * (0.75 + 0.25 * endAmbientHue().b);
	// the ribbons, laid over as light
	vec2 ribbons = endRibbons(direction);
	colour += mix(END_RIBBON_PALE, END_RIBBON_VIOLET, ribbons.y) * ribbons.x;
	return colour;
}


#ifdef END_STORM
// ---- E4. The storm over the main island
//
// A vortex of purple-black cloud high above the island's centre, (0, 0), between EndStorm.LOW and HIGH: two layers of it, so
// it has depth as the eye moves under it, each a disc several hundred blocks across, strongest over the island and calm by
// about a thousand blocks out, so the outer islands keep a quiet sky. Within it:
// - rotating masses: noise turned about the centre with the storm (uEndStorm.x, in turns, which the client moves on at its
//   mood's pace), the inner masses at twice the outer's speed and three times, each a whole number of turns of the one
//   turn, so nothing jumps as it starts round again;
// - cyan plasma rivers along its three spiral arms;
// - white fractures that open and close across it;
// - magenta discharges arcing where two masses meet, more often the wilder it is (uEnd.y);
// - the lightning of its bolt (EndStorm, uEndBolt): branching in the cloud round the bolt's place, the cloud there lit from
//   within, and for some bolts a jagged stroke reaching down out of it.
// All noise and time, no textures; drawn in the sky pass at every pixel where the sky is seen.
// The cloud's own colour, and the light within it: plasma, fractures, discharges and lightning.
const vec3 END_STORM_CLOUD = vec3(0.040, 0.014, 0.058), END_STORM_UNDER = vec3(0.10, 0.05, 0.16);
const vec3 END_PLASMA = vec3(0.16, 0.78, 0.92), END_FRACTURE = vec3(0.92, 0.95, 1.0), END_DISCHARGE = vec3(0.95, 0.22, 0.82), END_BOLT_LIGHT = vec3(0.82, 0.88, 1.0);
// Its floor and roof (EndStorm.LOW, HIGH), and how far out it reaches: full within the first, calm by the second.
const float END_STORM_LOW = 255.0, END_STORM_HIGH = 335.0, END_STORM_NEAR = 260.0, END_STORM_FAR = 1000.0;

// p turned about the centre by a share of a turn.
vec2 endTurned(vec2 p, float turns) {
	float a = turns * 6.2831853, c = cos(a), s = sin(a);
	return vec2(c * p.x - s * p.y, s * p.x + c * p.y);
}

// A ridge of noise: 1 along the lines where the noise crosses its middle, falling away either side.
float endRidge(float n, float sharp) {
	return pow(1.0 - abs(2.0 * n - 1.0), sharp);
}

// One layer of the storm where the line of sight crosses it at p (in the world, across), seen from {away} blocks off:
// rgb what it gives as the screen shows it (premultiplied), a how much of what is behind it it hides.
vec4 endStormLayer(vec2 p, float away, float layer) {
	float r = length(p);
	float reach = 1.0 - smoothstep(END_STORM_NEAR, END_STORM_FAR, r);
	if (reach <= 0.0)
		return vec4(0.0);
	float turn = uEndStorm.x, mood = uEnd.y;
	float clock = endTurn();
	// the masses: the outer turning with the storm, the inner twice and three times as fast
	vec2 outer = endTurned(p, -turn), middle = endTurned(p, -2.0 * turn), inner = endTurned(p, -3.0 * turn);
	float inward = 1.0 - smoothstep(60.0, 420.0, r);
	float masses = skyNoise2(outer / 190.0 + layer * 3.1) * 0.55 + skyNoise2(outer / 83.0 + 1.7 + layer) * 0.25;
	float core = skyNoise2(middle / 120.0 + 4.3 + layer) * 0.6 + skyNoise2(inner / 55.0 + 8.9) * 0.4;
	masses = mix(masses + 0.12, core, inward * 0.7);
	// the spiral arms, wound into the centre, turning with the storm; fading out close to the centre, where every arm would
	// meet in a point (the owner, 2026-12-04: the joins could be seen at 0, 0)
	float angle = atan(outer.y, outer.x);
	float arms = 0.5 + 0.5 * sin(3.0 * angle + log(r + 40.0) * 4.2 + 1.5 * (masses - 0.5));
	arms = mix(0.5, arms, smoothstep(15.0, 90.0, r));
	float thick = clamp((masses * 0.9 + arms * 0.45 - 0.38) * 1.8, 0.0, 1.0) * reach;
	// (thinner seen edge-on from far off, where many blocks of it lie along the line)
	thick *= 0.55 + 0.45 * smoothstep(3000.0, 600.0, away);
	if (thick <= 0.002)
		return vec4(0.0);
	vec3 glow = vec3(0.0);
	// cyan plasma rivers along the arms, flowing round with the storm: noise read round a circle wound as the arms are, so
	// it meets itself where the angle comes round (read by the angle itself, it had a seam out from the centre there)
	float wind = angle + log(r + 40.0) * 1.4;
	vec3 flow = vec3(cos(clock), sin(clock), 0.0) * 0.5 + layer * 5.0;
	float river = endRidge(skyNoise3(vec3(cos(wind) * 0.9, sin(wind) * 0.9, log(r + 40.0) * 7.8) + flow), 9.0) * smoothstep(0.55, 0.85, arms);
	glow += END_PLASMA * river * (0.35 + 0.45 * mood);
	// white fractures, opening and closing on beats of their own (eight times round the clock's turn), the beat's offset
	// smooth noise over the storm, so an opening spreads across it with no edge (offsets by squares of the storm ended
	// fractures on straight lines, four squares meeting at the centre)
	float beat = 0.5 + 0.5 * sin(clock * 8.0 + skyNoise2(outer / 140.0 + 23.0 + layer * 7.0) * 18.85);
	float fracture = endRidge(skyNoise2(outer / 34.0 + 11.0 + layer), 28.0) * smoothstep(0.82, 0.98, beat);
	glow += END_FRACTURE * fracture * 0.8;
	// magenta discharges where the outer masses and the inner meet, flickering on beats of their own, more the wilder it is
	float meet = endRidge(clamp(masses - core + 0.5, 0.0, 1.0), 40.0);
	// (their beat's offset smooth noise as well, for the same reason)
	float flicker = smoothstep(0.93 - 0.18 * mood, 1.0, 0.5 + 0.5 * sin(clock * 13.0 + skyNoise2(middle / 160.0 + 2.0) * 18.85));
	glow += END_DISCHARGE * meet * flicker * 0.9;
	// the bolt: lightning branching through the cloud round its place, and the cloud lit from within there
	vec2 bolt = vec2(uCameraBlock.xz) + uEndBolt.xz;
	float fromBolt = length(p - bolt);
	if (uEndBolt.w > 0.0 && fromBolt < 160.0) {
		vec2 shape = (p - bolt) / 16.0 + uEndStorm.y * 37.0;
		float branches = max(endRidge(skyNoise2(shape), 22.0), endRidge(skyNoise2(shape * 2.1 + 3.3), 30.0) * 0.7);
		branches *= 1.0 - smoothstep(20.0, 150.0, fromBolt);
		glow += END_BOLT_LIGHT * uEndBolt.w * (branches * 2.2 + exp(-fromBolt / 55.0) * 0.9);
	}
	vec3 cloud = mix(END_STORM_CLOUD, END_STORM_UNDER, 0.3 * masses) * (0.8 + 0.4 * endAmbientHue());
	return vec4((cloud + glow) * thick, thick);
}

// The stroke of a bolt that reaches down out of the cloud: how bright it is along the line of sight, a jagged line from the
// storm's floor down a hundred and fifty blocks, as wide as a block or two, or a few thousandths of the view far off.
float endBoltStroke(vec3 eye, vec3 direction) {
	if (uEndBolt.w <= 0.0 || fract(uEndStorm.y * 7.0) > 0.35)
		return 0.0;
	vec3 bolt = vec3(uCameraBlock) + uEndBolt.xyz;
	// the nearest the line of sight comes to the upright line through the bolt, and at what height
	vec2 across = bolt.xz - eye.xz;
	float flat2 = dot(direction.xz, direction.xz);
	float t = flat2 > 1.0e-6 ? max(dot(across, direction.xz) / flat2, 0.0) : 0.0;
	float height = eye.y + direction.y * t;
	float top = END_STORM_LOW, bottom = END_STORM_LOW - 150.0;
	if (height > top || height < bottom)
		return 0.0;
	// jagged: the line wanders as it comes down, more lower down
	float down = (top - height) / 150.0;
	vec2 wander = (vec2(skyNoise2(vec2(height / 9.0, uEndStorm.y * 50.0)), skyNoise2(vec2(height / 9.0 + 7.0, uEndStorm.y * 50.0))) - 0.5) * (6.0 + 14.0 * down);
	float miss = length(eye.xz + direction.xz * t - bolt.xz - wander);
	float wide = max(1.2, t * 0.0025);
	return exp(-miss * miss / (wide * wide)) * (1.0 - down * 0.5) * uEndBolt.w;
}

// The storm in a direction from the eye, laid over the sky: rgb premultiplied, as the screen shows it; a how much it hides.
vec4 endStorm(vec3 direction) {
	vec3 eye = cameraWorld(vec3(0.0));
	vec4 storm = vec4(0.0);
	// the lower layer, then the upper behind it (or the other way, seen from above)
	for (int i = 0; i < 2; i++) {
		float height = i == 0 ? END_STORM_LOW + 15.0 : END_STORM_HIGH - 20.0;
		if (eye.y > END_STORM_HIGH)
			height = i == 0 ? END_STORM_HIGH - 20.0 : END_STORM_LOW + 15.0;
		float rise = height - eye.y;
		if (abs(direction.y) < 1.0e-3 || rise * direction.y <= 0.0)
			continue;
		float t = rise / direction.y;
		if (t > 6000.0)
			continue;
		vec4 layer = endStormLayer(eye.xz + direction.xz * t, t, float(i));
		storm.rgb += layer.rgb * (1.0 - storm.a);
		storm.a += layer.a * (1.0 - storm.a);
	}
	float stroke = endBoltStroke(eye, direction);
	storm.rgb += END_BOLT_LIGHT * stroke * 1.6;
	storm.a = max(storm.a, min(stroke, 1.0));
	return storm;
}
#endif

// The End's sky in a direction, as the screen shows it.
vec3 endSky(vec3 direction) {
	vec3 colour = endSkyBase(direction);
	float cloud = 0.0;
#ifdef END_STORM
	// (the storm over the main island laid over it: E4)
	vec4 storm = endStorm(direction);
	colour = colour * (1.0 - storm.a) + storm.rgb;
	cloud = storm.a;
#endif
#ifdef END_FLASHES
	// (the storm's cloud, and a little of the sky, lit by its flash, most towards it: E5; none with the game's Hide Lightning
	// Flashes on, uEndFlash.w being nought then, though the bolt is drawn in the cloud)
	colour += vec3(0.50, 0.56, 0.72) * uEndFlash.w * (0.08 + 0.55 * cloud) * (0.4 + 0.6 * max(dot(direction, uEndFlash.xyz), 0.0));
#endif
	return colour;
}
