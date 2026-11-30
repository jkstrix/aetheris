#version 460 core
// Motion blur: marks the hand in the blur's velocity picture (blur/velocity.frag), so that the gather neither blurs it nor
// smears it over the world beside it. Run at the render size once the game has drawn the hands and before it draws the
// screen's overlays (the inside of water, of a block, fire), into the velocity picture, writing only where the hand is.
//
// The game clears a depth before it draws the hand and draws the hand into it: the main target's own, or with Veil
// installed, Veil's first-person framebuffer's, which the main target names as its depth while that is bound. Either
// way, what has a depth nearer than the far plane in it at this point is what was drawn after the clear: the hands,
// and whatever another mod draws with them.

#include "lib/motion_blur.glsl"

// the depth the hand was drawn into
layout(binding = 0) uniform sampler2D uHandDepth;

layout(location = 0) out vec4 fragColor;

void main() {
	if (texelFetch(uHandDepth, ivec2(gl_FragCoord.xy), 0).r >= 1.0)
		discard;
	fragColor = vec4(0.0, 0.0, HAND_DISTANCE, 0.0);
}
