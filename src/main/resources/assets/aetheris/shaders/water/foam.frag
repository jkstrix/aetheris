#version 460 core
// The step of the foam where waterfalls land (water/foam.comp, lib/water_foam_step.glsl) as a fragment pass, for where
// there is no compute (OpenGL 4.1, a Mac): one pixel of the two targets for each cell of the field, the step itself the
// very same. terrain.WaterFoam draws it with the last step's field bound and this step's field and what the surface reads
// as its two targets.

#include "lib/water_foam_step.glsl"

// Each block of the window, as water/foam.comp's buffer holds it: two whole numbers, each one's four bytes in a texel's four
// parts, lowest first, side by side; the block at (x & 127, z & 127) is the texels at (2 * (x & 127), z & 127) and the
// next along
layout(binding = 1) uniform sampler2D uBlocks;

layout(location = 0) out vec4 oNext;
layout(location = 1) out vec4 oSurface;

int whole(ivec2 texel) {
	uvec4 bytes = uvec4(texelFetch(uBlocks, texel, 0) * 255.0 + 0.5);
	return int(bytes.r | (bytes.g << 8) | (bytes.b << 16) | (bytes.a << 24));
}

ivec2 blockAt(ivec2 cell) {
	ivec2 block = (cell >> 1) & (BLOCKS - 1);
	return ivec2(whole(ivec2(block.x * 2, block.y)), whole(ivec2(block.x * 2 + 1, block.y)));
}

void main() {
	foamStep(ivec2(gl_FragCoord.xy), oNext, oSurface);
}
