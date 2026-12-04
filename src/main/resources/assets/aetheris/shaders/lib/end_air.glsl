// The End's air (work list O6, E2; docs/analysis/2026-12-03-end-atmosphere-plan.md): sky/volumetric.frag built with
// AIR_WITHOUT_SUN and END_AIR, drawn in the End while its atmosphere is on, in the place of the light in the air under a sun
// (lib/air_without_sun.glsl, the groundwork the Nether's N3 laid). Not ordinary air:
//
// - Distance made greater: the haze gathers much faster with distance than the Overworld's (its thickness grows along the
//   line), so far pillars and islands read as farther off, and so larger.
// - Colour by distance: near, a dark violet-grey; then lavender; then cyan haze, and white-blue scattering far off. Violet
//   only near (and in the storm, E4), so the dimension is not all purple.
// - Ancient dust: the thickness broken up by slow drifts and fine grain, so the air is never even.
// - The haze's brighter side turns slowly about the sky, once round in the clock's 180 seconds, so the light seems to come
//   from somewhere, but never from anywhere that can be named.
// - The void below: looking down past the islands the haze thickens and deepens to black, with a faint cyan depth far down.
// - Over the sky it thins with height, so the sky (E3) is seen overhead and the air fades into its glow at the horizon.
// - The lamps' glow in the air is as it is under a sun.
// Its colours are given as the screen shows them and taken to light by the curve undone (the exposure and the gamma), so the
// air keeps its look whatever the exposure. Needs lib/air_without_sun.glsl, lib/sky.glsl (skyNoise3), lib/end.glsl and
// sky/volumetric.frag's lampGlow.

// How far the walk goes, in blocks, and in how many steps at most.
const float END_REACH = 320.0;
const int END_STEPS = 12;
// How thick the haze is for each block of air near the eye at the islands' height, and over how many blocks of distance
// it gathers as much again: at 64 blocks about a fifth of the picture is haze, at 150 a little over half, at 300 nearly all.
const float END_HAZE = 0.0025, END_GATHER = 60.0;
// The islands' height, above which the haze thins (by half every END_THIN blocks), and below which, over the void, it
// thickens.
const float END_ISLANDS = 72.0, END_THIN = 55.0;
// The haze's colours by distance, as the screen shows them: near, a dark violet-grey; lavender; cyan haze; and white-blue
// scattering far off. And the void's, far below.
const vec3 END_AIR_NEAR = vec3(0.105, 0.092, 0.135), END_AIR_LAVENDER = vec3(0.30, 0.27, 0.42), END_AIR_CYAN = vec3(0.30, 0.52, 0.62),
	END_AIR_FAR = vec3(0.62, 0.74, 0.92), END_AIR_VOID = vec3(0.004, 0.022, 0.030);

// The way the haze's brighter side lies, turning about the sky once round in the clock's 180 seconds, a little above the
// horizon.
vec3 endGlowWay() {
	float turn = uTime.x * (6.2831853 / END_CLOCK);
	return normalize(vec3(cos(turn), 0.35 + 0.15 * sin(2.0 * turn), sin(turn)));
}

// How much haze there is at a point of the air, 1 for the ordinary amount: thinner with height above the islands, thicker
// over the void below them, and in slow drifts of ancient dust that move round the same wide circle as the Overworld's haze
// (uHazeDrift).
float endHazeAt(vec3 point, float eye) {
	float height = eye + point.y;
	float thin = exp2(-max(height - END_ISLANDS, 0.0) / END_THIN);
	float void_ = 1.0 + 2.5 * smoothstep(40.0, -60.0, height);
	vec3 world = cameraWorld(point);
	float drifts = skyNoise3(vec3(world.x + 11.0 * uHazeDrift.x, world.y * 1.8, world.z + 11.0 * uHazeDrift.y) / 41.0);
#ifdef END_FIGHT
	// (during the dragon fight, E7, the drifts round the island turned into a slow vortex about its centre: the same noise
	// read turned twice round in the clock's 180 seconds, faster nearer the middle, eased in with the fight)
	float swirl = uEnd.z * (1.0 - smoothstep(150.0, 320.0, length(world.xz)));
	if (swirl > 0.0) {
		float angle = uTime.x * (6.2831853 / END_CLOCK) * 2.0 + 30.0 / (length(world.xz) + 40.0);
		vec2 turned = mat2(cos(angle), sin(angle), -sin(angle), cos(angle)) * world.xz;
		drifts = mix(drifts, skyNoise3(vec3(turned.x, world.y * 1.8, turned.y) / 33.0), swirl);
	}
#endif
	// (the fine grain drifting round a small circle, twice in the clock's 180 seconds: noise does not repeat, and a drift in
	// a straight line would jump when the clock starts again)
	float turn = uTime.x * (6.2831853 / END_CLOCK) * 2.0;
	float grain = skyNoise3((world + vec3(4.0 * sin(turn), 0.0, 4.0 * cos(turn))) / 7.0);
	return thin * void_ * (0.40 + 1.5 * drifts * drifts) * (0.8 + 0.4 * grain);
}

