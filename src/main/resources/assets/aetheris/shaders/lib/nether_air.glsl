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
//   reads as it does without the atmosphere (the owner, 2026-12-03: "Its very important the nether does not change the
//   lava pattern on top of for falling lava"), and it glows through the fog at its own brightness, never in silhouette
//   against the glowing air (lib/terrain_frame.glsl, applyFog). sky/air_over.frag's Nether variant keeps the half-size
//   picture off lava's pixels as well, and the falls' landmark glow lies round a fall, never over it.
// - The lamps' glow in the air is as it is under a sun, but for lava's, which is the heat volume's here.
// - Built with NETHER_SMOKE as well (N4): volcanic smoke where the air is hot, and the tall falls as landmarks, below.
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

#ifdef NETHER_SMOKE
// ---- N4. Smoke and lava-fall landmarks
//
// Volcanic smoke: plumes of noise that rise and drift where the heat volume says the air is hot, thick over lakes and at
// the foot of falls, dark grey-brown, lit orange from underneath by the same light as the haze. It darkens what is behind
// it as well as glowing: it is what makes the air feel choking. It rises from beside and above lava, not across its
// surface: where lava's light is at its strongest, at the surface itself, there is none, so a lake's top and a fall's face
// are seen clear (and a line that ends on lava has nothing laid over it at all).
// How thick the smoke is at the most, for each block; how much of the light that reaches it it sends on (its colour), and
// how strongly it is lit from below by lava's light, beside the haze's own.
const float NETHER_SMOKE_THICK = 0.06;
const vec3 NETHER_SMOKE_COLOUR = vec3(0.34, 0.27, 0.21);
const float NETHER_SMOKE_LIT = 0.7;
// How fast the plumes rise, in blocks a second, and how long the noise takes to repeat its rising (a whole number of times
// in the clock's 180 seconds, so nothing jumps when the clock starts again).
const float NETHER_SMOKE_RISE = 1.4, NETHER_SMOKE_TURN = 20.0;

// How thick the smoke is at a place in the world, given the heat volume there.
float netherSmokeAt(vec3 world, vec2 heat) {
	if (heat.y < 0.12)
		return 0.0;
	// (two layers of noise rising, each faded out as it starts again, half a turn apart: a plume that rises for ever)
	float phase = fract(uTime.x / NETHER_SMOKE_TURN);
	vec3 shape = world / vec3(5.0, 9.0, 5.0);
	float rise = NETHER_SMOKE_RISE * NETHER_SMOKE_TURN / 9.0;
	float one = skyNoise3(shape - vec3(0.0, phase * rise, 0.0)), other = skyNoise3(shape - vec3(0.0, fract(phase + 0.5) * rise, 0.0) + 17.3);
	float mixed = mix(one, other, abs(2.0 * phase - 1.0));
	// (none at lava's surface itself, where its light is strongest)
	float clear = 1.0 - smoothstep(0.62, 0.9, heat.x);
	return NETHER_SMOKE_THICK * smoothstep(0.42, 0.78, mixed) * smoothstep(0.12, 0.55, heat.y) * clear * uDepthScale.z;
}

// Falls as landmarks: each fall taller than eight blocks within the render distance (integration.NetherFalls lists the
// nearest sixteen, uNetherFalls: xyz the middle of its foot from the camera's block, w its height) is a column of light in
// the air, with its lit smoke rising over it as high again as half its height. Its glow is laid over everything, the fog
// included, after the fog has taken the fall itself: from far off a fall reads as a smeared orange pillar through the
// gloom, a thing to steer by. A fall hidden behind terrain shows nothing, nor does it over the fall's own face (lava).
const vec3 NETHER_FALL_GLOW = vec3(1.0, 0.42, 0.10);
const float NETHER_FALL_STRENGTH = 0.55;

vec4 netherFalls(vec3 direction, float ends) {
	int count = int(uNether.w + 0.5);
	float glow = 0.0;
	vec2 across = direction.xz;
	float acrossSquared = max(dot(across, across), 1.0e-6);
	for (int i = 0; i < count && i < 16; i++) {
		vec4 fall = uNetherFalls[i];
		vec3 foot = fall.xyz - uCameraFraction.xyz;
		// the nearest the line comes to the fall's column, seen from above; not past what the line ends on
		float t = clamp(dot(across, foot.xz) / acrossSquared, 0.0, ends);
		vec3 at = direction * t;
		float height = at.y - foot.y, top = fall.w * 1.5;
		float off = length(at.xz - foot.xz), up = max(-height, 0.0) + max(height - top, 0.0);
		// a few blocks wide near by, smeared wider far off; fading towards the top of the smoke over it
		float wide = 2.5 + t / 60.0;
		float fades = 1.0 - smoothstep(fall.w, top, height);
		glow += exp(-(off * off + up * up) / (2.0 * wide * wide)) * mix(0.35, 1.0, fades);
	}
	float amount = 1.0 - exp(-glow * NETHER_FALL_STRENGTH * uDepthScale.z);
	return vec4(pow(NETHER_FALL_GLOW, vec3(1.0 / 2.2)), amount);
}
#endif

