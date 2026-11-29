#version 460 core
// Finds what the game and other mods have drawn over the engine's terrain since the terrain was lit (entities, block
// entities, anything a mod draws with its own shader), and copies those pixels aside so foreign/light.frag can read
// them while writing the frame. A pixel is such a pixel when the frame's depth there is nearer than the terrain's.

#include "lib/terrain_frame.glsl"

layout(binding = 0) uniform sampler2D uFrame;
layout(binding = 1) uniform sampler2D uFrameDepth;
// the engine's terrain: where it is (alpha) and how deep
layout(binding = 2) uniform sampler2D uAlbedo;
layout(binding = 3) uniform sampler2D uTerrainDepth;

in vec2 vScreen;

// the frame's colour as it is; alpha 1 marks a pixel to relight (the target is cleared to 0)
layout(location = 0) out vec4 oColor;
layout(location = 1) out float oDepth;

void main() {
	ivec2 pixel = ivec2(gl_FragCoord.xy);
	float depth = texelFetch(uFrameDepth, pixel, 0).r;
	// The hand is drawn after the game has cleared the frame's depth, so it is whatever has a depth at all.
	bool hand = uPyramid.w > 0.5;
	float terrain = !hand && texelFetch(uAlbedo, pixel, 0).a > 0.0 ? texelFetch(uTerrainDepth, pixel, 0).r : 1.0;
	// the two depths of a terrain pixel are the same number kept two ways, and differ by less than this
	if (depth >= terrain - 3.0e-7)
		discard;
	oColor = vec4(texelFetch(uFrame, pixel, 0).rgb, 1.0);
	oDepth = depth;
}