// The haze's colour at a distance along the line, as the screen shows it: violet-grey, lavender, cyan, white-blue; and
// deepening to the void's below the islands.
vec3 endHazeColour(float along, float height) {
	vec3 colour = mix(END_AIR_NEAR * endAmbientHue(), END_AIR_LAVENDER, smoothstep(12.0, 70.0, along));
	colour = mix(colour, END_AIR_CYAN, smoothstep(60.0, 170.0, along));
	colour = mix(colour, END_AIR_FAR, smoothstep(150.0, 300.0, along));
	return mix(colour, END_AIR_VOID, smoothstep(30.0, -80.0, height));
}

#ifdef END_FIGHT
// The charged fog's layers during the dragon fight (E7): their heights, how thick at their middle (as many times the
// ordinary haze), their colours as the screen shows them, and how much brighter a flash makes them.
const vec3 END_CHARGED_HEIGHTS = vec3(70.0, 92.0, 124.0);
const float END_CHARGED_THICK = 7.0, END_CHARGED_FLASH = 4.0;
const vec3 END_CHARGED_CYAN = vec3(0.20, 0.62, 0.70), END_CHARGED_MAGENTA = vec3(0.62, 0.20, 0.60);

// The charged fog at a point of the air: rgb its colour, a how thick it is there (as many times the ordinary haze). Thin
// layers a few blocks deep, round the island alone, broken up and rippling slowly.
vec4 endChargedFog(vec3 point, float height) {
	vec3 world = cameraWorld(point);
	float round_ = 1.0 - smoothstep(140.0, 260.0, length(world.xz));
	if (round_ <= 0.0)
		return vec4(0.0);
	float turn = uTime.x * (6.2831853 / END_CLOCK) * 3.0;
	float ripple = 3.0 * (skyNoise3(world / 23.0 + vec3(cos(turn), 0.0, sin(turn)) * 0.8) - 0.5);
	vec3 off = (vec3(height) + ripple - END_CHARGED_HEIGHTS) / vec3(3.5, 4.5, 6.0);
	vec3 layers = exp(-off * off);
	float broken = smoothstep(0.25, 0.75, skyNoise3(world / 17.0 + 3.0));
	float thick = (layers.x + layers.y + layers.z) * broken * round_ * END_CHARGED_THICK;
	vec3 colour = (END_CHARGED_CYAN * (layers.x + layers.z) + END_CHARGED_MAGENTA * layers.y) / max(layers.x + layers.y + layers.z, 1.0e-4);
	return vec4(colour, thick);
}
#endif
#ifdef END_FLASHES
// How much more brightly the haze takes the flash's light than a surface does (lib/end.glsl's END_FLASH_LIGHT): the air
// lights up, and the pillars stand dark against it.
const float END_FLASH_AIR = 2.2;
#endif
#ifdef END_STORM
// The air's colour under the storm, as the screen shows it: violet, lit from above.
const vec3 END_AIR_STORM = vec3(0.30, 0.15, 0.40);

// How far a point of the air is under the storm (E4), 0 to 1: high up towards its floor (EndStorm.LOW), over the island,
// fading out as the storm calms with distance from the centre.
float endUnderStorm(vec3 point, float height) {
	float out_ = length(cameraWorldXZ(point));
	return smoothstep(130.0, 250.0, height) * (1.0 - smoothstep(260.0, 900.0, out_));
}
#endif

