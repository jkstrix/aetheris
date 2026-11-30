#version 460 core
// The lamps' traced shadows, steadied. The tracer answers each pixel with a yes or a no for each lamp, from one ray to a
// place on the lamp's little ball chosen afresh every frame, so along a shadow's edge the answers are a grain that
// changes from frame to frame and crawls (docs/open-items.md, RT14). They cannot be gathered over time one by one: that
// is 63 numbers a pixel. What is gathered is how much of the lamps' light gets through: for each of red, green and blue,
// the light the lamps would give this place directly if nothing stood in the way, and the share of it that the rays say
// arrives. The lighting pass (lib/lighting.glsl, directBlockLight) works each lamp's light out afresh every frame as if
// it arrived, and takes the sum down by this share. So a lamp that flickers (lava, a Veil light) flickers at once, the
// share being the same however bright it is, and only the shadows' edges are smoothed.
//
// This frame's share is taken from the pixel's own answers and those of its eight neighbours that lie on the same
// surface (a neighbour on another surface, the sky, or a face the tracer did not ask about the lamp from has no say: a
// "no" from a face turned away from the lamp, taken with its neighbours, drew a dark line along every edge). What was
// kept for this place last frame is found again wherever the camera has moved, held to what this frame's answers round
// the pixel allow (so a lamp switched off or moved, or ground newly in view, takes its new value at once and leaves no
// ghost), and a little of this frame's share mixed in, as trace/denoise.frag does for the sun.
//
// The answer: rgb the share for red, green and blue, alpha 1 where lamps that rays are asked about light this place and
// 0 elsewhere. A pixel with no such lamps holds nothing, not "all": it is in no lamp's light, and a neighbour that takes
// its kept value over (between pixels, last frame's picture is read blended) must not be lit by it. The share is kept
// multiplied by alpha for that reason, and divided by the blended alpha when read back.

#include "lib/terrain_frame.glsl"
#include "lib/lamps.glsl"

// the tracer's answers (rgb: the lamps' bits, twenty-one to a number), the frame's depth, what this pass kept last
// frame, the G-buffer's normals, the grid the lights are sorted into, and the game's lightmap
layout(binding = 0) uniform sampler2D uTraced;
layout(binding = 1) uniform sampler2D uDepth;
layout(binding = 2) uniform sampler2D uKept;
layout(binding = 3) uniform sampler2D uNormals;
layout(binding = 4) uniform sampler2D uLightCells;
layout(binding = 5) uniform sampler2D uLightmap;

in vec2 vScreen;

layout(location = 0) out vec4 oLamps;

// How much of this frame's share is mixed into what was kept: a little more than the sun's, for lamps move.
const float TAKE = 0.15;

// The lamps directBlockLight looks at for a place: the eight its cell of the grid lists (the same reading of the same
// texture), one more than each one's place in the list; 0 where there is none.
int lampsListed(vec3 position, out int listed[8]) {
	int count = int(uLightInfo.x), found = 0;
	ivec3 cell = ivec3(floor((position - uLightGrid.xyz) * 0.25));
	if (uLightGrid.w > 0.5 && all(greaterThanEqual(cell, ivec3(0))) && all(lessThan(cell, ivec3(32, 16, 32)))) {
		ivec2 at = ivec2((cell.y * 32 + cell.x) * 2, cell.z);
		vec4 first = texelFetch(uLightCells, at, 0) * 255.0, second = texelFetch(uLightCells, at + ivec2(1, 0), 0) * 255.0;
		for (int slot = 0; slot < 4; slot++) {
			int one = int(first[slot] + 0.5), other = int(second[slot] + 0.5);
			if (one > 0 && one <= count)
				listed[found++] = one - 1;
			if (other > 0 && other <= count)
				listed[found++] = other - 1;
		}
	}
	return found;
}

// The share of the light that arrives, for each of red, green and blue, of all there would be. (A colour none of the
// lamps has, or as good as none, takes the share of the light as a whole.)
vec3 lampShare(vec3 arriving, vec3 all) {
	float strongest = max(all.r, max(all.g, all.b));
	vec3 each = arriving / max(all, vec3(1.0e-12));
	vec3 share = mix(vec3(dot(arriving, vec3(1.0)) / dot(all, vec3(1.0))), each, step(vec3(strongest * 1.0e-3), all));
	return clamp(share, 0.0, 1.0);
}

vec3 placeAt(vec2 screen, float depth) {
	vec4 clip = uInverseViewProjection * vec4(vec3(screen, depth) * 2.0 - 1.0, 1.0);
	return clip.xyz / clip.w;
}

