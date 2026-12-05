#version 460 core
// Bloom's glow kept aside, in a frame whose light goes to DLSS Ray Reconstruction (terrain.TerrainRenderer.keepsLight; RR
// plan step 3, docs/analysis/2026-12-03-dlss-ray-reconstruction.md): the glow gathered and spread as ever is not added to
// the float scene but written here as it would be added there (bloom/composite.frag, built for the float scene holding
// light, adds it so), at bloom's own quarter of the size and on its grid, every pixel (none where there is none).
// util/fit.frag built with FINISH_LIGHT adds it to what ray reconstruction made, at the window's size, read by the place
// on the screen as here, so it spreads as far as it did and is as bright. SceneFloatTest holds the sum the same as
// bloom/composite.frag's.

#include "lib/terrain_frame.glsl"

// the glow spread tightly, and widely
layout(binding = 0) uniform sampler2D uNear;
layout(binding = 1) uniform sampler2D uWide;

in vec2 vScreen;

layout(location = 0) out vec4 fragColor;

// bloom's strength in light (bloom/composite.frag's)
const float BLOOM_IN_LIGHT = 0.75;

void main() {
	vec3 glow = (textureLod(uNear, vScreen, 0.0).rgb * 1.6 + textureLod(uWide, vScreen, 0.0).rgb * 2.4) * uShadowFar.w * BLOOM_IN_LIGHT;
	fragColor = vec4(glow, 1.0);
}
