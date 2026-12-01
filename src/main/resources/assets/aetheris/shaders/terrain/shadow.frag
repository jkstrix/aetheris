#version 460 core
// See shadow.vert.

#include "lib/terrain_frame.glsl"

layout(binding = 0) uniform sampler2D uAtlas;

in vec2 vUv;
flat in uint vFlags;
// (the depth written is never nearer than the fragment's own, which lets the card test depth before running this and
// drop what is already hidden in the map: review SH8)
layout(depth_greater) out float gl_FragDepth;

void main() {
	// leaves and the like cast the shadow of their texture, not of their whole face
	if ((vFlags & FLAG_CUTOUT) != 0u && textureLod(uAtlas, vUv, 0.0).a < 0.5)
		discard;
	// Recorded a little farther from the sun than it is, and more so the more the surface slopes away from the sun, so
	// that a surface does not shade itself where the map's texels are coarser than the picture's.
	float slope = abs(dFdx(gl_FragCoord.z)) + abs(dFdy(gl_FragCoord.z));
	gl_FragDepth = gl_FragCoord.z + slope * 1.5 + 4.0e-5;
}