void main() {
	ivec2 pixel = ivec2(gl_FragCoord.xy), size = textureSize(uDepth, 0), last = size - 1;
	float depth = texelFetch(uDepth, pixel, 0).r;
	if (depth >= 1.0) {
		oLamps = vec4(0.0);
		return;
	}
	vec3 position = placeAt(vScreen, depth);
	int listed[8];
	int listedCount = lampsListed(position, listed);
	if (listedCount == 0) {
		oLamps = vec4(0.0);
		return;
	}
	vec3 normal = unpackNormal(texelFetch(uNormals, pixel, 0).xy * 2.0 - 1.0);

	// The neighbours on the same surface, with their answers and how much each counts: the pixel itself four, the four
	// beside it two, the four corners one. On the same surface: at about the same distance, its normal about the same.
	float ahead = distanceAhead(vScreen, depth);
	vec2 facing = texelFetch(uNormals, pixel, 0).xy;
	uvec3 answers[9];
	float weights[9];
	int around = 0;
	for (int dy = -1; dy <= 1; dy++)
		for (int dx = -1; dx <= 1; dx++) {
			ivec2 at = clamp(pixel + ivec2(dx, dy), ivec2(0), last);
			float there = texelFetch(uDepth, at, 0).r;
			if (there >= 1.0)
				continue;
			if (dx != 0 || dy != 0) {
				float thereAhead = distanceAhead((vec2(at) + 0.5) / vec2(size), there);
				vec2 turned = texelFetch(uNormals, at, 0).xy - facing;
				if (abs(thereAhead - ahead) > 0.05 * ahead + 0.3 || dot(turned, turned) > 0.02)
					continue;
			}
			answers[around] = uvec3(texelFetch(uTraced, at, 0).rgb + 0.5);
			weights[around] = dx == 0 && dy == 0 ? 4.0 : dx == 0 || dy == 0 ? 2.0 : 1.0;
			around++;
		}

	// For the light-giving blocks and the added lights apart (the blocks' light is put into the picture with the
	// lightmap's colour and how fully the lamps account for the place; the added lights' is added as it is): the light
	// if nothing stood in the way, the light the rays let through this frame, and the least and most the neighbours'
	// answers would let through.
	vec3 blockAll = vec3(0.0), blockNow = vec3(0.0), blockLeast = vec3(0.0), blockMost = vec3(0.0);
	vec3 addedAll = vec3(0.0), addedNow = vec3(0.0), addedLeast = vec3(0.0), addedMost = vec3(0.0);
	float weight = 0.0;
	for (int entry = 0; entry < listedCount; entry++) {
		int i = listed[entry];
		Lamp lamp = lampAt(i);
		// (rays are asked about the first 63 lights only, and a light terrain does not stop has no answer to steady)
		if (i >= 63 || lamp.shadowless || lamp.kind == LAMP_CARRIED)
			continue;
		vec3 to = lamp.at - position;
		float away = length(to);
		if (away >= lamp.reach)
			continue;
		if (lamp.kind == LAMP_BLOCK) {
			float nearness = 1.0 - away / lamp.reach;
			weight += nearness * nearness;
		}
		vec3 unshadowed = lampDirect(lamp, position, normal);
		if (max(unshadowed.r, max(unshadowed.g, unshadowed.b)) <= 0.0)
			continue;
		int word = i / 21;
		uint bit = uint(i % 21);
		float sum = 0.0, counted = 0.0, least = 1.0, most = 0.0;
		for (int n = 0; n < around; n++) {
			float one = float(answers[n][word] >> bit & 1u);
			sum += one * weights[n];
			counted += weights[n];
			least = min(least, one);
			most = max(most, one);
		}
		float now = sum / max(counted, 1.0e-3);
		if (lamp.kind == LAMP_BLOCK) {
			blockAll += unshadowed;
			blockNow += unshadowed * now;
			blockLeast += unshadowed * least;
			blockMost += unshadowed * most;
		} else {
			addedAll += unshadowed;
			addedNow += unshadowed * now;
			addedLeast += unshadowed * least;
			addedMost += unshadowed * most;
		}
	}
	// the blocks' light as the lighting pass puts it into the picture (its "full * direct * 1.7", taken by "known")
	vec3 toPicture = pow(lightmapColor(uLightmap, vec2(240.0, 0.0)).rgb, vec3(2.2)) * 1.7 * clamp(weight * 4.0, 0.0, 1.0);
	vec3 all = blockAll * toPicture + addedAll;
	float strongest = max(all.r, max(all.g, all.b));
	if (strongest <= 1.0e-6) {
		oLamps = vec4(0.0);
		return;
	}
	vec3 share = lampShare(blockNow * toPicture + addedNow, all), lowest = lampShare(blockLeast * toPicture + addedLeast, all),
		highest = lampShare(blockMost * toPicture + addedMost, all);

	// Where this place was on the screen last frame: by the view the screen's reflections keep (as trace/denoise.frag
	// finds it) while they are on, else by the one the motion vectors keep, which is there whatever the settings. Both
	// are last frame's view without its jitter. (uLamps.w: whether this pass ran last frame, so that what is in the
	// kept picture is last frame's)
	vec4 before;
	if (uReflection.w > 0.5)
		before = uPreviousViewProjection * vec4(position + uReflection.xyz, 1.0);
	else if (uMotionFrame.w > 0.5)
		before = uMotionPrevious * vec4(position + uMotionFrame.xyz, 1.0);
	else
		before = vec4(0.0);
	vec2 place = before.xy / max(before.w, 1.0e-4) * 0.5 + 0.5;
	if (uLamps.w < 0.5 || before.w <= 0.0 || place.x < 0.0 || place.x > 1.0 || place.y < 0.0 || place.y > 1.0) {
		oLamps = vec4(share, 1.0);
		return;
	}
	vec4 kept = textureLod(uKept, place, 0.0);
	// (kept multiplied by whether it was lit by lamps at all; taken back out, a blend with an unlit neighbour is a blend
	// with nothing. Mostly unlit, or no number at all, and it is not kept.)
	if (!(kept.a > 0.25) || !(kept.r >= 0.0 && kept.g >= 0.0 && kept.b >= 0.0)) {
		oLamps = vec4(share, 1.0);
		return;
	}
	vec3 steady = clamp(kept.rgb / kept.a, lowest, highest);
	oLamps = vec4(mix(steady, share, TAKE), 1.0);
}
