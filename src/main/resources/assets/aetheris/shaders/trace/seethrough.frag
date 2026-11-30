#version 460 core
// The depth of the nearest see-through surface of the terrain (water, stained glass, ice), for the tracer's late rays to
// start from (trace/late.comp), and for terrain/forward.frag to know which of the surfaces it draws is that nearest one.
// The blended terrain is drawn after the solid world is lit and is not in the G-buffer, so where it is has to be found
// apart: its quads are drawn here with terrain/forward.vert (so they lie exactly where they are drawn later), leaving
// out what forward.frag leaves out, and nothing else is done.

#include "lib/terrain_frame.glsl"

layout(binding = 0) uniform sampler2D uAtlas;

in vec2 vUv;
flat in uint vFlags;

layout(location = 0) out float oDepth;

void main() {
	// a Nether portal is drawn as a look of its own and is lit by nothing (lib/rift.glsl): what is behind it keeps its answer
	if ((vFlags & FLAG_RIFT) != 0u)
		discard;
	// the game's thresholds, as forward.frag has them: 0.1 for "cutout", 0.5 for "cutout mipped"
	if ((vFlags & FLAG_CUTOUT) != 0u) {
		bool noMips = (vFlags & FLAG_NO_MIPS) != 0u;
		float alpha = noMips ? textureLod(uAtlas, vUv, 0.0).a : texture(uAtlas, vUv).a;
		if (alpha < (noMips ? 0.1 : 0.5))
			discard;
	}
	oDepth = gl_FragCoord.z;
}
