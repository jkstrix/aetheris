#version 460 core
// Motion blur: the longest streak in each tile (McGuire and others' "tile max"), in two passes: ACROSS takes, for each
// tile's column span and each row of the velocity picture, the longest streak along that span; without it, the pass
// takes the longest of those down each tile's row span. A tile is a square of uBlur.z pixels of the shown picture, which
// is as long as the longest half-streak, so a pixel's streak reaches no farther than the tiles next to its own. The
// velocity picture is at the render size; a tile's span is turned into the render pixels it covers.
//
// Written: red, green, the longest half-streak, in pixels of the shown picture.

#include "lib/motion_blur.glsl"

#ifdef ACROSS
// the blur's velocity picture (blur/velocity.frag), at the render size
layout(binding = 0) uniform sampler2D uVelocity;
#else
// what the ACROSS pass wrote: a texel for each tile across and each row of the render size
layout(binding = 0) uniform sampler2D uAcross;
#endif

layout(location = 0) out vec4 fragColor;

// The render pixels that the tile numbered "tile" covers along a side of "shown" pixels drawn at "drawn" pixels: from the
// first to before the second.
ivec2 span(int tile, float shown, float drawn) {
	float scale = drawn / shown;
	int from = int(floor(float(tile) * uBlur.z * scale));
	int to = int(ceil(min(float(tile + 1) * uBlur.z, shown) * scale));
	from = clamp(from, 0, int(drawn) - 1);
	return ivec2(from, clamp(to, from + 1, int(drawn)));
}

void main() {
	ivec2 at = ivec2(gl_FragCoord.xy);
	vec2 longest = vec2(0.0);
	float most = 0.0;
#ifdef ACROSS
	ivec2 columns = span(at.x, uSizes.z, uSizes.x);
	for (int x = columns.x; x < columns.y; x++) {
		vec2 streak = texelFetch(uVelocity, ivec2(x, at.y), 0).xy;
#else
	ivec2 rows = span(at.y, uSizes.w, uSizes.y);
	for (int y = rows.x; y < rows.y; y++) {
		vec2 streak = texelFetch(uAcross, ivec2(at.x, y), 0).xy;
#endif
		float length2 = dot(streak, streak);
		if (length2 > most) {
			most = length2;
			longest = streak;
		}
	}
	fragColor = vec4(longest, 0.0, 1.0);
}
