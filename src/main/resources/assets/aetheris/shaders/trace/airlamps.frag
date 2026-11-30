#version 460 core
// The lamps' reach as the light in the air reads it (sky/volumetric.frag), kept aside while the rays' answers are still
// in the tracer's image. The light in the air is drawn last of all, after the late rays have stored their starts and
// answers in that same image (trace/late.comp), so by then it holds no lamps' answers; this keeps what it needs, at its
// size: for each pixel of the half-size picture, the surface the line of sight ends on at the first of the four pixels
// of the frame it covers, and for each lamp whether its light reaches that surface, as most of those four pixels that
// lie on the same surface say (a tie counts as reaching).
//
// rgb: a bit for each of the first 63 lamps, twenty-one in each number, as the tracer packs them (and nothing above
// them: the tracer's red carries how many lamps glass coloured in its bits above the lamps', which are not kept here);
// alpha: how many of the four pixels gave an answer, 0 where none did (sky, or no engine terrain).

#include "lib/terrain_frame.glsl"

// the tracer's answers (rgb: the lamps' bits) and the engine's terrain's depth (1 where there is none)
layout(binding = 0) uniform sampler2D uTraced;
layout(binding = 1) uniform sampler2D uDepth;

in vec2 vScreen;

layout(location = 0) out vec4 oReach;

// the bits of one of the tracer's numbers that are lamps
const uint LAMP_BITS = (1u << 21) - 1u;

void main() {
	ivec2 size = textureSize(uDepth, 0);
	// (the first of the four pixels of the frame this one covers: the same one the light in the air reads the surface at)
	ivec2 base = clamp(ivec2(gl_FragCoord.xy) * 2, ivec2(0), max(size - 2, ivec2(0)));
	float depth = texelFetch(uDepth, base, 0).r;
	if (depth >= 1.0) {
		oReach = vec4(0.0);
		return;
	}
	float ahead = distanceAhead((vec2(base) + 0.5) / vec2(size), depth);
	uvec3 answers[4];
	int answered = 0;
	for (int k = 0; k < 4; k++) {
		ivec2 one = min(base + ivec2(k & 1, k >> 1), size - 1);
		float deep = texelFetch(uDepth, one, 0).r;
		if (deep < 1.0 && abs(distanceAhead((vec2(one) + 0.5) / vec2(size), deep) - ahead) <= 0.05 * ahead + 0.3)
			answers[answered++] = uvec3(texelFetch(uTraced, one, 0).rgb + 0.5) & uvec3(LAMP_BITS);
	}
	uvec3 reach = uvec3(0u);
	for (uint bit = 0u; bit < 21u; bit++) {
		uvec3 yes = uvec3(0u);
		for (int k = 0; k < answered; k++)
			yes += answers[k] >> bit & 1u;
		reach |= uvec3(greaterThanEqual(yes * 2u, uvec3(uint(answered)))) << bit;
	}
	oReach = vec4(vec3(reach), float(answered));
}
