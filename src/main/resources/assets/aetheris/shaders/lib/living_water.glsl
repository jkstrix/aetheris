// Living water (integration.terrain.LivingWater): what moves water by its flow, laid over the water as it was, never in its
// place. Built only with LIVING_WATER; needs lib/terrain_frame.glsl and lib/water.glsl first. The owner, 2026-12-06: "The
// water should immediately be recognisable as the existing renderer, but feel significantly more alive", each part a
// switch of its own. With every switch off the mesher writes none of what is read here, and the water is as it was.
//
// What the mesher gives each water corner (ShoreDistance, WaterFlow): the way its water flows and how fast, the four water
// blocks round the corner taken together (so the flow turns smoothly from block to block, as connected water does); and
// each water face, which of the switches are on and how much energy each of its corners has (where flows turn, meet,
// split on something, or run down towards a fall).

// The switches, as the face's record carries them (LivingWater's bits), and whether the face is falling water's.
const uint LIVING_FLOW = 1u, LIVING_TURBULENCE = 2u, LIVING_FALLS = 4u, LIVING_REFRACTION = 8u, LIVING_HIGHLIGHTS = 16u, LIVING_FALLING = 32u,
	LIVING_IMPACTS = 64u, LIVING_FOAM = 128u;

// Moving a pattern with the flow without stretching it: two copies of it, each carried along for one cycle and then put
// back, half a cycle apart, the one being put back always unseen (the usual way of a flow map). Seconds a cycle: 180
// divides by it, so the clock's turning over is not seen either.
const float LIVING_CYCLE = 1.5;
// how far water at full speed carries its pattern, in blocks a second
const float LIVING_SPEED = 1.7;
// and a waterfall, faster than anything level
const float LIVING_FALL_SPEED = 6.0;

// The two copies at this moment: how many seconds each has been carried, and how much of the second is seen.
void livingPhases(float time, out float first, out float second, out float blend) {
	float turn = time / LIVING_CYCLE;
	first = fract(turn) * LIVING_CYCLE;
	second = fract(turn + 0.5) * LIVING_CYCLE;
	blend = abs(1.0 - 2.0 * fract(turn));
}

// How the value noise rises at a point, east and south (lib/water.glsl's waterNoise).
vec2 livingNoiseSlope(vec2 point) {
	const float STEP = 0.3;
	float here = waterNoise(point);
	return vec2(waterNoise(point + vec2(STEP, 0.0)) - here, waterNoise(point + vec2(0.0, STEP)) - here) / STEP;
}

// What the flow does to how a level water surface leans, on top of what it did before: the slope added, east and south.
//   flow: the way the water goes and how fast (length 0 to 1)
//   energy: how stirred it is at this point, 0 to 1 (only with turbulence on)
//   still: whether the surface is still water's top, which has its ripples and swell already (lib/water.glsl)
//   wind: the wind's roughness here (waterWind), by which still water's ripples are already multiplied
// Three layers: the small ripples carried along with the water, so that they travel with it; longer ripples drawn out
// down the flow, which show which way and how fast it goes; and, where it is stirred, small turning eddies.
vec2 livingLean(vec2 place, vec2 flow, float energy, float time, float away, bool still, float wind) {
	float speed = length(flow);
	float first, second, blend;
	livingPhases(time, first, second, blend);
	// (the second copy a little aside of the first, so the two do not beat together; not at all where the water stands
	// still, which is then exactly as it was)
	vec2 carried0 = place - flow * (first * LIVING_SPEED), carried1 = place - flow * (second * LIVING_SPEED) + vec2(37.0, 11.0) * min(speed * 10.0, 1.0);
	float near = 1.0 - smoothstep(24.0, 96.0, away);
	float middling = 1.0 - smoothstep(40.0, 160.0, away);
	vec2 slope = vec2(0.0);

	// the small ripples, carried with the water: on still water in place of its own (which stay where they are), so slow
	// water is as it was; on flowing water, which had none, livelier the faster it goes
	vec2 ripples = mix(waterRipples(carried0, time), waterRipples(carried1, time), blend);
	if (still)
		slope += (ripples - waterRipples(place, time)) * wind * near;
	else
		slope += ripples * (0.7 + 0.9 * speed) * near;

	// the long ripples, drawn out down the flow: stretched along it and close-set across it, so moving water shows grain
	if (speed > 0.02) {
		vec2 along = flow / speed, across = vec2(-along.y, along.x);
		const vec2 STRETCH = vec2(0.7, 2.4);
		vec2 q0 = vec2(dot(carried0, along), dot(carried0, across)) * STRETCH;
		vec2 q1 = vec2(dot(carried1, along), dot(carried1, across)) * STRETCH;
		vec2 lean = mix(livingNoiseSlope(q0), livingNoiseSlope(q1), blend) * STRETCH;
		slope += (along * lean.x + across * lean.y) * 0.018 * speed * middling;
	}

	// eddies: the turn of a slowly changing pattern (curl noise), which swirls without spreading or gathering, where the
	// water is stirred
	if (energy > 0.01) {
		vec2 e0 = carried0 * 1.3 + vec2(0.0, time * 0.21), e1 = carried1 * 1.3 + vec2(0.0, time * 0.21);
		vec2 turn = mix(livingNoiseSlope(e0), livingNoiseSlope(e1), blend);
		vec2 finer = mix(livingNoiseSlope(e0 * 2.3 + 5.0), livingNoiseSlope(e1 * 2.3 + 5.0), blend);
		turn += 0.5 * finer;
		slope += vec2(turn.y, -turn.x) * 0.045 * energy * near;
	}
	return slope;
}

