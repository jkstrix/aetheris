#version 460 core
// One triangle that covers the whole target, made from the vertex number alone: no vertex data is needed.
#ifdef LIGHTMAP_ENDS

// For the passes that light from the G-buffer and relight what was drawn over it (terrain/resolve.frag,
// foreign/light.frag; lib/lighting.glsl): the game's lightmap at its two fixed places, no light at all and full block
// light with no sky, as light. They are the same for every pixel, and were read and raised to a power at every one; here
// they are worked out three times a frame by the very same sums on the same card, and handed over unchanged (review
// SH6). LIGHTMAP_ENDS is the unit the lightmap is bound at, the one those passes read it from.
#include "lib/terrain_frame.glsl"
layout(binding = LIGHTMAP_ENDS) uniform sampler2D uLightmap;
flat out vec3 vLightmapNone, vLightmapFull;
#endif

out vec2 vScreen;

void main() {
	vec2 corner = vec2((gl_VertexID << 1) & 2, gl_VertexID & 2);
	vScreen = corner;
	gl_Position = vec4(corner * 2.0 - 1.0, 0.0, 1.0);
#ifdef LIGHTMAP_ENDS
	// (lib/lighting.glsl's toLinear, which is this power)
	vLightmapNone = pow(lightmapColor(uLightmap, vec2(0.0)).rgb, vec3(2.2));
	vLightmapFull = pow(lightmapColor(uLightmap, vec2(240.0, 0.0)).rgb, vec3(2.2));
#endif
}