vec4 dimensionAir(AirLine line) {
	// (a line that ends on lava has nothing laid over it, near or far: the owner's rule for lava, lib/end.glsl's endLavaMark)
	if (!line.sky && endLavaMark(texelFetch(uTerrainLight, line.frame, 0).z) && texelFetch(uTerrainDepth, line.frame, 0).r < 1.0)
		return vec4(0.0);
	float strength = uDepthScale.z;
	float far = min(line.away, END_REACH);
	// the brighter side of the haze
	float bright = 0.75 + 0.7 * pow(max(dot(line.direction, endGlowWay()), 0.0), 3.0);
	int steps = clamp(int(ceil(float(END_STEPS) * pow(far / END_REACH, 1.0 / 3.0))), 4, END_STEPS);
#ifdef END_FLASHES
	// (the flash's strength in the air, scattered a little more strongly looking towards it; and the line's way in each of
	// the sun's maps, for whether its light reaches a point: sky/volumetric.frag's reaches)
	float flash = uEndFlash.w * END_FLASH_AIR * (0.7 + 0.6 * pow(max(dot(line.direction, uEndFlash.xyz), 0.0), 2.0));
	vec4 nearWay = uShadowViewProjection[0] * vec4(line.direction, 0.0), wideWay = uShadowViewProjection[1] * vec4(line.direction, 0.0);
#endif
	vec3 gathered = vec3(0.0);
	float through = 1.0, before = 0.0;
	for (int i = 0; i < steps; i++) {
		float share = (float(i) + line.grain) / float(steps), next = (float(i) + 1.0) / float(steps);
		// (squared: the steps crowd near the eye, where the air changes fastest as the eye moves)
		float along = far * share * share, until = far * next * next;
		float stretch = until - before;
		before = until;
		vec3 point = line.direction * along;
		float height = line.eye + point.y;
		// thicker the farther along the line: distance made greater
		float density = END_HAZE * strength * (1.0 + along / END_GATHER) * endHazeAt(point, line.eye);
		vec3 colour = endHazeColour(along, height);
#ifdef END_STORM
		// under the storm (E4), the air thickens again towards its floor and turns violet: the one other place violet is
		float under = endUnderStorm(point, height);
		density *= 1.0 + 3.0 * under;
		colour = mix(colour, END_AIR_STORM, under);
#endif
		vec3 scattered = density * endLightOf(colour) * bright;
#ifdef END_FIGHT
		// during the dragon fight (E7): layers of charged fog at a few heights round the island, cyan and magenta, glowing a
		// little of themselves and brightening with each flash
		if (uEnd.z > 0.0) {
			vec4 charged = endChargedFog(point, height);
			float thick = END_HAZE * strength * charged.a * uEnd.z;
			density += thick;
			scattered += thick * endLightOf(charged.rgb) * (1.0 + END_CHARGED_FLASH * uEndFlash.w);
		}
#endif
#ifdef END_FLASHES
		// the storm's flash in the air (E5): the haze lit bright for a moment, so what stands in it is a dark shape against it;
		// where the flash's light is the sun's, as far as the sun's maps say it reaches this point of the air
		if (flash > 0.0) {
			float reach = uShadow.z > 0.5 ? reaches(point, along, nearWay, wideWay) : 1.0;
			scattered += density * END_FLASH_LIGHT * flash * reach;
		}
#endif
		gathered += through * stretch * scattered;
		through *= exp(-density * stretch);
	}
	float haze = 1.0 - through;
	vec3 hazeColour = haze > 1.0e-4 ? gathered / haze : vec3(0.0);
	// as the screen shows it, fitted as everything else is (the exposure, then the gamma)
	hazeColour = pow(1.0 - exp(-hazeColour * uTime.z), vec3(1.0 / 2.2));
	// the lamps' glow in the same air, over the haze, as the walk under a sun lays it
	vec4 lamps = lampGlow(line.direction, far, line.eye, false, line.grain);
	float amount = 1.0 - (1.0 - haze) * (1.0 - lamps.a);
	if (amount <= 0.0)
		return vec4(0.0);
	return vec4((lamps.rgb * lamps.a + hazeColour * haze * (1.0 - lamps.a)) / amount, amount);
}
