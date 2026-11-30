#version 460 core
// The traced sun's shadow, steadied. The tracer answers each pixel with a few rays to places on the sun's disc, a
// different few every frame, so along a shadow's soft edge its answer is a grain that changes from frame to frame
// (docs/phases/08: "no denoiser ... in motion it will crawl"; the owner: "do the denoiser"). Here each pixel's answer
// is gathered over time: what was settled for this place on the ground last frame is found again (wherever the
// camera has moved to) and a little of this frame's answer is mixed into it, so the grain averages away to the smooth
// edge it stands for. What was kept is held to what this frame's answers round the pixel allow, so a shadow that has
// moved, or ground newly come into view, takes its new value at once and leaves no ghost.

#include "lib/terrain_frame.glsl"

// the tracer's answers (alpha: how much of the sun arrives), the frame's depth, and what this pass kept last frame
layout(binding = 0) uniform sampler2D uTraced;
layout(binding = 1) uniform sampler2D uDepth;
layout(binding = 2) uniform sampler2D uKept;

in vec2 vScreen;

layout(location = 0) out float oSun;

void main() {
	ivec2 pixel = ivec2(gl_FragCoord.xy), last = textureSize(uDepth, 0) - 1;
	float depth = texelFetch(uDepth, pixel, 0).r;
	if (depth >= 1.0) {
		oSun = 1.0;
		return;
	}
	// this frame's answer, with its neighbours', and the least and most among them
	float sum = 0.0, least = 1.0, most = 0.0;
	for (int dy = -1; dy <= 1; dy++)
		for (int dx = -1; dx <= 1; dx++) {
			// (how much arrives is the part after the point, halved: the whole number is the colour glass gave the light)
			float one = fract(texelFetch(uTraced, clamp(pixel + ivec2(dx, dy), ivec2(0), last), 0).a) * 2.0;
			sum += one * (dx == 0 && dy == 0 ? 4.0 : dx == 0 || dy == 0 ? 2.0 : 1.0);
			least = min(least, one);
			most = max(most, one);
		}
	float now = sum / 16.0;
	// where this place was on the screen last frame
	vec4 clip = uInverseViewProjection * vec4(vec3(vScreen, depth) * 2.0 - 1.0, 1.0);
	vec4 before = uPreviousViewProjection * vec4(clip.xyz / clip.w + uReflection.xyz, 1.0);
	vec2 place = before.xy / max(before.w, 1.0e-4) * 0.5 + 0.5;
	// (uReflection.w: whether last frame's view is known at all)
	if (uReflection.w < 0.5 || before.w <= 0.0 || place.x < 0.0 || place.x > 1.0 || place.y < 0.0 || place.y > 1.0) {
		oSun = now;
		return;
	}
	float kept = textureLod(uKept, place, 0.0).r;
	// (a number that is no number, from a first frame's empty picture, is not kept)
	if (!(kept >= 0.0 && kept <= 1.0))
		kept = now;
	kept = clamp(kept, least, most);
	oSun = mix(kept, now, 0.12);
}
