#version 460 core
// The depth of still water's surface, for the tracer's mirrored rays to start from (trace/mirror.comp). Water is drawn
// after the solid world is lit and is not in the G-buffer, so where its surface is has to be found apart: its top faces
// are drawn here, with terrain/forward.vert (so they rise and fall as the water drawn later does), and nothing else.

#include "lib/terrain_frame.glsl"

flat in vec3 vNormal;
flat in uint vFlags;

layout(location = 0) out float oDepth;

void main() {
	if ((vFlags & FLAG_FLUID) == 0u || vNormal.y < 0.9)
		discard;
	oDepth = gl_FragCoord.z;
}
