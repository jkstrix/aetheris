#version 460 core
// The traced sun's shadow, steadied. The tracer answers each pixel with a few rays to places on the sun's disc, a
// different few every frame, so along a shadow's soft edge its answer is a grain that changes from frame to frame
// (docs/phases/08: "no denoiser ... in motion it will crawl"; the owner: "do the denoiser"). Here each pixel's answer
// is gathered over time: what was settled for this place on the ground last frame is found again (wherever the
// camera has moved to) and a little of this frame's answer is mixed into it, so the grain averages away to the smooth
// edge it stands for. What was kept is held to what this frame's answers round the pixel allow, so a shadow that has
// moved, or ground newly come into view, takes its new value at once and leaves no ghost.
//
// The colour stained glass gave the sun's light is gathered with it, in the same way and at the same pace (open item
// RT4; docs/phases/14-light-through-glass.md). It too is the answer of the few rays the tracer sent, so along the edge
// of a coloured patch it is a grain as the shadow is. Each neighbour's colour is weighed by how much of the sun reached
// it, so a neighbour in shadow, whose rays' colour says little, does not wash the patch out; and what was kept is held
// to the colours this frame's answers round the pixel allow, so a patch that has moved leaves no ghost either.

#include "lib/terrain_frame.glsl"

// the tracer's answers (alpha: how much of the sun arrives, and the colour glass gave it), the frame's depth, and what
// this pass kept last frame: the shadow, and the colour
layout(binding = 0) uniform sampler2D uTraced;
layout(binding = 1) uniform sampler2D uDepth;
layout(binding = 2) uniform sampler2D uKept;
layout(binding = 3) uniform sampler2D uKeptTint;

in vec2 vScreen;

layout(location = 0) out float oSun;
// the colour of the sun's light that arrives, as glass made it: white where it passed none; and in alpha 0 where this
// frame's nine answers round the pixel all agree, wholly lit or wholly dark and in one colour, 1 where they do not (or
// there is no surface): read by next frame's trace/depth.comp, where the edge ray is not sent round settled pixels
// (review RT-A5). The lighting reads the colour alone.
layout(location = 1) out vec4 oTint;

// What glass made of the sun's light, from the tracer's answer: how much of red, green and blue it took out, 0 to 15
// each, is the whole part of the answer (gfx.vk.TracedSun), above the lamps' colours.
vec3 tintOf(float answer) {
	float taken = floor(answer);
	return 1.0 - vec3(mod(taken, 16.0), mod(floor(taken / 16.0), 16.0), mod(floor(taken / 256.0), 16.0)) / 15.0;
}

void main() {
	ivec2 pixel = ivec2(gl_FragCoord.xy), last = textureSize(uDepth, 0) - 1;
	float depth = texelFetch(uDepth, pixel, 0).r;
	if (depth >= 1.0) {
		oSun = 1.0;
		oTint = vec4(1.0);
		return;
	}
	// this frame's answer, with its neighbours', and the least and most among them; the same for the colour
	float sum = 0.0, least = 1.0, most = 0.0, tintWeight = 0.0;
	vec3 tintSum = vec3(0.0), tintLeast = vec3(1.0), tintMost = vec3(0.0);
	for (int dy = -1; dy <= 1; dy++)
		for (int dx = -1; dx <= 1; dx++) {
			float answer = texelFetch(uTraced, clamp(pixel + ivec2(dx, dy), ivec2(0), last), 0).a;
			// (how much arrives is the part after the point, halved: the whole number is the colour glass gave the light)
			float one = fract(answer) * 2.0;
			float counts = dx == 0 && dy == 0 ? 4.0 : dx == 0 || dy == 0 ? 2.0 : 1.0;
			sum += one * counts;
			least = min(least, one);
			most = max(most, one);
			vec3 tint = tintOf(answer);
			float weight = counts * (one + 0.05);
			tintSum += tint * weight;
			tintWeight += weight;
			tintLeast = min(tintLeast, tint);
			tintMost = max(tintMost, tint);
		}
	float now = sum / 16.0;
	vec3 tintNow = tintSum / tintWeight;
	// (the colours come in fifteen steps: closer than half of one they are one colour)
	float unsettled = least == most && (most == 0.0 || most == 1.0) && all(lessThan(tintMost - tintLeast, vec3(0.5 / 15.0))) ? 0.0 : 1.0;
#ifdef RAW
	// (built with RAW, while DLSS Ray Reconstruction denoises in this pass's place: the pixel's own answer as it is,
	// terrain.RawRays; the settled mark as ever, for trace/depth.comp)
	float own = texelFetch(uTraced, pixel, 0).a;
	oSun = fract(own) * 2.0;
	oTint = vec4(tintOf(own), unsettled);
	return;
#endif
	// where this place was on the screen last frame
	vec4 clip = uInverseViewProjection * vec4(vec3(vScreen, depth) * 2.0 - 1.0, 1.0);
	vec4 before = uPreviousViewProjection * vec4(clip.xyz / clip.w + uReflection.xyz, 1.0);
	vec2 place = before.xy / max(before.w, 1.0e-4) * 0.5 + 0.5;
	// (uReflection.w: whether last frame's view is known at all)
	if (uReflection.w < 0.5 || before.w <= 0.0 || place.x < 0.0 || place.x > 1.0 || place.y < 0.0 || place.y > 1.0) {
		oSun = now;
		oTint = vec4(tintNow, unsettled);
		return;
	}
	float kept = textureLod(uKept, place, 0.0).r;
	// (a number that is no number, from a first frame's empty picture, is not kept)
	if (!(kept >= 0.0 && kept <= 1.0))
		kept = now;
	kept = clamp(kept, least, most);
	oSun = mix(kept, now, 0.12);
	vec3 keptTint = textureLod(uKeptTint, place, 0.0).rgb;
	if (!(all(greaterThanEqual(keptTint, vec3(0.0))) && all(lessThanEqual(keptTint, vec3(1.0)))))
		keptTint = tintNow;
	keptTint = clamp(keptTint, tintLeast, tintMost);
	oTint = vec4(mix(keptTint, tintNow, 0.12), unsettled);
}
