#version 460 core
// The step of the Nether's heat volume (nether/heat.comp, lib/nether_heat_step.glsl) as a fragment pass, for where there
// is no compute (OpenGL 4.1, a Mac): one pixel of the target for each cell of the volume as it is laid out flat, the step
// itself the very same. terrain.HeatVolume draws it with the last step's result bound and this step's as its target.

#include "lib/nether_heat_step.glsl"

// The seeds, as nether/heat.comp's buffer holds them, four bytes to a texel: each section's 512 in a row of 128 texels, the
// row its slot
layout(binding = 1) uniform sampler2D uSeeds;

layout(location = 0) out vec4 oNext;

uint seedByte(int index) {
	int within = index & 511;
	return uint(texelFetch(uSeeds, ivec2(within >> 2, index >> 9), 0)[within & 3] * 255.0 + 0.5);
}

void main() {
	// (the flat layout, undone: lib/nether_heat_step.glsl's laidOut)
	ivec2 pixel = ivec2(gl_FragCoord.xy);
	ivec3 cell = ivec3(pixel.x % CELLS.x, (pixel.y / CELLS.z) * 8 + pixel.x / CELLS.x, pixel.y % CELLS.z);
	oNext = vec4(heatStep(cell), 0.0, 0.0);
}
