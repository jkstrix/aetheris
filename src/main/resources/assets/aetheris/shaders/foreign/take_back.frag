#version 460 core
// The float scene takes back from the game's frame what was drawn into the frame alone since the two were last the same
// (review SH15; TerrainRenderer.SCENE_FLOAT; lib/scene_take_back.glsl), where nothing is relit: after the engine's glowing
// text, and in place of the relight while that is switched off. Drawn into the float scene, which each pixel reads at
// itself (TerrainRenderer says so to the device first); every other pixel is left as it is. Built with SCENE_FLOAT.

#include "lib/terrain_frame.glsl"
#include "lib/screen_grain.glsl"
#include "lib/scene_take_back.glsl"

// the game's frame, and the float scene being drawn into
layout(binding = 0) uniform sampler2D uFrame;
layout(binding = 1) uniform sampler2D uScene;

layout(location = 0) out vec4 fragColor;

void main() {
	ivec2 pixel = ivec2(gl_FragCoord.xy);
	vec4 frame = texelFetch(uFrame, pixel, 0);
	if (!takenBack(frame, texelFetch(uScene, pixel, 0)))
		discard;
	fragColor = frame;
}