// How the flow breaks up the shine of level water: a pattern carried with it, by which fast or stirred water is in patches
// smoother and rougher than before (so its highlights glitter and break), still water left as it was. Returns what its
// roughness is multiplied by.
float livingSheen(vec2 place, vec2 flow, float energy, float time) {
	float busy = clamp(length(flow) * 0.8 + energy * 0.6, 0.0, 1.0);
	if (busy < 0.01)
		return 1.0;
	float first, second, blend;
	livingPhases(time, first, second, blend);
	float n = mix(waterNoise((place - flow * (first * LIVING_SPEED)) * 2.2), waterNoise((place - flow * (second * LIVING_SPEED)) * 2.2 + 19.0), blend);
	return mix(1.0, 0.45 + 1.1 * n, busy);
}

// A waterfall's face: water sheeting down it, faster than anything level, in close vertical streaks. Returns the face's
// normal leant by them, and in streak how much air there is in the water here (0 to 1), for its roughness and colour.
vec3 livingFall(vec3 faceNormal, vec3 position, float time, out float streak) {
	vec3 across = normalize(cross(vec3(0.0, 1.0, 0.0), faceNormal));
	float height = float(uCameraBlock.y & 1023) + uCameraFraction.y + position.y;
	float side = dot(waterPlace(position), across.xz);
	float first, second, blend;
	livingPhases(time, first, second, blend);
	const vec2 STRETCH = vec2(3.2, 0.42);
	vec2 q0 = vec2(side, height + first * LIVING_FALL_SPEED) * STRETCH;
	vec2 q1 = vec2(side + 7.0, height + second * LIVING_FALL_SPEED) * STRETCH;
	vec2 lean = mix(livingNoiseSlope(q0), livingNoiseSlope(q1), blend) * STRETCH;
	streak = mix(waterNoise(q0 * vec2(1.0, 0.6)), waterNoise(q1 * vec2(1.0, 0.6) + 3.0), blend);
	return normalize(faceNormal - across * lean.x * 0.035 - vec3(0.0, 1.0, 0.0) * lean.y * 0.05);
}

// How thick a fall's sheet is, as the blocks of water the line of sight goes through, by how much water feeds it (0 to
// 1: integration.terrain.WaterFlow, feed): a trickle off a single source is a thin clear film, a river going over a
// cliff a heavy sheet that little is seen through (coloured as the shallows are, not as deep water: terrain/forward.frag). (Before, it was the way to whatever was behind the fall: a fall down
// a cliff was thin glass whatever fed it, and one standing free against the sky was as dark as deep water.) The owner,
// 2026-12-06: "They should be influenced by the amount of water behind them".
float livingSheet(float feed) {
	return mix(0.7, 12.0, feed * feed * (3.0 - 2.0 * feed));
}

// How much paler a fall's most broken water is, by how much feeds it: a heavy fall holds more air.
float livingAired(float feed) {
	return mix(0.12, 0.5, feed);
}

