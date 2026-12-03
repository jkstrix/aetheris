// The Nether's air (work list O4, N3; docs/analysis/2026-12-03-nether-atmosphere-plan.md): sky/volumetric.frag built with
// AIR_WITHOUT_SUN and NETHER_AIR, drawn in the Nether while its atmosphere is on, in the place of the light in the air
// under a sun (lib/air_without_sun.glsl). No uniform fog: layers in the air that act on each other.
//
// - Ash haze, everywhere: thicker low down, lying in slow drifts tens of blocks across, never even. Its colour goes with
//   distance, from burnt orange and crimson in the middle distance to the far colour, dark maroon to purple-black, which is
//   the game's fog's colour as the Nether's atmosphere makes it (integration.GameFog: each biome tints the far colour and
//   the ash, decision 1), so the haze leads into the game's fog, whose reach is kept (decision 3).
// - Lava-lit scattering: at each step, the lava light the heat volume says reaches that air (lib/nether.glsl,
//   netherHeat), times the haze there, broken up by noise so the light is patchy, dirty and uneven, sent towards the eye a
//   little more strongly forwards of its way up from the lava (lampScatter's rule). Its colour is lava's in the brief's
//   colours in every biome (decision 1): white-gold where it is strong, orange, then crimson as it weakens with distance.
//   With no sun there are no clean shafts: only light leaking unevenly through the gaps.
// - Hot air is thicker: over a lake the heated air glows from below, thickest overhead and towards the far shore.
// - Lava itself: nothing is laid over a line of sight that ends on lava (the G-buffer's mark), near or far: its pattern
//   reads as it does without the atmosphere, and it fades only as far as the game's fog fades it (the owner, 2026-12-03:
//   "Its very important the nether does not change the lava pattern on top of for falling lava"). sky/air_over.frag's
//   Nether variant keeps the half-size picture off lava's pixels as well.
// - The lamps' glow in the air is as it is under a sun, but for lava's, which is the heat volume's here.
// Needs lib/air_without_sun.glsl, lib/sky.glsl (skyNoise3) and sky/volumetric.frag's lampGlow and lampScatter.

// How far the walk goes, in blocks, and in how many steps at most.
const float NETHER_REACH = 160.0;
const int NETHER_STEPS = 14;
// How thick the ash haze is, for each block of air, where there is the ordinary amount of it.
const float NETHER_ASH = 0.010;
// How much thicker hot air is, at the hottest.
const float NETHER_HOT_AIR = 2.0;
// How brightly the haze glows with lava's light at full strength, as light.
const float NETHER_GLOW = 1.6;
// Lava's light as it leaves the lava: white-gold, the brief's colour near lava. As it weakens, its green goes faster than
// its red and its blue faster still (the powers below), so it is orange, then crimson, then a dull red.
const vec3 NETHER_LAVA_LIGHT = vec3(1.0, 0.66, 0.34), NETHER_LAVA_FADES = vec3(0.7, 1.5, 2.8);
// The ash's own light from all round, as light: burnt orange to crimson in the middle distance. Far off it is the far
// colour (the game's fog's, made the Nether's).
const vec3 NETHER_ASH_NEAR = vec3(0.022, 0.006, 0.003);

// How much ash there is at a point of the air, 1 for the ordinary amount: more low down (the lava sea lies at 31), in slow
// drifts that move a block every few seconds round the same wide circle as the Overworld's haze (uHazeDrift).
float netherAshAt(vec3 point, float eye) {
	float height = eye + point.y;
	float low = 1.0 + 1.3 * exp2(-max(height - 31.0, 0.0) / 22.0);
	vec3 world = cameraWorld(point);
	float drifts = skyNoise3(vec3(world.x + 9.0 * uHazeDrift.x, world.y * 1.6, world.z + 9.0 * uHazeDrift.y) / 29.0);
	return low * (0.35 + 2.6 * drifts * drifts);
}

