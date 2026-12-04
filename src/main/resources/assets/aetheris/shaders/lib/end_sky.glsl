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

// The End's sky in a direction, as the screen shows it.
vec3 endSky(vec3 direction) {
	return endSkyBase(direction);
}