#ifdef NETHER_LAYERED
// ---- The layered atmosphere (NetherAtmosphere.LAYERED; the owner's brief of 2026-12-04: not a uniform orange fog, but
// air that feels hostile: dark, heavy and lit only round the lava)
//
// - The ash is a thin charcoal and deep maroon, darker and greyer with distance into the far purple-black, so the air is
//   not warm where no lava lights it.
// - Lava's light in the air is gathered close round the lava (the heat volume's light raised to NETHER_POOL): bright pools
//   of white-gold, orange and crimson air over lava, falling away fast, and the caverns between left dark.
// - Smoke lies in layers: under the Nether's roof in dark drifting masses, and in a band over lava seas, both lit from
//   below by whatever lava light reaches them; the rising plumes (N4) as before.
// - Lava is no longer kept out of the air: near the eye nothing lies over it, from NETHER_LAVA_CLEAR blocks the air comes
//   over it, in full by NETHER_LAVA_UNDER, never hiding more than NETHER_LAVA_AIR_MOST of it, so far lava darkens into
//   the air but keeps a faint glow (the owner: "Dark with distance but lava should still glow faint through the fog").
//   Lava's own surface and colours are as they are.
const float NETHER_LAYERED_ASH = 0.007;
const vec3 NETHER_ASH_CHARCOAL = vec3(0.0060, 0.0034, 0.0036);
const float NETHER_POOL = 2.5, NETHER_POOL_GLOW = 2.6;
const float NETHER_CEILING_FROM = 92.0, NETHER_CEILING_FULL = 114.0, NETHER_CEILING_THICK = 0.030;
const float NETHER_SEA_LEVEL = 31.0, NETHER_SEA_SMOKE_LOW = 9.0, NETHER_SEA_SMOKE_HIGH = 26.0, NETHER_SEA_SMOKE_THICK = 0.025;
const vec3 NETHER_CHARCOAL_SMOKE = vec3(0.16, 0.13, 0.12);
const float NETHER_LAVA_CLEAR = 16.0, NETHER_LAVA_UNDER = 48.0, NETHER_LAVA_AIR_MOST = 0.6;
#endif

