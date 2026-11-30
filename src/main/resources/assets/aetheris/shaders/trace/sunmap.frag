#version 460 core
// The sun's maps as the tracer traced them (terrain.SunTracer.sunMaps), put into a depth texture, so that what reads the
// drawn shadow maps (lib/lighting.glsl's castShadow, sky/volumetric.frag) reads these in their place with nothing of its
// own changed: the light in the air, the hand, and what has no traced answer of its own on the screen. Which of the two
// maps this is rides in the culling pass's number (uCull.w); MAP_SIZE is their size in texels
// (SunTracer.SUN_MAP_SIZE) and MAP_DEPTH how many blocks their depth spans, both given by the renderer.
//
// The tracer gives each texel's depth exactly. A drawn map records each surface a little farther from the sun than it
// is, the more the more it slopes, so that a surface does not shade itself where the map's texels are coarser than the
// picture's (terrain/shadow.frag): the same is done here, with the slope from the neighbour on each side that is nearer
// this texel's own depth (that one is on the same surface, if either is; across the edge of a thing, the other would
// count the whole drop to the ground behind it as slope).

#include "lib/terrain_frame.glsl"

layout(std430, binding = 0) readonly buffer Traced {
	float traced[];
};

float at(int map, ivec2 texel) {
	texel = clamp(texel, ivec2(0), ivec2(MAP_SIZE - 1));
	return traced[(map * MAP_SIZE + texel.y) * MAP_SIZE + texel.x];
}

void main() {
	int map = uCull.w;
	ivec2 texel = ivec2(gl_FragCoord.xy);
	float here = at(map, texel);
	if (here >= 1.0) {
		gl_FragDepth = 1.0;
		return;
	}
	float across = min(abs(at(map, texel + ivec2(1, 0)) - here), abs(here - at(map, texel - ivec2(1, 0))));
	float up = min(abs(at(map, texel + ivec2(0, 1)) - here), abs(here - at(map, texel - ivec2(0, 1))));
	// (no more than half a block of depth across a texel is counted as slope: a face that steep is all but edge-on to the sun)
	float slope = min(across + up, 0.5 / MAP_DEPTH);
	gl_FragDepth = min(here + slope * 1.5 + 4.0e-5, 1.0);
}
