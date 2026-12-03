#version 460 core
// The distance picture the shared steadying reads next frame (lib/steady.glsl's steadyTaps): how far ahead of the
// camera each pixel's surface is, made from the frame's depth once this frame's steadying passes have read last frame's.
// A distance, not the depth as stored, so that next frame can set it beside a surface's distance from last frame's camera
// without last frame's projection. -1 where there is no surface: no surface is the same as it.
// Drawn only where the sun is not steadied on the shared steadying: where it is, trace/steady_sun.comp writes the same
// picture beside its own, from the distances it has worked out already (FrameRays keeps two that turn about).

#include "lib/terrain_frame.glsl"

// the frame's depth (the engine's terrain's, 1 where there is none)
layout(binding = 0) uniform sampler2D uDepth;

in vec2 vScreen;

layout(location = 0) out float oAhead;

void main() {
	float depth = texelFetch(uDepth, ivec2(gl_FragCoord.xy), 0).r;
	oAhead = depth < 1.0 ? distanceAhead(vScreen, depth) : -1.0;
}