// Where a fall lands (batch 2 of the water's work, 2026-12-06). What the mesher gives each corner of level water is how
// close it is to the landing, 1 there and 0 as far out as the landing reaches (integration.terrain.WaterFlow, impactAt;
// the harder the landing, the farther). So the rings are drawn by closeness, not by distance: a hard landing's are wider
// apart, and reach farther, than a soft one's.
const float LIVING_RINGS = 4.0;
// (rings a second, as closeness's whole span: 180 divides by it, so the clock's turning over is not seen)
const float LIVING_RING_RATE = 1.0;

// Which way closeness rises along the level surface, east and south, per block: towards the landing, and the steeper
// the closer and harder it is. From how the closeness and the place change from pixel to pixel (taken by the caller,
// outside any branch), solved for the surface's own two directions.
vec2 livingImpactGradient(vec2 placeAcross, vec2 placeDown, float impactAcross, float impactDown) {
	float det = placeAcross.x * placeDown.y - placeAcross.y * placeDown.x;
	if (abs(det) < 1.0e-7)
		return vec2(0.0);
	return vec2(impactAcross * placeDown.y - placeAcross.y * impactDown, placeAcross.x * impactDown - placeDown.x * impactAcross) / det;
}

// The rings spreading out from a landing: what they lean the surface by, east and south. Low, as the owner's brief asks
// ("Low amplitude is preferred"), highest at the landing and dying away outwards.
vec2 livingRings(float impact, vec2 gradient, float time, float away) {
	if (impact < 0.01)
		return vec2(0.0);
	float phase = 6.2831853 * (impact * LIVING_RINGS + time * LIVING_RING_RATE);
	float size = 0.009 * impact * sqrt(impact) * (1.0 - smoothstep(24.0, 96.0, away));
	// (the height is sin(phase) times size; its lean is how that changes with closeness, times how closeness changes)
	return gradient * (cos(phase) * 6.2831853 * LIVING_RINGS * size);
}

// The churn at a fall's foot: the surface broken into small, short-lived chop that boils in place rather than drifting,
// as water does where something pours into it. What it leans the surface by, east and south, at full strength (the caller
// scales it by how close the landing is). Two copies of a pattern that moves on and is put back, half a cycle apart, as
// the flow map's are, so it never runs off with the clock.
vec2 livingChurn(vec2 place, float time, float away) {
	float first, second, blend;
	livingPhases(time, first, second, blend);
	vec2 q0 = place * 3.4 + first * vec2(0.9, -0.6), q1 = place * 3.4 + vec2(17.0, 5.0) + second * vec2(-0.7, 0.8);
	vec2 coarse = mix(livingNoiseSlope(q0), livingNoiseSlope(q1), blend) * 3.4;
	vec2 fine = mix(livingNoiseSlope(q0 * 2.3 + 9.0), livingNoiseSlope(q1 * 2.3 + 3.0), blend) * 7.8;
	return (coarse * 0.04 + fine * 0.015) * (1.0 - smoothstep(24.0, 96.0, away));
}

// Foam: how much of the surface it covers here, 0 to 1. What the mesher gives each corner is how much foam there is
// (made where the water is stirred hard and where falls land, and carried off downstream, thinning: WaterFlow, foamAt);
// the shader breaks it into patches and threads that drift with the flow, as a flow map carries them, so it moves with
// the current and comes apart as it goes. Never a sheet: in flecks, and even where they are thickest not quite half
// the water is hidden.
//   churn: how much it boils in place as well, 0 to 1 (the caller gives most at a fall's foot, and some wherever the
//   water barely moves), so that foam never stands still where the flow is too weak to carry it. The owner, 2026-12-06,
//   of the foam under a fall, where the water spreads every way at once and its flow comes to nothing: "Some of the
//   foam doesn't move".
float livingFoam(vec2 place, vec2 flow, float foam, float churn, float time, float away) {
	if (foam < 0.02)
		return 0.0;
	float first, second, blend;
	livingPhases(time, first, second, blend);
	// (each copy also wanders its own way while it boils, so that blended they seethe rather than slide)
	vec2 c0 = place - flow * (first * LIVING_SPEED) + first * vec2(0.45, -0.3) * churn;
	vec2 c1 = place - flow * (second * LIVING_SPEED) + second * vec2(-0.35, 0.4) * churn
		+ vec2(13.0, 29.0) * min(max(length(flow), churn) * 10.0, 1.0);
	float n0 = 0.55 * waterNoise(c0 * 2.6) + 0.45 * waterNoise(c0 * 6.5 + 7.0);
	float n1 = 0.55 * waterNoise(c1 * 2.6) + 0.45 * waterNoise(c1 * 6.5 + 7.0);
	float n = mix(n0, n1, blend);
	// (the more foam, the lower the bar the pattern has to clear; far off, where the pieces would be finer than the
	// pixels, a thin even veil of what they would have come to)
	float bar = 1.0 - 0.6 * foam;
	float pieces = smoothstep(bar, bar + 0.18, n);
	float veil = foam * 0.25;
	return 0.45 * sqrt(foam) * mix(pieces, veil, smoothstep(32.0, 96.0, away));
}

