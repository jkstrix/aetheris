#version 460 core
// The clouds' pattern of drifts at each of the 256 by 256 cells over which it repeats (lib/clouds.glsl, cloudDrifts), worked
// out once into a texture by the same sum, for the clouds' walk by cells to read in place of the eight hashes it costs at
// each cell (review SH10; sky/clouds.frag, TerrainRenderer.CLOUD_PATTERN). The pattern does not change with time: the
// drift is added to the place, and the cover is a threshold applied afterwards.

#include "lib/terrain_frame.glsl"
#include "lib/clouds.glsl"

layout(location = 0) out vec4 fragColor;

void main() {
	fragColor = vec4(cloudDrifts(floor(gl_FragCoord.xy)), 0.0, 0.0, 1.0);
}
