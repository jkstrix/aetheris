#version 460 core
// Motion blur: the longest streak among each tile and the eight round it (the "neighbour max"). No pixel's streak reaches
// past the tiles next to its own (a tile is as wide as the longest half-streak), so this is the longest streak that can
// cross any pixel of the tile: the gather samples along it.
//
// Written: red, green, that half-streak, in pixels of the shown picture.

#include "lib/motion_blur.glsl"

// the longest streak in each tile (blur/tiles.frag)
layout(binding = 0) uniform sampler2D uTiles;

layout(location = 0) out vec4 fragColor;

void main() {
	ivec2 at = ivec2(gl_FragCoord.xy);
	ivec2 last = ivec2(uJitter.zw) - 1;
	vec2 longest = vec2(0.0);
	float most = 0.0;
	for (int y = -1; y <= 1; y++) {
		for (int x = -1; x <= 1; x++) {
			ivec2 tile = at + ivec2(x, y);
			if (any(lessThan(tile, ivec2(0))) || any(greaterThan(tile, last)))
				continue;
			// (every one of the nine counts, the corners too: leaving out a corner tile whose streak runs along the other
			// diagonal, as McGuire and others do, saves a little spread and risks a seam at the tiles' corners)
			vec2 streak = texelFetch(uTiles, tile, 0).xy;
			float length2 = dot(streak, streak);
			if (length2 > most) {
				most = length2;
				longest = streak;
			}
		}
	}
	fragColor = vec4(longest, 0.0, 1.0);
}