vec4 dimensionAir(AirLine line) {
	bool onLava = !line.sky && texelFetch(uTerrainLight, line.frame, 0).z > 0.998 && texelFetch(uTerrainDepth, line.frame, 0).r < 1.0;
#ifdef NETHER_LAYERED
	// (over lava, nothing near the eye; farther, the air comes over it: see above)
	float overLava = onLava ? smoothstep(NETHER_LAVA_CLEAR, NETHER_LAVA_UNDER, line.away) : 1.0;
	if (overLava <= 0.0)
		return vec4(0.0);
#else
	// (a line that ends on lava has nothing laid over it: the G-buffer's mark, as the heat shimmer knows lava)
	if (onLava)
		return vec4(0.0);
#endif
	float strength = uDepthScale.z;
	float far = min(line.away, NETHER_REACH);
	// the far colour, as light (the fog's colour as the screen shows it, its curve undone near enough for dim colours)
	vec3 farLight = pow(uFogColor.rgb, vec3(2.2));
	// the ash's own colour near by, tinted by the far colour's hue (each biome tints the ash: decision 1)
	vec3 farHue = farLight / max(dot(farLight, vec3(0.299, 0.587, 0.114)), 1.0e-4);
	vec3 ashNear = mix(NETHER_ASH_NEAR, NETHER_ASH_NEAR * farHue * 0.45, 0.35);
#ifdef NETHER_LAYERED
	ashNear = mix(NETHER_ASH_CHARCOAL, NETHER_ASH_CHARCOAL * farHue * 0.45, 0.35);
#endif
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
#ifdef NETHER_LAYERED
		float density = NETHER_LAYERED_ASH * strength * netherAshAt(point, line.eye) * (1.0 + 3.0 * heat.y);
#else
		float density = NETHER_ASH * strength * netherAshAt(point, line.eye) * (1.0 + NETHER_HOT_AIR * heat.y);
#endif
		// the light, patchy and uneven: the haze it is caught in broken up by finer noise, drifting round a circle that
		// comes back to where it began as the clock starts again (noise does not repeat)
		vec3 world = cameraWorld(point);
		float patches = skyNoise3((world + vec3(5.0 * sin(turn * 2.0), 0.0, 5.0 * cos(turn * 2.0))) / 6.5);
#ifdef NETHER_LAYERED
		vec3 lit = netherLavaHue(heat.x) * pow(max(heat.x, 0.0), NETHER_POOL) * NETHER_POOL_GLOW * forwards * (0.25 + 1.5 * patches * patches);
		vec3 ash = mix(ashNear, farLight, smoothstep(12.0, 90.0, along));
#else
		vec3 lit = netherLavaHue(heat.x) * heat.x * NETHER_GLOW * forwards * (0.25 + 1.5 * patches * patches);
		vec3 ash = mix(ashNear, farLight, smoothstep(16.0, 110.0, along));
#endif
		vec3 scattered = density * (lit + ash);
#ifdef NETHER_LAYERED
		// smoke in layers: under the roof, and in a band over lava seas, in slow masses, lit from below (see above)
		float height = line.eye + point.y;
		float masses = skyNoise3(world / vec3(18.0, 7.0, 18.0) + vec3(uHazeDrift.x, 0.0, uHazeDrift.y) * 0.3);
		float ceiling = NETHER_CEILING_THICK * smoothstep(NETHER_CEILING_FROM, NETHER_CEILING_FULL, height) * smoothstep(0.35, 0.7, masses);
		float aboveSea = height - NETHER_SEA_LEVEL;
		float seaLayer = NETHER_SEA_SMOKE_THICK * smoothstep(NETHER_SEA_SMOKE_LOW, NETHER_SEA_SMOKE_LOW + 6.0, aboveSea)
			* (1.0 - smoothstep(NETHER_SEA_SMOKE_HIGH - 6.0, NETHER_SEA_SMOKE_HIGH, aboveSea)) * smoothstep(0.08, 0.3, heat.x) * smoothstep(0.4, 0.75, masses);
		float layers = (ceiling + seaLayer) * strength;
		density += layers;
		scattered += layers * NETHER_CHARCOAL_SMOKE * (lit * 1.2 + ash);
#endif
#ifdef NETHER_SMOKE
		// volcanic smoke, where the air is hot: it darkens what is behind it more than it glows (netherSmokeAt, N4)
		float smoke = netherSmokeAt(world, heat);
		density += smoke;
		scattered += smoke * NETHER_SMOKE_COLOUR * (lit * NETHER_SMOKE_LIT + ash);
#endif
		gathered += through * stretch * scattered;
		through *= exp(-density * stretch);
	}
	float haze = 1.0 - through;
	vec3 hazeColour = haze > 1.0e-4 ? gathered / haze : vec3(0.0);
	// as the screen shows it, fitted as everything else is (the exposure, then the gamma)
	hazeColour = pow(1.0 - exp(-hazeColour * uTime.z), vec3(1.0 / 2.2));
	// the lamps' glow in the same air, over the haze, as the walk under a sun lays it (lava's left out: it is the heat
	// volume's here)
	vec4 lamps = lampGlow(line.direction, far, line.eye, false, line.grain);
#ifdef NETHER_SMOKE
	// and over all of it, the falls seen as landmarks through the gloom (netherFalls, N4)
	vec4 falls = netherFalls(line.direction, line.sky ? 1.0e6 : line.away);
	lamps = vec4(falls.rgb * falls.a + lamps.rgb * lamps.a * (1.0 - falls.a), 1.0 - (1.0 - falls.a) * (1.0 - lamps.a));
	lamps.rgb /= max(lamps.a, 1.0e-4);
#endif
	float amount = 1.0 - (1.0 - haze) * (1.0 - lamps.a);
	if (amount <= 0.0)
		return vec4(0.0);
	vec3 airColour = (lamps.rgb * lamps.a + hazeColour * haze * (1.0 - lamps.a)) / amount;
#ifdef NETHER_LAYERED
	// (over lava, eased in with distance and never hiding all of it: its colour as it is, only less of it laid on)
	if (onLava)
		amount = min(amount * overLava, NETHER_LAVA_AIR_MOST);
#endif
	return vec4(airColour, amount);
}
