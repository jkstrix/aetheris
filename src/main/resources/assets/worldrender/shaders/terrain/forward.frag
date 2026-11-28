#version 460 core
// See forward.vert.

#include "lib/terrain_frame.glsl"

layout(binding = 0) uniform sampler2D uAtlas;

in vec2 vUv;
in vec4 vColor;
in float vFogDistance;
flat in uint vFlags;

layout(location = 0) out vec4 fragColor;

void main() {
	// the game's "cutout" layer reads the full-size texture only; its other layers use mip levels
	bool noMips = (vFlags & FLAG_NO_MIPS) != 0u;
	vec4 color = (noMips ? textureLod(uAtlas, vUv, 0.0) : texture(uAtlas, vUv)) * vColor;

	// the game's thresholds: 0.1 for "cutout", 0.5 for "cutout mipped"
	if ((vFlags & FLAG_CUTOUT) != 0u && color.a < (noMips ? 0.1 : 0.5))
		discard;

	fragColor = vec4(applyFog(color.rgb, vFogDistance), color.a);
}
