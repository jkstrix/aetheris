#version 460 core
// The ripples' step (water/ripples.comp, lib/water_ripple_step.glsl) as a fragment pass, for where there is no compute
// (OpenGL 4.1, a Mac): one pixel of the two targets for each cell of the field, the step itself the very same.
// terrain.WaterRipples draws it with the last step's field bound and this step's field and what the surface reads as its
// two targets.

#include "lib/water_ripple_step.glsl"

// Each block of the window: the height (the world's block y) of the top of the water there that ripples, or NO_WATER, as
// water/ripples.comp's buffer holds it: a whole number's four bytes in a texel's four parts, lowest first; the block at
// (x & 63, z & 63)
layout(binding = 1) uniform sampler2D uSurfaces;

layout(location = 0) out vec4 oNext;
layout(location = 1) out vec4 oSurface;

int surfaceAt(ivec2 cell) {
	uvec4 bytes = uvec4(texelFetch(uSurfaces, (cell >> 2) & (BLOCKS - 1), 0) * 255.0 + 0.5);
	return int(bytes.r | (bytes.g << 8) | (bytes.b << 16) | (bytes.a << 24));
}

void main() {
	rippleStep(ivec2(gl_FragCoord.xy), oNext, oSurface);
}
