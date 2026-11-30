#version 460 core
// Bloom, last step: the spread glow laid over the picture, and the bulb itself made brighter where it glows.

#include "lib/terrain_frame.glsl"

// the glow spread tightly, and widely
layout(binding = 0) uniform sampler2D uNear;
layout(binding = 1) uniform sampler2D uWide;

in vec2 vScreen;

layout(location = 0) out vec4 fragColor;

void main() {
	vec3 glow = (textureLod(uNear, vScreen, 0.0).rgb * 1.6 + textureLod(uWide, vScreen, 0.0).rgb * 2.4) * uShadowFar.w;
	// laid over as light is: the picture keeps what the glow does not cover
	float most = clamp(max(glow.r, max(glow.g, glow.b)), 0.0, 0.92);
	fragColor = most > 0.002 ? vec4(glow / most, most) : vec4(0.0);
}
