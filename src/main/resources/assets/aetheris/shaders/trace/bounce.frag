#version 460 core
// Bounced light, gathered. The tracer sends one ray a pixel in a direction chosen afresh each frame and answers with
// whatever sunlit thing it met, or nothing: taken by itself that is a scatter of bright specks. Here it is averaged
// over the pixels round about that lie on the same surface, and over time as trace/denoise.frag does for the sun's
// shadow, into the soft glow it stands for.

#include "lib/terrain_frame.glsl"

// the tracer's answers (rgb the light, alpha 2 where there is one), the frame's depth and normals, and what was kept
layout(binding = 0) uniform sampler2D uTraced;
layout(binding = 1) uniform sampler2D uDepth;
layout(binding = 2) uniform sampler2D uKept;
layout(binding = 3) uniform sampler2D uNormals;

in vec2 vScreen;

layout(location = 0) out vec4 oLight;

void main() {
	ivec2 pixel = ivec2(gl_FragCoord.xy), last = textureSize(uDepth, 0) - 1;
	float depth = texelFetch(uDepth, pixel, 0).r;
	if (depth >= 1.0) {
		oLight = vec4(0.0);
		return;
	}
	vec2 facing = texelFetch(uNormals, pixel, 0).xy;
	float ahead = distanceAhead(vScreen, depth);
	// this frame's answers from a patch round the pixel, those on the same surface only
	// (A pixel the tracer was not asked about this frame says so, 3 in alpha: only one pixel in a few is sent its ray
	// each frame where the bounced light's rays are set so, docs/phases/15-cost-of-the-frames-rays.md. Such a pixel has no
	// say; and where no pixel round about has any, what was kept stands, as it does for a place newly in view.)
	vec3 sum = vec3(0.0);
	float count = 0.0, unasked = 0.0;
	for (int dy = -2; dy <= 2; dy++)
		for (int dx = -2; dx <= 2; dx++) {
			ivec2 at = clamp(pixel + ivec2(dx, dy) * 2, ivec2(0), last);
			vec4 one = texelFetch(uTraced, at, 0);
			float there = texelFetch(uDepth, at, 0).r;
			if (one.a > 2.5)
				unasked += 1.0;
			if (one.a < 1.5 || one.a > 2.5 || there >= 1.0)
				continue;
			float thereAhead = distanceAhead((vec2(at) + 0.5) / vec2(last + 1), there);
			vec2 turned = texelFetch(uNormals, at, 0).xy - facing;
			if (abs(thereAhead - ahead) > 0.05 * ahead + 0.3 || dot(turned, turned) > 0.02)
				continue;
			// (one very bright answer among many dark ones is a speck, not a glow: each is held down)
			sum += min(one.rgb, vec3(1.5));
			count += 1.0;
		}
	vec3 now = count > 0.0 ? sum / count : vec3(0.0);
#ifdef RAW
	// (built with RAW, while DLSS Ray Reconstruction denoises in this pass's place: this frame's answers alone, still
	// gathered over the surface as the rays go to one pixel in a few, terrain.RawRays)
	oLight = vec4(now, 1.0);
	return;
#endif
	vec4 clip = uInverseViewProjection * vec4(vec3(vScreen, depth) * 2.0 - 1.0, 1.0);
	vec4 before = uPreviousViewProjection * vec4(clip.xyz / clip.w + uReflection.xyz, 1.0);
	vec2 place = before.xy / max(before.w, 1.0e-4) * 0.5 + 0.5;
	if (uReflection.w < 0.5 || before.w <= 0.0 || place.x < 0.0 || place.x > 1.0 || place.y < 0.0 || place.y > 1.0) {
		oLight = vec4(now, 1.0);
		return;
	}
	vec4 kept = textureLod(uKept, place, 0.0);
	if (!(kept.r >= 0.0 && kept.g >= 0.0 && kept.b >= 0.0 && kept.a > 0.5))
		kept.rgb = now;
	else if (count == 0.0 && unasked > 0.0)
		now = kept.rgb;
	oLight = vec4(mix(kept.rgb, now, 0.07), 1.0);
}
