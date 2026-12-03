// The shared steadying (batch 14, item 10 of docs/engineering-work-list.md): what every pass that steadies a traced
// answer over time needs to find what it kept last frame for a pixel's surface, and how much of it to keep. Built on by
// trace/steady_sun.comp (the sun's shadow and colour), trace/bounce.comp with STEADY (the bounced light) and
// trace/lamps.comp with STEADY (the lamps' shadows); each pass keeps its own picture and its own rate, and reads what
// it kept through these.
//
// - Last frame's place: from the pixel's surface, through the motion matrices (uMotionPrevious, last frame's view without
//   its jitter, and uMotionFrame, how far the camera has moved), which are set whenever there was a last frame. The old
//   passes used the picture kept for screen reflections' matrices, set only while those reflections are on, and with
//   them off kept nothing at all, so every frame was the tracer's grain alone.
// - What was kept, read at the four texels round that place as bilinear reading weighs them, each only where last
//   frame's surface there was this one: its distance ahead then, in the distance picture made last frame (by
//   trace/steady_sun.comp where the sun is on the shared steadying, otherwise by trace/steady_distance.frag at the end
//   of the frame), within 5% and 0.3 blocks of how far this surface was ahead of last frame's camera. A
//   pixel newly out from behind something takes nothing of what stood in front of it, where reading blended took a
//   share of it, a trail behind every edge that moved.
// - Each pixel's age: how many frames it has been steadied for, kept with it. A pixel takes 1 / age of this frame's
//   answer (all of it at first), and never less than its signal's own rate, so a pixel with no past is not held to a
//   past it does not have, and one with a long past is steadied as before.
// Needs lib/terrain_frame.glsl before it.

// The most frames a pixel's age counts (past it, it is steadied at its signal's rate whatever its age).
const float STEADY_MOST_AGE = 64.0;
// Below this much of the four texels' weight on this surface, nothing was kept for the pixel.
const float STEADY_LEAST_WEIGHT = 1.0e-3;

// Whether a surface at one distance ahead is the surface at another: within 5% of the second and 0.3 blocks (the rule
// every steadying pass of the engine has; nothing is the same surface as no surface, a negative distance).
bool steadySameSurface(float there, float here) {
	return there >= 0.0 && abs(there - here) <= 0.05 * here + 0.3;
}

// Where a surface, at a place relative to the camera, was on the screen last frame, and how far it was ahead of last
// frame's camera; false where there was no last frame, or it was behind the camera or off the screen.
bool steadyPlaceAt(vec3 position, out vec2 place, out float aheadThen) {
	vec4 before = uMotionPrevious * vec4(position + uMotionFrame.xyz, 1.0);
	place = before.xy / max(before.w, 1.0e-4) * 0.5 + 0.5;
	aheadThen = before.w;
	return uMotionFrame.w > 0.5 && before.w > 0.0 && all(greaterThanEqual(place, vec2(0.0))) && all(lessThanEqual(place, vec2(1.0)));
}

// The same for the surface at a place on the screen, at a depth as stored.
bool steadyPlace(vec2 screen, float depth, out vec2 place, out float aheadThen) {
	vec4 clip = uInverseViewProjection * vec4(vec3(screen, depth) * 2.0 - 1.0, 1.0);
	return steadyPlaceAt(clip.xyz / clip.w, place, aheadThen);
}

// The four texels round a place in last frame's pictures, and how much each counts: as reading blended weighs them, and
// nothing for one off the picture or whose surface last frame was not this one. total: the weights' sum (each pass
// divides by it, and takes nothing below STEADY_LEAST_WEIGHT).
struct SteadyTaps {
	ivec2 at[4];
	float weight[4];
	float total;
};

SteadyTaps steadyTaps(sampler2D lastAhead, vec2 place, float aheadThen) {
	ivec2 size = textureSize(lastAhead, 0);
	vec2 texel = place * vec2(size) - 0.5;
	ivec2 base = ivec2(floor(texel));
	vec2 along = texel - vec2(base);
	SteadyTaps taps;
	taps.total = 0.0;
	for (int i = 0; i < 4; i++) {
		ivec2 side = ivec2(i & 1, i >> 1), at = base + side;
		vec2 share = mix(1.0 - along, along, vec2(side));
		bool inside = all(greaterThanEqual(at, ivec2(0))) && all(lessThan(at, size));
		taps.at[i] = clamp(at, ivec2(0), size - 1);
		taps.weight[i] = inside && steadySameSurface(texelFetch(lastAhead, taps.at[i], 0).r, aheadThen) ? share.x * share.y : 0.0;
		taps.total += taps.weight[i];
	}
	return taps;
}

// A pixel's age this frame: one more than it was, where something was kept for it; 1 where nothing was.
float steadyAge(float keptAge, bool kept) {
	return kept ? min(keptAge + 1.0, STEADY_MOST_AGE) : 1.0;
}

// How much of this frame's answer a pixel of that age takes: 1 / age, never less than the signal's own rate.
float steadyTake(float age, float rate) {
	return max(1.0 / age, rate);
}

// steadyTaps' four texels read a gather at a time (textureGather), as a pass that reads several pictures there does
// (trace/steady_sun.comp): one gather a picture's channel in place of four reads. The place a gather is given is the
// corner the four share, half a texel from any other four, so the card's rounding of where it reads cannot move it onto
// others; off the picture the sampler's clamping to the edge reads what steadyTaps' clamped reads read.
vec2 steadyGatherAt(sampler2D lastAhead, vec2 place) {
	ivec2 size = textureSize(lastAhead, 0);
	return (floor(place * vec2(size) - 0.5) + 1.0) / vec2(size);
}

// A gather's four texels in steadyTaps' order (across, then up, from the texel nearest the picture's corner): a gather
// gives them as (0, 1), (1, 1), (1, 0) and (0, 0).
vec4 steadyGathered(vec4 gathered) {
	return gathered.wzxy;
}

// steadyTaps' weights and their sum, worked out as it works them out, from the four distances a gather at steadyGatherAt
// read in last frame's distance picture.
struct SteadyWeights {
	vec4 weight;
	float total;
};

SteadyWeights steadyGatherWeights(sampler2D lastAhead, vec4 aheadThere, vec2 place, float aheadThen) {
	ivec2 size = textureSize(lastAhead, 0);
	vec2 texel = place * vec2(size) - 0.5;
	ivec2 base = ivec2(floor(texel));
	vec2 along = texel - vec2(base);
	vec4 there = steadyGathered(aheadThere);
	SteadyWeights taps;
	taps.total = 0.0;
	for (int i = 0; i < 4; i++) {
		ivec2 side = ivec2(i & 1, i >> 1), at = base + side;
		vec2 share = mix(1.0 - along, along, vec2(side));
		bool inside = all(greaterThanEqual(at, ivec2(0))) && all(lessThan(at, size));
		taps.weight[i] = inside && steadySameSurface(there[i], aheadThen) ? share.x * share.y : 0.0;
		taps.total += taps.weight[i];
	}
	return taps;
}
