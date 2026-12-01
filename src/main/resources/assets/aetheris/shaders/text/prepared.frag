#version 460 core
// Text laid out once and drawn from the engine's buffers (terrain.PreparedText): the game's rendertype_text.fsh (and
// rendertype_text_intensity.fsh, for a page of one channel), with the polygon offset the game draws a sign's letters
// with worked here, so that a sign's outline and letters are one draw, in the order the game draws them.

#include "text/prepared.glsl"

// the page of glyphs (Sampler0)
layout(binding = 0) uniform sampler2D uPage;

in float vDistance;
in vec4 vColour;
in vec2 vPlace;
flat in uint vOver;

layout(location = 0) out vec4 fragColor;
// (the depth written is never farther than the fragment's own: said, so the card need not assume anything: review SH8)
layout(depth_less) out float gl_FragDepth;

// The smallest difference of depth the depth buffer keeps, the unit of polygon offset: 2^-24 for 24-bit depth, and for a
// 32-bit float depth anywhere from half way to the far plane, which is where everything but the nearest few centimetres
// lies.
const float DEPTH_UNIT = 1.0 / 16777216.0;

void main() {
	// The letters over a glowing outline are drawn by the game with glPolygonOffset(-1, -10): pulled towards the eye by
	// the triangle's greatest slope of depth across a pixel and by ten units. (Worked before anything is dropped, which
	// would leave the slope undefined.)
	float depth = gl_FragCoord.z;
	float slope = max(abs(dFdx(depth)), abs(dFdy(depth)));
	vec4 texel = texture(uPage, vPlace);
	vec4 color = (uFog.w > 0.5 ? texel.rrrr : texel) * vColour * uColorModulator;
	if (color.a < 0.1) {
		discard;
	}
	fragColor = linear_fog(color, vDistance, uFog.x, uFog.y, uFogColor);
	gl_FragDepth = vOver != 0u ? clamp(depth - slope - 10.0 * DEPTH_UNIT, 0.0, 1.0) : depth;
}
