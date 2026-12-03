#version 460 core
// Where the sky need not be shaded this frame (review SH11; terrain.SkyCover): for each tile of 16 by 16 pixels of the
// frame, 1 where last frame's terrain covered every pixel round about where that tile's line of sight was then, as last
// frame's depth pyramid has it (each texel the farthest depth of its region), and 0 where any of it may have shown the
// sky. The sky pass leaves the tiles marked 1 unshaded, and once the solid terrain is lit the sky is shaded at every
// pixel of those tiles that the terrain did not cover after all (the camera moved, a block was broken), so a wrong guess
// costs only work, never a hole.
//
// The sky is at the far end of every line of sight, so where a tile's line of sight was last frame does not depend on
// where the camera was: the direction alone, taken through last frame's view (put in uMotionPrevious for this pass by
// SkyCover). The margin is for things near the camera, which move across the screen faster than the sky does.

#include "lib/terrain_frame.glsl"

// last frame's depth pyramid
layout(binding = 0) uniform sampler2D uLastPyramid;

layout(location = 0) out vec4 fragColor;

// The pyramid's level whose texels are 16 pixels of the frame (its first level is half the frame), and the margin round
// a tile's middle, in pixels: the tile's own half and as much again.
const int COVER_LEVEL = 3;
const float COVER_MARGIN = 24.0;

void main() {
	vec2 frame = vec2(textureSize(uLastPyramid, 0) * 2);
	vec2 middle = (floor(gl_FragCoord.xy) * 16.0 + 8.0) / frame;
	vec4 far = uInverseViewProjection * vec4(middle * 2.0 - 1.0, 1.0, 1.0);
	vec4 then = uMotionPrevious * vec4(far.xyz / far.w, 0.0);
	fragColor = vec4(0.0);
	if (then.w <= 0.0)
		return;
	vec2 was = (then.xy / then.w * 0.5 + 0.5) * frame;
	ivec2 size = textureSize(uLastPyramid, COVER_LEVEL);
	ivec2 low = ivec2(floor((was - COVER_MARGIN) / 16.0)), high = ivec2(floor((was + COVER_MARGIN) / 16.0));
	// (off the edge of last frame's picture nothing is known)
	if (any(lessThan(low, ivec2(0))) || any(greaterThanEqual(high, size)))
		return;
	float farthest = 0.0;
	for (int y = low.y; y <= high.y; y++)
		for (int x = low.x; x <= high.x; x++)
			farthest = max(farthest, texelFetch(uLastPyramid, ivec2(x, y), COVER_LEVEL).r);
	fragColor = vec4(farthest < 1.0 ? 1.0 : 0.0);
}