// Foam's colour: off-white, a touch of the water's blue in it.
const vec3 LIVING_FOAM_COLOUR = vec3(0.80, 0.87, 0.90);

// The light the waves gather on the bed of shallow water, carried with the flow (terrain/forward.frag's, which stays put):
// 1 where it is gathered into a line, 0 between.
float livingGathered(vec2 bottom, vec2 flow, float time) {
	float first, second, blend;
	livingPhases(time, first, second, blend);
	vec2 b0 = bottom - flow * (first * LIVING_SPEED), b1 = bottom - flow * (second * LIVING_SPEED) + vec2(23.0, 41.0) * min(length(flow) * 10.0, 1.0);
	vec2 lean0 = waterRipples(b0 * 1.7, time) + waterRipples(b0.yx * 1.1 + 40.0, time);
	vec2 lean1 = waterRipples(b1 * 1.7, time) + waterRipples(b1.yx * 1.1 + 40.0, time);
	return mix(1.0 - smoothstep(0.0, 0.022, abs(lean0.x - lean0.y)), 1.0 - smoothstep(0.0, 0.022, abs(lean1.x - lean1.y)), blend);
}

#ifdef LIVING_RIPPLES
// The ripples on the water round the camera (batch 3 of the water's work, 2026-12-06: terrain.WaterRipples,
// water/ripples.comp), at a point of a level water surface (relative to the camera): xy how steeply the ripples make it
// rise east and south, z their foam; nothing where the field has no water at this height, or beyond its reach. Read
// between the field's cells, which are kept round and round (a cell at its place in the world modulo 256), so by hand.
const float LIVING_RIPPLE_REACH = 26.0;
vec3 livingRipple(vec3 position) {
	float away = length(position.xz);
	if (away > LIVING_RIPPLE_REACH)
		return vec3(0.0);
	vec2 within = uCameraFraction.xz + position.xz;
	ivec2 cell = uCameraBlock.xz * 4 + ivec2(floor(within * 4.0));
	// (the water there: its block's height, which a surface lifted by the swell may be a little above)
	// (wrapped by what is bound: the field, 256 cells a side, or while the ripples are off one cell with no water)
	cell &= textureSize(uRippleSurface, 0) - 1;
	float height = texelFetch(uRippleSurface, cell, 0).a;
	if (height < 0.0)
		return vec3(0.0);
	int block = int(floor(uCameraFraction.y + position.y - 0.01)) + uCameraBlock.y;
	int stored = int(height + 0.5);
	if ((block & 1023) != stored && ((block - 1) & 1023) != stored)
		return vec3(0.0);
	vec2 point = within * 4.0 - 0.5;
	ivec2 corner = uCameraBlock.xz * 4 + ivec2(floor(point));
	vec2 share = fract(point);
	vec4 a = texelFetch(uRippleSurface, corner & 255, 0), b = texelFetch(uRippleSurface, (corner + ivec2(1, 0)) & 255, 0);
	vec4 c = texelFetch(uRippleSurface, (corner + ivec2(0, 1)) & 255, 0), d = texelFetch(uRippleSurface, (corner + ivec2(1, 1)) & 255, 0);
	// (a corner with no water at this height, at the shore, adds nothing)
	a.xyz *= float(abs(a.a - height) < 0.5);
	b.xyz *= float(abs(b.a - height) < 0.5);
	c.xyz *= float(abs(c.a - height) < 0.5);
	d.xyz *= float(abs(d.a - height) < 0.5);
	vec3 ripple = mix(mix(a.xyz, b.xyz, share.x), mix(c.xyz, d.xyz, share.x), share.y);
	return ripple * (1.0 - smoothstep(LIVING_RIPPLE_REACH - 6.0, LIVING_RIPPLE_REACH, away));
}
#endif
