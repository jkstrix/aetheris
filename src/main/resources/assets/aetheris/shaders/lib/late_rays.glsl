// Reading the tracer's late rays (terrain.SunTracer.traceLate; their starts are stored by trace/late.comp): the sun's
// answer for what was drawn after the frame's own rays were sent, the entities and the water and glass. Each pixel of
// the picture holds in x the sun's answer as the frame's own picture holds it in alpha (how much arrives, halved, and the
// colour stained glass gave the light as a whole number, 0 to 15 for each of red, green and blue), and in y what its
// ray started on: 1 something the game or another mod drew, 2 the nearest see-through surface of the terrain, 0 nothing.

// How much of the sun's light arrives at what this pixel shows, 0 to 1, where its late ray started on that kind of thing
// (1 or 2), and the colour glass gave it (tint); less than nothing where no ray was sent for it, and the shadow maps are
// to be read. The rays go each to a place on the sun's disc, so along a soft edge neighbours disagree in a grain: the
// answer is taken with its eight neighbours' that started on the same kind of thing, weighed as trace/denoise.frag
// weighs them; and so is the colour, each neighbour's weighed also by how much of the sun reached it, as
// trace/denoise.frag weighs the frame's (open item RT4: the colour's edge is soft as the shadow's is).
float lateSun(sampler2D late, ivec2 pixel, float kind, out vec3 tint) {
	tint = vec3(1.0);
	vec4 here = texelFetch(late, pixel, 0);
	if (abs(here.y - kind) > 0.5)
		return -1.0;
	ivec2 last = textureSize(late, 0) - 1;
	float sum = 0.0, weight = 0.0, tintWeight = 0.0;
	vec3 tintSum = vec3(0.0);
	for (int dy = -1; dy <= 1; dy++)
		for (int dx = -1; dx <= 1; dx++) {
			vec4 one = texelFetch(late, clamp(pixel + ivec2(dx, dy), ivec2(0), last), 0);
			if (abs(one.y - kind) > 0.5)
				continue;
			float counts = dx == 0 && dy == 0 ? 4.0 : dx == 0 || dy == 0 ? 2.0 : 1.0;
			float arrives = fract(one.x) * 2.0;
			sum += arrives * counts;
			weight += counts;
			float taken = floor(one.x);
			vec3 colour = 1.0 - vec3(mod(taken, 16.0), mod(floor(taken / 16.0), 16.0), mod(floor(taken / 256.0), 16.0)) / 15.0;
			tintSum += colour * counts * (arrives + 0.05);
			tintWeight += counts * (arrives + 0.05);
		}
	tint = tintSum / tintWeight;
	return sum / weight;
}

// What the mirrored late ray of the nearest see-through surface at this pixel brought back, where it was given one
// (stained glass, ice: trace/seethrough.frag, and the tracer's lateMirrored, which packed it): true and the light where
// the ray met something; false where it went off into the sky, or none was sent (z and w nothing). Red and green come
// back from twelve bits each, kept as the square root of x / (1 + x); blue as it was, in w above 2. (z is a whole number,
// read as it is: above 2 to the 23rd a half added would round an odd one up.)
bool lateMirror(sampler2D late, ivec2 pixel, out vec3 light) {
	vec4 here = texelFetch(late, pixel, 0);
	light = vec3(0.0);
	if (here.w < 1.5)
		return false;
	uint redGreen = uint(here.z);
	vec2 kept = min(vec2(redGreen & 4095u, redGreen >> 12 & 4095u) / 4095.0, vec2(4094.0 / 4095.0));
	kept *= kept;
	light = vec3(kept / (1.0 - kept), max(here.w - 2.0, 0.0));
	return true;
}