// Lava's light at a strength of 0 to 1, in its colour by how far it has come (the weaker, the redder).
vec3 netherLavaHue(float light) {
	return NETHER_LAVA_LIGHT * pow(vec3(max(light, 0.0)), NETHER_LAVA_FADES);
}

vec4 dimensionAir(AirLine line) {
	// (a line that ends on lava has nothing laid over it: the G-buffer's mark, as the heat shimmer knows lava)
	if (!line.sky && texelFetch(uTerrainLight, line.frame, 0).z > 0.998 && texelFetch(uTerrainDepth, line.frame, 0).r < 1.0)
		return vec4(0.0);
	float strength = uDepthScale.z;
	float far = min(line.away, NETHER_REACH);
	// the far colour, as light (the fog's colour as the screen shows it, its curve undone near enough for dim colours)
	vec3 farLight = pow(uFogColor.rgb, vec3(2.2));
	// the ash's own colour near by, tinted by the far colour's hue (each biome tints the ash: decision 1)
	vec3 farHue = farLight / max(dot(farLight, vec3(0.299, 0.587, 0.114)), 1.0e-4);
	vec3 ashNear = mix(NETHER_ASH_NEAR, NETHER_ASH_NEAR * farHue * 0.45, 0.35);
	// (scattered a little more strongly forwards of its way up from the lava below)
	float forwards = lampScatter(-line.direction.y);
	int steps = clamp(int(ceil(float(NETHER_STEPS) * pow(far / NETHER_REACH, 1.0 / 3.0))), 4, NETHER_STEPS);
	vec3 gathered = vec3(0.0);
	float through = 1.0, before = 0.0;
	float turn = 6.2831853 * uTime.x / 180.0;
	for (int i = 0; i < steps; i++) {
		float share = (float(i) + line.grain) / float(steps), next = (float(i) + 1.0) / float(steps);
		// (squared: the steps crowd near the eye, where the air changes fastest as the eye moves)
		float along = far * share * share, until = far * next * next;
		float stretch = until - before;
		before = until;
		vec3 point = line.direction * along;
		vec2 heat = vec2(0.0);
#ifdef NETHER_HEAT
		heat = netherHeat(point);
#endif
		float density = NETHER_ASH * strength * netherAshAt(point, line.eye) * (1.0 + NETHER_HOT_AIR * heat.y);
		// the light, patchy and uneven: the haze it is caught in broken up by finer noise, drifting round a circle that
		// comes back to where it began as the clock starts again (noise does not repeat)
		vec3 world = cameraWorld(point);
		float patches = skyNoise3((world + vec3(5.0 * sin(turn * 2.0), 0.0, 5.0 * cos(turn * 2.0))) / 6.5);
		vec3 lit = netherLavaHue(heat.x) * heat.x * NETHER_GLOW * forwards * (0.25 + 1.5 * patches * patches);
		vec3 ash = mix(ashNear, farLight, smoothstep(16.0, 110.0, along));
		gathered += through * density * stretch * (lit + ash);
		through *= exp(-density * stretch);
	}
	float haze = 1.0 - through;
	vec3 hazeColour = haze > 1.0e-4 ? gathered / haze : vec3(0.0);
	// as the screen shows it, fitted as everything else is (the exposure, then the gamma)
	hazeColour = pow(1.0 - exp(-hazeColour * uTime.z), vec3(1.0 / 2.2));
	// the lamps' glow in the same air, over the haze, as the walk under a sun lays it (lava's left out: it is the heat
	// volume's here)
	vec4 lamps = lampGlow(line.direction, far, line.eye, false, line.grain);
	float amount = 1.0 - (1.0 - haze) * (1.0 - lamps.a);
	if (amount <= 0.0)
		return vec4(0.0);
	return vec4((lamps.rgb * lamps.a + hazeColour * haze * (1.0 - lamps.a)) / amount, amount);
}
