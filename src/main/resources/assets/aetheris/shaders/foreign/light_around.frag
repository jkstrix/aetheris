#version 460 core
// The terrain's light levels round about each part of the screen, for the relighting pass to read once a pixel (review
// SH12; foreign/light.frag, LIGHT_AROUND; terrain.PostChain.LIGHT_AROUND). What the relighting pass stands in for the light
// levels where a creature is is the average of the terrain's over a wide square round the pixel, open sky counting as full
// sky light and no block light; it read 25 scattered places of that square at every pixel, two reads a place. The same
// average is made here once a frame: first each texel the mean of a block of 32 by 32 pixels (sixteen places of it), then
// that spread over the square's width, across and then down. The relighting pass reads it blended at its pixel.

#include "lib/terrain_frame.glsl"

layout(location = 0) out vec4 fragColor;

#if defined(ACROSS) || defined(DOWN)
// the blocks' means, or those spread across
layout(binding = 0) uniform sampler2D uBlocks;

void main() {
	ivec2 size = textureSize(uBlocks, 0), texel = ivec2(gl_FragCoord.xy);
	// the relighting pass's square reached twice a fourteenth of the frame's height each way from the pixel, and a texel
	// here is 32 pixels
	int reach = max(int(round(float(size.y) / 7.0)), 1);
#ifdef ACROSS
	ivec2 way = ivec2(1, 0);
#else
	ivec2 way = ivec2(0, 1);
#endif
	vec2 sum = vec2(0.0);
	for (int i = -reach; i <= reach; i++)
		sum += texelFetch(uBlocks, clamp(texel + way * i, ivec2(0), size - 1), 0).xy;
	fragColor = vec4(sum / float(2 * reach + 1), 0.0, 1.0);
}
#else
layout(binding = 0) uniform sampler2D uAlbedo;
layout(binding = 1) uniform sampler2D uLight;

void main() {
	ivec2 size = textureSize(uLight, 0), corner = ivec2(gl_FragCoord.xy) * 32;
	vec2 sum = vec2(0.0);
	for (int y = 0; y < 4; y++)
		for (int x = 0; x < 4; x++) {
			ivec2 place = min(corner + ivec2(4 + 8 * x, 4 + 8 * y), size - 1);
			// (a place with no terrain is open sky, as the relighting pass counts it)
			sum += texelFetch(uAlbedo, place, 0).a > 0.0 ? texelFetch(uLight, place, 0).xy : vec2(0.0, 240.0 / 255.0);
		}
	fragColor = vec4(sum / 16.0, 0.0, 1.0);
}
#endif
